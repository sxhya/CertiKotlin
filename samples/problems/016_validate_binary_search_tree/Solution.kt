@file:ArendDefinitions("""
-- The tree held at `r`, read through TreeNode's fields.
\func NodeTree (h : Heap) (r : Maybe Ref) (t : Tree) : \Type =>
  TreeAt h TreeNode.val-field TreeNode.left-field TreeNode.right-field r t

-- A valid BST (problem.md): for every node, every value in its left subtree is strictly less than
-- the node's value, every value in its right subtree is strictly greater, and both subtrees are
-- valid BSTs.
\func validBST (t : Tree) : Bool \elim t
  | tip => true
  | bin l v r => allValues l (\lam x => ilt x v) and allValues r (\lam x => igt x v) and validBST l and validBST r

-- For the helper: the tree is a BST whose values all lie strictly between the bounds `lo` and `hi`
-- (a missing bound always holds).
\func above (lo : Maybe Int32) (x : Int32) : Bool \elim lo
  | nothing => true
  | just b => ilt b x

\func below (hi : Maybe Int32) (x : Int32) : Bool \elim hi
  | nothing => true
  | just c => ilt x c

\func bstIn (lo hi : Maybe Int32) (t : Tree) : Bool \elim t
  | tip => true
  | bin l v r => above lo v and (below hi v and (bstIn lo (just v) l and bstIn (just v) hi r))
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
class TreeNode(var `val`: Int) {
    var left: TreeNode? = null
    var right: TreeNode? = null
}

class Solution {
    fun isValidBST(root: TreeNode?): Boolean {
        preconditions(
            """\Sigma (t : Tree) (NodeTree heap root t) (leN 1 (size t)) (leN (size t) 10000)""",
        )
        postconditions(
            """\Pi (t : Tree) -> NodeTree heap root t -> result = validBST t""",
        )
        return isValidBST(root, null, null)
    }

    private fun isValidBST(node: TreeNode?, left: Int?, right: Int?): Boolean {
        postconditions(
            """\Pi (t : Tree) -> NodeTree heap node t -> result = bstIn left' right' t""",
        )
        if (node == null) return true
        if (left != null && node.`val` <= left) return false
        if (right != null && node.`val` >= right) return false
        return isValidBST(node.left, left, node.`val`) && isValidBST(node.right, node.`val`, right)
    }
}
