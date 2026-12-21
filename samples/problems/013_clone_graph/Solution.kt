package problems.p013_clone_graph

// Source: https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0133-clone-graph.kt (recursive variant)
class Node(var `val`: Int) {
    var neighbors: ArrayList<Node?> = ArrayList()
}

class Solution {
    fun cloneGraph(node: Node?): Node? {
        if (node == null) return null
        val visited = HashMap<Node, Node>()
        return cloneDfs(visited, node)
    }

    private fun cloneDfs(visited: HashMap<Node, Node>, oldNode: Node): Node {
        visited[oldNode]?.let { return it }
        val copy = Node(oldNode.`val`)
        visited[oldNode] = copy
        for (neighbor in oldNode.neighbors) {
            if (neighbor != null) {
                copy.neighbors.add(cloneDfs(visited, neighbor))
            }
        }
        return copy
    }
}
