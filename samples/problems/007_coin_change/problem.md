# Coin Change

**Difficulty:** Medium
**Topics:** Array, Dynamic Programming, BFS

## Statement

You're given an integer array `coins` representing coin denominations and an integer `amount`
representing a target sum of money. Return the fewest number of coins needed to make up exactly
`amount`, assuming an unlimited supply of each coin denomination. If `amount` cannot be formed by
any combination of the given coins, return `-1`.

## Constraints

- `1 <= coins.size <= 12`
- `1 <= coins[i] <= 2^31 - 1`
- `0 <= amount <= 10^4`

## Examples

1. `coins = [1, 2, 5], amount = 11` -> `3` (`11 = 5 + 5 + 1`).
2. `coins = [2], amount = 3` -> `-1` (an odd amount can never be formed from coins of value 2).
3. `coins = [1], amount = 0` -> `0` (no coins are needed to make 0).
