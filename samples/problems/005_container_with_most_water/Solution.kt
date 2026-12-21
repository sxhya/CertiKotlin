@file:ArendDefinitions("""
-- The water held by the lines at i and j: min(heights[i], heights[j]) * |i - j| (problem.md).
\func area (h : Heap) (heights : Ref) (i j : Nat) : Int =>
  minZ (toZ (intAt h heights i)) (toZ (intAt h heights j)) *Z pos (natSub i j Nat.+ natSub j i)
""")
package problems.p005_container_with_most_water

import certikotlin.spec.*

// Source: https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0011-container-with-most-water.kt

class Solution {
    fun maxArea(heights: IntArray): Int {
        preconditions(
            """leN 2 (arrLength heap heights)""",
            """leN (arrLength heap heights) 100000""",
            """\Pi (i : Nat) -> ltN i (arrLength heap heights) -> between 0 10000 (intAt heap heights i)""",
        )
        postconditions(
            """\Pi (i j : Nat) -> ltN i (arrLength heap heights) -> ltN j (arrLength heap heights) -> not (eqN i j) -> area heap heights i j <=Z toZ result""",
            """\Sigma (i j : Nat) (ltN i (arrLength heap heights)) (ltN j (arrLength heap heights)) (not (eqN i j)) (area heap heights i j = toZ result)""",
        )

        if (heights.isEmpty()) return 0

        val size = heights.size
        var lo = 0
        var hi = size - 1
        var maxArea = 0

        while (lo < hi) {
            val area = minOf(heights[lo], heights[hi]) * (hi - lo)
            maxArea = maxOf(maxArea, area)

            if (heights[lo] < heights[hi])
                ++lo
            else --hi
        }

        return maxArea
    }
}
