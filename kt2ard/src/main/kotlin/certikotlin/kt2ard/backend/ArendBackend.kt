package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import certikotlin.kt2ard.backend.arend.AExpr.Bind
import certikotlin.kt2ard.backend.arend.AExpr.Id
import certikotlin.kt2ard.backend.arend.ADecl
import certikotlin.kt2ard.backend.arend.AFunc
import certikotlin.kt2ard.backend.arend.ARaw
import certikotlin.kt2ard.backend.arend.AModuleBlock
import certikotlin.kt2ard.backend.arend.ArendPrinter
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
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
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.isFakeOverride
import org.jetbrains.kotlin.ir.util.primaryConstructor

/**
 * Translates the IR of a Kotlin module into Arend, one module per Kotlin source file.
 *
 * Kotlin file `Solution.kt` in package `problems.p001_three_sum` becomes the Arend module
 * `problems.p001_three_sum.Solution`, the same layout kotlinc uses for class files. Top-level
 * functions become top-level `\func`s; each class becomes a `\module` holding its constructor
 * `new` and its member functions. The generated code imports `kotlin-shared`.
 *
 * Every generated function takes `fuel : Nat` first and eliminates it (AREND_PLAN §3.5). A
 * construct outside the subset is a compile error at its source position, and then nothing is
 * written.
 *
 * Translation runs in two passes: every function is translated first, and then functions with
 * contracts get their specification, and where [Goals] supports their code, proof goals and the
 * proof of the contract from them. Those need the whole program: which callees have contracts,
 * and which leave the heap unchanged.
 */
// The backend only sees IR after fir2ir has finished, so reading declaration lists is safe.
@OptIn(UnsafeDuringIrConstructionAPI::class)
class ArendBackend(private val messageCollector: MessageCollector) {
    private val libraryImports = listOf("Kt.Base", "Kt.Int32", "Kt.Heap", "Kt.Control", "Kt.Stdlib")

    /** A translated function; [goal] is set when it has a contract. */
    private class TranslatedFunction(val func: AFunc, val spec: FunctionSpec?, val goal: GoalFunction?)

    /** A declaration of a module, or a translated function whose specification decls come later. */
    private sealed interface Slot {
        class Decl(val decl: ADecl) : Slot
        class Function(val fn: TranslatedFunction) : Slot
    }

    private class ClassParts(val name: String, val slots: List<Slot>, val comment: List<String>)

    private class FileParts(
        val file: IrFile,
        val top: List<Slot>,
        val classes: List<ClassParts>,
        val referenced: Set<IrFile>,
    ) {
        val functions get() = (top + classes.flatMap { it.slots }).filterIsInstance<Slot.Function>().map { it.fn }
    }

    fun generate(module: IrModuleFragment): List<ArendModule> {
        val program = ProgramInfo(module)
        val parts = program.files.map { collectFile(program, it) }
        val goals = Goals(parts.flatMap { it.functions }.mapNotNull { it.goal })
        val modules = parts.map { printFile(program, it, goals) }
        for ((name, clashing) in modules.groupBy { it.name }) {
            if (clashing.size > 1) {
                messageCollector.report(
                    CompilerMessageSeverity.ERROR,
                    "${clashing.size} Kotlin files would generate the same Arend module '$name'. " +
                        "Rename the files or move them to different packages.",
                )
            }
        }
        return modules
    }

    private fun collectFile(program: ProgramInfo, file: IrFile): FileParts {
        program.referencedFiles.clear()
        val funcs = program.functionsOf(file.declarations).mapNotNull { f ->
            guarded(file, f) { translateFunction(program, file, f, null) }?.let { Slot.Function(it) }
        }
        val classes = file.declarations.filterIsInstance<IrClass>().map { translateClass(program, file, it) }
        for (d in file.declarations) {
            if (d !is IrSimpleFunction && d !is IrClass) report(file, d, "top-level ${d::class.simpleName} is not supported yet")
        }
        return FileParts(file, funcs, classes, program.referencedFiles.toSet())
    }

