package certikotlin.kt2ard.pipeline

import certikotlin.kt2ard.backend.ArendBackend
import certikotlin.kt2ard.backend.ArendModule
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.pipeline.CheckCompilationErrors
import org.jetbrains.kotlin.cli.pipeline.PerformanceNotifications
import org.jetbrains.kotlin.cli.pipeline.PipelineArtifact
import org.jetbrains.kotlin.cli.pipeline.PipelineArtifactWithExitCode
import org.jetbrains.kotlin.cli.pipeline.PipelinePhase
import org.jetbrains.kotlin.cli.pipeline.jvm.JvmFir2IrPipelineArtifact
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.JVMConfigurationKeys
import org.jetbrains.kotlin.config.messageCollector
import java.io.File

/**
 * The last phase of [ArendCliPipeline]: takes the IR that fir2ir produced, generates one Arend
 * module per Kotlin source file, and writes them under the `-d` directory if one was given.
 *
 * Files are written only if generation reported no errors, so a failed run leaves no partial output.
 * [specs] are the specification files among the inputs.
 */
class ArendBackendPipelinePhase(private val specs: List<File>) : PipelinePhase<JvmFir2IrPipelineArtifact, ArendBackendPipelineArtifact>(
    name = "ArendBackendPipelinePhase",
    preActions = setOf(PerformanceNotifications.BackendStarted),
    postActions = setOf(PerformanceNotifications.BackendFinished, CheckCompilationErrors.CheckDiagnosticCollector),
) {
    override fun executePhase(input: JvmFir2IrPipelineArtifact): ArendBackendPipelineArtifact? {
        val configuration = input.configuration
        val messageCollector = configuration.messageCollector

        val modules = ArendBackend(messageCollector, specs).generate(input.result.irModuleFragment, input.result.irBuiltIns)
        // Returning null stops the pipeline; AbstractCliPipeline turns the reported errors into an exit code.
        if (messageCollector.hasErrors()) return null

        configuration[JVMConfigurationKeys.OUTPUT_DIRECTORY]?.let { outputDir ->
            modules.forEach { it.writeTo(outputDir) }
        }
        return ArendBackendPipelineArtifact(modules, configuration)
    }
}

/**
 * The result of a successful run. It extends [PipelineArtifactWithExitCode] so that
 * [org.jetbrains.kotlin.cli.pipeline.AbstractCliPipeline.executeAndReturnPipeLineArtifact] hands it
 * back to the caller, which lets tests inspect [modules] without going through the file system.
 */
class ArendBackendPipelineArtifact(
    val modules: List<ArendModule>,
    override val configuration: CompilerConfiguration,
) : PipelineArtifactWithExitCode() {
    override val exitCode: ExitCode get() = ExitCode.OK

    @PipelineArtifact.CliPipelineInternals(PipelineArtifact.OPT_IN_MESSAGE)
    override fun withCompilerConfiguration(newConfiguration: CompilerConfiguration): ArendBackendPipelineArtifact =
        ArendBackendPipelineArtifact(modules, newConfiguration)
}
