package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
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
 * user classes, their numbering and field layout, and the Arend name of every user function.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
class ProgramInfo(module: IrModuleFragment) {
    /** The files to translate: all but the specification API (`certikotlin.spec`). */
    val files: List<IrFile> = module.files.filter { it.packageFqName.asString() != Contracts.SPEC_PACKAGE }

    val userClasses: List<IrClass> = files.flatMap { f -> f.declarations.filterIsInstance<IrClass>() }

    /** Class ids start at 1 and follow source order; objects record theirs. */
    val classIds: Map<IrClass, Int> = userClasses.withIndex().associate { (i, c) -> c to i + 1 }

    val types = TypeMapper { it in classIds }

    fun fields(c: IrClass): List<IrProperty> =
        c.declarations.filterIsInstance<IrProperty>().filter { it.backingField != null }

    fun fieldOf(property: IrProperty): FieldInfo? {
        val owner = property.parentClassOrNull ?: return null
        if (owner !in classIds) return null
        val index = fields(owner).indexOf(property).takeIf { it >= 0 } ?: return null
        return FieldInfo(index, types.rep(property.backingField!!.type))
    }

    /** Functions declared directly in a container (a file or a class), in source order. */
    fun functionsOf(declarations: List<IrDeclaration>): List<IrSimpleFunction> =
        declarations.filterIsInstance<IrSimpleFunction>().filter { !it.isFakeOverride }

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

    /** Files referenced by the file being translated, for its imports. */
    val referencedFiles = mutableSetOf<IrFile>()

    fun functionRef(f: IrSimpleFunction): AExpr? {
        val name = arendNames[f] ?: return null
        f.fileOrNull?.let(referencedFiles::add)
        val owner = f.parentClassOrNull
        return AExpr.Id(if (owner != null) "${Names.sanitize(owner.name.asString())}.$name" else name)
    }

    fun constructorRef(c: IrConstructor): AExpr? {
        val owner = c.parentClassOrNull ?: return null
        if (owner !in classIds) return null
        c.fileOrNull?.let(referencedFiles::add)
        return AExpr.Id("${Names.sanitize(owner.name.asString())}.new")
    }

    fun modulePath(file: IrFile): List<String> =
        file.packageFqName.pathSegments().map { it.asString() } + file.name.removeSuffix(".kt")
}
