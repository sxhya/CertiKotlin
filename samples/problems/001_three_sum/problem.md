# 3Sum

**Difficulty:** Medium
**Topics:** Array, Two Pointers, Sorting
**Source:** [LeetCode 15. 3Sum](https://leetcode.com/problems/3sum/)

## Statement

You're given an integer array `nums`. Find all distinct triplets of indices `(i, j, k)` (with
`i`, `j`, `k` all different) such that `nums[i] + nums[j] + nums[k] == 0`, and return the
corresponding *values* as a list of triplets. The returned list must not contain duplicate
triplets (as multisets of values) — if the same three values arise from different index
combinations, report them only once.

## Constraints

- `3 <= nums.size <= 3000`
- `-10^5 <= nums[i] <= 10^5`

## Examples

1. `nums = [-1, 0, 1, 2, -1, -4]` -> `[[-1, -1, 2], [-1, 0, 1]]`
   The distinct value-triplets that sum to zero are `(-1, -1, 2)` and `(-1, 0, 1)`.
2. `nums = [0, 1, 1]` -> `[]`
   No triplet sums to zero.
3. `nums = [0, 0, 0]` -> `[[0, 0, 0]]`
   Only one triplet exists and it sums to zero.
