package problems.p006_longest_increasing_subsequence

class Solution {
    fun lengthOfLIS(nums: IntArray): Int {
        if (nums.isEmpty()) return 0
        val dp = IntArray(nums.size) { 1 }

        for (i in nums.size - 1 downTo 0) {
            for (j in i + 1 until nums.size) {
                if (nums[i] < nums[j]) {
                    dp[i] = maxOf(dp[i], 1 + dp[j])
                }
            }
        }

        return dp.max()
    }
}
