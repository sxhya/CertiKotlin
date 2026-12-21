package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import certikotlin.kt2ard.backend.arend.AExpr.App
import certikotlin.kt2ard.backend.arend.AExpr.Id
import certikotlin.kt2ard.backend.arend.AExpr.Implicit
import certikotlin.kt2ard.backend.arend.ARaw
import certikotlin.kt2ard.backend.arend.ArendPrinter

/** A function with a contract, as goal generation sees it: its specification and its translated body. */
class GoalFunction(
    val spec: FunctionSpec,
    /** The Arend types of [FunctionSpec.params], in order. */
    val paramTypes: List<AExpr>,
    val resultType: AExpr,
    /** The body: the code after `| suc fuel =>`. */
    val code: AExpr,
    /** The effect tier ([Effects]): 0 and 1 are functions of values to a `Result`, 2 of the heap. */
    val tier: Int = 2,
) {
    val pure get() = tier < 2
}

/** A construct that goal generation does not handle yet. */
class GoalsUnsupported(message: String) : Exception(message)

/** What goal generation produced for one function. */
sealed interface GoalResult {
    /** `f-goals`, a record of plain propositions, and `f-sound`, which proves `f-contract` from them. */
    class Generated(val decls: List<ARaw>) : GoalResult
    class Skipped(val reason: String) : GoalResult
}

/**
 * Proof goals for contracts (verification conditions), in the style of Rattle: the walk through the
 * generated code is done here, once, and the user proves only plain Arend propositions.
 *
 * For a function `f` with a contract, the goals are the fields of the record `f-goals`, one per path
 * through the code to a `return` (`retL`, after the Kotlin line `L` of the return), and one per call
 * to a function with preconditions on that path (`preL`). A goal quantifies over what is known on
 * its path: the arguments and the entry heap (implicit), the preconditions (`pre`), the outcome of
 * every condition (`cL : <condition> = true`), the value found by every smart cast or `!!`
 * (`x! : T` with `x!-is : x = just x!`), and the result of every call (`rL`) with the callee's
 * postconditions about it (`rL-post`). Fields read from the heap appear as `intField heap p i` and
 * `refField heap p i`, the functions specifications use. A return goal states `f-post` of the
 * returned value; a call goal states the callee's `-pre`.
 *
 * `f-sound goals` proves `f-contract`. It is generated alongside the goals and checked by Arend, so
 * it is not trusted. It goes by induction on fuel, stepping through the code with the lemmas of
 * `Kt.Lemmas` (`bind-inv`, `if-true`, `getInt-step`, `smartCast-step`, ...), and uses the contracts of
 * the functions `f` calls: its own for recursive calls, and parameters `g-c : g-contract` for others.
 *
 * Callees that only read the heap get a lemma `g-frame : g ... heap = ok r h' -> h' = heap`, proved
 * the same way, so that goals after such a call still talk about the same `heap`.
 *
 * A function of tier 0 has no heap: its goals quantify over its arguments only, field reads of
 * value classes are plain accessor applications in them, and its `-sound` steps through `Result`
 * with the `R` lemmas (`bindR-inv`, `ifR-true`, `smartCastR-step`, ...).
 *
 * Supported so far: conditions, local values, join points, field reads of `Int` and nullable
 * references, smart casts, `!!`, and calls to functions with contracts (other than mutual
 * recursion). Loops, writes, other library calls and tier 1 bodies make generation skip the
 * function, which then keeps only its contract.
 */
class Goals(private val functions: List<GoalFunction>) {
    private val byName = functions.associateBy { it.spec.function }

    /** Functions proved not to change the heap, with their `-frame` lemmas. */
    val frames: Map<String, ARaw>

