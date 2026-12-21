# Course Schedule

**Difficulty:** Medium
**Topics:** Graph, Topological Sort, BFS
**Source:** https://leetcode.com/problems/course-schedule/

## Statement

There are `numCourses` courses, labeled `0` through `numCourses - 1`. You are given a list of
prerequisite pairs `prerequisites`, where each entry `[a, b]` means course `a` can only be taken
after course `b` has been completed. Decide whether it is possible to finish every course, i.e.
whether the "must take before" relation contains no cycle.

## Constraints

- `1 <= numCourses <= 2000`
- `0 <= prerequisites.length <= 5000`
- `prerequisites[i].length == 2`
- `0 <= a_i, b_i < numCourses`
- All pairs `[a_i, b_i]` are distinct.

## Examples

1. `numCourses = 2`, `prerequisites = [[1, 0]]` -> `true`. Take course 0 first, then course 1.
2. `numCourses = 2`, `prerequisites = [[1, 0], [0, 1]]` -> `false`. Course 1 needs course 0 and
   course 0 needs course 1 — a two-node cycle, so neither can be scheduled first.
3. `numCourses = 5`, `prerequisites = [[1, 0], [2, 0], [3, 1], [3, 2], [4, 3]]` -> `true`. The
   dependency graph is a DAG; a valid order is 0, 1, 2, 3, 4.
