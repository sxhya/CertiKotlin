# Merge Intervals

**Difficulty:** Medium
**Topics:** Array, Sorting
**Source:** https://leetcode.com/problems/merge-intervals/

## Statement

You're given a list of intervals, each written as `[start, end]`. Whenever two or more intervals
overlap (or touch end-to-end), combine them into a single interval that spans all of them. Return
the resulting list of intervals, with no overlaps remaining. Order of the result doesn't matter as
long as the intervals themselves are correct (in practice, sorting by start makes comparison easy).

## Constraints

- `1 <= intervals.length <= 10^4`
- `intervals[i].length == 2`
- `0 <= start_i <= end_i <= 10^5`

## Examples

1. `[[1,3],[2,6],[8,10],[15,18]] -> [[1,6],[8,10],[15,18]]` — `[1,3]` and `[2,6]` overlap and merge into `[1,6]`.
2. `[[1,4],[4,5]] -> [[1,5]]` — intervals that merely touch at the boundary (`4`) still count as overlapping.
3. `[[1,4],[2,3]] -> [[1,4]]` — a fully nested interval disappears into the containing one.
