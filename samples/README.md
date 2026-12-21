# CertiKotlin samples

A corpus of ~30 medium-to-hard algorithmic problems (LeetCode / competitive-programming style),
each with a Kotlin solution sourced from a real public implementation, a human-readable spec, and
a batch of test cases. Collected as sample material for CertiKotlin.

## Layout

```
samples/
  README.md
  problems/
    001_three_sum/
      meta.json
      problem.md
      Solution.kt
      tests.json
    002_.../
    ...
```

Each problem directory is named `NNN_slug` where `NNN` is a zero-padded 3-digit id (001-030) and
`slug` is a lower_snake_case short name. Every directory contains exactly these four files:

### `meta.json`

```json
{
  "id": 1,
  "slug": "three_sum",
  "title": "3Sum",
  "platform": "LeetCode",
  "problem_url": "https://leetcode.com/problems/3sum/",
  "difficulty": "Medium",
  "topics": ["Array", "Two Pointers", "Sorting"],
  "solution_source_url": "https://github.com/<owner>/<repo>/blob/<commit>/<path>",
  "solution_source_note": "Adapted from <repo name>; cleaned up / fixed <whatever>, if anything."
}
```

- `solution_source_url` must point at a real, publicly accessible Kotlin solution found on the
  internet (GitHub, GitLab, a blog, etc). If no public Kotlin solution could be found for a given
  problem after a genuine search, `solution_source_url` is `null` and `solution_source_note` says
  `"self-authored: no public Kotlin solution found"`.

### `problem.md`

A human-readable spec, **paraphrased in our own words** (not copy-pasted from the source platform,
for copyright reasons): Title, Difficulty, Topics, a clear statement of the problem, Constraints,
and a few worked Examples (input -> output, with brief explanation).

### `Solution.kt`

The adapted Kotlin solution. Starts with `package problems.pNNN_slug` and uses only the Kotlin
stdlib. The seven solutions kt2ard can translate (004, 005, 009, 016, 017, 019, 030) also carry
specifications, written from `problem.md` alone: `preconditions`/`postconditions` calls and an
`@file:ArendDefinitions` annotation (see `kt2ard/README.md`). These import `certikotlin.spec`, so a
plain kotlinc build needs `kt2ard/spec/certikotlin/spec/Spec.kt` among its sources; kt2ard adds it
automatically.
Keep the function/class signature close to the idiomatic LeetCode signature for that problem
(e.g. `class Solution { fun threeSum(nums: IntArray): List<List<Int>> }`).

### `tests.json`

A JSON array of test cases:

```json
[
  { "name": "example-1", "input": { "nums": [-1, 0, 1, 2, -1, -4] }, "expected": [[-1, -1, 2], [-1, 0, 1]] },
  { "name": "edge-empty", "input": { "nums": [] }, "expected": [] }
]
```

- `input` keys match the Kotlin function's parameter names.
- Trees are encoded as LeetCode-style level-order arrays with `null` for missing nodes.
- Graphs are encoded as adjacency lists (array of arrays of neighbor indices) or edge lists,
  documented per-problem in `problem.md` if not obvious.
- Include the worked examples from `problem.md` plus a handful of edge cases (empty/singleton
  input, duplicates, max-size-ish input, negative numbers, etc). Aim for 4-8 cases per problem.

## Index

30 problems, grouped in clusters of 5: Arrays & Hashing (001-005), Dynamic Programming (006-010),
Graphs (011-015), Trees (016-020), Backtracking (021-025), and Greedy/Heap/Binary-Search/Intervals
(026-030). All LeetCode Medium or Hard.

