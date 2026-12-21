# Word Search

**Difficulty:** Medium
**Topics:** Array, Backtracking, Matrix

## Statement

Given an `m x n` grid of characters `board` and a string `word`, determine whether `word` can be
built by tracing a path through the grid, where each step moves to a horizontally or vertically
adjacent cell (not diagonally), and no single cell may be reused within the same path.

## Constraints

- `1 <= m, n <= 6` (kept small in the test cases below for readability)
- `1 <= word.length <= 15`
- `board` and `word` consist of English letters.

## Examples

Using `board =`
```
A B C E
S F C S
A D E E
```

1. `word = "ABCCED"` -> `true` (path: A(0,0) -> B(0,1) -> C(0,2) -> C(1,2) -> E(2,2) -> D(2,1))
2. `word = "SEE"` -> `true` (path: S(1,3) -> E(2,3) -> E(2,2))
3. `word = "ABCB"` -> `false` (the second `B` would require reusing the cell at (0,1))
