package certikotlin.kt2ard.backend

import certikotlin.kt2ard.backend.arend.AExpr
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueDeclaration
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrMemberAccessExpression
import org.jetbrains.kotlin.ir.declarations.name
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.util.fileOrNull
import org.jetbrains.kotlin.ir.util.isFakeOverride
import org.jetbrains.kotlin.ir.util.parentClassOrNull
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid

/** The position of a property's backing field in its object, and how its value is stored. */
class FieldInfo(val index: Int, val rep: Rep)

/**
 * Facts about the whole Kotlin module that translating any one function needs: which classes are
 * user classes and which of those are value classes, the numbering and field layout of the others,
 * the Arend name of every user function, and the effect tier of each ([Effects]).
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
class ProgramInfo(module: IrModuleFragment) {
    /** The files to translate. */
    val files: List<IrFile> = module.files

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

    /** The functions that use lists, sets, maps or other things that only code without a heap has ([Sharing]). */
    val usesCollections: Set<IrFunction> by lazy { arendNames.keys.filterTo(mutableSetOf()) { Sharing.needsValues(this, it) } }

    /** The variables that hold a part of a map which is put back after it has changed. */
    val detached: Set<IrVariable> by lazy { arendNames.keys.flatMapTo(mutableSetOf()) { Sharing.detached(types, it) } }

    /** Why functions that use collections cannot be translated. */
    val violations = mutableMapOf<IrFunction, Unsupported>()

    /** The effect of every user function. */
    val effects: Map<IrFunction, FunctionEffects> by lazy {
        Ownership.statePassing(this, Effects.tiers(this, arendNames.keys.filterIsInstance<IrSimpleFunction>()))
    }

    /** The user functions that may call themselves, directly or through others. */
    val recursive: Set<IrFunction> by lazy {
        val callees = effects.keys.associateWith { f -> Ownership.calledFunctions(f.body).filter { it in effects } }
        callees.keys.filterTo(mutableSetOf()) { f ->
            val seen = mutableSetOf<IrFunction>()
            val todo = ArrayDeque(callees.getValue(f))
            while (todo.isNotEmpty()) todo.removeFirst().let { if (seen.add(it)) todo += callees.getValue(it) }
            f in seen
        }
    }

    /** The parameters of [f] whose new values its translation returns with its result (state passing). */
    fun returnedParams(f: IrFunction): List<Int> = effects[f]?.returnedParams.orEmpty()

    fun tierOf(f: IrFunction): Int = effects[f]?.tier ?: 2

    /**
     * The names the program's own definitions take in a generated module's scope: top-level
     * functions (of every file, since a file imports the others it uses), the modules and data
     * types of classes, and the constructors of value classes. Locals must not shadow them.
     */
    val globalNames: Set<String> = buildSet {
        for (f in files) for (fn in functionsOf(f.declarations)) add(arendName(fn))
        for (c in userClasses) {
            add(Names.sanitize(c.name.asString()))
            if (c in valueClasses) add(constructorName(c))
        }
    }

    /** The name generated code calls [f] by: `C.f` for a member of `C`, `f` at top level. */
    fun functionRef(f: IrSimpleFunction): String? {
        val name = arendNames[f] ?: return null
        val owner = f.parentClassOrNull
        return if (owner != null) "${Names.sanitize(owner.name.asString())}.$name" else name
    }

    /** `C.new`, the constructor of a class whose instances live in the heap. */
    fun constructorRef(c: IrConstructor): String? {
        val owner = c.parentClassOrNull ?: return null
        if (owner !in classIds) return null
        return "${Names.sanitize(owner.name.asString())}.new"
    }

    /** The data constructor of a value class, `mkC`. */
    fun valueConstructorRef(c: IrConstructor): AExpr? {
        val owner = c.parentClassOrNull ?: return null
        if (owner !in valueClasses) return null
        return AExpr.Id(constructorName(owner))
    }

    /**
     * The other files of the program whose generated modules [file]'s module must import: those
     * declaring a function or constructor it calls, a property it reads, or a class it uses as a
     * type. In the order of [files].
     */
    fun referencedFiles(file: IrFile): List<IrFile> {
        val found = mutableSetOf<IrFile>()
        fun type(t: org.jetbrains.kotlin.ir.types.IrType) {
            types.userClass(t)?.fileOrNull?.let(found::add)
        }
        file.acceptVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                when (element) {
                    is IrExpression -> type(element.type)
                    is IrValueDeclaration -> type(element.type)
                }
                if (element is IrFunction) type(element.returnType)
                if (element is IrMemberAccessExpression<*>) (element.symbol.owner as? IrDeclaration)?.fileOrNull?.let(found::add)
                element.acceptChildrenVoid(this)
            }
        })
        return files.filter { it in found && it != file }
    }

    /** Whether [file]'s code works with strings, so that its module imports kotlin-shared's Kt.Strings. */
    fun usesStrings(file: IrFile): Boolean {
        var found = false
        fun type(t: org.jetbrains.kotlin.ir.types.IrType) {
            if (t.classFqName?.asString().let { it == "kotlin.String" || it == Collections.BUILDER }) found = true
        }
        file.acceptVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                when (element) {
                    is IrExpression -> type(element.type)
                    is IrValueDeclaration -> type(element.type)
                }
                element.acceptChildrenVoid(this)
            }
        })
        return found
    }

    /** Whether [file]'s code uses collections, so that its module imports kotlin-shared's Kt.Collections. */
    fun usesCollections(file: IrFile): Boolean = usesCollections.any { it.fileOrNull == file }

    fun modulePath(file: IrFile): List<String> =
        file.packageFqName.pathSegments().map { it.asString() } + file.name.removeSuffix(".kt")
}
