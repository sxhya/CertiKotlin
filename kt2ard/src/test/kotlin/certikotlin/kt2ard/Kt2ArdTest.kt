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
            // sumTo changes nothing: tier 0, a function of values to a `Result`.
            "-- sumTo: tier 0 (changes nothing)",
            "\\func sumTo (fuel : Nat) (n : Int32) : Result Int32 \\elim fuel",
            "forProgressionR {Int32} {Int32} fuel 1 (ile 1 n) n 1 s",
            "imodR i 3 >>=R (\\lam t =>",
            // Counter has a `var`, so its instances live in the heap, and increment is of tier 2.
            "\\module Counter \\where {",
            "\\func new (fuel : Nat) (count : Int32) : KM Ref \\elim fuel",
            "setField cInt this 0 count",
            "-- Counter.increment: tier 2 (may change this)",
            "\\func increment (fuel : Nat) (this : Ref) (by : Int32) : KM Int32 \\elim fuel",
        )) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
        assertEquals(text, out.resolve("demo/counter/Counter.ard").readText())
    }

    @Test
    fun `turns preconditions and postconditions into a contract, goals and its proof from them`() {
        val source = kotlinFile(
            "Double.kt",
            """
            @file:ArendDefinitions(${"\"\"\""}\func twiceZ (x : Int) : Int => x +Z x${"\"\"\""})
            package demo

            import certikotlin.spec.*

            fun double(x: Int): Int {
                preconditions(${"\"\"\""}between (-1000) 1000 x${"\"\"\""})
                postconditions(${"\"\"\""}toZ result = twiceZ (toZ x)${"\"\"\""})
                return x + x
            }
            """,
        )

        val (result, messages) = compile(source)

        val text = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.single().text
        for (expected in listOf(
            "\\import Kt.Spec",
            "\\func twiceZ (x : Int) : Int => x +Z x",
            // A function of tier 0 is a function of values: its specification has no heap.
            "\\func double (fuel : Nat) (x : Int32) : Result Int32 \\elim fuel",
            "| suc fuel => pureR {Int32} (iadd x x)",
            "\\func double-pre (x : Int32) : \\Type =>\n  between (-1000) 1000 x",
            "\\func double-post (x : Int32) (result : Int32) : \\Type =>\n  toZ result = twiceZ (toZ x)",
            "\\func double-contract : \\Type =>",
            "\\Pi (fuel : Nat) (x : Int32)\n      (pre : double-pre x)",
            "{result : Int32}\n      (returns : double fuel x = rOk result)",
            "-> double-post x result",
            "\\record double-goals\n  | ret9 : \\Pi {x : Int32} (pre : double-pre x)\n      -> double-post x (iadd x x)",
            "\\func double-sound (goals : double-goals) (fuel : Nat) (x : Int32) (pre : double-pre x)",
        )) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
        assertTrue("double-frame" !in text, "a function without a heap needs no frame lemma:\n$text")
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
    fun `generated goals prove the contract of a recursive function over the heap`() {
        val arend = arendCli()
        assumeTrue(arend != null, "the arend CLI is not installed")
        val source = kotlinFile(
            "src/List.kt",
            """
            package demo.list

            import certikotlin.spec.*

            class Node(var value: Int) {
                var next: Node? = null
            }

            fun length(n: Node?): Int {
                postconditions("heap' = heap")
                if (n == null) return 0
                return length(n.next) + 1
            }
            """,
        )
        val (result, messages) = compile(source)
        val text = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.single().text
        for (expected in listOf(
            "| ret11 : \\Pi {n : Maybe Ref} {heap : Heap} (c11 : isNothing n = true)\n      -> length-post n heap 0 heap",
            "{n! : Ref} (n!-is : n = just n!)",
            "{r12 : Int32} (r12-post : length-post (refField heap n! 1) heap r12 heap)\n      -> length-post n heap (iadd r12 1) heap",
        )) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
        // The goals are `heap = heap`; with them, `length-sound` must prove the contract.
        val proof = out.resolve("demo/list/Proof.ard")
        proof.writeText(
            """
            \import Kt.Base
            \import Kt.Heap
            \import Kt.Spec
            \import demo.list.List

            \func goals : length-goals \cowith
              | ret11 _ => idp
              | ret12 _ _ _ => idp

            \func proof : length-contract => length-sound goals
            """.trimIndent(),
        )
        assertArendAccepts(arend!!)
    }

    private val tiers = """
        package demo

        class TreeNode(val `val`: Int, val left: TreeNode?, val right: TreeNode?)

        class Counter(var count: Int) {
            fun bump(): Int { count += 1; return count }
        }

        fun sumTree(t: TreeNode?): Int {
            if (t == null) return 0
            return t.`val` + sumTree(t.left) + sumTree(t.right)
        }

        fun total(xs: IntArray): Int {
            var s = 0
            for (i in xs.indices) s += xs[i]
            return s
        }

        fun fill(xs: IntArray, v: Int) {
            for (i in xs.indices) xs[i] = v
        }

        fun filled(n: Int, v: Int): IntArray {
            val a = IntArray(n)
            fill(a, v)
            val s = total(a)
            a[0] = s
            return a
        }

        fun useCounter(): Int {
            val c = Counter(5)
            c.bump()
            return c.bump()
        }

        fun main0(): Int {
            val t = TreeNode(1, TreeNode(2, null, null), TreeNode(3, null, null))
            val a = filled(3, 4)
            return sumTree(t) + a[0] + total(intArrayOf(1, 2)) + useCounter()
        }
    """

    @Test
    fun `translates each function by its effect tier and value classes as data types`() {
        val (result, messages) = compile(kotlinFile("src/demo/Tiers.kt", tiers))
        val text = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.single().text
        for (expected in listOf(
            // TreeNode's fields are vals set by its constructor: a value class.
            "\\data TreeNode | mkTreeNode (val : Int32) (left : Maybe TreeNode) (right : Maybe TreeNode)",
            "\\func left (this : TreeNode) : Maybe TreeNode \\elim this\n      | mkTreeNode _ x _ => x",
            "mkTreeNode 1 (just (mkTreeNode 2 nothing nothing)) (just (mkTreeNode 3 nothing nothing))",
            // Tier 0: values in, `Result` out; arrays are `Arr` values.
            "-- sumTree: tier 0 (changes nothing)",
            "\\func sumTree (fuel : Nat) (t : Maybe TreeNode) : Result Int32 \\elim fuel",
            "sumTree fuel (TreeNode.left t'2) >>=R (\\lam t'3 =>",
            "\\func total (fuel : Nat) (xs : Arr Int32) : Result Int32 \\elim fuel",
            "aGet xs i >>=R (\\lam t =>",
            "total fuel (aOf {Int32} 0 (1 :: 2 :: nil))",
            // Tier 2: changes its argument, so it takes a heap reference.
            "-- fill: tier 2 (may change xs)",
            "\\func fill (fuel : Nat) (xs : Ref) (v : Int32) : KM (\\Sigma) \\elim fuel",
            // Tier 1: changes only what it allocates, on a private heap; calls tier 0 with a frozen array.
            "-- filled: tier 1 (changes only arrays and objects it allocates)",
            "\\func filled (fuel : Nat) (n : Int32) (v : Int32) : Result (Arr Int32) \\elim fuel",
            "runLocal (",
            "fill fuel a v >>= (\\lam t'1 =>",
            "freeze cInt 0 a >>= (\\lam t'2 =>",
            "liftR (total fuel t'2)",
            "-- useCounter: tier 1 (changes only arrays and objects it allocates)",
            "-- Counter.bump: tier 2 (may change this)",
        )) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
        val arend = arendCli()
        assumeTrue(arend != null, "the arend CLI is not installed")
        // The tiers call each other: main0 (0) -> filled (1) -> fill (2), total (0); useCounter (1) -> bump (2).
        out.resolve("demo/Check.ard").writeText(
            """
            \import Kt.Base
            \import Kt.Int32
            \import Kt.Pure
            \import Kt.Run
            \import demo.Tiers

            \func main-ok : sameResult ieq (main0 100) (rOk 28) = true => idp
            \func filled-ok : sameResult ieq (filled 100 3 4 >>=R (\lam a => aGet a 0)) (rOk 12) = true => idp
            \func out-of-bounds : sameResult ieq (filled 100 3 4 >>=R (\lam a => aGet a 3)) (rThrown ArrayIndexOutOfBoundsException) = true => idp
            """.trimIndent(),
        )
        assertArendAccepts(arend!!)
    }

    @Test
    fun `generated goals prove the contract of a recursive function over a value class`() {
        val arend = arendCli()
        assumeTrue(arend != null, "the arend CLI is not installed")
        val source = kotlinFile(
            "src/Size.kt",
            """
            @file:ArendDefinitions(${"\"\"\""}
            \func size (n : Maybe Node) : Int32 \elim n
              | nothing => 0
              | just (mkNode _ t) => iadd (size t) 1
            ${"\"\"\""})
            package demo.size

            import certikotlin.spec.*

            class Node(val value: Int, val next: Node?)

            fun length(n: Node?): Int {
                postconditions("result = size n")
                if (n == null) return 0
                return length(n.next) + 1
            }
            """,
        )
        val (result, messages) = compile(source)
        val text = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.single().text
        for (expected in listOf(
            "| ret14 : \\Pi {n : Maybe Node} (c14 : isNothing n = true)\n      -> length-post n 0",
            "{n! : Node} (n!-is : n = just n!)",
            "{r15 : Int32} (r15-post : length-post (Node.next n!) r15)\n      -> length-post n (iadd r15 1)",
        )) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
        out.resolve("demo/size/Proof.ard").writeText(
            """
            \import Kt.Base
            \import Kt.Int32
            \import Kt.Lemmas
            \import demo.size.Size

            \func is-nothing {m : Maybe Node} (c : isNothing m = true) : m = nothing \elim m
              | nothing => idp
              | just _ => absurd (false/=true c)

            \func size-node (m : Node) : iadd (size (Node.next m)) 1 = size (just m) \elim m
              | mkNode _ t => idp

            \func goals : length-goals \cowith
              | ret14 c => pmap size (inv (is-nothing c))
              | ret15 _ q post => pmap (\lam z => iadd z 1) post *> size-node _ *> pmap size (inv q)

            \func proof : length-contract => length-sound goals
            """.trimIndent(),
        )
        assertArendAccepts(arend!!)
    }

    @Test
    fun `rejects == on instances of value classes, which have no identity`() {
        val (result, messages) = compile(kotlinFile("Same.kt", "class P(val x: Int)\nfun same(a: P, b: P): Boolean = a == b"))

        assertEquals(ExitCode.COMPILATION_ERROR, result.exitCode)
        assertTrue(messages.any { "compares references" in it }, messages.joinToString("\n"))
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
        val arend = arendCli()
        assumeTrue(arend != null, "the arend CLI is not installed")
        val (result, messages) = compile(kotlinFile("src/Counter.kt", counter))
        assertEquals(ExitCode.OK, result.exitCode, messages.joinToString("\n"))
        assertArendAccepts(arend!!)
    }

    private fun arendCli(): File? = listOf("/usr/bin/arend", "/usr/local/bin/arend").map(::File).firstOrNull { it.canExecute() }

    /** Typechecks the generated modules in [out], as a library depending on kotlin-shared. */
    private fun assertArendAccepts(arend: File) {
        val library = tmp.resolve("lib").apply { mkdirs() }
        out.copyRecursively(library.resolve("src"))
        library.resolve("arend.yaml").writeText("langVersion: 1.13\nversion: 0.1\nsourcesDir: src\ndependencies: [kotlin-shared]\n")
        val repo = File(System.getProperty("certikotlin.samples")).parentFile.parentFile
        val process = ProcessBuilder(arend.path, "--no-daemon", "-L", repo.path, library.path).redirectErrorStream(true).start()
        val finished = process.waitFor(5, TimeUnit.MINUTES)
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(finished, "arend did not finish")
        assertTrue("--- Done" in output && "[ERROR]" !in output && "[GOAL]" !in output && "[✗]" !in output, output)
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
