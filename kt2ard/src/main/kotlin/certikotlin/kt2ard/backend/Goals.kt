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
 * A function with a measure (`f-measure`) also gets termination goals, `f-termination-goals`, and
 * `f-termination`, which proves `f-terminates` from them: the same walk, over any run of the code
 * (`returns : <code> = o`), shows `isOkR o = true`. Each call needs a smaller measure (`decL`) and
 * the callee's precondition (`tpreL`); a smart cast or `!!` that no condition on the path justifies
 * needs a reason (`castL`, `nullL`), and so does a path that throws (`throwL`).
 *
 * The walk reads the structure of the generated code: calls of translated functions are
 * [AExpr.Call]s, jumps to join points [AExpr.Jump]s, and the combinators it steps through
 * [AExpr.Prim]s, so it does not depend on how the code is printed.
 *
 * Each step of a generated proof is bound to a name (`\let e => ifR-true returns c \in`), so that
 * Arend reads its type off the code rather than guessing the code from where the step is used.
 *
 * Supported so far: conditions, local values, join points, field reads of `Int` and nullable
 * references, smart casts, `!!`, calls to functions with contracts (other than mutual recursion)
 * and to non-recursive functions without. Loops, writes, other library calls, calls between tiers
 * and tier 1 bodies make generation skip the function, which then keeps only its contract.
 * Termination goals are for tier 0 only, and do not inline callees.
 */
class Goals(functions: List<CodeFunction>) {
    private val byName = functions.associateBy { it.function }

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

    fun generate(f: CodeFunction): GoalResult = try {
        if (f.tier == 1) throw GoalsUnsupported("its body runs on a private heap (tier 1), which goal generation does not support yet")
        sound(f)
    } catch (e: GoalsUnsupported) {
        GoalResult.Skipped(e.message ?: "unsupported")
    }

    /** `f-termination-goals`, `f-terminates-fuel` and `f-termination`, which proves `f-terminates` from the goals. */
    fun generateTermination(f: CodeFunction): GoalResult = try {
        when (f.tier) {
            1 -> throw GoalsUnsupported("its body runs on a private heap (tier 1), which goal generation does not support yet")
            2 -> throw GoalsUnsupported("termination of functions on the heap is not supported yet")
        }
        termination(f)
    } catch (e: GoalsUnsupported) {
        GoalResult.Skipped(e.message ?: "unsupported")
    }