    init {
        var readOnly = functions.filter { !it.pure && !writes(it.code) }.map { it.spec.function }.toSet()
        var proofs: Map<String, ARaw>
        while (true) {
            val current = readOnly
            proofs = buildMap {
                for (f in functions) {
                    if (f.spec.function !in current) continue
                    if (userCalls(f.code).any { it !in current }) continue
                    try {
                        put(f.spec.function, frame(f, current))
                    } catch (_: GoalsUnsupported) {
                    }
                }
            }
            if (proofs.keys == current) break
            readOnly = proofs.keys
        }
        frames = proofs
    }

    fun generate(f: GoalFunction): GoalResult = try {
        if (f.tier == 1) throw GoalsUnsupported("its body runs on a private heap (tier 1), which goal generation does not support yet")
        GoalResult.Generated(sound(f))
    } catch (e: GoalsUnsupported) {
        GoalResult.Skipped(e.message ?: "unsupported")
    }

    // The two walks

    private fun frame(f: GoalFunction, readOnly: Set<String>): ARaw {
        val walker = Walker(f, Mode.FRAME, readOnly, emptyMap())
        val proof = walker.run()
        val s = f.spec
        val lines = mutableListOf<String>()
        lines += "-- ${s.kotlinName} does not change the heap."
        lines += "\\func ${s.name}-frame${functionBinders(f)} {result : ${ArendPrinter.inline(f.resultType)}} {heap' : Heap}"
        lines += "  (returns : ${s.function} ${callArgs(f)} = ok result heap') : heap' = heap \\elim fuel"
        lines += "  | 0 => absurd (notOk returns idp)"
        lines += "  | suc fuel =>"
        render(proof, 2, lines)
        return ARaw(lines)
    }

    private fun sound(f: GoalFunction): List<ARaw> {
        val calls = userCalls(f.code).distinct()
        for (q in calls) {
            val g = byName[q] ?: throw GoalsUnsupported("it calls ${q.substringAfterLast('.')}, which has no contract")
            if (q != f.spec.function && f.spec.function in reachable(g)) {
                throw GoalsUnsupported("mutual recursion with ${g.spec.kotlinName} is not supported yet")
            }
        }
        val callees = calls.filter { it != f.spec.function }.map { byName.getValue(it) }
        val calleeParams = LinkedHashMap<String, String>()
        for (g in callees) {
            var n = "${g.spec.name}-c"
            var i = 1
            while (n in calleeParams.values) n = "${g.spec.name}-c'${i++}"
            calleeParams[g.spec.function] = n
        }
        val walker = Walker(f, Mode.SOUND, frames.keys, calleeParams)
        val proof = walker.run()
        val s = f.spec
        val goalLines = mutableListOf<String>()
        goalLines += "-- Proof goals of ${s.kotlinName} (${s.fileName}:${s.contract.line}): `${s.name}-sound` proves its contract from"
        goalLines += "-- them. One per path to a return (`retL`, L = line of the return) and per call to a function with"
        goalLines += "-- preconditions (`preL`). `cL` is a condition at line L, `x!` the value of a smart cast or `!!` of"
        goalLines += "-- `x`, `rL` the result of the call at line L and `rL-post` what its contract says about it."
        goalLines += "\\record ${s.name}-goals"
        for (g in walker.goals) renderGoal(g, goalLines)

        val calleeBinders = callees.joinToString("") { " (${calleeParams.getValue(it.spec.function)} : ${it.spec.ref("contract")})" }
        val heap = if (f.pure) "" else " heap"
        val pre = if (s.hasPre) " (pre : ${s.ref("pre")}${specArgs(f)}$heap)" else ""
        val soundLines = mutableListOf<String>()
        soundLines += "-- The contract of ${s.kotlinName}, from its goals" + (if (callees.isEmpty()) "." else " and the contracts of the functions it calls.")
        soundLines += "\\func ${s.name}-sound (goals : ${s.ref("goals")})$calleeBinders${functionBinders(f)}$pre"
        if (f.pure) {
            soundLines += "  {result : ${ArendPrinter.inline(f.resultType)}}"
            soundLines += "  (returns : ${s.function} ${callArgs(f)} = rOk result)"
            soundLines += "  : ${s.ref("post")}${specArgs(f)} result \\elim fuel"
            soundLines += "  | 0 => absurd (notOkR returns idp)"
        } else {
            soundLines += "  {result : ${ArendPrinter.inline(f.resultType)}} {heap' : Heap}"
            soundLines += "  (returns : ${s.function} ${callArgs(f)} = ok result heap')"
            soundLines += "  : ${s.ref("post")}${specArgs(f)} heap result heap' \\elim fuel"
            soundLines += "  | 0 => absurd (notOk returns idp)"
        }
        soundLines += "  | suc fuel =>"
        render(proof, 2, soundLines)
        return listOf(ARaw(goalLines), ARaw(soundLines))
    }

