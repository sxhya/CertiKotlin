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
) {
    /** The Kotlin name, with the Arend name of an overload: `Solution.isValidBST (isValidBST'2)`. */
    val displayName get() = if (name == Names.sanitize(kotlinName.substringAfterLast('.'))) kotlinName else "$kotlinName ($name)"

    /** Set when the file's specification gives this function a contract. */
    var contract: Contract? = null

    val pure get() = tier < 2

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

/** A function's contract: the specification module [specModule] defines `f-post`, and `f-pre` if [hasPre]. */
class Contract(val hasPre: Boolean, val specModule: String)

/**
 * A specification file: an Arend module, written by hand, that imports the generated module of one
 * Kotlin file and states what its functions should do.
 *
 * kt2ard reads only which contracts it defines: a function `f` of that Kotlin file has a contract
 * when the specification defines `\func f-post` at top level, and its precondition is `\func f-pre`
 * if there is one. Everything else in it (definitions, statements to prove) is left to Arend.
 * kt2ard copies the file into the output next to the generated module, so that the generated goals
 * can import it.
 */
class SpecFile(val file: File) {
    val text: String = file.readText()

    /** The name of its module: the file name without `.ard`. */
    val moduleName: String = file.nameWithoutExtension

    /** The modules it imports, in order. */
    val imports: List<String> = Regex("""^\\import\s+([^\s()]+)""", RegexOption.MULTILINE).findAll(text).map { it.groupValues[1] }.toList()

    private val conditions = Regex("""^\\func\s+([^\s(){}]+)-(pre|post)(?=[\s(:{]|$)""", RegexOption.MULTILINE).findAll(text)
        .map { it.groupValues[1] to it.groupValues[2] }.toList()

    /** Functions with a precondition, by their Arend names. */
    val pres: Set<String> = conditions.filter { it.second == "pre" }.map { it.first }.toSet()

    /** Functions with a postcondition, by their Arend names. */
    val posts: Set<String> = conditions.filter { it.second == "post" }.map { it.first }.toSet()
}

/**
 * The definitions that tie generated code to specifications.
 *
 * Next to every function `f` of a file with a specification, the generated module gets the *view*
 * `f-returns`: `f-returns x result` is "`f(x)` returns `result`", for some amount of fuel. Tier 2
 * functions run on the heap, so theirs is `f-returns x heap result heap'`. Statements in the
 * specification refer to the code through views, which hide fuel, the receiver of a class without
 * fields and the representation of outcomes.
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

    /** `f-returns`, the view of [f]. */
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
        return if (f.pure) ARaw(listOf(
            "-- `$kotlinCall` returns `result` (given enough fuel).",
            "\\func ${f.name}-returns${binders(f.viewParams)} (result : $result) : \\Type =>",
            "  \\Sigma (fuel : Nat) (${f.function} $call = rOk result)",
        )) else ARaw(listOf(
            "-- `$kotlinCall`, run from `heap`, returns `result` and leaves `heap'` (given enough fuel).",
            "\\func ${f.name}-returns${binders(f.viewParams)} (heap : Heap) (result : $result) (heap' : Heap) : \\Type =>",
            "  \\Sigma (fuel : Nat) (${f.function} $call heap = ok result heap')",
        ))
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
