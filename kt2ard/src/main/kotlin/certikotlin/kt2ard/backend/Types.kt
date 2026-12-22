package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.IrTypeProjection
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.util.render
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI

/**
 * The two ways generated code runs (kt2ard README, "Effect tiers"). [HEAP] code is `KM`, a function
 * of the heap: tier 2 functions, which change their caller's data, and the bodies of tier 1
 * functions, which run on a private heap. [PURE] code is `Result`, with no heap: tier 0 functions.
 * The names are those of the combinators kotlin-shared defines for each.
 */
enum class Mode(
    val monad: String,
    val bind: String,
    val pure: String,
    val fail: String,
    val noFuel: String,
    val loop: String,
    val forProgression: String,
    val smartCast: String,
    val notNull: String,
) {
    HEAP("KM", ">>=", "pure", "fail", "noFuel", "loop", "forProgression", "smartCast", "notNull"),
    PURE("Result", ">>=R", "pureR", "failR", "noFuelR", "loopR", "forProgressionR", "smartCastR", "notNullR"),
}

/**
 * How a Kotlin type is represented in generated Arend code (AREND_PLAN §3.4, BACKEND_PLAN §3.1).
 *
 * Primitive and nullable types are Arend values, and so are instances of value classes
 * ([ValueRep]). Arrays are heap references in [Mode.HEAP] code and [ArrRep] values in [Mode.PURE]
 * code and in the signatures of tier 0 and 1 functions. Instances of other user classes are heap
 * references. [codec] converts a value to and from the heap's `Val`; values that cannot be stored
 * in the heap have [NO_CODEC].
 */
sealed class Rep(val type: AExpr, val codec: AExpr, val default: AExpr) {
    data object IntRep : Rep(AExpr.id("Int32"), AExpr.id("cInt"), AExpr.id("0"))
    data object CharRep : Rep(AExpr.id("Char16"), AExpr.id("cChar"), AExpr.id("0"))
    data object BoolRep : Rep(AExpr.id("Bool"), AExpr.id("cBool"), AExpr.id("false"))
    data object UnitRep : Rep(AExpr.Sigma(emptyList()), AExpr.id("cUnit"), AExpr.unit)

    /**
     * `Nothing`, which has no values: kotlin-shared's `Empty`. It only occurs as `Nothing?`, the
     * type of `null` alone, which is `Maybe Empty`.
     */
    data object EmptyRep : Rep(AExpr.id("Empty"), NO_CODEC, NO_DEFAULT)

    /** An object reference. [kind] says what the object is, for choosing models. */
    data class RefRep(val kind: RefKind) : Rep(AExpr.id("Ref"), AExpr.id("cRef"), AExpr.id("0"))

    data class NullableRep(val base: Rep) :
        Rep(AExpr.app("Maybe", base.type), AExpr.app("cNull", base.codec), AExpr.id("nothing"))

    /** A primitive array as a value, `Arr A` of kotlin-shared's Kt.Pure. */
    data class ArrRep(val element: ArrayElement) :
        Rep(AExpr.app("Arr", element.elementRep!!.type), NO_CODEC, AExpr.App(AExpr.id("aOf"), listOf(AExpr.Implicit(element.elementRep.type), element.elementRep.default, AExpr.id("nil"))))

    /** An array of primitive arrays (a *grid*) as a value, `Arr (Arr A)`. Heap code has none ([TypeMapper.gridElement]). */
    data class GridRep(val element: ArrayElement) : Rep(AExpr.app("Arr", ArrRep(element).type), NO_CODEC, NO_DEFAULT)

    /** A `String`, which is a value in both modes: `KString` of kotlin-shared's Kt.Strings. */
    data object StringRep : Rep(AExpr.id("KString"), NO_CODEC, AExpr.id("nil"))

    /** An instance of a value class: the Arend data type of the same name. */
    data class ValueRep(val irClass: IrClass, val name: String) : Rep(AExpr.id(name), NO_CODEC, NO_DEFAULT)

