package certikotlin.kt2ard

import java.io.File

/**
 * Where the `arend` command-line typechecker is, for the sample harness and the tests.
 *
 * Generated code and proofs mean nothing until Arend has checked them, so a missing CLI is an
 * error rather than a reason to skip the check. Skipping takes an explicit request:
 * `-PskipArend` in Gradle, which sets the system property `certikotlin.skipArend`, or the
 * environment variable `CERTIKOTLIN_SKIP_AREND=true`.
 */
object ArendCli {
    /** The system property naming the CLI, which Gradle sets from `-Parend=<path>`. */
    const val PATH_PROPERTY = "certikotlin.arend"

    /** The system property that asks to skip Arend, which Gradle sets from `-PskipArend`. */
    const val SKIP_PROPERTY = "certikotlin.skipArend"

    /** Whether the user asked to run without Arend. */
    val skipRequested: Boolean
        get() = System.getProperty(SKIP_PROPERTY)?.let { it.isEmpty() || it.toBoolean() } == true ||
            System.getenv("CERTIKOTLIN_SKIP_AREND")?.toBoolean() == true

    /**
     * The CLI: the system property [PATH_PROPERTY], else the environment variable `AREND`, else
     * `arend` on the `PATH`. Null if none of them names an executable file.
     */
    fun find(): File? {
        val explicit = (System.getProperty(PATH_PROPERTY) ?: System.getenv("AREND"))?.takeIf { it.isNotBlank() }
        if (explicit != null) return File(explicit).takeIf { it.canExecute() }
        return System.getenv("PATH").orEmpty().split(File.pathSeparator).filter { it.isNotEmpty() }
            .map { File(it, "arend") }.firstOrNull { it.isFile && it.canExecute() }
    }

    /** How to fix a missing CLI, for error messages. */
    const val HOW_TO_FIX = "Install the arend CLI and put it on the PATH, or pass -Parend=<path to arend>; " +
        "to run without checking the Arend output, pass -PskipArend."
}
