package problems.p015_word_ladder

import java.util.LinkedList

// Source: https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0127-word-ladder.kt
// BFS over the implicit graph where words are connected if they differ by exactly one letter.
class Solution {
    fun ladderLength(beginWord: String, endWord: String, wordList: List<String>): Int {
        val set = wordList.toMutableSet()
        if (!set.contains(endWord)) return 0

        val queue = LinkedList<String>()
        queue.add(beginWord)
        set.remove(beginWord)
        var step = 0

        while (queue.isNotEmpty()) {
            val size = queue.size
            step++

            for (i in 0 until size) {
                val curr = queue.poll()
                if (endWord == curr) return step

                for (neighbor in neighbors(curr, set)) {
                    queue.add(neighbor)
                    set.remove(neighbor)
                }
            }
        }

        return 0
    }

    private fun neighbors(word: String, set: Set<String>): List<String> {
        val res = ArrayList<String>()
        val chars = word.toCharArray()

        for (i in chars.indices) {
            val original = chars[i]
            for (c in 'a'..'z') {
                chars[i] = c
                val candidate = String(chars)
                if (set.contains(candidate)) res.add(candidate)
            }
            chars[i] = original
        }

        return res
    }
}
