package problems.p025_sudoku_solver

class Solution {
    private val emptyCells: MutableList<IntArray> = ArrayList()
    private val rows = IntArray(9)
    private val cols = IntArray(9)
    private val boxes = IntArray(9)

    fun solveSudoku(board: Array<CharArray>) {
        for (r in 0..8) {
            for (c in 0..8) {
                if (board[r][c] == '.') {
                    emptyCells.add(intArrayOf(r, c))
                } else {
                    val value = board[r][c] - '0'
                    val boxPos = r / 3 * 3 + c / 3
                    rows[r] = rows[r] or (1 shl value)
                    cols[c] = cols[c] or (1 shl value)
                    boxes[boxPos] = boxes[boxPos] or (1 shl value)
                }
            }
        }
        backtrack(board, 0)
    }

    private fun backtrack(board: Array<CharArray>, i: Int): Boolean {
        if (i == emptyCells.size) return true

        val r = emptyCells[i][0]
        val c = emptyCells[i][1]
        val boxPos = r / 3 * 3 + c / 3

        for (value in 1..9) {
            if (hasBit(rows[r], value) || hasBit(cols[c], value) || hasBit(boxes[boxPos], value)) {
                continue
            }

            board[r][c] = ('0' + value)
            val oldRow = rows[r]
            val oldCol = cols[c]
            val oldBox = boxes[boxPos]
            rows[r] = rows[r] or (1 shl value)
            cols[c] = cols[c] or (1 shl value)
            boxes[boxPos] = boxes[boxPos] or (1 shl value)

            if (backtrack(board, i + 1)) return true

            rows[r] = oldRow
            cols[c] = oldCol
            boxes[boxPos] = oldBox
        }

        return false
    }

    private fun hasBit(x: Int, k: Int): Boolean = (x shr k) and 1 == 1
}
