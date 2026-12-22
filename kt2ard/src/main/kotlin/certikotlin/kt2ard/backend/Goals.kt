package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import certikotlin.kt2ard.backend.arend.AExpr.App
import certikotlin.kt2ard.backend.arend.AExpr.Eq
import certikotlin.kt2ard.backend.arend.AExpr.Id
import certikotlin.kt2ard.backend.arend.AExpr.Implicit
import certikotlin.kt2ard.backend.arend.AExpr.Prim
import certikotlin.kt2ard.backend.arend.ARaw
import certikotlin.kt2ard.backend.arend.ArendPrinter
import certikotlin.kt2ard.backend.arend.PrimOp

/** A construct that goal generation does not handle yet. */
class GoalsUnsupported(message: String) : Exception(message)

/** What goal generation produced for one function with a contract. */
sealed interface GoalResult {
    /** `f-goals`, a record of plain propositions, and `f-sound`, which proves `f-contract` from them. */
    class Generated(val decls: List<ARaw>, val callees: List<CodeFunction>) : GoalResult
    class Skipped(val reason: String) : GoalResult
}

/**
 * Proof goals for contracts (verification conditions), in the style of Rattle: the walk through the
 * generated code is done here, once, and the user proves only plain Arend propositions.
 *
 * For a function `f` with a contract, the goals are the fields of the record `f-goals`, one per path
 * through the code to a `return` (`retL`, after the Kotlin line `L` of the return), and one per call
 * to a function with a precondition on that path (`preL`). A goal quantifies over what is known on
 * its path: the arguments and the entry heap (implicit), the precondition (`pre`), the outcome of
 * every condition (`cL : <condition> = true`), the value found by every smart cast or `!!`
 * (`x! : T` with `x!-is : x = just x!`), and the result of every call to a function with a contract
 * (`rL`) with its postcondition (`rL-post`). Fields read from the heap appear as `intField heap p i`
 * and `refField heap p i`, the functions specifications use. A return goal states `f-post` of the
 * returned value; a call goal states the callee's `-pre`.
 *
 * Contracts are optional. A call to a function without one is inlined: the walk continues through
 * the callee's code, its conditions join the path, and each of its returns continues the caller's
 * path with the returned value. A callee without a contract must not be recursive.
 *
 * `f-sound goals` proves `f-contract`. It is generated alongside the goals and checked by Arend, so
 * it is not trusted. Its helper `f-sound-fuel` goes by induction on fuel, stepping through the code
 * with the lemmas of `Kt.Lemmas` (`bind-inv`, `if-true`, `getInt-step`, `smartCast-step`,
 * `bind-inline`, ...), and uses the contracts of the functions `f` calls: its own for recursive
 * calls, and parameters `g-c : g-contract` for others.
 *
 * Tier 2 callees that only read the heap get a lemma `g-frame : g ... heap = ok r h' -> h' = heap`,
 * proved the same way, so that goals after such a call still talk about the same `heap`.
 *
 * A function of tier 0 has no heap: its goals quantify over its arguments only, field reads of
 * value classes are plain accessor applications in them, and its `-sound` steps through `Result`
 * with the `R` lemmas (`bindR-inv`, `ifR-true`, `smartCastR-step`, ...).
 *
 * A contract goal that the termination goals also state, with the same hypotheses (or as the first
 * half of a `tnextL`), is taken from them rather than repeated: the termination walk runs first, and
 * the contract's `f-sound` then takes `tgoals` too. Both walks give a step's side condition (an index
 * in bounds, a size) the same name as a fact, so that their goals' hypotheses agree.
 *
 * A function with a measure (`f-measure`) also gets termination goals, `f-termination-goals`, and
 * `f-termination`, which proves `f-terminates` from them: the same walk, over any run of the code
 * (`returns : <code> = o`), shows `isOkR o = true`. Each call needs a smaller measure (`decL`) and
 * the callee's precondition (`tpreL`), and a callee that returns arrays it changes also gives its
 * postcondition, from its contract, which `f-termination` then takes; a smart cast or `!!` that no condition on the path justifies
 * needs a reason (`castL`, `nullL`), and so does a path that throws (`throwL`).
 *
 * The walk reads the structure of the generated code: calls of translated functions are
 * [AExpr.Call]s, jumps to join points [AExpr.Jump]s, and the combinators it steps through
 * [AExpr.Prim]s, so it does not depend on how the code is printed.
 *
 * Each step of a generated proof is bound to a name (`\let e => ifR-true returns c \in`), so that
 * Arend reads its type off the code rather than guessing the code from where the step is used.
 *
 * Loops of tier 0 code are proved by invariants, which the user gives by implementing the record
 * `f-invariants` (a field `loopL` per loop, and `loopL-measure` with a measure): the goals take it
 * as `invs`. The invariant holds at the start (`enterL`) and of each state an iteration goes on
 * with (`nextL`), and the iteration's walk starts from it; for termination the measure fits at the
 * start, given the invariant (`fitL`), and each way of going on keeps the invariant and lowers the
 * measure, one goal for both (`tnextL`). The generated proof applies `loopR-sound`/`forR-sound` (`-total` for termination),
 * with the walk through an iteration as the lemma's premise. Array reads add the fact that the
 * index is in bounds, or, for termination, ask for it (`boundsL`).
 *
 * A tier 1 body runs on a private heap, which its goals never mention: each array it allocates is a
 * model, an `Arr` value that a write replaces by `aset a i v` (Kt.Models), and the generated proof
 * keeps for each array a proof that the current heap holds its model ([HeapArray]).
 *
 * An array that tier 0 code changes by state passing ([Ownership]) is a value like any other: a write gives
 * `aset a i v`, and a call returns the new values as components of its result.
 *
 * Supported so far: conditions, local values, join points, field reads of `Int` and nullable
 * references, smart casts, `!!`, array reads and loops in tier 0, `Int` arrays and their loops in
 * tier 1, calls to functions with contracts (other than mutual recursion) and to non-recursive
 * functions without. Loops of tier 2, other writes and library calls, and calls between tiers make
 * generation skip the function, which then keeps only its contract. Termination goals are for tiers
 * 0 and 1, and do not inline callees.
 */
class Goals(functions: List<CodeFunction>) {
    private val byName = functions.associateBy { it.function }

    /**
     * A loop of [function], whose invariant (and measure) is the field [field] of `f-invariants`: a
     * predicate on the parameters of the specification, the locals the loop reads ([env], with their
     * types), the value of a `for` loop and whether there is one, and the loop's variables ([state]).
     * [binders] are the names the field's type gives them.
     */
    private class LoopSig(
        val field: String,
        val line: String,
        val isFor: Boolean,
        val env: List<String>,
        val envTypes: List<AExpr>,
        val stateTypes: List<AExpr>,
        val binders: List<Pair<String, AExpr>>,
        /** In tier 1 code, the arrays the loop writes, by reference: their models are part of its state. */
        val arrays: List<Int> = emptyList(),
    )

    /** The loops met so far, by their code, so that each gets one field whichever path reaches it. */
    private val loopSigs = java.util.IdentityHashMap<AExpr, LoopSig>()
    private val loopsOf = mutableMapOf<String, MutableList<LoopSig>>()
    private val invariantsEmitted = mutableSetOf<String>()

    private fun hasLoops(f: CodeFunction) = all(f.code).any { it is Prim && (it.op == PrimOp.LOOP || it.op == PrimOp.FOR) }

    /** `invs` and its binder, for a function with loops. */
    private fun invsBinder(f: CodeFunction) = if (hasLoops(f)) " (invs : ${f.name}-invariants)" else ""
    private fun invsArg(f: CodeFunction) = if (hasLoops(f)) " invs" else ""

    /** `f-invariants`, the first time a walk of [f] completes: one predicate per loop, and a measure if [f] has one. */
    private fun invariants(f: CodeFunction): List<ARaw> {
        if (!hasLoops(f) || !invariantsEmitted.add(f.function)) return emptyList()
        val loops = loopsOf[f.function].orEmpty()
        val withMeasure = f.contract?.hasMeasure == true
        val lines = mutableListOf<String>()
        lines += "-- The loop invariants of ${f.displayName}: implement this record in the proof and pass it to"
        lines += "-- `${f.name}-sound`" + (if (withMeasure) " and `${f.name}-termination`" else "") + ". `loopL` is the invariant of the loop at line L, a"
        lines += "-- predicate on the parameters, the locals the loop reads, the value of a `for` loop and whether"
        lines += "-- there is one (`more`), and the loop's variables" + (if (withMeasure) "; `loopL-measure` must go down with each iteration." else ".")
        lines += "\\record ${f.name}-invariants"
        fun pi(bs: List<Pair<String, AExpr>>) = bs.joinToString(" ") { (n, t) -> "($n : ${ArendPrinter.inline(t)})" }.let { if (it.isEmpty()) "" else "\\Pi $it -> " }
        for (l in loops) {
            lines += "  | ${l.field} : ${pi(l.binders)}\\Type"
            // A measure does not depend on the arrays the loop writes.
            if (withMeasure) lines += "  | ${l.field}-measure : ${pi(l.binders.dropLast(l.arrays.size))}Nat"
        }
        return listOf(ARaw(lines))
    }

    /**
     * Functions proved not to change the heap, with their `-frame` lemmas. A function is a
     * candidate if it is of tier 2 and reachable from a function with a contract; it keeps its
     * frame lemma if the walk proves it, which fails at any write or allocation, and if all the
     * functions it calls keep theirs.
     */
    val frames: Map<String, ARaw> by lazy { computeFrames(functions) }

    private fun computeFrames(functions: List<CodeFunction>): Map<String, ARaw> {
        val contracted = functions.filter { it.contract != null }
        val needed = contracted.map { it.function }.toSet() + contracted.flatMap { reachable(it) }
        var readOnly = functions.filter { it.function in needed && !it.pure }.map { it.function }.toSet()
        var proofs: Map<String, ARaw>
        while (true) {
            val current = readOnly
            proofs = buildMap {
                for (f in functions) {
                    if (f.function !in current) continue
                    if (userCalls(f.code).any { it !in current }) continue
                    try {
                        put(f.function, frame(f, current))
                    } catch (_: GoalsUnsupported) {
                    }
                }
            }
            if (proofs.keys == current) break
            readOnly = proofs.keys
        }
        return proofs
    }

    /** The functions whose contract goals, and whose termination goals, were generated. */
    private val soundDone = mutableMapOf<String, List<CodeFunction>>()
    private val terminationDone = mutableMapOf<String, List<CodeFunction>>()

    /**
     * `f-total`, for a function of tier 0 with both goal records: on arguments satisfying the
     * precondition it returns, with a result satisfying the postcondition. That is the shape of a
     * specification's `statement`, so a proof of one can be a single application.
     */
    fun total(f: CodeFunction): ARaw? {
        val contracts = soundDone[f.function] ?: return null
        val terminations = terminationDone[f.function] ?: return null
        val specArgs = specArgs(f)
        val view = f.viewParams.joinToString("") { " ${it.name}" }
        val pre = if (f.contract!!.hasPre) " pre" else ""
        val invs = invsArg(f)
        val measure = "${f.name}-measure$specArgs"
        val lines = mutableListOf<String>()
        lines += "-- ${f.displayName} returns, and its result satisfies the postcondition: `${f.name}-termination` and"
        lines += "-- `${f.name}-sound` together, with fuel just above the measure."
        lines += "\\func ${f.name}-total${invsBinder(f)} (goals : ${f.name}-goals$invs) (tgoals : ${f.name}-termination-goals$invs)" +
            contracts.joinToString("") { " (${it.name}-c : ${it.name}-contract)" } + terminations.joinToString("") { " (${it.name}-t : ${it.name}-terminates)" }
        for (b in Contracts.terminationBinders(f).dropLast(1)) lines += "  $b"
        lines += "  : \\Sigma (result : ${ArendPrinter.inline(f.resultType)}) (${f.ref("returns")}$view result) (${f.name}-post$specArgs result)"
        val tg = if (f.function in sharing) " tgoals" else ""
        val sound = "${f.name}-sound$invs goals$tg${contracts.joinToString("") { " ${it.name}-c" }}"
        // The contracts `f-termination` needs: that of `f` itself is proved by `f-sound`.
        val stateful = statefulCallees(f).joinToString("") { if (it.function == f.function) " ($sound)" else " ${it.name}-c" }
        lines += "  => \\let t => ${f.name}-termination$invs tgoals$stateful${terminations.joinToString("") { " ${it.name}-t" }}$view$pre (suc ($measure)) (ltN-suc ($measure))"
        lines += "     \\in (t.1, (suc ($measure), t.2), $sound$view$pre (suc ($measure), t.2))"
        return ARaw(lines)
    }

    fun generate(f: CodeFunction): GoalResult = try {
        sound(f)
    } catch (e: GoalsUnsupported) {
        GoalResult.Skipped(e.message ?: "unsupported")
    }

    /** `f-termination-goals`, `f-terminates-fuel` and `f-termination`, which proves `f-terminates` from the goals. */
    fun generateTermination(f: CodeFunction): GoalResult = terminationOf(f).first

    /** The termination goals of [f] and their records, computed once: the contract's walk takes the goals it shares from them. */
    private val terminations = mutableMapOf<String, Pair<GoalResult, List<Goal>>>()

    private fun terminationOf(f: CodeFunction): Pair<GoalResult, List<Goal>> = terminations.getOrPut(f.function) {
        try {
            if (f.tier == 2) throw GoalsUnsupported("termination of functions on the heap is not supported yet")
            termination(f)
        } catch (e: GoalsUnsupported) {
            GoalResult.Skipped(e.message ?: "unsupported") to emptyList()
        }
    }

    /**
     * The functions [f] calls, itself included, that return arrays they change: what the code after such a
     * call can rely on is what their contracts say of the arrays, so termination needs those contracts.
     */
    private fun statefulCallees(f: CodeFunction): List<CodeFunction> =
        userCalls(f.code).distinct().mapNotNull { byName[it] }.filter { it.changed.isNotEmpty() }

