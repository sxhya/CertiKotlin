package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import certikotlin.kt2ard.backend.arend.AExpr.Bind
import certikotlin.kt2ard.backend.arend.AExpr.Id
import certikotlin.kt2ard.backend.arend.ADecl
import certikotlin.kt2ard.backend.arend.AFunc
import certikotlin.kt2ard.backend.arend.ARaw
import certikotlin.kt2ard.backend.arend.AModuleBlock
import certikotlin.kt2ard.backend.arend.ArendPrinter
import certikotlin.kt2ard.backend.arend.PrimOp
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrAnonymousInitializer
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.name
import org.jetbrains.kotlin.ir.declarations.path
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrExpressionBody
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.isFakeOverride
import org.jetbrains.kotlin.ir.util.primaryConstructor
import java.io.File

/**
 * Translates the IR of a Kotlin module into Arend, one module per Kotlin source file.
 *
 * Kotlin file `Solution.kt` in package `problems.p001_three_sum` becomes the Arend module
 * `problems.p001_three_sum.Solution`, the same layout kotlinc uses for class files. Top-level
 * functions become top-level `\func`s. A value class (SUBSET.md 13.7) becomes a data type with its
 * field accessors and member functions in its `\where` block; any other class becomes a `\module`
 * holding its constructor `new` and its member functions. The generated code imports
 * `kotlin-shared`.
 *
 * Each function is translated by its effect tier ([Effects]): tier 0 to a function of values to a
 * `Result`, tier 1 to the same with a body that runs on a private heap (`runLocal`), and tier 2 to
 * a function of the heap (`KM`). Every generated function takes `fuel : Nat` first and eliminates
 * it (AREND_PLAN §3.5). A construct outside the subset is a compile error at its source position,
 * and then nothing is written.
 *
 * A Kotlin file can have a specification ([SpecFile]): an Arend file given among the inputs that
 * imports the file's generated module. Then the generated module also gets the view `f-returns` of
 * each function ([Contracts.view]), the specification is copied next to it, and the functions it
 * gives contracts get them in a third module, `SolutionGoals`, with proof goals and the proof of
 * each contract from its goals where [Goals] supports the code. Those need the whole program: which
 * callees have contracts, and which leave the heap unchanged.
 */
// The backend only sees IR after fir2ir has finished, so reading declaration lists is safe.
@OptIn(UnsafeDuringIrConstructionAPI::class)
class ArendBackend(private val messageCollector: MessageCollector, private val specFiles: List<File> = emptyList()) {
    private val libraryImports = listOf("Kt.Base", "Kt.Int32", "Kt.Pure", "Kt.Heap", "Kt.Control", "Kt.Stdlib")

    /** A translated function and what views, contracts and goals need to know of it. */
    private class TranslatedFunction(val func: AFunc, val code: CodeFunction)

    private companion object {
        fun mapSlot(slot: Slot, f: (CodeFunction) -> CodeFunction): Slot =
            if (slot is Slot.Function) Slot.Function(TranslatedFunction(slot.fn.func, f(slot.fn.code))) else slot
    }

    /** A declaration of a module, or a translated function whose view and frame lemma come later. */
    private sealed interface Slot {
        class Decl(val decl: ADecl) : Slot
        class Function(val fn: TranslatedFunction) : Slot
    }

    private class ClassParts(val name: String, val slots: List<Slot>, val comment: List<String>, val data: String? = null) {
        fun mapFunctions(f: (CodeFunction) -> CodeFunction) = ClassParts(name, slots.map { mapSlot(it, f) }, comment, data)
    }

    private class FileParts(
        val file: IrFile,
        val top: List<Slot>,
        val classes: List<ClassParts>,
        val referenced: List<IrFile>,
    ) {
        val functions get() = (top + classes.flatMap { it.slots }).filterIsInstance<Slot.Function>().map { it.fn }

        fun mapFunctions(f: (CodeFunction) -> CodeFunction) =
            FileParts(file, top.map { mapSlot(it, f) }, classes.map { it.mapFunctions(f) }, referenced)
    }

