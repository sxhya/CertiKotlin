# Kth Smallest Element in a BST

**Difficulty:** Medium
**Topics:** Tree, Binary Search Tree, DFS, Binary Tree, Design

## Statement

Given the root of a binary search tree and an integer `k`, return the `k`-th smallest value among
all the node values in the tree. `k` is 1-indexed, so `k = 1` asks for the smallest value overall.

## Constraints

- The number of nodes is between 1 and 10,000.
- `1 <= k <= ` number of nodes in the tree.
- `0 <= Node.val <= 10,000`.

## Examples

**Example 1**

Input: `root = [3,1,4,null,2]`, `k = 1`
Output: `1`
Explanation: Sorted, the values are `[1,2,3,4]`; the 1st smallest is `1`.

**Example 2**

Input: `root = [5,3,6,2,4,null,null,1]`, `k = 3`
Output: `3`
Explanation: Sorted, the values are `[1,2,3,4,5,6]`; the 3rd smallest is `3`.

**Example 3**

Input: `root = [1]`, `k = 1`
Output: `1`

## Encoding

`root` is a level-order array (`null` marks a missing child).
