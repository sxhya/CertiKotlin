package certikotlin.kt2ard

import java.io.File
import java.util.concurrent.TimeUnit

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

    /** The system property bounding one run of the CLI, in seconds, which Gradle sets from `-ParendTimeout`. */
    const val TIMEOUT_PROPERTY = "certikotlin.arendTimeout"

    /** How long one run may take before it counts as hung: [TIMEOUT_PROPERTY], else 300 seconds. */
    val timeoutSeconds: Long
        get() = System.getProperty(TIMEOUT_PROPERTY)?.toLongOrNull() ?: 300

    /** Why a run that did not finish was stopped, for error messages. */
    val timeoutMessage: String
        get() = "Arend did not finish within $timeoutSeconds s and was stopped. A definition or proof probably makes it " +
            "expand a sum of an unknown number and a large literal (kotlin-shared README, \"Evaluation\"); " +
            "-ParendTimeout=<seconds> sets the limit."

    /** The output of a run, and whether it finished within [timeoutSeconds]. */
    class Run(val output: List<String>, val finished: Boolean)

    /**
     * Runs the CLI with [args]. Its output goes to a file, so that a run that prints a lot cannot block
     * on a full pipe. A run that takes longer than [timeoutSeconds] is killed, with the JVM the `arend`
     * script starts: Arend does not finish when a proof makes it expand a large literal, and a hung
     * check should fail rather than hang the build.
     */
    fun run(cli: File, vararg args: String): Run {
        val log = File.createTempFile("arend", ".log")
        try {
            val process = ProcessBuilder(listOf(cli.path) + args).redirectErrorStream(true).redirectOutput(log).start()
            process.outputStream.close()
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly().waitFor()
            }
            return Run(log.readLines(), finished)
        } finally {
            log.delete()
        }
    }
}