    /** A specification, attached to the Kotlin file whose module it imports. */
    private class AttachedSpec(val spec: SpecFile, val module: List<String>)

    fun generate(module: IrModuleFragment, builtIns: IrBuiltIns): List<ArendModule> {
        Lowering(module, builtIns).run()
        val program = ProgramInfo(module)
        val collected = program.files.map { collectFile(program, it) }
        val specs = attachSpecs(program, collected)
        val parts = collected.map { p -> specs[p.file]?.let { attachContracts(p, it) } ?: p }
        val goals = Goals(parts.flatMap { it.functions }.map { it.code })
        val modules = parts.flatMap { printFile(program, it, goals, specs) }
        for ((name, clashing) in modules.groupBy { it.name }) {
            if (clashing.size > 1) {
                messageCollector.report(
                    CompilerMessageSeverity.ERROR,
                    "${clashing.size} inputs would generate the same Arend module '$name'. " +
                        "Rename the files or move them to different packages.",
                )
            }
        }
        return modules
    }

    /** Attaches each specification to the one Kotlin file whose generated module it imports. */
    private fun attachSpecs(program: ProgramInfo, parts: List<FileParts>): Map<IrFile, AttachedSpec> {
        val attached = mutableMapOf<IrFile, AttachedSpec>()
        for (file in specFiles) {
            val spec = SpecFile(file)
            val matches = parts.filter { program.modulePath(it.file).joinToString(".") in spec.imports }
            val target = matches.singleOrNull()
            when {
                target == null && matches.isEmpty() -> specError(file, "a specification must import the module kt2ard generates from the Kotlin file it specifies " +
                    "(one of ${parts.joinToString { program.modulePath(it.file).joinToString(".") }})")
                target == null -> specError(file, "it imports the generated modules of several Kotlin files (${matches.joinToString { it.file.name }}); " +
                    "a specification belongs to one")
                !Regex("[A-Za-z_][A-Za-z0-9_]*").matches(spec.moduleName) -> specError(file, "its name must be an Arend module name")
                target.file in attached -> specError(file, "${target.file.name} already has the specification ${attached.getValue(target.file).spec.file.name}")
                else -> attached[target.file] = AttachedSpec(spec, program.modulePath(target.file).dropLast(1) + spec.moduleName)
            }
        }
        return attached
    }

    private fun specError(file: File, message: String) =
        messageCollector.report(CompilerMessageSeverity.ERROR, "kt2ard: $message", CompilerMessageLocation.create(file.path, 1, 1, null))

    /** The functions of a file, with the contracts its specification defines. */
    private fun attachContracts(parts: FileParts, attached: AttachedSpec): FileParts {
        val spec = attached.spec
        val byName = parts.functions.groupBy { it.code.name }
        val contracts = mutableMapOf<CodeFunction, Contract>()
        for (d in spec.nestedConditions) {
            messageCollector.report(
                CompilerMessageSeverity.WARNING,
                "kt2ard: ${spec.file.name}:${d.line} defines ${d.name} inside another definition, where generated code does not see it, so it is not a contract",
            )
        }
        for (name in spec.posts) {
            val fns = byName[name]
            when {
                fns == null -> messageCollector.report(
                    CompilerMessageSeverity.WARNING,
                    "kt2ard: ${spec.file.name} defines $name-post, but ${parts.file.name} has no function $name (Arend names: ${byName.keys.joinToString()})",
                )
                fns.size > 1 -> specError(spec.file, "$name-post is ambiguous: ${fns.joinToString { it.code.kotlinName }} are all named $name")
                else -> contracts[fns.single().code] = Contract(name in spec.pres, attached.module.joinToString("."), name in spec.measures)
            }
        }
        for (name in spec.pres - spec.posts) {
            messageCollector.report(CompilerMessageSeverity.WARNING, "kt2ard: ${spec.file.name} defines $name-pre but no $name-post, so no contract")
        }
        for (name in spec.measures - spec.posts) {
            messageCollector.report(CompilerMessageSeverity.WARNING, "kt2ard: ${spec.file.name} defines $name-measure but no $name-post, so no termination statement")
        }
        return parts.mapFunctions { f -> contracts[f]?.let(f::withContract) ?: f }
    }

