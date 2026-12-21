import java.io.ByteArrayOutputStream

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

dependencies {
    implementation(libs.kotlin.compiler.embeddable)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testRuntimeOnly(libs.junit.platform.launcher)
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass = "certikotlin.kt2ard.MainKt"
    applicationName = "kt2ard"
}

val repoDir = rootProject.layout.projectDirectory
val samplesDir = repoDir.dir("samples/problems")
val kotlinSharedDir = repoDir.dir("kotlin-shared")

// kotlin-shared's sources go into the jar: kt2ard reads the names they define, which generated
// code must not shadow (Names.kotlinShared), from the same version of the library it targets.
val kotlinSharedResources = tasks.register<Sync>("kotlinSharedResources") {
    val root = "certikotlin/kt2ard/kotlin-shared"
    from(kotlinSharedDir.dir("src")) {
        include("**/*.ard")
        into(root)
    }
    into(layout.buildDirectory.dir("generated/kotlin-shared"))
    doLast {
        val dir = destinationDir.resolve(root)
        dir.resolve("index.txt").writeText(
            dir.walk().filter { it.isFile && it.extension == "ard" }.map { it.relativeTo(dir).invariantSeparatorsPath }.sorted().joinToString("\n"),
        )
    }
}
sourceSets.main { resources.srcDir(kotlinSharedResources) }

// The arend CLI: -Parend=<path>, else `arend` on the PATH (found by certikotlin.kt2ard.ArendCli).
// -PskipArend runs without it; otherwise a missing CLI fails every task that checks Arend output.
val arendPath = providers.gradleProperty("arend")
val skipArend = providers.gradleProperty("skipArend").map { it.isEmpty() || it.toBoolean() }.orElse(false)

fun JavaForkOptions.arendProperties() {
    arendPath.orNull?.let { systemProperty("certikotlin.arend", it) }
    systemProperty("certikotlin.skipArend", skipArend.get().toString())
    environment("PATH", System.getenv("PATH").orEmpty())
}

tasks.test {
    useJUnitPlatform()
    systemProperty("certikotlin.samples", samplesDir.asFile.path)
    arendProperties()
    inputs.dir(kotlinSharedDir).withPropertyName("kotlinShared")
    inputs.property("skipArend", skipArend)
}

val problems = providers.gradleProperty("problems").map { it.split(",") }.orElse(emptyList())
val samplesOutput = layout.buildDirectory.dir("samples")

fun JavaExec.samples(update: Boolean) {
    group = "certikotlin"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "certikotlin.kt2ard.samples.SamplesKt"
    arendProperties()
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(samplesDir.asFile.path, samplesOutput.get().asFile.path) + (if (update) listOf("--update") else emptyList()) + problems.get()
    })
}

tasks.register<JavaExec>("checkSamples") {
    description = "Runs sample problems on the JVM and through kt2ard, checks that samples/kt2ard-samples is kt2ard's " +
        "current output, and checks it and the proofs in samples/proofs with Arend. Writes nothing into the repository. " +
        "Select problems with -Pproblems=005,016 (default: all)."
    samples(update = false)
    // Up to date when nothing it reads has changed: kt2ard, the problems, the proofs, the library.
    inputs.dir(samplesDir).withPropertyName("problems")
    inputs.dir(repoDir.dir("samples/proofs")).withPropertyName("proofs")
    inputs.dir(repoDir.dir("samples/kt2ard-samples")).withPropertyName("generated")
    inputs.dir(kotlinSharedDir).withPropertyName("kotlinShared")
    inputs.property("selection", problems)
    inputs.property("skipArend", skipArend)
    val marker = samplesOutput.map { it.file("checked") }
    outputs.file(marker).withPropertyName("marker")
    doLast { marker.get().asFile.writeText("ok\n") }
}

tasks.register<JavaExec>("updateSamples") {
    description = "Like checkSamples, but first brings samples/kt2ard-samples up to date with kt2ard's output."
    samples(update = true)
    outputs.upToDateWhen { false }
}

// kotlin-shared's own tests: integer and char semantics against JVM results, arrays as values.
tasks.register<Exec>("testKotlinShared") {
    group = "certikotlin"
    description = "Typechecks kotlin-shared and its test modules with the arend CLI."
    onlyIf("-PskipArend was not given") { !skipArend.get() }
    inputs.dir(kotlinSharedDir).withPropertyName("kotlinShared")
    val marker = layout.buildDirectory.file("kotlin-shared-tested")
    outputs.file(marker).withPropertyName("marker")
    val arend = arendPath.orElse(providers.provider {
        System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it, "arend") }.firstOrNull { it.canExecute() }?.path ?: "arend"
    })
    executable = arend.get()
    args("--no-daemon", kotlinSharedDir.asFile.path, "-t", "Kt.Int32Test", "Kt.PureTest")
    isIgnoreExitValue = true
    standardOutput = ByteArrayOutputStream()
    errorOutput = standardOutput
    doLast {
        // The CLI exits with 0 even when it reports errors, so its output decides.
        val output = standardOutput.toString()
        val failed = !output.contains("--- Done") || listOf("[ERROR]", "[GOAL]").any { it in output } ||
            !Regex("""Tests completed: [1-9]\d*, Failed: 0\b""").containsMatchIn(output)
        if (failed) throw GradleException("kotlin-shared does not typecheck:\n$output")
        marker.get().asFile.writeText("ok\n")
    }
}

tasks.check {
    dependsOn("checkSamples", "testKotlinShared")
}
