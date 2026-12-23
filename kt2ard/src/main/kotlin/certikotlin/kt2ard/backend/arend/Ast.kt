package certikotlin.kt2ard.backend.arend

/**
 * The fragment of Arend's expression syntax that generated code uses, and its printer.
 *
 * Generated code is in continuation-passing style, so expressions nest deeply to the right
 * (`m >>= \lam x => ...`, `\let ... \in ...`, `\case`). The printer lays those out one step per
 * line at a constant indentation, and keeps everything else on one line.
 */
sealed interface AExpr {
    /** An identifier, a literal, or any other atom printed as is. */
    data class Id(val text: String) : AExpr

    data class App(val head: AExpr, val args: List<AExpr>) : AExpr

    /** `{e}`: an explicit argument for an implicit parameter. */
    data class Implicit(val arg: AExpr) : AExpr

    data class Lam(val params: List<String>, val body: AExpr) : AExpr

    /** `\let name (p : T)... : type => value \in body`, or `\let!` when [strict]. */
    data class Let(
        val strict: Boolean,
        val name: String,
        val params: List<Pair<String, AExpr>>,
        val type: AExpr?,
        val value: AExpr,
        val body: AExpr,
    ) : AExpr

    data class Case(val scrutinee: AExpr, val clauses: List<Pair<String, AExpr>>) : AExpr

    data class Tuple(val items: List<AExpr>) : AExpr

    /** `e.i`, 1-based as in Arend. */
    data class Proj(val tuple: AExpr, val index: Int) : AExpr

    /** `m >>= \lam x => k`, or with another bind operator [op] (`>>=R` for `Result`). */
    data class Bind(val m: AExpr, val x: String, val k: AExpr, val op: String = ">>=") : AExpr

    data class Sigma(val types: List<AExpr>) : AExpr

    /**
     * [e], marked as coming from Kotlin source line [line]. It prints as [e]; proof-goal
     * generation names goals after the lines of returns, conditions and calls.
     */
    data class At(val line: Int, val e: AExpr) : AExpr

    /**
     * A call of a translated function, `function fuel args`, or of a class's constructor `C.new`
     * when [constructor]. It prints as an application; proof-goal generation follows the calls.
     */
    data class Call(val function: String, val fuel: AExpr, val args: List<AExpr>, val constructor: Boolean = false) : AExpr

    /** A jump to the join point [join] (bound by a non-strict [Let]), `join args`. */
    data class Jump(val join: String, val args: List<AExpr>) : AExpr

    /**
     * An application of the kotlin-shared combinator [op], named [name] in the mode of the code
     * (`pure` or `pureR`, ...). It prints as an application; proof-goal generation steps through it.
     */
    data class Prim(val op: PrimOp, val name: String, val args: List<AExpr>) : AExpr

    /** The path type `lhs = rhs`, in goals and proofs. */
    data class Eq(val lhs: AExpr, val rhs: AExpr) : AExpr

    companion object {
        fun id(text: String) = Id(text)
        fun app(head: String, vararg args: AExpr) = App(Id(head), args.toList())
        val unit = Id("()")
    }
}

/** The kotlin-shared combinators that proof-goal generation recognises in generated code. */
enum class PrimOp {
    /** `if c t e` (kotlin-shared's `if`, not `\case`), in both modes. */
    IF,
    /** `pure {R} v`, `pureR {R} v`: a normal return. */
    PURE,
    /** `fail r`, `failR r`: the run leaves the subset. */
    FAIL,
    /** `throw e`, `throwR e`. */
    THROW,
    /** `noFuel`, `noFuelR`. */
    NO_FUEL,
    /** `smartCast m`, `smartCastR m`: a smart cast that the compiler has checked. */
    SMART_CAST,
    /** `notNull m`, `notNullR m`: `!!`. */
    NOT_NULL,
    /** `getField codec ref index`, a field read in heap code. */
    GET_FIELD,
    /** `loop {S} {R} fuel init (\lam s again => body)`, `loopR`: a `while` loop. */
    LOOP,
    /**
     * `forProgression {S} {R} fuel first more last step init (\lam i s again => body) (\lam s => exit)`,
     * `forProgressionR`: a `for` loop over an `Int` progression.
     */
    FOR,
    /** `forElements {S} {R} xs init (\lam x s again => body) (\lam s => exit)`, `forElementsR`: a `for` loop over a list. */
    FOR_ELEMENTS,
}

/** A declaration in a generated module. */
sealed interface ADecl