    private fun termination(f: CodeFunction): GoalResult {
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
        val proof = walker.run()
        val goalLines = mutableListOf<String>()
        goalLines += "-- Termination goals of ${f.displayName} (${f.fileName}:${f.line}): `${f.name}-termination` proves"
        goalLines += "-- `${f.name}-terminates` from them. Each call needs a smaller measure (`decL`) and the callee's"
        goalLines += "-- precondition (`tpreL`); a smart cast (`castL`) or `!!` (`nullL`) that the path does not show to"
        goalLines += "-- succeed needs a reason, and so does a path that throws (`throwL`)."
        goalLines += "\\record ${f.name}-termination-goals"
        for (g in walker.goals) renderGoal(g, goalLines)

        val calleeBinders = callees.joinToString("") { " (${calleeParams.getValue(it.function)} : ${it.name}-terminates)" }
        val specArgs = specArgs(f)
        val pre = if (f.contract!!.hasPre) " (pre : ${f.name}-pre$specArgs)" else ""
        val fuelLines = mutableListOf<String>()
        fuelLines += "-- Termination of ${f.displayName} for a given amount of fuel, by induction on it: every run returns."
        fuelLines += "\\func ${f.name}-terminates-fuel (goals : ${f.name}-termination-goals)$calleeBinders${fuelBinders(f, allParams = false)}$pre"
        fuelLines += "  (enough : ltN (${f.name}-measure$specArgs) fuel = true)"
        fuelLines += "  {o : Result ${ArendPrinter.inline(App(Id("x"), listOf(f.resultType))).removePrefix("x ")}} (returns : ${f.function} ${callArgs(f, allParams = false)} = o) : isOkR o = true \\elim fuel"
        fuelLines += "  | 0 => absurd (false/=true enough)"
        fuelLines += "  | suc fuel =>"
        render(proof, 2, fuelLines)

        val lines = mutableListOf<String>()
        lines += "-- Termination of ${f.displayName}, from its goals" + (if (callees.isEmpty()) "." else " and the termination of the functions it calls.")
        lines += "-- `${f.name}-termination goals${callees.joinToString("") { " " + calleeParams.getValue(it.function) }}` is a proof of `${f.name}-terminates`."
        lines += "\\func ${f.name}-termination (goals : ${f.name}-termination-goals)$calleeBinders"
        for (b in Contracts.terminationBinders(f)) lines += "  $b"
        lines += "  : ${Contracts.terminationResult(f)}"
        val args = (listOf("goals") + calleeParams.values + "fuel" + f.viewParams.map { it.name } +
            listOfNotNull("pre".takeIf { f.contract!!.hasPre }) + "enough").joinToString(" ")
        lines += "  => okR-of (${f.name}-terminates-fuel $args idp)"
        return GoalResult.Generated(listOf(ARaw(goalLines), ARaw(fuelLines), ARaw(lines)), callees)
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
        val walker = Walker(f, Mode.SOUND, frames.keys, calleeParams)
        val proof = walker.run()
        val goalLines = mutableListOf<String>()
        goalLines += "-- Proof goals of ${f.displayName} (${f.fileName}:${f.line}): `${f.name}-sound` proves its contract from"
        goalLines += "-- them. One per path to a return (`retL`, L = line of the return) and per call to a function with a"
        goalLines += "-- precondition (`preL`). `cL` is a condition at line L, `x!` the value of a smart cast or `!!` of"
        goalLines += "-- `x`, `rL` the result of the call at line L and `rL-post` what its contract says about it."
        goalLines += "\\record ${f.name}-goals"
        for (g in walker.goals) renderGoal(g, goalLines)

        val calleeBinders = callees.joinToString("") { " (${calleeParams.getValue(it.function)} : ${it.name}-contract)" }
        val heap = if (f.pure) "" else " heap"
        val pre = if (f.contract!!.hasPre) " (pre : ${f.name}-pre${specArgs(f)}$heap)" else ""
        val fuelLines = mutableListOf<String>()
        fuelLines += "-- The contract of ${f.displayName} for a given amount of fuel, by induction on it."
        fuelLines += "\\func ${f.name}-sound-fuel (goals : ${f.name}-goals)$calleeBinders${fuelBinders(f, allParams = false)}$pre"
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
        soundLines += "-- `${f.name}-sound goals${callees.joinToString("") { " " + calleeParams.getValue(it.function) }}` is a proof of `${f.name}-contract`."
        soundLines += "\\func ${f.name}-sound (goals : ${f.name}-goals)$calleeBinders"
        for (b in Contracts.contractBinders(f)) soundLines += "  $b"
        soundLines += "  : ${Contracts.post(f)}"
        val args = (listOf("goals") + calleeParams.values + "returns.1" + f.viewParams.map { it.name } +
            listOfNotNull("heap".takeIf { !f.pure }, "pre".takeIf { f.contract!!.hasPre }) + "returns.2").joinToString(" ")
        soundLines += "  => ${f.name}-sound-fuel $args"
        return GoalResult.Generated(listOf(ARaw(goalLines), ARaw(fuelLines), ARaw(soundLines)), callees)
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

    private data class Binder(val name: String, val type: AExpr, val implicit: Boolean)

    private class Goal(val name: String, val binders: List<Binder>, val target: AExpr)

    /** A join point: `\let k (params) => body`, closing over the variables at its definition. */
    private data class Join(val params: List<Pair<String, AExpr>>, val body: AExpr, val vars: Map<String, AExpr>, val types: Map<String, AExpr>)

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
    ) {
        fun fresh(base: String): Pair<String, State> {
            var n = base
            var i = 1
            while (n in used) n = "$base'${i++}"
            return n to copy(used = used + n)
        }
    }

    private sealed interface Proof {
        data class Term(val e: AExpr) : Proof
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

