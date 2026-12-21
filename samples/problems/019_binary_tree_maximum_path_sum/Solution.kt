@file:ArendDefinitions("""
-- The number of nodes.
\func nodeCount (t : Maybe TreeNode) : Nat \elim t
  | nothing => 0
  | just (mkTreeNode _ l r) => suc (nodeCount l Nat.+ nodeCount r)

-- Every value in the tree satisfies `p`.
\func everyValue (t : Maybe TreeNode) (p : Int32 -> Bool) : Bool \elim t
  | nothing => true
  | just (mkTreeNode v l r) => p v and everyValue l p and everyValue r p

-- The node at a position: the directions from the root to it, last step first, `false` for left
-- and `true` for right.
\func nodeAt (t : Maybe TreeNode) (w : Array Bool) : Maybe TreeNode \elim w
  | nil => t
  | d :: ds => \case nodeAt t ds \with {
    | nothing => nothing
    | just n => if d (TreeNode.right n) (TreeNode.left n)
  }

-- The value at a position (0 where there is no node).
\func valueAt (t : Maybe TreeNode) (w : Array Bool) : Int => \case nodeAt t w \with {
  | nothing => pos 0
  | just n => toZ (TreeNode.val n)
}

-- The position `b` is a child of the position `a`.
\func ChildPos (a b : Array Bool) : \Type => \Sigma (d : Bool) (b = d :: a)

-- A path (problem.md): a non-empty sequence of nodes of the tree in which each consecutive pair is
-- connected by an edge, and no node appears twice. Nodes are given by their positions.
\func IsPath (root : Maybe TreeNode) (xs : Array (Array Bool)) : \Type =>
  \Sigma (leN 1 xs.len)
         (\Pi (i : Fin xs.len) -> not (isNothing (nodeAt root (xs i))))
         (\Pi (i j : Fin xs.len) -> suc i = {Nat} j -> Or (ChildPos (xs i) (xs j)) (ChildPos (xs j) (xs i)))
         (\Pi (i j : Fin xs.len) -> xs i = xs j -> i = {Nat} j)

-- The path sum: the sum of the values of the nodes on the path.
\func pathSum (root : Maybe TreeNode) (xs : Array (Array Bool)) : Int \elim xs
  | nil => pos 0
  | x :: xs => valueAt root x +Z pathSum root xs
""")
package problems.p019_binary_tree_maximum_path_sum

import certikotlin.spec.*

/**
 * Definition for a binary tree node.
 * class TreeNode(var `val`: Int) {
 *     var left: TreeNode? = null
 *     var right: TreeNode? = null
 * }
 */
// LeetCode's TreeNode with `val` fields set by the constructor, which makes it a value class
// (SUBSET.md 13.7): a tree is a value.
class TreeNode(val `val`: Int, val left: TreeNode?, val right: TreeNode?)

class Solution {
    fun maxPathSum(root: TreeNode?): Int {
        preconditions(
            """leN 1 (nodeCount root)""",
            """leN (nodeCount root) 30000""",
            """everyValue root (between (-1000) 1000)""",
        )
        postconditions(
            """\Pi (xs : Array (Array Bool)) -> IsPath root xs -> pathSum root xs <=Z toZ result""",
            """\Sigma (xs : Array (Array Bool)) (IsPath root xs) (pathSum root xs = toZ result)""",
        )
        val best = intArrayOf(Int.MIN_VALUE)
        maxGain(root, best)
        return best[0]
    }

    private fun maxGain(node: TreeNode?, best: IntArray): Int {
        if (node == null) return 0

        // A negative contribution from a child is never worth taking along the path.
        val left = maxOf(0, maxGain(node.left, best))
        val right = maxOf(0, maxGain(node.right, best))

        // The best path through this node (as the "peak") may use both children.
        best[0] = maxOf(best[0], node.`val` + left + right)

        // But a path we hand up to our parent can only extend through one child.
        return node.`val` + maxOf(left, right)
    }
}
