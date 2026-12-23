package certikotlin.kt2ard.backend

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrAnonymousInitializer
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueDeclaration
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrComposite
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrVararg
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.parentClassOrNull
import org.jetbrains.kotlin.ir.util.primaryConstructor
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid

/**
 * What a function does to data its caller can see, which decides how it is translated (kt2ard
 * README, "Effect tiers"):
 *
 * - tier 0: it changes nothing, or goes by [statePassing]. It becomes a function of values to a `Result`.
 * - tier 1: it changes only arrays and objects it allocates (or that functions it calls return
 *   freshly). It becomes a function of values to a `Result` whose body runs on a private heap.
 * - tier 2: it may change data its caller can see: [mutatedParams] are the parameters whose arrays
 *   or objects it may change. Its signature also has heap references when it takes or returns an
 *   instance of a class that is not a value class, or may return one of its arguments. It stays a
 *   function of the heap, `KM`.
 *
 * [resultOrigins] says where a returned array or object may come from (for tier 2 only).
 *
 * With [statePassing] ([Ownership]) nothing else refers to the arrays a function changes, so it is of
 * tier 0 although it changes them: it returns the new values of the [mutatedParams] with its result.
 */
class FunctionEffects(
    val tier: Int, val mutatedParams: Set<Int>, val resultOrigins: Set<Origin>, val statePassing: Boolean = false,
) {
    /** The parameters whose new values the translated function returns, in order. */
    val returnedParams: List<Int> get() = if (statePassing) mutatedParams.sorted() else emptyList()
}

/** Where an array or object may come from. */
sealed interface Origin {
    /** The function's parameter number [index] (the receiver of a member function is 0). */
    data class Param(val index: Int) : Origin

    /** Allocated in the function, or returned freshly by a function it calls. */
    data object Fresh : Origin

    /** Anything: read from an object's field, or from a construct the analysis does not follow. */
    data object Unknown : Origin
}

