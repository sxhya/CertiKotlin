# Binary Tree Maximum Path Sum

**Difficulty:** Hard
**Topics:** Tree, DFS, Dynamic Programming, Binary Tree

## Statement

A *path* in a binary tree is any sequence of nodes where each consecutive pair in the sequence is
connected by an edge; a node may not appear more than once in the sequence, and the path is not
required to pass through the root (or through any particular node at all).

The *path sum* is the sum of the values of the nodes on the path (a single node, by itself, is
already a valid path).

Given the root of a binary tree, return the largest path sum achievable over any non-empty path
in the tree.

## Constraints

- The number of nodes is between 1 and 30,000.
- Node values are between -1000 and 1000.

## Examples

**Example 1**

Input: `root = [1,2,3]`
Output: `6`
Explanation: The best path is `2 -> 1 -> 3`, summing to `2 + 1 + 3 = 6`.

**Example 2**

Input: `root = [-10,9,20,null,null,15,7]`
Output: `42`
Explanation: The best path is `15 -> 20 -> 7`, summing to `42`. It skips the root entirely, since
attaching `-10` would only make the sum worse.

**Example 3**

Input: `root = [-3]`
Output: `-3`
Explanation: A lone node is itself a valid path.

## Encoding

`root` is a level-order array (`null` marks a missing child).
