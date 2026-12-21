package certikotlin.kt2ard

import certikotlin.kt2ard.pipeline.ArendCliPipeline
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.parseCommandLineArguments
import org.jetbrains.kotlin.cli.common.arguments.validateArguments
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.common.messages.MessageRenderer
import org.jetbrains.kotlin.cli.common.messages.PrintingMessageCollector
import org.jetbrains.kotlin.cli.pipeline.PipelineArtifactWithExitCode
import org.jetbrains.kotlin.config.Services
import java.io.File
import java.nio.file.Files
import java.io.PrintStream

/**
 * Entry points for running the Kotlin → Arend compiler, from the command line ([exec]) or from code
 * ([compile]).
 *
 * The command line is kotlinc's (the same [K2JVMCompilerArguments]), with `-d` naming the directory
 * that receives the `.ard` files instead of `.class` files.
 */
object Kt2Ard {
    const val USAGE = "Usage: kt2ard [kotlinc options] -d <output dir> <Kotlin source files or directories>"

    fun exec(errStream: PrintStream, args: Array<String>): ExitCode {
        val arguments = K2JVMCompilerArguments()
        parseCommandLineArguments(args.asList(), arguments)
        val messageCollector = PrintingMessageCollector(errStream, MessageRenderer.PLAIN_RELATIVE_PATHS, arguments.verbose)

        validateArguments(arguments.errors)?.let { error ->
            messageCollector.report(CompilerMessageSeverity.ERROR, error)
            return ExitCode.COMPILATION_ERROR
        }
        if (arguments.help) {
            errStream.println(USAGE)
            return ExitCode.OK
        }
        if (arguments.destination == null || arguments.freeArgs.isEmpty()) {
            errStream.println(USAGE)
            return ExitCode.COMPILATION_ERROR
        }
        return compile(arguments, messageCollector).exitCode
    }

    /**
     * Runs [ArendCliPipeline] on [arguments]. On success the result is an
     * [certikotlin.kt2ard.pipeline.ArendBackendPipelineArtifact]; otherwise it only carries the exit
     * code, and the diagnostics went to [messageCollector].
     *
     * Unless `-no-stdlib` is given, the Kotlin stdlib that this process runs on is put on the
     * classpath. An embedded compiler has no Kotlin home to find one in.
     */
    fun compile(arguments: K2JVMCompilerArguments, messageCollector: MessageCollector): PipelineArtifactWithExitCode {
        if (arguments.freeArgs.none(::declaresSpecApi)) arguments.freeArgs += specSource.path
        if (!arguments.noStdlib) {
            arguments.noStdlib = true
            arguments.classpath = listOfNotNull(stdlibJar.path, arguments.classpath).joinToString(File.pathSeparator)
        }
        return ArendCliPipeline().executeAndReturnPipeLineArtifact(arguments, Services.EMPTY, messageCollector)
    }

    /**
     * The specification API (`certikotlin.spec`: `preconditions`, `postconditions`,
     * `@ArendDefinitions`), bundled as a resource and added to every compilation unless the sources
     * already contain it.
     */
    val specSource: File by lazy {
        val dir = Files.createTempDirectory("kt2ard-spec").toFile().apply { deleteOnExit() }
        val text = Kt2Ard::class.java.getResource("/certikotlin/spec/Spec.kt")!!.readText()
        File(dir, "Spec.kt").apply { writeText(text); deleteOnExit() }
    }

    private fun declaresSpecApi(path: String): Boolean =
        File(path).let { it.isFile && it.name == "Spec.kt" && "package certikotlin.spec" in it.readText() }

    private val stdlibJar: File
        get() = File(KotlinVersion::class.java.protectionDomain.codeSource.location.toURI())
}