    private fun functionBinders(f: GoalFunction) =
        " (fuel : Nat)" + f.spec.params.zip(f.paramTypes).joinToString("") { (p, t) -> " (${p.name} : ${ArendPrinter.inline(t)})" } +
            (if (f.pure) "" else " (heap : Heap)")

    private fun callArgs(f: GoalFunction) =
        (listOf("fuel") + f.spec.params.map { it.name } + listOfNotNull("heap".takeIf { !f.pure })).joinToString(" ")

    private fun specArgs(f: GoalFunction) = f.spec.specParams.joinToString("") { " ${it.name}" }

    private fun reachable(g: GoalFunction): Set<String> {
        val seen = mutableSetOf<String>()
        val todo = ArrayDeque(listOf(g.spec.function))
        while (todo.isNotEmpty()) {
            val q = todo.removeFirst()
            for (c in byName[q]?.let { userCalls(it.code) }.orEmpty()) if (seen.add(c)) todo.addLast(c)
        }
        return seen
    }

    // The symbolic walk

    private enum class Mode { FRAME, SOUND }

    private data class Binder(val name: String, val type: AExpr, val implicit: Boolean)

    private class Goal(val name: String, val binders: List<Binder>, val target: AExpr)

    /** A join point: `\let k (params) => body`, closing over the variables at its definition. */
    private data class Join(val params: List<Pair<String, AExpr>>, val body: AExpr, val vars: Map<String, AExpr>, val types: Map<String, AExpr>)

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
        /** Smart casts done on this path: the cast value's text -> (variable, fact). */
        val casts: Map<String, Pair<String, String>>,
        val used: Set<String>,
        val e: AExpr,
        val line: Int?,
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
    }

    private inner class Walker(
        val f: GoalFunction,
        val mode: Mode,
        val readOnly: Set<String>,
        val calleeParams: Map<String, String>,
    ) {
        val goals = mutableListOf<Goal>()
        private val goalNames = mutableSetOf<String>()
        private val s = f.spec
        private val pure = f.pure

        /** The heap, as an argument of specifications: none for a function of values. */
        private fun heapArgs(h: AExpr): List<AExpr> = if (pure) emptyList() else listOf(h)

        private fun lemma(name: String) = if (pure) "${name}R" else name

        fun run(): Proof {
            val params = s.params.zip(f.paramTypes)
            val ctx = params.map { (p, t) -> Binder(p.name, t, true) } + (if (pure) emptyList() else listOf(Binder("heap", Id("Heap"), true))) +
                (if (s.hasPre && mode == Mode.SOUND) listOf(Binder("pre", App(Id(s.ref("pre")), specArgIds() + heapArgs(Id("heap"))), false)) else emptyList())
            val used = params.map { it.first.name }.toSet() + calleeParams.values +
                setOf("heap", "pre", "goals", "fuel", "result", "heap'", "returns", "cond!")
            val st = State(
                vars = params.associate { (p, _) -> p.name to Id(p.name) } + ("fuel" to Id("fuel")),
                types = params.associate { (p, t) -> p.name to t } + ("fuel" to Id("Nat")),
                joins = emptyMap(), heap = Id("heap"), ctx = ctx, casts = emptyMap(), used = used,
                e = Id("returns"), line = null,
            )
            return walk(f.code, st)
        }

        private fun specArgIds(): List<AExpr> = s.specParams.map { Id(it.name) }

        private fun walk(code: AExpr, st: State): Proof = when (code) {
            is AExpr.At -> walk(code.e, st.copy(line = code.line))
            is AExpr.Let ->
                if (code.strict) {
                    val type = code.type ?: throw GoalsUnsupported("an untyped local")
                    walk(code.body, st.copy(vars = st.vars + (code.name to subst(code.value, st)), types = st.types + (code.name to type)))
                } else {
                    walk(code.body, st.copy(joins = st.joins + (code.name to Join(code.params, code.value, st.vars, st.types))))
                }
            is AExpr.Bind -> bind(code, st)
            is App -> {
                val head = (code.head as? Id)?.text
                when {
                    head == "if" && code.args.size == 3 -> branch(code.args[0], code.args[1], code.args[2], st)
                    head == lemma("pure") -> leaf(code.args.last(), st)
                    head == lemma("fail") || head == lemma("throw") -> fail(st)
                    head != null && head in st.joins -> jump(head, code.args, st)
                    else -> throw GoalsUnsupported("`${head ?: ArendPrinter.inline(code.head)}` is not supported yet")
                }
            }
            is Id -> when {
                code.text in st.joins -> jump(code.text, emptyList(), st)
                code.text == lemma("noFuel") -> fail(st)
                else -> throw GoalsUnsupported("`${code.text}` is not supported yet")
            }
            else -> throw GoalsUnsupported("${code::class.simpleName} is not supported yet")
        }

        private fun branch(c: AExpr, t: AExpr, e: AExpr, st: State): Proof {
            val cond = simplify(subst(c, st))
            if (cond == TRUE) return walk(t, st)
            if (cond == FALSE) return walk(e, st)
            val (fact, st1) = st.fresh("c${st.line ?: ""}")
            fun side(value: AExpr, step: String) = st1.copy(
                ctx = st1.ctx + Binder(fact, Id("${ArendPrinter.inline(cond)} = ${ArendPrinter.inline(value)}"), false),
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
            val head = ((m as? App)?.head as? Id)?.text
            val args = (m as? App)?.args.orEmpty()
            return when {
                head == "getField" && args.size == 3 && !pure -> read(args, code, st)
                (head == lemma("smartCast") || head == lemma("notNull")) && args.size == 1 -> cast(head, args[0], code, st)
                head == lemma("pure") -> walk(code.k, st.copy(vars = st.vars + (code.x to subst(args.last(), st))))
                head != null && isUserCall(m) -> call(head, args.drop(1), code, st)
                else -> throw GoalsUnsupported("`${head ?: ArendPrinter.inline(m)}` is not supported yet")
            }
        }

        private fun read(args: List<AExpr>, code: AExpr.Bind, st: State): Proof {
            val (lemma, spec, type) = when (ArendPrinter.inline(args[0])) {
                "cInt" -> Triple("getInt-step", "intField", Id("Int32"))
                "cNull cRef" -> Triple("getRef-step", "refField", App(Id("Maybe"), listOf(Id("Ref"))))
                else -> throw GoalsUnsupported("reading a field with codec `${ArendPrinter.inline(args[0])}` is not supported yet")
            }
            val value = App(Id(spec), listOf(st.heap, subst(args[1], st), subst(args[2], st)))
            return walk(code.k, st.copy(
                vars = st.vars + (code.x to value), types = st.types + (code.x to type),
                e = App(Id(lemma), listOf(st.e)),
            ))
        }

        private fun cast(kind: String, arg: AExpr, code: AExpr.Bind, st: State): Proof {
            val value = subst(arg, st)
            val payload = typeOf(arg, st)?.let(::payload)
            fun continueWith(x: AExpr, st1: State) = walk(code.k, st1.copy(
                vars = st1.vars + (code.x to x),
                types = if (payload != null) st1.types + (code.x to payload) else st1.types,
            ))
            if (value is App && value.head == Id("just") && value.args.size == 1) return continueWith(value.args[0], st)
            val key = ArendPrinter.inline(value)
            st.casts[key]?.let { (x, fact) -> return continueWith(Id(x), st.copy(e = App(Id("$kind-known"), listOf(Id(fact), st.e)))) }
            val type = payload ?: throw GoalsUnsupported("a smart cast of `$key`, whose type is unknown")
            val (x, st1) = st.fresh(if (value is Id) "${value.text}!" else "v!")
            val (fact, st2) = st1.fresh("$x-is")
            val (e, st3) = st2.fresh("e")
            val st4 = st3.copy(
                ctx = st3.ctx + Binder(x, type, true) + Binder(fact, Id("$key = just $x"), false),
                casts = st3.casts + (key to (x to fact)),
                e = Id(e),
            )
            return Proof.CaseTuple(App(Id("$kind-step"), listOf(st.e)), listOf(x, fact, e), continueWith(Id(x), st4))
        }

        private fun call(name: String, args: List<AExpr>, code: AExpr.Bind, st: State): Proof {
            if (name.endsWith(".new")) throw GoalsUnsupported("constructor calls are not supported yet")
            val g = byName[name] ?: throw GoalsUnsupported("it calls ${name.substringAfterLast('.')}, which has no contract")
            val gReadOnly = name in readOnly
            if (mode == Mode.FRAME && !gReadOnly) throw GoalsUnsupported("it calls ${g.spec.kotlinName}, which may change the heap")
            val argValues = args.map { subst(it, st) }
            val specValues = g.spec.params.zip(argValues).filter { !it.first.isReceiver }.map { it.second }
            val line = st.line?.toString() ?: ""
            if (g.pure != pure) throw GoalsUnsupported("calls between tiers are not supported yet")
            var st1 = st
            val preProof = if (mode == Mode.SOUND && g.spec.hasPre) {
                goal("pre$line", st1, App(Id(g.spec.ref("pre")), specValues + heapArgs(st.heap)))
            } else null
            val (r, s1) = st1.fresh("r$line"); st1 = s1
            val (h, s2) = st1.fresh("h$line"); st1 = s2
            val (callName, s3) = st1.fresh("call$line"); st1 = s3
            val (e, s4) = st1.fresh("e"); st1 = s4
            val call = Id(callName)
            val calleeArgs = listOf(Id("fuel")) + argValues + heapArgs(st.heap)
            val frame = App(Id(g.spec.ref("frame")), calleeArgs + call)
            val contract = if (mode == Mode.SOUND) {
                val head = if (name == s.function) {
                    App(Id(s.ref("sound")), listOf(Id("goals")) + calleeParams.values.map(::Id))
                } else Id(calleeParams.getValue(name))
                App(head, calleeArgs + listOfNotNull(preProof) + call)
            } else null
            val type = g.resultType
            val body: (State) -> Proof = { stIn -> walk(code.k, stIn.copy(vars = stIn.vars + (code.x to Id(r)), types = stIn.types + (code.x to type))) }
            if (pure) {
                // `bindR-inv e : \Sigma (r : _) (g ... = rOk r) (k r = rOk result)`.
                val next = st1.copy(e = Id(e))
                val inner = if (contract == null) body(next) else {
                    val (post, s5) = next.fresh("$r-post")
                    val postType = App(Id(g.spec.ref("post")), specValues + Id(r))
                    Proof.Let(post, contract, body(s5.copy(ctx = s5.ctx + Binder(r, type, true) + Binder(post, postType, false))))
                }
                return Proof.CaseTuple(App(Id("bindR-inv"), listOf(st.e)), listOf(r, callName, e), inner)
            }
            val inner: Proof = if (gReadOnly) {
                val next = st1.copy(e = App(Id("heap-subst"), listOf(frame, Id(e))))
                if (contract == null) body(next) else {
                    val (post, s5) = next.fresh("$r-post")
                    val postType = App(Id(g.spec.ref("post")), specValues + listOf(st.heap, Id(r), st.heap))
                    val motive = App(Id(g.spec.ref("post")), specValues + listOf(st.heap, Id(r)))
                    Proof.Let(post, App(Id("transport"), listOf(motive, frame, contract)),
                        body(s5.copy(ctx = s5.ctx + Binder(r, type, true) + Binder(post, postType, false))))
                }
            } else {
                val next = st1.copy(heap = Id(h), e = Id(e))
                if (contract == null) body(next) else {
                    val (post, s5) = next.fresh("$r-post")
                    val postType = App(Id(g.spec.ref("post")), specValues + listOf(st.heap, Id(r), Id(h)))
                    Proof.Let(post, contract,
                        body(s5.copy(ctx = s5.ctx + Binder(r, type, true) + Binder(h, Id("Heap"), true) + Binder(post, postType, false))))
                }
            }
            return Proof.CaseTuple(App(Id("bind-inv"), listOf(st.e)), listOf(r, h, callName, e), inner)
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
            if (mode == Mode.FRAME) {
                if (st.heap != Id("heap")) throw GoalsUnsupported("the heap changes")
                return Proof.Term(App(Id("ok-heap"), listOf(st.e)))
            }
            val v = subst(value, st)
            if (pure) {
                val goalProof = goal("ret${st.line ?: ""}", st, App(Id(s.ref("post")), specArgIds() + v))
                val motive = App(Id(s.ref("post")), specArgIds())
                return Proof.Term(App(Id("okR-end"), listOf(motive, st.e, goalProof)))
            }
            val target = App(Id(s.ref("post")), specArgIds() + listOf(Id("heap"), v, st.heap))
            val goalProof = goal("ret${st.line ?: ""}", st, target)
            val motive = App(Id(s.ref("post")), specArgIds() + Id("heap"))
            return Proof.Term(App(Id("ok-end"), listOf(motive, st.e, goalProof)))
        }

        private fun fail(st: State): Proof = Proof.Term(App(Id("absurd"), listOf(App(Id(lemma("notOk")), listOf(st.e, Id("idp"))))))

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

    private fun tokens(e: AExpr): List<String> = ArendPrinter.inline(e).split(Regex("[\\s(){},.]+"))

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
        }
    }

    companion object {
        private val TRUE = Id("true")
        private val FALSE = Id("false")
        private val WRITES = setOf("setField", "arrSet", "newArray", "arrayOf", "newInst", "thaw")
        private val COMBINATORS = setOf("loop", "forProgression", "loopR", "forProgressionR")

        /** A call of a user function or constructor: generated code passes them `fuel` first. */
        private fun isUserCall(e: AExpr): Boolean =
            e is App && e.head is Id && (e.head as Id).text !in COMBINATORS && e.args.firstOrNull() == Id("fuel")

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
            is Id -> emptyList()
        }

        private fun all(e: AExpr): Sequence<AExpr> = sequence {
            yield(e)
            for (c in children(e)) yieldAll(all(c))
        }

        /** The user functions [code] calls, by their qualified Arend names, in order. */
        fun userCalls(code: AExpr): List<String> =
            all(code).filter(::isUserCall).map { ((it as App).head as Id).text }.filter { !it.endsWith(".new") }.toList()

        /** Whether [code] may change the heap by itself: writes, allocation, constructors. */
        fun writes(code: AExpr): Boolean = all(code).any { e ->
            (e is Id && e.text in WRITES) || (isUserCall(e) && ((e as App).head as Id).text.endsWith(".new"))
        }
    }
}
