package certikotlin.kt2ard.backend

/**
 * Arend identifiers for Kotlin names.
 *
 * Kotlin identifiers are Arend identifiers already, except for compiler-generated names such as
 * `<iterator>`. A name that would shadow a Prelude or kotlin-shared definition gets a `'` suffix.
 * Locals are versioned (`x`, `x'1`, `x'2`, ...) because each assignment binds a new Arend
 * variable, and an expression that has captured `x` must keep seeing the old one.
 */
object Names {
    /** The names Arend's Prelude defines (Arend 1.13), which every module sees. */
    private val prelude = setOf(
        "I", "left", "right", "squeeze", "squeezeR", "Path", "path", "=", "@", "idp", "coe", "coe2", "iso", "isoCat",
        "DI", "dleft", "dright", "DPath", "dpath", "~>", "idd", "d@", "fill2", "fill3", "coe+", "iso+", "iso+_coe+",
        "rezk", "Resize+", "resize+", "ResizeCat", "resizeCat", "GroupoidType", "groupoidType",
        "Nat", "zero", "suc", "div", "mod", "divMod", "Fin", "Int", "pos", "neg", "fromNat",
        "DArray", "len", "at", "Array", "nil", "::", "inProp",
    )

    /** Names generated code uses for its own purposes, and that specifications refer to. */
    private val generated = setOf("fuel", "this", "new", "result")

    /** Where the build puts kotlin-shared's sources among the resources, with an index of them. */
    private const val KOTLIN_SHARED = "/certikotlin/kt2ard/kotlin-shared/"

    /**
     * Every name a module importing kotlin-shared can see: its top-level definitions, constructors
     * and record fields, read from the sources the build bundles. Generated code imports most of
     * the library, so a local of the same name would shadow a library function and the generated
     * code would no longer mean what it says.
     */
    val kotlinShared: Set<String> by lazy {
        val index = Names::class.java.getResource("${KOTLIN_SHARED}index.txt")?.readText()
            ?: error("kotlin-shared is missing from kt2ard's resources (the build bundles it)")
        index.lines().filter { it.isNotBlank() }.flatMapTo(linkedSetOf()) { path ->
            val text = Names::class.java.getResource(KOTLIN_SHARED + path)!!.readText()
            ArendSource(text).globalNames
        }
    }

    /** Names generated code must not shadow: Prelude, kotlin-shared, and names generated code uses. */
    val reserved: Set<String> by lazy { prelude + kotlinShared + generated }

    /** [name] as an Arend identifier, without the shadowing check: for names that get a suffix (`left-field`). */
    fun plain(name: String): String {
        val cleaned = name.filter { it.isLetterOrDigit() || it == '_' }.ifEmpty { "x" }
        return if (cleaned.first().isDigit()) "_$cleaned" else cleaned
    }

    /** [name] as an Arend identifier that shadows nothing reserved. */
    fun sanitize(name: String): String = plain(name).let { if (it in reserved) "$it'" else it }
}

/**
 * Fresh local names within one generated function. [taken] are the names of the program's own
 * definitions in scope (its top-level functions, data types and their constructors): a local named
 * like one of them would shadow it, so such a local gets a suffix too.
 */
class NameSupply(private val taken: Set<String> = emptySet()) {
    private var used = mutableMapOf<String, Int>()

    /** Runs [f] and then forgets the names it took, for generating code that is thrown away. */
    fun <T> discarding(f: () -> T): T {
        val saved = used.toMutableMap()
        try {
            return f()
        } finally {
            used = saved
        }
    }

    /** [base] itself the first time, then `base'1`, `base'2`, ..., skipping the [taken] names. */
    fun fresh(base: String): String {
        val b = Names.sanitize(base)
        while (true) {
            val n = used[b]
            used[b] = (n ?: 0) + 1
            val name = if (n == null) b else "$b'$n"
            if (name !in taken) return name
        }
    }
}
