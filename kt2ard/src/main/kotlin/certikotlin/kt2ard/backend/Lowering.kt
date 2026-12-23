package certikotlin.kt2ard.backend

import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.builders.declarations.buildValueParameter
import org.jetbrains.kotlin.ir.builders.declarations.buildVariable
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationContainer
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOriginImpl
import org.jetbrains.kotlin.ir.declarations.IrDeclarationParent
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueDeclaration
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrBody
import org.jetbrains.kotlin.ir.expressions.IrBreak
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConstKind
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrStatementOriginImpl
import org.jetbrains.kotlin.ir.expressions.IrWhileLoop
import org.jetbrains.kotlin.ir.expressions.impl.IrBlockImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrBranchImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrBreakImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrCallImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrConstImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrGetValueImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrReturnImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrReturnableBlockImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrSetValueImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrWhenImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrWhileLoopImpl
import org.jetbrains.kotlin.ir.expressions.impl.fromSymbolOwner
import org.jetbrains.kotlin.ir.symbols.IrReturnTargetSymbol
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.symbols.impl.IrReturnableBlockSymbolImpl
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.makeNullable
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid
import org.jetbrains.kotlin.name.Name

/**
 * Rewrites a program so that its functions have no lambdas and no local functions, before anything
 * else looks at it:
 *
 * - A call of a standard function with a lambda is replaced with what that function does:
 *   `xs.filter { p(it) }` becomes `{ val acc = <newList>(); for (it in xs) { if (p(it)) <add>(acc, it) }; acc }`.
 *   Kotlin inlines these functions too, so a `return` in the lambda leaves the function around it.
 *   A call this does not know stays, and is reported when it is translated.
 * - A local function becomes a private function next to the one it is in. The variables it captures
 *   become its last parameters; a call passes their values. A changed list or array among them is
 *   then like any changed parameter (state passing), and so is a variable that the function assigns:
 *   it returns the new value ([Sharing]).
 *
 * The new code calls functions that exist only here, [INTRINSIC], such as `<add>`: their models are in
 * [Collections] under their names.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
class Lowering(private val module: IrModuleFragment, private val builtIns: IrBuiltIns) {

    fun run() {
        for (file in module.files) lower(file)
    }

    private fun lower(container: IrDeclarationContainer) {
        for (d in container.declarations.toList()) when (d) {
            is IrClass -> lower(d)
            is IrSimpleFunction -> d.body?.let { body ->
                body.transformChildrenVoid(Inliner(d))
                liftLocalFunctions(d, body, container)
            }
        }
    }

    // Lambdas

    private inner class Inliner(private val function: IrFunction) : IrElementTransformerVoid() {
        override fun visitCall(expression: IrCall): IrExpression {
            expression.transformChildrenVoid(this)
            return with(Builder(expression, function)) { inline(expression) } ?: expression
        }

        /** `for ((a, b) in xs)`: the pair is the loop's variable. */
        override fun visitWhileLoop(loop: IrWhileLoop): IrExpression {
            loop.transformChildrenVoid(this)
            val first = (loop.body as? IrContainerExpression)?.statements?.firstOrNull()
            if (loop.origin == IrStatementOrigin.FOR_LOOP_INNER_WHILE && first is IrVariable) first.origin = IrDeclarationOrigin.FOR_LOOP_VARIABLE
            return loop
        }

        override fun visitConstructorCall(expression: IrConstructorCall): IrExpression {
            expression.transformChildrenVoid(this)
            return with(Builder(expression, function)) { inlineArray(expression) } ?: expression
        }
    }

    /** Builds code at the position of [at] in [parent]. */
    private inner class Builder(at: IrElement, private val parent: IrDeclarationParent) {
        private val start = at.startOffset
        private val end = at.endOffset
        private val unit = builtIns.unitType
        private val boolean = builtIns.booleanType
        private val int = builtIns.intType

        fun inline(e: IrCall): IrExpression? {
            val callee = e.symbol.owner
            val fq = callee.fqNameWhenAvailable?.asString() ?: return null
            val lambda = (e.arguments.lastOrNull() as? IrFunctionExpression)?.function ?: return null
            if (e.arguments.any { it == null }) return null
            val args = e.arguments.map { it!! }
            val first = args[0]
            return when (fq) {
                "kotlin.let", "kotlin.run", "kotlin.with" -> if (args.size == 2) block(e.type, body(lambda, first)) else block(e.type, body(lambda))
                "kotlin.also", "kotlin.apply" -> {
                    val it = variable(lambda.parameters[0].name.asString(), first.type, first)
                    block(e.type, listOf(it) + body(lambda, get(it)) + get(it))
                }
                "kotlin.repeat" -> loop(intrinsic("until", int, int0(), first), lambda.parameters[0].name.asString(), int) { i -> body(lambda, get(i)) }
                "kotlin.collections.MutableList", "kotlin.collections.List" -> filledList(e.type, first, lambda)
                "kotlin.collections.getOrPut" -> getOrPut(e, args[0], args[1], lambda)
                else -> if (fq.startsWith("kotlin.collections.") || fq.startsWith("kotlin.text.")) overElements(e, fq.substringAfterLast('.'), args, lambda) else null
            }
        }

        /** `Array(n) { init }`, except of primitive arrays, which [FunctionTranslator] translates itself. */
        fun inlineArray(e: IrConstructorCall): IrExpression? {
            if (e.type.classFqName?.asString() != "kotlin.Array" || e.arguments.size != 2) return null
            val size = e.arguments[0] ?: return null
            val lambda = (e.arguments[1] as? IrFunctionExpression)?.function ?: return null
            if (lambda.returnType.classFqName?.asString() in Collections.primitiveArrays) return null
            val n = variable("n", int, intrinsic("arraySize", int, size))
            return block(e.type, listOf(n, intrinsic("listToArray", e.type, filledList(builtIns.mutableListClass.typeWith(lambda.returnType), get(n), lambda))))
        }

        /** `List(n) { init }`: `n` elements, `init` evaluated for each in order. */
        private fun filledList(type: IrType, size: IrExpression, lambda: IrSimpleFunction): IrExpression {
            val n = variable("n", int, size)
            val acc = variable("list", type, intrinsic("newListOf", type, get(n)))
            val fill = loop(intrinsic("until", int, int0(), get(n)), lambda.parameters[0].name.asString(), int) { i -> add(acc, body(lambda, get(i)), lambda.returnType) }
            return block(type, listOf(n, acc, fill, get(acc)))
        }

        /**
         * `m.getOrPut(k) { d }`: `m[k] = d` if there is no `k`, and then `m[k]!!`,
         * which is a place in the map, so that `m.getOrPut(k) { mutableListOf() }.add(x)` changes the map.
         */
        private fun getOrPut(e: IrCall, map: IrExpression, key: IrExpression, lambda: IrSimpleFunction): IrExpression {
            // A map that is itself part of a collection gets a name, which stands for that place.
            val named = if (map is IrGetValue) null else variable("map", map.type, map)
            fun m() = if (named != null) get(named) else IrGetValueImpl(start, end, map.type, (map as IrGetValue).symbol)
            val k = variable("key", key.type, key)
            val absent = intrinsic("isAbsent", boolean, m(), get(k))
            val put = intrinsic("put", unit, m(), get(k), block(lambda.returnType, body(lambda)))
            return block(e.type, listOfNotNull(named, k, whenThen(absent, put), intrinsic("getExisting", e.type, m(), get(k))))
        }

        private fun overElements(e: IrCall, name: String, args: List<IrExpression>, lambda: IrSimpleFunction): IrExpression? {
            val xs = args[0]
            if (args.size != 2 && !(name == "fold" && args.size == 3)) return null
            val indexed = name.endsWith("Indexed")
            val param = lambda.parameters.getOrNull(if (indexed || name == "fold") 1 else 0) ?: return null
            val isMap = xs.type.classFqName?.asString() in Collections.maps
            val isString = xs.type.classFqName?.asString().let { it == "kotlin.String" || it == "kotlin.CharSequence" }
            fun each(use: (IrExpression) -> List<IrStatement>) = loop(xs, param.name.asString(), param.type) { x -> use(get(x)) }
            fun value(x: IrExpression) = block(lambda.returnType, body(lambda, x))
            fun not(b: IrExpression) = intrinsic("not", boolean, b)
            // `{ var r = init; for (x in xs) { if (c) { r = ..; break } }; r }`
            fun search(type: IrType, init: IrExpression, found: (IrVariable) -> IrExpression, condition: (IrExpression) -> IrExpression): IrExpression {
                val r = variable("found", type, init, isVar = true)
                val l = loop(xs, param.name.asString(), param.type) { x -> listOf(whenThen(condition(get(x)), block(unit, listOf(set(r, found(x)), jump())))) }
                return block(type, listOf(r, l, get(r)))
            }
            return when (name) {
                "forEach" -> each { x -> body(lambda, x) }
                "forEachIndexed" -> {
                    val i = variable("index", int, int0(), isVar = true)
                    block(unit, listOf(i, each { x ->
                        val now = variable(lambda.parameters[0].name.asString(), int, get(i))
                        listOf(now, set(i, intrinsic("inc", int, get(i)))) + body(lambda, get(now), x)
                    }))
                }
                "map", "mapIndexed" -> {
                    val acc = newList(e.type)
                    val i = if (indexed) variable("index", int, int0(), isVar = true) else null
                    val l = each { x ->
                        if (i == null) add(acc, body(lambda, x), lambda.returnType)
                        else {
                            val now = variable(lambda.parameters[0].name.asString(), int, get(i))
                            listOf(now, set(i, intrinsic("inc", int, get(i)))) + add(acc, body(lambda, get(now), x), lambda.returnType)
                        }
                    }
                    block(e.type, listOfNotNull(acc, i, l, get(acc)))
                }
                "filter", "filterNot" -> {
                    if (isString) return null
                    val acc = if (isMap) variable("map", e.type, intrinsic("newMap", e.type)) else newList(e.type)
                    // The elements stay those of `xs`: a shallow copy.
                    block(e.type, listOf(acc, loop(xs, param.name.asString(), param.type) { x ->
                        val keep = value(get(x)).let { if (name == "filterNot") not(it) else it }
                        listOf(whenThen(keep, if (isMap) intrinsic("putPair", unit, get(acc), get(x)) else intrinsic("add", unit, get(acc), get(x))))
                    }, get(acc)), SHALLOW_COPY)
                }
                "all" -> search(boolean, bool(true), { bool(false) }) { not(value(it)) }
                "any" -> search(boolean, bool(false), { bool(true) }) { value(it) }
                "none" -> search(boolean, bool(true), { bool(false) }) { value(it) }
                "find", "firstOrNull" -> if (isMap) null else search(e.type.makeNullable(), nullConst(e.type), { get(it) }) { value(it) }
                "count" -> {
                    val n = variable("count", int, int0(), isVar = true)
                    block(int, listOf(n, each { x -> listOf(whenThen(value(x), set(n, intrinsic("inc", int, get(n))))) }, get(n)))
                }
                "sumOf" -> {
                    if (e.type.classFqName?.asString() != "kotlin.Int") return null
                    val n = variable("sum", int, int0(), isVar = true)
                    block(int, listOf(n, each { x -> listOf(set(n, intrinsic("plus", int, get(n), value(x)))) }, get(n)))
                }
                "fold" -> {
                    val acc = variable(lambda.parameters[0].name.asString(), e.type, args[1], isVar = true)
                    block(e.type, listOf(acc, each { x -> listOf(set(acc, block(lambda.returnType, body(lambda, get(acc), x)))) }, get(acc)))
                }
                else -> null
            }
        }

        // The body of a lambda

        /** The statements of [lambda] with its parameters bound to [args]; the last one is its value. */
        fun body(lambda: IrSimpleFunction, vararg args: IrExpression): List<IrStatement> {
            val bound = lambda.parameters.zip(args)
            val replaced = mutableMapOf<IrValueSymbol, IrValueDeclaration>()
            val variables = mutableListOf<IrVariable>()
            for ((p, a) in bound) {
                // A `val` or parameter is the argument already.
                val named = (a as? IrGetValue)?.symbol?.owner?.takeIf { it !is IrVariable || !it.isVar }
                replaced[p.symbol] = named ?: variable(p.name.asString(), p.type, a).also(variables::add)
            }
            val body = lambda.body as IrBlockBody
            val statements = body.statements
            var returns = 0
            body.acceptVoid(object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
                override fun visitReturn(expression: IrReturn) {
                    if (expression.returnTargetSymbol == lambda.symbol) returns++
                    expression.acceptChildrenVoid(this)
                }
            })
            val last = statements.lastOrNull() as? IrReturn
            val plain = returns == 0 || returns == 1 && last?.returnTargetSymbol == lambda.symbol
            val target = IrReturnableBlockSymbolImpl()
            body.transformChildrenVoid(object : IrElementTransformerVoid() {
                override fun visitGetValue(expression: IrGetValue): IrExpression =
                    replaced[expression.symbol]?.let { IrGetValueImpl(expression.startOffset, expression.endOffset, expression.type, it.symbol) } ?: expression

                override fun visitReturn(expression: IrReturn): IrExpression {
                    expression.transformChildrenVoid(this)
                    if (plain || expression.returnTargetSymbol != lambda.symbol) return expression
                    return IrReturnImpl(expression.startOffset, expression.endOffset, expression.type, target, expression.value)
                }
            })
            if (plain) return variables + (if (returns == 0) statements.toList() else statements.dropLast(1) + (statements.last() as IrReturn).value)
            val block = IrReturnableBlockImpl(start, end, lambda.returnType, target)
            block.statements += statements
            return variables + block
        }

        // Code

        private fun variable(name: String, type: IrType, init: IrExpression, isVar: Boolean = false): IrVariable =
            buildVariable(parent, start, end, IrDeclarationOrigin.DEFINED, Name.identifier(Names.plain(name)), type, isVar = isVar).also { it.initializer = init }

        private fun newList(type: IrType) = variable("list", type, intrinsic("newList", type))

        /** [statements], whose value is added to [acc]. */
        private fun add(acc: IrVariable, statements: List<IrStatement>, type: IrType): List<IrStatement> =
            statements.dropLast(1) + intrinsic("add", unit, get(acc), statements.last() as? IrExpression ?: block(type, statements))

        fun block(type: IrType, statements: List<IrStatement>, origin: IrStatementOrigin? = null): IrExpression =
            (statements.singleOrNull() as? IrExpression)?.takeIf { origin == null } ?: IrBlockImpl(start, end, type, origin).also { it.statements += statements }

        private fun get(v: IrValueDeclaration) = IrGetValueImpl(start, end, v.type, v.symbol)
        private fun set(v: IrVariable, value: IrExpression) = IrSetValueImpl(start, end, unit, v.symbol, value, null)
        private fun int0() = IrConstImpl(start, end, int, IrConstKind.Int, 0)
        private fun bool(b: Boolean) = IrConstImpl(start, end, boolean, IrConstKind.Boolean, b)
        private fun nullConst(type: IrType) = IrConstImpl(start, end, type.makeNullable(), IrConstKind.Null, null)

        private fun whenThen(condition: IrExpression, then: IrExpression) =
            IrWhenImpl(start, end, unit, IrStatementOrigin.IF).also { it.branches += IrBranchImpl(start, end, condition, then) }

        private var innermost: IrWhileLoopImpl? = null

        /** `break` out of the [loop] being built. */
        private fun jump(): IrBreak = IrBreakImpl(start, end, builtIns.nothingType, innermost!!)

        /** `for (x in xs) { body(x) }`, in the shape the compiler gives a `for` loop. */
        private fun loop(xs: IrExpression, name: String, type: IrType, body: (IrVariable) -> List<IrStatement>): IrExpression {
            val iterator = variable("iterator", unit, intrinsic("iterator", unit, xs))
            val x = buildVariable(parent, start, end, IrDeclarationOrigin.FOR_LOOP_VARIABLE, Name.identifier(Names.plain(name)), type).also { it.initializer = intrinsic("next", type) }
            val loop = IrWhileLoopImpl(start, end, unit, IrStatementOrigin.FOR_LOOP_INNER_WHILE)
            innermost = loop
            loop.condition = bool(true)
            loop.body = IrBlockImpl(start, end, unit, IrStatementOrigin.FOR_LOOP_INNER_WHILE).also { it.statements += listOf<IrStatement>(x) + body(x) }
            return IrBlockImpl(start, end, unit, IrStatementOrigin.FOR_LOOP).also { it.statements += listOf(iterator, loop) }
        }

        private fun intrinsic(name: String, type: IrType, vararg args: IrExpression): IrCall {
            val f = builtIns.irFactory.buildFun {
                this.name = Name.identifier(name)
                returnType = type
                origin = INTRINSIC
            }
            f.parent = parent
            f.parameters = args.mapIndexed { i, a -> buildValueParameter(f) { this.name = Name.identifier("p$i"); this.type = a.type; kind = IrParameterKind.Regular } }
            return IrCallImpl.fromSymbolOwner(start, end, type, f.symbol).also { call -> args.forEachIndexed { i, a -> call.arguments[i] = a } }
        }
    }

    // Local functions

    private fun liftLocalFunctions(function: IrSimpleFunction, body: IrBody, container: IrDeclarationContainer) {
        val local = mutableListOf<IrSimpleFunction>()
        body.acceptVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
            override fun visitSimpleFunction(declaration: IrSimpleFunction) {
                if (declaration.origin == IrDeclarationOrigin.LOCAL_FUNCTION) local += declaration
                declaration.acceptChildrenVoid(this)
            }
        })
        if (local.isEmpty()) return
        val captured = captures(local)
        val assigned = assignedIn(local)
        val extra = local.associateWith { f ->
            captured.getValue(f).associateWith { v ->
                buildValueParameter(f) { name = if (v.name.isSpecial) Name.identifier("self") else v.name; type = v.type; kind = IrParameterKind.Regular; isAssignable = v in assigned }
            }
        }
        // Calls pass the captured variables, in a local function those that it got itself.
        for (f in local + function) {
            val mine = extra[f].orEmpty()
            f.body?.transformChildrenVoid(object : IrElementTransformerVoid() {
                override fun visitSimpleFunction(declaration: IrSimpleFunction): IrStatement = if (declaration in extra) declaration else super.visitSimpleFunction(declaration)

                override fun visitGetValue(expression: IrGetValue): IrExpression =
                    mine[expression.symbol.owner]?.let { IrGetValueImpl(expression.startOffset, expression.endOffset, expression.type, it.symbol) } ?: expression

                override fun visitSetValue(expression: IrSetValue): IrExpression {
                    expression.transformChildrenVoid(this)
                    return mine[expression.symbol.owner]?.let { IrSetValueImpl(expression.startOffset, expression.endOffset, expression.type, it.symbol, expression.value, expression.origin) } ?: expression
                }

                override fun visitCall(expression: IrCall): IrExpression {
                    expression.transformChildrenVoid(this)
                    val callee = expression.symbol.owner
                    val added = extra[callee] ?: return expression
                    // After the other arguments, whose evaluation may assign them.
                    val args = expression.arguments + added.keys.map { v -> IrGetValueImpl(expression.startOffset, expression.endOffset, v.type, (mine[v] ?: v).symbol) }
                    // The call's shape is that of the function with its new parameters, set below.
                    return Pending(expression, args).also(pending::add).call
                }
            })
        }
        for (f in local) {
            f.parameters = f.parameters + extra.getValue(f).values
            f.visibility = DescriptorVisibilities.PRIVATE
            f.parent = container
        }
        for (p in pending) p.complete()
        pending.clear()
        for (b in local.mapNotNull { it.body } + body) {
            (b as? IrBlockBody)?.statements?.removeAll { it in local }
            b.transformChildrenVoid(RemoveFunctions(local.toSet()))
        }
        container.declarations.addAll(container.declarations.indexOf(function) + 1, local)
    }

    private val pending = mutableListOf<Pending>()

    /** A call of a local function, whose arguments are set once the function has its new parameters. */
    private class Pending(val call: IrCall, private val args: List<IrExpression?>) {
        fun complete() {
            call.arguments.clear()
            call.arguments += args
        }
    }

    private class RemoveFunctions(private val local: Set<IrSimpleFunction>) : IrElementTransformerVoid() {
        override fun visitContainerExpression(expression: IrContainerExpression): IrExpression {
            expression.statements.removeAll { it in local }
            return super.visitContainerExpression(expression)
        }
    }

    /** The variables from outside that each function uses, itself or through the local functions it calls. */
    private fun captures(local: List<IrSimpleFunction>): Map<IrSimpleFunction, Set<IrValueDeclaration>> {
        val used = local.associateWith { linkedSetOf<IrValueDeclaration>() }
        val declared = local.associateWith { mutableSetOf<IrValueDeclaration>() }
        val calls = local.associateWith { mutableSetOf<IrSimpleFunction>() }
        for (f in local) {
            declared.getValue(f) += f.parameters
            f.body?.acceptVoid(object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
                override fun visitSimpleFunction(declaration: IrSimpleFunction) {
                    // A function inside it is one of `local`; what it uses of this one's variables it captures.
                    if (declaration !in used) declaration.acceptChildrenVoid(this)
                }
                override fun visitVariable(declaration: IrVariable) {
                    declared.getValue(f) += declaration
                    declaration.acceptChildrenVoid(this)
                }
                override fun visitGetValue(expression: IrGetValue) { used.getValue(f) += expression.symbol.owner }
                override fun visitSetValue(expression: IrSetValue) {
                    used.getValue(f) += expression.symbol.owner
                    expression.acceptChildrenVoid(this)
                }
                override fun visitCall(expression: IrCall) {
                    expression.symbol.owner.takeIf { it in used }?.let { calls.getValue(f) += it }
                    expression.acceptChildrenVoid(this)
                }
            })
        }
        while (true) {
            var grown = false
            for (f in local) for (g in calls.getValue(f)) {
                val more = used.getValue(g).filter { it !in declared.getValue(g) && it !in declared.getValue(f) }
                if (used.getValue(f).addAll(more)) grown = true
            }
            if (!grown) break
        }
        return local.associateWith { f -> used.getValue(f).filterTo(linkedSetOf()) { it !in declared.getValue(f) } }
    }

    private fun assignedIn(local: List<IrSimpleFunction>): Set<IrValueDeclaration> = buildSet {
        for (f in local) f.body?.acceptVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
            override fun visitSetValue(expression: IrSetValue) {
                add(expression.symbol.owner)
                expression.acceptChildrenVoid(this)
            }
        })
    }

    companion object {
        /** Functions that only [Lowering] calls. */
        val INTRINSIC: IrDeclarationOrigin = IrDeclarationOriginImpl("KT2ARD_INTRINSIC", true)

        /** A block that builds a new collection from elements of another one. */
        val SHALLOW_COPY: IrStatementOrigin = IrStatementOriginImpl("KT2ARD_SHALLOW_COPY")
    }
}
