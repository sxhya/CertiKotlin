@file:ArendDefinitions("""
-- The water held by the lines at i and j: min(heights[i], heights[j]) * |i - j| (problem.md).
\func area (heights : Arr Int32) (i j : Nat) : Int =>
  minZ (toZ (nth heights i)) (toZ (nth heights j)) *Z pos (natSub i j Nat.+ natSub j i)
""")
package problems.p005_container_with_most_water

import certikotlin.spec.*

// Source: https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0011-container-with-most-water.kt

class Solution {
    fun maxArea(heights: IntArray): Int {
        preconditions(
            """leN 2 (alen heights)""",
            """leN (alen heights) 100000""",
            """\Pi (i : Nat) -> ltN i (alen heights) -> between 0 10000 (nth heights i)""",
        )
        postconditions(
            """\Pi (i j : Nat) -> ltN i (alen heights) -> ltN j (alen heights) -> not (eqN i j) -> area heights i j <=Z toZ result""",
            """\Sigma (i j : Nat) (ltN i (alen heights)) (ltN j (alen heights)) (not (eqN i j)) (area heights i j = toZ result)""",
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
