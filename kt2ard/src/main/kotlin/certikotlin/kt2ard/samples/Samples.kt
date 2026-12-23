package certikotlin.kt2ard.samples

import certikotlin.kt2ard.ArendCli
import certikotlin.kt2ard.Kt2Ard
import certikotlin.kt2ard.backend.ArendSource
import certikotlin.kt2ard.pipeline.ArendBackendPipelineArtifact
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.cli.jvm.compiler.setupIdeaStandaloneExecution
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtPsiFactory
import java.io.File
import java.io.PrintStream
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import kotlin.system.exitProcess

/**
 * Runs `samples/problems/NNN_slug` problems end to end:
 *
 * 1. generates `Harness.kt`, one function per `tests.json` case that builds the input with plain
 *    Kotlin (constructor calls, array literals) and calls the solution;
 * 2. compiles `Solution.kt` + `Harness.kt` with kotlinc and runs each case on the JVM, checking
 *    the result against `tests.json` (the corpus had never been executed before);
 * 3. translates both files with kt2ard, with the problem's specification `Spec.ard` if it has one;
 * 4. writes `Tests.ard`, stating that each translated case evaluates to the JVM's result, and
 *    `Obligations.ard`, the statements and contracts that no proof in `samples/proofs` claims.
 *    A case marked `"arend": false` in `tests.json` is JVM-only: it runs on the JVM and is
 *    translated, but gets no test in `Tests.ard` (for inputs too large to evaluate in Arend).
 *
 * The Arend output is an Arend library that depends on `kotlin-shared`, generated into
 * `<out>/kt2ard-samples`. A copy is kept in the repository, `samples/kt2ard-samples`: proofs are
 * written against it (the goals kt2ard generates are in it), and a change in kt2ard's output shows
 * up in `git diff`. Without `--update` the run only checks that the copy is what kt2ard generates
 * now and fails if not; with `--update` it brings the copy up to date. Either way it never writes
 * anything else into the repository. The hand-written proofs are the library `samples/proofs`,
 * which depends on both. Then the `arend` CLI ([ArendCli]) checks the library and the proofs of the
 * translated problems; without the CLI the run fails, unless skipping Arend was asked for.
 *
 * Problems kt2ard cannot translate yet are reported with their first diagnostic; the run fails
 * if the JVM disagrees with `tests.json`, the repository's copy of the generated library is out of
 * date, Arend rejects a generated test, or a proof has an error or an open goal.
 *
 * Usage: `Samples <samples/problems> <out dir> [--update] [problem prefixes...]`
 */
fun main(args: Array<String>) {
    // Parsing Kotlin with PSI, as kotlinc's own main does: never start a UI thread.
    if (System.getProperty("java.awt.headless") == null) System.setProperty("java.awt.headless", "true")
    setupIdeaStandaloneExecution()

    val update = "--update" in args
    val positional = args.filter { it != "--update" }
    val samples = File(positional[0])
    val out = File(positional[1])
    val selected = positional.drop(2)
    val dirs = samples.listFiles()!!.filter { it.isDirectory && (selected.isEmpty() || selected.any { p -> it.name.startsWith(p) }) }.sorted()
    val proofs = File(samples.absoluteFile.parentFile, "proofs")
    val library = File(samples.absoluteFile.parentFile, GENERATED_LIBRARY)
    val generated = File(out, GENERATED_LIBRARY).apply { deleteRecursively() }
    File(generated, "arend.yaml").apply { parentFile.mkdirs() }.writeText(LIBRARY_YAML)
    val report = dirs.map { SampleRun(it, out, File(generated, "src"), proofs).run() }
    println()
    println("%-48s %s".format("problem", "result"))
    for (r in report) println("%-48s %s".format(r.problem, r.summary))

    // The paths of the library that this run generated: problems skipped before translation keep
    // whatever the repository has for them.
    val owned = listOf("arend.yaml") + report.mapNotNull { it.packageDir }.map { "src/$it" }
    val changed = compare(generated, library, owned)
    println()
    val stale = changed.isNotEmpty() && !update
    when {
        changed.isEmpty() -> println("${library.path} is up to date with kt2ard's output.")
        update -> {
            sync(generated, library, owned)
            println("Updated ${library.path}: ${changed.size} file(s) changed: ${changed.joinToString()}")
        }
        else -> {
            println("${library.path} is not what kt2ard generates now: ${changed.size} file(s) differ: ${changed.joinToString()}")
            println("The new output is in ${generated.path}. Review it, then bring the repository up to date with")
            println("  ./gradlew :kt2ard:updateSamples" + (if (selected.isEmpty()) "" else " -Pproblems=${selected.joinToString(",")}"))
        }
    }
    val repoRoot = samples.absoluteFile.parentFile.parentFile
    val axioms = axioms(repoRoot)
    if (axioms.isNotEmpty()) {
        println()
        println("Axioms are not allowed in kotlin-shared, specifications or proofs, since they could make anything provable:")
        axioms.forEach { println("  $it") }
    }
    // Arend checks the repository's copy, which proofs resolve; if it is stale there is nothing to check yet.
    val arendOk = !stale && runArend(
        library, proofs, report.mapNotNull { it.proofModule },
        repoRoot = repoRoot, cases = report.sumOf { it.cases }, jvmOnly = report.sumOf { it.jvmOnly },
        checks = writeChecks(File(out, "check"), report.flatMap { it.claims }),
    )
    if (report.any { it.failed } || !arendOk || axioms.isNotEmpty()) exitProcess(1)
}

