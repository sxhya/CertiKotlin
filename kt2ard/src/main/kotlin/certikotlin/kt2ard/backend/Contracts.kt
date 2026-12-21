package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.ARaw
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrConstKind
import org.jetbrains.kotlin.ir.expressions.IrVararg
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable

/**
 * A function's specification: `preconditions("...")` and `postconditions("...")` as the first
 * statements of its body (SnaKt's style), each condition an Arend proposition in a string.
 */
class Contract(val pre: List<String>, val post: List<String>, val line: Int)

/** A translated function's parameter (other than fuel); the receiver `this` is not part of specifications. */
class SpecParam(val name: String, val type: String, val isReceiver: Boolean)

/**
 * The specification of one translated function, and the names of the definitions generated for it.
 * [prefix] qualifies those names from outside their `\module` (`Solution.`), as generated code does.
 * A [pure] function (tier 0 or 1) is a function of values: its specification has no heaps.
 */
class FunctionSpec(
    val prefix: String,
    val name: String,
    val kotlinName: String,
    val fileName: String,
    val params: List<SpecParam>,
    val resultType: String,
    val contract: Contract,
    val pure: Boolean = false,
) {
    val function get() = prefix + name
    val specParams get() = params.filter { !it.isReceiver }
    val hasPre get() = contract.pre.isNotEmpty()
    fun ref(suffix: String) = "$prefix$name-$suffix"
}

/**
 * Reads specifications out of the IR and renders their proof obligations.
 *
 * `fun f(x: T): R` of tier 2 gets `f-pre x heap` (its preconditions, about the entry heap `heap`)
 * and `f-post x heap result heap'` (its postconditions, also about the result and the exit heap),
 * and the statement `f-contract`: for all fuel, arguments and entry heaps satisfying `f-pre`, if `f`
 * returns normally with `result` and `heap'`, then `f-post` holds. A function of tier 0 or 1 is a
 * function of values, so it gets `f-pre x` and `f-post x result`, and its contract assumes
 * `f fuel x = rOk result`. This is partial correctness: a run that throws, leaves the subset or
 * runs out of fuel promises nothing.
 *
 * The contract does not assume Kotlin's typing of the arguments (which object each reference
 * points to). Callers would have to prove it, which needs a heap invariant, and partial
 * correctness does not need it: code and specifications read the heap through the same functions,
 * and a run that finds an object of the wrong kind does not return normally.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
object Contracts {
    const val SPEC_PACKAGE = "certikotlin.spec"
    private const val PRE = "$SPEC_PACKAGE.preconditions"
    private const val POST = "$SPEC_PACKAGE.postconditions"
    private const val DEFINITIONS = "$SPEC_PACKAGE.ArendDefinitions"

    fun isSpecCall(s: IrStatement): Boolean =
        s is IrCall && s.symbol.owner.fqNameWhenAvailable?.asString().let { it == PRE || it == POST }

    /** Splits the leading specification calls off a function body. */
    fun split(file: IrFile, statements: List<IrStatement>): Pair<Contract?, List<IrStatement>> {
        val specs = statements.takeWhile(::isSpecCall).map { it as IrCall }
        if (specs.isEmpty()) return null to statements
        val pre = mutableListOf<String>()
        val post = mutableListOf<String>()
        for (call in specs) {
            val target = if (call.symbol.owner.fqNameWhenAvailable?.asString() == PRE) pre else post
            if (target === pre && post.isNotEmpty()) throw Unsupported(call, "preconditions must come before postconditions")
            target += strings(call)
        }
        val line = file.fileEntry.getLineNumber(specs.first().startOffset) + 1
        return Contract(pre, post, line) to statements.drop(specs.size)
    }

    private fun strings(call: IrCall): List<String> {
        val vararg = call.arguments.singleOrNull() as? IrVararg ?: return emptyList()
        return vararg.elements.map { e -> constant(e) ?: throw Unsupported(call, "specifications must be string constants (no templates)") }
    }

    /** A string constant, or `"""...""".trimIndent()` of one. */
    private fun constant(e: org.jetbrains.kotlin.ir.IrElement): String? = when {
        e is IrConst && e.kind == IrConstKind.String -> e.value as String
        e is IrCall && e.symbol.owner.fqNameWhenAvailable?.asString() == "kotlin.text.trimIndent" ->
            e.arguments.singleOrNull()?.let(::constant)?.trimIndent()
        else -> null
    }

    /** The text of the file's `@file:ArendDefinitions("...")`, if any. */
    fun definitions(file: IrFile): String? =
        file.annotations.firstOrNull { it.type.classFqName?.asString() == DEFINITIONS }
            ?.let { (it.arguments[0] as? IrConst)?.value as? String }
            ?.trimIndent()

    private fun condition(conditions: List<String>): String {
        fun prop(text: String) = text.trim().replace("\n", "\n    ")
        return when (conditions.size) {
            0 -> "\\Sigma"
            1 -> prop(conditions.single())
            else -> "\\Sigma " + conditions.joinToString(" ") { "(" + prop(it) + ")" }
        }
    }

    /** `f-pre` (if there are preconditions), `f-post` and `f-contract`. */
    fun specification(spec: FunctionSpec): List<ARaw> {
        val c = spec.contract
        val specBinders = spec.specParams.joinToString("") { " (${it.name} : ${it.type})" }
        val specArgs = spec.specParams.joinToString("") { " ${it.name}" }
        val decls = mutableListOf<ARaw>()
        val heap = if (spec.pure) "" else " heap"
        if (spec.hasPre) {
            decls += ARaw(listOf(
                "-- Preconditions of ${spec.kotlinName} (${spec.fileName}:${c.line})" + (if (spec.pure) "." else ", about the entry heap `heap`."),
                "\\func ${spec.name}-pre$specBinders${if (spec.pure) "" else " (heap : Heap)"} : \\Type =>",
            ) + ("  " + condition(c.pre)).lines())
        }
        decls += ARaw(listOf(
            "-- Postconditions of ${spec.kotlinName} (${spec.fileName}:${c.line}), about its `result`" + (if (spec.pure) "." else " and the exit heap `heap'`."),
            "\\func ${spec.name}-post$specBinders${if (spec.pure) "" else " (heap : Heap)"} (result : ${spec.resultType})${if (spec.pure) "" else " (heap' : Heap)"} : \\Type =>",
        ) + ("  " + condition(c.post)).lines())

        val lines = mutableListOf<String>()
        lines += "-- Contract of ${spec.kotlinName}: a normal return from " + (if (spec.pure) "arguments" else "a state") + " satisfying the preconditions satisfies"
        lines += "-- the postconditions. Prove it as a term of this type."
        lines += "\\func ${spec.name}-contract : \\Type =>"
        lines += "  \\Pi (fuel : Nat)" + spec.params.joinToString("") { " (${it.name} : ${it.type})" } + (if (spec.pure) "" else " (heap : Heap)")
        if (spec.hasPre) lines += "      (pre : ${spec.ref("pre")}$specArgs$heap)"
        lines += "      {result : ${spec.resultType}}" + (if (spec.pure) "" else " {heap' : Heap}")
        val args = (listOf("fuel") + spec.params.map { it.name } + listOfNotNull("heap".takeIf { !spec.pure })).joinToString(" ")
        lines += "      (returns : ${spec.function} $args = " + (if (spec.pure) "rOk result)" else "ok result heap')")
        lines += "  -> ${spec.ref("post")}$specArgs$heap result" + (if (spec.pure) "" else " heap'")
        decls += ARaw(lines)
        return decls
    }
}
