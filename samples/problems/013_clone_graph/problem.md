# Clone Graph

**Difficulty:** Medium
**Topics:** Graph, DFS/BFS, Hash Table
**Source:** https://leetcode.com/problems/clone-graph/

## Statement

Given a reference to a node in a connected, undirected graph, return a deep copy (clone) of the
graph: every node in the copy must be a brand-new object (not the same reference as any input
node), reachable from the returned node, with the same values and the same neighbor structure as
the original.

Each node has an integer value `val` and a list `neighbors` of adjacent nodes.

## Input/output encoding

`tests.json` encodes the graph as an adjacency list indexed by node value (1-based, matching
LeetCode's own convention): `adjList[i]` lists the neighbor values of the node whose value is
`i + 1`. For example `[[2, 4], [1, 3], [2, 4], [1, 3]]` describes 4 nodes where node 1 is adjacent
to nodes 2 and 4, node 2 is adjacent to nodes 1 and 3, etc. The `input` field `adjList` must be
turned into an actual `Node` graph (with value-`i+1` nodes and `neighbors` wired up) before calling
`cloneGraph`, and the returned `Node?` converted back to the same adjacency-list shape to compare
against `expected`.

Note that `expected` only captures the *shape* of the output graph. The additional requirement
that the cloned nodes are distinct objects from the input nodes (a true copy, not the same graph
returned back) cannot be expressed as a plain value and must be checked separately, e.g. by
asserting no returned node is reference-identical (`===`) to any input node.

## Constraints

- The number of nodes is in the range `[0, 100]`.
- `1 <= Node.val <= 100`; all `Node.val` are unique.
- The graph has no self-loops or repeated edges.
- The graph is connected (every node reachable from every other node), or empty.

## Examples

1. `adjList = [[2, 4], [1, 3], [2, 4], [1, 3]]` -> same shape back: `[[2, 4], [1, 3], [2, 4], [1, 3]]`.
2. `adjList = [[]]` (a single node with no neighbors) -> `[[]]`.
3. `adjList = []` (empty graph, `node` is `null`) -> `[]`.