private const val LIBRARY_YAML = "langVersion: 1.13\nversion: 0.1\nsourcesDir: src\ndependencies: [kotlin-shared]\n"

/** The files under [paths] of a directory, by path relative to it. */
private fun contents(root: File, paths: List<String>): Map<String, String> = paths.flatMap { p ->
    File(root, p).walk().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath to it.readText() }.toList()
}.toMap()

/** The files under [paths] that differ between [generated] and [library], added and removed ones included. */
private fun compare(generated: File, library: File, paths: List<String>): List<String> {
    val a = contents(generated, paths)
    val b = contents(library, paths)
    return (a.keys + b.keys).filter { a[it] != b[it] }.sorted()
}

/** Makes [paths] of [library] what they are in [generated]. */
private fun sync(generated: File, library: File, paths: List<String>) {
    for (p in paths) {
        val target = File(library, p)
        target.deleteRecursively()
        val source = File(generated, p)
        if (source.exists()) source.copyRecursively(target)
    }
}

/** `\axiom` declarations in kotlin-shared, the specifications and the proofs, as `file:line`. */
private fun axioms(repoRoot: File): List<String> {
    val roots = listOf(File(repoRoot, "kotlin-shared/src"), File(repoRoot, "samples/proofs/src"), File(repoRoot, "samples/problems"))
    return roots.flatMap { root -> root.walk().filter { it.isFile && it.extension == "ard" }.toList() }.flatMap { file ->
        ArendSource(file.readText()).axiomLines.map { "${file.relativeTo(repoRoot).path}:$it" }
    }
}

/** A proof that a module of `samples/proofs` claims: the term [proof] of [proofModule] proves [obligation] of [module]. */
private class Claim(val module: String, val obligation: String, val proofModule: String, val proof: String)

/**
 * Writes an Arend library that checks every claim against the obligation itself: it imports the
 * obligation from the module that states it and the proof under another name, so that a proof
 * module cannot count as proving an obligation by defining its own definition of the same name.
 * Returns the library, or null if there is nothing to check.
 */
private fun writeChecks(library: File, claims: List<Claim>): File? {
    library.deleteRecursively()
    if (claims.isEmpty()) return null
    File(library, "arend.yaml").apply { parentFile.mkdirs() }.writeText(
        "langVersion: 1.13\nversion: 0.1\nsourcesDir: src\ndependencies: [kotlin-shared, $GENERATED_LIBRARY, proofs]\n",
    )
    for ((proofModule, group) in claims.groupBy { it.proofModule }) {
        val text = buildString {
            appendLine("-- Generated by kt2ard samples: each claimed proof, checked against the obligation it claims.")
            appendLine()
            for ((module, obligations) in group.groupBy { it.module }) {
                appendLine("\\import $module (${obligations.joinToString { it.obligation }})")
            }
            appendLine("\\import $proofModule (${group.withIndex().joinToString { (i, c) -> "${c.proof} \\as claim$i" }})")
            for ((i, c) in group.withIndex()) {
                appendLine()
                appendLine("\\func check$i : ${c.obligation} => claim$i")
            }
        }
        File(library, "src/" + proofModule.replace('.', '/').removeSuffix("Proof") + "Check.ard").apply { parentFile.mkdirs() }.writeText(text)
    }
    return library
}

/** The name of the generated Arend library, which is also its directory next to `samples/problems`. */
private const val GENERATED_LIBRARY = "kt2ard-samples"

/** The `.ard` files of a library, by path relative to it. */
private fun snapshot(library: File): Map<String, String> =
    library.walk().filter { it.isFile && it.extension == "ard" }.associate { it.relativeTo(library).path to it.readText() }

/**
 * Typechecks the generated library, and then the given modules of the proof library, with the
 * `arend` CLI, if installed. Returns false if Arend reported errors, or a goal in a proof.
 */
