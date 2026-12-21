package certikotlin.kt2ard.pipeline

import org.jetbrains.kotlin.backend.common.phaser.then
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.common.createPerformanceManagerFor
import org.jetbrains.kotlin.cli.pipeline.AbstractCliPipeline
import org.jetbrains.kotlin.cli.pipeline.ArgumentsPipelineArtifact
import org.jetbrains.kotlin.cli.pipeline.PipelineContext
import org.jetbrains.kotlin.cli.pipeline.jvm.JvmConfigurationPipelinePhase
import org.jetbrains.kotlin.cli.pipeline.jvm.JvmFir2IrPipelinePhase
import org.jetbrains.kotlin.cli.pipeline.jvm.JvmFrontendPipelinePhase
import org.jetbrains.kotlin.config.phaser.CompilerPhase
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.util.PerformanceManager
import java.io.File

/**
 * The K2 compiler pipeline with the JVM backend replaced by the Arend backend.
 *
 * kotlinc's own pipeline ([org.jetbrains.kotlin.cli.pipeline.jvm.JvmCliPipeline]) runs
 *
 *     configuration → frontend (FIR) → fir2ir → JVM lowerings and codegen → write .class files
 *
 * This pipeline keeps the first three phases as they are, so parsing, resolution, type checking and
 * frontend diagnostics are exactly kotlinc's, and replaces the rest with [ArendBackendPipelinePhase].
 *
 * It uses the JVM frontend because the subset is Kotlin/JVM: the corpus reaches `HashMap`,
 * `StringBuilder` and friends through the JVM typealiases, and SUBSET.md 13.3 is stated in terms of
 * JVM platform types.
 */
class ArendCliPipeline(
    /** Specification files ([certikotlin.kt2ard.backend.SpecFile]), handed to the backend. */
    private val specs: List<File> = emptyList(),
    override val defaultPerformanceManager: PerformanceManager =
        createPerformanceManagerFor(JvmPlatforms.defaultJvmPlatform),
) : AbstractCliPipeline<K2JVMCompilerArguments>() {
    override fun createCompoundPhase(
        arguments: K2JVMCompilerArguments,
    ): CompilerPhase<PipelineContext, ArgumentsPipelineArtifact<K2JVMCompilerArguments>, ArendBackendPipelineArtifact> =
        JvmConfigurationPipelinePhase then
            JvmFrontendPipelinePhase then
            JvmFir2IrPipelinePhase then
            ArendBackendPipelinePhase(specs)
}
