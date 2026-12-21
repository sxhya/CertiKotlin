package problems.p020_kth_smallest_element_in_a_bst

import java.util.ArrayDeque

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
    fun kthSmallest(root: TreeNode?, k: Int): Int {
        val stack = ArrayDeque<TreeNode>()
        var current = root
        var remaining = k
        while (true) {
            while (current != null) {
                stack.push(current)
                current = current.left
            }
            val node = stack.pop()
            if (--remaining == 0) return node.`val`
            current = node.right
        }
    }
}