private fun runArend(
    library: File, proofs: File, proofModules: List<String>, repoRoot: File, cases: Int, jvmOnly: Int, checks: File?,
): Boolean {
    val proofsCommand = "arend -L ${repoRoot.path} -L ${library.parentFile.path} ${proofs.path}"
    if (cases + jvmOnly == 0) {
        println("\nNo problem was translated, so there is no Arend output to check.")
        return true
    }
    if (ArendCli.skipRequested) {
        println("\nWARNING: skipping Arend as asked: neither the $cases test cases nor any proof was checked.")
        println("Typecheck with: arend -L ${repoRoot.path} ${library.path}")
        if (proofModules.isNotEmpty()) println("and the proofs with: $proofsCommand")
        return true
    }
    val cli = ArendCli.find()
    if (cli == null) {
        println("\nThe arend CLI was not found, so the generated library and the proofs cannot be checked. ${ArendCli.HOW_TO_FIX}")
        return false
    }
    // Arend reports the errors of the modules it is asked for, not those of the libraries they import, and
    // a proof that uses a broken lemma would check. So each library is checked as a whole.
    val shared = arend(cli, File(repoRoot, "kotlin-shared").path)
    if (!shared.ok || shared.goals > 0) {
        println("\n" + shared.headline("Arend reported ${shared.errors} error(s) and ${shared.goals} goal(s) in kotlin-shared:"))
        shared.printFrom("[ERROR]", "[GOAL]")
        return false
    }
    println("\nTypechecking ${library.path} with ${cli.path}...")
    val generated = arend(cli, "-L", repoRoot.path, library.path)
    if (!generated.ok) {
        println(generated.headline("Arend reported ${generated.errors} error(s):"))
        generated.printFrom("[ERROR]")
        return false
    }
    println(
        "Arend: all $cases test cases hold" +
            (if (jvmOnly > 0) "; $jvmOnly JVM-only case(s) (\"arend\": false in tests.json) have no Arend test" else "") +
            (if (generated.goals > 0) "; ${generated.goals} obligations are open goals" else ""),
    )
    if (proofModules.isEmpty()) return true

    // Only the proofs of problems translated in this run: the others import modules that may be missing.
    println("Typechecking ${proofs.path} (${proofModules.joinToString()})...")
    val checked = arend(cli, "-L", repoRoot.path, "-L", library.parentFile.path, proofs.path, *proofModules.toTypedArray())
    if (!checked.ok || checked.goals > 0) {
        println(checked.headline("Arend reported ${checked.errors} error(s) and ${checked.goals} goal(s) in the proofs (check with: $proofsCommand):"))
        checked.printFrom("[ERROR]", "[GOAL]")
        return false
    }
    println("Arend: ${proofModules.size} proof module(s) check, without goals")
    if (checks == null) return true
    val checked2 = arend(cli, "-L", repoRoot.path, "-L", library.parentFile.path, checks.path)
    if (!checked2.ok || checked2.goals > 0) {
        println(checked2.headline("A proof does not prove the obligation it claims (check with: arend -L ${repoRoot.path} -L ${library.parentFile.path} ${checks.path}):"))
        checked2.printFrom("[ERROR]", "[GOAL]")
        return false
    }
    println("Arend: every claimed proof proves the obligation of the specification or of the generated goals")
    return true
}

private class ArendOutput(val lines: List<String>, val finished: Boolean) {
    val errors = lines.count { "[ERROR]" in it }
    val goals = lines.count { "[GOAL]" in it }
    val ok = finished && errors == 0 && lines.any { it.startsWith("--- Done") }

    /** [failure], or why the run was stopped if it did not finish. */
    fun headline(failure: String) = if (finished) failure else ArendCli.timeoutMessage

    fun printFrom(vararg markers: String) = lines.dropWhile { line -> markers.none { it in line } }.take(40).forEach(::println)
}

private fun arend(cli: File, vararg args: String): ArendOutput =
    ArendCli.run(cli, "--no-daemon", *args).let { ArendOutput(it.output, it.finished) }

private class Report(
    val problem: String,
    val summary: String,
    /** The cases that Arend checks. */
    val cases: Int = 0,
    /** The cases that are translated but have no Arend test (`"arend": false`). */
    val jvmOnly: Int = 0,
    val failed: Boolean = false,
    /** The problem's module in `samples/proofs`, if it has one and the problem was translated. */
    val proofModule: String? = null,
    /** The proofs that module claims. */
    val claims: List<Claim> = emptyList(),
    /** The problem's directory in the generated library's sources, if the run got as far as translating it. */
    val packageDir: String? = null,
)

private const val FUEL = 1000

private class SampleRun(val dir: File, val out: File, val arendSrc: File, val proofs: File) {
    private val name = dir.name
    private val source = KotlinSource.parse(File(dir, "Solution.kt"))
    private val packageName = source.packageFqName.asString()
    private val packageDir = packageName.replace('.', '/')

