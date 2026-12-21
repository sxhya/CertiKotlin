# Sudoku Solver

**Difficulty:** Hard
**Topics:** Array, Backtracking, Matrix

## Statement

Fill in the empty cells (marked `'.'`) of a 9x9 Sudoku board in place so that the completed board
satisfies all Sudoku rules:

1. Each row contains the digits `1`-`9` with no repeats.
2. Each column contains the digits `1`-`9` with no repeats.
3. Each of the nine 3x3 sub-boxes contains the digits `1`-`9` with no repeats.

The input board is guaranteed to have exactly one valid completion.

## Constraints

- `board.length == 9`, `board[i].length == 9`
- `board[i][j]` is a digit `1`-`9`, or `'.'` for an empty cell.
- The given puzzle has a single unique solution.

## Examples

A classic example puzzle (see `tests.json` for the full 9x9 grids):

```
Input:
5 3 . . 7 . . . .
6 . . 1 9 5 . . .
. 9 8 . . . . 6 .
8 . . . 6 . . . 3
4 . . 8 . 3 . . 1
7 . . . 2 . . . 6
. 6 . . . . 2 8 .
. . . 4 1 9 . . 5
. . . . 8 . . 7 9

Output:
5 3 4 6 7 8 9 1 2
6 7 2 1 9 5 3 4 8
1 9 8 3 4 2 5 6 7
8 5 9 7 6 1 4 2 3
4 2 6 8 5 3 7 9 1
7 1 3 9 2 4 8 5 6
9 6 1 5 3 7 2 8 4
2 8 7 4 1 9 6 3 5
3 4 5 2 8 6 1 7 9
```

## Notes

- The reference signature is `fun solveSudoku(board: Array<CharArray>)`, which mutates `board` in
  place and returns `Unit`. For test purposes, `expected` in `tests.json` is the fully solved board
  (i.e. the value of `board` after the call returns).
- Because each test case is a full 9x9 grid, this problem has fewer (3) test cases than most others
  in this corpus rather than the usual 4-8 — a handful of representative puzzles is both more
  readable and more meaningful here than many near-duplicate grids.
