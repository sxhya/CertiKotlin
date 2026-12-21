# Median of Two Sorted Arrays

**Difficulty:** Hard
**Topics:** Array, Binary Search, Divide and Conquer
**Source:** https://leetcode.com/problems/median-of-two-sorted-arrays/

## Statement

You're given two arrays, each already sorted in non-decreasing order. Imagine merging them into one
big sorted array (without necessarily constructing it that way) and return the median of that
combined array. If the combined array has an even number of elements, the median is the average of
the two middle elements.

## Constraints

- `nums1.length == m`, `nums2.length == n`
- `0 <= m, n <= 1000`, and `1 <= m + n` (the two arrays are not both empty)
- `-10^6 <= nums1[i], nums2[i] <= 10^6`
- Both input arrays are individually sorted in non-decreasing order.

## Examples

1. `nums1=[1,3], nums2=[2] -> 2.0` — merged array is `[1,2,3]`, median is the middle element `2`.
2. `nums1=[1,2], nums2=[3,4] -> 2.5` — merged array is `[1,2,3,4]`, median is the average of `2` and `3`.
3. `nums1=[], nums2=[1] -> 1.0` — one of the two arrays can be empty.