    fun run(): Report = try {
        val entry = Entry.find(source) ?: return Report(name, "skipped: no entry point found")
        @Suppress("UNCHECKED_CAST")
        val tests = Json.parse(File(dir, "tests.json").readText()) as List<Map<String, Any?>>
        val badFlag = tests.firstOrNull { it["arend"] != null && it["arend"] !is Boolean }
        if (badFlag != null) return Report(name, "failed: tests.json: \"arend\" of ${badFlag["name"]} must be true or false", failed = true)
        val jvmOnly = tests.count { it["arend"] == false }
        val harness = Harness(packageName, entry, tests).text()
        val kotlinDir = File(out, "kotlin/$name").apply { deleteRecursively(); mkdirs() }
        val harnessFile = File(kotlinDir, "Harness.kt").apply { writeText(harness) }

        val results = runOnJvm(harnessFile, tests.size)
        val mismatches = tests.indices.filter { i -> !matches(results[i], tests[i]) }
        val jvmNote = if (mismatches.isEmpty()) "" else "; JVM disagrees with tests.json on " +
            mismatches.joinToString { i -> "${tests[i]["name"]} (got ${results[i]}, expected ${tests[i]["expected"]})" }

        val spec = File(dir, "Spec.ard").takeIf { it.isFile }
        val (result, errors) = translate(listOfNotNull(File(dir, "Solution.kt"), harnessFile, spec), arendSrc)
        if (result !is ArendBackendPipelineArtifact) {
            Report(name, "not translated: ${errors.firstOrNull() ?: result.exitCode}$jvmNote", failed = mismatches.isNotEmpty(), packageDir = packageDir)
        } else {
            writeTests(entry, tests, results, result, arendSrc)
            val o = writeObligations(arendSrc)
            Report(
                name, "ok: ${tests.size} cases translated${if (jvmOnly > 0) ", $jvmOnly JVM-only" else ""}${o.summary()}$jvmNote",
                cases = tests.size - jvmOnly, jvmOnly = jvmOnly,
                failed = mismatches.isNotEmpty(), proofModule = o.proofModule, claims = o.claims, packageDir = packageDir,
            )
        }
    } catch (e: UnsupportedInput) {
        Report(name, "skipped: ${e.message}")
    }

    private fun runOnJvm(harnessFile: File, cases: Int): List<JvmResult> {
        val classes = File(out, "jvm/$name").apply { deleteRecursively(); mkdirs() }
        val stdlib = File(KotlinVersion::class.java.protectionDomain.codeSource.location.toURI())
        val code = K2JVMCompiler().exec(
            PrintStream(System.err), "-no-stdlib", "-no-reflect", "-cp", stdlib.path, "-d", classes.path,
            File(dir, "Solution.kt").path, harnessFile.path,
        )
        check(code == ExitCode.OK) { "kotlinc failed on $name" }
        URLClassLoader(arrayOf(classes.toURI().toURL()), javaClass.classLoader).use { loader ->
            val harness = loader.loadClass("$packageName.HarnessKt")
            return (1..cases).map { i ->
                try {
                    JvmResult.Value(harness.getMethod("case$i").invoke(null))
                } catch (e: InvocationTargetException) {
                    JvmResult.Threw(e.targetException.javaClass.simpleName)
                }
            }
        }
    }

    /** Compares a JVM result with `tests.json`, honouring its `comparison` and `mode` annotations. */
    private fun matches(r: JvmResult, test: Map<String, Any?>): Boolean {
        if (r !is JvmResult.Value) return false
        val expected = test["expected"]
        // Array results are compared inside the harness (see Harness), which returns a Boolean.
        if (expected is List<*> && r.value is Boolean) return r.value
        val actual = JsonShape.of(r.value)
        return when {
            test["mode"] == "count" -> actual is List<*> && JsonShape.equal(actual.size.toLong(), expected)
            (test["comparison"] as? String)?.startsWith("unordered") == true ->
                JsonShape.equal(JsonShape.canonical(actual), JsonShape.canonical(expected))
            else -> JsonShape.equal(actual, expected)
        }
    }

    /** Runs kt2ard on the solution, the harness and the specification; returns its result and the error messages. */
    private fun translate(inputs: List<File>, arendSrc: File): Pair<org.jetbrains.kotlin.cli.pipeline.PipelineArtifactWithExitCode, List<String>> {
        val arguments = K2JVMCompilerArguments().apply {
            freeArgs = inputs.map { it.path }
            destination = arendSrc.path
        }
        val errors = mutableListOf<String>()
        val collector = object : MessageCollector {
            override fun report(severity: CompilerMessageSeverity, message: String, location: CompilerMessageSourceLocation?) {
                if (severity.isError) errors += (location?.let { "${File(it.path).name}:${it.line}: " } ?: "") + message
            }
            override fun hasErrors() = errors.isNotEmpty()
            override fun clear() = errors.clear()
        }
        return Kt2Ard.compile(arguments, collector) to errors
    }