    /** The functions whose contract goals take some goals from the termination goals (`tgoals`). */
    private val sharing = mutableSetOf<String>()

    private fun termination(f: CodeFunction): Pair<GoalResult, List<Goal>> {
        val callees = userCalls(f.code).distinct().filter { it != f.function }.map { q ->
            byName[q] ?: throw GoalsUnsupported("it calls ${q.substringAfterLast('.')}, which kt2ard did not translate")
        }
        for (g in callees) {
            if (g.contract?.hasMeasure != true) throw GoalsUnsupported("it calls ${g.displayName}, which has no measure, so nothing says it returns")
            if (f.function in reachable(g)) throw GoalsUnsupported("mutual recursion with ${g.displayName} is not supported yet")
        }
        val calleeParams = LinkedHashMap<String, String>()
        for (g in callees) calleeParams[g.function] = "${g.name}-t"
        val walker = Walker(f, Mode.TOTAL, emptySet(), calleeParams)
        val stateful = statefulCallees(f)
        val contractBinders = stateful.joinToString("") { " (${it.name}-c : ${it.name}-contract)" }
        val proof = walker.run()
        terminationDone[f.function] = callees
        val goalLines = mutableListOf<String>()
        goalLines += "-- Termination goals of ${f.displayName} (${f.fileName}:${f.line}): `${f.name}-termination` proves"
        goalLines += "-- `${f.name}-terminates` from them. Each call needs a smaller measure (`decL`) and the callee's"
        goalLines += "-- precondition (`tpreL`); a smart cast (`castL`) or `!!` (`nullL`) that the path does not show to"
        goalLines += "-- succeed needs a reason, and so does a path that throws (`throwL`)."
        goalLines += "\\record ${f.name}-termination-goals${invsBinder(f)}"
        for (g in walker.goals) renderGoal(g, goalLines)

        val calleeBinders = callees.joinToString("") { " (${calleeParams.getValue(it.function)} : ${it.name}-terminates)" }
        val specArgs = specArgs(f)
        val pre = if (f.contract!!.hasPre) " (pre : ${f.name}-pre$specArgs)" else ""
        val fuelLines = mutableListOf<String>()
        fuelLines += "-- Termination of ${f.displayName} for a given amount of fuel, by induction on it: every run returns."
        fuelLines += "\\func ${f.name}-terminates-fuel${invsBinder(f)} (goals : ${f.name}-termination-goals${invsArg(f)})$contractBinders$calleeBinders${fuelBinders(f, allParams = false)}$pre"
        fuelLines += "  (enough : ltN (${f.name}-measure$specArgs) fuel = true)"
        fuelLines += "  {o : Result ${ArendPrinter.inline(App(Id("x"), listOf(f.resultType))).removePrefix("x ")}} (returns : ${f.function} ${callArgs(f, allParams = false)} = o) : isOkR o = true \\elim fuel"
        fuelLines += "  | 0 => absurd (false/=true enough)"
        fuelLines += "  | suc fuel =>"
        render(proof, 2, fuelLines)

        val lines = mutableListOf<String>()
        lines += "-- Termination of ${f.displayName}, from its goals" + (if (callees.isEmpty()) "." else " and the termination of the functions it calls.")
        if (stateful.isNotEmpty()) lines += "-- It also takes the contracts of the functions that return arrays they change, which say what is known of those."
        lines += "-- `${f.name}-termination${invsArg(f)} goals${stateful.joinToString("") { " ${it.name}-c" }}${callees.joinToString("") { " " + calleeParams.getValue(it.function) }}` is a proof of `${f.name}-terminates`."
        lines += "\\func ${f.name}-termination${invsBinder(f)} (goals : ${f.name}-termination-goals${invsArg(f)})$contractBinders$calleeBinders"
        for (b in Contracts.terminationBinders(f)) lines += "  $b"
        lines += "  : ${Contracts.terminationResult(f)}"
        val args = (listOfNotNull("invs".takeIf { hasLoops(f) }, "goals") + stateful.map { "${it.name}-c" } + calleeParams.values + "fuel" + f.viewParams.map { it.name } +
            listOfNotNull("pre".takeIf { f.contract!!.hasPre }) + "enough").joinToString(" ")
        lines += "  => okR-of (${f.name}-terminates-fuel $args idp)"
        return GoalResult.Generated(invariants(f) + listOf(ARaw(goalLines), ARaw(fuelLines), ARaw(lines)), callees) to walker.goals
    }

    // The walks

    private fun frame(f: CodeFunction, readOnly: Set<String>): ARaw {
        val walker = Walker(f, Mode.FRAME, readOnly, emptyMap())
        val proof = walker.run()
        val lines = mutableListOf<String>()
        lines += "-- ${f.displayName} does not change the heap."
        lines += "\\func ${f.name}-frame${fuelBinders(f, allParams = true)} {result : ${ArendPrinter.inline(f.resultType)}} {heap' : Heap}"
        lines += "  (returns : ${f.function} ${callArgs(f, allParams = true)} = ok result heap') : heap' = heap \\elim fuel"
        lines += "  | 0 => absurd (notOk returns idp)"
        lines += "  | suc fuel =>"
        render(proof, 2, lines)
        return ARaw(lines)
    }

    /**
     * The functions with contracts that [f] calls, other than itself, directly or through callees
     * that are inlined; and checks that those callees can be inlined.
     */
    private fun contractedCallees(f: CodeFunction): List<CodeFunction> {
        val out = LinkedHashSet<String>()
        fun visit(code: AExpr, inlining: List<String>) {
            for (q in userCalls(code).distinct()) {
                if (q == f.function) continue
                val g = byName[q] ?: throw GoalsUnsupported("it calls ${q.substringAfterLast('.')}, which kt2ard did not translate")
                if (f.function in reachable(g)) throw GoalsUnsupported("mutual recursion with ${g.displayName} is not supported yet")
                if (g.contract != null) {
                    out += q
                } else {
                    if (q in inlining || q in reachable(g)) {
                        throw GoalsUnsupported("it calls ${g.displayName}, which is recursive and has no contract to use instead of inlining it")
                    }
                    visit(g.code, inlining + q)
                }
            }
        }
        visit(f.code, emptyList())
        return out.map { byName.getValue(it) }
    }

    private fun sound(f: CodeFunction): GoalResult {
        val callees = contractedCallees(f)
        val calleeParams = LinkedHashMap<String, String>()
        for (g in callees) {
            var n = "${g.name}-c"
            var i = 1
            while (n in calleeParams.values) n = "${g.name}-c'${i++}"
            calleeParams[g.function] = n
        }
        // A goal the termination goals also state, with the same hypotheses, is taken from them.
        val tgoals = if (f.contract?.hasMeasure == true && f.pure) terminationOf(f).second.takeIf { it.isNotEmpty() } else null
        var walker = Walker(f, Mode.SOUND, frames.keys, calleeParams, tgoals)
        var proof = walker.run()
        if (tgoals != null && !walker.sharedUsed) {
            walker = Walker(f, Mode.SOUND, frames.keys, calleeParams, null)
            proof = walker.run()
        }
        val shares = walker.sharedUsed
        if (shares) sharing += f.function
        val tgoalsBinder = if (shares) " (tgoals : ${f.name}-termination-goals${invsArg(f)})" else ""
        if (f.pure) soundDone[f.function] = callees
        val goalLines = mutableListOf<String>()
        goalLines += "-- Proof goals of ${f.displayName} (${f.fileName}:${f.line}): `${f.name}-sound` proves its contract from"
        goalLines += "-- them. One per path to a return (`retL`, L = line of the return) and per call to a function with a"
        goalLines += "-- precondition (`preL`). `cL` is a condition at line L, `x!` the value of a smart cast or `!!` of"
        goalLines += "-- `x`, `rL` the result of the call at line L and `rL-post` what its contract says about it."
        if (shares) goalLines += "-- The goals that the termination goals also state, with the same hypotheses, are taken from them (`tgoals`)."
        goalLines += "\\record ${f.name}-goals${invsBinder(f)}"
        for (g in walker.goals) renderGoal(g, goalLines)

        val calleeBinders = callees.joinToString("") { " (${calleeParams.getValue(it.function)} : ${it.name}-contract)" }
        val heap = if (f.pure) "" else " heap"
        val pre = if (f.contract!!.hasPre) " (pre : ${f.name}-pre${specArgs(f)}$heap)" else ""
        val fuelLines = mutableListOf<String>()
        fuelLines += "-- The contract of ${f.displayName} for a given amount of fuel, by induction on it."
        fuelLines += "\\func ${f.name}-sound-fuel${invsBinder(f)} (goals : ${f.name}-goals${invsArg(f)})$tgoalsBinder$calleeBinders${fuelBinders(f, allParams = false)}$pre"
        if (f.pure) {
            fuelLines += "  {result : ${ArendPrinter.inline(f.resultType)}}"
            fuelLines += "  (returns : ${f.function} ${callArgs(f, allParams = false)} = rOk result)"
            fuelLines += "  : ${Contracts.post(f)} \\elim fuel"
            fuelLines += "  | 0 => absurd (notOkR returns idp)"
        } else {
            fuelLines += "  {result : ${ArendPrinter.inline(f.resultType)}} {heap' : Heap}"
            fuelLines += "  (returns : ${f.function} ${callArgs(f, allParams = false)} = ok result heap')"
            fuelLines += "  : ${Contracts.post(f)} \\elim fuel"
            fuelLines += "  | 0 => absurd (notOk returns idp)"
        }
        fuelLines += "  | suc fuel =>"
        render(proof, 2, fuelLines)

        val soundLines = mutableListOf<String>()
        soundLines += "-- The contract of ${f.displayName}, from its goals" + (if (callees.isEmpty()) "." else " and the contracts of the functions it calls.")
        soundLines += "-- `${f.name}-sound${invsArg(f)} goals${if (shares) " tgoals" else ""}${callees.joinToString("") { " " + calleeParams.getValue(it.function) }}` is a proof of `${f.name}-contract`."
        soundLines += "\\func ${f.name}-sound${invsBinder(f)} (goals : ${f.name}-goals${invsArg(f)})$tgoalsBinder$calleeBinders"
        for (b in Contracts.contractBinders(f)) soundLines += "  $b"
        soundLines += "  : ${Contracts.post(f)}"
        val args = (listOfNotNull("invs".takeIf { hasLoops(f) }, "goals", "tgoals".takeIf { shares }) + calleeParams.values + "returns.1" + f.viewParams.map { it.name } +
            listOfNotNull("heap".takeIf { !f.pure }, "pre".takeIf { f.contract!!.hasPre }) + "returns.2").joinToString(" ")
        soundLines += "  => ${f.name}-sound-fuel $args"
        return GoalResult.Generated(invariants(f) + listOf(ARaw(goalLines), ARaw(fuelLines), ARaw(soundLines)), callees)
    }

    /** `(fuel : Nat)` and the parameters: all of them, or those of the view. */
    private fun fuelBinders(f: CodeFunction, allParams: Boolean) =
        " (fuel : Nat)" + (if (allParams) f.params else f.viewParams).joinToString("") { " (${it.name} : ${ArendPrinter.inline(it.type)})" } +
            (if (f.pure) "" else " (heap : Heap)")

    /** `fuel` and the arguments, with a constant receiver filled in unless [allParams]. */
    private fun callArgs(f: CodeFunction, allParams: Boolean) =
        (listOf("fuel") + (if (allParams) f.params.map { it.name } else f.codeArgs().map { ArendPrinter.inline(it) }) +
            listOfNotNull("heap".takeIf { !f.pure })).joinToString(" ")

    private fun specArgs(f: CodeFunction) = f.specParams.joinToString("") { " ${it.name}" }

    private fun reachable(g: CodeFunction): Set<String> {
        val seen = mutableSetOf<String>()
        val todo = ArrayDeque(listOf(g.function))
        while (todo.isNotEmpty()) {
            val q = todo.removeFirst()
            for (c in byName[q]?.let { userCalls(it.code) }.orEmpty()) if (seen.add(c)) todo.addLast(c)
        }
        return seen
    }

    // The symbolic walk

    /**
     * What a walk proves, from a run of the code (`returns : <code> = o`). FRAME: the heap is
     * unchanged; SOUND: the postcondition, for a run that returned; TOTAL: that any run returns,
     * `isOkR o = true`.
     */
    private enum class Mode { FRAME, SOUND, TOTAL }

    /** A goal's hypothesis; [loop] is the loop whose iteration or exit introduced it. */
    private data class Binder(val name: String, val type: AExpr, val implicit: Boolean, val loop: String? = null)

    private class Goal(val name: String, val binders: List<Binder>, val target: AExpr)

    /** A join point: `\let k (params) => body`, closing over the variables at its definition. */
    private data class Join(
        val params: List<Pair<String, AExpr>>, val body: AExpr, val vars: Map<String, AExpr>, val types: Map<String, AExpr>,
        /** The loops the join point is inside: a jump from deeper inside leaves the others. */
        val loops: Map<String, LoopCtx> = emptyMap(),
    )

    /**
     * Where an inlined function returns to: [proceed] continues the caller's walk from the returned
     * value, given the proof `end : pure v ... = ok r ...` that the callee's run ended with it.
     */
    private class Return(val proceed: (value: AExpr, end: AExpr, st: State) -> Proof)

    /**
     * Where the walk is on one path. [vars] gives each code variable its value in terms of the goal's
     * variables; [ctx] is the goal context so far; [e] proves `<the rest of the code> heap = ok result heap'`.
     */
    private data class State(
        val vars: Map<String, AExpr>,
        val types: Map<String, AExpr>,
        val joins: Map<String, Join>,
        val heap: AExpr,
        val ctx: List<Binder>,
        /** Smart casts done on this path: the cast value -> (variable, fact). */
        val casts: Map<AExpr, Pair<String, String>>,
        val used: Set<String>,
        val e: AExpr,
        val line: Int?,
        /** Set while walking the code of an inlined callee. */
        val ret: Return? = null,
        /** The loops this code is inside, by the code's name for their `again`. */
        val loops: Map<String, LoopCtx> = emptyMap(),
        /** In tier 1 code, the arrays allocated so far, by reference. */
        val arrays: List<HeapArray> = emptyList(),
        /** The loops this path has left: the goals of a later loop do without their hypotheses. */
        val exited: Set<String> = emptySet(),
        /** The next reference an allocation returns, with a proof that `heapNext` of the heap is it; `null` inside a loop. */
        val next: Pair<Int, AExpr>? = null,
    ) {
        fun fresh(base: String): Pair<String, State> {
            var n = base
            var i = 1
            while (n in used) n = "$base'${i++}"
            return n to copy(used = used + n)
        }
    }

