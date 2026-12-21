@file:ArendDefinitions("""
-- The largest of f 0, ..., f i.
\func maxUpTo (i : Nat) (f : Nat -> Int) : Int \elim i
  | 0 => f 0
  | suc i => maxZ (maxUpTo i f) (f (suc i))

-- The water above bar i: it is held by the tallest bar on each side (bar i included), so it rises
-- to the lower of the two, minus bar i's own height, and never below zero (problem.md).
\func water (h : Heap) (height : Ref) (i : Nat) : Int =>
  \let | bar => \lam (j : Nat) => toZ (intAt h height j)
       | left => maxUpTo i bar
       | right => maxUpTo (natSub (natSub (arrLength h height) 1) i) (\lam k => bar (i Nat.+ k))
  \in maxZ (pos 0) (minZ left right -Z bar i)
""")
package problems.p030_trapping_rain_water

import certikotlin.spec.*

import kotlin.math.max

class Solution {
    fun trap(height: IntArray): Int {
        preconditions(
            """leN 1 (arrLength heap height)""",
            """leN (arrLength heap height) 20000""",
            """\Pi (i : Nat) -> ltN i (arrLength heap height) -> between 0 100000 (intAt heap height i)""",
        )
        postconditions(
            """toZ result = sumBelow (arrLength heap height) (water heap height)""",
        )
        var volumeOfWaterTrapped = 0
        var l = 0
        var r = height.lastIndex
        var currentLeftMax = -1
        var currentRightMax = -1

        while (l < r) {
            if (height[l] <= height[r]) {
                currentLeftMax = max(currentLeftMax, height[l])
                l++
                volumeOfWaterTrapped += (currentLeftMax - height[l]).coerceAtLeast(0)
            } else {
                currentRightMax = max(currentRightMax, height[r])
                r--
                volumeOfWaterTrapped += (currentRightMax - height[r]).coerceAtLeast(0)
            }
        }
        return volumeOfWaterTrapped
    }
}
