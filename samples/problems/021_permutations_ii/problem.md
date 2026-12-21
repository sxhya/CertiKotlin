# Permutations II

**Difficulty:** Medium
**Topics:** Array, Backtracking

## Statement

You're given an integer array `nums` that may contain duplicate values. Return every distinct
permutation of `nums`, in any order.

Two permutations are considered the same if they contain the same values in the same order; your
output should not contain duplicate permutations even though the input itself has duplicate
values.

## Constraints

- `1 <= nums.length <= 8`
- `-10 <= nums[i] <= 10`

## Examples

1. `nums = [1,1,2]` -> `[[1,1,2],[1,2,1],[2,1,1]]`
   (there are 3!/2! = 3 distinct arrangements of the multiset `{1,1,2}`)
2. `nums = [1,2,3]` -> all 6 permutations of `[1,2,3]`
3. `nums = [1,1]` -> `[[1,1]]` (only one distinct arrangement)

## Checking results

The order of the permutations in the returned list is not significant and depends on iteration
order internals (this implementation iterates a frequency map, so the exact ordering is an
implementation detail). When checking a result against `expected` in `tests.json`, compare the two
as **sets of permutations** (order of the outer list doesn't matter; order *within* each
permutation does).
