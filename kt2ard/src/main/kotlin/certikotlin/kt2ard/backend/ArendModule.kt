package certikotlin.kt2ard.backend

import java.io.File

/**
 * One generated Arend source file.
 *
 * [path] is the Arend module name split at the dots. A module `problems.p001_three_sum.Solution`
 * lives in `problems/p001_three_sum/Solution.ard` under the library's source root. For a module
 * of translated code, [tiers] gives the effect tier ([Effects]) of each function it defines, by
 * the name the module's code calls it by (`Solution.isValidBST`, or `f` at top level).
 */
data class ArendModule(val path: List<String>, val text: String, val tiers: Map<String, Int> = emptyMap()) {
    val name: String get() = path.joinToString(".")

    val relativeFile: String get() = path.joinToString("/") + ".ard"

    fun writeTo(sourceRoot: File): File =
        sourceRoot.resolve(relativeFile).apply {
            parentFile.mkdirs()
            writeText(text)
        }
}
