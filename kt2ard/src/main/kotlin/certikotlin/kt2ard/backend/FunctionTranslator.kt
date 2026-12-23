package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import certikotlin.kt2ard.backend.arend.AExpr.App
import certikotlin.kt2ard.backend.arend.AExpr.Bind
import certikotlin.kt2ard.backend.arend.AExpr.Id
import certikotlin.kt2ard.backend.arend.AExpr.Implicit
import certikotlin.kt2ard.backend.arend.AExpr.Lam
import certikotlin.kt2ard.backend.arend.AExpr.Let
import certikotlin.kt2ard.backend.arend.AExpr.Prim
import certikotlin.kt2ard.backend.arend.ArendPrinter
import certikotlin.kt2ard.backend.arend.PrimOp
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueDeclaration
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrBreak
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrComposite
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrConstKind
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrContinue
import org.jetbrains.kotlin.ir.expressions.IrElseBranch
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionExpression
import org.jetbrains.kotlin.ir.expressions.IrGetObjectValue
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrLoop
import org.jetbrains.kotlin.ir.expressions.IrMemberAccessExpression
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrVararg
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.expressions.IrWhileLoop
import org.jetbrains.kotlin.ir.symbols.IrReturnTargetSymbol
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.parentAsClass
import org.jetbrains.kotlin.ir.expressions.IrReturnableBlock
import org.jetbrains.kotlin.ir.expressions.IrStringConcatenation
import org.jetbrains.kotlin.ir.types.makeNullable
import org.jetbrains.kotlin.ir.util.render
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid

/** A construct outside the subset (or not implemented yet), reported at [element]. */
class Unsupported(val element: IrElement, message: String) : Exception(message)

/** The translation state that follows the code: what each Kotlin variable is now, and where jumps go. */
data class Env(
    val vars: Map<IrValueSymbol, AExpr>,
    val loops: Map<IrLoop, LoopTarget> = emptyMap(),
    val returns: Map<IrReturnTargetSymbol, (AExpr, IrType, Env) -> AExpr> = emptyMap(),
    /** For a variable that names a part of a collection in place: that place, which changes with it. */
    val borrows: Map<IrValueSymbol, Place> = emptyMap(),
) {
    fun withVar(symbol: IrValueSymbol, value: AExpr) = copy(vars = vars + (symbol to value))
}

/**
 * Something that holds a collection and can get a changed one: a variable, or an element of a collection
 * that is itself in such a place. [value] is what it holds; [write] stores a new collection (never
 * `null`, even if the place is [nullable]) and passes the place as it is then on.
 */
class Place(val nullable: Boolean, val value: (Env) -> AExpr, val write: (AExpr, Env, (Place, Env) -> AExpr) -> AExpr)

/** Code for `break` and `continue`, given the variables' values at the jump. */
class LoopTarget(val breakCode: (Env) -> AExpr, val continueCode: (Env) -> AExpr)

typealias ValueK = (AExpr, Env) -> AExpr
typealias StmtK = (Env) -> AExpr