    /**
     * A loop that the walk is inside: [sig], the name of the induction hypothesis [ih] that the loop's
     * lemma gives each iteration, the invariant's fixed arguments [fixed], and for a `for` loop the
     * current value [index] and the progression's [last] and [step]; [current] is the state the
     * iteration started from.
     */
    private class LoopCtx(
        val sig: LoopSig, val ih: String, val fixed: List<AExpr>,
        val index: AExpr?, val last: AExpr?, val step: AExpr?, val current: List<AExpr>,
    )

    /**
     * An array that tier 1 code allocated: its reference [ref], its [model] (an `Arr Int32` in terms of
     * the goal's variables), the proof [hold] that the current heap holds it, and the Kotlin [name]
     * of the variable that refers to it, for invariants.
     */
    private data class HeapArray(
        val ref: Int, val model: AExpr, val hold: AExpr, val name: String,
        /** Its length, which no step changes, and a proof that `alen` of the model is it. */
        val len: AExpr, val lenProof: AExpr,
    )

    private sealed interface Proof {
        data class Term(val e: AExpr) : Proof

        /** `head (\lam params => body) ...`: a lemma applied to proofs of its premises, given as lambdas. */
        data class Apply(val head: AExpr, val lams: List<LamProof>) : Proof
        data class CaseBool(val cond: AExpr, val fact: String, val onTrue: Proof, val onFalse: Proof) : Proof
        data class CaseTuple(val scrutinee: AExpr, val names: List<String>, val body: Proof) : Proof
        data class Let(val name: String, val value: AExpr, val body: Proof) : Proof

        /**
         * `\case v \as m!, idp : v = m! \with { | nothing, fact => onNothing | just x, fact => onJust }`:
         * whether a smart cast or `!!` succeeds.
         */
        data class CaseMaybe(val value: AExpr, val fact: String, val x: String, val onNothing: Proof, val onJust: Proof) : Proof

        /**
         * `\case fuel \as n, call : <type with n> \with { | 0, e => zero | suc fuel', e => suc }`:
         * unfolds an inlined callee, whose run `call` used [fuel].
         */
        data class CaseFuel(
            val fuel: AExpr, val alias: String, val call: String, val callType: AExpr,
            val e: String, val pred: String, val zero: Proof, val suc: Proof,
        ) : Proof
    }

    /** `\lam params => body`, where [destructure] (names, variable) unpacks a tuple first: `\let (a, b) => s \in`. */
    private data class LamProof(val params: List<String>, val destructure: Pair<List<String>, String>?, val body: Proof,
                                val more: List<Pair<List<String>, String>> = emptyList())

