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
    /** Names generated code must not shadow: Prelude, kotlin-shared, and names generated code uses. */
    private val reserved = setOf(
        // Prelude
        "Nat", "Int", "Fin", "Array", "DArray", "Path", "I", "left", "right", "zero", "suc", "pos", "neg",
        "idp", "coe", "coe2", "iso", "nil", "at", "len", "Path", "inProp",
        // Kt.Base
        "Bool", "true", "false", "not", "if", "and", "or", "xor", "beq", "Maybe", "nothing", "just", "maybe",
        "isNothing", "eqMaybe", "natSub", "ltN", "leN", "eqN",
        // Kt.Int32
        "Int32", "Char16", "neg32", "iadd", "isub", "imul", "ineg", "iinc", "idec", "MIN_VALUE", "MAX_VALUE",
        "isNeg", "iltSign", "ilt", "ile", "igt", "ige", "ieq", "iabs", "iquot", "irem", "imax", "imin",
        "ceq", "clt", "cle", "cgt", "cge", "csub", "cplus", "cminus", "ccode",
        // Kt.Trie, Kt.Heap
        "Trie", "leaf", "branch", "tget", "tset", "tnode", "tforce", "Ref", "Val", "Codec", "enc", "dec",
        "cInt", "cChar", "cBool", "cRef", "cUnit", "cNull", "ArrKind", "Obj", "Heap", "heap", "Exn", "Reason",
        "Outcome", "ok", "thrown", "unsupported", "outOfFuel", "KM", "pure", "bind", "throw", "fail", "noFuel",
        "alloc", "newInst", "getField", "setField", "newArray", "arrayOf", "arrGet", "arrSet", "arrSize",
        // Kt.Control, Kt.Run
        "loop", "forProgression", "notNull", "smartCast", "idiv", "imod", "run", "result", "Result",
        // generated, and the names specifications use
        "fuel", "this", "new", "result",
    )

    /** [name] as an Arend identifier, without the shadowing check: for names that get a suffix (`left-field`). */
    fun plain(name: String): String {
        val cleaned = name.filter { it.isLetterOrDigit() || it == '_' }.ifEmpty { "x" }
        return if (cleaned.first().isDigit()) "_$cleaned" else cleaned
    }

    fun sanitize(name: String): String {
        val cleaned = name.filter { it.isLetterOrDigit() || it == '_' }.ifEmpty { "x" }
        val start = if (cleaned.first().isDigit()) "_$cleaned" else cleaned
        return if (start in reserved) "$start'" else start
    }
}

/** Fresh local names within one generated function. */
class NameSupply {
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

    /** [base] itself the first time, then `base'1`, `base'2`, ... */
    fun fresh(base: String): String {
        val b = Names.sanitize(base)
        val n = used[b]
        used[b] = (n ?: 0) + 1
        return if (n == null) b else "$b'$n"
    }
}