    private fun collectFile(program: ProgramInfo, file: IrFile): FileParts {
        val funcs = program.functionsOf(file.declarations).mapNotNull { f ->
            guarded(file, f) { translateFunction(program, file, f, null) }?.let { Slot.Function(it) }
        }
        val classes = file.declarations.filterIsInstance<IrClass>().map { translateClass(program, file, it) }
        for (d in file.declarations) {
            if (d !is IrSimpleFunction && d !is IrClass) report(file, d, "top-level ${d::class.simpleName} is not supported yet")
        }
        return FileParts(file, funcs, classes, program.referencedFiles(file))
    }

    /** The declarations a slot stands for: a function is followed by its view and frame lemma. */
    private fun expand(slot: Slot, goals: Goals, withViews: Boolean): List<ADecl> = when (slot) {
        is Slot.Decl -> listOf(slot.decl)
        is Slot.Function -> {
            val code = slot.fn.code
            listOfNotNull(slot.fn.func, Contracts.view(code).takeIf { withViews }, goals.frames[code.function])
        }
    }

    private fun printFile(program: ProgramInfo, parts: FileParts, goals: Goals, specs: Map<IrFile, AttachedSpec>): List<ArendModule> {
        val file = parts.file
        val attached = specs[file]
        val top = parts.top.flatMap { expand(it, goals, attached != null) }
        val classes = parts.classes.map { c -> AModuleBlock(c.name, c.slots.flatMap { expand(it, goals, attached != null) }, c.comment, c.data) }
        val hasFrames = parts.functions.any { it.code.function in goals.frames }

        val printer = ArendPrinter()
        printer.line("-- Generated by kt2ard from ${file.name} in package ${file.packageFqName.asString().ifEmpty { "<root>" }}. Do not edit.")
        printer.line()
        val imports = libraryImports + libraryOf(program, file) + listOfNotNull("Kt.Lemmas".takeIf { hasFrames })
        for (import in imports) printer.line("\\import $import")
        for (other in parts.referenced) printer.line("\\import ${program.modulePath(other).joinToString(".")}")
        for (d in top) {
            printer.line()
            printer.decl(d)
        }
        for (c in classes) {
            printer.line()
            printer.module(c)
        }
        val tiers = parts.functions.associate { it.code.function to it.code.tier }
        val modules = mutableListOf(ArendModule(program.modulePath(file), printer.toString(), tiers))
        if (attached != null) {
            modules += ArendModule(attached.module, attached.spec.text)
            goalsModule(program, parts, goals, attached, specs)?.let { modules += it }
        }
        return modules
    }

