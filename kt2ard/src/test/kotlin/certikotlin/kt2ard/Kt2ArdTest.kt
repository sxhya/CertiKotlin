package certikotlin.kt2ard

import certikotlin.kt2ard.pipeline.ArendBackendPipelineArtifact
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.pipeline.PipelineArtifactWithExitCode
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class Kt2ArdTest {
    @TempDir
    lateinit var tmp: File

    private val out: File get() = tmp.resolve("out")

    private val counter = """
        package demo.counter

        class Counter(var count: Int) {
            fun increment(by: Int): Int {
                count += by
                return count
            }
        }

        fun sumTo(n: Int): Int {
            var s = 0
            for (i in 1..n) {
                if (i % 3 == 0) continue
                s += i
            }
            return s
        }
    """

    @Test
    fun `generates one Arend module per Kotlin file, with a func per function and a module per class`() {
        val (result, messages) = compile(kotlinFile("src/Counter.kt", counter))

        val module = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.single()
        assertEquals(listOf("demo", "counter", "Counter"), module.path)
        val text = module.text
        for (expected in listOf(
            "\\import Kt.Control",
            "\\func sumTo (fuel : Nat) (n : Int32) : KM Int32 \\elim fuel",
            "forProgression {Int32} {Int32} fuel 1 (ile 1 n) n 1 s",
            "imod i 3 >>= (\\lam t =>",
            "\\module Counter \\where {",
            "\\func new (fuel : Nat) (count : Int32) : KM Ref \\elim fuel",
            "setField cInt this 0 count",
            "\\func increment (fuel : Nat) (this : Ref) (by : Int32) : KM Int32 \\elim fuel",
        )) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
        assertEquals(text, out.resolve("demo/counter/Counter.ard").readText())
    }

    @Test
    fun `turns preconditions and postconditions into a contract obligation`() {
        val source = kotlinFile(
            "Double.kt",
            """
            @file:ArendDefinitions(${"\"\"\""}\func twiceZ (x : Int) : Int => x +Z x${"\"\"\""})
            package demo

            import certikotlin.spec.*

            fun double(x: Int): Int {
                preconditions(${"\"\"\""}between (-1000) 1000 x${"\"\"\""})
                postconditions(${"\"\"\""}toZ result = twiceZ (toZ x)${"\"\"\""}, "heap' = heap")
                return x + x
            }
            """,
        )

        val (result, messages) = compile(source)

        val text = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.single().text
        for (expected in listOf(
            "\\import Kt.Spec",
            "\\func twiceZ (x : Int) : Int => x +Z x",
            "\\func double (fuel : Nat) (x : Int32) : KM Int32 \\elim fuel",
            "| suc fuel => pure {Int32} (iadd x x)",
            "\\func double-contract (fuel : Nat) (x : Int32) (heap : Heap)",
            "(pre1 : (between (-1000) 1000 x))",
            "(returns : double fuel x heap = ok result heap')",
            ": \\Sigma (toZ result = twiceZ (toZ x)) (heap' = heap)",
            "=> {?}",
        )) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
    }

    @Test
    fun `rejects a specification that is not at the start of the function body`() {
        val source = kotlinFile(
            "Late.kt",
            """
            import certikotlin.spec.*

            fun f(x: Int): Int {
                val y = x + 1
                postconditions("true")
                return y
            }
            """,
        )

        val (result, messages) = compile(source)

        assertEquals(ExitCode.COMPILATION_ERROR, result.exitCode)
        assertTrue(messages.any { "must be the first statements of a function body" in it }, messages.joinToString("\n"))
    }

    @Test
    fun `stops with a compilation error and writes nothing when the Kotlin code does not compile`() {
        val (result, messages) = compile(kotlinFile("Broken.kt", "fun f(): Int = \"not an int\""))

        assertEquals(ExitCode.COMPILATION_ERROR, result.exitCode)
        assertTrue(messages.any { it.contains("mismatch", ignoreCase = true) }, messages.joinToString("\n"))
        assertNoOutput()
    }

    @Test
    fun `reports a construct outside the subset at its position and writes nothing`() {
        val (result, messages) = compile(kotlinFile("Strings.kt", "fun len(s: String): Int = s.length"))

        assertEquals(ExitCode.COMPILATION_ERROR, result.exitCode)
        assertTrue(messages.any { "kt2ard: type kotlin.String is not in the subset yet" in it }, messages.joinToString("\n"))
        assertNoOutput()
    }

    @Test
    fun `rejects two Kotlin files that would generate the same Arend module`() {
        val (result, messages) = compile(kotlinFile("a/Same.kt", "package p\nfun a() {}"), kotlinFile("b/Same.kt", "package p\nfun b() {}"))

        assertEquals(ExitCode.COMPILATION_ERROR, result.exitCode)
        assertTrue(messages.any { "'p.Same'" in it }, messages.joinToString("\n"))
        assertNoOutput()
    }

    @Test
    fun `translates the supported samples and reports the rest without crashing`() {
        val supported = setOf("004", "005", "009", "016", "017", "019", "030")
        val samples = File(System.getProperty("certikotlin.samples")).listFiles { d -> d.resolve("Solution.kt").isFile }!!.sorted()
        assertEquals(30, samples.size)
        for (dir in samples) {
            val (result, messages) = compile(dir.resolve("Solution.kt"))
            if (dir.name.take(3) in supported) {
                assertEquals(ExitCode.OK, result.exitCode, "${dir.name}: ${messages.joinToString("\n")}")
            } else {
                assertEquals(ExitCode.COMPILATION_ERROR, result.exitCode, dir.name)
                assertTrue(messages.any { "kt2ard:" in it }, "${dir.name}: ${messages.joinToString("\n")}")
            }
        }
    }

    @Test
    fun `generated Arend typechecks against kotlin-shared`() {
        val arend = listOf("/usr/bin/arend", "/usr/local/bin/arend").map(::File).firstOrNull { it.canExecute() }
        assumeTrue(arend != null, "the arend CLI is not installed")
        val (result, messages) = compile(kotlinFile("src/Counter.kt", counter))
        assertEquals(ExitCode.OK, result.exitCode, messages.joinToString("\n"))

        val library = tmp.resolve("lib").apply { mkdirs() }
        out.copyRecursively(library.resolve("src"))
        library.resolve("arend.yaml").writeText("langVersion: 1.13\nversion: 0.1\nsourcesDir: src\ndependencies: [kotlin-shared]\n")
        val repo = File(System.getProperty("certikotlin.samples")).parentFile.parentFile
        val process = ProcessBuilder(arend!!.path, "--no-daemon", "-L", repo.path, library.path).redirectErrorStream(true).start()
        val finished = process.waitFor(5, TimeUnit.MINUTES)
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(finished, "arend did not finish")
        assertTrue("--- Done" in output && "[ERROR]" !in output && "[✗]" !in output, output)
    }

    private fun assertNoOutput() = assertTrue(!out.exists() || out.walk().none { it.isFile })

    private fun kotlinFile(relativePath: String, text: String): File =
        tmp.resolve("src").resolve(relativePath).apply {
            parentFile.mkdirs()
            writeText(text.trimIndent())
        }

    private fun compile(vararg sources: File): Pair<PipelineArtifactWithExitCode, List<String>> {
        val arguments = K2JVMCompilerArguments().apply {
            freeArgs = sources.map { it.path }
            destination = out.path
        }
        val collector = CollectingMessageCollector()
        val result = Kt2Ard.compile(arguments, collector)
        return result to collector.messages
    }

    private class CollectingMessageCollector : MessageCollector {
        private val reported = mutableListOf<Pair<CompilerMessageSeverity, String>>()
        val messages: List<String> get() = reported.map { (severity, message) -> "$severity: $message" }

        override fun report(severity: CompilerMessageSeverity, message: String, location: CompilerMessageSourceLocation?) {
            reported += severity to message
        }

        override fun hasErrors(): Boolean = reported.any { it.first.isError }

        override fun clear() = reported.clear()
    }
}
