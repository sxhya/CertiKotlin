package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable

/**
 * The model table (BACKEND_PLAN §3.6): what each library function the subset may call means in
 * `kotlin-shared`. A call to a function with no entry is a compile error, so this table is also
 * the definition of which library calls are in the subset (SUBSET.md 13.3).
 *
 * Entries are keyed by [signature]: the function's fully qualified name and the classes of all
 * its parameters, receivers included, e.g. `kotlin.Int.plus(kotlin.Int,kotlin.Int)`.
 */
object Models {
    class Call(val args: List<AExpr>, val resultRep: Rep)

    /** [effectful] models produce a computation (`KM` or `Result`, by mode), the others a plain value. */
    class Model(val effectful: Boolean, val build: (Call) -> AExpr)

    fun signature(f: IrFunction): String =
        if (Collections.isIntrinsic(f)) "<${f.name}>" else "${f.fqNameWhenAvailable}(" + f.parameters.joinToString(",") { it.type.classFqName?.asString() ?: "?" } + ")"

    fun find(f: IrFunction, mode: Mode = Mode.HEAP): Model? = signature(f).let { common[it] ?: (if (mode == Mode.PURE) pure else heap)[it] }

    private fun pure(name: String) = Model(false) { c -> AExpr.App(AExpr.id(name), c.args) }
    private fun effect(name: String) = Model(true) { c -> AExpr.App(AExpr.id(name), c.args) }
    private fun effectWithCodec(name: String) =
        Model(true) { c -> AExpr.App(AExpr.id(name), listOf(c.resultRep.codec) + c.args) }

    private const val INT = "kotlin.Int"
    private const val CHAR = "kotlin.Char"

    private const val STRING = "kotlin.String"

    /** The receiver of string extensions. `String` is the only class of the subset that is one. */
    private const val CHARS = "kotlin.CharSequence"

    /** Operations on strings that can throw: plain functions to a `Result`, which heap code lifts. */
    private val stringReads = mapOf(
        "$STRING.get($STRING,$INT)" to "sGet",
        "kotlin.text.substring($STRING,$INT,$INT)" to "sSubstring",
        "kotlin.text.substring($STRING,$INT)" to "sSubstringFrom",
    )

    private val primitiveArrays = listOf(
        Triple("kotlin.IntArray", INT, ArrayElement.INT),
        Triple("kotlin.CharArray", CHAR, ArrayElement.CHAR),
        Triple("kotlin.BooleanArray", "kotlin.Boolean", ArrayElement.BOOLEAN),
    )

    /**
     * Models that are the same in both modes: plain functions of values. None of them can throw or
     * touch a heap, so they are what an array initializer evaluated once may use ([isTotalAndPure]).
     */
    private val common: Map<String, Model> = buildMap {
        // Int arithmetic: two's complement (AREND_PLAN §2.2 #9).
        put("$INT.plus($INT,$INT)", pure("iadd"))
        put("$INT.minus($INT,$INT)", pure("isub"))
        put("$INT.times($INT,$INT)", pure("imul"))
        put("$INT.unaryMinus($INT)", pure("ineg"))
        put("$INT.inc($INT)", pure("iinc"))
        put("$INT.dec($INT)", pure("idec"))
        put("kotlin.Boolean.not(kotlin.Boolean)", pure("not"))

        // Char
        put("$CHAR.minus($CHAR,$CHAR)", pure("csub"))
        put("$CHAR.plus($CHAR,$INT)", pure("cplus"))
        put("$CHAR.minus($CHAR,$INT)", pure("cminus"))
        put("$CHAR.<get-code>($CHAR)", pure("ccode"))
        put("$INT.toString($INT)", pure("sOfInt"))
        put("$CHAR.toString($CHAR)", pure("sOfChar"))

        // Strings (Kt.Strings)
        put("$STRING.<get-length>($STRING)", pure("sLength"))
        put("kotlin.text.isEmpty($CHARS)", pure("sIsEmpty"))
        put("kotlin.text.isNotEmpty($CHARS)", Model(false) { c -> AExpr.app("not", AExpr.app("sIsEmpty", c.args[0])) })
        put("kotlin.text.<get-lastIndex>($CHARS)", pure("sLastIndex"))

        // Comparisons and clamping
        put("kotlin.comparisons.maxOf($INT,$INT)", pure("imax"))
        put("kotlin.comparisons.minOf($INT,$INT)", pure("imin"))
        put("kotlin.comparisons.maxOf($INT,$INT,$INT)", Model(false) { c ->
            AExpr.app("imax", c.args[0], AExpr.app("imax", c.args[1], c.args[2]))
        })
        put("kotlin.comparisons.minOf($INT,$INT,$INT)", Model(false) { c ->
            AExpr.app("imin", c.args[0], AExpr.app("imin", c.args[1], c.args[2]))
        })
        put("kotlin.math.max($INT,$INT)", pure("imax"))
        put("kotlin.math.min($INT,$INT)", pure("imin"))
        put("kotlin.ranges.coerceAtLeast($INT,$INT)", pure("imax"))
        put("kotlin.ranges.coerceAtMost($INT,$INT)", pure("imin"))
    }

