# Longest Consecutive Sequence

**Difficulty:** Medium
**Topics:** Array, Hash Table, Union Find
**Source:** [LeetCode 128. Longest Consecutive Sequence](https://leetcode.com/problems/longest-consecutive-sequence/)

## Statement

Given an unsorted integer array `nums`, find the length of the longest run of consecutive
integers that all appear somewhere in `nums` (not necessarily contiguous as indices — only the
*values* need to form a consecutive run, e.g. `4, 5, 6, 7`). An algorithm running in `O(n)` time
is expected (sorting first would be `O(n log n)`).

## Constraints

- `0 <= nums.size <= 10^5`
- `-10^9 <= nums[i] <= 10^9`

## Examples

1. `nums = [100, 4, 200, 1, 3, 2]` -> `4`
   The longest run of consecutive values is `[1, 2, 3, 4]`, length 4.
2. `nums = [0, 3, 7, 2, 5, 8, 4, 6, 0, 1]` -> `9`
   The run `[0, 1, 2, 3, 4, 5, 6, 7, 8]` has length 9.
3. `nums = []` -> `0`
