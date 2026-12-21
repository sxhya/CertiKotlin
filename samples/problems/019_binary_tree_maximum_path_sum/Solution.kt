package problems.p019_binary_tree_maximum_path_sum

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
