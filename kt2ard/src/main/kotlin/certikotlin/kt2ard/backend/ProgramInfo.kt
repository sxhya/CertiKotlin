package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.name
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.util.fileOrNull
import org.jetbrains.kotlin.ir.util.isFakeOverride
import org.jetbrains.kotlin.ir.util.parentClassOrNull

/** The position of a property's backing field in its object, and how its value is stored. */
class FieldInfo(val index: Int, val rep: Rep)

/**
 * Facts about the whole Kotlin module that translating any one function needs: which classes are
 * user classes and which of those are value classes, the numbering and field layout of the others,
 * the Arend name of every user function, and the effect tier of each ([Effects]).
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
class ProgramInfo(module: IrModuleFragment) {
    /** The files to translate: all but the specification API (`certikotlin.spec`). */
    val files: List<IrFile> = module.files.filter { it.packageFqName.asString() != Contracts.SPEC_PACKAGE }

    val userClasses: List<IrClass> = files.flatMap { f -> f.declarations.filterIsInstance<IrClass>() }

    /** Value classes (SUBSET.md 13.7), translated as Arend data types rather than heap objects. */
    val valueClasses: Set<IrClass> = Effects.valueClasses(userClasses)

    fun isUserClass(c: IrClass) = c in classIds || c in valueClasses

    fun isValueClass(c: IrClass) = c in valueClasses

    /** Class ids of the classes whose instances live in the heap, from 1 in source order. */
    val classIds: Map<IrClass, Int> = userClasses.filter { it !in valueClasses }.withIndex().associate { (i, c) -> c to i + 1 }

    val types = TypeMapper({ isUserClass(it) }) { c -> if (c in valueClasses) dataName(c) else null }

    /** The Arend data type of a value class, and its constructor. */
    fun dataName(c: IrClass): String = Names.sanitize(c.name.asString())

    fun constructorName(c: IrClass): String = "mk${dataName(c)}"

    /** The fields of a class, in declaration order. */
    fun fields(c: IrClass): List<IrProperty> = Effects.fields(c)

    fun fieldOf(property: IrProperty): FieldInfo? {
        val owner = property.parentClassOrNull ?: return null
        if (owner !in classIds) return null
        val index = fields(owner).indexOf(property).takeIf { it >= 0 } ?: return null
        return FieldInfo(index, types.rep(property.backingField!!.type))
    }

    /** `C.field`, the function that reads a field of a value class, if [property] is one. */
    fun accessorRef(property: IrProperty): AExpr? {
        val owner = property.parentClassOrNull ?: return null
        if (owner !in valueClasses || property.backingField == null) return null
        owner.fileOrNull?.let(referencedFiles::add)
        return AExpr.Id("${dataName(owner)}.${Names.plain(property.name.asString())}")
    }

    /**
     * Functions declared directly in a container (a file or a class), in source order. The members
     * a data class gets from the compiler (`equals`, `copy`, ...) are not translated.
     */
    fun functionsOf(declarations: List<IrDeclaration>): List<IrSimpleFunction> =
        declarations.filterIsInstance<IrSimpleFunction>()
            .filter { !it.isFakeOverride && it.origin != IrDeclarationOrigin.GENERATED_DATA_CLASS_MEMBER }

    /** Arend names of user functions, unique within their container: overloads get `'2`, `'3`, ... */
    private val arendNames: Map<IrFunction, String> = buildMap {
        val containers = files.map { it.declarations } + userClasses.map { it.declarations }
        for (decls in containers) {
            val seen = mutableMapOf<String, Int>()
            for (f in functionsOf(decls)) {
                val base = Names.sanitize(f.name.asString())
                val n = (seen[base] ?: 0) + 1
                seen[base] = n
                put(f, if (n == 1) base else "$base'$n")
            }
        }
    }

    fun arendName(f: IrFunction): String = arendNames.getValue(f)

    /** The effect of every user function. */
    val effects: Map<IrFunction, FunctionEffects> by lazy {
        Effects.tiers(this, arendNames.keys.filterIsInstance<IrSimpleFunction>())
    }

    fun tierOf(f: IrFunction): Int = effects[f]?.tier ?: 2

    /** Files referenced by the file being translated, for its imports. */
    val referencedFiles = mutableSetOf<IrFile>()

    fun functionRef(f: IrSimpleFunction): AExpr? {
        val name = arendNames[f] ?: return null
        f.fileOrNull?.let(referencedFiles::add)
        val owner = f.parentClassOrNull
        return AExpr.Id(if (owner != null) "${Names.sanitize(owner.name.asString())}.$name" else name)
    }

    /** `C.new`, the constructor of a class whose instances live in the heap. */
    fun constructorRef(c: IrConstructor): AExpr? {
        val owner = c.parentClassOrNull ?: return null
        if (owner !in classIds) return null
        c.fileOrNull?.let(referencedFiles::add)
        return AExpr.Id("${Names.sanitize(owner.name.asString())}.new")
    }

    /** The data constructor of a value class, `mkC`. */
    fun valueConstructorRef(c: IrConstructor): AExpr? {
        val owner = c.parentClassOrNull ?: return null
        if (owner !in valueClasses) return null
        c.fileOrNull?.let(referencedFiles::add)
        return AExpr.Id(constructorName(owner))
    }

    fun modulePath(file: IrFile): List<String> =
        file.packageFqName.pathSegments().map { it.asString() } + file.name.removeSuffix(".kt")
}