    /** [Mode.HEAP]: `/` and `%` throw on zero; arrays are heap objects. */
    private val heap: Map<String, Model> = buildMap {
        for ((s, name) in stringReads) put(s, Model(true) { c -> AExpr.app("liftR", AExpr.App(AExpr.id(name), c.args)) })
        put("$INT.div($INT,$INT)", effect("idiv"))
        put("$INT.rem($INT,$INT)", effect("imod"))
        for ((array, element, kind) in primitiveArrays) {
            val codec = kind.elementRep!!.codec
            put("$array.get($array,$INT)", effectWithCodec("arrGet"))
            put("$array.set($array,$INT,$element)", Model(true) { c -> AExpr.App(AExpr.id("arrSet"), listOf(codec) + c.args) })
            put("$array.<get-size>($array)", effect("arrSize"))
            put("kotlin.collections.isEmpty($array)", effect("arrIsEmpty"))
            put("kotlin.collections.isNotEmpty($array)", effect("arrIsNotEmpty"))
            put("kotlin.collections.<get-lastIndex>($array)", effect("arrLastIndex"))
            put("$array.<init>($INT)", Model(true) { c -> AExpr.app("newArray", AExpr.id(kind.arendKind), c.args[0]) })
        }
        put("kotlin.collections.max(kotlin.IntArray)", effect("arrMax"))
    }

    /** [Mode.PURE]: arrays are `Arr` values (Kt.Pure). A write is not in the table: it changes what a variable stands for. */
    private val pure: Map<String, Model> = buildMap {
        for ((s, name) in stringReads) put(s, effect(name))
        put(ROW, effect("aGet"))
        put(GRID_SIZE, pure("aSize"))
        put("$INT.div($INT,$INT)", effect("idivR"))
        put("$INT.rem($INT,$INT)", effect("imodR"))
        for ((array, _, kind) in primitiveArrays) {
            val rep = kind.elementRep!!
            put("$array.get($array,$INT)", effect("aGet"))
            put("$array.<get-size>($array)", pure("aSize"))
            put("kotlin.collections.isEmpty($array)", pure("aIsEmpty"))
            put("kotlin.collections.isNotEmpty($array)", pure("aIsNotEmpty"))
            put("kotlin.collections.<get-lastIndex>($array)", pure("aLastIndex"))
            put("$array.<init>($INT)", Model(true) { c -> AExpr.App(AExpr.id("aNew"), listOf(AExpr.Implicit(rep.type), rep.default, c.args[0])) })
        }
        put("kotlin.collections.max(kotlin.IntArray)", effect("aMax"))
    }