    private inner class Walker(
        val f: CodeFunction,
        val mode: Mode,
        val readOnly: Set<String>,
        val calleeParams: Map<String, String>,
    ) {
        val goals = mutableListOf<Goal>()
        private val goalNames = mutableSetOf<String>()
        private val pure = f.pure

        /** The heap, as an argument of specifications: none for a function of values. */
        private fun heapArgs(h: AExpr): List<AExpr> = if (pure) emptyList() else listOf(h)

        private fun lemma(name: String) = if (pure) "${name}R" else name

        fun run(): Proof {
            // A frame lemma quantifies over all parameters; a contract over those of the view.
            val params = if (mode == Mode.FRAME) f.params else f.viewParams
            val ctx = params.map { Binder(it.name, it.type, true) } + (if (pure) emptyList() else listOf(Binder("heap", Id("Heap"), true))) +
                (if (f.contract?.hasPre == true && mode != Mode.FRAME) {
                    listOf(Binder("pre", App(Id("${f.name}-pre"), f.specParams.map { Id(it.name) } + heapArgs(Id("heap"))), false))
                } else emptyList())
            val used = f.params.map { it.name }.toSet() + calleeParams.values +
                setOf("heap", "pre", "goals", "fuel", "result", "heap'", "returns", "cond!", "m!", "enough")
            val vars = f.params.associate { p ->
                p.name to (if (mode != Mode.FRAME && p.isReceiver && f.receiverConstant != null) Id(f.receiverConstant) else Id(p.name))
            }
            val st = State(
                vars = vars + ("fuel" to Id("fuel")),
                types = f.params.associate { it.name to it.type } + ("fuel" to Id("Nat")),
                joins = emptyMap(), heap = Id("heap"), ctx = ctx, casts = emptyMap(), used = used,
                e = Id("returns"), line = null,
            )
            return walk(f.code, st)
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
                    walk(code.body, st.copy(vars = st.vars + (code.name to subst(code.value, st)), types = st.types + (code.name to type)))
                } else {
                    walk(code.body, st.copy(joins = st.joins + (code.name to Join(code.params, code.value, st.vars, st.types))))
                }
            is AExpr.Bind -> bind(code, st)
            is Prim -> when (code.op) {
                PrimOp.IF -> branch(code.args[0], code.args[1], code.args[2], st)
                PrimOp.PURE -> leaf(code.args.last(), st)
                PrimOp.FAIL, PrimOp.THROW, PrimOp.NO_FUEL -> fail(st)
                else -> throw GoalsUnsupported("`${code.name}` is not supported yet")
            }
            is AExpr.Jump -> jump(code.join, code.args, st)
            is App -> throw GoalsUnsupported("`${ArendPrinter.inline(code.head)}` is not supported yet")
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
            return Proof.CaseBool(cond, fact, walk(t, side(TRUE, if (pure) "ifR-true" else "if-true")), walk(e, side(FALSE, if (pure) "ifR-false" else "if-false")))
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
                    App(Id("${f.name}-sound-fuel"), listOf(Id("goals")) + calleeParams.values.map(::Id) + fuel + viewValues +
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
            return walk(join.body, st.copy(
                vars = join.vars + join.params.map { it.first }.zip(values),
                types = join.types + join.params,
            ))
        }

        private fun leaf(value: AExpr, st: State): Proof {
            if (mode == Mode.TOTAL) return Proof.Term(App(Id("okR-leaf"), listOf(st.e)))
            if (mode == Mode.FRAME) {
                if (st.heap != Id("heap")) throw GoalsUnsupported("the heap changes")
                return Proof.Term(App(Id("ok-heap"), listOf(st.e)))
            }
            val v = subst(value, st)
            st.ret?.let { return it.proceed(v, st.e, st) }
            val specArgs = f.specParams.map { Id(it.name) }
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
                    listOf(Id("goals")) + calleeParams.values.map(::Id) + fuel + viewValues + listOfNotNull(pre) + enough + Id("idp"))))
            } else {
                App(Id(calleeParams.getValue(g.function)), viewValues + listOfNotNull(pre) + fuel + enough)
            }
            val (r, s1) = st.fresh("r$line"); st = s1
            val (callName, s2) = st.fresh("call$line"); st = s2
            val rest = walk(code.k, st.copy(
                vars = st.vars + (code.x to Id(r)), types = st.types + (code.x to g.resultType),
                ctx = st.ctx + Binder(r, g.resultType, true),
                e = App(Id("bindR-ok"), listOf(Id(callName), st.e)),
            ))
            return Proof.CaseTuple(run, listOf(r, callName), rest)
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
            goals += Goal(name, binders, target)
            return App(Id("goals.$name"), binders.map { if (it.implicit) Implicit(Id(it.name)) else Id(it.name) })
        }
    }

    // Terms

    private fun subst(e: AExpr, st: State): AExpr = when (e) {
        is Id -> st.vars[e.text] ?: e
        is App -> App(subst(e.head, st), e.args.map { subst(it, st) })
        is Implicit -> Implicit(subst(e.arg, st))
        is AExpr.Tuple -> AExpr.Tuple(e.items.map { subst(it, st) })
        is AExpr.Proj -> AExpr.Proj(subst(e.tuple, st), e.index)
        is AExpr.At -> subst(e.e, st)
        is AExpr.Sigma -> e
        is Prim -> Prim(e.op, e.name, e.args.map { subst(it, st) })
        is AExpr.Call -> AExpr.Call(e.function, subst(e.fuel, st), e.args.map { subst(it, st) }, e.constructor)
        is Eq -> Eq(subst(e.lhs, st), subst(e.rhs, st))
        else -> throw GoalsUnsupported("a ${e::class.simpleName} inside a value")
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
