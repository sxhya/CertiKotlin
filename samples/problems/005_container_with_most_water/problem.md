# Container With Most Water

**Difficulty:** Medium
**Topics:** Array, Two Pointers, Greedy
**Source:** [LeetCode 11. Container With Most Water](https://leetcode.com/problems/container-with-most-water/)

## Statement

You're given an array `heights` where `heights[i]` is the height of a vertical line drawn at
x-coordinate `i`. Choose two lines that, together with the x-axis, form a container, such that the
container holds the maximum possible amount of water. Return that maximum area. The amount of
water held is `min(heights[i], heights[j]) * |i - j|` (the container's height is limited by the
shorter of the two chosen lines, since water would overflow past it).

## Constraints

- `2 <= heights.size <= 10^5`
- `0 <= heights[i] <= 10^4`

## Examples

1. `heights = [1, 8, 6, 2, 5, 4, 8, 3, 7]` -> `49`
   Picking the lines at index 1 (height 8) and index 8 (height 7) gives
   `min(8, 7) * (8 - 1) = 7 * 7 = 49`, which is optimal.
2. `heights = [1, 1]` -> `1`
3. `heights = [4, 3, 2, 1, 4]` -> `16`
   The two end lines (both height 4) give `min(4,4) * 4 = 16`.