/**
 * Finds the value classes of a program and the effect tier of each of its functions.
 *
 * A value class (SUBSET.md 13.7) is a final class whose fields are all `val`s initialized from
 * primary constructor parameters, with no `init` blocks, and whose fields have value types: `Int`,
 * `Char`, `Boolean`, `String`, value classes, and nullable versions of those. Since nothing can change an
 * instance and nothing can observe its identity (`==` and `===` on value classes are rejected), an
 * instance is translated as an Arend value of a data type.
 *
 * The tiers come from a flow-insensitive analysis of each function body, repeated over the whole
 * program until nothing changes: which arrays and objects of other classes ("heap values") each
 * local may hold ([Origin]s), which of them the function changes (by an element or field write, by
 * storing them in an object, or by passing them to a function that changes that parameter), and
 * whether it needs a heap at all (objects of other classes, or calls to tier 2 functions).
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
object Effects {
    // Value classes

    fun valueClasses(classes: List<IrClass>): Set<IrClass> {
        val candidates = classes.filter(::shapedLikeValue).toMutableSet()
        while (true) {
            val bad = candidates.filter { c -> fields(c).any { !isValueType(it.backingField!!.type, candidates) } }
            if (bad.isEmpty()) return candidates
            candidates -= bad.toSet()
        }
    }

    fun fields(c: IrClass): List<IrProperty> = c.declarations.filterIsInstance<IrProperty>().filter { it.backingField != null }

    /** The primary constructor parameter a value class field is initialized from. */
    fun initializingParameter(p: IrProperty): IrValueParameter? {
        val init = p.backingField?.initializer?.expression as? IrGetValue ?: return null
        return init.symbol.owner as? IrValueParameter
    }

    private fun shapedLikeValue(c: IrClass): Boolean {
        if (c.kind != ClassKind.CLASS || c.isInner || c.modality != Modality.FINAL) return false
        if (c.declarations.any { it is IrAnonymousInitializer }) return false
        if (c.declarations.count { it is IrConstructor } != 1) return false
        val ctor = c.primaryConstructor ?: return false
        return fields(c).all { p ->
            !p.isVar && initializingParameter(p)?.parent == ctor &&
                p.getter?.origin.let { it == null || it == IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR }
        }
    }

    private fun isValueType(t: IrType, valueClasses: Set<IrClass>): Boolean {
        val base = t.makeNotNull()
        return when (base.classFqName?.asString()) {
            "kotlin.Int", "kotlin.Char", "kotlin.Boolean", "kotlin.String" -> true
            else -> (base as? IrSimpleType)?.classOrNull?.owner in valueClasses
        }
    }

    // Tiers

    fun tiers(program: ProgramInfo, functions: List<IrSimpleFunction>): Map<IrFunction, FunctionEffects> {
        var effects: Map<IrFunction, FunctionEffects> = functions.associate { f: IrSimpleFunction -> f to FunctionEffects(0, emptySet(), emptySet()) }
        while (true) {
            val current = effects
            // Each round is joined with the previous one, so the effects only grow and the loop ends.
            val next: Map<IrFunction, FunctionEffects> = functions.associate { f: IrSimpleFunction ->
                f to join(current.getValue(f), FunctionAnalysis(program, f, current).run())
            }
            if (next.all { (f, e) -> same(e, current.getValue(f)) }) return next
            effects = next
        }
    }

    private fun join(a: FunctionEffects, b: FunctionEffects) =
        FunctionEffects(maxOf(a.tier, b.tier), a.mutatedParams + b.mutatedParams, a.resultOrigins + b.resultOrigins)

    private fun same(a: FunctionEffects, b: FunctionEffects) =
        a.tier == b.tier && a.mutatedParams == b.mutatedParams && a.resultOrigins == b.resultOrigins

    private class FunctionAnalysis(
        val program: ProgramInfo,
        val f: IrSimpleFunction,
        val effects: Map<IrFunction, FunctionEffects>,
    ) {
        private val origins = mutableMapOf<IrValueSymbol, Set<Origin>>()
        private val mutated = mutableSetOf<Origin>()
        private val returned = mutableSetOf<Origin>()
        private var usesHeap = false

        fun run(): FunctionEffects {
            if (f in program.usesCollections) return collectionEffects()
            f.parameters.forEachIndexed { i, p -> if (isHeapValue(p.type)) origins[p.symbol] = setOf(Origin.Param(i)) }
            val body = f.body ?: return FunctionEffects(2, emptySet(), setOf(Origin.Unknown))
            // Assignments in loops can come after the uses they reach, so repeat until stable.
            while (true) {
                val before = origins.toMap() to mutated.toSet()
                body.acceptVoid(visitor)
                if (before == (origins.toMap() to mutated.toSet())) break
            }
            val heapParams = f.parameters.indices.filter { isHeapValue(f.parameters[it].type) }
            val mutatedParams = if (Origin.Unknown in mutated) heapParams.toSet()
                else mutated.filterIsInstance<Origin.Param>().map { it.index }.toSet()
            val resultOrigins = if (isHeapValue(f.returnType)) returned.toSet() else emptySet()
            val heapSignature = f.parameters.any { isObject(it.type) } || isObject(f.returnType) ||
                mutatedParams.isNotEmpty() || resultOrigins.any { it != Origin.Fresh }
            val tier = when {
                heapSignature -> 2
                usesHeap || mutated.isNotEmpty() -> 1
                else -> 0
            }
            return FunctionEffects(tier, mutatedParams, resultOrigins)
        }

        /** A function that uses collections changes them only through its variables ([Sharing]). */
        private fun collectionEffects(): FunctionEffects {
            val changed = mutableSetOf<IrValueDeclaration>()
            f.body?.acceptVoid(object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
                override fun visitSetValue(expression: IrSetValue) {
                    changed += expression.symbol.owner
                    visitElement(expression)
                }
                override fun visitCall(expression: IrCall) {
                    changed += Sharing.changes(program, expression) { effects[it]?.mutatedParams.orEmpty() }.flatten()
                    visitElement(expression)
                }
            })
            val mutated = f.parameters.indices.filterTo(mutableSetOf()) { f.parameters[it] in changed }
            return FunctionEffects(if (mutated.isEmpty()) 0 else 2, mutated, if (isHeapValue(f.returnType)) setOf(Origin.Fresh) else emptySet())
        }

        private val visitor = object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)

            override fun visitVariable(declaration: IrVariable) {
                declaration.initializer?.let { assign(declaration, it) }
                declaration.acceptChildrenVoid(this)
            }

            override fun visitSetValue(expression: IrSetValue) {
                assign(expression.symbol.owner, expression.value)
                expression.acceptChildrenVoid(this)
            }

            override fun visitReturn(expression: IrReturn) {
                if (expression.returnTargetSymbol == f.symbol) returned += origin(expression.value)
                expression.acceptChildrenVoid(this)
            }

            override fun visitCall(expression: IrCall) {
                call(expression)
                expression.acceptChildrenVoid(this)
            }

            override fun visitConstructorCall(expression: IrConstructorCall) {
                val owner = expression.symbol.owner.parentClassOrNull
                if (owner != null && program.isUserClass(owner) && !program.isValueClass(owner)) {
                    usesHeap = true
                    // An object holding an array or object may let anyone change it.
                    for (arg in expression.arguments.filterNotNull()) if (isHeapValue(arg.type)) mutated += origin(arg)
                }
                expression.acceptChildrenVoid(this)
            }
        }

        private fun assign(v: IrValueDeclaration, value: IrExpression) {
            if (!isHeapValue(v.type)) return
            origins[v.symbol] = origins[v.symbol].orEmpty() + origin(value)
        }

        private fun call(e: IrCall) {
            val callee = e.symbol.owner
            if (Models.isArraySet(callee)) {
                mutated += origin(e.arguments[0]!!)
                return
            }
            val property = callee.correspondingPropertySymbol?.owner
            val owner = property?.parentClassOrNull
            if (owner != null && program.isUserClass(owner) && callee.origin == IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR) {
                if (!program.isValueClass(owner)) {
                    usesHeap = true
                    if (callee.parameters.size == 2) {
                        mutated += origin(e.arguments[0]!!)
                        val value = e.arguments[1]!!
                        if (isHeapValue(value.type)) mutated += origin(value)
                    }
                }
                return
            }
            val g = effects[callee] ?: return
            if (g.tier == 2) usesHeap = true
            for (j in g.mutatedParams) e.arguments.getOrNull(j)?.let { mutated += origin(it) }
        }

        /** Where the value of [e] may come from, if it is a heap value. */
        fun origin(e: IrExpression): Set<Origin> {
            if (!isHeapValue(e.type)) return emptySet()
            return when (e) {
                is IrGetValue -> origins[e.symbol].orEmpty()
                is IrConst -> emptySet()
                is IrConstructorCall -> setOf(Origin.Fresh)
                is IrTypeOperatorCall -> origin(e.argument)
                is IrWhen -> e.branches.flatMap { origin(it.result) }.toSet()
                is IrBlock, is IrComposite -> (e as IrContainerExpression).statements.lastOrNull()
                    ?.let { if (it is IrExpression) origin(it) else emptySet() }.orEmpty()
                is IrCall -> callOrigin(e)
                else -> setOf(Origin.Unknown)
            }
        }

        private fun callOrigin(e: IrCall): Set<Origin> {
            val callee = e.symbol.owner
            val fq = callee.fqNameWhenAvailable?.asString()
            if (fq in Models.arrayLiterals) return setOf(Origin.Fresh)
            // The rows of an array of arrays belong to it: what changes one changes the other.
            if (Models.isRowRead(callee)) return origin(e.arguments[0]!!)
            if (fq == Models.GRID_LITERAL) {
                val rows = (e.arguments.singleOrNull() as? IrVararg)?.elements.orEmpty()
                return rows.flatMap { if (it is IrExpression) origin(it) else setOf(Origin.Unknown) }.toSet() + Origin.Fresh
            }
            val g = effects[callee] ?: return setOf(Origin.Unknown)
            if (g.tier < 2) return setOf(Origin.Fresh)
            return g.resultOrigins.flatMap { o ->
                when (o) {
                    is Origin.Param -> e.arguments.getOrNull(o.index)?.let(::origin) ?: setOf(Origin.Unknown)
                    else -> setOf(o)
                }
            }.toSet()
        }

        /** An array, or an instance of a user class that is not a value class. */
        private fun isHeapValue(t: IrType): Boolean = program.types.isMutable(t) || isObject(t)

        private fun isObject(t: IrType): Boolean = program.types.userClass(t)?.let { !program.isValueClass(it) } == true
    }
}
