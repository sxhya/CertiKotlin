@file:ArendDefinitions("""
-- The tree held at `r`, read through TreeNode's fields.
\func NodeTree (h : Heap) (r : Maybe Ref) (t : Tree) : \Type =>
  TreeAt h TreeNode.val-field TreeNode.left-field TreeNode.right-field r t

-- `m` is a node of the tree at `root`.
\func IsNode (h : Heap) (root : Maybe Ref) (m : Maybe Ref) : \Type =>
  \Sigma (x : Ref) (m = just x) (Reach h TreeNode.left-field TreeNode.right-field root x)

-- `m` is a descendant of the node `a`; a node is a descendant of itself (problem.md).
\func Descendant (h : Heap) (a : Ref) (m : Maybe Ref) : \Type =>
  \Sigma (x : Ref) (m = just x) (Reach h TreeNode.left-field TreeNode.right-field (just a) x)
""")
package problems.p017_lowest_common_ancestor_of_a_binary_tree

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
    fun lowestCommonAncestor(root: TreeNode?, p: TreeNode?, q: TreeNode?): TreeNode? {
        preconditions(
            """\Sigma (t : Tree) (NodeTree heap root t) (leN 2 (size t)) (leN (size t) 100000) (distinctValues t)""",
            """IsNode heap root p""",
            """IsNode heap root q""",
            """p = q -> Empty""",
        )
        postconditions(
            """
                \Sigma (a : Ref) (result = just a) (IsNode heap root result) (Descendant heap a p) (Descendant heap a q)
                  (\Pi (c : Ref) -> Child heap TreeNode.left-field TreeNode.right-field a c -> Descendant heap c p -> Descendant heap c q -> Empty)
            """.trimIndent(),
        )
        if (root == null) return null
        if (root.`val` == p?.`val` || root.`val` == q?.`val`) return root

        val left = lowestCommonAncestor(root.left, p, q)
        val right = lowestCommonAncestor(root.right, p, q)
        if (left != null && right != null) return root
        return left ?: right
    }
}