    private fun writeTests(entry: Entry, tests: List<Map<String, Any?>>, results: List<JvmResult>, translated: ArendBackendPipelineArtifact, arendSrc: File) {
        val modulePath = packageName.split('.')
        val text = buildString {
            appendLine("-- Generated by kt2ard samples from $name/tests.json. Do not edit.")
            appendLine("-- Each case states that the translated program computes what the JVM computed. They compare")
            appendLine("-- with `sameResult` rather than `=` so that a failing case reports quickly (see Kt.Run).")
            appendLine()
            for (m in listOf("Kt.Base", "Kt.Int32", "Kt.Pure", "Kt.Heap", "Kt.Strings", "Kt.Collections", "Kt.Run")) appendLine("\\import $m")
            appendLine("\\import ${(modulePath + "Harness").joinToString(".")}")
            // A case builds its input and calls the solution, so it is of tier 0 or 1 (a `Result`)
            // unless it works on heap objects, and then it is run from the empty heap.
            val harness = translated.modules.single { it.path == modulePath + "Harness" }
            tests.forEachIndexed { i, t ->
                appendLine()
                if (t["arend"] == false) {
                    appendLine("-- ${t["name"]}: JVM-only (\"arend\": false in tests.json), so no Arend test")
                    return@forEachIndexed
                }
                appendLine("-- ${t["name"]}")
                val eq = arendEquality(entry.resultType())
                val call = "case${i + 1} $FUEL"
                val tier = harness.tiers.getValue("case${i + 1}")
                val result = if (tier < 2) "($call)" else "(run ($call))"
                appendLine("\\func case${i + 1}-ok : sameResult $eq $result ${arendResult(entry.resultType(), results[i])} = true => idp")
            }
        }
        File(arendSrc, (modulePath + "Tests").joinToString("/") + ".ard").apply { parentFile.mkdirs() }.writeText(text)
    }

    private class Obligations(
        val statements: Int, val statementsProved: Int,
        val contracts: Int, val contractsProved: Int, val withGoals: Int,
        val proofModule: String?, val claims: List<Claim>,
    ) {
        fun summary(): String {
            val parts = mutableListOf<String>()
            if (statements > 0) parts += "statements: $statementsProved of $statements proved"
            if (contracts > 0) parts += "contracts: $contractsProved of $contracts proved, $withGoals with goals"
            return parts.joinToString("") { "; $it" }
        }
    }

    /**
     * The problem's obligations: its statements, the closed types (`\func name : \Type`) of its
     * specification `Spec.ard`, and its contracts, in the generated `SolutionGoals`. Those that the
     * problem's module in `samples/proofs` (`<package>.Proof`) does not prove become open goals in
     * `Obligations.ard`. An obligation counts as proved when that module defines a term of its type
     * (e.g. `\func statement-proof : statement => ...`) and, checked by `runArend`, typechecks
     * without goals.
     */
    private fun writeObligations(arendSrc: File): Obligations {
        val modulePath = packageName.split('.')
        fun module(name: String) = File(arendSrc, (modulePath + name).joinToString("/") + ".ard").takeIf { it.isFile }?.let { ArendSource(it.readText()) }
        // A statement is a closed type: a top-level `\func name : \Type => ...`.
        fun closedTypes(source: ArendSource?) = source?.definitions.orEmpty()
            .filter { it.topLevel && it.keyword in setOf("\\func", "\\sfunc") && it.signature == listOf(":", "\\Type") }.map { it.name }
        val statements = closedTypes(module("Spec"))
        val goalsModule = module("SolutionGoals")
        val contracts = closedTypes(goalsModule).filter { it.endsWith("-contract") || it.endsWith("-terminates") }
        val withGoals = goalsModule?.definitions.orEmpty().count { it.topLevel && it.keyword == "\\record" && it.name.endsWith("-goals") }
        val proofModule = modulePath + "Proof"
        val proof = File(proofs, "src/" + proofModule.joinToString("/") + ".ard").takeIf { it.isFile }?.let { ArendSource(it.readText()) }
        // A claim is a top-level definition without parameters whose type is the obligation, by its name.
        fun claim(name: String) = proof?.definitions?.firstOrNull { d ->
            d.topLevel && d.keyword in setOf("\\func", "\\lemma", "\\sfunc") && d.signature.size == 2 && d.signature[0] == ":" &&
                (d.signature[1] == name || d.signature[1].endsWith(".$name"))
        }?.name
        fun proved(name: String) = claim(name) != null
        val open = (statements.map { "Spec" to it } + contracts.map { "SolutionGoals" to it }).filter { !proved(it.second) }
        val file = File(arendSrc, (modulePath + "Obligations").joinToString("/") + ".ard")
        if (open.isEmpty()) {
            file.delete()
        } else {
            file.writeText(buildString {
                appendLine("-- Generated by kt2ard samples: the statements and contracts of $name that samples/proofs does not prove yet.")
                appendLine()
                appendLine("\\import ${(modulePath + "Solution").joinToString(".")}")
                for (m in open.map { it.first }.distinct()) appendLine("\\import ${(modulePath + m).joinToString(".")}")
                for ((_, c) in open) {
                    appendLine()
                    appendLine("\\func ${c.removeSuffix("-contract")}-open : $c => {?}")
                }
            })
        }
        val claims = statements.map { "Spec" to it }.plus(contracts.map { "SolutionGoals" to it }).mapNotNull { (m, o) ->
            claim(o)?.let { Claim((modulePath + m).joinToString("."), o, proofModule.joinToString("."), it) }
        }
        return Obligations(
            statements.size, statements.count(::proved), contracts.size, contracts.count(::proved), withGoals,
            proof?.let { proofModule.joinToString(".") }, claims,
        )
    }