    /** The declarations a slot stands for: a function is followed by its specification, frame lemma, goals and their proof. */
    private fun expand(slot: Slot, goals: Goals): List<ADecl> = when (slot) {
        is Slot.Decl -> listOf(slot.decl)
        is Slot.Function -> {
            val fn = slot.fn
            val spec = fn.spec
            if (spec == null) listOf(fn.func) else {
                val generated = when (val r = goals.generate(fn.goal!!)) {
                    is GoalResult.Generated -> r.decls
                    is GoalResult.Skipped -> {
                        messageCollector.report(
                            CompilerMessageSeverity.WARNING,
                            "kt2ard: no proof goals for ${spec.kotlinName}: ${r.reason}. Its contract is a single obligation.",
                        )
                        emptyList()
                    }
                }
                listOf(fn.func) + Contracts.specification(spec) + listOfNotNull(goals.frames[spec.function]) + generated
            }
        }
    }

    private fun printFile(program: ProgramInfo, parts: FileParts, goals: Goals): ArendModule {
        val file = parts.file
        val top = parts.top.flatMap { expand(it, goals) }
        val classes = parts.classes.map { c -> AModuleBlock(c.name, c.slots.flatMap { expand(it, goals) }, c.comment) }
        val all = top + classes.flatMap { it.decls }
        val definitions = Contracts.definitions(file)
        val hasSpecs = definitions != null || parts.functions.any { it.spec != null }
        val hasProofs = all.any { it is ARaw && it.lines.any { l -> Regex("""^\\func \S+-(frame|sound) """).containsMatchIn(l) } }

        val printer = ArendPrinter()
        printer.line("-- Generated by kt2ard from ${file.name} in package ${file.packageFqName.asString().ifEmpty { "<root>" }}. Do not edit.")
        printer.line()
        val imports = libraryImports + listOfNotNull("Kt.Spec".takeIf { hasSpecs }, "Kt.Lemmas".takeIf { hasProofs })
        for (import in imports) printer.line("\\import $import")
        for (other in parts.referenced - file) printer.line("\\import ${program.modulePath(other).joinToString(".")}")
        if (definitions != null) {
            printer.line()
            printer.line("-- Specification definitions from @file:ArendDefinitions in ${file.name}.")
            definitions.lines().forEach { printer.line(it) }
        }
        for (d in top) {
            printer.line()
            printer.decl(d)
        }
        for (c in classes) {
            printer.line()
            printer.module(c)
        }
        return ArendModule(program.modulePath(file), printer.toString())
    }

    private fun translateFunction(program: ProgramInfo, file: IrFile, f: IrSimpleFunction, owner: IrClass?): TranslatedFunction {
        val names = NameSupply()
        val params = mutableListOf<Pair<String, AExpr>>("fuel" to Id("Nat"))
        val specParams = mutableListOf<SpecParam>()
        var env = Env(emptyMap())
        for (p in f.parameters) {
            val isReceiver = p == f.dispatchReceiverParameter
            val name = if (isReceiver) "this" else names.fresh(p.name.asString())
            val rep = program.types.rep(p.type)
            params += name to rep.type
            specParams += SpecParam(name, ArendPrinter.inline(rep.type), isReceiver)
            env = env.withVar(p.symbol, Id(name))
        }
        val entry = file.fileEntry
        val lineOf = { e: IrElement -> if (e.startOffset < 0) null else entry.getLineNumber(e.startOffset) + 1 }
        val tr = FunctionTranslator(program, f.returnType, names, lineOf = lineOf)
        val resultType = program.types.rep(f.returnType).type
        // `pure {R}`: Arend does not propagate the expected result type through `>>=`, so a bare
        // `pure 0` would be typed at `Nat`.
        env = env.copy(returns = mapOf(f.symbol to { v, t, envAtReturn ->
            tr.coerceK(v, t, f.returnType, envAtReturn) { cv, _ -> AExpr.App(Id("pure"), listOf(AExpr.Implicit(resultType), cv)) }
        }))
        val body = when (val body = f.body) {
            is IrBlockBody -> body.statements
            is IrExpressionBody -> listOf(body.expression)
            else -> throw Unsupported(f, "function without a body")
        }
        val (contract, statements) = Contracts.split(file, body)
        val isUnit = f.returnType.classFqName?.asString() == "kotlin.Unit"
        val code = tr.stmts(statements, env) { _ ->
            if (isUnit) AExpr.app("pure", AExpr.unit) else AExpr.app("fail", Id("unreachable"))
        }
        val name = program.arendName(f)
        val kotlinName = "${owner?.name?.asString()?.plus(".") ?: ""}${f.name}"
        val func = elimFuel(name, params, resultType, code, listOf(kotlinName))
        if (contract == null) return TranslatedFunction(func, null, null)
        if (contract.post.isEmpty()) {
            messageCollector.report(CompilerMessageSeverity.WARNING, "kt2ard: $kotlinName has preconditions but no postconditions, so no obligation")
            return TranslatedFunction(func, null, null)
        }
        val prefix = owner?.let { "${Names.sanitize(it.name.asString())}." } ?: ""
        val spec = FunctionSpec(prefix, name, kotlinName, file.name, specParams, ArendPrinter.inline(resultType), contract)
        return TranslatedFunction(func, spec, GoalFunction(spec, params.drop(1).map { it.second }, resultType, code))
    }

