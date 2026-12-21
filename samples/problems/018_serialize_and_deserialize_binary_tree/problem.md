# Serialize and Deserialize Binary Tree

**Difficulty:** Hard
**Topics:** Tree, DFS, BFS, Design, Binary Tree, String

## Statement

Design an algorithm that turns a binary tree into a single string (`serialize`), and another that
rebuilds a tree with the exact same shape and node values from that string (`deserialize`). The
two operations only need to be compatible with each other — there is no fixed wire format to
match — but for any binary tree, including one with negative values, nulls anywhere, or no nodes
at all, `deserialize(serialize(root))` must reproduce a tree identical to `root`.

## Constraints

- The number of nodes is between 0 and 10,000.
- Node values are 32-bit signed integers (can be negative).

## Examples

**Example 1**

Input: `root = [1,2,3,null,null,4,5]`
`serialize(root)` produces some string encoding this shape; `deserialize` of that string
reproduces a tree with the same level-order array `[1,2,3,null,null,4,5]`.

**Example 2**

Input: `root = []` (an empty tree)
`deserialize(serialize(root))` is also an empty tree.

**Example 3**

Input: `root = [1]`
Round-tripping reproduces the single-node tree `[1]`.

## Encoding

`root` is a level-order array (`null` marks a missing child). Since the string format is an
implementation detail, a test harness should check that `deserialize(serialize(root))` yields a
tree whose level-order array equals `expected` (which is just `root` again), rather than
comparing serialized strings directly.