    private fun elementType(type: String): String = type.removePrefix("List<").removeSuffix(">")

    private fun arendType(type: String): String = when {
        type.endsWith("?") -> "(Maybe ${arendType(type.dropLast(1))})"
        type.startsWith("List<") -> "(KList ${arendType(elementType(type))})"
        type == "String" -> "KString"
        type == "Int" -> "Int32"
        else -> throw UnsupportedInput("result type $type")
    }

    private fun arendResult(type: String, r: JvmResult): String = when (r) {
        is JvmResult.Threw -> "(rThrown ${r.exception})"
        is JvmResult.Value -> "(rOk ${arendValue(type, r.value)})"
    }

    private fun arendEquality(type: String): String = when {
        type.endsWith("?") -> "(eqMaybe ${arendEquality(type.dropLast(1))})"
        type == "Int" -> "ieq"
        type == "Boolean" -> "beq"
        type == "String" -> "sEq"
        type.startsWith("List<") -> "(listEq ${arendEquality(elementType(type))})"
        else -> throw UnsupportedInput("result type $type")
    }

    private fun arendValue(type: String, v: Any?): String = when {
        type.endsWith("?") -> if (v == null) "nothing" else "(just ${arendValue(type.dropLast(1), v)})"
        type == "Int" -> (v as Int).let { if (it >= 0) "$it" else "(neg32 ${-it.toLong()})" }
        type == "Boolean" -> if (v as Boolean) "true" else "false"
        type == "String" -> (v as String).map { "${it.code}" }.plus("nil").joinToString(" :: ", "(", " : KString)")
        type.startsWith("List<") -> (v as List<*>).map { arendValue(elementType(type), it) }.plus("nil").joinToString(" :: ", "(", " : ${arendType(type)})")
        else -> throw UnsupportedInput("result type $type")
    }
}

private sealed interface JvmResult {
    data class Value(val value: Any?) : JvmResult {
        override fun toString() = value.toString()
    }
    data class Threw(val exception: String) : JvmResult {
        override fun toString() = "throws $exception"
    }
}

private class UnsupportedInput(message: String) : Exception(message)

/** Harness helper for 018: a tree in LeetCode level order, without trailing nulls. */
private val LEVEL_ORDER = """

fun levelOrder(root: TreeNode?): List<Int?> {
    val out = ArrayList<Int?>()
    val queue = ArrayDeque<TreeNode?>()
    queue.addLast(root)
    while (queue.isNotEmpty()) {
        val n = queue.removeFirst()
        out.add(n?.`val`)
        if (n != null) { queue.addLast(n.left); queue.addLast(n.right) }
    }
    while (out.isNotEmpty() && out.last() == null) out.removeAt(out.size - 1)
    return out
}
"""

/** Harness helper for 013: the adjacency list of the graph reachable from a node, numbered by value. */
private val ADJACENCY = """

fun adjacency(start: Node?): List<List<Int>> {
    if (start == null) return emptyList()
    val byValue = HashMap<Int, Node>()
    val queue = ArrayDeque<Node>()
    queue.addLast(start)
    while (queue.isNotEmpty()) {
        val n = queue.removeFirst()
        if (byValue.containsKey(n.`val`)) continue
        byValue[n.`val`] = n
        for (m in n.neighbors) if (m != null) queue.addLast(m)
    }
    return (1..byValue.size).map { v -> byValue[v]!!.neighbors.map { it!!.`val` } }
}
"""

