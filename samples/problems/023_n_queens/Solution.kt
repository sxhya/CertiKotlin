package problems.p023_n_queens

class Solution {
    fun solveNQueens(n: Int): List<List<String>> {
        val cols = HashSet<Int>()
        val posDiag = HashSet<Int>() // r + c is constant along a '/' diagonal
        val negDiag = HashSet<Int>() // r - c is constant along a '\' diagonal
        val board = Array(n) { CharArray(n) { '.' } }
        val res = mutableListOf<List<String>>()

        fun backtrack(row: Int) {
            if (row == n) {
                res.add(board.map { String(it) })
                return
            }

            for (col in 0 until n) {
                if (col in cols || (row + col) in posDiag || (row - col) in negDiag) continue

                cols.add(col)
                posDiag.add(row + col)
                negDiag.add(row - col)
                board[row][col] = 'Q'

                backtrack(row + 1)

                cols.remove(col)
                posDiag.remove(row + col)
                negDiag.remove(row - col)
                board[row][col] = '.'
            }
        }

        backtrack(0)
        return res
    }
}
