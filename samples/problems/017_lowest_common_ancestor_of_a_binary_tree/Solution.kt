@file:ArendDefinitions("""
-- The number of nodes.
\func nodeCount (t : Maybe TreeNode) : Nat \elim t
  | nothing => 0
  | just (mkTreeNode _ l r) => suc (nodeCount l Nat.+ nodeCount r)

-- Every value in the tree satisfies `p`.
\func everyValue (t : Maybe TreeNode) (p : Int32 -> Bool) : Bool \elim t
  | nothing => true
  | just (mkTreeNode v l r) => p v and everyValue l p and everyValue r p

-- `s` is a node of the tree `t`: the root, or a node of a subtree.
\data Sub (t : Maybe TreeNode) (s : TreeNode)
  | subRoot (t = just s)
  | subLeft {n : TreeNode} (t = just n) (Sub (TreeNode.left n) s)
  | subRight {n : TreeNode} (t = just n) (Sub (TreeNode.right n) s)

-- No two nodes of the tree have the same value (problem.md, Constraints).
\func DistinctValues (t : Maybe TreeNode) : \Type =>
  \Pi (a b : TreeNode) -> Sub t a -> Sub t b -> TreeNode.val a = TreeNode.val b -> a = b

-- `m` is a node of the tree at `root`.
\func IsNode (root : Maybe TreeNode) (m : Maybe TreeNode) : \Type =>
  \Sigma (x : TreeNode) (m = just x) (Sub root x)

-- `m` is a descendant of the node `a`; a node is a descendant of itself (problem.md).
\func Descendant (a : TreeNode) (m : Maybe TreeNode) : \Type => IsNode (just a) m

-- `c` is a child of `a`.
\func ChildOf (a c : TreeNode) : \Type => Or (TreeNode.left a = just c) (TreeNode.right a = just c)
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
// LeetCode's TreeNode with `val` fields set by the constructor, which makes it a value class
// (SUBSET.md 13.7): a tree is a value.
class TreeNode(val `val`: Int, val left: TreeNode?, val right: TreeNode?)

class Solution {
    fun lowestCommonAncestor(root: TreeNode?, p: TreeNode?, q: TreeNode?): TreeNode? {
        preconditions(
            """leN 2 (nodeCount root)""",
            """leN (nodeCount root) 100000""",
            """DistinctValues root""",
            """IsNode root p""",
            """IsNode root q""",
            """p = q -> Empty""",
        )
        postconditions(
            """
                \Sigma (a : TreeNode) (result = just a) (IsNode root result) (Descendant a p) (Descendant a q)
                  (\Pi (c : TreeNode) -> ChildOf a c -> Descendant c p -> Descendant c q -> Empty)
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