/** JVM values in the shape of parsed JSON, for comparing results with `tests.json`. */
private object JsonShape {
    fun of(v: Any?): Any? = when (v) {
        null, is String, is Boolean -> v
        is Int -> v.toLong()
        is Long -> v
        is Double -> v
        is Char -> v.toString()
        is IntArray -> v.map { it.toLong() }
        is CharArray -> v.map { it.toString() }
        is BooleanArray -> v.toList()
        is Array<*> -> v.map(::of)
        is Iterable<*> -> v.map(::of)
        else -> v.toString()
    }

    fun equal(a: Any?, b: Any?): Boolean = when {
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        a is List<*> && b is List<*> -> a.size == b.size && a.indices.all { equal(a[it], b[it]) }
        else -> a == b
    }

    /** Sorts every list, inner ones first, so that order-insensitive results compare equal. */
    fun canonical(v: Any?): Any? = if (v is List<*>) v.map(::canonical).sortedBy { it.toString() } else v
}

/** The function a problem's tests call: the first non-private member function of `class Solution`. */
private data class Entry(val function: String, val params: List<Pair<String, String>>, val returnType: String) {
    /**
     * Tree-node results are reported by their value, as `tests.json` does. Array results are
     * compared with the expected contents inside the harness, which then returns a `Boolean`.
     */
    fun resultType() = when {
        function == "<codec>" -> "List<Int?>"
        returnType == "TreeNode?" -> "Int?"
        returnType == "Node?" -> "List<List<Int>>"
        returnType == "IntArray" -> "Boolean"
        // A solution that works in place (025): the case returns its first argument afterwards.
        returnType == "Unit" -> params.first().second
        else -> returnType
    }

    companion object {
        fun find(source: KtFile): Entry? {
            val classes = source.declarations.filterIsInstance<KtClass>()
            // 018: the tests are serialize/deserialize round trips.
            if (classes.any { it.name == "Codec" }) return Entry("<codec>", listOf("root" to "TreeNode?"), "TreeNode?")
            val solution = classes.firstOrNull { it.name == "Solution" } ?: return null
            val f = solution.declarations.filterIsInstance<KtNamedFunction>().firstOrNull { !it.hasModifier(KtTokens.PRIVATE_KEYWORD) } ?: return null
            fun type(t: String) = t.replace(Regex("\\s+"), "")
            val params = f.valueParameters.map { p ->
                val t = p.typeReference ?: throw UnsupportedInput("parameter ${p.name} of ${f.name} has no type")
                p.name!! to type(t.text)
            }
            val returnType = when {
                f.typeReference != null -> type(f.typeReference!!.text)
                f.hasBlockBody() -> "Unit"
                else -> throw UnsupportedInput("${f.name} has an expression body without a declared return type")
            }
            return Entry(f.name!!, params, returnType)
        }
    }
}

/**
 * Kotlin sources parsed with the compiler's PSI, for reading declarations rather than matching text.
 * Only the parser is needed, which the K1 environment sets up most simply; nothing is analysed.
 */
@OptIn(CompilerConfiguration.Internals::class, org.jetbrains.kotlin.K1Deprecation::class)
private object KotlinSource {
    private val psi: KtPsiFactory by lazy {
        val configuration = CompilerConfiguration().apply { messageCollector = MessageCollector.NONE }
        val environment = KotlinCoreEnvironment.createForProduction(
            Disposer.newDisposable("samples"), configuration, EnvironmentConfigFiles.JVM_CONFIG_FILES,
        )
        KtPsiFactory(environment.project, markGenerated = false)
    }

    fun parse(file: File): KtFile = psi.createFile(file.name, file.readText())
}

/** `Harness.kt`: one function `caseN()` per test, building its input with plain Kotlin. */
private class Harness(val packageName: String, val entry: Entry, val tests: List<Map<String, Any?>>) {
    fun text(): String = buildString {
        appendLine("// Generated by kt2ard samples from tests.json. Do not edit.")
        appendLine("package $packageName")
        tests.forEachIndexed { i, t ->
            appendLine()
            appendLine("// ${t["name"]}")
            @Suppress("UNCHECKED_CAST")
            val input = t["input"] as Map<String, Any?>
            val stmts = mutableListOf<String>()
            val nodesByValue = mutableMapOf<Long, String>()
            val args = entry.params.map { (n, type) ->
                // 013 names its input after the graph, not the parameter.
                val value = if (type == "Node?" && n !in input) input["adjList"] else input[n]
                if (value == null && n !in input && type != "Node?") throw UnsupportedInput("tests.json has no input '$n'")
                encode(type, value, stmts, nodesByValue, "n${n}_")
            }
            val call = if (entry.function == "<codec>") "Codec().deserialize(Codec().serialize(${args[0]}))"
                else "Solution().${entry.function}(${args.joinToString(", ")})"
            val result = when {
                entry.function == "<codec>" -> "levelOrder($call)"
                entry.returnType == "Node?" -> "adjacency($call)"
                entry.returnType == "Unit" -> {
                    stmts += "val a0 = ${args[0]}"
                    stmts += call.replaceFirst("(${args[0]}", "(a0")
                    "a0"
                }
                entry.returnType == "TreeNode?" -> "$call?.`val`"
                entry.returnType == "IntArray" -> {
                    val expected = t["expected"] as List<*>
                    stmts += "val r = $call"
                    (listOf("r.size == ${expected.size}") + expected.mapIndexed { j, v -> "r[$j] == $v" }).joinToString(" && ")
                }
                else -> call
            }
            appendLine("fun case${i + 1}(): ${entry.resultType()} {")
            for (s in stmts) appendLine("    $s")
            appendLine("    return $result")
            appendLine("}")
        }
        if (entry.function == "<codec>") append(LEVEL_ORDER)
        if (entry.returnType == "Node?") append(ADJACENCY)
    }

