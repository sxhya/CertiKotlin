package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import certikotlin.kt2ard.backend.arend.ARaw
import certikotlin.kt2ard.backend.arend.ArendPrinter
import java.io.File

/** A parameter of a translated function, after `fuel`. */
class Param(val name: String, val type: AExpr, val isReceiver: Boolean)

/** A translated function, as views, contracts and goal generation see it. */
class CodeFunction(
    /** The function as generated code refers to it: `Solution.isValidBST`, or `f` at top level. */
    val function: String,
    /** Its name in its container: `isValidBST'2` for the second overload. */
    val name: String,
    val kotlinName: String,
    val fileName: String,
    /** The line of its declaration in [fileName]. */
    val line: Int,
    /** The parameters after `fuel`, the receiver first if there is one. */
    val params: List<Param>,
    val resultType: AExpr,
    /** The body: the code after `| suc fuel =>`. */
    val code: AExpr,
    /** The effect tier ([Effects]): 0 and 1 are functions of values to a `Result`, 2 of the heap. */
    val tier: Int,
    /**
     * The receiver of a method of a value class without fields, which is always `mkC`: views,
     * contracts and goals pass it themselves rather than quantify over it.
     */
    val receiverConstant: String?,
    /** The contract the file's specification gives this function, if any. */
    val contract: Contract? = null,
    /** The array parameters whose new values the function returns with its result (state passing, [Ownership]). */
    val changed: List<String> = emptyList(),
) {
    /** This function with the contract [c]. */
    fun withContract(c: Contract) =
        CodeFunction(function, name, kotlinName, fileName, line, params, resultType, code, tier, receiverConstant, c, changed)

    /** The Kotlin name, with the Arend name of an overload: `Solution.isValidBST (isValidBST'2)`. */
    val displayName get() = if (name == Names.sanitize(kotlinName.substringAfterLast('.'))) kotlinName else "$kotlinName ($name)"

    val pure get() = tier < 2

    /** With [changed] arrays, whether the result also has a value: a `Unit` function returns only the arrays. */
    val returnsValue get() = ((resultType as? AExpr.Sigma)?.types?.size ?: 1) > changed.size

    /** `Solution.` for a member of `Solution`, nothing at top level. */
    val prefix get() = function.removeSuffix(name)

    /** A definition generated next to the function, in its container: `Solution.isValidBST-returns`. */
    fun ref(suffix: String) = "$function-$suffix"

    /** The parameters of the view and the contract: all but a constant receiver. */
    val viewParams get() = params.filter { !(it.isReceiver && receiverConstant != null) }

    /** The parameters of `-pre` and `-post`: all but the receiver. */
    val specParams get() = params.filter { !it.isReceiver }

    /** The arguments of the function after `fuel`, with a constant receiver filled in. */
    fun codeArgs(): List<AExpr> = params.map { if (it.isReceiver && receiverConstant != null) AExpr.Id(receiverConstant) else AExpr.Id(it.name) }

    /** Of the arguments [values] of a call (after `fuel`), those the view takes. */
    fun viewArgs(values: List<AExpr>): List<AExpr> = params.zip(values).filter { (p, _) -> !(p.isReceiver && receiverConstant != null) }.map { it.second }

    /** Of the arguments [values] of a call (after `fuel`), those `-pre` and `-post` take. */
    fun specArgs(values: List<AExpr>): List<AExpr> = params.zip(values).filter { (p, _) -> !p.isReceiver }.map { it.second }
}

/**
 * A function's contract: the specification module [specModule] defines `f-post`, `f-pre` if
 * [hasPre], and `f-measure` if [hasMeasure], which asks for a proof that `f` returns.
 */
class Contract(val hasPre: Boolean, val specModule: String, val hasMeasure: Boolean = false)

/**
 * A specification file: an Arend module, written by hand, that imports the generated module of one
 * Kotlin file and states what its functions should do.
 *
 * kt2ard reads only which contracts it defines ([ArendSource]): a function `f` of that Kotlin file
 * has a contract when the specification defines `f-post` at top level (by `\func`, `\data` or any
 * other kind of definition), and its precondition is `f-pre` if there is one. With `f-measure` too,
 * `f` must also be shown to return. Everything else in it (definitions, statements to prove) is
 * left to Arend. kt2ard copies the file into the output next to the generated module, so that the
 * generated goals can import it.
 */
