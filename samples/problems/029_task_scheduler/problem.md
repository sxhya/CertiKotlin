# Task Scheduler

**Difficulty:** Medium
**Topics:** Array, Hash Table, Greedy, Heap, Counting
**Source:** https://leetcode.com/problems/task-scheduler/

## Statement

You're given a list of tasks, each labeled with an uppercase letter, and a cooldown number `n`. A
CPU can run one task per time unit, or sit idle for a unit. The same task label can't run again
until at least `n` other time units have passed since its last run (those units can be filled by
other labels, or by idling). Return the minimum number of time units needed to finish every task in
the list.

## Constraints

- `1 <= tasks.length <= 10^4`
- `tasks[i]` is an uppercase English letter (`'A'`-`'Z'`).
- `0 <= n <= 100`

## Examples

1. `tasks=[A,A,A,B,B,B], n=2 -> 8` — one valid schedule is `A B idle A B idle A B`.
2. `tasks=[A,A,A,B,B,B], n=0 -> 6` — no cooldown needed, run them back-to-back in any order.
3. `tasks=[A,A,A,A,A,A,B,C,D,E,F,G], n=2 -> 16` — `A` is so frequent it forces idle slots even
   though there are plenty of other distinct tasks to interleave with.
