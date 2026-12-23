package certikotlin.kt2ard.backend

/**
 * The outline of an Arend source file: its imports, its definitions and the names it brings into
 * scope, read by a lexer that follows Arend's comments, braces and identifiers.
 *
 * kt2ard does not typecheck Arend. It reads specifications (which contracts they define), and the
 * sample harness reads specifications and proofs (which statements they state and which proofs
 * they claim). Doing that with a lexer rather than line-based regular expressions means that a
 * definition inside a comment or a `\where` block, a definition written over several lines, or one
 * introduced by `\lemma` or `\data` is read the way Arend reads it.
 *
 * The lexer follows Arend's lexical rules where they matter here: `--` starts a line comment unless
 * it is part of a longer operator, `{-` ... `-}` comments nest, `(){},` are single tokens, a
 * keyword is `\` followed by letters, and anything else up to a delimiter is one token (Arend
 * identifiers may contain `:`, `-` and `.`, as in `::` or `f-post`).
 */
class ArendSource(val text: String) {
    /** A token, with its line (from 1), and the brace depth and parenthesis depth before it. */
    class Token(val text: String, val line: Int, val braces: Int, val parens: Int)

    /**
     * A definition. [signature] is its header after the name, up to its body (`=>`, `\elim`,
     * `\with`, `\cowith`, clauses or `\where`), with tokens separated by single spaces: `: \Type`
     * for `\func statement : \Type => ...`. [topLevel] definitions are not inside a `\where` block,
     * so an importing module sees them by their plain names.
     */
    class Definition(val keyword: String, val name: String, val signature: List<String>, val line: Int, val topLevel: Boolean) {
        val signatureText: String get() = signature.joinToString(" ")
    }

    val tokens: List<Token> = lex(text)

    /** The modules imported at top level, in order. */
    val imports: List<String>

    /** Every definition, nested ones included. */
    val definitions: List<Definition>

    /**
     * The names a module importing this one sees without qualification: top-level definitions,
     * the constructors of top-level data types and the fields of top-level records and classes.
     */
    val globalNames: Set<String>

    /** The lines of `\axiom` declarations, which could make anything provable. */
    val axiomLines: List<Int> = tokens.filter { it.text == "\\axiom" }.map { it.line }

