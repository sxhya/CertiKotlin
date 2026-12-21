package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import certikotlin.kt2ard.backend.arend.AExpr.App
import certikotlin.kt2ard.backend.arend.AExpr.Bind
import certikotlin.kt2ard.backend.arend.AExpr.Id
import certikotlin.kt2ard.backend.arend.AExpr.Implicit
import certikotlin.kt2ard.backend.arend.AExpr.Lam
import certikotlin.kt2ard.backend.arend.AExpr.Let
import certikotlin.kt2ard.backend.arend.ArendPrinter
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrValueDeclaration
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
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
) {
    fun withVar(symbol: IrValueSymbol, value: AExpr) = copy(vars = vars + (symbol to value))
}

/** Code for `break` and `continue`, given the variables' values at the jump. */
class LoopTarget(val breakCode: (Env) -> AExpr, val continueCode: (Env) -> AExpr)

typealias ValueK = (AExpr, Env) -> AExpr
typealias StmtK = (Env) -> AExpr

/**
 * Translates the body of one Kotlin function to Arend in continuation-passing style.
 *
 * Every translation function receives the code that follows as a continuation `k` and returns
 * Arend code of type `KM R`, where `R` is the function's result type. Effectful operations become
 * `m >>= \lam t => k t`; `return` ignores `k`; a construct whose continuation is reached from
 * several branches binds it once as a join point (`\let k (x : T) ... : KM R => ... \in`).
 *
 * Mutable locals are not heap cells: each assignment binds a new Arend variable, a join point
 * takes the variables a construct assigns as parameters, and a loop carries them as its state.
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
    private val resultType: IrType,
    private val names: NameSupply,
    private val fuel: String = "fuel",
    private val lineOf: (IrElement) -> Int? = { null },
) {
    private val types get() = program.types
    private val resultRep: Rep = types.rep(resultType)

    private fun km(t: AExpr) = AExpr.app("KM", t)

    private fun at(element: IrElement, e: AExpr): AExpr = lineOf(element)?.let { AExpr.At(it, e) } ?: e

    // Statements

    fun stmts(list: List<IrStatement>, env: Env, k: StmtK): AExpr =
        if (list.isEmpty()) k(env) else stmt(list.first(), env) { env1 -> stmts(list.drop(1), env1, k) }

    fun stmt(s: IrStatement, env: Env, k: StmtK): AExpr = when (s) {
        is IrVariable -> {
            val init = s.initializer
            if (init == null) bindVar(s, types.rep(s.type).default, env, k)
            else expr(init, env) { v, env1 -> coerceK(v, init.type, s.type, env1) { cv, env2 -> bindVar(s, cv, env2, k) } }
        }
        is IrExpression -> expr(s, env) { _, env1 -> k(env1) }
        else -> throw Unsupported(s, "local declarations (${s::class.simpleName}) are not supported yet")
    }

    private fun bindVar(v: IrValueDeclaration, value: AExpr, env: Env, k: StmtK): AExpr {
        val name = names.fresh(v.name.asString())
        return Let(true, name, emptyList(), types.rep(v.type).type, value, k(env.withVar(v.symbol, Id(name))))
    }

    // Expressions

    fun expr(e: IrExpression, env: Env, k: ValueK): AExpr = when (e) {
        is IrConst -> k(const(e), env)
        is IrGetValue -> k(env.vars[e.symbol] ?: throw Unsupported(e, "unbound variable ${e.symbol.owner.name}"), env)
        is IrSetValue -> expr(e.value, env) { v, env1 ->
            coerceK(v, e.value.type, e.symbol.owner.type, env1) { cv, env2 ->
                bindVar(e.symbol.owner, cv, env2) { env3 -> k(AExpr.unit, env3) }
            }
        }
        is IrGetObjectValue ->
            if (e.type.classFqName?.asString() == "kotlin.Unit") k(AExpr.unit, env)
            else throw Unsupported(e, "object ${e.symbol.owner.name} is not in the subset")
        is IrWhen -> whenExpr(e, env, k)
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
        IrConstKind.Null -> Id("nothing")
        else -> throw Unsupported(e, "${e.kind} constants are not supported yet")
    }

    /** A block's value is that of its last statement. */
    private fun block(e: IrContainerExpression, env: Env, k: ValueK): AExpr {
        if (e.statements.isEmpty()) return k(AExpr.unit, env)
        val last = e.statements.last()
        return stmts(e.statements.dropLast(1), env) { env1 ->
            if (last is IrExpression) expr(last, env1, k) else stmt(last, env1) { env2 -> k(AExpr.unit, env2) }
        }
    }

    /** `just` where Kotlin silently treats a `T` as a `T?`. */
    fun coerce(v: AExpr, from: IrType, to: IrType): AExpr =
        if (to.isMarkedNullable() && !from.isMarkedNullable() && !types.isNothing(from)) AExpr.app("just", v) else v

    /**
     * [coerce], plus the other direction: the IR passes a smart-cast `T?` where a `T` is expected
     * without a cast node (e.g. into `Int` comparisons), so that needs a checked unwrap.
     */
    fun coerceK(v: AExpr, from: IrType, to: IrType, env: Env, k: ValueK): AExpr =
        if (from.isMarkedNullable() && !to.isMarkedNullable() && !types.isNothing(to) && !isNothingType(from)) {
            bindEffect(AExpr.app("smartCast", v), env, k)
        } else {
            k(coerce(v, from, to), env)
        }

    private fun isNothingType(t: IrType) = t.classFqName?.asString() == "kotlin.Nothing"

    /**
     * `if c t e`, kotlin-shared's `if`, rather than `\case c \with { ... }`: a call to a named
     * function can be matched by lemmas such as "a run of `if c t e` with `c = true` is a run of
     * `t`", while every `\case` is an anonymous definition of its own.
     */
    private fun ifThenElse(c: AExpr, t: AExpr, e: AExpr): AExpr = App(Id("if"), listOf(c, t, e))

    private fun bindEffect(m: AExpr, env: Env, k: ValueK): AExpr {
        val t = names.fresh("t")
        return Bind(m, t, k(Id(t), env))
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
        var uses = 0
        names.discarding { gen { _, _ -> uses++; AExpr.unit } }
        if (uses <= 1) return gen(k)

        val j = names.fresh("k")
        val valueName = valueRep?.let { names.fresh("v") }
        val paramNames = assigned.map { names.fresh(it.name.asString()) }
        val joinEnv = assigned.zip(paramNames).fold(env) { acc, (d, n) -> acc.withVar(d.symbol, Id(n)) }
        val body = k(valueName?.let(::Id) ?: AExpr.unit, joinEnv)
        val params = listOfNotNull(valueName?.let { it to valueRep.type }) +
            assigned.zip(paramNames).map { (d, n) -> n to types.rep(d.type).type }
        val call: ValueK = { v, envAtJump ->
            val args = listOfNotNull(if (valueRep != null) v else null) + assigned.map { envAtJump.vars.getValue(it.symbol) }
            if (args.isEmpty()) Id(j) else App(Id(j), args)
        }
        return Let(false, j, params, km(resultRep.type), body, gen(call))
    }

    private fun whenExpr(e: IrWhen, env: Env, k: ValueK, asStatement: Boolean = false): AExpr {
        val valueRep = if (asStatement || isUnitOrNothing(e.type)) null else types.rep(e.type)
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
        1 -> types.rep(state[0].type).type
        else -> AExpr.Sigma(state.map { types.rep(it.type).type })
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
                    Let(true, p.second, emptyList(), types.rep(p.first.type).type, AExpr.Proj(Id(s), i + 1), acc)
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
            App(Id("loop"), listOf(
                Implicit(stateType(state)), Implicit(resultRep.type), Id(fuel), pack(state, env),
                Lam(listOf(param, again), unpackCode(body)),
            ))
        }
    }

    private fun optionalExpr(e: IrExpression?, env: Env, k: StmtK): AExpr =
        if (e == null) k(env) else expr(e, env) { _, env1 -> k(env1) }

    /**
     * `for (x in r)`, which the compiler lowered to an iterator and a `while` loop:
     *
     *     BLOCK FOR_LOOP { VAR <iterator> = r.iterator(); WHILE (it.hasNext()) { VAR x = it.next(); body } }
     *
     * Only `Int` progressions are supported so far; they are iterated without allocating them.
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
        return progression(iterable, env) { first, more, last, step, env1 ->
            val state = assignedOuterVars(e, env1)
            withJoin(env1, state, null, { _, envAfter -> k(envAfter) }) { exit ->
                val i = names.fresh(loopVar.name.asString())
                val again = names.fresh("again")
                val (param, innerEnv, unpackCode) = unpack(state, env1)
                val continueCode = { en: Env -> App(Id(again), listOf(pack(state, en))) }
                val loopEnv = innerEnv.withVar(loopVar.symbol, Id(i))
                    .let { it.copy(loops = it.loops + (inner to LoopTarget({ en -> exit(AExpr.unit, en) }, continueCode))) }
                val bodyCode = stmts(body.statements.drop(1), loopEnv) { en -> continueCode(en) }
                val (exitParam, exitEnv, exitUnpack) = unpack(state, env1)
                App(Id("forProgression"), listOf(
                    Implicit(stateType(state)), Implicit(resultRep.type), Id(fuel), first, more, last, step, pack(state, env1),
                    Lam(listOf(i, param, again), unpackCode(bodyCode)),
                    Lam(listOf(exitParam), exitUnpack(exit(AExpr.unit, exitEnv))),
                ))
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
            Models.until -> argsBound(call, env) { a, b, e ->
                k(a, AExpr.app("ilt", a, b), AExpr.app("isub", b, one), one, e)
            }
            Models.downTo -> argsBound(call, env) { a, b, e -> k(a, AExpr.app("ige", a, b), b, AExpr.app("neg32", one), e) }
            in Models.indices -> args(call, env) { vs, env1 ->
                bindEffect(AExpr.app("arrSize", vs[0]), env1) { n, env2 ->
                    k(Id("0"), AExpr.app("ilt", Id("0"), n), AExpr.app("isub", n, one), one, env2)
                }
            }
            else -> throw Unsupported(r, "for-loops over $sig are not supported yet")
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
            if (i == params.size) return k(acc, env1)
            val arg = call.arguments[i] ?: throw Unsupported(call, "default arguments are not supported yet")
            if (arg is IrVararg) throw Unsupported(arg, "vararg arguments are not supported here")
            return expr(arg, env1) { v, env2 ->
                coerceK(v, arg.type, params[i].type, env2) { cv, env3 -> go(i + 1, env3, acc + cv) }
            }
        }
        return go(0, env, emptyList())
    }

    private fun call(e: IrCall, env: Env, k: ValueK): AExpr {
        val callee = e.symbol.owner
        val fq = callee.fqNameWhenAvailable?.asString()
        when (fq) {
            "kotlin.internal.ir.EQEQ" -> return equality(e, env, k)
            "kotlin.internal.ir.EQEQEQ" -> return args(e, env) { vs, env1 -> k(AExpr.app("eqN", vs[0], vs[1]), env1) }
            "kotlin.internal.ir.less", "kotlin.internal.ir.lessOrEqual",
            "kotlin.internal.ir.greater", "kotlin.internal.ir.greaterOrEqual" -> return comparison(e, fq, env, k)
        }
        if (Contracts.isSpecCall(e)) throw Unsupported(e, "preconditions and postconditions must be the first statements of a function body")
        Models.arrayLiterals[fq]?.let { (kind, con) -> return arrayLiteral(e, kind, con, env, k) }

        // A default accessor of a property of a user class: a field of the object.
        val property = callee.correspondingPropertySymbol?.owner
        if (property != null && callee.origin == IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR) {
            val field = program.fieldOf(property)
            if (field != null) {
                return args(e, env) { vs, env1 ->
                    if (callee.parameters.size == 1) {
                        bindEffect(AExpr.app("getField", field.rep.codec, vs[0], Id("${field.index}")), env1, k)
                    } else {
                        bindEffect(AExpr.app("setField", field.rep.codec, vs[0], Id("${field.index}"), vs[1]), env1, k)
                    }
                }
            }
        }

        program.functionRef(callee)?.let { ref ->
            return args(e, env) { vs, env1 -> bindEffect(at(e, App(ref, listOf(Id(fuel)) + vs)), env1, k) }
        }

        val model = Models.find(callee)
            ?: throw Unsupported(e, "call to ${Models.signature(callee)}: no model in kotlin-shared")
        return args(e, env) { vs, env1 ->
            val code = model.build(Models.Call(vs, types.rep(e.type)))
            if (model.effectful) bindEffect(code, env1, k) else k(code, env1)
        }
    }

    private fun constructorCall(e: IrConstructorCall, env: Env, k: ValueK): AExpr {
        val ctor = e.symbol.owner
        program.constructorRef(ctor)?.let { ref ->
            return args(e, env) { vs, env1 -> bindEffect(App(ref, listOf(Id(fuel)) + vs), env1, k) }
        }
        val model = Models.find(ctor)
            ?: throw Unsupported(e, "constructor ${Models.signature(ctor)}: no model in kotlin-shared")
        return args(e, env) { vs, env1 ->
            val code = model.build(Models.Call(vs, types.rep(e.type)))
            if (model.effectful) bindEffect(code, env1, k) else k(code, env1)
        }
    }

    private fun arrayLiteral(e: IrCall, kind: String, con: String, env: Env, k: ValueK): AExpr {
        // `intArrayOf()` with no elements has no vararg argument at all.
        val vararg = e.arguments.singleOrNull() as? IrVararg
        val elements = vararg?.elements.orEmpty().map { it as? IrExpression ?: throw Unsupported(e, "spread arguments are not supported") }
        fun go(i: Int, env1: Env, acc: List<AExpr>): AExpr {
            if (i == elements.size) {
                // `(vInt 1 :: vInt 8 :: nil)`, an Arend array literal of stored values.
                val items = acc.map { ArendPrinter.inline(AExpr.app(con, it)) } + "nil"
                return bindEffect(AExpr.app("arrayOf", Id(kind), Id(items.joinToString(" :: ", "(", ")"))), env1, k)
            }
            return expr(elements[i], env1) { v, env2 -> go(i + 1, env2, acc + v) }
        }
        return go(0, env, emptyList())
    }

    /** Kotlin `==`: structural for primitives, identity for instances of user classes (which are final and have no `equals`). */
    private fun equality(e: IrCall, env: Env, k: ValueK): AExpr {
        val a = e.arguments[0]!!
        val b = e.arguments[1]!!
        return expr(a, env) { va, env1 ->
            expr(b, env1) { vb, env2 ->
                when {
                    isNullConst(a) && isNullConst(b) -> k(Id("true"), env2)
                    isNullConst(a) -> k(if (b.type.isMarkedNullable()) AExpr.app("isNothing", vb) else Id("false"), env2)
                    isNullConst(b) -> k(if (a.type.isMarkedNullable()) AExpr.app("isNothing", va) else Id("false"), env2)
                    else -> {
                        val base = types.rep(a.type.makeNotNull())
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
        is Rep.RefRep -> when (rep.kind) {
            is RefKind.UserClass, is RefKind.Array -> Id("eqN")
        }
        else -> throw Unsupported(at, "== on this type is not supported yet")
    }

    private fun comparison(e: IrCall, fq: String, env: Env, k: ValueK): AExpr {
        val rep = types.rep(e.arguments[0]!!.type)
        val prefix = when (rep) {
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
            else -> expr(arg, env) { _, env1 -> k(AExpr.unit, env1) }
        }
        IrTypeOperator.IMPLICIT_INTEGER_COERCION -> expr(e.argument, env, k)
        IrTypeOperator.IMPLICIT_CAST ->
            if (e.argument.type.isMarkedNullable() && !e.typeOperand.isMarkedNullable()) {
                expr(e.argument, env) { v, env1 -> bindEffect(AExpr.app("smartCast", v), env1, k) }
            } else {
                expr(e.argument, env, k)
            }
        IrTypeOperator.IMPLICIT_NOTNULL ->
            expr(e.argument, env) { v, env1 -> bindEffect(AExpr.app("notNull", v), env1, k) }
        else -> throw Unsupported(e, "type operator ${e.operator} is not supported yet")
    }

    // Helpers

    private fun isNullConst(e: IrExpression) = e is IrConst && e.kind == IrConstKind.Null

    private fun isUnitOrNothing(t: IrType): Boolean {
        val fq = t.classFqName?.asString()
        return !t.isMarkedNullable() && (fq == "kotlin.Unit" || fq == "kotlin.Nothing")
    }

    /** The variables in scope at [env] that [e] assigns, in order of first assignment. */
    private fun assignedOuterVars(e: IrElement, env: Env): List<IrValueDeclaration> {
        val result = LinkedHashSet<IrValueDeclaration>()
        e.acceptVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
            override fun visitSetValue(expression: IrSetValue) {
                if (expression.symbol in env.vars) result += expression.symbol.owner
                expression.acceptChildrenVoid(this)
            }
        })
        return result.toList()
    }
}
