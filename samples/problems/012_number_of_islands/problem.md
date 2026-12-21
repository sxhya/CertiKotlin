# Number of Islands

**Difficulty:** Medium
**Topics:** Graph, DFS/BFS, Matrix
**Source:** https://leetcode.com/problems/number-of-islands/

## Statement

Given an `m x n` grid of `'1'` (land) and `'0'` (water) characters, count the number of islands.
An island is a maximal group of `'1'` cells connected horizontally or vertically (not diagonally),
surrounded by water or the grid border.

## Input encoding

`grid` is a `CharArray` of `CharArray`s in the Kotlin signature. In `tests.json` each row is given
as a plain string of `'0'`/`'1'` characters (e.g. `"11010"`); convert each row string to a
`CharArray` (`row.toCharArray()`) before calling `numIslands`.

## Constraints

- `1 <= m, n <= 300`
- `grid[i][j]` is `'0'` or `'1'`.

## Examples

1.
   ```
   11110
   11010
   11000
   00000
   ```
   -> `1` (all land cells are connected into a single blob).

2.
   ```
   11000
   11000
   00100
   00011
   ```
   -> `3` (top-left block, the lone middle cell, and the bottom-right pair).