    private fun elimFuel(name: String, params: List<Pair<String, AExpr>>, result: AExpr, code: AExpr, comment: List<String>) =
        AFunc(name, params, AExpr.app("KM", result), "fuel", listOf("0" to Id("noFuel"), "suc fuel" to code), comment = comment)

    private fun translateClass(program: ProgramInfo, file: IrFile, c: IrClass): ClassParts {
        val name = Names.sanitize(c.name.asString())
        val funcs = mutableListOf<Slot>()
        // Field indices by name, for specifications (`TreeNode.left-field`).
        program.fields(c).forEachIndexed { i, p -> funcs += Slot.Decl(ARaw(listOf("\\func ${Names.plain(p.name.asString())}-field : Nat => $i"))) }
        guarded(file, c) { translateConstructor(program, c) }?.let { funcs += Slot.Decl(it) }
        for (d in c.declarations) {
            when {
                d is IrSimpleFunction && !d.isFakeOverride -> guarded(file, d) { translateFunction(program, file, d, c) }?.let { funcs += Slot.Function(it) }
                d is IrSimpleFunction || d is IrConstructor || d is IrAnonymousInitializer -> {}
                d is IrProperty -> checkProperty(file, d)
                else -> report(file, d, "${d::class.simpleName} in a class is not supported yet")
            }
        }
        val fields = program.fields(c).mapIndexed { i, p -> "$i: ${p.name}" }.joinToString(", ")
        return ClassParts(name, funcs, listOf("class ${c.name}: class id ${program.classIds[c]}; fields $fields"))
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
        val names = NameSupply()
        val params = mutableListOf<Pair<String, AExpr>>("fuel" to Id("Nat"))
        var env = Env(mapOf(c.thisReceiver!!.symbol to Id("this")))
        for (p in ctor.parameters) {
            val name = names.fresh(p.name.asString())
            params += name to program.types.rep(p.type).type
            env = env.withVar(p.symbol, Id(name))
        }
        val tr = FunctionTranslator(program, c.defaultType, names)
        val steps = c.declarations.filter { it is IrAnonymousInitializer || (it is IrProperty && it.backingField?.initializer != null) }

        fun init(i: Int, env1: Env): AExpr {
            if (i == steps.size) return AExpr.app("pure", Id("this"))
            return when (val d = steps[i]) {
                is IrProperty -> {
                    val field = program.fieldOf(d)!!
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
        return elimFuel("new", params, Id("Ref"), code, listOf("constructor ${c.name}(${ctor.parameters.joinToString { it.name.asString() }})"))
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
