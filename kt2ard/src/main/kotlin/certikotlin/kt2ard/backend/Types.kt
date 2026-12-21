package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.util.render
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI

/**
 * How a Kotlin type is represented in generated Arend code (AREND_PLAN §3.4, BACKEND_PLAN §3.1).
 *
 * Primitive and nullable types are Arend values; every object (arrays, instances of user classes,
 * collections) is a heap reference. [codec] converts the value to and from the heap's `Val`.
 */
sealed class Rep(val type: AExpr, val codec: AExpr, val default: AExpr) {
    data object IntRep : Rep(AExpr.id("Int32"), AExpr.id("cInt"), AExpr.id("0"))
    data object CharRep : Rep(AExpr.id("Char16"), AExpr.id("cChar"), AExpr.id("0"))
    data object BoolRep : Rep(AExpr.id("Bool"), AExpr.id("cBool"), AExpr.id("false"))
    data object UnitRep : Rep(AExpr.Sigma(emptyList()), AExpr.id("cUnit"), AExpr.unit)

    /** An object reference. [kind] says what the object is, for choosing models. */
    data class RefRep(val kind: RefKind) : Rep(AExpr.id("Ref"), AExpr.id("cRef"), AExpr.id("0"))

    data class NullableRep(val base: Rep) :
        Rep(AExpr.app("Maybe", base.type), AExpr.app("cNull", base.codec), AExpr.id("nothing"))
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

class UnsupportedType(val type: IrType) : Exception("type ${type.render()} is not in the subset yet")

/** Maps IR types to [Rep]s. User classes are the ones declared in the module being translated. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
class TypeMapper(private val isUserClass: (IrClass) -> Boolean) {
    fun rep(type: IrType): Rep {
        if (type.isMarkedNullable()) {
            val base = type.makeNotNull()
            if (base.classFqName?.asString() == "kotlin.Nothing") return Rep.NullableRep(Rep.UnitRep)
            return Rep.NullableRep(rep(base))
        }
        return when (type.classFqName?.asString()) {
            "kotlin.Int" -> Rep.IntRep
            "kotlin.Char" -> Rep.CharRep
            "kotlin.Boolean" -> Rep.BoolRep
            "kotlin.Unit" -> Rep.UnitRep
            "kotlin.Nothing" -> Rep.UnitRep
            "kotlin.IntArray" -> Rep.RefRep(RefKind.Array(ArrayElement.INT))
            "kotlin.CharArray" -> Rep.RefRep(RefKind.Array(ArrayElement.CHAR))
            "kotlin.BooleanArray" -> Rep.RefRep(RefKind.Array(ArrayElement.BOOLEAN))
            else -> {
                val irClass = (type as? IrSimpleType)?.classOrNull?.owner
                if (irClass != null && isUserClass(irClass)) Rep.RefRep(RefKind.UserClass(irClass))
                else throw UnsupportedType(type)
            }
        }
    }

    fun isNothing(type: IrType) = !type.isMarkedNullable() && type.classFqName?.asString() == "kotlin.Nothing"
}