    /**
     * `SolutionGoals`: for each function of the file with a contract, the contract, and where goal
     * generation supports its code, the goals and the proof of the contract from them.
     */
    private fun goalsModule(program: ProgramInfo, parts: FileParts, goals: Goals, attached: AttachedSpec, specs: Map<IrFile, AttachedSpec>): ArendModule? {
        val file = parts.file
        val contracted = parts.functions.map { it.code }.filter { it.contract != null }
        if (contracted.isEmpty()) return null
        val decls = mutableListOf<ARaw>()
        val otherModules = linkedSetOf<String>()
        for (f in contracted) {
            decls += Contracts.contract(f)
            when (val r = goals.generate(f)) {
                is GoalResult.Generated -> {
                    decls += r.decls
                    for (g in r.callees) {
                        val gFile = parts.functions.none { it.code === g }
                        if (gFile) {
                            // A callee of another file: its contract is in that file's goals module.
                            val owner = specs.entries.firstOrNull { (_, s) -> s.module.joinToString(".") == g.contract!!.specModule }?.key
                            if (owner != null) {
                                otherModules += program.modulePath(owner).joinToString(".")
                                otherModules += g.contract!!.specModule
                                otherModules += goalsModulePath(program, owner).joinToString(".")
                            }
                        }
                    }
                }
                is GoalResult.Skipped -> {
                    messageCollector.report(
                        CompilerMessageSeverity.WARNING,
                        "kt2ard: no proof goals for ${f.kotlinName}: ${r.reason}. Its contract is a single obligation.",
                    )
                    decls += ARaw(listOf("-- No proof goals for ${f.kotlinName}: ${r.reason}."))
                }
            }
            if (f.contract!!.hasMeasure) {
                decls += Contracts.terminates(f)
                when (val r = goals.generateTermination(f)) {
                    is GoalResult.Generated -> {
                        decls += r.decls
                        goals.total(f)?.let { decls += it }
                    }
                    is GoalResult.Skipped -> {
                        messageCollector.report(
                            CompilerMessageSeverity.WARNING,
                            "kt2ard: no termination goals for ${f.kotlinName}: ${r.reason}. Its termination is a single obligation.",
                        )
                        decls += ARaw(listOf("-- No termination goals for ${f.kotlinName}: ${r.reason}."))
                    }
                }
            }
        }
        val printer = ArendPrinter()
        printer.line("-- Generated by kt2ard from ${file.name} and ${attached.spec.file.name}: the contracts of the functions ${attached.spec.file.name}")
        printer.line("-- specifies, with proof goals and the proof of each contract from them. Do not edit.")
        printer.line()
        // Kt.Models (array models) only for tier 1 bodies, so that its names do not meet a specification's elsewhere.
        val models = if (contracted.any { it.tier == 1 }) listOf("Kt.Models") else emptyList()
        for (import in libraryImports + libraryOf(program, file) + listOf("Kt.Spec", "Kt.Lemmas") + models) printer.line("\\import $import")
        printer.line("\\import ${program.modulePath(file).joinToString(".")}")
        for (other in parts.referenced) printer.line("\\import ${program.modulePath(other).joinToString(".")}")
        printer.line("\\import ${attached.module.joinToString(".")}")
        for (m in otherModules) printer.line("\\import $m")
        for (d in decls) {
            printer.line()
            printer.decl(d)
        }
        return ArendModule(goalsModulePath(program, file), printer.toString())
    }

    /** The library modules that only some files need. */
    private fun libraryOf(program: ProgramInfo, file: IrFile): List<String> = program.usesCollections(file).let { collections ->
        listOfNotNull("Kt.Strings".takeIf { collections || program.usesStrings(file) }, "Kt.Collections".takeIf { collections })
    }

    private fun goalsModulePath(program: ProgramInfo, file: IrFile): List<String> =
        program.modulePath(file).let { it.dropLast(1) + (it.last() + "Goals") }

