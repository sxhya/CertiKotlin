# Longest Increasing Subsequence

**Difficulty:** Medium
**Topics:** Array, Dynamic Programming, Binary Search

## Statement

Given an integer array `nums`, return the length of the longest **strictly increasing**
subsequence. A subsequence is derived by deleting zero or more elements without changing the
relative order of the remaining elements; the remaining elements do not need to be contiguous in
the original array.

## Constraints

- `1 <= nums.size <= 2500`
- `-10^4 <= nums[i] <= 10^4`

## Examples

1. `nums = [10, 9, 2, 5, 3, 7, 101, 18]` -> `4`, since `[2, 3, 7, 101]` is a longest increasing
   subsequence.
2. `nums = [0, 1, 0, 3, 2, 3]` -> `4`, e.g. `[0, 1, 2, 3]`.
3. `nums = [7, 7, 7, 7, 7, 7, 7]` -> `1`, because the subsequence must be *strictly* increasing, so
   repeated equal values never extend it.