    init {
        val imports = mutableListOf<String>()
        val definitions = mutableListOf<Definition>()
        val globals = linkedSetOf<String>()
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            if (t.text == "\\import" && t.braces == 0 && i + 1 < tokens.size) {
                imports += tokens[i + 1].text
                i += 2
                continue
            }
            if (t.text !in DEFINITION_KEYWORDS) {
                i++
                continue
            }
            val nested = t.braces > 0 || tokens.getOrNull(i - 1)?.text == "\\where"
            var j = i + 1
            // `\func \infixl 6 +Z ...`
            if (tokens.getOrNull(j)?.text in PRECEDENCE) j += 2
            val name = tokens.getOrNull(j) ?: break
            j++
            val signature = mutableListOf<String>()
            while (j < tokens.size && !endsHeader(tokens[j], t)) signature += tokens[j++].text
            val def = Definition(t.text, name.text, signature, t.line, !nested)
            definitions += def
            if (def.topLevel && t.text != "\\use") {
                globals += def.name
                when (t.text) {
                    "\\data" -> globals += if (tokens.getOrNull(j)?.text in PATTERNS) clauseConstructors(j, t) else constructors(j, t)
                    "\\record", "\\class" -> globals += binderNames(signature) + constructors(j, t)
                }
            }
            i = j
        }
        this.imports = imports
        this.definitions = definitions
        globalNames = globals
    }

    /** The token ends the header of the definition introduced by [keyword]. */
    private fun endsHeader(t: Token, keyword: Token): Boolean =
        t.braces < keyword.braces ||
            (t.braces == keyword.braces && t.parens == 0 && (t.text in HEADER_END || t.text in DEFINITION_KEYWORDS || t.text == "\\import"))

    /** The names after `|` at the definition's own depth, from [start] to the end of the definition. */
    private fun constructors(start: Int, keyword: Token): List<String> {
        val names = mutableListOf<String>()
        var j = start
        while (j < tokens.size) {
            val t = tokens[j]
            if (t.braces < keyword.braces) break
            if (t.braces == keyword.braces && t.parens == 0) {
                if (t.text in DEFINITION_KEYWORDS || t.text == "\\where" || t.text == "\\import") break
                if (t.text == "|") {
                    // `| \coerce pos Nat`: the name follows any modifiers.
                    var k = j + 1
                    while (tokens.getOrNull(k)?.text?.startsWith("\\") == true) k++
                    tokens.getOrNull(k)?.takeIf { it.text !in DELIMITERS }?.let { names += it.text }
                }
            }
            j++
        }
        return names
    }

    /**
     * The constructors of a data type defined by pattern matching, `\data D (n : Nat) \elim n | suc n => con ...`:
     * the name after each clause's `=>`, or those after `|` in its braces. What follows a clause's `|` is a pattern.
     */
    private fun clauseConstructors(start: Int, keyword: Token): List<String> {
        val names = mutableListOf<String>()
        var j = start
        while (j < tokens.size) {
            val t = tokens[j]
            if (t.braces < keyword.braces) break
            if (t.braces == keyword.braces && t.parens == 0) {
                if (t.text in DEFINITION_KEYWORDS || t.text == "\\where" || t.text == "\\import") break
                if (t.text == "=>") {
                    val block = tokens.getOrNull(j + 1)?.text == "{"
                    if (block) names += constructors(j + 2, tokens[j + 2]) else tokens.getOrNull(j + 1)?.let { names += it.text }
                }
            }
            j++
        }
        return names
    }

    /** The names bound by the parameter groups `(a b : T)` and `{a : T}` of a signature. */
    private fun binderNames(signature: List<String>): List<String> {
        val names = mutableListOf<String>()
        var k = 0
        while (k < signature.size) {
            if (signature[k] == "(" || signature[k] == "{") {
                val group = mutableListOf<String>()
                var m = k + 1
                while (m < signature.size && signature[m] != ":" && signature[m] !in DELIMITERS) group += signature[m++]
                if (signature.getOrNull(m) == ":") names += group.filter { !it.startsWith("\\") }
            }
            k++
        }
        return names
    }

    /** The top-level definition named [name], if there is one. */
    fun topLevel(name: String): Definition? = definitions.firstOrNull { it.topLevel && it.name == name }

    companion object {
        val DEFINITION_KEYWORDS = setOf(
            "\\func", "\\sfunc", "\\lemma", "\\type", "\\data", "\\record", "\\class", "\\instance",
            "\\cons", "\\axiom", "\\module", "\\meta", "\\use",
        )
        private val PRECEDENCE = setOf("\\infix", "\\infixl", "\\infixr", "\\fix", "\\fixl", "\\fixr")
        private val HEADER_END = setOf("=>", "\\elim", "\\with", "\\cowith", "\\where", "|")
        private val PATTERNS = setOf("\\elim", "\\with")
        private val DELIMITERS = setOf("(", ")", "{", "}", ",")

        /** Characters that continue an operator, so that `-->` is a name rather than a comment. */
        private const val SYMBOLS = "~!@#$%^&*-+=<>?/|:[]"

        private fun lex(s: String): List<Token> {
            val out = mutableListOf<Token>()
            var i = 0
            var line = 1
            var braces = 0
            var parens = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    c == '\n' -> { line++; i++ }
                    c.isWhitespace() -> i++
                    s.startsWith("{-", i) -> {
                        // Block comments nest.
                        var depth = 0
                        while (i < s.length) {
                            when {
                                s.startsWith("{-", i) -> { depth++; i += 2 }
                                s.startsWith("-}", i) -> { depth--; i += 2; if (depth == 0) break }
                                else -> { if (s[i] == '\n') line++; i++ }
                            }
                        }
                    }
                    s.startsWith("--", i) && isLineComment(s, i) -> {
                        while (i < s.length && s[i] != '\n') i++
                    }
                    c in "(){}," -> {
                        if (c == '}') braces--
                        if (c == ')') parens--
                        out += Token(c.toString(), line, braces, parens)
                        if (c == '{') braces++
                        if (c == '(') parens++
                        i++
                    }
                    c == '\\' -> {
                        var j = i + 1
                        while (j < s.length && s[j].isLetter()) j++
                        out += Token(s.substring(i, j), line, braces, parens)
                        i = j
                    }
                    else -> {
                        var j = i
                        while (j < s.length && !s[j].isWhitespace() && s[j] !in "(){},\\") j++
                        out += Token(s.substring(i, j), line, braces, parens)
                        i = j
                    }
                }
            }
            return out
        }

        /** `--` at [i] starts a comment unless the dashes continue into an operator such as `-->`. */
        private fun isLineComment(s: String, i: Int): Boolean {
            if (i > 0 && !s[i - 1].isWhitespace() && s[i - 1] !in "(){},") return false
            var j = i
            while (j < s.length && s[j] == '-') j++
            return j == s.length || s[j] !in SYMBOLS
        }
    }
}
