@file:ArendDefinitions("""
-- The number of nodes.
\func nodeCount (t : Maybe TreeNode) : Nat \elim t
  | nothing => 0
  | just (mkTreeNode _ l r) => suc (nodeCount l Nat.+ nodeCount r)

-- Every value in the tree satisfies `p`.
\func everyValue (t : Maybe TreeNode) (p : Int32 -> Bool) : Bool \elim t
  | nothing => true
  | just (mkTreeNode v l r) => p v and everyValue l p and everyValue r p

-- A valid BST (problem.md): for every node, every value in its left subtree is strictly less than
-- the node's value, every value in its right subtree is strictly greater, and both subtrees are
-- valid BSTs.
\func validBST (t : Maybe TreeNode) : Bool \elim t
  | nothing => true
  | just (mkTreeNode v l r) => everyValue l (\lam x => ilt x v) and everyValue r (\lam x => igt x v) and validBST l and validBST r

-- For the helper: the tree is a BST whose values all lie strictly between the bounds `lo` and `hi`
-- (a missing bound always holds).
\func above (lo : Maybe Int32) (x : Int32) : Bool \elim lo
  | nothing => true
  | just b => ilt b x

\func below (hi : Maybe Int32) (x : Int32) : Bool \elim hi
  | nothing => true
  | just c => ilt x c

\func bstIn (lo hi : Maybe Int32) (t : Maybe TreeNode) : Bool \elim t
  | nothing => true
  | just (mkTreeNode v l r) => above lo v and (below hi v and (bstIn lo (just v) l and bstIn (just v) hi r))
""")
package problems.p016_validate_binary_search_tree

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
    fun isValidBST(root: TreeNode?): Boolean {
        preconditions(
            """leN 1 (nodeCount root)""",
            """leN (nodeCount root) 10000""",
        )
        postconditions(
            """result = validBST root""",
        )
        return isValidBST(root, null, null)
    }

    private fun isValidBST(node: TreeNode?, left: Int?, right: Int?): Boolean {
        postconditions(
            """result = bstIn left' right' node""",
        )
        if (node == null) return true
        if (left != null && node.`val` <= left) return false
        if (right != null && node.`val` >= right) return false
        return isValidBST(node.left, left, node.`val`) && isValidBST(node.right, node.`val`, right)
    }
}