/** Arend text copied as is: specifications and their obligations, which kt2ard does not parse. */
data class ARaw(val lines: List<String>) : ADecl

/** A `\func`, either defined by elimination on [elimParam] (as every translated function is) or by [body]. */
data class AFunc(
    val name: String,
    val params: List<Pair<String, AExpr>>,
    val resultType: AExpr,
    val elimParam: String?,
    val clauses: List<Pair<String, AExpr>>,
    val body: AExpr? = null,
    val comment: List<String> = emptyList(),
    /** The parameters that are evaluated before the call (`\strict`). */
    val strict: Set<String> = emptySet(),
) : ADecl

/**
 * A `\module Name \where { ... }` block, used for each Kotlin class, or with [data] the data type
 * `\data Name | ...` of a value class with the block as its `\where`.
 */
data class AModuleBlock(val name: String, val decls: List<ADecl>, val comment: List<String> = emptyList(), val data: String? = null)

class ArendPrinter {
    private val out = StringBuilder()

    fun line(text: String = "", indent: Int = 0) {
        if (text.isNotEmpty()) out.append("  ".repeat(indent)).append(text)
        out.append('\n')
    }

    fun func(f: AFunc, indent: Int = 0) {
        for (c in f.comment) line("-- $c", indent)
        val params = f.params.joinToString("") { (n, t) -> " (${if (n in f.strict) "\\strict " else ""}$n : ${inline(t)})" }
        if (f.body != null) {
            line("\\func ${f.name}$params : ${inline(f.resultType)} =>", indent)
            block(f.body, indent + 1)
            return
        }
        line("\\func ${f.name}$params : ${inline(f.resultType)} \\elim ${f.elimParam}", indent)
        for ((pattern, body) in f.clauses) {
            if (isFlat(body)) {
                line("| $pattern => ${inline(body)}", indent + 1)
            } else {
                line("| $pattern =>", indent + 1)
                block(body, indent + 2)
            }
        }
    }

    fun decl(d: ADecl, indent: Int = 0) = when (d) {
        is AFunc -> func(d, indent)
        is ARaw -> d.lines.forEach { line(it, indent) }
    }

    fun module(m: AModuleBlock) {
        for (c in m.comment) line("-- $c")
        if (m.data == null) {
            line("\\module ${m.name} \\where {")
            m.decls.forEachIndexed { i, d ->
                if (i > 0) line()
                decl(d, 1)
            }
            line("}")
            return
        }
        line(m.data)
        if (m.decls.isEmpty()) return
        line("\\where {", 1)
        m.decls.forEachIndexed { i, d ->
            if (i > 0) line()
            decl(d, 2)
        }
        line("}", 1)
    }

    override fun toString(): String = out.toString()

    /** Prints [e] starting on a fresh line at [indent]. */
    private fun block(e: AExpr, indent: Int) {
        val lines = render(e)
        for (l in lines) line(l.text, indent + l.indent)
    }

    private data class Line(val indent: Int, val text: String)

    /** Renders [e] into lines relative to indentation 0. */
    private fun render(e0: AExpr): List<Line> {
        val e = lower(e0)
        if (isFlat(e)) return listOf(Line(0, inline(e)))
        return when (e) {
            is AExpr.At -> render(e.e)
            is AExpr.Bind -> {
                // The lambda is parenthesised: Arend's ANTLR parser takes exponential time on
                // unparenthesised `m >>= \lam x => ...` chains (over 60 s at depth 20).
                val head = render(e.m)
                appendTail(head, " ${e.op} (\\lam ${e.x} =>") + appendTail(render(e.k), ")")
            }
            is AExpr.Let -> {
                val kw = if (e.strict) "\\let!" else "\\let"
                val params = e.params.joinToString("") { (n, t) -> " ($n : ${inline(t)})" }
                val type = e.type?.let { " : ${inline(it)}" } ?: ""
                val value = render(e.value)
                val header = "$kw ${e.name}$params$type =>"
                val valueLines = if (value.size == 1 && isFlat(e.value)) {
                    listOf(Line(0, "$header ${value[0].text}"))
                } else {
                    listOf(Line(0, header)) + value.map { it.copy(indent = it.indent + 1) }
                }
                appendTail(valueLines, " \\in") + render(e.body)
            }
            is AExpr.Case -> {
                val result = mutableListOf(Line(0, "\\case ${inline(e.scrutinee)} \\with {"))
                for ((pattern, body) in e.clauses) {
                    val b = render(body)
                    if (b.size == 1) {
                        result += Line(1, "| $pattern => ${b[0].text}")
                    } else {
                        result += Line(1, "| $pattern =>")
                        result += b.map { it.copy(indent = it.indent + 2) }
                    }
                }
                result += Line(0, "}")
                result
            }
            is AExpr.Lam -> {
                val body = render(e.body)
                listOf(Line(0, "\\lam ${e.params.joinToString(" ")} =>")) + body.map { it.copy(indent = it.indent + 1) }
            }
            is AExpr.App -> {
                // Flat arguments stay on the head line; each complex argument is parenthesised on
                // its own lines.
                val result = mutableListOf<Line>()
                var current = atom(e.head)
                for (arg in e.args) {
                    if (isFlat(arg)) {
                        current += " " + atom(arg)
                    } else {
                        val argLines = render(arg)
                        result += Line(0, "$current (")
                        result += argLines.map { it.copy(indent = it.indent + 1) }
                        current = ")"
                    }
                }
                result += Line(0, current)
                result
            }
            else -> listOf(Line(0, inline(e)))
        }
    }