| id | title | difficulty | topics | source |
|----|-------|------------|--------|--------|
| 001 | 3Sum | Medium | Array, Two Pointers, Sorting | https://github.com/bddesai/LeetCode-Kotlin/blob/56275ae8179f832b2f0b0c70035bb20c42329778/src/two_pointer/ThreeSum.kt |
| 002 | Group Anagrams | Medium | Array, Hash Table, String, Sorting | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0049-group-anagrams.kt |
| 003 | Longest Consecutive Sequence | Medium | Array, Hash Table, Union Find | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0128-longest-consecutive-sequence.kt |
| 004 | Product of Array Except Self | Medium | Array, Prefix Sum | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0238-product-of-array-except-self.kt |
| 005 | Container With Most Water | Medium | Array, Two Pointers, Greedy | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0011-container-with-most-water.kt |
| 006 | Longest Increasing Subsequence | Medium | Array, Binary Search, Dynamic Programming | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0300-longest-increasing-subsequence.kt |
| 007 | Coin Change | Medium | Array, Dynamic Programming, Breadth-First Search | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0322-coin-change.kt |
| 008 | Edit Distance | Hard | String, Dynamic Programming | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0072-edit-distance.kt |
| 009 | House Robber II | Medium | Array, Dynamic Programming | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0213-house-robber-ii.kt |
| 010 | Word Break | Medium | String, Dynamic Programming, Trie | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0139-word-break.kt |
| 011 | Course Schedule | Medium | Graph, Topological Sort, BFS | https://github.com/JustAnotherSoftwareDeveloper/leetcode-solutions/blob/master/solutions/src/CourseSchedule.kt |
| 012 | Number of Islands | Medium | Graph, DFS, BFS, Matrix | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0200-number-of-islands.kt |
| 013 | Clone Graph | Medium | Graph, DFS, BFS, Hash Table | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0133-clone-graph.kt |
| 014 | Network Delay Time | Medium | Graph, Dijkstra, Shortest Path, Heap/Priority Queue | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0743-network-delay-time.kt |
| 015 | Word Ladder | Hard | Graph, BFS, Hash Table, String | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0127-word-ladder.kt |
| 016 | Validate Binary Search Tree | Medium | Tree, Binary Search Tree, DFS, Binary Tree | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0098-validate-binary-search-tree.kt |
| 017 | Lowest Common Ancestor of a Binary Tree | Medium | Tree, DFS, Binary Tree | https://github.com/javadev/LeetCode-in-Kotlin/blob/main/src/main/kotlin/g0201_0300/s0236_lowest_common_ancestor_of_a_binary_tree/Solution.kt |
| 018 | Serialize and Deserialize Binary Tree | Hard | Tree, DFS, BFS, Design, Binary Tree, String | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0297-serialize-and-deserialize-binary-tree.kt |
| 019 | Binary Tree Maximum Path Sum | Hard | Tree, DFS, Dynamic Programming, Binary Tree | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0124-binary-tree-maximum-path-sum.kt |
| 020 | Kth Smallest Element in a BST | Medium | Tree, Binary Search Tree, DFS, Binary Tree, Design | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0230-kth-smallest-element-in-a-bst.kt |
| 021 | Permutations II | Medium | Array, Backtracking | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0047-permutations-ii.kt |
| 022 | Combination Sum | Medium | Array, Backtracking | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0039-combination-sum.kt |
| 023 | N-Queens | Hard | Backtracking | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0051-n-queens.kt |
| 024 | Word Search | Medium | Array, Backtracking, Matrix | https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0079-word-search.kt |
| 025 | Sudoku Solver | Hard | Array, Backtracking, Matrix | https://github.com/javadev/LeetCode-in-Kotlin/blob/master/src/main/kotlin/g0001_0100/s0037_sudoku_solver/Solution.kt |
| 026 | Merge Intervals | Medium | Array, Sorting | https://github.com/neetcode-gh/leetcode/blob/55561bc4f5e106f40b62765286e45d325dba3f1f/kotlin/0056-merge-intervals.kt |
| 027 | Median of Two Sorted Arrays | Hard | Array, Binary Search, Divide and Conquer | https://github.com/neetcode-gh/leetcode/blob/55561bc4f5e106f40b62765286e45d325dba3f1f/kotlin/0004-median-of-two-sorted-arrays.kt |
| 028 | Top K Frequent Elements | Medium | Array, Hash Table, Bucket Sort, Heap | https://github.com/neetcode-gh/leetcode/blob/55561bc4f5e106f40b62765286e45d325dba3f1f/kotlin/0347-top-k-frequent-elements.kt |
| 029 | Task Scheduler | Medium | Array, Hash Table, Greedy, Heap, Counting | https://github.com/neetcode-gh/leetcode/blob/4a5605ebd27d78485bdadbcdf0c2d180237d05c0/kotlin/0621-task-scheduler.kt |
| 030 | Trapping Rain Water | Hard | Array, Two Pointers, Dynamic Programming, Stack | https://github.com/neetcode-gh/leetcode/blob/55561bc4f5e106f40b62765286e45d325dba3f1f/kotlin/0042-trapping-rain-water.kt |

Note: 027 (Median of Two Sorted Arrays) uses a simpler O(m+n) merge-based approach rather than the
problem's signature O(log(m+n)) binary-search approach. It is a correct solution to the stated
problem, just not the asymptotically optimal one.

## Notes / limitations

The corpus was assembled without a Kotlin compiler, but it has since been executed: all 30
`Solution.kt` files compile with Kotlin 2.4.10 (K2), and every case in every `tests.json` matches the
JVM result, honouring the `comparison` and `mode` annotations. The only compiler diagnostics are three
deprecation warnings in `026` for `list.last` (Java's `getLast()`). To rerun the check:
`./gradlew :kt2ard:checkSamples` (see `kt2ard/README.md`).
