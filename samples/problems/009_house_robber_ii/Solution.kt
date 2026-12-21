@file:ArendDefinitions("""
-- A choice of houses: house i is robbed when `robbed i`. It is allowed when no two adjacent houses
-- are robbed. The houses form a circle, so with two or more houses the first and the last are
-- adjacent (problem.md, Statement).
\func Allowed (n : Nat) (robbed : Nat -> Bool) : \Type =>
  \Sigma (\Pi (i : Nat) -> ltN (suc i) n -> not (robbed i and robbed (suc i)))
         (leN 2 n -> not (robbed 0 and robbed (natSub n 1)))

-- The money taken by a choice of houses.
\func loot (h : Heap) (nums : Ref) (robbed : Nat -> Bool) : Int =>
  sumBelow (arrLength h nums) (\lam i => if (robbed i) (toZ (intAt h nums i)) (pos 0))
""")
package problems.p009_house_robber_ii

import certikotlin.spec.*

class Solution {
    fun rob(nums: IntArray): Int {
        preconditions(
            """leN 1 (arrLength heap nums)""",
            """leN (arrLength heap nums) 100""",
            """\Pi (i : Nat) -> ltN i (arrLength heap nums) -> between 0 1000 (intAt heap nums i)""",
        )
        postconditions(
            """\Pi (robbed : Nat -> Bool) -> Allowed (arrLength heap nums) robbed -> loot heap nums robbed <=Z toZ result""",
            """\Sigma (robbed : Nat -> Bool) (Allowed (arrLength heap nums) robbed) (loot heap nums robbed = toZ result)""",
        )
        if (nums.isEmpty()) return 0
        if (nums.size == 1) return nums[0]
        return maxOf(robRange(nums, 0, nums.size - 2), robRange(nums, 1, nums.size - 1))
    }

    private fun robRange(nums: IntArray, start: Int, end: Int): Int {
        var pre2 = 0
        var pre1 = 0
        var curr = 0
        for (i in start..end) {
            curr = maxOf(pre1, pre2 + nums[i])
            pre2 = pre1
            pre1 = curr
        }
        return curr
    }
}
