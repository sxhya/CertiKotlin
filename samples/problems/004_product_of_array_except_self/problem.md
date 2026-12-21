# Product of Array Except Self

**Difficulty:** Medium
**Topics:** Array, Prefix Sum
**Source:** [LeetCode 238. Product of Array Except Self](https://leetcode.com/problems/product-of-array-except-self/)

## Statement

Given an integer array `nums`, return an array `answer` where `answer[i]` is the product of every
element of `nums` except `nums[i]`. Do this without using the division operator, and (ideally) in
`O(n)` time using only constant extra space beyond the output array.

## Constraints

- `2 <= nums.size <= 10^5`
- `-30 <= nums[i] <= 30`
- The product of any prefix or suffix of `nums` fits in a 32-bit signed integer.

## Examples

1. `nums = [1, 2, 3, 4]` -> `[24, 12, 8, 6]`
   `answer[0] = 2*3*4 = 24`, `answer[1] = 1*3*4 = 12`, etc.
2. `nums = [-1, 1, 0, -3, 3]` -> `[0, 0, 9, 0, 0]`
   Because one element is `0`, every position except the one holding that zero multiplies out to
   `0`.