class SpecFile(val file: File) {
    val text: String = file.readText()

    private val source = ArendSource(text)

    /** The name of its module: the file name without `.ard`. */
    val moduleName: String = file.nameWithoutExtension

    /** The modules it imports, in order. */
    val imports: List<String> = source.imports

    private fun conditions(kind: String, topLevel: Boolean) = source.definitions
        .filter { it.topLevel == topLevel && it.keyword != "\\module" && it.keyword != "\\use" && it.name.endsWith("-$kind") }

    /** Functions with a precondition, by their Arend names. */
    val pres: Set<String> = conditions("pre", true).map { it.name.removeSuffix("-pre") }.toSet()

    /** Functions with a postcondition, by their Arend names. */
    val posts: Set<String> = conditions("post", true).map { it.name.removeSuffix("-post") }.toSet()

    /** Functions with a measure (`f-measure`), whose termination is then to be proved. */
    val measures: Set<String> = conditions("measure", true).map { it.name.removeSuffix("-measure") }.toSet()

    /** Conditions defined inside other definitions (in `\where` blocks), which generated code does not see. */
    val nestedConditions: List<ArendSource.Definition> =
        listOf("pre", "post", "measure").flatMap { conditions(it, false) }.sortedBy { it.line }
}

/**
 * The definitions that tie generated code to specifications.
 *
 * Next to every function `f` of a file with a specification, the generated module gets the *views*
 * `f-returns-in n x result`, "`f(x)` returns `result` with at most `n` nested calls and loop
 * iterations", and `f-returns x result`, the same for some `n`. Tier 2 functions run on the heap,
 * so theirs also take the heaps: `f-returns x heap result heap'`. Statements in the specification
 * refer to the code through views, which hide fuel, the receiver of a class without fields and the
 * representation of outcomes. A function with a measure also gets `f-terminates`, that it returns
 * with more fuel than its measure.
 *
 * A function with a contract gets, in the generated goals module, the statement `f-contract`: for all
 * arguments satisfying `f-pre`, if `f` returns `result`, then `f-post` holds of it. This is partial
 * correctness: a run that throws, leaves the subset or does not finish promises nothing.
 *
 * The contract does not assume Kotlin's typing of the arguments (which object each reference
 * points to). Callers would have to prove it, which needs a heap invariant, and partial
 * correctness does not need it: code and specifications read the heap through the same functions,
 * and a run that finds an object of the wrong kind does not return normally.
 */
object Contracts {
    private fun binders(params: List<Param>) = params.joinToString("") { " (${it.name} : ${ArendPrinter.inline(it.type)})" }

    private fun args(params: List<Param>) = params.joinToString("") { " ${it.name}" }

    /** `f-returns-in` and `f-returns`, the views of [f]. */
    fun view(f: CodeFunction): ARaw {
        val call = (listOf("fuel") + f.codeArgs().map { ArendPrinter.inline(it) }).joinToString(" ")
        val result = ArendPrinter.inline(f.resultType)
        val kotlinArgs = f.specParams.joinToString(", ") { it.name }
        val receiver = when {
            f.params.none { it.isReceiver } -> ""
            f.receiverConstant != null -> "${f.prefix.removeSuffix(".")}()."
            else -> "this."
        }
        val kotlinCall = "$receiver${f.kotlinName.substringAfterLast('.')}($kotlinArgs)"
        val args = args(f.viewParams)
        val states = if (f.changed.isEmpty()) emptyList() else listOf(
            "-- `result` is " + (if (f.returnsValue) "a pair or longer tuple: the value returned, then " else "") +
                "the array${if (f.changed.size > 1) "s" else ""} ${f.changed.joinToString()} as the call leaves ${if (f.changed.size > 1) "them" else "it"}.",
        )
        return if (f.pure) ARaw(listOf(
            "-- `$kotlinCall` returns `result` within `fuel`: with at most `fuel` nested calls and loop iterations.",
        ) + states + listOf(
            "\\func ${f.name}-returns-in (fuel : Nat)${binders(f.viewParams)} (result : $result) : \\Type =>",
            "  ${f.function} $call = rOk result",
            "",
            "-- `$kotlinCall` returns `result` (given enough fuel).",
            "\\func ${f.name}-returns${binders(f.viewParams)} (result : $result) : \\Type =>",
            "  \\Sigma (fuel : Nat) (${f.name}-returns-in fuel$args result)",
        )) else ARaw(listOf(
            "-- `$kotlinCall`, run from `heap`, returns `result` and leaves `heap'`, with at most `fuel` nested",
            "-- calls and loop iterations.",
            "\\func ${f.name}-returns-in (fuel : Nat)${binders(f.viewParams)} (heap : Heap) (result : $result) (heap' : Heap) : \\Type =>",
            "  ${f.function} $call heap = ok result heap'",
            "",
            "-- `$kotlinCall`, run from `heap`, returns `result` and leaves `heap'` (given enough fuel).",
            "\\func ${f.name}-returns${binders(f.viewParams)} (heap : Heap) (result : $result) (heap' : Heap) : \\Type =>",
            "  \\Sigma (fuel : Nat) (${f.name}-returns-in fuel$args heap result heap')",
        ))
    }

