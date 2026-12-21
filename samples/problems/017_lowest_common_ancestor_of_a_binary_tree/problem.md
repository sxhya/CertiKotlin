# Lowest Common Ancestor of a Binary Tree

**Difficulty:** Medium
**Topics:** Tree, DFS, Binary Tree

## Statement

Given the root of a binary tree and two of its nodes, `p` and `q`, find their lowest common
ancestor (LCA).

The LCA of two nodes `p` and `q` is the deepest node in the tree that has both `p` and `q` as
descendants, where a node is considered a descendant of itself.

## Constraints

- The tree has between 2 and 10^5 nodes.
- All node values are unique.
- Both `p` and `q` are guaranteed to exist somewhere in the tree, and `p != q`.

## Examples

**Example 1**

Input: `root = [3,5,1,6,2,0,8,null,null,7,4]`, `p = 5`, `q = 1`
Output: `3`
Explanation: 5 and 1 sit in different subtrees of the root (3), so 3 itself is their LCA.

**Example 2**

Input: `root = [3,5,1,6,2,0,8,null,null,7,4]`, `p = 5`, `q = 4`
Output: `5`
Explanation: 4 lives inside the subtree rooted at 5 (via 5 -> 2 -> 4); since a node counts as its
own ancestor, 5 is the LCA.

**Example 3**

Input: `root = [1,2]`, `p = 1`, `q = 2`
Output: `1`

## Encoding

`root` is a level-order array (`null` marks a missing child). Because all values in a test tree
are unique, `p` and `q` are given simply as the *values* of the target nodes, and `expected` is
the value of the LCA node — a test harness should locate the nodes with those values in the
constructed tree before calling `lowestCommonAncestor`.