    private inner class Walker(
        val f: CodeFunction,
        val mode: Mode,
        val readOnly: Set<String>,
        val calleeParams: Map<String, String>,
        /** For a contract: the termination goals, from which it takes the goals they share. */
        val tgoals: List<Goal>? = null,
    ) {
        val goals = mutableListOf<Goal>()

        /** Whether some goal was taken from [tgoals]. */
        var sharedUsed = false
        private val goalNames = mutableSetOf<String>()
        private val pure = f.pure

        /** A function of tier 1: its contract is about values, but its body runs on a private heap. */
        private val local = f.tier == 1

        /** `invs`, which a recursive call passes on, for a function with loops. */
        val invsIds: List<AExpr> = if (hasLoops(f)) listOf(Id("invs")) else emptyList()

        /** The heap, as an argument of specifications: none for a function of values. */
        private fun heapArgs(h: AExpr): List<AExpr> = if (pure) emptyList() else listOf(h)

        private fun lemma(name: String) = if (pure && !local) "${name}R" else name

        fun run(): Proof {
            // A frame lemma quantifies over all parameters; a contract over those of the view.
            val params = if (mode == Mode.FRAME) f.params else f.viewParams
            val ctx = params.map { Binder(it.name, it.type, true) } + (if (pure) emptyList() else listOf(Binder("heap", Id("Heap"), true))) +
                (if (f.contract?.hasPre == true && mode != Mode.FRAME) {
                    listOf(Binder("pre", App(Id("${f.name}-pre"), f.specParams.map { Id(it.name) } + heapArgs(Id("heap"))), false))
                } else emptyList())
            val used = f.params.map { it.name }.toSet() + calleeParams.values + statefulCallees(f).map { "${it.name}-c" } +
                setOf("heap", "pre", "goals", "invs", "fuel", "result", "heap'", "returns", "cond!", "m!", "enough")
            val vars = f.params.associate { p ->
                p.name to (if (mode != Mode.FRAME && p.isReceiver && f.receiverConstant != null) Id(f.receiverConstant) else Id(p.name))
            }
            val st = State(
                vars = vars + ("fuel" to Id("fuel")),
                types = f.params.associate { it.name to it.type } + ("fuel" to Id("Nat")),
                joins = emptyMap(), heap = Id("heap"), ctx = ctx, casts = emptyMap(), used = used,
                e = Id("returns"), line = null,
            )
            if (!local) return walk(f.code, st)
            // A tier 1 body: `runLocal m` returned, so `m` returned from the empty heap.
            if (mode == Mode.FRAME) throw GoalsUnsupported("frame lemmas are for heap functions")
            var body = f.code
            while (body is AExpr.At) body = body.e
            val m = (body as? App)?.takeIf { it.head == Id("runLocal") && it.args.size == 1 }?.args?.single()
                ?: throw GoalsUnsupported("a tier 1 body that is not `runLocal`")
            if (mode == Mode.TOTAL) {
                // Every run of the body from the empty heap returns.
                val (o, st1) = st.fresh("o")
                val (e, st2) = st1.fresh("e")
                return Proof.Apply(App(Id("runLocal-total"), listOf(Id("returns"))),
                    listOf(LamProof(listOf("{$o}", e), null, walk(m, st2.copy(heap = Id("emptyHeap"), e = Id(e), next = 0 to Id("idp"))))))
            }
            val (hf, st1) = st.fresh("heap'")
            val (e, st2) = st1.fresh("e")
            return Proof.CaseTuple(App(Id("runLocal-inv"), listOf(Id("returns"))), listOf(hf, e),
                walk(m, st2.copy(heap = Id("emptyHeap"), e = Id(e), next = 0 to Id("idp"))))
        }

        private fun walk(code: AExpr, st: State): Proof {
            // Each step is bound to a name, so that Arend reads its type off the code it steps through
            // rather than guessing it from where the step is used: guessing the rest of the code from a
            // value that mentions the same variable twice can abstract the wrong occurrences.
            if (st.e !is Id) {
                val (name, st1) = st.fresh("e")
                return Proof.Let(name, st.e, walk(code, st1.copy(e = Id(name))))
            }
            return step(code, st)
        }

        private fun step(code: AExpr, st: State): Proof = when (code) {
            is AExpr.At -> walk(code.e, st.copy(line = code.line))
            is AExpr.Let ->
                if (code.strict) {
                    val type = code.type ?: throw GoalsUnsupported("an untyped local")
                    val value = subst(code.value, st)
                    // An array first bound to a temporary (`t'1`) is named after the Kotlin variable that keeps it.
                    val ref = if (type == Id("Ref")) (value as? Id)?.text?.toIntOrNull() else null
                    val arrays = st.arrays.map { if (it.ref == ref && it.name == "t") it.copy(name = kotlinName(code.name)) else it }
                    walk(code.body, st.copy(vars = st.vars + (code.name to value), types = st.types + (code.name to type), arrays = arrays))
                } else {
                    walk(code.body, st.copy(joins = st.joins + (code.name to Join(code.params, code.value, st.vars, st.types, st.loops))))
                }
            is AExpr.Bind -> bind(code, st)
            is Prim -> when (code.op) {
                PrimOp.IF -> branch(code.args[0], code.args[1], code.args[2], st)
                PrimOp.PURE -> leaf(code.args.last(), st)
                PrimOp.FAIL, PrimOp.THROW, PrimOp.NO_FUEL -> fail(st)
                PrimOp.LOOP, PrimOp.FOR -> loop(code, st)
                else -> throw GoalsUnsupported("`${code.name}` is not supported yet")
            }
            is AExpr.Jump -> jump(code.join, code.args, st)
            is App -> {
                val loop = (code.head as? Id)?.let { st.loops[it.text] }
                when {
                    loop != null -> again(loop, code, st)
                    local && code.head == Id("freeze") && code.args.size == 3 -> freezeEnd(code, st)
                    else -> throw GoalsUnsupported("`${ArendPrinter.inline(code.head)}` is not supported yet")
                }
            }
            is Id -> throw GoalsUnsupported("`${code.text}` is not supported yet")
            else -> throw GoalsUnsupported("${code::class.simpleName} is not supported yet")
        }

        private fun branch(c: AExpr, t: AExpr, e: AExpr, st: State): Proof {
            val cond = simplify(subst(c, st))
            if (cond == TRUE) return walk(t, st)
            if (cond == FALSE) return walk(e, st)
            val (fact, st1) = st.fresh("c${st.line ?: ""}")
            fun side(value: AExpr, step: String) = st1.copy(
                ctx = st1.ctx + Binder(fact, Eq(cond, value), false),
                e = App(Id(step), listOf(st.e, Id(fact))),
            )
            val (onTrue, onFalse) = if (pure && !local) "ifR-true" to "ifR-false" else "if-true" to "if-false"
            return Proof.CaseBool(cond, fact, walk(t, side(TRUE, onTrue)), walk(e, side(FALSE, onFalse)))
        }

        private fun bind(code: AExpr.Bind, st0: State): Proof {
            var m = code.m
            var st = st0
            while (m is AExpr.At) {
                st = st.copy(line = m.line)
                m = m.e
            }
            return when {
                m is Prim && m.op == PrimOp.GET_FIELD && !pure -> read(m.args, code, st)
                m is Prim && (m.op == PrimOp.SMART_CAST || m.op == PrimOp.NOT_NULL) -> cast(m, m.args.single(), code, st)
                m is Prim && m.op == PrimOp.PURE -> walk(code.k, st.copy(vars = st.vars + (code.x to subst(m.args.last(), st))))
                m is App && m.head == Id("aGet") && m.args.size == 2 && pure && !local -> arrayRead(m.args[0], m.args[1], code, st)
                m is App && m.head == Id("aSet") && m.args.size == 3 && pure && !local -> arrayWrite(m.args[0], m.args[1], m.args[2], code, st)
                m is App && local && (m.head as? Id)?.text in HEAP_OPS -> heapStep(m, code, st)
                m is AExpr.Call -> call(m, code, st)
                m is Prim -> throw GoalsUnsupported("`${m.name}` is not supported yet")
                else -> throw GoalsUnsupported("`${ArendPrinter.inline((m as? App)?.head ?: m)}` is not supported yet")
            }
        }

        private fun read(args: List<AExpr>, code: AExpr.Bind, st: State): Proof {
            val (lemma, spec, type) = when (args[0]) {
                Rep.IntRep.codec -> Triple("getInt-step", "intField", Id("Int32"))
                Rep.NULLABLE_REF_CODEC -> Triple("getRef-step", "refField", App(Id("Maybe"), listOf(Id("Ref"))))
                else -> throw GoalsUnsupported("reading a field with codec `${ArendPrinter.inline(args[0])}` is not supported yet")
            }
            val value = App(Id(spec), listOf(st.heap, subst(args[1], st), subst(args[2], st)))
            return walk(code.k, st.copy(
                vars = st.vars + (code.x to value), types = st.types + (code.x to type),
                e = App(Id(lemma), listOf(st.e)),
            ))
        }

        /** A smart cast or `!!` ([prim]) of [arg]; the lemmas are named after the combinator, `smartCastR-step`. */
        private fun cast(prim: Prim, arg: AExpr, code: AExpr.Bind, st: State): Proof {
            val kind = prim.name
            val value = subst(arg, st)
            val payload = typeOf(arg, st)?.let(::payload)
            fun continueWith(x: AExpr, st1: State) = walk(code.k, st1.copy(
                vars = st1.vars + (code.x to x),
                types = if (payload != null) st1.types + (code.x to payload) else st1.types,
            ))
            if (value is App && value.head == Id("just") && value.args.size == 1) return continueWith(value.args[0], st)
            if (mode == Mode.TOTAL) return castTotal(prim, value, payload, ::continueWith, st)
            st.casts[value]?.let { (x, fact) -> return continueWith(Id(x), st.copy(e = App(Id("$kind-known"), listOf(Id(fact), st.e)))) }
            val type = payload ?: throw GoalsUnsupported("a smart cast of `${ArendPrinter.inline(value)}`, whose type is unknown")
            val (x, st1) = st.fresh(if (value is Id) "${value.text}!" else "v!")
            val (fact, st2) = st1.fresh("$x-is")
            val (e, st3) = st2.fresh("e")
            val st4 = st3.copy(
                ctx = st3.ctx + Binder(x, type, true) + Binder(fact, Eq(value, App(Id("just"), listOf(Id(x)))), false),
                casts = st3.casts + (value to (x to fact)),
                e = Id(e),
            )
            return Proof.CaseTuple(App(Id("$kind-step"), listOf(st.e)), listOf(x, fact, e), continueWith(Id(x), st4))
        }

        private fun call(m: AExpr.Call, code: AExpr.Bind, st: State): Proof {
            val name = m.function
            if (m.constructor) throw GoalsUnsupported("constructor calls are not supported yet")
            val g = byName[name] ?: throw GoalsUnsupported("it calls ${name.substringAfterLast('.')}, which kt2ard did not translate")
            if (g.pure != pure) throw GoalsUnsupported("calls between tiers are not supported yet")
            val fuel = subst(m.fuel, st)
            val argValues = m.args.map { subst(it, st) }
            if (mode == Mode.TOTAL) return callTotal(g, fuel, argValues, code, st)
            if (mode == Mode.SOUND && g.contract == null) return inline(g, fuel, argValues, code, st)
            val gReadOnly = name in readOnly
            if (mode == Mode.FRAME && !gReadOnly) throw GoalsUnsupported("it calls ${g.displayName}, which may change the heap")
            val specValues = g.specArgs(argValues)
            val line = st.line?.toString() ?: ""
            var st1 = st
            val preProof = if (mode == Mode.SOUND && g.contract!!.hasPre) {
                goal("pre$line", st1, App(Id("${g.name}-pre"), specValues + heapArgs(st.heap)))
            } else null
            val (r, s1) = st1.fresh("r$line"); st1 = s1
            val (h, s2) = st1.fresh("h$line"); st1 = s2
            val (callName, s3) = st1.fresh("call$line"); st1 = s3
            val (e, s4) = st1.fresh("e"); st1 = s4
            val call = Id(callName)
            val frame = App(Id(g.ref("frame")), listOf(fuel) + argValues + heapArgs(st.heap) + call)
            val contract = if (mode == Mode.SOUND) {
                val viewValues = g.viewArgs(argValues)
                if (name == f.function) {
                    // The induction hypothesis.
                    App(Id("${f.name}-sound-fuel"), invsIds + Id("goals") + (if (tgoals != null) listOf(Id("tgoals")) else emptyList()) + calleeParams.values.map(::Id) + fuel + viewValues +
                        heapArgs(st.heap) + listOfNotNull(preProof) + call)
                } else {
                    App(Id(calleeParams.getValue(name)), viewValues + heapArgs(st.heap) + listOfNotNull(preProof) +
                        Implicit(Id(r)) + (if (pure) emptyList() else listOf(Implicit(Id(h)))) + AExpr.Tuple(listOf(fuel, call)))
                }
            } else null
            /** `g-post` of the arguments, followed by [rest]: the result, and the exit heap for tier 2. */
            fun post(vararg rest: AExpr) = App(Id("${g.name}-post"), specValues + heapArgs(st.heap) + rest)
            val type = g.resultType
            val body: (State) -> Proof = { stIn -> walk(code.k, stIn.copy(vars = stIn.vars + (code.x to Id(r)), types = stIn.types + (code.x to type))) }
            if (pure) {
                // `bindR-inv e : \Sigma (r : _) (g ... = rOk r) (k r = rOk result)`.
                val next = st1.copy(e = Id(e))
                val inner = if (contract == null) body(next) else {
                    val (postName, s5) = next.fresh("$r-post")
                    Proof.Let(postName, contract, body(s5.copy(ctx = s5.ctx + Binder(r, type, true) + Binder(postName, post(Id(r)), false))))
                }
                return Proof.CaseTuple(App(Id("bindR-inv"), listOf(st.e)), listOf(r, callName, e), inner)
            }
            val inner: Proof = if (gReadOnly) {
                val next = st1.copy(e = App(Id("heap-subst"), listOf(frame, Id(e))))
                if (contract == null) body(next) else {
                    val (postName, s5) = next.fresh("$r-post")
                    // The contract speaks of the exit heap `h`, which the frame lemma shows is `heap`.
                    Proof.Let(postName, App(Id("transport"), listOf(post(Id(r)), frame, contract)),
                        body(s5.copy(ctx = s5.ctx + Binder(r, type, true) + Binder(postName, post(Id(r), st.heap), false))))
                }
            } else {
                val next = st1.copy(heap = Id(h), e = Id(e))
                if (contract == null) body(next) else {
                    val (postName, s5) = next.fresh("$r-post")
                    Proof.Let(postName, contract,
                        body(s5.copy(ctx = s5.ctx + Binder(r, type, true) + Binder(h, Id("Heap"), true) +
                            Binder(postName, post(Id(r), Id(h)), false))))
                }
            }
            return Proof.CaseTuple(App(Id("bind-inv"), listOf(st.e)), listOf(r, h, callName, e), inner)
        }

        /**
         * Walks the code of [g], which has no contract, in place of the call `g fuel args >>= \lam x => k`.
         * Each return of `g` with a value `v` continues with `k v`.
         */
        private fun inline(g: CodeFunction, fuel: AExpr, argValues: List<AExpr>, code: AExpr.Bind, st0: State): Proof {
            var st = st0
            val line = st.line?.toString() ?: ""
            val (r, s1) = st.fresh("r$line"); st = s1
            val (h1, s2) = st.fresh("h$line"); st = s2
            val (callName, s3) = st.fresh("call$line"); st = s3
            val (rest, s4) = st.fresh("e"); st = s4
            val (alias, s5) = st.fresh("n"); st = s5
            val (pred, s6) = st.fresh("fuel"); st = s6
            val (e, s7) = st.fresh("e"); st = s7
            val outcome = if (pure) App(Id("rOk"), listOf(Id(r))) else App(Id("ok"), listOf(Id(r), Id(h1)))
            val callType = Eq(App(Id(g.function), listOf(Id(alias)) + argValues + heapArgs(st.heap)), outcome)
            val ret = Return { value, end, stEnd ->
                val proceed = App(Id(if (pure) "bindR-inline" else "bind-inline"), listOf(st0.e, Id(callName), end))
                walk(code.k, stEnd.copy(
                    vars = st0.vars + (code.x to value), types = st0.types + (code.x to g.resultType), joins = st0.joins,
                    e = proceed, line = st0.line, ret = st0.ret,
                ))
            }
            val inner = st.copy(
                vars = g.params.map { it.name }.zip(argValues).toMap() + ("fuel" to Id(pred)),
                types = g.params.associate { it.name to it.type } + ("fuel" to Id("Nat")),
                joins = emptyMap(), e = Id(e), line = null, ret = ret,
            )
            val zero = Proof.Term(App(Id("absurd"), listOf(App(Id(lemma("notOk")), listOf(Id(e), Id("idp"))))))
            val unfold = Proof.CaseFuel(fuel, alias, callName, callType, e, pred, zero, walk(g.code, inner))
            val names = if (pure) listOf(r, callName, rest) else listOf(r, h1, callName, rest)
            return Proof.CaseTuple(App(Id(lemma("bind") + "-inv"), listOf(st0.e)), names, unfold)
        }

        private fun jump(k: String, args: List<AExpr>, st: State): Proof {
            val join = st.joins.getValue(k)
            if (args.size != join.params.size) throw GoalsUnsupported("a join point applied to ${args.size} arguments")
            val values = args.map { subst(it, st) }
            // A jump out of a loop (`break`, or the end of a `while` loop) leaves it.
            val left = st.loops.filterKeys { it !in join.loops }.values.map { it.sig.field }
            return walk(join.body, st.copy(
                vars = join.vars + join.params.map { it.first }.zip(values),
                types = join.types + join.params,
                loops = join.loops,
                exited = st.exited + left,
            ))
        }

        private fun leaf(value: AExpr, st: State): Proof {
            if (mode == Mode.TOTAL) return Proof.Term(App(Id(if (local) "ok-leaf" else "okR-leaf"), listOf(st.e)))
            if (mode == Mode.FRAME) {
                if (st.heap != Id("heap")) throw GoalsUnsupported("the heap changes")
                return Proof.Term(App(Id("ok-heap"), listOf(st.e)))
            }
            val v = subst(value, st)
            st.ret?.let { return it.proceed(v, st.e, st) }
            val specArgs = f.specParams.map { Id(it.name) }
            if (local) {
                // The heap is private: the postcondition speaks of the value only.
                val goalProof = goal("ret${st.line ?: ""}", st, App(Id("${f.name}-post"), specArgs + v))
                val motive = AExpr.Lam(listOf("r", "_"), App(Id("${f.name}-post"), specArgs + Id("r")))
                return Proof.Term(App(Id("ok-end"), listOf(motive, st.e, goalProof)))
            }
            if (pure) {
                val goalProof = goal("ret${st.line ?: ""}", st, App(Id("${f.name}-post"), specArgs + v))
                val motive = App(Id("${f.name}-post"), specArgs)
                return Proof.Term(App(Id("okR-end"), listOf(motive, st.e, goalProof)))
            }
            val target = App(Id("${f.name}-post"), specArgs + listOf(Id("heap"), v, st.heap))
            val goalProof = goal("ret${st.line ?: ""}", st, target)
            val motive = App(Id("${f.name}-post"), specArgs + Id("heap"))
            return Proof.Term(App(Id("ok-end"), listOf(motive, st.e, goalProof)))
        }

        private fun fail(st: State): Proof =
            if (mode == Mode.TOTAL) Proof.Term(App(Id("absurd"), listOf(goal("throw${st.line ?: ""}", st, Id("Empty")))))
            else Proof.Term(App(Id("absurd"), listOf(App(Id(lemma("notOk")), listOf(st.e, Id("idp"))))))

        /**
         * A smart cast or `!!` of [value] when proving that the code returns. If nothing on the path
         * shows that [value] is not null, the goal `castL` (or `nullL` for `!!`) asks why.
         */
        private fun castTotal(prim: Prim, value: AExpr, payload: AExpr?, continueWith: (AExpr, State) -> Proof, st: State): Proof {
            val kind = prim.name
            st.casts[value]?.let { (x, fact) -> return continueWith(Id(x), st.copy(e = App(Id("$kind-known"), listOf(Id(fact), st.e)))) }
            val type = payload ?: throw GoalsUnsupported("a smart cast of `${ArendPrinter.inline(value)}`, whose type is unknown")
            val (x, st1) = st.fresh(if (value is Id) "${value.text}!" else "v!")
            val (fact, st2) = st1.fresh("$x-is")
            // The cast fails: impossible, by a condition on the path or by a goal.
            val isNothing = App(Id("isNothing"), listOf(value))
            val known = st2.ctx.firstNotNullOfOrNull { b ->
                when (b.type) {
                    Eq(isNothing, FALSE) -> Id(b.name)
                    Eq(App(Id("not"), listOf(isNothing)), TRUE) -> App(Id("not-true"), listOf(Id(b.name)))
                    else -> null
                }
            }
            val onNothing = if (known != null) {
                Proof.Term(App(Id("absurd"), listOf(Id("(false/=true (inv (${ArendPrinter.inline(known)}) *> pmap isNothing $fact))"))))
            } else {
                val failing = st2.copy(ctx = st2.ctx + Binder(fact, Eq(value, Id("nothing")), false))
                Proof.Term(App(Id("absurd"), listOf(goal((if (prim.op == PrimOp.NOT_NULL) "null" else "cast") + (st.line ?: ""), failing, Id("Empty")))))
            }
            val st3 = st2.copy(
                ctx = st2.ctx + Binder(x, type, true) + Binder(fact, Eq(value, App(Id("just"), listOf(Id(x)))), false),
                casts = st2.casts + (value to (x to fact)),
                e = App(Id("$kind-known"), listOf(Id(fact), st.e)),
            )
            return Proof.CaseMaybe(value, fact, x, onNothing, continueWith(Id(x), st3))
        }

        /**
         * A call when proving that the code returns: the callee returns, by its termination (or, for
         * a recursive call, by induction), given its precondition (`tpreL`) and a smaller measure (`decL`).
         */
        private fun callTotal(g: CodeFunction, fuel: AExpr, argValues: List<AExpr>, code: AExpr.Bind, st0: State): Proof {
            if (g.function != f.function && g.contract?.hasMeasure != true) {
                throw GoalsUnsupported("it calls ${g.displayName}, which has no measure, so nothing says it returns")
            }
            var st = st0
            val line = st.line?.toString() ?: ""
            val specValues = g.specArgs(argValues)
            val pre = if (g.contract!!.hasPre) goal("tpre$line", st, App(Id("${g.name}-pre"), specValues)) else null
            val calleeMeasure = App(Id("${g.name}-measure"), specValues)
            val measure = App(Id("${f.name}-measure"), f.specParams.map { Id(it.name) })
            val dec = goal("dec$line", st, Eq(App(Id("ltN"), listOf(calleeMeasure, measure)), TRUE))
            // The measures are given, so that Arend does not unfold `ltN` while guessing them.
            val enough = App(Id("ltN-below"), listOf(Implicit(calleeMeasure), Implicit(measure), Implicit(fuel), dec, Id("enough")))
            val viewValues = g.viewArgs(argValues)
            val run = if (g.function == f.function) {
                App(Id("okR-of"), listOf(App(Id("${f.name}-terminates-fuel"),
                    invsIds + Id("goals") + statefulCallees(f).map { Id("${it.name}-c") } + calleeParams.values.map(::Id) + fuel + viewValues + listOfNotNull(pre) + enough + Id("idp"))))
            } else {
                App(Id(calleeParams.getValue(g.function)), viewValues + listOfNotNull(pre) + fuel + enough)
            }
            val (r, s1) = st.fresh("r$line"); st = s1
            val (callName, s2) = st.fresh("call$line"); st = s2
            val after = st.copy(
                vars = st.vars + (code.x to Id(r)), types = st.types + (code.x to g.resultType),
                ctx = st.ctx + Binder(r, g.resultType, true),
                e = App(Id("bindR-ok"), listOf(Id(callName), st.e)),
            )
            if (g.changed.isEmpty()) return Proof.CaseTuple(run, listOf(r, callName), walk(code.k, after))
            // The code goes on with the arrays as [g] leaves them, of which its contract says what is known.
            val (postName, s3) = after.fresh("$r-post")
            val contract = App(Id("${g.name}-c"), viewValues + listOfNotNull(pre) + Implicit(Id(r)) + AExpr.Tuple(listOf(fuel, Id(callName))))
            val post = App(Id("${g.name}-post"), specValues + Id(r))
            return Proof.CaseTuple(run, listOf(r, callName), Proof.Let(postName, contract,
                walk(code.k, s3.copy(ctx = s3.ctx + Binder(postName, post, false)))))
        }

        /**
         * A `while` or `for` loop, by its invariant `invs.loopL` (L = the loop's line), with
         * `loopR-sound`/`forR-sound` for a contract and `loopR-total`/`forR-total` for termination.
         * The invariant holds at the start (`enterL`) and of each state an iteration goes on with
         * (`nextL`); an iteration starts from it, and so does the code after a `for` loop. Code after a
         * `while` loop is reached by a jump from inside the iteration. For termination the loop's
         * measure is below the function's at the start (`fitL`), so that the fuel suffices, and goes
         * down with each iteration (`downL`).
         */
        private fun loop(code: Prim, st0: State): Proof {
            if (local) return loopLocal(code, st0)
            if (!pure) throw GoalsUnsupported("loops in heap code are not supported yet")
            if (mode == Mode.FRAME) throw GoalsUnsupported("loops are not supported in frame lemmas yet")
            if (st0.ret != null) throw GoalsUnsupported("a loop in an inlined callee is not supported yet")
            val isFor = code.op == PrimOp.FOR
            val a = code.args
            val stateType = (a[0] as? Implicit)?.arg ?: throw GoalsUnsupported("a loop without its state type")
            val body = a[if (isFor) 8 else 4] as? AExpr.Lam ?: throw GoalsUnsupported("a loop body that is not a lambda")
            val exit = if (isFor) a[9] as? AExpr.Lam ?: throw GoalsUnsupported("a loop exit that is not a lambda") else null
            val sig = signature(code, isFor, stateType, body, st0)
            val n = sig.stateTypes.size
            val line = sig.line
            val fixed = f.specParams.map { Id(it.name) } + sig.env.map { subst(Id(it), st0) }
            val first = if (isFor) subst(a[3], st0) else null
            val more = if (isFor) subst(a[4], st0) else null
            val last = if (isFor) subst(a[5], st0) else null
            val stepValue = if (isFor) subst(a[6], st0) else null
            val init = components(subst(a[if (isFor) 7 else 3], st0), n)
            fun inv(index: List<AExpr>, state: List<AExpr>) = App(Id("invs.${sig.field}"), fixed + index + state)
            fun measure(index: List<AExpr>, state: List<AExpr>) = App(Id("invs.${sig.field}-measure"), fixed + index + state)
            val entry = if (isFor) listOf(first!!, more!!) else emptyList()
            var st = st0

            // The motives: the invariant, and the measure, of the packed state.
            val motive: (List<AExpr>, List<AExpr>) -> AExpr = { idx, state -> inv(idx, state) }
            // The motives' variables are bound in the motives only, so they need not be fresh for the rest.
            fun lam(f: (List<AExpr>, List<AExpr>) -> AExpr): AExpr {
                val (sv, s1) = st.fresh("s")
                if (!isFor) return AExpr.Lam(listOf(sv), f(emptyList(), components(Id(sv), n)))
                val (iv, s2) = s1.fresh("i")
                val (mv, _) = s2.fresh("more")
                return AExpr.Lam(listOf(iv, mv, sv), f(listOf(Id(iv), Id(mv)), components(Id(sv), n)))
            }
            val invMotive = lam(motive)
            val total = mode == Mode.TOTAL
            var enter = goal((if (total) "tenter" else "enter") + line, st, inv(entry, init))
            var entered: Pair<String, AExpr>? = null
            val head = if (total) {
                // The measure at the start fits, given the invariant there.
                val (started, s1) = st.fresh("start$line"); st = s1
                entered = started to enter
                enter = Id(started)
                val measureMotive = lam { idx, state -> measure(idx, state) }
                val fMeasure = App(Id("${f.name}-measure"), f.specParams.map { Id(it.name) })
                val start = measure(entry, init)
                val fit = goal("fit$line", st.copy(ctx = st.ctx + Binder(started, inv(entry, init), false)),
                    Eq(App(Id("ltN"), listOf(start, fMeasure)), TRUE))
                val enough = App(Id("ltN-below"), listOf(Implicit(start), Implicit(fMeasure), Implicit(Id("fuel")), fit, Id("enough")))
                App(Id(if (isFor) "forR-total" else "loopR-total"), listOf(st.e, invMotive, measureMotive, enter, enough))
            } else {
                val post = f.specParams.map { Id(it.name) }.let { if (it.isEmpty()) Id("${f.name}-post") else App(Id("${f.name}-post"), it) }
                App(Id(if (isFor) "forR-sound" else "loopR-sound"), listOf(st.e, invMotive, post, enter))
            }

            /** The lambda for an iteration (with [again]) or for the code after a `for` loop. */
            fun premise(codeParams: List<String>, inner: AExpr, again: String?, more: AExpr): LamProof {
                var s = st
                val names = mutableListOf<String>()
                var vars = s.vars
                var types = s.types
                var ctx = withoutExited(s.ctx, s.exited)
                var index: AExpr? = null
                if (isFor) {
                    val (iv, s1) = s.fresh(kotlinName(body.params[0])); s = s1
                    names += iv
                    index = Id(iv)
                    if (codeParams.size == 3) {
                        vars = vars + (codeParams[0] to Id(iv))
                        types = types + (codeParams[0] to Id("Int32"))
                    }
                    ctx = ctx + Binder(iv, Id("Int32"), true, sig.field)
                }
                val stateParam = codeParams[if (isFor && codeParams.size == 3) 1 else 0]
                val comps = sig.binders.takeLast(n).map { (name, _) -> val (c, s1) = s.fresh(name); s = s1; c }
                val sVar = when (n) {
                    0 -> "_"
                    1 -> comps[0]
                    else -> { val (sv, s1) = s.fresh("s"); s = s1; sv }
                }
                names += sVar
                when (n) {
                    0 -> {}
                    1 -> { vars = vars + (stateParam to Id(comps[0])); types = types + (stateParam to sig.stateTypes[0]) }
                    else -> vars = vars + (stateParam to AExpr.Tuple(comps.map(::Id)))
                }
                ctx = ctx + comps.zip(sig.stateTypes).map { (c, t) -> Binder(c, t, true, sig.field) }
                val state = comps.map(::Id)
                val idx = if (isFor) listOf(index!!, more) else emptyList()
                var againName: String? = null
                if (again != null) { val (ag, s1) = s.fresh("again"); s = s1; againName = ag; names += ag }
                val (o, s2) = s.fresh("o"); s = s2
                if (total) names += "{$o}"
                val (invName, s3) = s.fresh("inv$line"); s = s3
                names += invName
                ctx = ctx + Binder(invName, inv(idx, state), false, sig.field)
                var loops = s.loops
                if (again != null) {
                    val (ih, s4) = s.fresh("ih$line"); s = s4
                    names += ih
                    loops = loops + (again to LoopCtx(sig, ih, fixed, index, last, stepValue, state))
                }
                val (run, s5) = s.fresh("run"); s = s5
                names += run
                val inside = s.copy(vars = vars, types = types, ctx = ctx, loops = loops, e = Id(run),
                    exited = if (again == null) s.exited + sig.field else s.exited)
                return LamProof(names, if (n >= 2) comps to sVar else null, walk(inner, inside))
            }
            val lams = mutableListOf(premise(body.params, body.body, body.params.last(), TRUE))
            if (exit != null) lams += premise(exit.params, exit.body, null, FALSE)
            val apply = Proof.Apply(head, lams)
            return entered?.let { (name, value) -> Proof.Let(name, value, apply) } ?: apply
        }

        /** `again s'`: the iteration goes on from `s'`, which satisfies the invariant (`nextL`) and has a smaller measure (`downL`). */
        private fun again(loop: LoopCtx, code: App, st: State): Proof {
            val arg = subst(code.args.singleOrNull() ?: throw GoalsUnsupported("a loop's `again` with ${code.args.size} arguments"), st)
            val sig = loop.sig
            if (local) {
                // The arrays the loop writes go on with their current models, and every array is still held.
                val state = components(arg, sig.stateTypes.size)
                val next = if (sig.isFor) {
                    listOf(App(Id("iadd"), listOf(loop.index!!, loop.step!!)), App(Id("not"), listOf(App(Id("ieq"), listOf(loop.index, loop.last!!)))))
                } else emptyList()
                val models = sig.arrays.map { r -> arrayAt(r, st).model }
                val lengths = sig.arrays.map { r -> arrayAt(r, st).lenProof }
                val invNext = App(Id("invs.${sig.field}"), loop.fixed + next + state + models)
                if (mode != Mode.TOTAL) {
                    val inv = goal("next${sig.line}", st, invNext)
                    return Proof.Term(App(Id(loop.ih), listOf(arg, st.heap, AExpr.Tuple(models + lengths + st.arrays.map { it.hold } + inv), st.e)))
                }
                val now = if (sig.isFor) listOf(loop.index!!, TRUE) else emptyList()
                val m = { idx: List<AExpr>, s: List<AExpr> -> App(Id("invs.${sig.field}-measure"), loop.fixed + idx + s) }
                val down = Eq(App(Id("ltN"), listOf(m(next, state), m(now, loop.current))), TRUE)
                val both = goal("tnext${sig.line}", st, AExpr.Sigma(listOf(invNext, down)))
                val (name, _) = st.fresh("next${sig.line}")
                return Proof.Let(name, both, Proof.Term(App(Id(loop.ih), listOf(arg, st.heap,
                    AExpr.Tuple(models + lengths + st.arrays.map { it.hold } + AExpr.Proj(Id(name), 1)), AExpr.Proj(Id(name), 2), st.e))))
            }
            val state = components(arg, sig.stateTypes.size)
            val next = if (sig.isFor) {
                listOf(App(Id("iadd"), listOf(loop.index!!, loop.step!!)), App(Id("not"), listOf(App(Id("ieq"), listOf(loop.index, loop.last!!)))))
            } else emptyList()
            val invNext = App(Id("invs.${sig.field}"), loop.fixed + next + state)
            if (mode != Mode.TOTAL) return Proof.Term(App(Id(loop.ih), listOf(arg, goal("next${sig.line}", st, invNext), st.e)))
            // For termination, one goal per way of going on: the invariant, and a smaller measure.
            val now = if (sig.isFor) listOf(loop.index!!, TRUE) else emptyList()
            val m = { idx: List<AExpr>, s: List<AExpr> -> App(Id("invs.${sig.field}-measure"), loop.fixed + idx + s) }
            val down = Eq(App(Id("ltN"), listOf(m(next, state), m(now, loop.current))), TRUE)
            val both = goal("tnext${sig.line}", st, AExpr.Sigma(listOf(invNext, down)))
            val (name, _) = st.fresh("next${sig.line}")
            return Proof.Let(name, both, Proof.Term(App(Id(loop.ih), listOf(arg, AExpr.Proj(Id(name), 1), AExpr.Proj(Id(name), 2), st.e))))
        }

        /**
         * `aGet xs i >>=R \lam x => k`: a run that returns read in bounds (`bL`, a fact); for termination,
         * the index must be in bounds (`boundsL`, a goal). Either way the walk goes on with `nth xs i`.
         */
        private fun arrayRead(array: AExpr, index: AExpr, code: AExpr.Bind, st: State): Proof {
            val xs = subst(array, st)
            val i = subst(index, st)
            val inBounds = Eq(App(Id("ltN"), listOf(i, App(Id("alen"), listOf(xs)))), TRUE)
            val element = App(Id("nth"), listOf(xs, i))
            val elementType = typeOf(array, st)?.let { t -> if (t is App && t.head == Id("Arr") && t.args.size == 1) t.args[0] else null }
            fun next(st1: State) = walk(code.k, st1.copy(
                vars = st1.vars + (code.x to element),
                types = if (elementType != null) st1.types + (code.x to elementType) else st1.types,
            ))
            val line = st.line?.toString() ?: ""
            val (fact, st1) = st.fresh("b$line")
            val known = st.ctx.firstOrNull { !it.implicit && it.type == inBounds }
            if (mode == Mode.TOTAL) {
                // Shown by a goal, and then a fact under the name the contract's walk gives it.
                if (known != null) return next(st1.copy(e = App(Id("aGetR-total"), listOf(Id(known.name), st.e))))
                val q = goal("bounds$line", st, inBounds)
                return Proof.Let(fact, q, next(st1.copy(ctx = st1.ctx + Binder(fact, inBounds, false), e = App(Id("aGetR-total"), listOf(Id(fact), st.e)))))
            }
            val (e, st2) = st1.fresh("e")
            // A read of the same element again teaches nothing new.
            return Proof.CaseTuple(App(Id("aGetR-step"), listOf(st.e)), listOf(fact, e),
                next(st2.copy(ctx = if (known != null) st2.ctx else st2.ctx + Binder(fact, inBounds, false), e = Id(e))))
        }

        /**
         * `aSet xs i v >>=R \lam xs' => k`, a write in state-passing code: as [arrayRead], the index was in
         * bounds (`bL`) or must be (`boundsL`), and the walk goes on with `aset xs i v`.
         */
        private fun arrayWrite(array: AExpr, index: AExpr, value: AExpr, code: AExpr.Bind, st: State): Proof {
            val xs = subst(array, st)
            val i = subst(index, st)
            val inBounds = Eq(App(Id("ltN"), listOf(i, App(Id("alen"), listOf(xs)))), TRUE)
            val arrayType = typeOf(array, st)
            val changed = App(Id("aset"), listOf(xs, i, subst(value, st)))
            fun next(st1: State) = walk(code.k, st1.copy(
                vars = st1.vars + (code.x to changed),
                types = if (arrayType != null) st1.types + (code.x to arrayType) else st1.types,
            ))
            val line = st.line?.toString() ?: ""
            val (fact, st1) = st.fresh("b$line")
            val known = st.ctx.firstOrNull { !it.implicit && it.type == inBounds }
            if (mode == Mode.TOTAL) {
                if (known != null) return next(st1.copy(e = App(Id("aSetR-total"), listOf(Id(known.name), st.e))))
                val q = goal("bounds$line", st, inBounds)
                return Proof.Let(fact, q, next(st1.copy(ctx = st1.ctx + Binder(fact, inBounds, false), e = App(Id("aSetR-total"), listOf(Id(fact), st.e)))))
            }
            val (e, st2) = st1.fresh("e")
            return Proof.CaseTuple(App(Id("aSetR-step"), listOf(st.e)), listOf(fact, e),
                next(st2.copy(ctx = if (known != null) st2.ctx else st2.ctx + Binder(fact, inBounds, false), e = Id(e))))
        }

        // Tier 1: arrays on the private heap, by their models

        private fun arrayAt(ref: Int, st: State): HeapArray =
            st.arrays.firstOrNull { it.ref == ref } ?: throw GoalsUnsupported("array $ref is not allocated here")

        private fun arrayOf(ref: AExpr, st: State): HeapArray {
            val n = (subst(ref, st) as? Id)?.text?.toIntOrNull()
                ?: throw GoalsUnsupported("an array reference `${ArendPrinter.inline(ref)}` that is not known here")
            return arrayAt(n, st)
        }

        private fun intOnly(codecOrKind: AExpr) {
            if (codecOrKind != Id("cInt") && codecOrKind != Id("kInt")) throw GoalsUnsupported("arrays of other elements than `Int` are not supported yet")
        }

        /**
         * A heap operation of tier 1 code, `op ... >>= \lam x => k`, on the arrays' models: an allocation
         * adds an array (`thaw xs` holds `xs`, `IntArray(n)` holds `aFill 0 n`, `IntArray(n) { v }`
         * `aFill v n`), a read gives `nth a i` and a write makes the model `aset a i v` (both with the
         * fact `bL` that the index was in bounds), `size` is `aSize a`, and `freeze` an array `b` with the
         * fact `SameArr b a`. The proof applies the step lemmas of `Kt.Models` and keeps, for each array,
         * a proof that the current heap holds it.
         */
        private fun heapStep(m: App, code: AExpr.Bind, st0: State): Proof {
            val total = mode == Mode.TOTAL
            var st = st0
            // Steps before the first line of code get the function's line, so that goal names stay apart.
            val line = (st.line ?: f.line).toString()
            val a = m.args
            fun fresh(base: String): String { val (n, s1) = st.fresh(base); st = s1; return n }
            fun go(value: AExpr, type: AExpr, s: State) = walk(code.k, s.copy(vars = s.vars + (code.x to value), types = s.types + (code.x to type)))
            /** The arrays other than [except], still held after a step whose frame lemma is [frame]. */
            fun framed(except: Int?, frame: String, lets: MutableList<Pair<String, AExpr>>): List<HeapArray> = st.arrays.filter { it.ref != except }.map { old ->
                val name = fresh("held")
                lets += name to App(Id("holds-frame"), listOf(old.hold, App(Id(frame), listOf(Id("${old.ref}"), Id("idp")))))
                old.copy(hold = Id(name))
            }
            /**
             * A side condition of a step, [fact], under the name [name]: a fact on the path may already say
             * it. A contract's walk learns it from the step (the run went on), so it only becomes a fact; a
             * termination walk must show it, by a goal [goalBase] whose proof it binds to [name], so that
             * both walks have the same facts. Returns the proof, and the `\let` to add if any.
             */
            fun side(name: String, goalBase: String, fact: AExpr, lets: MutableList<Pair<String, AExpr>>): AExpr {
                st.ctx.firstOrNull { !it.implicit && it.type == fact }?.let { return Id(it.name) }
                st = st.copy(ctx = st.ctx + Binder(name, fact, false))
                if (total) lets += name to goal(goalBase + line, st.copy(ctx = st.ctx.dropLast(1)), fact)
                return Id(name)
            }
            fun inBounds(i: AExpr, model: AExpr) = Eq(App(Id("ltN"), listOf(i, App(Id("alen"), listOf(model)))), TRUE)
            fun withLets(lets: List<Pair<String, AExpr>>, p: Proof) = lets.foldRight(p) { (nm, v), acc -> Proof.Let(nm, v, acc) }
            val int32 = Implicit(Id("Int32"))
            val front = listOf(int32, Implicit(Id("_")), Implicit(Id("cInt")), Implicit(Id("kInt")), Implicit(Id("0")), Id("intArr"))
            /** `{h} {r} {a} held`: which array a step is about, given rather than inferred from the run. */
            fun at(arr: HeapArray) = listOf(Implicit(st.heap), Implicit(Id("${arr.ref}")), Implicit(arr.model), arr.hold)
            val noCodec = listOf(int32, Implicit(Id("_")), Implicit(Id("cInt")), Implicit(Id("kInt")))
            when (val op = (m.head as Id).text) {
                "thaw", "newArray", "newArrayOf" -> {
                    val (n, hn) = st.next ?: throw GoalsUnsupported("an allocation inside a loop is not supported yet")
                    val names = mutableListOf<String>()
                    val pre = mutableListOf<Pair<String, AExpr>>()
                    var sizes: Pair<AExpr, List<String>>? = null
                    val lemmaApp: AExpr
                    val model: AExpr
                    val len: AExpr
                    val given = listOf(Implicit(Id("_")), Implicit(st.heap), Implicit(Id("$n")))
                    when (op) {
                        "thaw" -> {
                            intOnly(a[0]); intOnly(a[1])
                            val xs = subst(a[2], st)
                            // An argument has fewer than 2^31 elements: then its size is its length and is not negative.
                            val size = goal((if (total) "tsize" else "size") + line, st, Eq(App(Id("ltN"), listOf(App(Id("alen"), listOf(xs)), Id("2147483648"))), TRUE))
                            val fits = fresh("fits$line"); val sz = fresh("sz$line"); val pos = fresh("n$line")
                            st = st.copy(ctx = st.ctx + Binder(sz, Eq(App(Id("alen"), listOf(xs)), App(Id("aSize"), listOf(xs))), false) +
                                Binder(pos, Eq(App(Id("isNeg"), listOf(App(Id("aSize"), listOf(xs)))), FALSE), false))
                            sizes = App(Id("size-facts"), listOf(xs, size)) to listOf(fits, sz, pos)
                            lemmaApp = App(Id("thaw-holds"), front + listOf(Implicit(xs)) + given + listOf(st.e, hn, Id("idp"), Id(fits)))
                            model = xs
                            len = App(Id("alen"), listOf(xs))
                        }
                        else -> {
                            intOnly(a[0])
                            len = subst(a[1], st)
                            val x = if (op == "newArray") Id("0") else {
                                val v = subst(a[2], st)
                                (v as? App)?.takeIf { it.head == Id("vInt") && it.args.size == 1 }?.args?.single()
                                    ?: throw GoalsUnsupported("an array filled with `${ArendPrinter.inline(v)}`")
                            }
                            val nonneg = Eq(App(Id("isNeg"), listOf(len)), FALSE)
                            val nn = fresh("n$line")
                            lemmaApp = if (total) {
                                // For termination the size must not be negative.
                                val q = side(nn, "nonneg", nonneg, pre)
                                if (op == "newArray") App(Id("newArray-total"), front + listOf(Implicit(len)) + given + listOf(st.e, q, hn, Id("idp")))
                                else App(Id("newArrayOf-total"), front + listOf(Implicit(len), x) + given + listOf(st.e, q, hn, Id("idp")))
                            } else {
                                names += nn
                                side(nn, "nonneg", nonneg, pre)
                                if (op == "newArray") App(Id("newArray-holds"), front + listOf(Implicit(len)) + given + listOf(st.e, hn, Id("idp")))
                                else App(Id("newArrayOf-holds"), front + listOf(Implicit(len), x) + given + listOf(st.e, hn, Id("idp")))
                            }
                            model = App(Id("aFill"), listOf(int32, x, len))
                        }
                    }
                    val h2 = fresh("h"); val held = fresh("held"); val frame = fresh("frame"); val next = fresh("next"); val e = fresh("e")
                    names += listOf(h2, held, frame, next, e)
                    val lets = mutableListOf<Pair<String, AExpr>>()
                    val kept = framed(null, frame, lets)
                    val inner = st.copy(heap = Id(h2), e = Id(e), next = (n + 1) to Id(next),
                        arrays = kept + HeapArray(n, model, Id(held), kotlinName(code.x), len, Id("idp")))
                    val step = Proof.CaseTuple(lemmaApp, names, withLets(lets, go(Id("$n"), Id("Ref"), inner)))
                    val sized = sizes?.let { (app, ns) -> Proof.CaseTuple(app, ns, step) } ?: step
                    return withLets(pre, sized)
                }
                "arrGet" -> {
                    intOnly(a[0])
                    val arr = arrayOf(a[1], st)
                    val i = subst(a[2], st)
                    val b = fresh("b$line")
                    val pre = mutableListOf<Pair<String, AExpr>>()
                    val q = side(b, "bounds", inBounds(i, arr.model), pre)
                    val value = App(Id("nth"), listOf(arr.model, i))
                    if (total) {
                        return withLets(pre, go(value, Id("Int32"),
                            st.copy(e = App(Id("arrGet-total"), noCodec + at(arr) + listOf(Implicit(i), Implicit(Id("_")), Implicit(Id("_")), q, st.e)))))
                    }
                    val e = fresh("e")
                    return Proof.CaseTuple(App(Id("arrGet-holds"), noCodec + at(arr) + listOf(Implicit(i), st.e)), listOf(b, e),
                        go(value, Id("Int32"), st.copy(e = Id(e))))
                }
                "arrSet" -> {
                    intOnly(a[0])
                    val arr = arrayOf(a[1], st)
                    val i = subst(a[2], st)
                    val v = subst(a[3], st)
                    val b = fresh("b$line")
                    val pre = mutableListOf<Pair<String, AExpr>>()
                    val q = side(b, "bounds", inBounds(i, arr.model), pre)
                    val h2 = fresh("h"); val held = fresh("held"); val frame = fresh("frame"); val same = fresh("next"); val e = fresh("e")
                    val lets = mutableListOf<Pair<String, AExpr>>()
                    val others = framed(arr.ref, frame, lets)
                    val updated = arr.copy(model = App(Id("aset"), listOf(arr.model, i, v)), hold = Id(held),
                        lenProof = App(Id("aset-len"), listOf(int32, Implicit(arr.model), Implicit(arr.len), arr.lenProof, i, v)))
                    val inner = st.copy(heap = Id(h2), e = Id(e),
                        next = st.next?.let { (n, p) -> n to Id("($same *> ${ArendPrinter.inline(p)})") },
                        arrays = (others + updated).sortedBy { it.ref })
                    val step = if (total) App(Id("arrSet-total"), front + at(arr) + listOf(Id("idp"), Implicit(i), Implicit(v), Implicit(Id("_")), Implicit(Id("_")), q, st.e))
                        else App(Id("arrSet-holds"), front + at(arr) + listOf(Id("idp"), Implicit(i), Implicit(v), st.e))
                    return withLets(pre, Proof.CaseTuple(step, (if (total) emptyList() else listOf(b)) + listOf(h2, held, frame, same, e),
                        withLets(lets, go(AExpr.unit, AExpr.Sigma(emptyList()), inner))))
                }
                "arrSize" -> {
                    val arr = arrayOf(a[0], st)
                    return go(App(Id("aSize"), listOf(arr.model)), Id("Int32"), st.copy(e = App(Id("arrSize-holds"), noCodec + at(arr) + listOf(st.e))))
                }
                "freeze" -> {
                    intOnly(a[0])
                    val arr = arrayOf(a[2], st)
                    val b = fresh(kotlinName(code.x)); val same = fresh("same"); val e = fresh("e")
                    val arrType = App(Id("Arr"), listOf(Id("Int32")))
                    return Proof.CaseTuple(App(Id(if (total) "freeze-total-bind" else "freeze-holds-bind"), front + at(arr) + listOf(st.e)), listOf(b, same, e),
                        go(Id(b), arrType, st.copy(ctx = st.ctx + Binder(b, arrType, true) + Binder(same, App(Id("SameArr"), listOf(Id(b), arr.model)), false), e = Id(e))))
                }
                "arrIsEmpty", "arrIsNotEmpty", "arrLastIndex" -> {
                    val arr = arrayOf(a[0], st)
                    val (value, type) = when (op) {
                        "arrIsEmpty" -> App(Id("aIsEmpty"), listOf(arr.model)) to Id("Bool")
                        "arrIsNotEmpty" -> App(Id("aIsNotEmpty"), listOf(arr.model)) to Id("Bool")
                        else -> App(Id("aLastIndex"), listOf(arr.model)) to Id("Int32")
                    }
                    return go(value, type, st.copy(e = App(Id("$op-holds"), noCodec + at(arr) + listOf(st.e))))
                }
                "arrMax" -> {
                    // `max()`: the array was not empty (a fact, or for termination a goal), and the result is `amax`.
                    val arr = arrayOf(a[0], st)
                    val value = App(Id("amax"), listOf(arr.model))
                    val nonempty = Eq(App(Id("ltN"), listOf(Id("0"), App(Id("alen"), listOf(arr.model)))), TRUE)
                    val pin = listOf(Implicit(Id("_")), Implicit(st.heap), Implicit(Id("${arr.ref}")), Implicit(arr.model), arr.hold)
                    val ne = fresh("ne$line")
                    val pre = mutableListOf<Pair<String, AExpr>>()
                    val q = side(ne, "nonempty", nonempty, pre)
                    if (total) return withLets(pre, go(value, Id("Int32"), st.copy(e = App(Id("arrMax-total"), pin + listOf(Implicit(Id("_")), Implicit(Id("_")), q, st.e)))))
                    val e = fresh("e")
                    return Proof.CaseTuple(App(Id("arrMax-holds"), pin + listOf(st.e)), listOf(ne, e), go(value, Id("Int32"), st.copy(e = Id(e))))
                }
                else -> throw GoalsUnsupported("`$op` is not supported yet")
            }
        }

        /** `freeze` as the last step of a tier 1 body: the result has the elements of the array's model (`same`). */
        private fun freezeEnd(code: App, st0: State): Proof {
            intOnly(code.args[0])
            val arr = arrayOf(code.args[2], st0)
            // A held array always freezes.
            val pin = listOf(Implicit(Id("Int32")), Implicit(Id("cInt")), Implicit(Id("kInt")), Implicit(Id("0")))
            val where = listOf(Implicit(st0.heap), Implicit(Id("${arr.ref}")), Implicit(arr.model), arr.hold)
            if (mode == Mode.TOTAL) return Proof.Term(App(Id("freeze-total"), pin + where + st0.e))
            val (same, st) = st0.fresh("same")
            val arrType = App(Id("Arr"), listOf(Id("Int32")))
            val ctx = st.ctx + Binder("result", arrType, true) + Binder(same, App(Id("SameArr"), listOf(Id("result"), arr.model)), false)
            val g = goal("ret${st.line ?: ""}", st.copy(ctx = ctx), App(Id("${f.name}-post"), f.specParams.map { Id(it.name) } + Id("result")))
            return Proof.Let(same, App(Id("freeze-holds"), pin + Id("intArr") + where + st.e), Proof.Term(g))
        }

        /**
         * A loop of tier 1 code, by `forK-sound`/`loopK-sound`: its invariant also takes the models of the
         * arrays the loop writes, and the proof carries, from one iteration to the next, that the heap holds
         * every array.
         */
        private fun loopLocal(code: Prim, st0: State): Proof {
            val total = mode == Mode.TOTAL
            if (st0.ret != null) throw GoalsUnsupported("a loop in an inlined callee is not supported yet")
            val isFor = code.op == PrimOp.FOR
            val a = code.args
            val stateType = (a[0] as? Implicit)?.arg ?: throw GoalsUnsupported("a loop without its state type")
            val body = a[if (isFor) 8 else 4] as? AExpr.Lam ?: throw GoalsUnsupported("a loop body that is not a lambda")
            val exit = if (isFor) a[9] as? AExpr.Lam ?: throw GoalsUnsupported("a loop exit that is not a lambda") else null
            val sig = signature(code, isFor, stateType, body, st0)
            val n = sig.stateTypes.size
            val line = sig.line
            val fixed = f.specParams.map { Id(it.name) } + sig.env.map { subst(Id(it), st0) }
            val first = if (isFor) subst(a[3], st0) else null
            val more = if (isFor) subst(a[4], st0) else null
            val last = if (isFor) subst(a[5], st0) else null
            val stepValue = if (isFor) subst(a[6], st0) else null
            val init = components(subst(a[if (isFor) 7 else 3], st0), n)
            val arrType = App(Id("Arr"), listOf(Id("Int32")))
            fun inv(idx: List<AExpr>, state: List<AExpr>, models: List<AExpr>) = App(Id("invs.${sig.field}"), fixed + idx + state + models)
            fun holds(h: AExpr, ref: Int, model: AExpr) = App(Id("Holds"), listOf(Id("cInt"), Id("kInt"), h, Id("$ref"), model))
            var st = st0
            val entry = if (isFor) listOf(first!!, more!!) else emptyList()
            val writtenNow = sig.arrays.map { r -> arrayAt(r, st0).model }
            val lengthsNow = sig.arrays.map { r -> arrayAt(r, st0).lenProof }

            // The motive: the models of the arrays the loop writes, every array held, and the invariant.
            val motive = run {
                val (sv, s1) = st.fresh("s")
                val (hv, s2) = s1.fresh("h")
                var s3 = s2
                val idx = if (isFor) {
                    val (iv, t1) = s3.fresh("i"); val (mv, t2) = t1.fresh("more"); s3 = t2; listOf(iv, mv)
                } else emptyList()
                val modelVars = sig.arrays.map { r -> val (x, t) = s3.fresh(arrayAt(r, st0).name); s3 = t; r to x }.toMap()
                val parts = modelVars.values.map { Id("($it : Arr Int32)") as AExpr } +
                    sig.arrays.map { r -> Eq(App(Id("alen"), listOf(Id(modelVars.getValue(r)))), arrayAt(r, st0).len) } +
                    st0.arrays.map { arr -> holds(Id(hv), arr.ref, modelVars[arr.ref]?.let(::Id) ?: arr.model) } +
                    inv(idx.map(::Id), components(Id(sv), n), sig.arrays.map { Id(modelVars.getValue(it)) })
                AExpr.Lam(idx + listOf(sv, hv), AExpr.Sigma(parts))
            }
            val invEntry = inv(entry, init, writtenNow)
            var enter = goal((if (total) "tenter" else "enter") + line, st, invEntry)
            var entered: Pair<String, AExpr>? = null
            // The types, and a `for` loop's last value and step, are given: Arend would solve them from the run
            // only after it checks the iterations, which need them.
            val given = listOf(Implicit(stateType), Implicit(f.resultType)) +
                (if (isFor) listOf(Implicit(Id("_")), Implicit(Id("_")), Implicit(Id("_")), Implicit(Id("_")), Implicit(Id("_")), Implicit(last!!), Implicit(stepValue!!)) else emptyList())
            val head = if (total) {
                // The measure at the start fits below the function's, given the invariant there.
                val (started, s1) = st.fresh("start$line"); st = s1
                entered = started to enter
                enter = Id(started)
                val measureMotive = run {
                    val (sv, t1) = st.fresh("s")
                    if (!isFor) AExpr.Lam(listOf(sv), App(Id("invs.${sig.field}-measure"), fixed + components(Id(sv), n)))
                    else {
                        val (iv, t2) = t1.fresh("i"); val (mv, _) = t2.fresh("more")
                        AExpr.Lam(listOf(iv, mv, sv), App(Id("invs.${sig.field}-measure"), fixed + listOf(Id(iv), Id(mv)) + components(Id(sv), n)))
                    }
                }
                val fMeasure = App(Id("${f.name}-measure"), f.specParams.map { Id(it.name) })
                val startMeasure = App(Id("invs.${sig.field}-measure"), fixed + entry + init)
                val fit = goal("fit$line", st.copy(ctx = st.ctx + Binder(started, invEntry, false)), Eq(App(Id("ltN"), listOf(startMeasure, fMeasure)), TRUE))
                val enough = App(Id("ltN-below"), listOf(Implicit(startMeasure), Implicit(fMeasure), Implicit(Id("fuel")), fit, Id("enough")))
                App(Id(if (isFor) "forK-total" else "loopK-total"), given + listOf(st.e, motive, measureMotive,
                    AExpr.Tuple(writtenNow + lengthsNow + st0.arrays.map { it.hold } + enter), enough))
            } else {
                val post = App(Id("${f.name}-post"), f.specParams.map { Id(it.name) } + Id("result"))
                App(Id(if (isFor) "forK-sound" else "loopK-sound"), given + listOf(st.e, motive, post, AExpr.Tuple(writtenNow + lengthsNow + st0.arrays.map { it.hold } + enter)))
            }

            /** The lambda for an iteration (with [again]) or for the code after a `for` loop. */
            fun premise(codeParams: List<String>, inner: AExpr, again: String?, moreValue: AExpr): LamProof {
                var s = st
                val params = mutableListOf<String>()
                var vars = s.vars
                var types = s.types
                var ctx = withoutExited(s.ctx, s.exited)
                var index: AExpr? = null
                if (isFor) {
                    val (iv, s1) = s.fresh(kotlinName(body.params[0])); s = s1
                    params += iv
                    index = Id(iv)
                    if (codeParams.size == 3) {
                        vars = vars + (codeParams[0] to Id(iv))
                        types = types + (codeParams[0] to Id("Int32"))
                    }
                    ctx = ctx + Binder(iv, Id("Int32"), true, sig.field)
                }
                val stateParam = codeParams[if (isFor && codeParams.size == 3) 1 else 0]
                val comps = sig.binders.dropLast(sig.arrays.size).takeLast(n).map { (name, _) -> val (c, s1) = s.fresh(name); s = s1; c }
                val sVar = when (n) {
                    0 -> "_"
                    1 -> comps[0]
                    else -> { val (sv, s1) = s.fresh("s"); s = s1; sv }
                }
                params += sVar
                when (n) {
                    0 -> {}
                    1 -> { vars = vars + (stateParam to Id(comps[0])); types = types + (stateParam to sig.stateTypes[0]) }
                    else -> vars = vars + (stateParam to AExpr.Tuple(comps.map(::Id)))
                }
                ctx = ctx + comps.zip(sig.stateTypes).map { (c, t) -> Binder(c, t, true, sig.field) }
                if (again != null) { val (ag, s1) = s.fresh("again"); s = s1; params += ag }
                val (hv, s2) = s.fresh("h"); s = s2
                params += hv
                if (total) { val (o, t) = s.fresh("o"); s = t; params += "{$o}" }
                val (iName, s3) = s.fresh("I$line"); s = s3
                params += iName
                // The written arrays' models, and a proof for each array that the heap holds it.
                val models = sig.arrays.associateWith { r -> val (x, t) = s.fresh(arrayAt(r, st0).name); s = t; x }
                ctx = ctx + models.values.map { Binder(it, arrType, true, sig.field) }
                // Each written array keeps its length.
                val lengths = sig.arrays.associateWith { r -> val (x, t) = s.fresh("${arrayAt(r, st0).name}-len"); s = t; x }
                ctx = ctx + sig.arrays.map { r -> Binder(lengths.getValue(r), Eq(App(Id("alen"), listOf(Id(models.getValue(r)))), arrayAt(r, st0).len), false, sig.field) }
                val heldNames = st0.arrays.map { val (x, t) = s.fresh("held"); s = t; x }
                val (invName, s4) = s.fresh("inv$line"); s = s4
                val idx = if (isFor) listOf(index!!, moreValue) else emptyList()
                ctx = ctx + Binder(invName, inv(idx, comps.map(::Id), sig.arrays.map { Id(models.getValue(it)) }), false, sig.field)
                val arrays = st0.arrays.mapIndexed { k, arr ->
                    arr.copy(model = models[arr.ref]?.let(::Id) ?: arr.model, hold = Id(heldNames[k]), lenProof = lengths[arr.ref]?.let(::Id) ?: arr.lenProof)
                }
                var loops = s.loops
                if (again != null) {
                    val (ih, s5) = s.fresh("ih$line"); s = s5
                    params += ih
                    loops = loops + (again to LoopCtx(sig, ih, fixed, index, last, stepValue, comps.map(::Id)))
                }
                val (run, s6) = s.fresh("run"); s = s6
                params += run
                val inside = s.copy(vars = vars, types = types, ctx = ctx, loops = loops, e = Id(run), heap = Id(hv), arrays = arrays, next = null,
                    exited = if (again == null) s.exited + sig.field else s.exited)
                val unpack = (models.values.toList() + sig.arrays.map { lengths.getValue(it) } + heldNames + invName) to iName
                return LamProof(params, if (n >= 2) comps to sVar else null, walk(inner, inside), listOf(unpack))
            }
            val lams = mutableListOf(premise(body.params, body.body, body.params.last(), TRUE))
            if (exit != null) lams += premise(exit.params, exit.body, null, FALSE)
            val apply = Proof.Apply(head, lams)
            return entered?.let { (name, value) -> Proof.Let(name, value, apply) } ?: apply
        }

        /** The arrays (by reference) that [code] writes, through variables bound inside it; `null` if a write's array is not known. */
        private fun writtenArrays(code: AExpr, st: State): List<Int>? {
            val lets = mutableMapOf<String, AExpr>()
            for (x in all(code)) if (x is AExpr.Let && x.strict) lets[x.name] = x.value
            val refs = sortedSetOf<Int>()
            for (x in all(code)) {
                if (x !is App || x.head != Id("arrSet") || x.args.size != 4) continue
                var r = x.args[1]
                var guard = 0
                while (r is Id && r.text in lets && guard++ < 64) r = lets.getValue(r.text)
                refs += (subst(r, st) as? Id)?.text?.toIntOrNull() ?: return null
            }
            return refs.toList()
        }

        /**
         * The field of `f-invariants` for the loop [code], made the first time a walk meets it. Its
         * environment is the code variables the loop reads that are not parameters, by their names in
         * the code; its state, the loop's variables by their Kotlin names.
         */
        private fun signature(code: Prim, isFor: Boolean, stateType: AExpr, body: AExpr.Lam, st: State): LoopSig {
            // What the loop reads after it starts: not its initial state, value and `more`.
            val reads = if (isFor) listOf(code.args[5], code.args[6], code.args[8], code.args[9]) else listOf(code.args[4])
            loopSigs[code]?.let { return it }
            val stateTypes = if (stateType is AExpr.Sigma) stateType.types else listOf(stateType)
            val n = stateTypes.size
            val stateParam = body.params[if (isFor) 1 else 0]
            val stateNames = when (n) {
                0 -> emptyList()
                1 -> listOf(kotlinName(stateParam))
                else -> {
                    val out = arrayOfNulls<String>(n)
                    var e: AExpr = body.body
                    while (true) {
                        while (e is AExpr.At) e = e.e
                        val v = (e as? AExpr.Let)?.value as? AExpr.Proj ?: break
                        if (!e.strict || v.tuple != Id(stateParam) || v.index !in 1..n) break
                        out[v.index - 1] = kotlinName(e.name)
                        e = e.body
                    }
                    out.mapIndexed { i, x -> x ?: "s${i + 1}" }
                }
            }
            val params = f.params.map { it.name }.toSet()
            val env = freeVars(AExpr.Tuple(reads)).filter { it in st.vars && it != "fuel" && it !in params && st.types[it] != Id("Ref") }
            val envTypes = env.map { st.types[it] ?: throw GoalsUnsupported("a loop reads $it, whose type is unknown") }
            val taken = mutableSetOf<String>()
            fun unique(name: String): String {
                var x = name
                while (!taken.add(x)) x = "$x'"
                return x
            }
            val arrays = if (local) writtenArrays(code, st) ?: st.arrays.map { it.ref } else emptyList()
            val binders = f.specParams.map { unique(it.name) to it.type } + env.zip(envTypes).map { (x, t) -> unique(x) to t } +
                (if (isFor) listOf(unique(kotlinName(body.params[0])) to Id("Int32"), unique("more") to Id("Bool")) else emptyList()) +
                stateNames.zip(stateTypes).map { (x, t) -> unique(x) to t } +
                arrays.map { r -> unique(st.arrays.first { it.ref == r }.name) to App(Id("Arr"), listOf(Id("Int32"))) }
            val line = st.line?.toString() ?: ""
            val existing = loopsOf.getOrPut(f.function) { mutableListOf() }
            var field = "loop$line"
            var k = 1
            while (existing.any { it.field == field }) field = "loop$line'${k++}"
            val sig = LoopSig(field, field.removePrefix("loop"), isFor, env, envTypes, stateTypes, binders, arrays)
            loopSigs[code] = sig
            existing += sig
            return sig
        }

        /** Records a goal for the current path and returns its use in the proof. */
        private fun goal(base: String, st: State, target: AExpr): AExpr {
            var name = base
            var i = 1
            while (name in goalNames) name = "$base'${i++}"
            goalNames += name
            val needed = tokens(target).toMutableSet()
            val kept = mutableListOf<Binder>()
            for (b in st.ctx.reversed()) {
                if (!b.implicit || b.name in needed) {
                    kept += b
                    needed += tokens(b.type)
                }
            }
            val binders = kept.reversed()
            val args = binders.map { if (it.implicit) Implicit(Id(it.name)) else Id(it.name) }
            // The same goal among the termination goals: its statement, or the first part of one that also
            // asks for a smaller measure.
            tgoals?.firstOrNull { tg -> tg.binders == binders && (tg.target == target || (tg.target as? AExpr.Sigma)?.types?.firstOrNull() == target) }?.let { tg ->
                goalNames -= name
                sharedUsed = true
                val app = App(Id("tgoals.${tg.name}"), args)
                return if (tg.target == target) app else AExpr.Proj(app, 1)
            }
            goals += Goal(name, binders, target)
            return App(Id("goals.$name"), args)
        }
    }