    /** The binders of `f-terminates`, which `f-termination` repeats: the view's parameters, the precondition and the fuel. */
    fun terminationBinders(f: CodeFunction): List<String> {
        val c = f.contract!!
        return listOfNotNull(
            binders(f.viewParams).trim(),
            if (c.hasPre) "(pre : ${f.name}-pre${args(f.specParams)})" else null,
            "(fuel : Nat) (enough : ltN (${f.name}-measure${args(f.specParams)}) fuel = true)",
        ).filter { it.isNotEmpty() }
    }

    /** What `f-terminates` concludes. */
    fun terminationResult(f: CodeFunction): String =
        "\\Sigma (result : ${ArendPrinter.inline(f.resultType)}) (${f.ref("returns-in")} fuel${args(f.viewParams)} result)"

    /** `f-terminates`: with more fuel than its measure, `f` returns. */
    fun terminates(f: CodeFunction): ARaw {
        val lines = mutableListOf<String>()
        lines += "-- Termination of ${f.displayName}: " + (if (f.contract!!.hasPre) "from arguments satisfying the precondition, " else "") +
            "it returns when it may make more nested"
        lines += "-- calls than `${f.name}-measure` says (so the measure bounds the depth of its stack)."
        lines += "\\func ${f.name}-terminates : \\Type =>"
        val binders = terminationBinders(f)
        lines += "  \\Pi " + binders.first()
        for (b in binders.drop(1)) lines += "      $b"
        lines += "  -> ${terminationResult(f)}"
        return ARaw(lines)
    }

    /**
     * The binders of a contract, which `f-sound` repeats: the view's parameters, the heap, the
     * precondition, the result and the run.
     */
    fun contractBinders(f: CodeFunction): List<String> {
        val c = f.contract!!
        val heap = if (f.pure) "" else " heap"
        val result = ArendPrinter.inline(f.resultType)
        return listOfNotNull(
            binders(f.viewParams).trim() + (if (f.pure) "" else " (heap : Heap)"),
            if (c.hasPre) "(pre : ${f.name}-pre${args(f.specParams)}$heap)" else null,
            "{result : $result}" + (if (f.pure) "" else " {heap' : Heap}"),
            "(returns : ${f.ref("returns")}${args(f.viewParams)}$heap result" + (if (f.pure) ")" else " heap')"),
        ).map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** The postcondition a contract concludes. */
    fun post(f: CodeFunction): String =
        "${f.name}-post${args(f.specParams)}" + (if (f.pure) " result" else " heap result heap'")

    /** `f-contract`. */
    fun contract(f: CodeFunction): ARaw {
        val c = f.contract!!
        val lines = mutableListOf<String>()
        val spec = c.specModule.substringAfterLast('.') + ".ard"
        lines += "-- Contract of ${f.displayName} (${f.fileName}:${f.line}) from `${f.name}-post`" +
            (if (c.hasPre) " and `${f.name}-pre`" else "") + " in $spec: a normal return"
        lines += "-- " + (if (c.hasPre) "from arguments satisfying the precondition " else "") + "satisfies the postcondition."
        lines += "\\func ${f.name}-contract : \\Type =>"
        val binders = contractBinders(f)
        lines += "  \\Pi " + binders.first()
        for (b in binders.drop(1)) lines += "      $b"
        lines += "  -> ${post(f)}"
        return ARaw(lines)
    }
}
