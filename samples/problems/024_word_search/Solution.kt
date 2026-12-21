package problems.p024_word_search

class Solution {
    private var rows = 0
    private var cols = 0

    fun exist(board: Array<CharArray>, word: String): Boolean {
        rows = board.size
        cols = board[0].size

        for (row in 0 until rows) {
            for (col in 0 until cols) {
                if (dfs(board, row, col, word, 0)) return true
            }
        }

        return false
    }

    private fun dfs(board: Array<CharArray>, row: Int, col: Int, word: String, idx: Int): Boolean {
        if (idx == word.length) return true

        if (row < 0 || row == rows || col < 0 || col == cols || board[row][col] != word[idx]) {
            return false
        }

        // mark the path before exploring further
        val original = board[row][col]
        board[row][col] = '#'

        val rowOffsets = intArrayOf(0, 1, 0, -1)
        val colOffsets = intArrayOf(1, 0, -1, 0)
        var found = false
        for (i in 0..3) {
            found = dfs(board, row + rowOffsets[i], col + colOffsets[i], word, idx + 1)
            if (found) break
        }

        // clean up before returning
        board[row][col] = original

        return found
    }
}
