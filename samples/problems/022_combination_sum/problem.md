# Combination Sum

**Difficulty:** Medium
**Topics:** Array, Backtracking

## Statement

You're given an array `candidates` of distinct positive integers and a positive integer `target`.
Return every unique combination of numbers from `candidates` that sums exactly to `target`. You may
reuse any candidate number an unlimited number of times. Two combinations are unique if the
frequency of at least one chosen number differs between them (so order within a combination
doesn't matter — `[2,3]` and `[3,2]` are the same combination and should only appear once).

## Constraints

- `1 <= candidates.length <= 30`
- `2 <= candidates[i] <= 40`
- All values in `candidates` are distinct.
- `1 <= target <= 40`

## Examples

1. `candidates = [2,3,6,7]`, `target = 7` -> `[[2,2,3],[7]]`
   (`2+2+3=7` and `7=7`; note `7` can be used since reuse is allowed, but here it's used once)
2. `candidates = [2,3,5]`, `target = 8` -> `[[2,2,2,2],[2,3,3],[3,5]]`
3. `candidates = [2]`, `target = 1` -> `[]` (no combination of 2's can sum to 1)

## Checking results

As with any "return all combinations" problem, the order of combinations in the outer list and the
order of numbers used to build the implementation's internal recursion are implementation details.
This particular implementation always emits each combination's numbers in non-decreasing order
(since candidates are scanned left-to-right and the recursion never looks back to an earlier
index), and emits combinations in the order their last-added "pivot" index is first explored. When
checking a result, comparing as a **set of (sorted) combinations** is the robust approach.
