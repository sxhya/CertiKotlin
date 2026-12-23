package certikotlin.kt2ard.backend

import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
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
import org.jetbrains.kotlin.ir.expressions.IrBreakContinue
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrMemberAccessExpression
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrReturnableBlock
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrVararg
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.expressions.IrWhileLoop
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.parentClassOrNull
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid

/**
 * Checks that a function that uses collections can be translated by *state passing* (kt2ard README):
 * lists, sets, maps, `StringBuilder`s and arrays are values, and a change gives the variable that holds
 * one its new value. That is exact while a collection that changes is reached in one way only, so:
 *
 * - A collection has one *owner*: a variable, or the collection it is an element of. A variable owns
 *   what it gets if that is new: built there, returned by a function, taken out of a list
 *   (`queue.removeFirst()`), or moved from a variable that is not used after that.
 * - What is stored in a collection must be new in the same sense: `res.add(ArrayList(path))`.
 * - A `val` that names part of another collection (`val row = grid[i]`, `val next = graph[v]!!`, the
 *   variable of a `for` loop) is a *borrow*. The collection may not change while the borrow is still used,
 *   except through the borrow itself, if that names one place (`xs[i]`, `m[k]`): the change is then made
 *   in the collection too.
 * - A variable of any type that a local function assigns is a parameter it changes ([Lowering]).
 * - `val l = m.getOrDefault(k, new)` or `m[k] ?: new` may change if `m[k] = l` follows in any case
 *   ([isDetached]): in between, `m` is out of date, and nothing looks at it.
 * - A function returns only new collections; two parameters that may be the same collection may not
 *   change unless all calls are known; `==` may not compare references.
 *
 * Unlike [Ownership], which falls back to the heap, a violation is an error: collections have no other
 * translation.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
object Sharing {
    /** Whether [f] uses something that only code without a heap has. */
    fun needsValues(program: ProgramInfo, f: IrFunction): Boolean {
        val types = program.types
        if ((f.parameters.map { it.type } + f.returnType).any(types::isCollection) || f.parameters.any { it.isAssignable }) return true
        var found = false
        f.body?.acceptVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                if (element is IrExpression && types.isCollection(element.type)) found = true
                element.acceptChildrenVoid(this)
            }
            override fun visitCall(expression: IrCall) {
                if (expression.symbol.owner.parameters.any { it.isAssignable }) found = true
                if (expression.arguments.firstOrNull()?.let { types.isArray(it.type) } == true && Collections.nameIs(expression.symbol.owner, "sort", "fill")) found = true
                visitElement(expression)
            }
        })
        return found
    }

    // Places

    /**
     * The variable whose collection a change of [e] in place changes: `x` for `x`, `x[i]`, `x[k]!!`,
     * `x.append(..)`. Null if [e] is not such a place.
     */
    fun placeRoot(e: IrExpression?): IrValueDeclaration? = when (e) {
        is IrGetValue -> Ownership.root(e.symbol.owner)
        is IrTypeOperatorCall -> placeRoot(e.argument)
        is IrReturnableBlock -> null
        is IrContainerExpression -> if (e.origin == Lowering.SHALLOW_COPY) null else placeRoot(e.statements.lastOrNull() as? IrExpression)
        is IrCall -> e.symbol.owner.let { f -> if (isNotNull(f) || Collections.isPlace(f) || isSelf(f)) placeRoot(e.arguments[0]) else null }
        else -> null
    }

    fun isNotNull(f: IrFunction) = f.fqNameWhenAvailable?.asString() == "kotlin.internal.ir.CHECK_NOT_NULL"

    /** Functions of `StringBuilder` that return it. */
    private fun isSelf(f: IrFunction) = Collections.nameIs(f, "append", "deleteCharAt") || Collections.nameIs(f, "reverse", "deleteAt", "clear") && f.returnType.classFqName?.asString() == Collections.BUILDER

    /** The initializer of [v] if [v] names part of a collection in place, so that a change of it is a change there. */
    private fun borrowed(program: ProgramInfo, v: IrValueDeclaration): IrExpression? {
        val init = (v as? IrVariable)?.takeIf { !it.isVar && it !in program.detached && it.origin != IrDeclarationOrigin.FOR_LOOP_VARIABLE }?.initializer ?: return null
        return init.takeIf { placeRoot(it).let { root -> root != null && (it !is IrContainerExpression || chainLeaves(program, it, root)) } }
    }

    /** Whether [root], where [e] ends, names something outside [e]: `m.getOrPut(k) { new }`, but not a new collection made in [e]. */
    private fun chainLeaves(program: ProgramInfo, e: IrContainerExpression, root: IrValueDeclaration): Boolean =
        root !in e.statements || borrowed(program, root) != null

    /** Whether changes of [v] must also be made where it was read from. */
    fun isPlaceBorrow(program: ProgramInfo, v: IrValueDeclaration): Boolean = program.types.isMutable(v.type) && borrowed(program, v) != null

    /** [v] and the variables whose collections change with the one it holds. */
    private fun chain(program: ProgramInfo, v: IrValueDeclaration): List<IrValueDeclaration> {
        val result = mutableListOf(v)
        while (true) result += borrowed(program, result.last())?.let(::placeRoot)?.takeIf { it !in result } ?: return result
    }

    /** What the call [e] itself changes, each with [chain]. */
    fun changes(program: ProgramInfo, e: IrCall, returned: (IrFunction) -> Collection<Int>): List<List<IrValueDeclaration>> {
        val f = e.symbol.owner
        val places = if (isChange(program, e)) listOf(e.arguments[0]) else returned(f).map { e.arguments.getOrNull(it) }
        return places.mapNotNull(::placeRoot).map { chain(program, it) }
    }

    /** Whether [e] is an operation that changes its receiver. */
    fun isChange(program: ProgramInfo, e: IrCall): Boolean {
        val f = e.symbol.owner
        if (Models.isArraySet(f)) return true
        return operation(program, e)?.update != null
    }

    private val dummy = certikotlin.kt2ard.backend.arend.AExpr.Id("_")

    private fun operation(program: ProgramInfo, e: IrCall): Collections.Operation? = try {
        fun rep(t: IrType) = program.types.rep(t, Mode.PURE)
        val f = e.symbol.owner
        val receiver = e.arguments.firstOrNull()?.type
        val reps = e.arguments.mapIndexed { i, a ->
            if (a == null || a is IrFunctionExpression || a is IrVararg) null else rep(if (receiver == null) a.type else argumentType(program, f, i, receiver, a.type))
        }
        Collections.operation(f, e.arguments.map { it?.let { dummy } }, reps, resultRep(program, e))
    } catch (_: UnsupportedType) {
        null
    }

    fun resultRep(program: ProgramInfo, e: IrExpression): Rep =
        if (program.types.isNothing(e.type)) Rep.UnitRep else program.types.rep(e.type, Mode.PURE)

    /** The type argument [i] of [f] is converted to before an operation gets it, or [actual] if it stays as it is. */
    fun argumentType(program: ProgramInfo, f: IrFunction, i: Int, receiver: IrType, actual: IrType): IrType {
        if (i == 0) return receiver
        val types = program.types
        val expected = Collections.argumentType(f, i, receiver, types)
        val fq = expected.classFqName?.asString()
        // A parameter of a general type (`Any?`, `Iterable<T>`) says nothing about the argument.
        return if (fq == null || fq == "kotlin.Any" || types.isCollection(expected) && expected === f.parameters[i].type || expected === f.parameters[i].type && (Collections.isIntrinsic(f) || !actual.isMarkedNullable())) actual else expected
    }

    // Detached parts of maps

    /** The variables of [f] that hold a part of a map which is put back in any case after it has changed. */
    fun detached(types: TypeMapper, f: IrFunction): Set<IrVariable> = buildSet {
        f.body?.acceptVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
            override fun visitBlockBody(body: IrBlockBody) { statements(body.statements); visitElement(body) }
            override fun visitContainerExpression(expression: IrContainerExpression) { statements(expression.statements); visitElement(expression) }

            override fun visitCall(expression: IrCall) {
                // m[k] = { val l = m.getOrDefault(k, new); ...; l }
                val block = expression.arguments.getOrNull(2) as? IrContainerExpression
                if (Collections.isPut(expression.symbol.owner) && block != null && block !is IrReturnableBlock) {
                    val l = block.statements.firstOrNull() as? IrVariable
                    val last = (block.statements.lastOrNull() as? IrGetValue)?.symbol?.owner
                    if (l != null && last != null && Ownership.root(last) == l && putBack(l, expression, block.statements.drop(1))) add(l)
                }
                visitElement(expression)
            }

            private fun statements(list: List<IrStatement>) {
                for ((i, s) in list.withIndex()) {
                    if (s !is IrVariable || !types.isMutable(s.type)) continue
                    val j = (i + 1 until list.size).firstOrNull { putOf(list[it])?.let { p -> (p.arguments[2] as? IrGetValue)?.symbol?.owner?.let(Ownership::root) == s } == true } ?: continue
                    if (putBack(s, putOf(list[j])!!, list.subList(i + 1, j)) && list.drop(j + 1).none { mentions(it, s) }) add(s)
                }
            }

            private fun putOf(s: IrStatement): IrCall? {
                val e = if (s is IrTypeOperatorCall) s.argument else s
                return (e as? IrCall)?.takeIf { Collections.isPut(it.symbol.owner) && it.arguments.size == 3 }
            }
        })
    }

    /** Whether [l] was read from the place that [put] writes, and [between] neither uses the map, nor jumps, nor changes what the key is. */
    private fun putBack(l: IrVariable, put: IrCall, between: List<IrStatement>): Boolean {
        if (l.isVar) return false
        val (map, key) = l.initializer?.let(::entryOf) ?: return false
        val target = (put.arguments[0] as? IrGetValue)?.symbol?.owner?.let(Ownership::root) ?: return false
        if (map != target || !same(key, put.arguments[1]!!)) return false
        val used = variables(key)
        return between.none { s ->
            var bad = mentions(s, map)
            s.acceptVoid(object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
                override fun visitReturn(expression: IrReturn) { bad = true }
                override fun visitBreakContinue(jump: IrBreakContinue) { bad = true }
                override fun visitSetValue(expression: IrSetValue) { if (expression.symbol.owner in used) bad = true; visitElement(expression) }
                override fun visitCall(expression: IrCall) {
                    // Anything the key is computed from must stay as it is; being passed on is taken for a change.
                    if (expression.symbol.owner.returnType.classFqName?.asString() == "kotlin.Unit" && expression.arguments.any { placeRoot(it) in used }) bad = true
                    visitElement(expression)
                }
            })
            bad
        }
    }

    /** The map and key of `m[k]`, `m[k]!!`, `m.getOrDefault(k, d)`, `m[k] ?: d`, for a map that a variable holds. */
    private fun entryOf(e: IrExpression): Pair<IrValueDeclaration, IrExpression>? = when (e) {
        is IrTypeOperatorCall -> entryOf(e.argument)
        is IrCall -> {
            val f = e.symbol.owner
            when {
                isNotNull(f) -> entryOf(e.arguments[0]!!)
                Collections.isGetOrDefault(f) || Collections.nameIs(f, "get") && e.arguments[0]!!.type.classFqName?.asString() in Collections.maps ->
                    (e.arguments[0] as? IrGetValue)?.let { Ownership.root(it.symbol.owner) to e.arguments[1]!! }
                else -> null
            }
        }
        // { val t = m[k]; when { t == null -> d; else -> t } }
        is IrBlock -> ((e.statements.getOrNull(0) as? IrVariable)?.takeIf { e.origin == IrStatementOrigin.ELVIS && e.statements.size == 2 })?.initializer?.let(::entryOf)
        else -> null
    }

    private fun same(a: IrExpression, b: IrExpression): Boolean {
        fun resolved(e: IrExpression): IrExpression = when (e) {
            is IrTypeOperatorCall -> resolved(e.argument)
            is IrGetValue -> (e.symbol.owner as? IrVariable)?.takeIf { !it.isVar && it.origin != IrDeclarationOrigin.FOR_LOOP_VARIABLE }?.initializer
                ?.let(::resolved)?.takeIf { it is IrGetValue || it is IrConst } ?: e
            else -> e
        }
        val x = resolved(a)
        val y = resolved(b)
        return when {
            x is IrConst && y is IrConst -> x.value == y.value
            x is IrGetValue && y is IrGetValue -> x.symbol == y.symbol
            x is IrCall && y is IrCall -> x.symbol == y.symbol && x.arguments.size == y.arguments.size && isPure(x.symbol.owner) &&
                x.arguments.zip(y.arguments).all { (p, q) -> p == null && q == null || p != null && q != null && same(p, q) }
            else -> false
        }
    }

    /** Whether [f] is a function of its arguments' values, as far as keys need it. */
    private fun isPure(f: IrFunction) = Models.find(f, Mode.PURE) != null ||
        Collections.nameIs(f, "joinToString", "sorted", "toList", "concatToString", "String", "toString", "get", "<get-key>", "component1")

    private fun variables(e: IrElement): Set<IrValueDeclaration> = buildSet {
        e.acceptVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
            override fun visitGetValue(expression: IrGetValue) { add(Ownership.root(expression.symbol.owner)) }
        })
    }

    private fun mentions(e: IrElement, v: IrValueDeclaration): Boolean = v in variables(e)

    // The check

    /** Throws [Unsupported] where [f] breaks the rules. */
    fun check(program: ProgramInfo, f: IrSimpleFunction, effects: Map<IrFunction, FunctionEffects>, passing: Set<IrFunction>) = Checker(program, f, effects, passing).check()

    private class Checker(val program: ProgramInfo, val f: IrSimpleFunction, val effects: Map<IrFunction, FunctionEffects>, val passing: Set<IrFunction>) {
        private val types = program.types
        private val iterables = mutableMapOf<IrVariable, IrExpression>()
        private val following = mutableMapOf<IrVariable, List<IrStatement>>()
        private val order = mutableMapOf<IrElement, Int>()
        private val done = mutableMapOf<IrElement, Int>()
        private val loops = mutableMapOf<IrElement, List<IrWhileLoop>>()
        /** For each call, assignment and use of a variable, the branches it is in, and whether it is in the branch's result rather than its condition. */
        private val branches = mutableMapOf<IrElement, Map<IrWhen, Pair<Int, Boolean>>>()
        private val moved = mutableSetOf<IrGetValue>()

        private fun reject(at: IrElement, message: String): Nothing = throw Unsupported(at, "$message (kt2ard README, \"State passing\")")

        private fun returned(g: IrFunction): Set<Int> = if (g in passing) effects.getValue(g).mutatedParams else emptySet()

        fun check() {
            val body = f.body ?: return
            for (t in f.parameters.map { it.type } + f.returnType) if (isHeapObject(t)) {
                reject(f, "${f.name} uses collections and objects of ${types.userClass(t)!!.name}, a class with mutable fields: such objects live in a heap, where collections are not modelled yet")
            }
            index(body)
            val changed = changesIn(body).flatten().toSet()
            if (f.visibility != DescriptorVisibilities.PRIVATE) for (p in f.parameters) if (p in changed) {
                val other = f.parameters.firstOrNull { it != p && types.isMutable(it.type) && mayShare(rep(it.type), rep(p.type)) } ?: continue
                reject(f, "${f.name} changes ${p.name}, which a caller could also pass as part of ${other.name}; make ${f.name} private so that all its calls can be checked")
            }
            body.acceptVoid(visitor)
        }

        private fun rep(t: IrType) = types.rep(t, Mode.PURE)

        private fun isHeapObject(t: IrType) = types.userClass(t)?.let { !program.isValueClass(it) } == true

        /** Whether one of the two could be, or have as a part, the other. */
        private fun mayShare(a: Rep, b: Rep): Boolean {
            fun parts(r: Rep): Set<Rep> = when (r) {
                is Rep.ListRep -> parts(r.element) + r
                is Rep.SetRep -> parts(r.element) + r
                is Rep.BoxedRep -> parts(r.element) + r
                is Rep.MapRep -> parts(r.key) + parts(r.value) + r
                is Rep.EntryRep -> parts(r.key) + parts(r.value)
                is Rep.NullableRep -> parts(r.base)
                is Rep.GridRep -> setOf(r, Rep.ArrRep(r.element))
                is Rep.ArrRep, Rep.BuilderRep -> setOf(r)
                else -> emptySet()
            }
            return parts(a).any { it in parts(b) }
        }

        /** Notes for each variable what follows it in its block, and the order and loops of its uses. */
        private fun index(body: IrElement) {
            var next = 0
            val stack = mutableListOf<IrWhileLoop>()
            var inside = emptyMap<IrWhen, Pair<Int, Boolean>>()
            body.acceptVoid(object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) {
                    order[element] = next++
                    if (element is IrGetValue || element is IrVariable || element is IrCall || element is IrSetValue) {
                        loops[element] = stack.toList()
                        branches[element] = inside
                    }
                    element.acceptChildrenVoid(this)
                    done[element] = next++
                }
                private fun list(statements: List<IrStatement>) = statements.forEachIndexed { i, s -> if (s is IrVariable) following[s] = statements.drop(i + 1) }
                override fun visitBlockBody(body: IrBlockBody) { list(body.statements); visitElement(body) }
                override fun visitContainerExpression(expression: IrContainerExpression) { list(expression.statements); visitElement(expression) }
                override fun visitBlock(expression: IrBlock) {
                    forLoop(expression)?.let { (xs, x, _) -> iterables[x] = xs }
                    visitContainerExpression(expression)
                }
                override fun visitWhen(expression: IrWhen) {
                    val around = inside
                    order[expression] = next++
                    expression.branches.forEachIndexed { i, b ->
                        inside = around + (expression to (i to false))
                        b.condition.acceptVoid(this)
                        inside = around + (expression to (i to true))
                        b.result.acceptVoid(this)
                    }
                    inside = around
                    done[expression] = next++
                }
                override fun visitWhileLoop(loop: IrWhileLoop) {
                    stack += loop
                    visitElement(loop)
                    stack.removeLast()
                }
            })
        }

        /** What a `for` loop is over, its variable and its body. */
        private fun forLoop(e: IrExpression): Triple<IrExpression, IrVariable, IrContainerExpression>? {
            if (e !is IrBlock || e.origin != IrStatementOrigin.FOR_LOOP) return null
            val xs = ((e.statements.getOrNull(0) as? IrVariable)?.initializer as? IrCall)?.arguments?.getOrNull(0) ?: return null
            val body = (e.statements.getOrNull(1) as? IrWhileLoop)?.body as? IrContainerExpression ?: return null
            return Triple(xs, body.statements.firstOrNull() as? IrVariable ?: return null, body)
        }

        private fun changesIn(e: IrElement): List<List<IrValueDeclaration>> = changesAt(e).map { it.second }

        /** The changes in [e] with the calls and assignments that make them. */
        private fun changesAt(e: IrElement): List<Pair<IrElement, List<IrValueDeclaration>>> = buildList {
            e.acceptVoid(object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
                override fun visitCall(expression: IrCall) {
                    if (!isPutBack(expression)) addAll(changes(program, expression, ::returned).map { expression to withMap(it) })
                    visitElement(expression)
                }
                override fun visitSetValue(expression: IrSetValue) {
                    if (types.isMutable(expression.symbol.owner.type)) add(expression to listOf(expression.symbol.owner))
                    visitElement(expression)
                }
            })
        }

        /** A change of a detached part of a map is one of the map for whoever else refers to that part. */
        private fun withMap(chain: List<IrValueDeclaration>): List<IrValueDeclaration> =
            chain + chain.filter { it in program.detached }.mapNotNull { v -> (v as IrVariable).initializer?.let(::entryOf)?.first }

        /** `m[k] = l` for a detached `l`. */
        private fun isPutBack(e: IrCall): Boolean = Collections.isPut(e.symbol.owner) && e.arguments.getOrNull(2).let { v ->
            val x = if (v is IrContainerExpression) v.statements.lastOrNull() else v
            (x as? IrGetValue)?.symbol?.owner?.let(Ownership::root) in program.detached
        }

        // Where a value comes from

        /** The variables whose collections [e] may be, or be part of; none if it is new. */
        private fun roots(e: IrExpression): Set<IrValueDeclaration> {
            if (!types.isMutable(e.type)) return emptySet()
            return when (e) {
                is IrConst, is IrConstructorCall -> if (e is IrConstructorCall) copied(e) else emptySet()
                is IrGetValue -> rootsOf(Ownership.root(e.symbol.owner))
                is IrTypeOperatorCall -> roots(e.argument)
                is IrWhen -> e.branches.flatMap { roots(it.result) }.toSet()
                is IrReturnableBlock -> reject(e, "a lambda that returns a collection from several places is not supported")
                is IrContainerExpression -> {
                    if (e.origin == Lowering.SHALLOW_COPY) {
                        return if (hasMutableElements(e.type)) e.statements.firstNotNullOf { s -> (s as? IrExpression)?.let(::forLoop) }.let { roots(it.first) } else emptySet()
                    }
                    val last = e.statements.lastOrNull() as? IrExpression ?: return emptySet()
                    roots(last) - e.statements.filterIsInstance<IrVariable>().toSet()
                }
                is IrCall -> callRoots(e)
                else -> reject(e, "it is not known where this collection comes from (${e::class.simpleName})")
            }
        }

        private fun rootsOf(v: IrValueDeclaration): Set<IrValueDeclaration> {
            if (v !is IrVariable) return setOf(v)
            iterables[v]?.let { return roots(it) + v }
            val init = v.initializer ?: return setOf(v)
            return if (v.isVar || isMove(init)) setOf(v) else roots(init) + v
        }

        private fun callRoots(e: IrCall): Set<IrValueDeclaration> {
            val g = e.symbol.owner
            return when {
                isNotNull(g) || isSelf(g) -> roots(e.arguments[0]!!)
                // Every function returns only new collections.
                effects[g] != null -> emptySet()
                Models.isRowRead(g) || Collections.isPart(g) -> e.arguments.filterNotNull().filter { types.isMutable(it.type) }.flatMap(::roots).toSet()
                // Taken out of the collection, which had the only reference to it.
                isChange(program, e) -> emptySet()
                else -> copied(e)
            }
        }

        /** A new collection, with the elements of the arguments if those are collections that can change. */
        private fun copied(e: IrMemberAccessExpression<*>): Set<IrValueDeclaration> =
            if (hasMutableElements(e.type)) e.arguments.filterNotNull().filter { types.isCollection(it.type) && it !is IrVararg }.flatMap(::roots).toSet() else emptySet()

        private fun hasMutableElements(t: IrType): Boolean =
            types.gridElement(t) == null && (0..1).any { i -> types.typeArgument(t, i)?.let(types::isMutable) == true }

        /** The last use of a variable that owns its collection, which passes to where [e] goes. */
        private fun isMove(e: IrExpression): Boolean {
            if (e !is IrGetValue) return false
            if (e in moved) return true
            val v = Ownership.root(e.symbol.owner) as? IrVariable ?: return false
            val init = v.initializer ?: return false
            if (v in iterables || !v.isVar && !isMove(init) && roots(init).isNotEmpty()) return false
            if (loops[e] != loops[v]) return false
            val at = order[e] ?: return false
            val last = (following[v] ?: return false).none { s ->
                var later = false
                s.acceptVoid(object : IrVisitorVoid() {
                    override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
                    override fun visitGetValue(expression: IrGetValue) {
                        val u = Ownership.root(expression.symbol.owner)
                        if (order.getValue(expression) > at && (u == v || types.isMutable(u.type) && u !is IrValueParameter && dependsOn(u, v))) later = true
                    }
                })
                later
            }
            if (last) moved += e
            return last
        }

        /** Whether [u] was read from the collection of [v]. */
        private fun dependsOn(u: IrValueDeclaration, v: IrValueDeclaration): Boolean {
            val source = iterables[u] ?: (u as? IrVariable)?.initializer ?: return false
            return variables(source).any { it == v || it != u && types.isMutable(it.type) && dependsOn(it, v) }
        }

        /** [e] is about to get another owner. */
        private fun own(e: IrExpression, what: String) {
            if (!types.isMutable(e.type) || isMove(e)) return
            val from = roots(e).firstOrNull() ?: return
            reject(e, "$what, and it stays reachable as ${name(from)} (or part of it): it needs to be a copy (ArrayList(..)), or to be used here for the last time")
        }

        private fun name(v: IrValueDeclaration): String = v.name.asString().let { if (it.startsWith("<")) "a temporary variable" else it }

        // Rules

        private var shallow = false

        private val visitor = object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)

            // Array initializers, which FunctionTranslator checks.
            override fun visitFunctionExpression(expression: IrFunctionExpression) {}

            override fun visitSimpleFunction(declaration: IrSimpleFunction) =
                reject(declaration, "the local function ${declaration.name} is not supported here")

            override fun visitVariable(declaration: IrVariable) {
                visitElement(declaration)
                val init = declaration.initializer ?: return
                if (!types.isMutable(declaration.type) || declaration in iterables || Ownership.root(declaration) != declaration) return
                if (declaration.isVar) own(init, "${name(declaration)} gets this collection")
                else if (!isMove(init) && roots(init).isNotEmpty()) borrow(declaration, following[declaration].orEmpty(), Sharing.isPlaceBorrow(program, declaration) || declaration in program.detached)
            }

            override fun visitSetValue(expression: IrSetValue) {
                own(expression.value, "${name(expression.symbol.owner)} gets this collection")
                visitElement(expression)
            }

            override fun visitReturn(expression: IrReturn) {
                visitElement(expression)
                if (expression.returnTargetSymbol != f.symbol) return
                val p = roots(expression.value).firstOrNull { it is IrValueParameter } ?: return
                reject(expression, "${f.name} returns ${name(p)} (or part of it), which its caller has already: it needs to return a copy")
            }

            override fun visitBlock(expression: IrBlock) {
                val before = shallow
                if (expression.origin == Lowering.SHALLOW_COPY) shallow = true
                forLoop(expression)?.let { (xs, x, body) -> loop(xs, x, body) }
                visitElement(expression)
                shallow = before
            }

            override fun visitConstructorCall(expression: IrConstructorCall) {
                if (isHeapObject(expression.type)) reject(expression, "a function that uses collections builds an object of a class with mutable fields")
                visitElement(expression)
            }

            override fun visitCall(expression: IrCall) {
                call(expression)
                visitElement(expression)
            }
        }

        /** Whether [use] is in a branch that is not taken when [change] is reached. */
        private fun excluded(change: IrElement, use: IrElement): Boolean =
            branches.getValue(change).any { (w, at) -> at.second && branches.getValue(use)[w].let { it != null && it.first != at.first } }

        /** [v] is part of another collection. [inPlace] says that it may change. */
        private fun borrow(v: IrVariable, scope: List<IrStatement>, inPlace: Boolean) {
            val sources = roots(v.initializer ?: iterables.getValue(v)) + iterables[v]?.let(::roots).orEmpty() - v
            val uses = mutableListOf<IrGetValue>()
            for (s in scope) s.acceptVoid(object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
                override fun visitGetValue(expression: IrGetValue) {
                    val u = Ownership.root(expression.symbol.owner)
                    if (u == v || types.isMutable(u.type) && u !is IrValueParameter && dependsOn(u, v)) uses += expression
                }
            })
            for (s in scope) for ((at, chain) in changesAt(s)) {
                // A change matters if `v` is used after it, or may be when a loop inside its scope comes round again.
                val inLoop = loops.getValue(at).drop(loops[v]?.size ?: 0)
                if (v !in chain && uses.none { u -> order.getValue(u) > done.getValue(at) && !excluded(at, u) || loops.getValue(u).any { it in inLoop } }) continue
                if (v in chain) {
                    if (!inPlace) reject(v, "${name(v)} changes, but it is only a name for part of ${sources.joinToString { name(it) }}" +
                        (if (v.initializer?.let(::entryOf) != null) "; it would have to be put back under the same key in any case" else ""))
                } else {
                    val r = chain.firstOrNull { it in sources } ?: continue
                    reject(v, "${name(r)} changes while ${name(v)} still refers to part of it")
                }
            }
        }

        private fun loop(xs: IrExpression, x: IrVariable, body: IrContainerExpression) {
            if (!types.isMutable(xs.type)) return
            val sources = roots(xs)
            if (types.isMutable(x.type)) borrow(x, body.statements.drop(1), false)
            val chain = changesIn(body).firstOrNull { c -> c.any { it in sources } } ?: return
            val changed = chain.first { it in sources }
            val source = (xs as? IrCall)?.takeIf { Collections.nameIs(it.symbol.owner, "<get-keys>") }?.arguments?.get(0) ?: strip(xs)
            // An array is read as the loop goes; a loop over a map or set notices that its keys change.
            if (source is IrGetValue && !Ownership.isReassigned(Ownership.root(source.symbol.owner)) && !types.isMutable(x.type) && (types.arrayElement(source.type) != null || rep(source.type).let { it is Rep.MapRep || it is Rep.SetRep })) return
            reject(xs, "${name(changed)} changes in a loop over it")
        }

        private fun strip(e: IrExpression): IrExpression = if (e is IrTypeOperatorCall) strip(e.argument) else if (e is IrCall && Collections.nameIs(e.symbol.owner, "<get-keys>")) strip(e.arguments[0]!!) else e

        private fun call(e: IrCall) {
            val g = e.symbol.owner
            val args = e.arguments.toList()
            val fq = g.fqNameWhenAvailable?.asString()
            if (fq == "kotlin.internal.ir.EQEQ" || fq == "kotlin.internal.ir.EQEQEQ") {
                val t = args[0]!!.type
                val isNull = args.any { it is IrConst && it.value == null }
                if (!isNull && types.isMutable(t) && (fq.endsWith("EQEQEQ") || !types.isCollection(t) || Collections.equality(rep(t)) == null)) {
                    reject(e, "this comparison of collections compares references, or is not modelled yet")
                }
            }
            val owner = g.correspondingPropertySymbol?.owner?.parentClassOrNull
            if (owner != null && g.origin == IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR && program.isUserClass(owner) && !program.isValueClass(owner)) {
                reject(e, "a function that uses collections reads or writes a field of a class with mutable fields")
            }

            // The parts of a collection that an argument is must not change while later arguments are evaluated.
            for ((i, a) in args.withIndex()) {
                if (a == null || a is IrVararg || !types.isMutable(a.type)) continue
                val rest = args.drop(i + 1).filterNotNull().filter { it !is IrFunctionExpression }
                // A variable is read again after them (`currentArray`), and so is the receiver of a change.
                val direct = generateSequence(a) { (it as? IrTypeOperatorCall)?.argument }.last() as? IrGetValue
                val rereads = a is IrGetValue && !Ownership.isReassigned(Ownership.root(a.symbol.owner)) || i == 0 && direct != null && isChange(program, e)
                if (rereads) continue
                val sources = roots(a)
                if (rest.any { r -> changesIn(r).any { c -> c.any { it in sources } } }) reject(a, "this collection changes while the other arguments of ${g.name} are evaluated")
            }

            val effect = effects[g]
            when {
                effect != null -> {
                    if (effect.tier == 2 && g !in passing) reject(e, "${g.name} needs a heap (it changes or returns data in a way that state passing does not cover), and collections are not modelled there")
                    for (j in returned(g)) {
                        val a = args.getOrNull(j) ?: continue
                        val sources = roots(a)
                        if (sources.isEmpty()) continue
                        if (placeRoot(a) == null) reject(a, "${g.name} changes this collection, which is only a name for part of ${sources.joinToString { name(it) }}")
                        args.forEachIndexed { i, b ->
                            if (i != j && b != null && types.isMutable(b.type)) roots(b).firstOrNull { it in sources }?.let { reject(e, "${g.name} changes ${name(it)}, which it also gets as another argument") }
                        }
                    }
                }
                fq in Collections.literals -> args.forEach { a ->
                    if (a is IrVararg) a.elements.forEach { x -> (x as? IrExpression)?.let { own(it, "a new collection gets this one as an element") } }
                }
                isChange(program, e) -> {
                    val receiver = args[0]!!
                    if (roots(receiver).isNotEmpty() && placeRoot(receiver) == null) {
                        reject(e, "${g.name} changes a collection that is only a view or copy of part of ${roots(receiver).joinToString { name(it) }}")
                    }
                    if (shallow && Collections.isIntrinsic(g) || isPutBack(e)) return
                    if (Collections.nameIs(g, "remove", "minusAssign")) return
                    for (a in args.drop(1).filterNotNull()) {
                        if (Collections.nameIs(g, "addAll", "plusAssign") && !(hasMutableElements(receiver.type) && rep(a.type) == types.typeArgument(receiver.type, 0)?.let(::rep))) {
                            if (hasMutableElements(a.type)) roots(a).firstOrNull()?.let { reject(a, "the elements of ${name(it)} would then be in two collections") }
                        } else own(a, "${placeRoot(receiver)?.let(::name) ?: "a collection"} gets this collection as an element")
                    }
                }
            }
        }
    }
}