    // Terms

    private fun subst(e: AExpr, st: State): AExpr = when (e) {
        is Id -> st.vars[e.text] ?: e.also {
            // An array literal `(x :: y :: nil)` is text, so a variable in it that the goals name otherwise would be wrong.
            if ("::" in e.text && e.text.split(NAME_SEPARATORS).any { x -> st.vars[x].let { it != null && it != Id(x) } }) {
                throw GoalsUnsupported("an array literal of computed values is not supported yet")
            }
        }
        is App -> App(subst(e.head, st), e.args.map { subst(it, st) })
        is Implicit -> Implicit(subst(e.arg, st))
        is AExpr.Tuple -> AExpr.Tuple(e.items.map { subst(it, st) })
        is AExpr.Proj -> subst(e.tuple, st).let { t -> if (t is AExpr.Tuple && e.index in 1..t.items.size) t.items[e.index - 1] else AExpr.Proj(t, e.index) }
        is AExpr.At -> subst(e.e, st)
        is AExpr.Sigma -> e
        is Prim -> Prim(e.op, e.name, e.args.map { subst(it, st) })
        is AExpr.Call -> AExpr.Call(e.function, subst(e.fuel, st), e.args.map { subst(it, st) }, e.constructor)
        is Eq -> Eq(subst(e.lhs, st), subst(e.rhs, st))
        else -> throw GoalsUnsupported("a ${e::class.simpleName} inside a value")
    }

