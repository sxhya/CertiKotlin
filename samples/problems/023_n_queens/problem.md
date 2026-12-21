# N-Queens

**Difficulty:** Hard
**Topics:** Backtracking

## Statement

The n-queens puzzle asks you to place `n` chess queens on an `n x n` board so that no two queens
attack each other — meaning no two queens share a row, a column, or a diagonal.

Given an integer `n`, return every distinct way to place `n` queens on the board. Each solution is
represented as a list of `n` strings, each of length `n`: `'Q'` marks a queen's square and `'.'`
marks an empty one.

## Constraints

- `1 <= n <= 9`

## Examples

1. `n = 1` -> `[["Q"]]`
2. `n = 2` -> `[]` (no valid placement exists for a 2x2 board)
3. `n = 4` -> 2 solutions:
   `[".Q..","...Q","Q...","..Q."]` and `["..Q.","Q...","...Q",".Q.."]`

## Checking results

This implementation places queens row by row, trying columns in ascending order at each row and
backtracking on conflict. For small `n` (1, 4 here) that produces a fixed, deterministic order of
solutions, so `expected` lists the exact boards in that order.

For larger `n` (5 and 8 in `tests.json`), pinning down the exact board order by hand isn't
practical, so those test cases use `"mode": "count"` instead of a full board list: `expected` is
simply the number of valid placements (`solveNQueens(n).size`), matching the well-known n-queens
solution counts (10 for n=5, 92 for n=8).
