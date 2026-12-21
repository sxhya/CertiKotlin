package problems.p014_network_delay_time

import java.util.PriorityQueue

// Source: https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0743-network-delay-time.kt
// Dijkstra's algorithm with a min-heap keyed by accumulated travel time.
class Solution {
    // times[i] == [source, target, weight]
    fun networkDelayTime(times: Array<IntArray>, n: Int, k: Int): Int {
        val adjList = ArrayList<ArrayList<Pair<Int, Int>>>(n + 1)
        for (i in 0..n) adjList.add(ArrayList())
        for (time in times) {
            val (source, target, weight) = time
            adjList[source].add(Pair(target, weight))
        }

        // min-heap of [node, accumulated weight]
        val minHeap = PriorityQueue<IntArray> { edge1, edge2 -> edge1[1] - edge2[1] }
        val visited = HashSet<Int>()
        minHeap.add(intArrayOf(k, 0))
        var time = 0 // the max of all the shortest paths found so far

        while (!minHeap.isEmpty()) {
            val (node, weight) = minHeap.poll()
            if (visited.contains(node)) continue
            visited.add(node)
            time = maxOf(time, weight)

            for ((adjNode, adjWeight) in adjList[node]) {
                if (!visited.contains(adjNode)) {
                    minHeap.add(intArrayOf(adjNode, adjWeight + weight))
                }
            }
        }

        return if (visited.size == n) time else -1
    }
}
