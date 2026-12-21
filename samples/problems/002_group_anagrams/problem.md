# Group Anagrams

**Difficulty:** Medium
**Topics:** Array, Hash Table, String, Sorting
**Source:** [LeetCode 49. Group Anagrams](https://leetcode.com/problems/group-anagrams/)

## Statement

Given an array of lowercase strings `strs`, group the strings that are anagrams of each other
(i.e. contain exactly the same letters with the same multiplicities, in any order) into the same
sublist. Return the list of groups; the order of the groups and the order of strings within a
group do not matter.

## Constraints

- `1 <= strs.size <= 10^4`
- `0 <= strs[i].length <= 100`
- `strs[i]` consists of lowercase English letters only.

## Examples

1. `strs = ["eat", "tea", "tan", "ate", "nat", "bat"]` ->
   `[["bat"], ["nat", "tan"], ["ate", "eat", "tea"]]` (some grouping of this shape; group/element
   order is unconstrained).
2. `strs = [""]` -> `[[""]]`
3. `strs = ["a"]` -> `[["a"]]`
