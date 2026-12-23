package certikotlin.kt2ard

import certikotlin.kt2ard.backend.ArendSource
import certikotlin.kt2ard.backend.Names
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArendSourceTest {
    private val source = ArendSource(
        """
        \import Kt.Base
        \import Kt.Int32 (Int32, iadd)

        -- \func commented-out : Nat => 0
        {- \axiom hidden : Empty {- nested -} \func also-hidden => 0 -}

        \func statement : \Type => \Pi (x : Nat) -> x = x

        \func \infixl 6 +Z (a b : Nat) : Nat => a Nat.+ b

        \func --> (a b : Nat) : Nat => a -- a trailing comment

        \data Tree
          | leaf
          | \coerce node (l r : Tree)
          \where {
            \func size (t : Tree) : Nat => 0
          }

        \record Box (\coerce item : Nat) | extra : Nat

        \func proof : statement => \lam x => idp

        \axiom real : Empty
        """.trimIndent(),
    )

    @Test
    fun `reads imports and top-level definitions, skipping comments`() {
        assertEquals(listOf("Kt.Base", "Kt.Int32"), source.imports)
        val top = source.definitions.filter { it.topLevel }.map { it.name }
        assertEquals(listOf("statement", "+Z", "-->", "Tree", "Box", "proof", "real"), top)
        assertEquals(listOf("size"), source.definitions.filter { !it.topLevel }.map { it.name })
    }

    @Test
    fun `gives each definition its header`() {
        assertEquals(listOf(":", "\\Type"), source.topLevel("statement")!!.signature)
        assertEquals(listOf(":", "statement"), source.topLevel("proof")!!.signature)
    }

    @Test
    fun `knows the names an importing module sees`() {
        for (name in listOf("statement", "Tree", "leaf", "node", "Box", "item", "extra", "-->")) {
            assertTrue(name in source.globalNames, "$name is missing from ${source.globalNames}")
        }
        assertTrue("size" !in source.globalNames && "commented-out" !in source.globalNames)
    }

    @Test
    fun `takes the constructors, not the patterns, of a data type defined by pattern matching`() {
        val names = ArendSource(
            """
            \data In (x : Nat) (xs : Array Nat) \elim xs
              | y :: ys => {
                | here (y = x)
                | there (In x ys)
              }

            \data Even (n : Nat) \with
              | 0 => even-zero
              | suc (suc n) => even-next (Even n)

            \func after : Nat => 0
            """.trimIndent(),
        ).globalNames
        assertEquals(setOf("In", "here", "there", "Even", "even-zero", "even-next", "after"), names)
    }

    @Test
    fun `finds axioms only outside comments`() {
        assertEquals(listOf(24), source.axiomLines)
    }

    @Test
    fun `reserves every name kotlin-shared defines`() {
        for (name in listOf("pureR", "aGet", "rOk", "liftR", "freeze", "thaw", "enc", "Empty", "toZ", "if", "Ref")) {
            assertTrue(name in Names.reserved, "$name is not reserved")
        }
    }
}