    private fun translateFunction(program: ProgramInfo, file: IrFile, f: IrSimpleFunction, owner: IrClass?): TranslatedFunction {
        val tier = program.tierOf(f)
        program.violations[f]?.let { throw it }
        // Tiers 0 and 1 take and return values; tier 1 runs its body on a private heap.
        val signatureMode = if (tier == 2) Mode.HEAP else Mode.PURE
        val bodyMode = if (tier == 0) Mode.PURE else Mode.HEAP
        val names = NameSupply(program.globalNames)
        val params = mutableListOf<Pair<String, AExpr>>("fuel" to Id("Nat"))
        val codeParams = mutableListOf<Param>()
        val strict = mutableSetOf<String>()
        val thawed = mutableListOf<Triple<String, String, ArrayElement>>()
        var env = Env(emptyMap())
        for (p in f.parameters) {
            val isReceiver = p == f.dispatchReceiverParameter
            val name = if (isReceiver) "this" else names.fresh(p.name.asString())
            val rep = program.types.rep(p.type, signatureMode)
            params += name to rep.type
            codeParams += Param(name, rep.type, isReceiver)
            // Otherwise each use of `i` in the call `f(i + 1)` would compute the sums of all the calls before it again.
            if (rep in scalars && f in program.recursive) strict += name
            val element = program.types.arrayElement(p.type)
            if (tier == 1 && element != null) {
                // The body works on a heap copy of each array argument.
                if (p.type.isMarkedNullable()) throw Unsupported(p, "a nullable array parameter of a function that allocates arrays is not supported yet")
                val inner = names.fresh(p.name.asString())
                thawed += Triple(name, inner, element)
                env = env.withVar(p.symbol, Id(inner))
            } else {
                env = env.withVar(p.symbol, Id(name))
            }
        }
        val entry = file.fileEntry
        val lineOf = { e: IrElement -> if (e.startOffset < 0) null else entry.getLineNumber(e.startOffset) + 1 }
        val changed = program.returnedParams(f)
        val resultType = StateResult.type(f, changed, program.types.rep(f.returnType, signatureMode).type, program.types)
        val tr = FunctionTranslator(program, resultType, names, bodyMode, lineOf = lineOf)
        val frozenResult = if (tier == 1) program.types.arrayElement(f.returnType) else null
        if (frozenResult != null && f.returnType.isMarkedNullable()) throw Unsupported(f, "a nullable array result of a function that allocates arrays is not supported yet")
        // `pure {R}`: Arend does not propagate the expected result type through `>>=`, so a bare
        // `pure 0` would be typed at `Nat`.
        env = env.copy(returns = mapOf(f.symbol to { v, t, envAtReturn ->
            tr.coerceK(v, t, f.returnType, envAtReturn) { cv, envAtEnd ->
                if (frozenResult != null) Crossing.freeze(frozenResult, cv)
                else AExpr.Prim(PrimOp.PURE, bodyMode.pure, listOf(AExpr.Implicit(resultType), StateResult.value(f, changed, cv, envAtEnd)))
            }
        }))
        val body = when (val body = f.body) {
            is IrBlockBody -> body.statements
            is IrExpressionBody -> listOf(body.expression)
            else -> throw Unsupported(f, "function without a body")
        }
        val statements = body
        val isUnit = f.returnType.classFqName?.asString() == "kotlin.Unit"
        val bodyCode = tr.stmts(statements, env) { envAtEnd ->
            if (isUnit) {
                val end = StateResult.value(f, changed, AExpr.unit, envAtEnd)
                AExpr.Prim(PrimOp.PURE, bodyMode.pure, if (changed.isEmpty()) listOf(end) else listOf(AExpr.Implicit(resultType), end))
            }
            else AExpr.Prim(PrimOp.FAIL, bodyMode.fail, listOf(Id("unreachable")))
        }
        val code = if (tier != 1) bodyCode else {
            AExpr.app("runLocal", thawed.foldRight(bodyCode) { (outer, inner, element), acc -> Bind(Crossing.thaw(element, Id(outer)), inner, acc) })
        }
        val name = program.arendName(f)
        val kotlinName = "${owner?.name?.asString()?.plus(".") ?: ""}${f.name}"
        val func = elimFuel(
            name, params, resultType, signatureMode, code,
            listOf("Generated by kt2ard from Kotlin function $kotlinName: ${describeTier(program, f)}"),
            strict,
        )
        // A method of a value class without fields always gets `mkC`.
        val receiverConstant = owner?.takeIf { program.isValueClass(it) && program.fields(it).isEmpty() }?.let { program.constructorName(it) }
        val prefix = owner?.let { "${Names.sanitize(it.name.asString())}." } ?: ""
        val info = CodeFunction(
            "$prefix$name", name, kotlinName, file.name, lineOf(f) ?: 0, codeParams, resultType, code, tier, receiverConstant,
            changed = changed.map { env.vars.getValue(f.parameters[it].symbol).let(ArendPrinter::inline) },
        )
        return TranslatedFunction(func, info)
    }