    /** The [n] components of a loop's state [s]: none, `s` itself, or its projections. */
    private fun components(s: AExpr, n: Int): List<AExpr> = when {
        n == 0 -> emptyList()
        n == 1 -> listOf(s)
        s is AExpr.Tuple && s.items.size == n -> s.items
        else -> (1..n).map { AExpr.Proj(s, it) }
    }

    /** A code variable's Kotlin name: without the version suffix that each assignment adds (`lo'2`). */
    private fun kotlinName(x: String) = x.replace(VERSION, "")

    /** The variables [e] reads that it does not bind, in order of first use. */
    private fun freeVars(e: AExpr): List<String> {
        val out = LinkedHashSet<String>()
        fun go(e: AExpr, bound: Set<String>) {
            when (e) {
                is Id -> if (e.text !in bound) out += e.text
                is AExpr.Lam -> go(e.body, bound + e.params)
                is AExpr.Let -> {
                    e.type?.let { go(it, bound) }
                    go(e.value, bound + e.params.map { it.first })
                    go(e.body, bound + e.name)
                }
                is AExpr.Bind -> { go(e.m, bound); go(e.k, bound + e.x) }
                else -> for (c in children(e)) go(c, bound)
            }
        }
        go(e, emptySet())
        return out.toList()
    }

