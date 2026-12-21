# Network Delay Time

**Difficulty:** Medium
**Topics:** Graph, Dijkstra's Algorithm, Shortest Path
**Source:** https://leetcode.com/problems/network-delay-time/

## Statement

There are `n` network nodes labeled `1` to `n`. You are given a list `times` of directed edges,
where `times[i] = (u_i, v_i, w_i)` means it takes `w_i` time units for a signal to travel from
node `u_i` to node `v_i`. A signal is sent from node `k`. Return the minimum time it takes for the
signal to reach every node. If it is impossible for the signal to reach all `n` nodes, return `-1`.

## Input encoding

`times` is given as an array of 3-element arrays `[u, v, w]` (a directed, weighted edge list).

## Constraints

- `1 <= k <= n <= 100`
- `1 <= times.length <= 6000`
- `times[i].length == 3`
- `1 <= u_i, v_i <= n`, `u_i != v_i`
- `0 <= w_i <= 100`
- All pairs `(u_i, v_i)` are distinct.

## Examples

1. `times = [[2,1,1],[2,3,1],[3,4,1]]`, `n = 4`, `k = 2` -> `2`. Node 2 reaches node 1 and node 3 in
   1 unit each, then node 4 via node 3 one unit later — the longest of these shortest paths is 2.
2. `times = [[1,2,1]]`, `n = 2`, `k = 1` -> `1`.
3. `times = [[1,2,1]]`, `n = 2`, `k = 2` -> `-1`. There is no edge back from node 2 to node 1, so
   node 1 is unreachable from node 2.