/**
 * Translates the body of one Kotlin function to Arend in continuation-passing style.
 *
 * Every translation function receives the code that follows as a continuation `k` and returns
 * Arend code of type `M R`, where `R` is [resultType] and `M` is `KM` in [Mode.HEAP] and `Result` in
 * [Mode.PURE] (see [Mode]). Effectful operations become `m >>= \lam t => k t` (`>>=R` in pure
 * code); `return` ignores `k`; a construct whose continuation is reached from several branches binds
 * it once as a join point (`\let k (x : T) ... : M R => ... \in`).
 *
 * Instances of value classes are values in both modes: their fields are read with the data type's
 * accessors and they are built with its constructor. Arrays are heap references in heap code and
 * `Arr` values in pure code. Heap code calls a function of tier 0 or 1, which takes and returns
 * arrays as values, by freezing its array arguments and thawing its array result.
 *
 * Mutable locals are not heap cells: each assignment binds a new Arend variable, a join point
 * takes the variables a construct assigns as parameters, and a loop carries them as its state.
 *
 * In pure code an array that changes is like a mutable local (state passing, [Ownership]): a write
 * `a[i] = v` binds the variable `a` to the changed array, and a call of a function that changes `a`
 * to the new value the function returns. Each such array has one variable, whose current value is the
 * array's, so an argument that is such a variable is read after all arguments are evaluated.
 *
 * [fuel] is the name of the fuel variable after the function's entry decrement. Calls and loops
 * all receive it.
 *
 * [lineOf] gives the Kotlin source line of an IR element. Returns, conditions and calls of user
 * functions are marked with theirs ([AExpr.At]), which proof goals are named after.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
class FunctionTranslator(
    private val program: ProgramInfo,
    private val resultType: AExpr,
    private val names: NameSupply,
    val mode: Mode = Mode.HEAP,
    private val fuel: String = "fuel",
    private val lineOf: (IrElement) -> Int? = { null },
) {
    private val types get() = program.types

    /**
     * Set while [withJoin] counts how often a continuation is used. Nested constructs then generate
     * the code after them once instead of counting their own uses again, which keeps translation
     * linear in the nesting depth rather than exponential.
     */
    private var counting = false

    private fun rep(t: IrType): Rep = types.rep(t, mode)

    private fun km(t: AExpr) = AExpr.app(mode.monad, t)

    private fun at(element: IrElement, e: AExpr): AExpr = lineOf(element)?.let { AExpr.At(it, e) } ?: e

    // Statements

    fun stmts(list: List<IrStatement>, env: Env, k: StmtK): AExpr = stmtsFrom(list, 0, env, k)

    private fun stmtsFrom(list: List<IrStatement>, i: Int, env: Env, k: StmtK): AExpr =
        if (i == list.size) k(env) else stmt(list[i], env) { env1 -> stmtsFrom(list, i + 1, env1, k) }

    fun stmt(s: IrStatement, env: Env, k: StmtK): AExpr = when (s) {
        is IrVariable -> {
            val init = s.initializer
            // Another name for an array is no other array: uses of it read the variable it names.
            if (arrayRoot(s) != s) k(env)
            else if (init != null && mode == Mode.PURE && Sharing.isPlaceBorrow(program, s)) place(init, env) { p, env1 ->
                coerceK(p.value(env1), if (p.nullable) init.type.makeNullable() else init.type.makeNotNull(), s.type, env1) { v, env2 ->
                    bindVar(s, v, env2) { env3 -> k(env3.copy(borrows = env3.borrows + (s.symbol to p))) }
                }
            }
            else if (init == null) bindVar(s, defaultOf(s), env, k)
            else expr(init, env) { v, env1 -> coerceK(v, init.type, s.type, env1) { cv, env2 -> bindVar(s, cv, env2, k) } }
        }
        is IrExpression -> expr(s, env) { _, env1 -> k(env1) }
        else -> throw Unsupported(s, "local declarations (${s::class.simpleName}) are not supported yet")
    }

    private fun bindVar(v: IrValueDeclaration, value: AExpr, env: Env, k: StmtK): AExpr {
        val name = names.fresh(v.name.asString())
        return Let(true, name, emptyList(), rep(v.type).type, value, k(env.withVar(v.symbol, Id(name))))
    }

    private fun defaultOf(v: IrVariable): AExpr {
        val d = rep(v.type).default
        if (d == Rep.NO_DEFAULT) throw Unsupported(v, "a variable of a value class type must be initialized where it is declared")
        return d
    }

    // Expressions

    fun expr(e: IrExpression, env: Env, k: ValueK): AExpr = when (e) {
        is IrConst -> k(const(e), env)
        is IrGetValue -> k(env.vars[arrayRoot(e.symbol.owner).symbol] ?: throw Unsupported(e, "unbound variable ${e.symbol.owner.name}"), env)
        is IrSetValue -> expr(e.value, env) { v, env1 ->
            coerceK(v, e.value.type, e.symbol.owner.type, env1) { cv, env2 ->
                bindVar(e.symbol.owner, cv, env2) { env3 -> k(AExpr.unit, env3) }
            }
        }
        is IrGetObjectValue ->
            if (e.type.classFqName?.asString() == "kotlin.Unit") k(AExpr.unit, env)
            else throw Unsupported(e, "object ${e.symbol.owner.name} is not in the subset")
        is IrWhen -> whenExpr(e, env, k)
        is IrReturnableBlock -> withJoin(env, assignedOuterVars(e, env), if (isUnitOrNothing(e.type)) null else rep(e.type), k) { jk ->
            val leave = { v: AExpr, t: IrType, env1: Env -> if (isUnitOrNothing(e.type)) jk(AExpr.unit, env1) else coerceK(v, t, e.type, env1, jk) }
            stmts(e.statements, env.copy(returns = env.returns + (e.symbol to leave))) { env1 -> jk(AExpr.unit, env1) }
        }
        is IrStringConcatenation -> concatenation(e, e.arguments, env, k)
        is IrBlock -> when (e.origin) {
            IrStatementOrigin.FOR_LOOP -> forLoop(e, env) { env1 -> k(AExpr.unit, env1) }
            else -> block(e, env, k)
        }
        is IrComposite -> block(e, env, k)
        is IrWhileLoop -> whileLoop(e, env) { env1 -> k(AExpr.unit, env1) }
        is IrBreak -> (env.loops[e.loop] ?: throw Unsupported(e, "break outside a translated loop")).breakCode(env)
        is IrContinue -> (env.loops[e.loop] ?: throw Unsupported(e, "continue outside a translated loop")).continueCode(env)
        is IrReturn -> expr(e.value, env) { v, env1 ->
            val handler = env1.returns[e.returnTargetSymbol] ?: throw Unsupported(e, "return to an untranslated target")
            at(e, handler(v, e.value.type, env1))
        }
        is IrTypeOperatorCall -> typeOperator(e, env, k)
        is IrCall -> call(e, env, k)
        is IrConstructorCall -> constructorCall(e, env, k)
        else -> throw Unsupported(e, "${e::class.simpleName} is not supported yet")
    }

    private fun const(e: IrConst): AExpr = when (e.kind) {
        IrConstKind.Int -> {
            val v = e.value as Int
            if (v >= 0) Id("$v") else AExpr.app("neg32", Id("${-v.toLong()}"))
        }
        IrConstKind.Boolean -> Id(if (e.value as Boolean) "true" else "false")
        IrConstKind.Char -> Id("${(e.value as Char).code}")
        IrConstKind.String -> stringConst(e.value as String)
        IrConstKind.Null -> Id("nothing")
        else -> throw Unsupported(e, "${e.kind} constants are not supported yet")
    }

    /** A string by its UTF-16 code units: `(104 :: 105 :: nil : KString)`. The type keeps Arend from inferring a smaller element type. */
    private fun stringConst(s: String): AExpr = Id((s.map { "${it.code}" } + "nil").joinToString(" :: ", "(", " : KString)"))

    /** A block's value is that of its last statement. */
    private fun block(e: IrContainerExpression, env: Env, k: ValueK): AExpr {
        if (e.statements.isEmpty()) return k(AExpr.unit, env)
        val last = e.statements.last()
        return stmts(e.statements.dropLast(1), env) { env1 ->
            if (last is IrExpression) expr(last, env1, k) else stmt(last, env1) { env2 -> k(AExpr.unit, env2) }
        }
    }

    /**
     * `just` where Kotlin silently treats a `T` as a `T?`; and `nothing` where it treats a
     * `Nothing?` as a `T?`, since `null` is the only value of `Nothing?` and its Arend type,
     * `Maybe Empty`, is not `Maybe T`.
     */
    fun coerce(v: AExpr, from: IrType, to: IrType): AExpr = when {
        types.isNullableNothing(from) && to.isMarkedNullable() && !types.isNullableNothing(to) -> Id("nothing")
        to.isMarkedNullable() && !from.isMarkedNullable() && !types.isNothing(from) -> AExpr.app("just", v)
        else -> v
    }

    /**
     * [coerce], plus the other direction: the IR passes a smart-cast `T?` where a `T` is expected
     * without a cast node (e.g. into `Int` comparisons), so that needs a checked unwrap.
     */
    fun coerceK(v: AExpr, from: IrType, to: IrType, env: Env, k: ValueK): AExpr =
        if (types.isCollection(from) && types.isCollection(to) && rep(from.makeNotNull()) != rep(to.makeNotNull())) {
            // A set or map where a `Collection` is expected; the elements in the order of iteration.
            val list = Collections.elements(rep(from), v)
            if (from.isMarkedNullable() || to.isMarkedNullable() || list == null || list.rep != rep(to)) throw UnsupportedType(from, "is used as ${to.render()}, whose representation differs")
            if (list.effectful) bindEffect(list.code, env, k) else k(list.code, env)
        } else if (from.isMarkedNullable() && !to.isMarkedNullable() && !types.isNothing(to) && !isNothingType(from)) {
            bindEffect(Prim(PrimOp.SMART_CAST, mode.smartCast, listOf(v)), env, k)
        } else {
            k(coerce(v, from, to), env)
        }

    private fun isNothingType(t: IrType) = t.classFqName?.asString() == "kotlin.Nothing"

    /**
     * `if c t e`, kotlin-shared's `if`, rather than `\case c \with { ... }`: a call to a named
     * function can be matched by lemmas such as "a run of `if c t e` with `c = true` is a run of
     * `t`", while every `\case` is an anonymous definition of its own.
     */
    private fun ifThenElse(c: AExpr, t: AExpr, e: AExpr): AExpr = Prim(PrimOp.IF, "if", listOf(c, t, e))

    private fun bindEffect(m: AExpr, env: Env, k: ValueK): AExpr {
        val t = names.fresh("t")
        return Bind(m, t, k(Id(t), env), mode.bind)
    }

    // Branching

    /**
     * Runs [gen] with a continuation for the code after a branching construct. If [gen] reaches
     * that continuation from at most one place it is inlined there; otherwise it becomes a join
     * point taking the construct's value (when [valueRep] is non-null) and the new values of
     * [assigned].
     */
    private fun withJoin(
        env: Env,
        assigned: List<IrValueDeclaration>,
        valueRep: Rep?,
        k: ValueK,
        gen: (ValueK) -> AExpr,
    ): AExpr {
        if (counting) {
            // Only counting the uses of an enclosing continuation: the code after this construct is
            // generated once whether it becomes a join point or is inlined at its single use.
            var first: Pair<AExpr, Env>? = null
            gen { v, e -> if (first == null) first = v to e; AExpr.unit }
            return first?.let { (v, e) -> k(v, e) } ?: AExpr.unit
        }
        var uses = 0
        val saved = counting
        counting = true
        try {
            names.discarding { gen { _, _ -> uses++; AExpr.unit } }
        } finally {
            counting = saved
        }
        if (uses <= 1) return gen(k)

        val j = names.fresh("k")
        val valueName = valueRep?.let { names.fresh("v") }
        val paramNames = assigned.map { names.fresh(it.name.asString()) }
        val joinEnv = assigned.zip(paramNames).fold(env) { acc, (d, n) -> acc.withVar(d.symbol, Id(n)) }
        val body = k(valueName?.let(::Id) ?: AExpr.unit, joinEnv)
        val params = listOfNotNull(valueName?.let { it to valueRep.type }) +
            assigned.zip(paramNames).map { (d, n) -> n to rep(d.type).type }
        val call: ValueK = { v, envAtJump ->
            val args = listOfNotNull(if (valueRep != null) v else null) + assigned.map { envAtJump.vars.getValue(it.symbol) }
            AExpr.Jump(j, args)
        }
        return Let(false, j, params, km(resultType), body, gen(call))
    }

    private fun whenExpr(e: IrWhen, env: Env, k: ValueK, asStatement: Boolean = false): AExpr {
        val valueRep = if (asStatement || isUnitOrNothing(e.type)) null else rep(e.type)
        val assigned = assignedOuterVars(e, env)
        return withJoin(env, assigned, valueRep, k) { jk -> branches(e, 0, env, jk) }
    }

    private fun branches(e: IrWhen, i: Int, env: Env, jk: ValueK): AExpr {
        if (i == e.branches.size) return jk(AExpr.unit, env)
        val b = e.branches[i]
        val resultK: ValueK = if (isUnitOrNothing(e.type)) { _, env1 -> jk(AExpr.unit, env1) }
            else { v, env1 -> coerceK(v, b.result.type, e.type, env1, jk) }
        if (b is IrElseBranch || (b.condition as? IrConst)?.value == true) return expr(b.result, env, resultK)
        return expr(b.condition, env) { c, env1 ->
            at(b.condition, ifThenElse(c, expr(b.result, env1, resultK), branches(e, i + 1, env1, jk)))
        }
    }

    // Loops

    private fun stateType(state: List<IrValueDeclaration>): AExpr = when (state.size) {
        0 -> AExpr.Sigma(emptyList())
        1 -> rep(state[0].type).type
        else -> AExpr.Sigma(state.map { rep(it.type).type })
    }

    private fun pack(state: List<IrValueDeclaration>, env: Env): AExpr = when (state.size) {
        0 -> AExpr.unit
        1 -> env.vars.getValue(state[0].symbol)
        else -> AExpr.Tuple(state.map { env.vars.getValue(it.symbol) })
    }

    /** A lambda parameter receiving the state, the environment inside, and the code that unpacks it. */
    private fun unpack(state: List<IrValueDeclaration>, env: Env): Triple<String, Env, (AExpr) -> AExpr> = when (state.size) {
        0 -> Triple("_", env) { it }
        1 -> {
            val n = names.fresh(state[0].name.asString())
            Triple(n, env.withVar(state[0].symbol, Id(n))) { it }
        }
        else -> {
            val s = names.fresh("s")
            val fresh = state.map { names.fresh(it.name.asString()) }
            val inner = state.zip(fresh).fold(env) { acc, (d, n) -> acc.withVar(d.symbol, Id(n)) }
            Triple(s, inner) { body ->
                state.zip(fresh).withIndex().reversed().fold(body) { acc, (i, p) ->
                    Let(true, p.second, emptyList(), rep(p.first.type).type, AExpr.Proj(Id(s), i + 1), acc)
                }
            }
        }
    }

    private fun whileLoop(loop: IrWhileLoop, env: Env, k: StmtK): AExpr {
        val state = assignedOuterVars(loop, env)
        return withJoin(env, state, null, { _, e -> k(e) }) { exit ->
            val again = names.fresh("again")
            val (param, inner, unpackCode) = unpack(state, env)
            val continueCode = { e: Env -> App(Id(again), listOf(pack(state, e))) }
            val loopEnv = inner.copy(loops = inner.loops + (loop to LoopTarget({ e -> exit(AExpr.unit, e) }, continueCode)))
            val body = expr(loop.condition, loopEnv) { c, env1 ->
                ifThenElse(c, optionalExpr(loop.body, env1) { env2 -> continueCode(env2) }, exit(AExpr.unit, env1))
            }
            at(loop, Prim(PrimOp.LOOP, mode.loop, listOf(
                Implicit(stateType(state)), Implicit(resultType), Id(fuel), pack(state, env),
                Lam(listOf(param, again), unpackCode(body)),
            )))
        }
    }

    private fun optionalExpr(e: IrExpression?, env: Env, k: StmtK): AExpr =
        if (e == null) k(env) else expr(e, env) { _, env1 -> k(env1) }

    /**
     * `for (x in r)`, which the compiler lowered to an iterator and a `while` loop:
     *
     *     BLOCK FOR_LOOP { VAR <iterator> = r.iterator(); WHILE (it.hasNext()) { VAR x = it.next(); body } }
     *
     * Supported: `Int` progressions, iterated without allocating them, and primitive arrays, iterated
     * by index ([arrayIteration]).
     */
    private fun forLoop(e: IrBlock, env: Env, k: StmtK): AExpr {
        val iterator = e.statements.getOrNull(0) as? IrVariable
        val inner = e.statements.getOrNull(1) as? IrWhileLoop
        val iteratorCall = iterator?.initializer as? IrCall
        val body = inner?.body as? IrContainerExpression
        val loopVar = body?.statements?.firstOrNull() as? IrVariable
        if (iteratorCall == null || inner == null || loopVar == null || loopVar.origin != IrDeclarationOrigin.FOR_LOOP_VARIABLE) {
            throw Unsupported(e, "unrecognised for-loop shape")
        }
        val iterable = iteratorCall.arguments[0] ?: throw Unsupported(e, "for-loop without an iterable")
        val loop = ForLoop(e, inner, body, loopVar)
        val isObjects = mode == Mode.PURE && iterable.type.classFqName?.asString() == "kotlin.Array"
        if (isObjects || types.arrayElement(iterable.type) != null) {
            return arrayIteration(iterable, types.arrayElement(iterable.type), env) { size, read, env1 ->
                val one = Id("1")
                iterate(loop, Id("0"), AExpr.app("ilt", Id("0"), size), AExpr.app("isub", size, one), one, read, env1, k)
            }
        }
        if (types.isCollection(iterable.type) || iterable.type.classFqName?.asString().let { it == "kotlin.String" || it == "kotlin.CharSequence" }) {
            return elementIteration(iterable, loop, env, k)
        }
        if ((iterable as? IrCall)?.symbol?.owner?.let(Models::signature) == Models.charRange) return args(iterable, env) { vs, env1 ->
            // Without a heap the range takes fuel, like the loops over `Int` ranges, so that proofs need not unfold it.
            if (mode == Mode.PURE) bindEffect(AExpr.App(Id("charRangeR"), listOf(Id(fuel)) + vs), env1) { cs, env2 ->
                iterateElements(loop, cs, Rep.CharRep, null, env2, k)
            } else iterateElements(loop, AExpr.App(Id("charRange"), vs), Rep.CharRep, null, env1, k)
        }
        return progression(iterable, env) { first, more, last, step, env1 -> iterate(loop, first, more, last, step, null, env1, k) }
    }

    /** `for (x in xs)` over a list, set, map or string: over the list of its elements in the order of iteration. */
    private fun elementIteration(iterable: IrExpression, loop: ForLoop, env: Env, k: StmtK): AExpr = expr(iterable, env) { v, env1 ->
        val rep = rep(iterable.type)
        val elements = Collections.elements(rep, v) ?: throw Unsupported(iterable, "for-loops over ${iterable.type.classFqName} are not supported yet")
        val element = (elements.rep as Rep.ListRep).element
        // A loop over a map or set that its body changes ends in an exception once the set of keys is another one.
        val source = generateSequence(iterable) { e ->
            when {
                e is IrTypeOperatorCall -> e.argument
                e is IrCall && Collections.nameIs(e.symbol.owner, "<get-keys>") -> e.arguments[0]
                else -> null
            }
        }.last().let { (it as? IrGetValue)?.symbol?.owner?.let(::arrayRoot) }
        val watched = source?.takeIf { (rep is Rep.MapRep || rep is Rep.SetRep) && it in assignedOuterVars(loop.inner, env1) }
        fun go(xs: AExpr, env2: Env): AExpr {
            if (watched == null) return iterateElements(loop, xs, element, null, env2, k)
            return bindValue("mods", AExpr.app("mapMods", env2.vars.getValue(watched.symbol)), Rep.NatRep, env2) { mods, env3 ->
                iterateElements(loop, xs, element, { now, body -> AExpr.app("unchangedR", mods, AExpr.app("mapMods", now.vars.getValue(watched.symbol)), body) }, env3, k)
            }
        }
        if (elements.effectful) bindEffect(elements.code, env1, ::go) else go(elements.code, env1)
    }

    /** `forElements` over the list [xs]. [guard] wraps the code of an iteration. */
    private fun iterateElements(loop: ForLoop, xs: AExpr, element: Rep, guard: ((Env, AExpr) -> AExpr)?, env: Env, k: StmtK): AExpr {
        val state = assignedOuterVars(loop.inner, env)
        return withJoin(env, state, null, { _, envAfter -> k(envAfter) }) { exit ->
            val x = names.fresh(loop.loopVar.name.asString())
            val again = names.fresh("again")
            val (param, inner, unpackCode) = unpack(state, env)
            val continueCode = { en: Env -> App(Id(again), listOf(pack(state, en))) }
            val loopEnv = inner.copy(loops = inner.loops + (loop.inner to LoopTarget({ en -> exit(AExpr.unit, en) }, continueCode)))
                .withVar(loop.loopVar.symbol, Id(x))
            val body = stmts(loop.body.statements.drop(1), loopEnv) { en -> continueCode(en) }
            val (exitParam, exitEnv, exitUnpack) = unpack(state, env)
            at(loop.block, Prim(PrimOp.FOR_ELEMENTS, mode.forElements, listOf(
                Implicit(stateType(state)), Implicit(resultType), Implicit(element.type), xs, pack(state, env),
                Lam(listOf(x, param, again), unpackCode(guard?.invoke(loopEnv, body) ?: body)),
                Lam(listOf(exitParam), exitUnpack(exit(AExpr.unit, exitEnv))),
            )))
        }
    }

    /** The parts of a lowered `for` loop ([forLoop]). */
    private class ForLoop(val block: IrBlock, val inner: IrWhileLoop, val body: IrContainerExpression, val loopVar: IrVariable)

    /**
     * `forProgression` over `first more last step`. The loop variable is the progression's value, or,
     * with [read], the element that `read index` reads at the start of each iteration.
     */
    private fun iterate(
        loop: ForLoop, first: AExpr, more: AExpr, last: AExpr, step: AExpr, read: ((AExpr, Env) -> AExpr)?, env1: Env, k: StmtK,
    ): AExpr {
        val state = assignedOuterVars(loop.inner, env1)
        return withJoin(env1, state, null, { _, envAfter -> k(envAfter) }) { exit ->
            val i = names.fresh(if (read == null) loop.loopVar.name.asString() else "index")
            val again = names.fresh("again")
            val (param, innerEnv, unpackCode) = unpack(state, env1)
            val continueCode = { en: Env -> App(Id(again), listOf(pack(state, en))) }
            val loopEnv = innerEnv.copy(loops = innerEnv.loops + (loop.inner to LoopTarget({ en -> exit(AExpr.unit, en) }, continueCode)))
            val rest = { en: Env -> stmts(loop.body.statements.drop(1), en) { en2 -> continueCode(en2) } }
            val bodyCode = if (read == null) {
                rest(loopEnv.withVar(loop.loopVar.symbol, Id(i)))
            } else {
                val x = names.fresh(loop.loopVar.name.asString())
                Bind(read(Id(i), loopEnv), x, rest(loopEnv.withVar(loop.loopVar.symbol, Id(x))), mode.bind)
            }
            val (exitParam, exitEnv, exitUnpack) = unpack(state, env1)
            at(loop.block, Prim(PrimOp.FOR, mode.forProgression, listOf(
                Implicit(stateType(state)), Implicit(resultType), Id(fuel), first, more, last, step, pack(state, env1),
                Lam(listOf(i, param, again), unpackCode(bodyCode)),
                Lam(listOf(exitParam), exitUnpack(exit(AExpr.unit, exitEnv))),
            )))
        }
    }

    /**
     * `for (x in arr)` over a primitive array. Kotlin's array iterator visits the indices
     * `0 until arr.size` and reads `arr[i]` when it gets to `i`, so a change to a later element in the
     * body is seen. The array is evaluated once, before the loop; arrays do not change their size.
     * Passes the size and the code that reads element `i` on.
     */
    private fun arrayIteration(
        iterable: IrExpression,
        element: ArrayElement?,
        env: Env,
        k: (AExpr, (AExpr, Env) -> AExpr, Env) -> AExpr,
    ): AExpr = expr(iterable, env) { v, env1 ->
        bindValue("array", v, rep(iterable.type), env1) { a, env2 ->
            if (mode == Mode.PURE) {
                bindValue("size", AExpr.app("aSize", a), Rep.IntRep, env2) { n, env3 ->
                    // An array the body changes is read as it is when the loop gets to the element.
                    k(n, { i, now -> AExpr.app("aGet", currentArray(iterable, now) ?: a, i) }, env3)
                }
            } else {
                bindEffect(AExpr.app("arrSize", a), env2) { n, env3 -> k(n, { i, _ -> AExpr.app("arrGet", element!!.elementRep!!.codec, a, i) }, env3) }
            }
        }
    }

    /** Evaluates an `Int` progression's bounds and passes `first more last step` on. */
    private fun progression(
        r: IrExpression,
        env: Env,
        k: (AExpr, AExpr, AExpr, AExpr, Env) -> AExpr,
    ): AExpr {
        val call = r as? IrCall ?: throw Unsupported(r, "for-loops over ${r.type.classFqName} are not supported yet")
        val sig = Models.signature(call.symbol.owner)
        val one = Id("1")
        return when (sig) {
            Models.rangeTo -> argsBound(call, env) { a, b, e -> k(a, AExpr.app("ile", a, b), b, one, e) }
            Models.until, Models.INTRINSIC_UNTIL -> argsBound(call, env) { a, b, e ->
                k(a, AExpr.app("ilt", a, b), AExpr.app("isub", b, one), one, e)
            }
            Models.downTo -> argsBound(call, env) { a, b, e -> k(a, AExpr.app("ige", a, b), b, AExpr.app("neg32", one), e) }
            in Models.indices -> args(call, env) { vs, env1 ->
                val fromSize: ValueK = { n, env2 -> k(Id("0"), AExpr.app("ilt", Id("0"), n), AExpr.app("isub", n, one), one, env2) }
                if (mode == Mode.PURE) bindValue("size", AExpr.app("aSize", vs[0]), Rep.IntRep, env1, fromSize)
                else bindEffect(AExpr.app("arrSize", vs[0]), env1, fromSize)
            }
            Models.stringIndices -> args(call, env) { vs, env1 ->
                bindValue("size", AExpr.app("sLength", vs[0]), Rep.IntRep, env1) { n, env2 ->
                    k(Id("0"), AExpr.app("ilt", Id("0"), n), AExpr.app("isub", n, one), one, env2)
                }
            }
            else -> if (Collections.nameIs(call.symbol.owner, "<get-indices>") && types.isCollection(call.arguments[0]!!.type)) expr(call.arguments[0]!!, env) { v, env1 ->
                val size = if (rep(call.arguments[0]!!.type) is Rep.BoxedRep) "aSize" else "listSize"
                bindValue("size", AExpr.app(size, v), Rep.IntRep, env1) { n, env2 -> k(Id("0"), AExpr.app("ilt", Id("0"), n), AExpr.app("isub", n, one), one, env2) }
            } else throw Unsupported(r, "for-loops over $sig are not supported yet")
        }
    }

    /** Evaluates the two bounds of a progression and names them, so each is computed once. */
    private fun argsBound(
        call: IrCall,
        env: Env,
        k: (AExpr, AExpr, Env) -> AExpr,
    ): AExpr = args(call, env) { vs, env1 ->
        bindValue("first", vs[0], Rep.IntRep, env1) { a, env2 ->
            bindValue("bound", vs[1], Rep.IntRep, env2) { b, env3 -> k(a, b, env3) }
        }
    }

    private fun bindValue(base: String, value: AExpr, rep: Rep, env: Env, k: ValueK): AExpr {
        if (value is Id) return k(value, env)
        val n = names.fresh(base)
        return Let(true, n, emptyList(), rep.type, value, k(Id(n), env))
    }

    // Calls

    /** Evaluates a call's arguments left to right, coerced to the parameter types. */
    private fun args(call: IrMemberAccessExpression<*>, env: Env, k: (List<AExpr>, Env) -> AExpr): AExpr {
        val params = (call.symbol.owner as org.jetbrains.kotlin.ir.declarations.IrFunction).parameters
        fun go(i: Int, env1: Env, acc: List<AExpr>): AExpr {
            // The evaluation of a later argument may have changed an array passed before it.
            if (i == params.size) return k(acc.mapIndexed { j, v -> currentArray(call.arguments[j], env1) ?: v }, env1)
            val arg = call.arguments[i] ?: throw Unsupported(call, "default arguments are not supported yet")
            if (arg is IrVararg) throw Unsupported(arg, "vararg arguments are not supported here")
            return expr(arg, env1) { v, env2 ->
                coerceK(v, arg.type, params[i].type, env2) { cv, env3 -> go(i + 1, env3, acc + cv) }
            }
        }
        return go(0, env, emptyList())
    }

    /**
     * In pure code, the array that the variable [e] holds in [env], if [e] is one that never gets another
     * array (a parameter or a `val`, as every array that changes has).
     */
    private fun currentArray(e: IrExpression?, env: Env): AExpr? {
        if (mode != Mode.PURE || e !is IrGetValue || !types.isMutable(e.type)) return null
        val root = arrayRoot(e.symbol.owner)
        if (Ownership.isReassigned(root)) return null
        return env.vars[root.symbol]
    }

    /** In pure code, the variable that stands for the array [v] holds ([Ownership.root]); otherwise [v]. */
    private fun arrayRoot(v: IrValueDeclaration): IrValueDeclaration =
        if (mode == Mode.PURE && types.isMutable(v.type)) Ownership.root(v) else v

    /** `a[i] = v` in pure code: `aSet a i v >>=R \lam a' => ...`, after which the variable `a` is `a'`. */
    private fun arrayWrite(e: IrCall, env: Env, k: ValueK): AExpr {
        (e.arguments[0] as? IrCall)?.takeIf { Models.isRowRead(it.symbol.owner) }?.let { return rowWrite(e, it, env, k) }
        val array = (e.arguments[0] as? IrGetValue)?.symbol?.owner?.let(::arrayRoot)
            ?: throw Unsupported(e, "internal: a write to an array without a variable, in code without a heap")
        return args(e, env) { vs, env1 ->
            val name = names.fresh(array.name.asString())
            Bind(App(Id("aSet"), vs), name, k(AExpr.unit, env1.withVar(array.symbol, Id(name))), mode.bind)
        }
    }

    /**
     * `g[i][j] = v`: the row `g[i]` is read, `j` and `v` are evaluated, the row is changed, and the
     * variable `g` stands for the array with the new row, `aPut g i row'`.
     */
    private fun rowWrite(e: IrCall, rowRead: IrCall, env: Env, k: ValueK): AExpr {
        val grid = Ownership.holder(rowRead) ?: throw Unsupported(e, "internal: a write to a row of an array without a variable")
        return args(rowRead, env) { (g, index), env1 ->
            bindValue("i", index, Rep.IntRep, env1) { i, env2 ->
                bindEffect(AExpr.app("aGet", g, i), env2) { row, env3 ->
                    val params = e.symbol.owner.parameters
                    fun value(n: Int, env4: Env, k4: ValueK) = expr(e.arguments[n]!!, env4) { v, env5 -> coerceK(v, e.arguments[n]!!.type, params[n].type, env5, k4) }
                    value(1, env3) { j, env4 ->
                        value(2, env4) { v, env5 ->
                            bindEffect(AExpr.app("aSet", row, j, v), env5) { changed, env6 ->
                                bindVar(grid, AExpr.app("aPut", env6.vars.getValue(grid.symbol), i, changed), env6) { env7 -> k(AExpr.unit, env7) }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun call(e: IrCall, env: Env, k: ValueK): AExpr {
        val callee = e.symbol.owner
        val fq = callee.fqNameWhenAvailable?.asString()
        when (fq) {
            "kotlin.internal.ir.EQEQ" -> return equality(e, env, k)
            "kotlin.internal.ir.EQEQEQ" -> return identity(e, env, k)
            "kotlin.internal.ir.CHECK_NOT_NULL" -> return e.arguments[0]!!.let { a ->
                expr(a, env) { v, env1 -> if (a.type.isMarkedNullable()) bindEffect(at(e, Prim(PrimOp.NOT_NULL, mode.notNull, listOf(v))), env1, k) else k(v, env1) }
            }
            "kotlin.String.plus" -> return concatenation(e, e.arguments.map { it!! }, env, k)
            "kotlin.text.plus" -> if (e.arguments[0]!!.type.classFqName?.asString() == "kotlin.Char") return concatenation(e, e.arguments.map { it!! }, env, k)
            "kotlin.internal.ir.less", "kotlin.internal.ir.lessOrEqual",
            "kotlin.internal.ir.greater", "kotlin.internal.ir.greaterOrEqual" -> return comparison(e, fq, env, k)
        }
        Models.arrayLiterals[fq]?.let { (element, con) -> return arrayLiteral(e, element, con, env, k) }

        if (fq == Models.GRID_LITERAL) types.gridElement(e.type)?.let { return gridLiteral(e, it, env, k) }

        if (mode == Mode.PURE && Models.isArraySet(callee)) return if (changesPlace(e.arguments[0]!!, env)) change(e, env, false) { _, _, env1 -> k(AExpr.unit, env1) } else arrayWrite(e, env, k)

        // A default accessor of a property of a user class: a field of the object or value.
        val property = callee.correspondingPropertySymbol?.owner
        if (property != null && callee.origin == IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR) {
            program.accessorRef(property)?.let { accessor ->
                return args(e, env) { vs, env1 -> k(App(accessor, vs), env1) }
            }
            val field = program.fieldOf(property)
            if (field != null) {
                if (mode == Mode.PURE) throw Unsupported(e, "internal: a field of a heap object in code without a heap")
                if (!Rep.storable(field.rep)) throw Unsupported(e, "a field of type ${property.backingField!!.type.classFqName} in a class whose instances live in the heap")
                return args(e, env) { vs, env1 ->
                    if (callee.parameters.size == 1) {
                        bindEffect(Prim(PrimOp.GET_FIELD, "getField", listOf(field.rep.codec, vs[0], Id("${field.index}"))), env1, k)
                    } else {
                        bindEffect(AExpr.app("setField", field.rep.codec, vs[0], Id("${field.index}"), vs[1]), env1, k)
                    }
                }
            }
        }

        program.functionRef(callee)?.let { ref ->
            if (mode == Mode.PURE && program.returnedParams(callee).any { changesPlace(e.arguments[it]!!, env) }) return placesCall(e, ref, callee, env, k)
            return args(e, env) { vs, env1 -> userCall(e, ref, callee, vs, env1, k) }
        }

        if (mode == Mode.PURE) collectionCall(e, env, true, k)?.let { return it }
        val model = Models.find(callee, mode)
            ?: throw Unsupported(e, "call to ${Models.signature(callee)}: no model in kotlin-shared")
        return args(e, env) { vs, env1 ->
            val code = model.build(Models.Call(vs, rep(e.type)))
            if (model.effectful) bindEffect(code, env1, k) else k(code, env1)
        }
    }

    /**
     * A call of a user function. Heap code calls a function of tier 0 or 1 through `liftR`, with its
     * array arguments frozen to values and its array result thawed into a new heap array.
     */
    private fun userCall(e: IrCall, ref: String, callee: IrSimpleFunction, vs: List<AExpr>, env: Env, k: ValueK): AExpr {
        val calleeTier = program.tierOf(callee)
        val direct = mode == Mode.PURE || calleeTier == 2
        if (mode == Mode.PURE && calleeTier == 2) throw Unsupported(e, "internal: code without a heap calls ${callee.name}, which needs one")
        if (direct) return bindEffect(at(e, AExpr.Call(ref, Id(fuel), vs)), env) { r, env1 -> newStates(e, callee, r, env1, k) }
        if (program.returnedParams(callee).isNotEmpty()) throw Unsupported(e, "internal: heap code calls ${callee.name}, which returns the arrays it changes")
        fun go(i: Int, acc: List<AExpr>, env1: Env): AExpr {
            if (i == vs.size) {
                val call = AExpr.app("liftR", at(e, AExpr.Call(ref, Id(fuel), acc)))
                val element = crossing(e, callee.returnType)
                return bindEffect(call, env1) { r, env2 ->
                    if (element == null) k(r, env2) else bindEffect(Crossing.thaw(element, r), env2, k)
                }
            }
            val element = crossing(e, callee.parameters[i].type) ?: return go(i + 1, acc + vs[i], env1)
            return bindEffect(Crossing.freeze(element, vs[i]), env1) { a, env2 -> go(i + 1, acc + a, env2) }
        }
        return go(0, emptyList(), env)
    }

    /**
     * Takes apart what a call of [callee] returned, [r]: its result, for the code that follows, and the
     * new values of the arrays it changed, for the variables that hold them ([StateResult]).
     */
    private fun newStates(e: IrCall, callee: IrSimpleFunction, r: AExpr, env: Env, k: ValueK): AExpr {
        val changed = program.returnedParams(callee)
        if (changed.isEmpty()) return k(r, env)
        val hasValue = StateResult.hasValue(callee)
        val single = !hasValue && changed.size == 1
        fun part(i: Int) = if (single) r else AExpr.Proj(r, i + 1)
        fun go(i: Int, env1: Env): AExpr {
            if (i == changed.size) return k(if (hasValue) part(0) else AExpr.unit, env1)
            // An array that no variable holds was new, and nothing can read it any more.
            val v = (e.arguments[changed[i]] as? IrGetValue)?.symbol?.owner?.let(::arrayRoot) ?: return go(i + 1, env1)
            return bindVar(v, part(i + (if (hasValue) 1 else 0)), env1) { env2 -> go(i + 1, env2) }
        }
        return go(0, env)
    }

    /** The element kind of an array passed between heap code and a function of tier 0 or 1. */
    private fun crossing(at: IrElement, t: IrType): ArrayElement? {
        val element = types.arrayElement(t) ?: return null
        if (t.isMarkedNullable()) throw Unsupported(at, "a nullable array passed between tiers is not supported yet")
        return element
    }

    private fun constructorCall(e: IrConstructorCall, env: Env, k: ValueK): AExpr {
        val ctor = e.symbol.owner
        program.valueConstructorRef(ctor)?.let { ref ->
            // The data constructor takes the fields, each the value of one constructor parameter.
            val owner = ctor.parentAsClass
            val positions = program.fields(owner).map { p -> ctor.parameters.indexOf(Effects.initializingParameter(p)) }
            return args(e, env) { vs, env1 -> k(if (positions.isEmpty()) ref else App(ref, positions.map { vs[it] }), env1) }
        }
        program.constructorRef(ctor)?.let { ref ->
            if (mode == Mode.PURE) throw Unsupported(e, "an object of ${ctor.parentAsClass.name}, a class with mutable fields, lives in a heap, and arrays of arrays and collections are supported only in functions that need no heap (kt2ard README, \"State passing\")")
            return args(e, env) { vs, env1 -> bindEffect(AExpr.Call(ref, Id(fuel), vs, constructor = true), env1, k) }
        }
        Models.arrayInits[Models.signature(ctor)]?.let { (element, con) -> return arrayInit(e, element, con, env, k) }
        if (Models.signature(ctor) == Models.GRID_INIT) types.gridElement(e.type)?.let { return gridInit(e, it, env, k) }
        if (types.isCollection(e.type)) return constructCollection(e, env, k)
        val model = Models.find(ctor, mode)
            ?: throw Unsupported(e, "constructor ${Models.signature(ctor)}: no model in kotlin-shared")
        return args(e, env) { vs, env1 ->
            val code = model.build(Models.Call(vs, rep(e.type)))
            if (model.effectful) bindEffect(code, env1, k) else k(code, env1)
        }
    }

    /**
     * `IntArray(n) { init }` and friends. Kotlin evaluates `n`, allocates the array (throwing
     * `NegativeArraySizeException` if `n` is negative) and then evaluates the initializer once per
     * element, in order. An initializer that does not use the index and is total and pure
     * ([initializerValue]) has the same value every time and nothing can tell how often it was
     * evaluated, so it is evaluated once, after `n`, and the array filled with its value:
     * `newArrayOf kInt n (vInt v)` in heap code, `aNewOf {Int32} v n` in code without a heap.
     */
    private fun arrayInit(e: IrConstructorCall, element: ArrayElement, con: String, env: Env, k: ValueK): AExpr {
        val size = e.arguments[0] ?: throw Unsupported(e, "an array constructor without its size")
        val init = initializerValue(e)
        val rep = element.elementRep!!
        return expr(size, env) { n, env1 ->
            coerceK(n, size.type, e.symbol.owner.parameters[0].type, env1) { cn, env2 ->
                expr(init, env2) { v, env3 ->
                    val code = if (mode == Mode.PURE) App(Id("aNewOf"), listOf(Implicit(rep.type), v, cn))
                        else AExpr.app("newArrayOf", Id(element.arendKind), cn, AExpr.app(con, v))
                    bindEffect(code, env3, k)
                }
            }
        }
    }

    /**
     * `Array(n) { IntArray(m) { v } }` and friends, where `m` and `v` are as the value of an initializer
     * must be ([initializerValue]): `gNewOf {Int32} v m n`. Kotlin allocates a new row for each index, so
     * no two rows are the same array.
     */
    private fun gridInit(e: IrConstructorCall, element: ArrayElement, env: Env, k: ValueK): AExpr {
        if (mode != Mode.PURE) rep(e.type)
        val size = e.arguments[0] ?: throw Unsupported(e, "an array constructor without its size")
        val lambda = (e.arguments[1] as? IrFunctionExpression)?.function
        val ret = (lambda?.body as? IrBlockBody)?.statements?.singleOrNull() as? IrReturn
        val row = ret?.value as? IrConstructorCall
        val rowCtor = row?.symbol?.owner?.let(Models::signature)
        if (lambda == null || row == null || ret.returnTargetSymbol != lambda.symbol || types.arrayElement(row.type) != element) {
            throw Unsupported(e, "Array(size) { ... } is supported only with an initializer that allocates a row, such as IntArray(m) or IntArray(m) { v }")
        }
        val rowSize = totalValue(row, lambda, row.arguments[0]!!)
        val value = if (rowCtor in Models.arrayInits) initializerValue(row, lambda) else null
        val rep = element.elementRep!!
        return expr(size, env) { n, env1 ->
            coerceK(n, size.type, e.symbol.owner.parameters[0].type, env1) { cn, env2 ->
                expr(rowSize, env2) { m, env3 ->
                    val build = { v: AExpr, env4: Env -> bindEffect(App(Id("gNewOf"), listOf(Implicit(rep.type), v, m, cn)), env4, k) }
                    if (value == null) build(rep.default, env3) else expr(value, env3, build)
                }
            }
        }
    }

    /** `arrayOf(row, ...)` of primitive arrays, in code without a heap: `aOf {Arr Int32} (aOf ...) (row :: ... :: nil)`. */
    private fun gridLiteral(e: IrCall, element: ArrayElement, env: Env, k: ValueK): AExpr {
        rep(e.type)
        val rows = (e.arguments.singleOrNull() as? IrVararg)?.elements.orEmpty()
            .map { it as? IrExpression ?: throw Unsupported(e, "spread arguments are not supported") }
        val rowRep = Rep.ArrRep(element)
        fun go(i: Int, env1: Env, acc: List<AExpr>): AExpr {
            if (i < rows.size) return expr(rows[i], env1) { v, env2 -> go(i + 1, env2, acc + v) }
            val items = acc.map { ArendPrinter.inline(it) } + "nil"
            return k(App(Id("aOf"), listOf(Implicit(rowRep.type), rowRep.default, Id(items.joinToString(" :: ", "(", ")")))), env1)
        }
        return go(0, env, emptyList())
    }

    /**
     * The value of the initializer `{ i -> v }` of an array constructor, which [arrayInit] evaluates
     * once instead of once per element. That is exact only if `v` does not use `i` and is total and
     * pure: built from constants, variables of type `Int`, `Char` or `Boolean` from outside the
     * initializer, comparisons and the operations [Models.isTotalAndPure] lists (`+`, `-`, `*`,
     * `maxOf`, `!`, char arithmetic, ...), which cannot throw or touch a heap. Anything else (`/`,
     * an array read, a call of a user function, a `when`) is rejected: it might throw or have an
     * effect once per element, or none at all when the size is 0.
     */
    private fun initializerValue(e: IrConstructorCall, outer: IrFunction? = null): IrExpression = totalValue(e, outer, null)

    /** [initializerValue], or, with [value], that expression checked as if it were the value; it may not use the index of [outer] either. */
    private fun totalValue(e: IrConstructorCall, outer: IrFunction?, value: IrExpression?): IrExpression {
        val array = e.type.classFqName?.shortName()?.asString() ?: "array"
        fun reject(at: IrElement, reason: String): Nothing = throw Unsupported(
            at,
            "$array(size) { ... } is supported only with an initializer that does not use the index and cannot throw or " +
                "have effects (constants, variables, comparisons, + - * and the like), so that evaluating it once is the " +
                "same as evaluating it for each element: $reason",
        )
        val lambda = (e.arguments.getOrNull(1) as? IrFunctionExpression)?.function
        val checked = value ?: run {
            if (lambda == null) reject(e, "the initializer is not a lambda")
            val ret = (lambda.body as? IrBlockBody)?.statements?.singleOrNull() as? IrReturn
            if (ret == null || ret.returnTargetSymbol != lambda.symbol) reject(lambda, "the initializer is not a single expression")
            ret.value
        }
        fun check(v: IrExpression) {
            val type = v.type.classFqName?.asString()
            if (v.type.isMarkedNullable() || type !in setOf("kotlin.Int", "kotlin.Char", "kotlin.Boolean", "kotlin.String")) {
                reject(v, "it computes a value of type ${v.type.classFqName?.shortName() ?: "?"}${if (v.type.isMarkedNullable()) "?" else ""}")
            }
            when (v) {
                is IrConst -> {}
                is IrGetValue -> {
                    val owner = v.symbol.owner
                    if (owner is IrValueParameter && (owner.parent == lambda || owner.parent == outer)) reject(v, "it uses the index ${owner.name}")
                }
                is IrCall -> {
                    val callee = v.symbol.owner
                    val fq = callee.fqNameWhenAvailable?.asString()
                    if (fq !in TOTAL_COMPARISONS && !Models.isTotalAndPure(callee)) {
                        reject(v, "it calls ${Models.signature(callee)}, which may throw or have effects")
                    }
                    v.arguments.forEach { a -> if (a != null) check(a) }
                }
                is IrWhen -> reject(v, "it contains a condition (if, when, && or ||)")
                else -> reject(v, "it contains ${v::class.simpleName?.removePrefix("Ir")?.removeSuffix("Impl")}")
            }
        }
        check(checked)
        return checked
    }

    private fun arrayLiteral(e: IrCall, element: ArrayElement, con: String, env: Env, k: ValueK): AExpr {
        // `intArrayOf()` with no elements has no vararg argument at all.
        val vararg = e.arguments.singleOrNull() as? IrVararg
        val elements = vararg?.elements.orEmpty().map { it as? IrExpression ?: throw Unsupported(e, "spread arguments are not supported") }
        fun go(i: Int, env1: Env, acc: List<AExpr>): AExpr {
            if (i == elements.size) {
                if (mode == Mode.PURE) {
                    // `aOf {Int32} 0 (1 :: 8 :: nil)`, an array value.
                    val rep = element.elementRep!!
                    val items = acc.map { ArendPrinter.inline(it) } + "nil"
                    return k(App(Id("aOf"), listOf(AExpr.Implicit(rep.type), rep.default, Id(items.joinToString(" :: ", "(", ")")))), env1)
                }
                // `(vInt 1 :: vInt 8 :: nil)`, an Arend array literal of stored values.
                val items = acc.map { ArendPrinter.inline(AExpr.app(con, it)) } + "nil"
                return bindEffect(AExpr.app("arrayOf", Id(element.arendKind), Id(items.joinToString(" :: ", "(", ")"))), env1, k)
            }
            return expr(elements[i], env1) { v, env2 -> go(i + 1, env2, acc + v) }
        }
        return go(0, env, emptyList())
    }

    /**
     * Rejects `==` and `===` on values that have no identity in the translation: instances of value
     * classes, and arrays in code without a heap. Kotlin compares both by reference.
     */
    private fun checkComparable(e: IrCall, t: IrType) {
        val c = types.userClass(t)
        if (c != null && program.isValueClass(c)) {
            throw Unsupported(e, "== on ${c.name} compares references, and instances of value classes (SUBSET.md 13.7) have none")
        }
        if (mode == Mode.PURE && types.isArray(t)) {
            throw Unsupported(e, "== on arrays compares references, and arrays are values in this function (it does not change them)")
        }
    }

    /**
     * Kotlin `===`. On instances of heap classes and on arrays it compares references, as `==` does
     * for them; on primitives that are not boxed it compares values; against `null` it is a null
     * check. On a nullable `Int`, `Char` or `Boolean` it compares boxes, which the JVM shares for some
     * values and not for others, so it is rejected.
     */
    private fun identity(e: IrCall, env: Env, k: ValueK): AExpr {
        val a = e.arguments[0]!!
        val b = e.arguments[1]!!
        if (!isNullConst(a) && !isNullConst(b)) {
            for (t in listOf(a.type, b.type)) {
                val base = rep(t.makeNotNull())
                if (t.isMarkedNullable() && (base == Rep.IntRep || base == Rep.CharRep || base == Rep.BoolRep)) {
                    throw Unsupported(e, "=== on ${t.classFqName?.shortName()}? compares boxes, which the JVM shares for some values and not others; use ==")
                }
            }
        }
        return equality(e, env, k)
    }

    /** Kotlin `==`: structural for primitives, identity for instances of user classes (which are final and have no `equals`). */
    private fun equality(e: IrCall, env: Env, k: ValueK): AExpr {
        val a = e.arguments[0]!!
        val b = e.arguments[1]!!
        if (!isNullConst(a) && !isNullConst(b)) checkComparable(e, a.type)
        return expr(a, env) { va, env1 ->
            expr(b, env1) { vb, env2 ->
                when {
                    isNullConst(a) && isNullConst(b) -> k(Id("true"), env2)
                    isNullConst(a) -> k(if (b.type.isMarkedNullable()) AExpr.app("isNothing", vb) else Id("false"), env2)
                    isNullConst(b) -> k(if (a.type.isMarkedNullable()) AExpr.app("isNothing", va) else Id("false"), env2)
                    else -> {
                        val base = rep(a.type.makeNotNull())
                        val eq = equalityFunction(base, e)
                        if (!a.type.isMarkedNullable() && !b.type.isMarkedNullable()) {
                            k(App(eq, listOf(va, vb)), env2)
                        } else {
                            fun lift(v: AExpr, t: IrType) = if (t.isMarkedNullable()) v else AExpr.app("just", v)
                            k(AExpr.App(Id("eqMaybe"), listOf(eq, lift(va, a.type), lift(vb, b.type))), env2)
                        }
                    }
                }
            }
        }
    }

    private fun equalityFunction(rep: Rep, at: IrElement): AExpr = when (rep) {
        Rep.IntRep -> Id("ieq")
        Rep.CharRep -> Id("ceq")
        Rep.BoolRep -> Id("beq")
        Rep.StringRep -> Id("sEq")
        is Rep.ListRep -> Collections.equality(rep) ?: throw Unsupported(at, "== on lists of these elements compares references, or is not supported yet")
        is Rep.RefRep -> when (rep.kind) {
            is RefKind.UserClass, is RefKind.Array -> Id("eqN")
        }
        else -> throw Unsupported(at, "== on this type is not supported yet")
    }

    private fun comparison(e: IrCall, fq: String, env: Env, k: ValueK): AExpr {
        val prefix = when (rep(e.arguments[0]!!.type)) {
            Rep.IntRep -> "i"
            Rep.CharRep -> "c"
            else -> throw Unsupported(e, "comparison on this type is not supported yet")
        }
        val op = when (fq) {
            "kotlin.internal.ir.less" -> "lt"
            "kotlin.internal.ir.lessOrEqual" -> "le"
            "kotlin.internal.ir.greater" -> "gt"
            else -> "ge"
        }
        return args(e, env) { vs, env1 -> k(AExpr.App(Id(prefix + op), vs), env1) }
    }

    private fun typeOperator(e: IrTypeOperatorCall, env: Env, k: ValueK): AExpr = when (e.operator) {
        IrTypeOperator.IMPLICIT_COERCION_TO_UNIT -> when (val arg = e.argument) {
            is IrWhen -> whenExpr(arg, env, { _, env1 -> k(AExpr.unit, env1) }, asStatement = true)
            is IrCall -> (if (mode == Mode.PURE && program.functionRef(arg.symbol.owner) == null) collectionCall(arg, env, false) { _, env1 -> k(AExpr.unit, env1) } else null)
                ?: expr(arg, env) { _, env1 -> k(AExpr.unit, env1) }
            else -> expr(arg, env) { _, env1 -> k(AExpr.unit, env1) }
        }
        IrTypeOperator.IMPLICIT_INTEGER_COERCION -> expr(e.argument, env, k)
        IrTypeOperator.IMPLICIT_CAST ->
            if (e.argument.type.isMarkedNullable() && !e.typeOperand.isMarkedNullable()) {
                expr(e.argument, env) { v, env1 -> bindEffect(Prim(PrimOp.SMART_CAST, mode.smartCast, listOf(v)), env1, k) }
            } else {
                expr(e.argument, env, k)
            }
        IrTypeOperator.IMPLICIT_NOTNULL -> if (!e.argument.type.isMarkedNullable()) expr(e.argument, env, k) else
            expr(e.argument, env) { v, env1 -> bindEffect(Prim(PrimOp.NOT_NULL, mode.notNull, listOf(v)), env1, k) }
        else -> throw Unsupported(e, "type operator ${e.operator} is not supported yet")
    }

    // Collections (Collections, Sharing)

    /** Whether a change of [e] is one of a part of a collection, or of a variable that names a part. */
    private fun changesPlace(e: IrExpression, env: Env): Boolean = when (e) {
        is IrGetValue -> arrayRoot(e.symbol.owner).symbol in env.borrows
        is IrCall -> !Models.isRowRead(e.symbol.owner) || e.arguments[0].let { it !is IrGetValue || changesPlace(it, env) || !types.isArray(it.type) }
        else -> true
    }

    /** Evaluates [e], a place that holds a collection, or a new collection. */
    private fun place(e: IrExpression, env: Env, k: (Place, Env) -> AExpr): AExpr {
        val v = (e as? IrGetValue)?.symbol?.owner?.let(::arrayRoot)
        if (v != null) return k(variablePlace(v), env)
        if (e is IrTypeOperatorCall && (e.operator == IrTypeOperator.IMPLICIT_CAST || e.operator == IrTypeOperator.IMPLICIT_NOTNULL)) return place(e.argument, env) { p, env1 ->
            if (!p.nullable || e.typeOperand.isMarkedNullable()) k(p, env1)
            else unwrapped(p, if (e.operator == IrTypeOperator.IMPLICIT_CAST) Prim(PrimOp.SMART_CAST, mode.smartCast, listOf(p.value(env1))) else Prim(PrimOp.NOT_NULL, mode.notNull, listOf(p.value(env1))), env1, k)
        }
        if (e is IrContainerExpression && e !is IrReturnableBlock && e.statements.isNotEmpty() && Sharing.placeRoot(e) != null) {
            return stmts(e.statements.dropLast(1), env) { env1 -> place(e.statements.last() as IrExpression, env1, k) }
        }
        if (e is IrCall) {
            val f = e.symbol.owner
            if (Sharing.isNotNull(f)) return place(e.arguments[0]!!, env) { p, env1 ->
                if (p.nullable) unwrapped(p, at(e, Prim(PrimOp.NOT_NULL, mode.notNull, listOf(p.value(env1)))), env1, k) else k(p, env1)
            }
            if (Sharing.placeRoot(e) != null) return if (Sharing.isChange(program, e)) change(e, env, false) { p, _, env1 -> k(p, env1) } else elementPlace(e, env, k)
        }
        return expr(e, env) { value, env1 -> k(newPlace(value, e.type.isMarkedNullable()), env1) }
    }

    /** A place of its own for a value that nothing else refers to. */
    private fun newPlace(v: AExpr, nullable: Boolean = false): Place = Place(nullable, { v }) { n, env, k -> k(newPlace(n), env) }

    private fun variablePlace(v: IrValueDeclaration): Place {
        val nullable = v.type.isMarkedNullable()
        return Place(nullable, { env -> env.vars.getValue(v.symbol) }) { n, env, k ->
            val from = env.borrows[v.symbol]
            // Through a borrow the new collection goes to two places.
            if (from == null) bindVar(v, if (nullable) AExpr.app("just", n) else n, env) { env1 -> k(variablePlace(v), env1) }
            else bindValue(v.name.asString(), n, rep(v.type.makeNotNull()), env) { x, env1 ->
                bindVar(v, if (nullable) AExpr.app("just", x) else x, env1) { env2 ->
                    from.write(x, env2) { p, env3 -> k(variablePlace(v), env3.copy(borrows = env3.borrows + (v.symbol to p))) }
                }
            }
        }
    }

    /** The place [p] once its value is known not to be `null`, which [check] finds out. */
    private fun unwrapped(p: Place, check: AExpr, env: Env, k: (Place, Env) -> AExpr): AExpr {
        fun at(p: Place, v: AExpr): Place = Place(false, { v }) { n, env1, k1 -> p.write(n, env1) { p2, env2 -> k1(at(p2, n), env2) } }
        return bindEffect(check, env) { v, env1 -> k(at(p, v), env1) }
    }

    /** `xs[i]`, `m[k]`, `xs.last()`: the part [read] of what [e]'s receiver holds, put back by [put]. */
    private fun elementPlace(e: IrCall, env: Env, k: (Place, Env) -> AExpr): AExpr = place(e.arguments[0]!!, env) { p, env1 ->
        operands(e, env1) { rest, env2 ->
            fun go(key: AExpr?, env3: Env): AExpr {
                val container = p.value(env3)
                val r = rep(e.arguments[0]!!.type.makeNotNull())
                val args = listOf(container) + listOfNotNull(key)
                val isArray = r is Rep.ArrRep || r is Rep.GridRep || r is Rep.BoxedRep
                val read = if (r is Rep.GridRep) Collections.Value(Rep.ArrRep(r.element), AExpr.App(Id("aGet"), args), effectful = true)
                    else Collections.operation(e.symbol.owner, args, listOf(r) + List(args.size - 1) { rep(operandType(e, it + 1)) }, rep(e.type))?.result
                        ?: throw Unsupported(e, "a change of ${Models.signature(e.symbol.owner)} in place is not supported")
                val put: (AExpr, AExpr) -> AExpr = { c, n ->
                    when {
                        isArray -> AExpr.app("aPut", c, key!!, n)
                        r is Rep.MapRep -> AExpr.app("mapPut", Collections.key(r.key)!!, c, key!!, n)
                        else -> AExpr.app("listPut", c, key ?: if (Collections.nameIs(e.symbol.owner, "last")) AExpr.app("listLastIndex", c) else Id("0"), n)
                    }
                }
                fun element(p: Place, v: AExpr, nullable: Boolean): Place = Place(nullable, { v }) { n, env4, k4 ->
                    p.write(put(p.value(env4), n), env4) { p2, env5 -> k4(element(p2, n, false), env5) }
                }
                val nullable = read.rep is Rep.NullableRep
                return if (read.effectful) bindEffect(read.code, env3) { v, env4 -> k(element(p, v, nullable), env4) }
                    else bindValue("part", read.code, read.rep, env3) { v, env4 -> k(element(p, v, nullable), env4) }
            }
            if (rest.isEmpty()) go(null, env2) else bindValue("key", rest[0], rep(operandType(e, 1)), env2) { key, env3 -> go(key, env3) }
        }
    }

    /** What argument [i] of a collection's operation is converted to. */
    private fun operandType(e: IrCall, i: Int): IrType = Sharing.argumentType(program, e.symbol.owner, i, e.arguments[0]!!.type, e.arguments[i]!!.type)

    /** Evaluates the arguments of an operation after its receiver; those left to their defaults are not among them. */
    private fun operands(e: IrCall, env: Env, k: (List<AExpr>, Env) -> AExpr): AExpr {
        val given = (1 until e.arguments.size).filter { e.arguments[it] != null }
        fun go(j: Int, env1: Env, acc: List<AExpr>): AExpr {
            if (j == given.size) return k(acc.mapIndexed { n, v -> currentArray(e.arguments[given[n]], env1) ?: v }, env1)
            val arg = e.arguments[given[j]]!!
            if (arg is IrVararg || arg is IrFunctionExpression) throw Unsupported(arg, "call to ${Models.signature(e.symbol.owner)}: a ${if (arg is IrVararg) "vararg" else "lambda"} is not supported here")
            return expr(arg, env1) { v, env2 -> coerceK(v, arg.type, operandType(e, given[j]), env2) { cv, env3 -> go(j + 1, env3, acc + cv) } }
        }
        return go(0, env, emptyList())
    }

    private fun operation(e: IrCall, receiver: AExpr, rest: List<AExpr>): Collections.Operation? {
        val given = (1 until e.arguments.size).filter { e.arguments[it] != null }
        val args = MutableList<AExpr?>(e.arguments.size) { null }
        val reps = MutableList<Rep?>(e.arguments.size) { null }
        args[0] = receiver
        reps[0] = rep(e.arguments[0]!!.type.makeNotNull())
        given.forEachIndexed { j, i -> args[i] = rest[j]; reps[i] = rep(operandType(e, i)) }
        return Collections.operation(e.symbol.owner, args, reps, Sharing.resultRep(program, e))
    }

    /** The operation [e] of a collection, string or array that [Collections] knows, or null if it is none. Its value is needed only if [used]. */
    private fun collectionCall(e: IrCall, env: Env, used: Boolean, k: ValueK): AExpr? {
        val f = e.symbol.owner
        val fq = f.fqNameWhenAvailable?.asString()
        if (fq in Collections.literals && e.arguments.isNotEmpty()) return collectionLiteral(e, f.name.asString(), env, k)
        if (fq == "kotlin.text.split") return split(e, env, k)
        val dummy = Id("_")
        if (e.arguments.isEmpty()) return Collections.operation(f, emptyList(), emptyList(), Sharing.resultRep(program, e))?.let { k(it.result!!.code, env) }
        if (e.arguments[0] == null || e.arguments.any { it is IrVararg || it is IrFunctionExpression }) return null
        val known = operation(e, dummy, e.arguments.drop(1).filterNotNull().map { dummy }) ?: return null
        if (known.update != null) return change(e, env, used) { p, v, env1 -> k(if (known.self && used) p.value(env1) else v, env1) }
        return expr(e.arguments[0]!!, env) { x, env1 ->
            coerceK(x, e.arguments[0]!!.type, e.arguments[0]!!.type.makeNotNull(), env1) { cx, env2 ->
                bindValue("receiver", cx, rep(e.arguments[0]!!.type.makeNotNull()), env2) { r, env3 ->
                    operands(e, env3) { rest, env4 ->
                        val value = operation(e, currentArray(e.arguments[0], env4) ?: r, rest)!!.result!!
                        result(e, value, env4, k)
                    }
                }
            }
        }
    }

    /** Passes [value] on as the value of [e], whose type may be nullable where [value] is not (as Java's are). */
    private fun result(e: IrCall, value: Collections.Value, env: Env, k: ValueK): AExpr {
        val expected = rep(e.type)
        val adapt: ValueK = { v, env1 ->
            when (expected) {
                value.rep -> k(v, env1)
                Rep.NullableRep(value.rep) -> k(AExpr.app("just", v), env1)
                else -> throw Unsupported(e, "the result of ${Models.signature(e.symbol.owner)} has another representation (${e.type.render()}) than expected")
            }
        }
        return if (value.effectful) bindEffect(value.code, env, adapt) else adapt(value.code, env)
    }

    /** An operation that changes its receiver: passes the changed place and the operation's value on. */
    private fun change(e: IrCall, env: Env, isUsed: Boolean, k: (Place, AExpr, Env) -> AExpr): AExpr = place(e.arguments[0]!!, env) { p0, env0 ->
        val used = isUsed && !isUnitOrNothing(e.type)
        fun go(p: Place, env1: Env): AExpr = operands(e, env1) { rest, env2 ->
            // The operands are used more than once: in the result, in the update and in the place's own update.
            named(e, rest, env2) { operands, env3 ->
                val old = p.value(env3)
                val op = if (Models.isArraySet(e.symbol.owner)) Collections.Operation(null, Collections.Value(rep(e.arguments[0]!!.type), AExpr.App(Id("aSet"), listOf(old) + operands), effectful = true))
                    else operation(e, old, operands)!!
                fun write(v: AExpr, env4: Env): AExpr {
                    val update = op.update!!
                    val store = { n: AExpr, env5: Env -> p.write(n, env5) { p2, env6 -> k(p2, v, env6) } }
                    return if (update.effectful) bindEffect(update.code, env4, store)
                        else if (Sharing.placeRoot(e.arguments[0])?.symbol in env4.borrows || e.arguments[0] !is IrGetValue) bindValue("changed", update.code, update.rep, env4, store)
                        else store(update.code, env4)
                }
                val value = op.result
                when {
                    value == null -> {
                        if (used && !op.self) throw Unsupported(e, "the result of ${Models.signature(e.symbol.owner)} is not modelled")
                        write(AExpr.unit, env3)
                    }
                    value.effectful -> if (used) result(e, value, env3, ::write) else bindEffect(value.code, env3) { _, env4 -> write(AExpr.unit, env4) }
                    used -> result(e, value, env3) { v, env4 -> bindValue("old", v, rep(e.type), env4, ::write) }
                    else -> write(AExpr.unit, env3)
                }
            }
        }
        if (p0.nullable) unwrapped(p0, Prim(PrimOp.SMART_CAST, mode.smartCast, listOf(p0.value(env0))), env0, ::go) else go(p0, env0)
    }

    private fun named(e: IrCall, values: List<AExpr>, env: Env, k: (List<AExpr>, Env) -> AExpr): AExpr {
        val given = (1 until e.arguments.size).filter { e.arguments[it] != null }
        fun go(i: Int, env1: Env, acc: List<AExpr>): AExpr {
            if (i == values.size) return k(acc, env1)
            val v = values[i]
            // Constants need no name.
            return if (e.arguments[given[i]] is IrConst) go(i + 1, env1, acc + v)
                else bindValue("arg", v, rep(operandType(e, given[i])), env1) { x, env2 -> go(i + 1, env2, acc + x) }
        }
        return go(0, env, emptyList())
    }

    /** A call that changes parts of collections: `fill(rows[i])`, or a variable that names such a part. */
    private fun placesCall(e: IrCall, ref: String, callee: IrSimpleFunction, env: Env, k: ValueK): AExpr {
        val changed = program.returnedParams(callee)
        val places = mutableMapOf<Int, Place>()
        fun go(i: Int, env1: Env, acc: List<AExpr>): AExpr {
            if (i == e.arguments.size) {
                val vs = acc.mapIndexed { j, v -> places[j]?.value?.invoke(env1) ?: currentArray(e.arguments[j], env1) ?: v }
                return bindEffect(at(e, AExpr.Call(ref, Id(fuel), vs)), env1) { r, env2 ->
                    val hasValue = StateResult.hasValue(callee)
                    fun part(n: Int) = if (!hasValue && changed.size == 1) r else AExpr.Proj(r, n + 1)
                    fun store(n: Int, env3: Env): AExpr {
                        if (n == changed.size) return k(if (hasValue) part(0) else AExpr.unit, env3)
                        // Nothing can read what became of an argument that was built for the call.
                        if (Sharing.placeRoot(e.arguments[changed[n]]) == null) return store(n + 1, env3)
                        return bindValue("changed", part(n + (if (hasValue) 1 else 0)), rep(callee.parameters[changed[n]].type), env3) { v, env4 ->
                            places.getValue(changed[n]).write(v, env4) { _, env5 -> store(n + 1, env5) }
                        }
                    }
                    store(0, env2)
                }
            }
            val arg = e.arguments[i] ?: throw Unsupported(e, "default arguments are not supported yet")
            val type = callee.parameters[i].type
            if (i in changed) return place(arg, env1) { p, env2 ->
                if (p.nullable || type.isMarkedNullable()) throw Unsupported(arg, "a nullable collection passed to a function that changes it is not supported yet")
                places[i] = p
                go(i + 1, env2, acc + p.value(env2))
            }
            return expr(arg, env1) { v, env2 -> coerceK(v, arg.type, type, env2) { cv, env3 -> go(i + 1, env3, acc + cv) } }
        }
        return go(0, env, emptyList())
    }

    private fun collectionLiteral(e: IrCall, name: String, env: Env, k: ValueK): AExpr? {
        val arg = e.arguments.singleOrNull() ?: return null
        val items = if (arg is IrVararg) arg.elements.map { it as? IrExpression ?: throw Unsupported(e, "spread arguments are not supported") } else listOf(arg)
        val type = types.typeArgument(e.type, 0) ?: return null
        fun go(i: Int, env1: Env, acc: List<AExpr>): AExpr {
            if (i < items.size) return expr(items[i], env1) { v, env2 -> coerceK(v, items[i].type, type, env2) { cv, env3 -> go(i + 1, env3, acc + cv) } }
            return k(Collections.literalOf(name, acc, rep(e.type)) ?: throw Unsupported(e, "$name(...) of these elements is not supported yet"), env1)
        }
        return go(0, env, emptyList())
    }

    /** `s.split(",")`, for a separator that is a constant of one character. */
    private fun split(e: IrCall, env: Env, k: ValueK): AExpr {
        val separator = ((e.arguments[1] as? IrVararg)?.elements?.singleOrNull() as? IrConst)?.value
        val c = (separator as? Char) ?: (separator as? String)?.singleOrNull()
        if (c == null || e.arguments.drop(2).any { it != null }) throw Unsupported(e, "split is supported only for one separator, a constant of one character")
        return expr(e.arguments[0]!!, env) { s, env1 -> k(AExpr.app("sSplit", s, Id("${c.code}")), env1) }
    }

    private fun constructCollection(e: IrConstructorCall, env: Env, k: ValueK): AExpr {
        val fq = e.symbol.owner.parentAsClass.fqNameWhenAvailable?.asString() ?: "?"
        val given = e.arguments.filterNotNull()
        fun go(i: Int, env1: Env, acc: List<AExpr>): AExpr {
            if (i < given.size) return expr(given[i], env1) { v, env2 -> coerceK(v, given[i].type, given[i].type.makeNotNull(), env2) { cv, env3 -> go(i + 1, env3, acc + cv) } }
            val value = Collections.constructor(fq, acc, given.map { rep(it.type.makeNotNull()) }, rep(e.type))
                ?: throw Unsupported(e, "constructor ${Models.signature(e.symbol.owner)}: no model in kotlin-shared")
            return if (value.effectful) bindEffect(value.code, env1, k) else k(value.code, env1)
        }
        return go(0, env, emptyList())
    }

    /** `a + b` of strings and `"$a$b"`: the values as strings, one after the other. */
    private fun concatenation(e: IrExpression, parts: List<IrExpression>, env: Env, k: ValueK): AExpr {
        fun go(i: Int, env1: Env, acc: List<AExpr>): AExpr {
            if (i == parts.size) return k(acc.reduceRightOrNull { a, b -> AExpr.app("sAppend", a, b) } ?: stringConst(""), env1)
            return expr(parts[i], env1) { v, env2 ->
                val s = Collections.string(rep(parts[i].type), v)
                    ?: throw Unsupported(parts[i], "a value of type ${parts[i].type.render()} in a string is not supported yet")
                go(i + 1, env2, acc + s)
            }
        }
        return go(0, env, emptyList())
    }

    // Helpers

    private fun isNullConst(e: IrExpression) = e is IrConst && e.kind == IrConstKind.Null

    private fun isUnitOrNothing(t: IrType): Boolean {
        val fq = t.classFqName?.asString()
        return !t.isMarkedNullable() && (fq == "kotlin.Unit" || fq == "kotlin.Nothing")
    }

    /** The variables in scope at [env] that [e] assigns, or whose arrays it changes in pure code, in order of first assignment. */
    private fun assignedOuterVars(e: IrElement, env: Env): List<IrValueDeclaration> {
        val result = LinkedHashSet<IrValueDeclaration>()
        e.acceptVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
            override fun visitSetValue(expression: IrSetValue) {
                if (expression.symbol in env.vars) result += expression.symbol.owner
                expression.acceptChildrenVoid(this)
            }
            override fun visitCall(expression: IrCall) {
                expression.acceptChildrenVoid(this)
                if (mode == Mode.PURE && program.usesCollections.isNotEmpty()) {
                    result += Sharing.changes(program, expression, program::returnedParams).flatten().filter { it.symbol in env.vars }
                } else if (mode == Mode.PURE) result += Ownership.changedVariables(expression, program::returnedParams).filter { it.symbol in env.vars }
            }
        })
        return result.toList()
    }
}

/** `==` and the comparisons of `Int`, `Char` and `Boolean`, which an array initializer may use ([FunctionTranslator]). */
private val TOTAL_COMPARISONS = setOf(
    "kotlin.internal.ir.EQEQ", "kotlin.internal.ir.less", "kotlin.internal.ir.lessOrEqual",
    "kotlin.internal.ir.greater", "kotlin.internal.ir.greaterOrEqual",
)

/**
 * What a function translated by state passing returns ([Ownership]): its Kotlin result, unless that is
 * `Unit`, and then the new value of each array parameter it changes; a tuple, if that is more than one.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
object StateResult {
    fun hasValue(f: IrSimpleFunction): Boolean = f.returnType.classFqName?.asString() != "kotlin.Unit"

    fun type(f: IrSimpleFunction, changed: List<Int>, value: AExpr, types: TypeMapper): AExpr {
        if (changed.isEmpty()) return value
        val parts = listOfNotNull(value.takeIf { hasValue(f) }) + changed.map { types.rep(f.parameters[it].type, Mode.PURE).type }
        return parts.singleOrNull() ?: AExpr.Sigma(parts)
    }

    /** The result [value] of a return at [env], where the parameters hold their arrays' final values. */
    fun value(f: IrSimpleFunction, changed: List<Int>, value: AExpr, env: Env): AExpr {
        if (changed.isEmpty()) return value
        val parts = listOfNotNull(value.takeIf { hasValue(f) }) + changed.map { env.vars.getValue(f.parameters[it].symbol) }
        return parts.singleOrNull() ?: AExpr.Tuple(parts)
    }
}

/** Arrays passing between heap code and functions of tier 0 or 1 (kotlin-shared's Kt.Heap). */
object Crossing {
    /** `freeze cInt 0 r`: the contents of heap array `r`, as a value. */
    fun freeze(element: ArrayElement, r: AExpr): AExpr {
        val rep = element.elementRep!!
        return AExpr.App(Id("freeze"), listOf(rep.codec, rep.default, r))
    }

    /** `thaw cInt kInt xs`: a new heap array holding the value `xs`. */
    fun thaw(element: ArrayElement, xs: AExpr): AExpr =
        AExpr.App(Id("thaw"), listOf(element.elementRep!!.codec, Id(element.arendKind), xs))
}