    private fun describeTier(program: ProgramInfo, f: IrSimpleFunction): String {
        val effects = program.effects[f]
        val changed = effects?.mutatedParams.orEmpty().sorted().map { i ->
            val p = f.parameters[i]
            if (p == f.dispatchReceiverParameter) "this" else p.name.asString()
        }
        return when (effects?.tier) {
            0 -> when {
                f in program.usesCollections && changed.isEmpty() -> "tier 0 (changes nothing its caller can see)"
                !effects.statePassing -> "tier 0 (changes nothing)"
                changed.isEmpty() -> "tier 0, by state passing (changes only arrays it allocates)"
                else -> "tier 0, by state passing (may change ${changed.joinToString()}, and returns the new value)"
            }
            1 -> "tier 1 (changes only arrays and objects it allocates)"
            else -> "tier 2 (" + (if (changed.isEmpty()) "works on heap objects" else "may change ${changed.joinToString()}") + ")"
        }
    }

    private fun elimFuel(name: String, params: List<Pair<String, AExpr>>, result: AExpr, mode: Mode, code: AExpr, comment: List<String>, strict: Set<String> = emptySet()) =
        AFunc(name, params, AExpr.app(mode.monad, result), "fuel", listOf("0" to Id(mode.noFuel), "suc fuel" to code), comment = comment, strict = strict)

    private val scalars = setOf<Rep>(Rep.IntRep, Rep.CharRep, Rep.BoolRep)

    private fun translateClass(program: ProgramInfo, file: IrFile, c: IrClass): ClassParts {
        val name = Names.sanitize(c.name.asString())
        val funcs = mutableListOf<Slot>()
        val isValue = program.isValueClass(c)
        if (isValue) {
            // Accessors: `\func left (this : TreeNode) : Maybe TreeNode \elim this | mkTreeNode _ x _ => x`.
            val fields = program.fields(c)
            fields.forEachIndexed { i, p ->
                val pattern = fields.indices.joinToString(" ") { j -> if (j == i) "x" else "_" }
                val type = ArendPrinter.inline(program.types.rep(p.backingField!!.type).type)
                funcs += Slot.Decl(ARaw(listOf(
                    "-- Generated by kt2ard from field ${p.name.asString()} of Kotlin class ${c.name}",
                    "\\func ${Names.plain(p.name.asString())} (this : $name) : $type \\elim this",
                    "  | ${program.constructorName(c)}${if (pattern.isEmpty()) "" else " $pattern"} => x",
                )))
            }
        } else {
            // Field indices by name, for specifications (`TreeNode.left-field`).
            program.fields(c).forEachIndexed { i, p ->
                funcs += Slot.Decl(ARaw(listOf(
                    "-- Generated by kt2ard from field ${p.name.asString()} of Kotlin class ${c.name}",
                    "\\func ${Names.plain(p.name.asString())}-field : Nat => $i",
                )))
            }
            guarded(file, c) { translateConstructor(program, c) }?.let { funcs += Slot.Decl(it) }
        }
        val members = program.functionsOf(c.declarations).toSet()
        for (d in c.declarations) {
            when {
                d is IrSimpleFunction && d in members -> guarded(file, d) { translateFunction(program, file, d, c) }?.let { funcs += Slot.Function(it) }
                d is IrSimpleFunction || d is IrConstructor || d is IrAnonymousInitializer -> {}
                d is IrProperty -> checkProperty(file, d)
                else -> report(file, d, "${d::class.simpleName} in a class is not supported yet")
            }
        }
        if (isValue) {
            val fields = program.fields(c).joinToString("") { p ->
                " (${Names.plain(p.name.asString())} : ${ArendPrinter.inline(program.types.rep(p.backingField!!.type).type)})"
            }
            return ClassParts(
                name, funcs,
                listOf(
                    "Generated by kt2ard from Kotlin class ${c.name}: a value class (SUBSET.md 13.7), whose instances " +
                        "are values of this data type",
                ),
                data = "\\data $name | ${program.constructorName(c)}$fields",
            )
        }
        val fields = program.fields(c).mapIndexed { i, p -> "$i: ${p.name}" }.joinToString(", ")
        return ClassParts(name, funcs, listOf("Generated by kt2ard from Kotlin class ${c.name}: class id ${program.classIds[c]}; fields $fields"))
    }

