# Trapping Rain Water

**Difficulty:** Hard
**Topics:** Array, Two Pointers, Dynamic Programming, Stack
**Source:** https://leetcode.com/problems/trapping-rain-water/

## Statement

You're given an elevation map as an array of non-negative integers, where each value is the height
of a 1-unit-wide bar at that position. After it rains, water gets trapped in the dips between bars
(held in place by taller bars on both sides). Compute the total volume of water trapped, in unit
squares.

## Constraints

- `n == height.length`
- `1 <= n <= 2 * 10^4`
- `0 <= height[i] <= 10^5`

## Examples

1. `[0,1,0,2,1,0,1,3,2,1,2,1] -> 6`
2. `[4,2,0,3,2,5] -> 9`
3. `[1,1,1,1] -> 0` — a flat skyline traps nothing.