    /** `a[i] = v` on a primitive array. */
    fun isArraySet(f: IrFunction): Boolean = signature(f) in arraySets

    private val arraySets = primitiveArrays.map { (array, element, _) -> "$array.set($array,$INT,$element)" }.toSet()

    private const val GRID = "kotlin.Array"
    private const val ROW = "$GRID.get($GRID,$INT)"
    private const val GRID_SIZE = "$GRID.<get-size>($GRID)"
    private const val GRID_INDICES = "kotlin.collections.<get-indices>($GRID)"

    /** `g[i]` on an array of arrays. */
    fun isRowRead(f: IrFunction): Boolean = signature(f) == ROW

    /** Whether [f] asks an array of arrays for its size or indices. */
    fun isGridOperation(f: IrFunction): Boolean = signature(f).let { it == GRID_SIZE || it == GRID_INDICES }

    /** `Array(n) { init }`, translated where `init` allocates a row ([FunctionTranslator]). */
    const val GRID_INIT = "$GRID.<init>($INT,kotlin.Function1)"

    /** `arrayOf(...)`, translated where the elements are primitive arrays. */
    const val GRID_LITERAL = "kotlin.arrayOf"

    /** Whether [f] reads, writes or asks about the primitive array that is its first argument, and does not keep it. */
    fun isArrayOperation(f: IrFunction): Boolean = signature(f).let { s ->
        s in arraySets || s in arrayIterators || s in indices || (s in pure && primitiveArrays.any { "(${it.first}" in s })
    }

    /** `a[i]` on a primitive array. */
    fun isArrayRead(f: IrFunction): Boolean = signature(f).let { s -> primitiveArrays.any { s == "${it.first}.get(${it.first},$INT)" } }

    /** Whether a call of [f] is a plain function of values in both modes: total, and without effects. */
    fun isTotalAndPure(f: IrFunction): Boolean = signature(f) in common

    /** `intArrayOf(...)`, `charArrayOf(...)`, `booleanArrayOf(...)`: element kind and `Val` constructor. */
    val arrayLiterals: Map<String, Pair<ArrayElement, String>> = mapOf(
        "kotlin.intArrayOf" to (ArrayElement.INT to "vInt"),
        "kotlin.charArrayOf" to (ArrayElement.CHAR to "vChar"),
        "kotlin.booleanArrayOf" to (ArrayElement.BOOLEAN to "vBool"),
    )

    /**
     * `IntArray(n) { init }`, `CharArray(n) { init }`, `BooleanArray(n) { init }`: the element kind and
     * its `Val` constructor. Translated only when the initializer is total, pure and ignores the index.
     */
    val arrayInits: Map<String, Pair<ArrayElement, String>> =
        primitiveArrays.zip(listOf("vInt", "vChar", "vBool")).associate { (a, con) -> "${a.first}.<init>($INT,kotlin.Function1)" to (a.third to con) }

    /** `for (x in arr)` over a primitive array: the iterator a `for` loop asks the array for, by element kind. */
    val arrayIterators: Map<String, ArrayElement> = primitiveArrays.associate { "${it.first}.iterator(${it.first})" to it.third }

    /** `a..b` over `Char`, which a `for` loop goes through as a list. */
    val charRange = "$CHAR.rangeTo($CHAR,$CHAR)"

    /** `0 until n` in code that [Lowering] writes. */
    const val INTRINSIC_UNTIL = "<until>"

    /** Progressions that `for` loops iterate without allocating them. */
    val rangeTo = "$INT.rangeTo($INT,$INT)"
    val until = "kotlin.ranges.until($INT,$INT)"
    val downTo = "kotlin.ranges.downTo($INT,$INT)"
    val indices = primitiveArrays.map { "kotlin.collections.<get-indices>(${it.first})" }.toSet() + GRID_INDICES
    val stringIndices = "kotlin.text.<get-indices>($CHARS)"
}
