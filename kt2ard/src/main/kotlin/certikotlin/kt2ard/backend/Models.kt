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

    /** [effectful] models produce a `KM` computation, the others a plain value. */
    class Model(val effectful: Boolean, val build: (Call) -> AExpr)

    fun signature(f: IrFunction): String =
        "${f.fqNameWhenAvailable}(" + f.parameters.joinToString(",") { it.type.classFqName?.asString() ?: "?" } + ")"

    fun find(f: IrFunction): Model? = table[signature(f)]

    private fun pure(name: String) = Model(false) { c -> AExpr.App(AExpr.id(name), c.args) }
    private fun effect(name: String) = Model(true) { c -> AExpr.App(AExpr.id(name), c.args) }
    private fun effectWithCodec(name: String) =
        Model(true) { c -> AExpr.App(AExpr.id(name), listOf(c.resultRep.codec) + c.args) }

    private const val INT = "kotlin.Int"
    private const val CHAR = "kotlin.Char"

    private val table: Map<String, Model> = buildMap {
        // Int arithmetic: two's complement; / and % throw on zero (AREND_PLAN §2.2 #9).
        put("$INT.plus($INT,$INT)", pure("iadd"))
        put("$INT.minus($INT,$INT)", pure("isub"))
        put("$INT.times($INT,$INT)", pure("imul"))
        put("$INT.div($INT,$INT)", effect("idiv"))
        put("$INT.rem($INT,$INT)", effect("imod"))
        put("$INT.unaryMinus($INT)", pure("ineg"))
        put("$INT.inc($INT)", pure("iinc"))
        put("$INT.dec($INT)", pure("idec"))
        put("kotlin.Boolean.not(kotlin.Boolean)", pure("not"))

        // Char
        put("$CHAR.minus($CHAR,$CHAR)", pure("csub"))
        put("$CHAR.plus($CHAR,$INT)", pure("cplus"))
        put("$CHAR.minus($CHAR,$INT)", pure("cminus"))
        put("$CHAR.<get-code>($CHAR)", pure("ccode"))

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

        // Primitive arrays: (array class, element class, element codec)
        for ((array, element, codec) in listOf(
            Triple("kotlin.IntArray", INT, "cInt"),
            Triple("kotlin.CharArray", CHAR, "cChar"),
            Triple("kotlin.BooleanArray", "kotlin.Boolean", "cBool"),
        )) {
            put("$array.get($array,$INT)", effectWithCodec("arrGet"))
            put("$array.set($array,$INT,$element)", Model(true) { c -> AExpr.App(AExpr.id("arrSet"), listOf(AExpr.id(codec)) + c.args) })
            put("$array.<get-size>($array)", effect("arrSize"))
            put("kotlin.collections.isEmpty($array)", effect("arrIsEmpty"))
            put("kotlin.collections.isNotEmpty($array)", effect("arrIsNotEmpty"))
            put("kotlin.collections.<get-lastIndex>($array)", effect("arrLastIndex"))
        }
        put("kotlin.IntArray.<init>($INT)", Model(true) { c -> AExpr.app("newArray", AExpr.id("kInt"), c.args[0]) })
        put("kotlin.CharArray.<init>($INT)", Model(true) { c -> AExpr.app("newArray", AExpr.id("kChar"), c.args[0]) })
        put("kotlin.BooleanArray.<init>($INT)", Model(true) { c -> AExpr.app("newArray", AExpr.id("kBool"), c.args[0]) })
    }

    /** `intArrayOf(...)`, `charArrayOf(...)`, `booleanArrayOf(...)`: element kind and `Val` constructor. */
    val arrayLiterals: Map<String, Pair<String, String>> = mapOf(
        "kotlin.intArrayOf" to ("kInt" to "vInt"),
        "kotlin.charArrayOf" to ("kChar" to "vChar"),
        "kotlin.booleanArrayOf" to ("kBool" to "vBool"),
    )

    /** Progressions that `for` loops iterate without allocating them. */
    val rangeTo = "$INT.rangeTo($INT,$INT)"
    val until = "kotlin.ranges.until($INT,$INT)"
    val downTo = "kotlin.ranges.downTo($INT,$INT)"
    val indices = setOf("kotlin.IntArray", "kotlin.CharArray", "kotlin.BooleanArray")
        .map { "kotlin.collections.<get-indices>($it)" }.toSet()
}
