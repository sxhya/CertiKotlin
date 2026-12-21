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

// The Kotlin specification API (`certikotlin.spec`), shipped as a resource and added to every
// compilation by kt2ard.
sourceSets.main {
    resources.srcDir("spec")
}

application {
    mainClass = "certikotlin.kt2ard.MainKt"
    applicationName = "kt2ard"
}

val samplesDir = rootProject.layout.projectDirectory.dir("samples/problems")

tasks.test {
    useJUnitPlatform()
    systemProperty("certikotlin.samples", samplesDir.asFile.path)
}

tasks.register<JavaExec>("checkSamples") {
    group = "certikotlin"
    description = "Runs sample problems on the JVM and through kt2ard; writes the Arend library samples/kt2ard-samples " +
        "and checks the proofs in samples/proofs against it. " +
        "Select problems with -Pproblems=005,016 (default: all)."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "certikotlin.kt2ard.samples.SamplesKt"
    val outputDir = layout.buildDirectory.dir("samples")
    val problems = providers.gradleProperty("problems").map { it.split(",") }.orElse(emptyList())
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(samplesDir.asFile.path, outputDir.get().asFile.path) + problems.get()
    })
}