    private fun checkProperty(file: IrFile, p: IrProperty) {
        for (accessor in listOfNotNull(p.getter, p.setter)) {
            if (accessor.origin != org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR) {
                report(file, accessor, "custom property accessors are not supported yet")
            }
        }
    }

    /**
     * The constructor `new`: allocate the object, then run the property initializers and `init`
     * blocks in declaration order, as the JVM does.
     */
    private fun translateConstructor(program: ProgramInfo, c: IrClass): AFunc {
        if (c.declarations.count { it is IrConstructor } > 1) throw Unsupported(c, "secondary constructors are not supported yet")
        val ctor = c.primaryConstructor ?: throw Unsupported(c, "class without a primary constructor")
        val names = NameSupply(program.globalNames)
        val params = mutableListOf<Pair<String, AExpr>>("fuel" to Id("Nat"))
        var env = Env(mapOf(c.thisReceiver!!.symbol to Id("this")))
        for (p in ctor.parameters) {
            val name = names.fresh(p.name.asString())
            params += name to program.types.rep(p.type).type
            env = env.withVar(p.symbol, Id(name))
        }
        val tr = FunctionTranslator(program, program.types.rep(c.defaultType).type, names)
        val steps = c.declarations.filter { it is IrAnonymousInitializer || (it is IrProperty && it.backingField?.initializer != null) }

        fun init(i: Int, env1: Env): AExpr {
            if (i == steps.size) return AExpr.Prim(PrimOp.PURE, Mode.HEAP.pure, listOf(Id("this")))
            return when (val d = steps[i]) {
                is IrProperty -> {
                    val field = program.fieldOf(d)!!
                    if (!Rep.storable(field.rep)) throw Unsupported(d, "a field of type ${d.backingField!!.type.classFqName} in a class whose instances live in the heap")
                    val initializer = d.backingField!!.initializer!!.expression
                    tr.expr(initializer, env1) { v, env2 ->
                        tr.coerceK(v, initializer.type, d.backingField!!.type, env2) { cv, env3 ->
                            Bind(AExpr.app("setField", field.rep.codec, Id("this"), Id("${field.index}"), cv), "_", init(i + 1, env3))
                        }
                    }
                }
                is IrAnonymousInitializer -> tr.stmts(d.body.statements, env1) { env2 -> init(i + 1, env2) }
                else -> error("unexpected initializer")
            }
        }
        val code = Bind(AExpr.app("newInst", Id("${program.classIds.getValue(c)}")), "this", init(0, env))
        return elimFuel(
            "new", params, Id("Ref"), Mode.HEAP, code,
            listOf("Generated by kt2ard from the constructor of Kotlin class ${c.name}(${ctor.parameters.joinToString { it.name.asString() }})"),
        )
    }

    private fun <T> guarded(file: IrFile, at: IrDeclaration, f: () -> T): T? = try {
        f()
    } catch (e: Unsupported) {
        report(file, e.element, e.message ?: "unsupported")
        null
    } catch (e: UnsupportedType) {
        report(file, at, e.message ?: "unsupported type")
        null
    }

    private fun report(file: IrFile, element: IrElement, message: String) {
        val entry = file.fileEntry
        val offset = element.startOffset.coerceAtLeast(0)
        val line = entry.getLineNumber(offset)
        val location = CompilerMessageLocation.create(file.path, line + 1, entry.getColumnNumber(offset) + 1, null)
        messageCollector.report(CompilerMessageSeverity.ERROR, "kt2ard: $message", location)
    }
}
