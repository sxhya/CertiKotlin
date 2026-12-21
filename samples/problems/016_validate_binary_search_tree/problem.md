# Validate Binary Search Tree

**Difficulty:** Medium
**Topics:** Tree, Binary Search Tree, DFS, Binary Tree

## Statement

You are given the root of a binary tree. Decide whether it is a valid binary search tree (BST).

A binary tree is a valid BST exactly when, for *every* node in it:

- every value in the node's left subtree is strictly less than the node's own value,
- every value in the node's right subtree is strictly greater than the node's own value, and
- both the left and right subtrees are themselves valid BSTs.

Note that the property must hold against *all* descendants, not just the node's immediate
children — a node can be smaller than its parent but still violate the BST property if it sits
too deep in the wrong subtree.

## Constraints

- The tree has between 1 and 10,000 nodes.
- Node values are 32-bit signed integers (`-2^31` to `2^31 - 1`).

## Examples

**Example 1**

Input: `root = [2,1,3]`
Output: `true`
Explanation: 1 < 2 < 3; every node satisfies the BST property.

**Example 2**

Input: `root = [5,1,4,null,null,3,6]`
Output: `false`
Explanation: 4 is the right child of 5, so everything under 4 must be greater than 5 — but 4's
own left child is 3, and 3 < 5.

**Example 3**

Input: `root = [5,4,6,null,null,3,7]`
Output: `false`
Explanation: 3 sits in the right subtree of 5 (reached via 5 -> 6 -> 3), so it must be greater
than 5, but 3 < 5.

## Encoding

`root` is a level-order array; `null` marks a missing child (standard LeetCode tree encoding).
