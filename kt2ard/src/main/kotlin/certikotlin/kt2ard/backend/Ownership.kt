package certikotlin.kt2ard.backend

import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrAnonymousInitializer
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueDeclaration
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrVararg
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.parentClassOrNull
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid

/**
 * Finds the functions that change arrays but need no heap for it, and are translated by *state
 * passing*, as Aeneas translates Rust's `&mut` (kt2ard README, "State passing"): an array is a value,
 * a write makes the variable that holds it stand for the changed array, and a function that changes
 * an array parameter returns the array's new value along with its result.
 *
 * That is exact only while no other variable can refer to an array that changes. Rust's borrow checker
 * guarantees it; Kotlin has none, so it is checked here, for each function that changes arrays:
 *
 * - each array it changes is held by one variable: a parameter, or a `val` initialized with a new
 *   array (allocated there, or returned by a function that returns a new one);
 * - it uses such a variable (or a `val` that is just another name for it, [root]) only to read, write or ask about the array, to pass it to a function, or
 *   to return it (a local one): never to assign another variable, or to compare it;
 * - a call that changes an array passes that array for no other parameter;
 * - nobody else can call the function with one array for two parameters: it is private, so all its
 *   calls are checked here, or it has only one array parameter;
 * - a row `g[i]` of an array of arrays that changes gets no name: it is only read, written or asked
 *   about in place, and rows are new arrays where the array of arrays is built;
 * - nothing in it needs the heap otherwise, and no array in it is nullable.
 *
 * A function that calls such a function must satisfy the same, since it has the array as a value too.
 * One that does not keeps its translation on the heap, and so do then the functions it calls: the
 * result is the largest set of functions closed under this.
 *
 * The state a function had reached is lost when it throws. Nothing can see that: `try` is not translated.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
object Ownership {
    /** [effects], with the functions translated by state passing made tier 0 ([FunctionEffects.statePassing]). */
    fun statePassing(program: ProgramInfo, effects: Map<IrFunction, FunctionEffects>): Map<IrFunction, FunctionEffects> {
        val functions = effects.keys.filterIsInstance<IrSimpleFunction>()
        val passing = functions.filter { effects.getValue(it).let { e -> e.tier == 2 && e.mutatedParams.isNotEmpty() || e.tier == 1 && usesGrid(program, it) } }.toMutableSet<IrFunction>()
        val callees = functions.associateWith { calledFunctions(it.body) }
        // Constructors run on the heap, so what property initializers and `init` blocks call stays there.
        for (c in program.userClasses) for (d in c.declarations) {
            if (d is IrProperty) passing -= calledFunctions(d.backingField?.initializer)
            if (d is IrAnonymousInitializer) passing -= calledFunctions(d.body)
        }
        // Collections are values whatever happens: a function that cannot be translated so is an error ([Sharing]).
        val values = functions.filter { it in program.usesCollections }.toSet()
        passing += values
        fun callers() = functions.filter { f -> f !in values && callees.getValue(f).any { it in passing } }
        while (true) {
            val failing = (passing - values + callers()).filterIsInstance<IrSimpleFunction>()
                .filter { !Checker(program, it, effects, passing).check() }
            val before = passing.size
            for (f in failing) {
                passing -= f
                passing -= callees.getValue(f) - values
            }
            if (passing.size == before) break
        }
        for (f in values) try {
            Sharing.check(program, f, effects, passing)
        } catch (e: Unsupported) {
            program.violations[f] = e
        }
        val pure = passing + callers()
        return effects.mapValues { (f, e) -> if (f in pure) FunctionEffects(0, e.mutatedParams, emptySet(), statePassing = true) else e }
    }

    /** Whether [f] works with an array of arrays, which heap code cannot. */
    private fun usesGrid(program: ProgramInfo, f: IrSimpleFunction): Boolean {
        var found = (f.parameters.map { it.type } + f.returnType).any { program.types.gridElement(it) != null }
        f.body?.acceptVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                if (element is IrExpression && program.types.gridElement(element.type) != null) found = true
                element.acceptChildrenVoid(this)
            }
        })
        return found
    }

    fun calledFunctions(code: IrElement?): Set<IrFunction> = buildSet {
        code?.acceptVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
            override fun visitCall(expression: IrCall) {
                add(expression.symbol.owner)
                expression.acceptChildrenVoid(this)
            }
        })
    }

    /**
     * The variable whose array [v] holds under another name: `val b = a`, where `a` too never gets another
     * array, as in the compiler's own `val tmp = a; tmp[i] = tmp[i] + 1` for `a[i] += 1`. Otherwise [v].
     */
    fun root(v: IrValueDeclaration): IrValueDeclaration {
        var x = v
        while (true) {
            if (x !is IrVariable || x.isVar) return x
            val named = (x.initializer as? IrGetValue)?.symbol?.owner ?: return x
            if (isReassigned(named) || named.type != x.type && !Collections.sameKind(named.type, x.type)) return x
            x = named
        }
    }

    /** Whether [v] may get another value: a `var`, or a parameter that stands for one ([Lowering]). */
    fun isReassigned(v: IrValueDeclaration): Boolean = v is IrVariable && v.isVar || v is IrValueParameter && v.isAssignable

    /** The variable that holds the array [e], or the array of arrays that [e] is a row of. */
    fun holder(e: IrExpression?): IrValueDeclaration? = when (e) {
        is IrGetValue -> root(e.symbol.owner)
        is IrCall -> if (Models.isRowRead(e.symbol.owner)) (e.arguments[0] as? IrGetValue)?.symbol?.owner?.let(::root) else null
        else -> null
    }

    /** The variables whose arrays the call [e] itself changes: the array it writes to, or those passed for [changed] parameters. */
    fun changedVariables(e: IrCall, changed: (IrFunction) -> Collection<Int>): List<IrValueDeclaration> {
        if (Models.isArraySet(e.symbol.owner)) return listOfNotNull(holder(e.arguments[0]))
        val positions = changed(e.symbol.owner)
        return positions.mapNotNull { (e.arguments.getOrNull(it) as? IrGetValue)?.symbol?.owner?.let(::root) }
    }

    private class Checker(
        val program: ProgramInfo,
        val f: IrSimpleFunction,
        val effects: Map<IrFunction, FunctionEffects>,
        val passing: Set<IrFunction>,
    ) {
        private val changed = mutableSetOf<IrValueSymbol>()
        private var ok = true

        private fun changedParams(g: IrFunction): Set<Int> = if (g in passing) effects.getValue(g).mutatedParams else emptySet()

        private fun isArray(t: IrType) = program.types.isArray(t)

        private fun isHeapObject(t: IrType) = program.types.userClass(t)?.let { !program.isValueClass(it) } == true

        fun check(): Boolean {
            val own = effects.getValue(f)
            // A function of tier 2 is one that changes its parameters, or it needs the heap for something else.
            if (own.tier == 2 && f !in passing) return false
            if (own.resultOrigins.any { it != Origin.Fresh }) return false
            if ((f.parameters.map { it.type } + f.returnType).any(::isHeapObject)) return false
            val arrays = f.parameters.count { isArray(it.type) }
            if (own.mutatedParams.isNotEmpty() && arrays > 1 && f.visibility != DescriptorVisibilities.PRIVATE) return false
            if (f.parameters.any { isArray(it.type) && it.type.isMarkedNullable() }) return false
            val body = f.body ?: return false
            body.acceptVoid(object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
                override fun visitCall(expression: IrCall) {
                    changed += changedVariables(expression, ::changedParams).map { it.symbol }
                    expression.acceptChildrenVoid(this)
                }
            })
            if (!changed.all { ownsItsArray(it.owner) }) return false
            body.acceptVoid(uses)
            return ok
        }

        /** Whether [v] holds an array that nothing else refers to when [v] gets it. */
        private fun ownsItsArray(v: IrValueDeclaration): Boolean = when (v) {
            is IrValueParameter -> v in f.parameters
            is IrVariable -> !v.isVar && v.initializer?.let(::isNewArray) == true
            else -> false
        }

        /** An expression whose value is an array that it allocates, itself or in the function it calls. */
        private fun isNewArray(e: IrExpression): Boolean = when (e) {
            is IrConstructorCall -> isArray(e.type)
            is IrCall -> {
                val g = e.symbol.owner
                val fq = g.fqNameWhenAvailable?.asString()
                isArray(e.type) && (fq in Models.arrayLiterals ||
                    fq == Models.GRID_LITERAL && (e.arguments.singleOrNull() as? IrVararg)?.elements.orEmpty().all { it is IrExpression && isNewArray(it) } ||
                    effects[g]?.let { (it.tier < 2 || g in passing) && it.resultOrigins.all { o -> o == Origin.Fresh } } == true)
            }
            else -> false
        }

        /** Whether evaluating [e] may change the array that [v] holds. */
        private fun changes(e: IrExpression, v: IrValueDeclaration): Boolean {
            var found = false
            e.acceptVoid(object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
                override fun visitCall(expression: IrCall) {
                    if (v in changedVariables(expression, ::changedParams)) found = true
                    expression.acceptChildrenVoid(this)
                }
            })
            return found
        }

        private val uses = object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                if (element is IrExpression && isArray(element.type) && element.type.isMarkedNullable()) ok = false
                element.acceptChildrenVoid(this)
            }

            // A use of a changed array anywhere the cases below do not allow: it would get a second name.
            override fun visitGetValue(expression: IrGetValue) {
                if (root(expression.symbol.owner).symbol in changed || isHeapObject(expression.type)) ok = false
                visitElement(expression)
            }

            override fun visitVariable(declaration: IrVariable) {
                if (isArray(declaration.type) && declaration.type.isMarkedNullable()) ok = false
                if (isArray(declaration.type) && root(declaration) != declaration) return
                declaration.acceptChildrenVoid(this)
            }

            override fun visitReturn(expression: IrReturn) {
                // A changed array that is returned is local (`resultOrigins`), and its variable ends here.
                if (expression.returnTargetSymbol != f.symbol || expression.value !is IrGetValue) expression.acceptChildrenVoid(this)
            }

            override fun visitConstructorCall(expression: IrConstructorCall) {
                if (isHeapObject(expression.type)) ok = false
                visitElement(expression)
            }

            override fun visitCall(expression: IrCall) {
                val callee = expression.symbol.owner
                val args = expression.arguments
                val userFunction = effects[callee]
                when {
                    userFunction != null -> {
                        if (userFunction.tier == 2 && callee !in passing) ok = false
                        val held = args.map { a -> (a as? IrGetValue)?.takeIf { isArray(it.type) }?.let { root(it.symbol.owner) } }
                        for (j in changedParams(callee)) {
                            val v = held.getOrNull(j)
                            // The array is held by a variable passed only once, or is new and its last state is dropped.
                            if (v == null) { if (args.getOrNull(j)?.let(::isNewArray) != true) ok = false }
                            else if (held.count { it == v } > 1) ok = false
                        }
                        args.forEachIndexed { i, a -> if (held[i] == null) a?.acceptVoid(this) }
                    }
                    // A row of an array that changes has no name of its own: it is only read, written or asked about.
                    Models.isRowRead(callee) -> {
                        if (holder(expression)?.symbol in changed) ok = false
                        visitElement(expression)
                    }
                    Models.isArrayOperation(callee) && (args[0] as? IrCall)?.symbol?.owner?.let(Models::isRowRead) == true && holder(args[0]) != null -> {
                        val grid = holder(args[0])!!
                        val rest = listOf((args[0] as IrCall).arguments[1]) + args.drop(1)
                        if (grid.symbol in changed) {
                            // The row is read before the index in it and the value written are evaluated, and a loop over it reads it all along.
                            if (Models.signature(callee) in Models.arrayIterators || rest.any { it != null && changes(it, grid) }) ok = false
                        } else if (Models.isArraySet(callee)) ok = false
                        rest.forEach { it?.acceptVoid(this) }
                    }
                    Models.isGridOperation(callee) -> if (args[0] !is IrGetValue) visitElement(expression)
                    Models.isArrayOperation(callee) -> {
                        val array = args[0]
                        // A write needs the variable that will stand for the changed array.
                        if (array !is IrGetValue) {
                            if (Models.isArraySet(callee)) ok = false
                            array?.acceptVoid(this)
                        }
                        args.drop(1).forEach { it?.acceptVoid(this) }
                    }
                    else -> {
                        val fq = callee.fqNameWhenAvailable?.asString()
                        // Arrays compare by reference, which values do not have.
                        if (fq == "kotlin.internal.ir.EQEQ" || fq == "kotlin.internal.ir.EQEQEQ") {
                            if (args.any { it != null && isArray(it.type) }) ok = false
                        }
                        val owner = callee.correspondingPropertySymbol?.owner?.parentClassOrNull
                        if (owner != null && callee.origin == IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR &&
                            program.isUserClass(owner) && !program.isValueClass(owner)
                        ) ok = false
                        visitElement(expression)
                    }
                }
            }
        }
    }
}
