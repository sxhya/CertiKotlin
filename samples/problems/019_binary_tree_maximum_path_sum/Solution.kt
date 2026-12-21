@file:ArendDefinitions("""
-- The tree held at `r`, read through TreeNode's fields.
\func NodeTree (h : Heap) (r : Maybe Ref) (t : Tree) : \Type =>
  TreeAt h TreeNode.val-field TreeNode.left-field TreeNode.right-field r t

-- A path (problem.md): a non-empty sequence of nodes of the tree in which each consecutive pair is
-- connected by an edge, and no node appears twice.
\func IsPath (h : Heap) (root : Maybe Ref) (xs : Array Ref) : \Type =>
  \Sigma (leN 1 xs.len)
         (\Pi (i : Fin xs.len) -> Reach h TreeNode.left-field TreeNode.right-field root (xs i))
         (\Pi (i j : Fin xs.len) -> suc i = {Nat} j ->
            Or (Child h TreeNode.left-field TreeNode.right-field (xs i) (xs j))
               (Child h TreeNode.left-field TreeNode.right-field (xs j) (xs i)))
         (\Pi (i j : Fin xs.len) -> xs i = xs j -> i = {Nat} j)

-- The path sum: the sum of the values of the nodes on the path.
\func pathSum (h : Heap) (xs : Array Ref) : Int \elim xs
  | nil => pos 0
  | x :: xs => toZ (intField h x TreeNode.val-field) +Z pathSum h xs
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
class TreeNode(var `val`: Int) {
    var left: TreeNode? = null
    var right: TreeNode? = null
}

class Solution {
    fun maxPathSum(root: TreeNode?): Int {
        preconditions(
            """\Sigma (t : Tree) (NodeTree heap root t) (leN 1 (size t)) (leN (size t) 30000) (allValues t (between (-1000) 1000))""",
        )
        postconditions(
            """\Pi (xs : Array Ref) -> IsPath heap root xs -> pathSum heap xs <=Z toZ result""",
            """\Sigma (xs : Array Ref) (IsPath heap root xs) (pathSum heap xs = toZ result)""",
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
