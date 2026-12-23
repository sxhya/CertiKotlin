import java.io.ByteArrayOutputStream
import java.time.Duration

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

// An Arend library as a task input: its files without the state an Arend daemon keeps in it, `.arend/`
// (a socket, which Gradle cannot snapshot, and logs).
fun arendLibrary(dir: Directory) = fileTree(dir) { exclude(".arend/**") }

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
// How long one run of the CLI may take, in seconds: -ParendTimeout=<seconds>, else 300. Arend does not
// finish when a proof makes it expand a sum of an unknown number and a large literal (kotlin-shared
// README, "Evaluation"), and such a run should fail the build rather than hang it.
val arendTimeout = providers.gradleProperty("arendTimeout").map { it.toLong() }.orElse(300L)

fun JavaForkOptions.arendProperties() {
    arendPath.orNull?.let { systemProperty("certikotlin.arend", it) }
    systemProperty("certikotlin.skipArend", skipArend.get().toString())
    systemProperty("certikotlin.arendTimeout", arendTimeout.get().toString())
    environment("PATH", System.getenv("PATH").orEmpty())
}

tasks.test {
    useJUnitPlatform()
    systemProperty("certikotlin.samples", samplesDir.asFile.path)
    arendProperties()
    inputs.files(arendLibrary(kotlinSharedDir)).withPropertyName("kotlinShared")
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
    inputs.files(arendLibrary(repoDir.dir("samples/proofs"))).withPropertyName("proofs")
    inputs.files(arendLibrary(repoDir.dir("samples/kt2ard-samples"))).withPropertyName("generated")
    inputs.files(arendLibrary(kotlinSharedDir)).withPropertyName("kotlinShared")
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

val arendExecutable = arendPath.orElse(providers.provider {
    System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it, "arend") }.firstOrNull { it.canExecute() }?.path ?: "arend"
})

// All modules of kotlin-shared: a run with `-t` reports only the errors of the test modules it names.
val typecheckKotlinShared = tasks.register<Exec>("typecheckKotlinShared") {
    group = "certikotlin"
    description = "Typechecks every module of kotlin-shared with the arend CLI, within -ParendTimeout seconds."
    onlyIf("-PskipArend was not given") { !skipArend.get() }
    inputs.files(arendLibrary(kotlinSharedDir)).withPropertyName("kotlinShared")
    val marker = layout.buildDirectory.file("kotlin-shared-checked")
    outputs.file(marker).withPropertyName("marker")
    executable = arendExecutable.get()
    args("--no-daemon", kotlinSharedDir.asFile.path)
    timeout = arendTimeout.map { Duration.ofSeconds(it) }
    isIgnoreExitValue = true
    standardOutput = ByteArrayOutputStream()
    errorOutput = standardOutput
    doLast {
        val output = standardOutput.toString()
        val failed = !output.contains("--- Done") || listOf("[ERROR]", "[GOAL]").any { it in output }
        if (failed) throw GradleException("kotlin-shared does not typecheck:\n$output")
        marker.get().asFile.writeText("ok\n")
    }
}

// kotlin-shared's own tests: integer and char semantics against JVM results, arrays as values.
tasks.register<Exec>("testKotlinShared") {
    group = "certikotlin"
    description = "Typechecks kotlin-shared and its test modules with the arend CLI, within -ParendTimeout seconds."
    onlyIf("-PskipArend was not given") { !skipArend.get() }
    inputs.files(arendLibrary(kotlinSharedDir)).withPropertyName("kotlinShared")
    val marker = layout.buildDirectory.file("kotlin-shared-tested")
    outputs.file(marker).withPropertyName("marker")
    dependsOn(typecheckKotlinShared)
    executable = arendExecutable.get()
    args("--no-daemon", kotlinSharedDir.asFile.path, "-t", "Kt.Int32Test", "Kt.PureTest", "Kt.StringsTest", "Kt.CollectionsTest", "Kt.HashTreesTest", "Kt.SymbolicTest")
    timeout = arendTimeout.map { Duration.ofSeconds(it) }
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
