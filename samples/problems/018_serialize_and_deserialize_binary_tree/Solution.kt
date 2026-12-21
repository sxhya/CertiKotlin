package problems.p018_serialize_and_deserialize_binary_tree

import java.util.LinkedList
import java.util.Queue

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

class Codec {
    fun serialize(root: TreeNode?): String {
        val sb = StringBuilder()
        serialize(root, sb)
        return sb.toString()
    }

    fun deserialize(data: String): TreeNode? {
        val queue: Queue<String> = LinkedList(data.split(","))
        return deserialize(queue)
    }

    private fun serialize(node: TreeNode?, sb: StringBuilder) {
        if (node == null) {
            sb.append("null,")
            return
        }
        sb.append(node.`val`).append(",")
        serialize(node.left, sb)
        serialize(node.right, sb)
    }

    private fun deserialize(queue: Queue<String>): TreeNode? {
        val token = queue.remove()
        if (token == "null") return null
        val value = token.toInt()
        val left = deserialize(queue)
        val right = deserialize(queue)
        return TreeNode(value, left, right)
    }
}

/**
 * Your Codec object will be instantiated and called as such:
 * val codec = Codec()
 * val data = codec.serialize(root)
 * val tree = codec.deserialize(data)
 */
