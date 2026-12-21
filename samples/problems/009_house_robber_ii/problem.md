# House Robber II

**Difficulty:** Medium
**Topics:** Array, Dynamic Programming

## Statement

You are a professional robber planning to rob houses arranged in a **circle** (so the first house
and the last house are adjacent neighbors). Each house `i` holds `nums[i]` amount of money.
Adjacent houses have connected security systems: robbing two adjacent houses on the same night
automatically triggers an alarm. Given `nums`, return the maximum amount of money you can rob
without alerting the police.

## Constraints

- `1 <= nums.size <= 100`
- `0 <= nums[i] <= 1000`

## Examples

1. `nums = [2, 3, 2]` -> `3` (robbing houses 0 and 2 is not allowed since they're adjacent in the
   circle, so the best is just house 1).
2. `nums = [1, 2, 3, 1]` -> `4` (rob house 0 and house 2: `1 + 3 = 4`).
3. `nums = [1, 2, 3]` -> `3` (rob just house 2; any pair here is adjacent in the circle).