    /**
     * The literal a condition reduces to by the defining clauses of `Kt.Base`, or the condition itself.
     * A condition Arend reduces to `true` or `false` makes the `if` reduce too, so it must not be split
     * on: the lemmas `if-true`/`if-false` would no longer find an `if` in the code.
     */
    private fun simplify(e: AExpr): AExpr = when (evaluate(e)) {
        true -> TRUE
        false -> FALSE
        null -> e
    }

    private fun evaluate(e: AExpr): Boolean? {
        if (e == TRUE) return true
        if (e == FALSE) return false
        if (e !is App || e.head !is Id) return null
        val a = e.args
        return when ((e.head as Id).text) {
            "not" -> a.singleOrNull()?.let(::evaluate)?.not()
            "and" -> if (a.size != 2) null else when (evaluate(a[0])) {
                true -> evaluate(a[1])
                false -> false
                null -> null
            }
            "or" -> if (a.size != 2) null else when (evaluate(a[0])) {
                true -> true
                false -> evaluate(a[1])
                null -> null
            }
            "xor" -> if (a.size != 2) null else when (evaluate(a[0])) {
                false -> evaluate(a[1])
                true -> evaluate(a[1])?.not()
                null -> null
            }
            "beq" -> if (a.size != 2) null else evaluate(App(Id("not"), listOf(App(Id("xor"), a))))
            "isNothing" -> when (shape(a.singleOrNull())) {
                Shape.NOTHING -> true
                Shape.JUST -> false
                else -> null
            }
            // `| nothing, nothing => true | just x, just y => eq x y | _, _ => false`
            "eqMaybe" -> if (a.size != 3) null else when (shape(a[1]) to shape(a[2])) {
                Shape.NOTHING to Shape.NOTHING -> true
                Shape.JUST to Shape.JUST -> evaluate(App(a[0], listOf((a[1] as App).args[0], (a[2] as App).args[0])))
                Shape.NOTHING to Shape.JUST, Shape.JUST to Shape.NOTHING -> false
                else -> null
            }
            else -> null
        }
    }

