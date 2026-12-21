package certikotlin.kt2ard

import certikotlin.kt2ard.pipeline.ArendBackendPipelineArtifact
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.pipeline.PipelineArtifactWithExitCode
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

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
    fun `a specification gives a function a view, a contract, goals and the proof of the contract from them`() {
        val source = kotlinFile(
            "src/demo/Double.kt",
            """
            package demo

            fun double(x: Int): Int {
                return x + x
            }
            """,
        )
        val spec = kotlinFile(
            "src/demo/DoubleSpec.ard",
            """
            \import Kt.Base
            \import Kt.Int32
            \import Kt.Spec
            \import demo.Double

            \func twiceZ (x : Int) : Int => x +Z x
            \func double-pre (x : Int32) : \Type => between (-1000) 1000 x
            \func double-post (x : Int32) (result : Int32) : \Type => toZ result = twiceZ (toZ x)
            """,
        )

        val (result, messages) = compile(source, spec)

        val modules = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.associate { it.name to it.text }
        assertEquals(setOf("demo.Double", "demo.DoubleSpec", "demo.DoubleGoals"), modules.keys)
        // The code, with the view through which specifications see it.
        val code = modules.getValue("demo.Double")
        for (expected in listOf(
            "\\func double (fuel : Nat) (x : Int32) : Result Int32 \\elim fuel",
            "| suc fuel => pureR {Int32} (iadd x x)",
            "\\func double-returns-in (fuel : Nat) (x : Int32) (result : Int32) : \\Type =>\n  double fuel x = rOk result",
            "-- `double(x)` returns `result` (given enough fuel).\n\\func double-returns (x : Int32) (result : Int32) : \\Type =>\n  \\Sigma (fuel : Nat) (double-returns-in fuel x result)",
        )) {
            assertTrue(expected in code, "missing `$expected` in:\n$code")
        }
        assertTrue("double-frame" !in code, "a function without a heap needs no frame lemma:\n$code")
        // The specification is copied as it is, next to the code.
        assertEquals(spec.readText(), modules.getValue("demo.DoubleSpec"))
        // The contract, its goals and the proof of the contract from them.
        val goals = modules.getValue("demo.DoubleGoals")
        for (expected in listOf(
            "\\import demo.Double\n\\import demo.DoubleSpec",
            "\\func double-contract : \\Type =>\n  \\Pi (x : Int32)\n      (pre : double-pre x)\n      {result : Int32}\n      (returns : double-returns x result)\n  -> double-post x result",
            "\\record double-goals\n  | ret4 : \\Pi {x : Int32} (pre : double-pre x)\n      -> double-post x (iadd x x)",
            "\\func double-sound-fuel (goals : double-goals) (fuel : Nat) (x : Int32) (pre : double-pre x)",
            "\\func double-sound (goals : double-goals)\n  (x : Int32)\n  (pre : double-pre x)",
            "  => double-sound-fuel goals returns.1 x pre returns.2",
        )) {
            assertTrue(expected in goals, "missing `$expected` in:\n$goals")
        }
        val arend = arendCli()
        assertArendAccepts(arend)
    }

    @Test
    fun `rejects a specification that imports the generated module of no Kotlin file`() {
        val source = kotlinFile("src/demo/F.kt", "package demo\nfun f(x: Int): Int = x")
        val spec = kotlinFile("src/demo/FSpec.ard", "\\import Kt.Base\n\\func f-post (x : Int32) (result : Int32) : \\Type => result = x\n")

        val (result, messages) = compile(source, spec)

        assertEquals(ExitCode.COMPILATION_ERROR, result.exitCode)
        assertTrue(messages.any { "must import the module kt2ard generates" in it && "demo.F" in it }, messages.joinToString("\n"))
        assertNoOutput()
    }

    @Test
    fun `warns about a postcondition that names no function`() {
        val source = kotlinFile("src/demo/G.kt", "package demo\nfun g(x: Int): Int = x")
        val spec = kotlinFile("src/demo/GSpec.ard", "\\import demo.G\n\\func h-post (x : Int32) (result : Int32) : \\Type => result = x\n")

        val (result, messages) = compile(source, spec)

        assertEquals(ExitCode.OK, result.exitCode, messages.joinToString("\n"))
        assertTrue(messages.any { "defines h-post, but G.kt has no function h" in it }, messages.joinToString("\n"))
        // Without contracts there is no goals module, but the code still gets its views.
        val modules = assertIs<ArendBackendPipelineArtifact>(result).modules.map { it.name }
        assertEquals(listOf("demo.G", "demo.GSpec"), modules)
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
    fun `generated goals prove the contract of a recursive function over the heap, inlining a helper`() {
        val arend = arendCli()
        val source = kotlinFile(
            "src/List.kt",
            """
            package demo.list

            class Node(var value: Int) {
                var next: Node? = null
            }

            fun nextOf(n: Node): Node? = n.next

            fun length(n: Node?): Int {
                if (n == null) return 0
                return length(nextOf(n)) + 1
            }
            """,
        )
        val spec = kotlinFile(
            "src/ListSpec.ard",
            """
            \import Kt.Base
            \import Kt.Int32
            \import Kt.Heap
            \import demo.list.List

            \func length-post (n : Maybe Ref) (heap : Heap) (result : Int32) (heap' : Heap) : \Type => heap' = heap
            """,
        )
        val (result, messages) = compile(source, spec)
        val modules = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.associate { it.name to it.text }
        val code = modules.getValue("demo.list.List")
        assertTrue("\\func nextOf-frame (fuel : Nat) (n : Ref) (heap : Heap)" in code, code)
        val text = modules.getValue("demo.list.ListGoals")
        for (expected in listOf(
            "| ret10 : \\Pi {n : Maybe Ref} {heap : Heap} (c10 : isNothing n = true)\n      -> length-post n heap 0 heap",
            // nextOf has no contract, so it is inlined: its field read is part of the path.
            "{n! : Ref} (n!-is : n = just n!)\n      {r11'1 : Int32} (r11'1-post : length-post (refField heap n! 1) heap r11'1 heap)\n      -> length-post n heap (iadd r11'1 1) heap",
            "\\case fuel \\as n'1, call11 : nextOf n'1 n! heap = ok r11 h11 \\with {",
            "\\let e'4 => getRef-step e'3 \\in\n                    \\let e'5 => bind-inline e'1 call11 e'4 \\in",
        )) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
        // The goals are `heap = heap`; with them, `length-sound` must prove the contract.
        out.resolve("demo/list/Proof.ard").writeText(
            """
            \import Kt.Base
            \import Kt.Heap
            \import demo.list.List
            \import demo.list.ListSpec
            \import demo.list.ListGoals

            \func goals : length-goals \cowith
              | ret10 _ => idp
              | ret11 _ _ _ => idp

            \func proof : length-contract => length-sound goals
            """.trimIndent(),
        )
        assertArendAccepts(arend)
    }

    @Test
    fun `inlines a call to a function without a contract into the goals of its caller`() {
        val arend = arendCli()
        val source = kotlinFile(
            "src/Inline.kt",
            """
            package demo.inline

            class Node(val value: Int, val next: Node?)

            fun orElse(a: Node?, b: Node?): Node? {
                if (a != null) return a
                return b
            }

            fun last(n: Node?): Node? {
                if (n == null) return null
                return orElse(last(n.next), n)
            }
            """,
        )
        val spec = kotlinFile(
            "src/InlineSpec.ard",
            """
            \import Kt.Base
            \import demo.inline.Inline

            \func pick (found : Maybe Node) (here : Node) : Maybe Node \elim found
              | nothing => just here
              | just x => just x

            \func lastNode (n : Maybe Node) : Maybe Node \elim n
              | nothing => nothing
              | just (mkNode v t) => pick (lastNode t) (mkNode v t)

            \func last-post (n : Maybe Node) (result : Maybe Node) : \Type => result = lastNode n
            """,
        )
        val (result, messages) = compile(source, spec)
        val text = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.single { it.name == "demo.inline.InlineGoals" }.text
        // Each return of orElse continues the path of last; orElse's condition (line 6) is on it.
        for (expected in listOf(
            "(c6 : not (isNothing r12) = true)\n      {r12! : Node} (r12!-is : r12 = just r12!)\n      -> last-post n (just r12!)",
            "(c6 : not (isNothing r12) = false)\n      -> last-post n (just n!)",
        )) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
        assertTrue("orElse-contract" !in text && "orElse-c" !in text, text)
        out.resolve("demo/inline/Proof.ard").writeText(
            """
            \import Kt.Base
            \import Kt.Lemmas
            \import demo.inline.Inline
            \import demo.inline.InlineSpec
            \import demo.inline.InlineGoals

            \func is-nothing {m : Maybe Node} (c : isNothing m = true) : m = nothing \elim m
              | nothing => idp
              | just _ => absurd (false/=true c)

            \func lastNode-at (m : Node) : lastNode (just m) = pick (lastNode (Node.next m)) m \elim m
              | mkNode _ _ => idp

            \func goals : last-goals \cowith
              | ret11 c => pmap lastNode (inv (is-nothing c))
              | ret12 {n} _ {n!} n!-is {r12} post _ {r12!} r12!-is =>
                pmap (\lam z => pick z n!) (inv r12!-is *> post) *> inv (lastNode-at n!) *> pmap lastNode (inv n!-is)
              | ret12'1 {n} _ {n!} n!-is {r12} post c =>
                pmap (\lam z => pick z n!) (inv (is-nothing (not-false c)) *> post) *> inv (lastNode-at n!) *> pmap lastNode (inv n!-is)

            \func proof : last-contract => last-sound goals
            """.trimIndent(),
        )
        assertArendAccepts(arend)
    }

    @Test
    fun `reports a recursive callee without a contract instead of inlining it`() {
        val source = kotlinFile(
            "src/Rec.kt",
            """
            package demo.rec

            fun count(n: Int): Int = if (n <= 0) 0 else count(n - 1)

            fun twice(n: Int): Int = count(n)
            """,
        )
        val spec = kotlinFile("src/RecSpec.ard", "\\import Kt.Int32\n\\import demo.rec.Rec\n\\func twice-post (n : Int32) (result : Int32) : \\Type => result = result\n")
        val (result, messages) = compile(source, spec)
        assertEquals(ExitCode.OK, result.exitCode, messages.joinToString("\n"))
        assertTrue(messages.any { "no proof goals for twice: it calls count, which is recursive and has no contract" in it }, messages.joinToString("\n"))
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
        assertArendAccepts(arend)
    }

    @Test
    fun `generated goals prove the contract of a recursive function over a value class, and a statement follows`() {
        val arend = arendCli()
        val source = kotlinFile(
            "src/Size.kt",
            """
            package demo.size

            class Node(val value: Int, val next: Node?)

            fun length(n: Node?): Int {
                if (n == null) return 0
                return length(n.next) + 1
            }
            """,
        )
        val spec = kotlinFile(
            "src/SizeSpec.ard",
            """
            \import Kt.Base
            \import Kt.Int32
            \import demo.size.Size

            \func size (n : Maybe Node) : Int32 \elim n
              | nothing => 0
              | just (mkNode _ t) => iadd (size t) 1

            -- A statement about the code, through its view.
            \func statement : \Type => \Pi (n : Maybe Node) {r : Int32} -> length-returns n r -> r = size n

            \func length-post (n : Maybe Node) (result : Int32) : \Type => result = size n
            """,
        )
        val (result, messages) = compile(source, spec)
        val text = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.single { it.name == "demo.size.SizeGoals" }.text
        for (expected in listOf(
            "| ret6 : \\Pi {n : Maybe Node} (c6 : isNothing n = true)\n      -> length-post n 0",
            "{n! : Node} (n!-is : n = just n!)",
            "{r7 : Int32} (r7-post : length-post (Node.next n!) r7)\n      -> length-post n (iadd r7 1)",
        )) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
        out.resolve("demo/size/Proof.ard").writeText(
            """
            \import Kt.Base
            \import Kt.Int32
            \import Kt.Lemmas
            \import demo.size.Size
            \import demo.size.SizeSpec
            \import demo.size.SizeGoals

            \func is-nothing {m : Maybe Node} (c : isNothing m = true) : m = nothing \elim m
              | nothing => idp
              | just _ => absurd (false/=true c)

            \func size-node (m : Node) : iadd (size (Node.next m)) 1 = size (just m) \elim m
              | mkNode _ t => idp

            \func goals : length-goals \cowith
              | ret6 c => pmap size (inv (is-nothing c))
              | ret7 _ q post => pmap (\lam z => iadd z 1) post *> size-node _ *> pmap size (inv q)

            \func proof : length-contract => length-sound goals

            -- The statement is the contract here.
            \func statement-proof : statement => proof
            """.trimIndent(),
        )
        assertArendAccepts(arend)
    }

    @Test
    fun `a measure gives a function termination goals, and a statement that it returns follows`() {
        val arend = arendCli()
        val source = kotlinFile(
            "src/Count.kt",
            """
            package demo.count

            class Node(val value: Int, val next: Node?)

            fun count(n: Node?): Int {
                if (n == null) return 0
                return count(n.next) + 1
            }
            """,
        )
        val spec = kotlinFile(
            "src/CountSpec.ard",
            """
            \import Kt.Base
            \import Kt.Int32
            \import demo.count.Count

            \func nodes (n : Maybe Node) : Nat \elim n
              | nothing => 0
              | just (mkNode _ t) => suc (nodes t)

            -- `count` returns, with at most `nodes n + 1` nested calls.
            \func statement : \Type => \Pi (n : Maybe Node) -> \Sigma (r : Int32) (count-returns-in (nodes n Nat.+ 1) n r)

            \func count-post (n : Maybe Node) (result : Int32) : \Type => \Sigma

            \func count-measure (n : Maybe Node) : Nat => nodes n
            """,
        )
        val (result, messages) = compile(source, spec)
        val text = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.single { it.name == "demo.count.CountGoals" }.text
        for (expected in listOf(
            "\\func count-terminates : \\Type =>\n  \\Pi (n : Maybe Node)\n      (fuel : Nat) (enough : ltN (count-measure n) fuel = true)\n" +
                "  -> \\Sigma (result : Int32) (count-returns-in fuel n result)",
            // The recursive call needs a smaller measure; the smart cast is justified by the condition.
            "\\record count-termination-goals\n  | dec7 : \\Pi {n : Maybe Node} (c6 : isNothing n = false)\n      {n! : Node} (n!-is : n = just n!)\n" +
                "      -> ltN (count-measure (Node.next n!)) (count-measure n) = true",
            "{o : Result Int32} (returns : count fuel n = o) : isOkR o = true \\elim fuel",
        )) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
        out.resolve("demo/count/Proof.ard").writeText(
            """
            \import Kt.Base
            \import Kt.Int32
            \import Kt.Lemmas
            \import demo.count.Count
            \import demo.count.CountSpec
            \import demo.count.CountGoals

            \func next-smaller (m : Node) : ltN (nodes (Node.next m)) (nodes (just m)) = true \elim m
              | mkNode _ t => ltN-suc (nodes t)

            \func termination-goals : count-termination-goals \cowith
              | dec7 {n} _ {n!} n!-is => transport (\lam t => ltN (nodes (Node.next n!)) (nodes t) = true) (inv n!-is) (next-smaller n!)

            \func terminates : count-terminates => count-termination termination-goals

            \func statement-proof : statement => \lam n => terminates n (nodes n Nat.+ 1) (ltN-suc (nodes n))
            """.trimIndent(),
        )
        assertArendAccepts(arend)
    }

    @Test
    fun `generated proofs check when a returned value uses the same smart cast twice`() {
        val arend = arendCli()
        val source = kotlinFile(
            "src/Copy.kt",
            """
            package demo.copy

            class Node(val value: Int, val next: Node?)

            fun copyOf(n: Node?): Node? {
                if (n == null) return null
                return Node(n.value, n.next)
            }
            """,
        )
        val spec = kotlinFile(
            "src/CopySpec.ard",
            "\\import Kt.Base\n\\import demo.copy.Copy\n\n\\func copyOf-post (n : Maybe Node) (result : Maybe Node) : \\Type => result = n\n",
        )
        val (result, messages) = compile(source, spec)
        assertEquals(ExitCode.OK, result.exitCode, messages.joinToString("\n"))
        out.resolve("demo/copy/Proof.ard").writeText(
            """
            \import Kt.Base
            \import Kt.Lemmas
            \import demo.copy.Copy
            \import demo.copy.CopySpec
            \import demo.copy.CopyGoals

            \func is-nothing {m : Maybe Node} (c : isNothing m = true) : m = nothing \elim m
              | nothing => idp
              | just _ => absurd (false/=true c)

            \func eta (m : Node) : mkNode (Node.value m) (Node.next m) = m \elim m
              | mkNode _ _ => idp

            \func goals : copyOf-goals \cowith
              | ret6 c => inv (is-nothing c)
              | ret7 _ n!-is => pmap (\lam z => just z) (eta _) *> inv n!-is

            \func proof : copyOf-contract => copyOf-sound goals
            """.trimIndent(),
        )
        assertArendAccepts(arend)
    }

    @Test
    fun `rejects === on nullable primitives, which compares boxes`() {
        val (result, messages) = compile(kotlinFile("Boxed.kt", "fun same(a: Int, b: Int?): Boolean = a === b"))

        assertEquals(ExitCode.COMPILATION_ERROR, result.exitCode)
        assertTrue(messages.any { "=== on Int? compares boxes" in it }, messages.joinToString("\n"))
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
            val (result, messages) = compile(*listOfNotNull(dir.resolve("Solution.kt"), dir.resolve("Spec.ard").takeIf { it.isFile }).toTypedArray())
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
        val (result, messages) = compile(kotlinFile("src/Counter.kt", counter))
        assertEquals(ExitCode.OK, result.exitCode, messages.joinToString("\n"))
        assertArendAccepts(arend)
    }

    @Test
    fun `locals never shadow kotlin-shared or the program's own functions`() {
        val arend = arendCli()
        val source = kotlinFile(
            "src/demo/Shadow.kt",
            """
            package demo

            fun helper(x: Int): Int = x + 1

            fun first(a: IntArray): Int {
                val pureR = 5
                val aGet = a[0]
                val helper = 2
                return helper(aGet) + pureR + helper
            }
            """,
        )
        val (result, messages) = compile(source)

        val text = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.single().text
        for (expected in listOf("\\let! pureR' : Int32 => 5", "\\let! helper'1 : Int32 => 2", "helper fuel")) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
        assertArendAccepts(arend)
    }

    @Test
    fun `translation time stays linear in the length of a chain of conditions`() {
        // Each `&&` is a nested `when`; counting the uses of a continuation used to repeat the whole
        // nested translation at every level, which took minutes at 26 conditions.
        val conditions = (1..60).joinToString(" && ") { "x > $it" }
        val source = kotlinFile("src/Chain.kt", "fun chain(x: Int): Int {\n  if ($conditions) return 1\n  return 0\n}")
        val (result, messages) = assertTimeoutPreemptively<Pair<PipelineArtifactWithExitCode, List<String>>>(Duration.ofSeconds(60)) { compile(source) }
        assertEquals(ExitCode.OK, result.exitCode, messages.joinToString("\n"))
    }

    @Test
    fun `null of type Nothing? is a value of every nullable type, and a file imports the classes it only names`() {
        val arend = arendCli()
        val node = kotlinFile("src/demo/Node.kt", "package demo\n\nclass Node(val v: Int, val next: Node?)")
        val user = kotlinFile(
            "src/demo/User.kt",
            """
            package demo

            fun orZero(x: Int?): Int = if (x == null) 0 else x

            fun nothingThere(): Int {
                val n = null
                return orZero(n)
            }

            fun ignore(n: Node?): Int = 0
            """,
        )
        val (result, messages) = compile(node, user)

        val modules = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.associateBy { it.name }
        val text = modules.getValue("demo.User").text
        for (expected in listOf("\\import demo.Node", "\\let! n : Maybe Empty => nothing", "orZero fuel nothing")) {
            assertTrue(expected in text, "missing `$expected` in:\n$text")
        }
        assertArendAccepts(arend)
    }

    @Test
    fun `a specification's contracts are its top-level definitions, however they are written`() {
        val source = kotlinFile("src/demo/K.kt", "package demo\n\nfun k(x: Int): Int = x\n\nfun m(x: Int): Int = x\n\nfun n(x: Int): Int = x\n")
        val spec = kotlinFile(
            "src/demo/KSpec.ard",
            """
            \import Kt.Base
            \import Kt.Int32
            \import demo.K

            -- A data type can be a postcondition, and a header can span lines.
            \data k-post
              (x : Int32) (result : Int32)
              | k-post-ok (result = x)

            {- Commented out, so not a contract:
            \func m-post (x : Int32) (result : Int32) : \Type => result = x
            -}

            \func helpers : Nat => 0
              \where {
                \func n-post (x : Int32) (result : Int32) : \Type => result = x
              }
            """,
        )
        val (result, messages) = compile(source, spec)

        val modules = assertIs<ArendBackendPipelineArtifact>(result, messages.joinToString("\n")).modules.associateBy { it.name }
        val goals = modules.getValue("demo.KGoals").text
        assertTrue("\\func k-contract : \\Type" in goals, goals)
        assertTrue("m-contract" !in goals && "n-contract" !in goals, goals)
        assertTrue(messages.any { "KSpec.ard:16 defines n-post inside another definition" in it }, messages.joinToString("\n"))
    }

    /**
     * The arend CLI. A test that needs it fails without it, since generated code means nothing
     * until Arend accepts it; it is skipped only when skipping Arend was asked for (-PskipArend).
     */
    private fun arendCli(): File {
        assumeTrue(!ArendCli.skipRequested, "skipping Arend as asked")
        return ArendCli.find() ?: fail("The arend CLI was not found. ${ArendCli.HOW_TO_FIX}")
    }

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