    companion object {
        val NO_CODEC = AExpr.id("noCodec")

        /** The codec of a nullable reference, `cNull cRef`, which every `NullableRep(RefRep(_))` has. */
        val NULLABLE_REF_CODEC: AExpr = AExpr.app("cNull", AExpr.id("cRef"))
        val NO_DEFAULT = AExpr.id("noDefault")

        fun storable(rep: Rep): Boolean = when (rep) {
            is NullableRep -> storable(rep.base)
            is ArrRep, is GridRep, is ValueRep, StringRep, EmptyRep -> false
            else -> true
        }
    }
}

sealed interface RefKind {
    data class Array(val element: ArrayElement) : RefKind
    data class UserClass(val irClass: IrClass) : RefKind
}

/** The array kinds of `kotlin-shared`'s `ArrKind`, which fix the default contents of new arrays. */
enum class ArrayElement(val arendKind: String, val elementRep: Rep?) {
    INT("kInt", Rep.IntRep),
    CHAR("kChar", Rep.CharRep),
    BOOLEAN("kBool", Rep.BoolRep),
    OBJECT("kRef", null),
}

class UnsupportedType(val type: IrType, reason: String = "is not in the subset yet") : Exception("type ${type.render()} $reason")

/**
 * Maps IR types to [Rep]s. User classes are the ones declared in the module being translated;
 * [valueClass] gives the Arend name of those that are value classes.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
class TypeMapper(private val isUserClass: (IrClass) -> Boolean, private val valueClass: (IrClass) -> String?) {
    fun rep(type: IrType, mode: Mode = Mode.HEAP): Rep {
        if (type.isMarkedNullable()) {
            val base = type.makeNotNull()
            if (base.classFqName?.asString() == "kotlin.Nothing") return Rep.NullableRep(Rep.EmptyRep)
            return Rep.NullableRep(rep(base, mode))
        }
        arrayElement(type)?.let { return if (mode == Mode.PURE) Rep.ArrRep(it) else Rep.RefRep(RefKind.Array(it)) }
        gridElement(type)?.let {
            if (mode == Mode.PURE) return Rep.GridRep(it)
            throw UnsupportedType(type, "is supported only in functions that need no heap (kt2ard README, \"State passing\"): each array of " +
                "arrays that changes must have one name, and so must its rows")
        }
        return when (type.classFqName?.asString()) {
            "kotlin.String" -> Rep.StringRep
            "kotlin.Int" -> Rep.IntRep
            "kotlin.Char" -> Rep.CharRep
            "kotlin.Boolean" -> Rep.BoolRep
            "kotlin.Unit" -> Rep.UnitRep
            // An expression of type `Nothing` never produces a value, so nothing needs to hold one.
            "kotlin.Nothing" -> throw UnsupportedType(type)
            else -> {
                val irClass = userClass(type) ?: throw UnsupportedType(type)
                valueClass(irClass)?.let { Rep.ValueRep(irClass, it) } ?: Rep.RefRep(RefKind.UserClass(irClass))
            }
        }
    }

    /** The element kind of a primitive array type (nullable or not). */
    fun arrayElement(type: IrType): ArrayElement? = when (type.makeNotNull().classFqName?.asString()) {
        "kotlin.IntArray" -> ArrayElement.INT
        "kotlin.CharArray" -> ArrayElement.CHAR
        "kotlin.BooleanArray" -> ArrayElement.BOOLEAN
        else -> null
    }

    /** The element kind of the rows of an array of primitive arrays, `Array<IntArray>` and friends (nullable or not). */
    fun gridElement(type: IrType): ArrayElement? {
        val t = type.makeNotNull() as? IrSimpleType ?: return null
        if (t.classFqName?.asString() != "kotlin.Array") return null
        val row = (t.arguments.singleOrNull() as? IrTypeProjection)?.type ?: return null
        return if (row.isMarkedNullable()) null else arrayElement(row)
    }

    /** Whether [type] is a primitive array or an array of them (nullable or not). */
    fun isArray(type: IrType): Boolean = arrayElement(type) != null || gridElement(type) != null

    /** The user class of a type (nullable or not). */
    fun userClass(type: IrType): IrClass? =
        (type.makeNotNull() as? IrSimpleType)?.classOrNull?.owner?.takeIf(isUserClass)

    fun isNothing(type: IrType) = !type.isMarkedNullable() && type.classFqName?.asString() == "kotlin.Nothing"

    fun isNullableNothing(type: IrType) = type.isMarkedNullable() && type.classFqName?.asString() == "kotlin.Nothing"
}