    private enum class Shape { NOTHING, JUST, OTHER }

    private fun shape(e: AExpr?): Shape = when {
        e == Id("nothing") -> Shape.NOTHING
        e is App && e.head == Id("just") && e.args.size == 1 -> Shape.JUST
        else -> Shape.OTHER
    }

    private fun typeOf(e: AExpr, st: State): AExpr? = when (e) {
        is Id -> st.types[e.text]
        is AExpr.At -> typeOf(e.e, st)
        is App -> if (e.head == Id("just") && e.args.size == 1) typeOf(e.args[0], st)?.let { App(Id("Maybe"), listOf(it)) } else null
        else -> null
    }

    private fun payload(t: AExpr): AExpr? = if (t is App && t.head == Id("Maybe") && t.args.size == 1) t.args[0] else null

    /**
     * [ctx] without what loops already left introduced: their variables, and every fact that mentions
     * one. A later loop's invariant carries what it needs of them.
     */
    private fun withoutExited(ctx: List<Binder>, exited: Set<String>): List<Binder> {
        if (exited.isEmpty()) return ctx
        val dropped = ctx.filter { it.loop != null && it.loop in exited }.map { it.name }.toMutableSet()
        var changed = true
        while (changed) {
            changed = false
            for (b in ctx) if (b.name !in dropped && !b.implicit && tokens(b.type).any { it in dropped }) { dropped += b.name; changed = true }
        }
        return ctx.filter { it.name !in dropped }
    }

    /**
     * The identifiers [e] mentions, which decide the binders a goal keeps. An identifier node can be
     * a qualified name (`TreeNode.left`) or a literal, so its text is split into names.
     */
    private fun tokens(e: AExpr): Set<String> =
        all(e).filterIsInstance<Id>().flatMap { it.text.split(NAME_SEPARATORS) }.toSet()

    // Rendering

    private fun renderGoal(g: Goal, out: MutableList<String>) {
        val groups = mutableListOf<String>()
        var pending = mutableListOf<Binder>()
        fun flushImplicit(): String {
            if (pending.isEmpty()) return ""
            val parts = mutableListOf<String>()
            var i = 0
            while (i < pending.size) {
                var j = i
                while (j + 1 < pending.size && pending[j + 1].type == pending[i].type) j++
                parts += "{" + pending.subList(i, j + 1).joinToString(" ") { it.name } + " : ${ArendPrinter.inline(pending[i].type)}}"
                i = j + 1
            }
            pending = mutableListOf()
            return parts.joinToString(" ")
        }
        for (b in g.binders) {
            if (b.implicit) pending += b
            else groups += listOf(flushImplicit(), "(${b.name} : ${ArendPrinter.inline(b.type)})").filter { it.isNotEmpty() }.joinToString(" ")
        }
        flushImplicit().takeIf { it.isNotEmpty() }?.let(groups::add)
        if (groups.isEmpty()) {
            out += "  | ${g.name} : ${ArendPrinter.inline(g.target)}"
            return
        }
        out += "  | ${g.name} : \\Pi ${groups.first()}"
        for (group in groups.drop(1)) out += "      $group"
        out += "      -> ${ArendPrinter.inline(g.target)}"
    }

    private fun render(p: Proof, indent: Int, out: MutableList<String>) {
        val pad = "  ".repeat(indent)
        when (p) {
            is Proof.Term -> out += pad + ArendPrinter.inline(p.e)
            is Proof.Apply -> {
                out += pad + ArendPrinter.inline(p.head)
                for (l in p.lams) {
                    out += "$pad  (\\lam ${l.params.joinToString(" ")} =>"
                    for ((names, s) in l.more + listOfNotNull(l.destructure)) out += "$pad    \\let (${names.joinToString(", ")}) => $s \\in"
                    render(l.body, indent + 2, out)
                    out += "$pad  )"
                }
            }
            is Proof.CaseBool -> {
                val c = ArendPrinter.inline(p.cond)
                out += "$pad\\case $c \\as cond!, idp : $c = cond! \\with {"
                out += "$pad  | true, ${p.fact} =>"
                render(p.onTrue, indent + 2, out)
                out += "$pad  | false, ${p.fact} =>"
                render(p.onFalse, indent + 2, out)
                out += "$pad}"
            }
            is Proof.CaseTuple -> {
                out += "$pad\\case ${ArendPrinter.inline(p.scrutinee)} \\with {"
                out += "$pad  | (${p.names.joinToString(", ")}) =>"
                render(p.body, indent + 2, out)
                out += "$pad}"
            }
            is Proof.Let -> {
                out += "$pad\\let ${p.name} => ${ArendPrinter.inline(p.value)} \\in"
                render(p.body, indent, out)
            }
            is Proof.CaseMaybe -> {
                val v = ArendPrinter.inline(p.value)
                out += "$pad\\case $v \\as m!, idp : $v = m! \\with {"
                out += "$pad  | nothing, ${p.fact} =>"
                render(p.onNothing, indent + 2, out)
                out += "$pad  | just ${p.x}, ${p.fact} =>"
                render(p.onJust, indent + 2, out)
                out += "$pad}"
            }
            is Proof.CaseFuel -> {
                out += "$pad\\case ${ArendPrinter.inline(p.fuel)} \\as ${p.alias}, ${p.call} : ${ArendPrinter.inline(p.callType)} \\with {"
                out += "$pad  | 0, ${p.e} =>"
                render(p.zero, indent + 2, out)
                out += "$pad  | suc ${p.pred}, ${p.e} =>"
                render(p.suc, indent + 2, out)
                out += "$pad}"
            }
        }
    }

    companion object {
        private val TRUE = Id("true")
        private val FALSE = Id("false")
        private val NAME_SEPARATORS = Regex("[\\s(){},.]+")
        private val VERSION = Regex("'\\d+$")
        private val HEAP_OPS = setOf(
            "thaw", "newArray", "newArrayOf", "arrGet", "arrSet", "arrSize", "freeze",
            "arrIsEmpty", "arrIsNotEmpty", "arrLastIndex", "arrMax",
        )

        private fun children(e: AExpr): List<AExpr> = when (e) {
            is App -> listOf(e.head) + e.args
            is Implicit -> listOf(e.arg)
            is AExpr.Lam -> listOf(e.body)
            is AExpr.Let -> e.params.map { it.second } + listOfNotNull(e.type, e.value, e.body)
            is AExpr.Case -> listOf(e.scrutinee) + e.clauses.map { it.second }
            is AExpr.Tuple -> e.items
            is AExpr.Proj -> listOf(e.tuple)
            is AExpr.Bind -> listOf(e.m, e.k)
            is AExpr.Sigma -> e.types
            is AExpr.At -> listOf(e.e)
            is AExpr.Call -> listOf(e.fuel) + e.args
            is AExpr.Jump -> e.args
            is Prim -> e.args
            is Eq -> listOf(e.lhs, e.rhs)
            is Id -> emptyList()
        }

        private fun all(e: AExpr): Sequence<AExpr> = sequence {
            yield(e)
            for (c in children(e)) yieldAll(all(c))
        }

        /** The translated functions [code] calls, by their qualified Arend names, in order; constructors excluded. */
        fun userCalls(code: AExpr): List<String> =
            all(code).filterIsInstance<AExpr.Call>().filter { !it.constructor }.map { it.function }.toList()
    }
}
