# Top K Frequent Elements

**Difficulty:** Medium
**Topics:** Array, Hash Table, Bucket Sort, Heap
**Source:** https://leetcode.com/problems/top-k-frequent-elements/

## Statement

Given an array of integers and an integer `k`, return the `k` values that occur most often in the
array. It's guaranteed that there is a well-defined answer (i.e. `k` never exceeds the number of
distinct values present).

**Note on ordering:** when two or more values tie in frequency, any order among them — or any
choice of which tied values to include at the cutoff boundary — can be a valid answer. The test
cases here are deliberately chosen so that every included/excluded value has a frequency distinct
from every other value, which pins down a single correct result array.

## Constraints

- `1 <= nums.length <= 10^5`
- `-10^4 <= nums[i] <= 10^4`
- `k` is in range `[1, number of distinct elements in nums]`.

## Examples

1. `nums=[1,1,1,2,2,3], k=2 -> [1,2]` — `1` occurs 3 times, `2` occurs twice, `3` occurs once; the top 2 are `1` and `2`.
2. `nums=[1], k=1 -> [1]`.
3. `nums=[4,4,4,6,6,7], k=1 -> [4]` — `4` is the most frequent value.