    private fun encode(type: String, v: Any?, stmts: MutableList<String>, nodes: MutableMap<Long, String>, prefix: String): String = when (type) {
        "Int" -> (v as Long).toString()
        "Boolean" -> v.toString()
        "IntArray" -> (v as List<*>).joinToString(", ", "intArrayOf(", ")") { (it as Long).toString() }
        "String" -> kotlinString(v as String)
        "Array<String>" -> (v as List<*>).joinToString(", ", "arrayOf(", ")") { kotlinString(it as String) }
        "List<String>" -> (v as List<*>).joinToString(", ", "listOf(", ")") { kotlinString(it as String) }
        "CharArray" -> chars(v)
        "Array<IntArray>" -> (v as List<*>).joinToString(", ", "arrayOf(", ")") { encode("IntArray", it, stmts, nodes, prefix) }
        "Array<CharArray>" -> (v as List<*>).joinToString(", ", "arrayOf(", ")") { chars(it) }
        "Node?" -> graph(v as List<*>, stmts)
        "TreeNode?" -> when (v) {
            is List<*> -> tree(v, stmts, nodes, prefix)
            // A node of the tree built earlier, named by its value (017's `p` and `q`).
            is Long -> nodes[v] ?: throw UnsupportedInput("no tree node with value $v")
            null -> "null"
            else -> throw UnsupportedInput("tree input $v")
        }
        else -> throw UnsupportedInput("input type $type")
    }

    private fun kotlinString(t: String) =
        "\"" + t.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\""

    /** A `CharArray` from a string or a list of one-character strings (the grids use both). */
    private fun chars(v: Any?): String {
        val cs = when (v) {
            is String -> v.toList()
            is List<*> -> v.map { (it as String).single() }
            else -> throw UnsupportedInput("char array input $v")
        }
        return cs.joinToString(", ", "charArrayOf(", ")") { "'" + (if (it == '\'' || it == '\\') "\\$it" else "$it") + "'" }
    }

    /** 013: nodes numbered from 1, connected as the adjacency list says; the input is node 1. */
    private fun graph(adj: List<*>, stmts: MutableList<String>): String {
        if (adj.isEmpty()) return "null"
        adj.indices.forEach { stmts += "val g${it + 1} = Node(${it + 1})" }
        adj.forEachIndexed { i, ns -> (ns as List<*>).forEach { stmts += "g${i + 1}.neighbors.add(g$it)" } }
        return "g1"
    }

    /**
     * Builds a LeetCode level-order tree from the leaves up, with the constructor of the value class
     * `TreeNode(val, left, right)`. Nodes are named in level order; [nodes] maps a value to the first
     * node with it, for inputs that name a node of the tree (017's `p` and `q`).
     */
    private fun tree(values: List<*>, stmts: MutableList<String>, nodes: MutableMap<Long, String>, prefix: String): String {
        if (values.isEmpty() || values[0] == null) return "null"
        class Node(val value: Long, var left: Int = -1, var right: Int = -1)
        val tree = mutableListOf(Node(values[0] as Long))
        val queue = ArrayDeque(listOf(0))
        var i = 1
        while (queue.isNotEmpty() && i < values.size) {
            val parent = queue.removeFirst()
            for (side in 0..1) {
                if (i >= values.size) break
                val v = values[i++] ?: continue
                tree += Node(v as Long)
                if (side == 0) tree[parent].left = tree.lastIndex else tree[parent].right = tree.lastIndex
                queue.addLast(tree.lastIndex)
            }
        }
        fun name(k: Int) = if (k < 0) "null" else "$prefix$k"
        // A child comes after its parent in level order, so building backwards has children first.
        for (k in tree.indices.reversed()) stmts += "val ${name(k)} = TreeNode(${tree[k].value}, ${name(tree[k].left)}, ${name(tree[k].right)})"
        tree.forEachIndexed { k, n -> nodes.putIfAbsent(n.value, name(k)) }
        return name(0)
    }
}