    private fun appendTail(lines: List<Line>, tail: String): List<Line> =
        lines.dropLast(1) + lines.last().let { it.copy(text = it.text + tail) }

    companion object {
        /** The application a [AExpr.Call], [AExpr.Jump] or [AExpr.Prim] prints as; other expressions as they are. */
        fun lower(e: AExpr): AExpr = when (e) {
            is AExpr.Call -> AExpr.App(AExpr.Id(e.function), listOf(e.fuel) + e.args)
            is AExpr.Jump -> if (e.args.isEmpty()) AExpr.Id(e.join) else AExpr.App(AExpr.Id(e.join), e.args)
            is AExpr.Prim -> if (e.args.isEmpty()) AExpr.Id(e.name) else AExpr.App(AExpr.Id(e.name), e.args)
            else -> e
        }

        fun isFlat(e: AExpr): Boolean = when (e) {
            is AExpr.Id -> true
            is AExpr.Implicit -> isFlat(e.arg)
            is AExpr.App -> isFlat(e.head) && e.args.all(::isFlat)
            is AExpr.Tuple -> e.items.all(::isFlat)
            is AExpr.Proj -> isFlat(e.tuple)
            is AExpr.Sigma -> e.types.all(::isFlat)
            is AExpr.At -> isFlat(e.e)
            is AExpr.Lam, is AExpr.Let, is AExpr.Case, is AExpr.Bind -> false
            is AExpr.Call, is AExpr.Jump, is AExpr.Prim -> isFlat(lower(e))
            is AExpr.Eq -> isFlat(e.lhs) && isFlat(e.rhs)
        }

        /** One-line rendering of a flat expression. */
        fun inline(e: AExpr): String = when (e) {
            is AExpr.Id -> e.text
            is AExpr.Implicit -> "{${inline(e.arg)}}"
            is AExpr.App -> if (e.args.isEmpty()) inline(e.head) else (listOf(atom(e.head)) + e.args.map(::atom)).joinToString(" ")
            is AExpr.Tuple -> e.items.joinToString(", ", "(", ")") { inline(it) }
            is AExpr.Proj -> "${atom(e.tuple)}.${e.index}"
            is AExpr.Sigma -> if (e.types.isEmpty()) "\\Sigma" else "\\Sigma " + e.types.joinToString(" ") { atom(it) }
            is AExpr.Lam -> "\\lam ${e.params.joinToString(" ")} => ${inline(e.body)}"
            is AExpr.Bind -> "${inline(e.m)} ${e.op} (\\lam ${e.x} => ${inline(e.k)})"
            is AExpr.At -> inline(e.e)
            is AExpr.Let -> error("not flat")
            is AExpr.Case -> error("not flat")
            is AExpr.Call, is AExpr.Jump, is AExpr.Prim -> inline(lower(e))
            is AExpr.Eq -> "${inline(e.lhs)} = ${inline(e.rhs)}"
        }

        private fun atom(e: AExpr): String = when (e) {
            is AExpr.Id, is AExpr.Tuple, is AExpr.Implicit -> inline(e)
            // `KM (\Sigma)`: a bare `\Sigma` cannot be an argument.
            is AExpr.Sigma -> "(${inline(e)})"
            is AExpr.App -> if (e.args.isEmpty()) atom(e.head) else "(${inline(e)})"
            is AExpr.Proj -> inline(e)
            is AExpr.At -> atom(e.e)
            is AExpr.Call, is AExpr.Jump, is AExpr.Prim -> atom(lower(e))
            else -> "(${inline(e)})"
        }
    }
}
