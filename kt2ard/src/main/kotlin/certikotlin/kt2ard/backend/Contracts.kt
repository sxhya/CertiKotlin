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

/** One parameter of a function, as the obligation binds it. */
class ObligationParam(val name: String, val type: String, val rep: Rep?)

/**
 * Reads specifications out of the IR and renders their proof obligations.
 *
 * The obligation of `fun f(x: T): R` is a `\func f-contract` stating: for all fuel, arguments and
 * entry heap `heap` satisfying Kotlin's typing and the preconditions, if `f` returns normally with
 * `result` and exit heap `heap'`, the postconditions hold. Its body is the goal `{?}`. This is
 * partial correctness: a run that throws or runs out of fuel promises nothing.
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

    /**
     * Facts Kotlin's type system guarantees about a parameter's object, which the heap model only
     * knows from a heap invariant that is not proved yet (AREND_PLAN §3.8). They are assumed.
     */
    private fun typing(param: ObligationParam, classIds: Map<org.jetbrains.kotlin.ir.declarations.IrClass, Int>): String? {
        fun ofRef(r: String, kind: RefKind): String = when (kind) {
            is RefKind.Array -> "isArrayOf heap $r ${kind.element.arendKind}"
            is RefKind.UserClass -> "isInstanceOf heap $r ${classIds.getValue(kind.irClass)}"
        }
        return when (val rep = param.rep) {
            is Rep.RefRep -> ofRef(param.name, rep.kind)
            is Rep.NullableRep -> (rep.base as? Rep.RefRep)?.let { "maybe true (\\lam r => ${ofRef("r", it.kind)}) ${param.name}" }
            else -> null
        }
    }

    fun obligation(
        name: String,
        function: String,
        kotlinName: String,
        fileName: String,
        params: List<ObligationParam>,
        resultType: String,
        contract: Contract,
        classIds: Map<org.jetbrains.kotlin.ir.declarations.IrClass, Int>,
    ): ARaw {
        fun prop(text: String) = "(" + text.trim().replace("\n", "\n    ") + ")"
        val lines = mutableListOf<String>()
        lines += "-- Contract of $kotlinName ($fileName:${contract.line}). Replace {?} with a proof."
        lines += "\\func $name (fuel : Nat) " + params.joinToString(" ") { "(${it.name} : ${it.type})" } + " (heap : Heap)"
        for (p in params) typing(p, classIds)?.let { lines += "  (${p.name}-typed : $it)" }
        contract.pre.forEachIndexed { i, text -> lines += "  (pre${i + 1} : ${prop(text)})" }
        lines += "  {result : $resultType} {heap' : Heap}"
        val args = (listOf("fuel") + params.map { it.name } + "heap").joinToString(" ")
        lines += "  (returns : $function $args = ok result heap')"
        val post = contract.post.map(::prop)
        lines += "  : " + if (post.size == 1) post.single() else "\\Sigma " + post.joinToString(" ")
        lines += "  => {?}"
        return ARaw(lines.flatMap { it.split("\n") })
    }
}
