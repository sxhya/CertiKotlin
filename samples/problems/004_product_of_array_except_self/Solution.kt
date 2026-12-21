package problems.p004_product_of_array_except_self

// Source: https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0238-product-of-array-except-self.kt

class Solution {
    fun productExceptSelf(nums: IntArray): IntArray {
        val res = IntArray(nums.size)

        var prefix = 1

        for (i in 0 until nums.size) {
            res[i] = prefix
            prefix *= nums[i]
        }

        var postfix = 1
        for (i in nums.size - 1 downTo 0) {
            res[i] *= postfix
            postfix *= nums[i]
        }

        return res
    }
}
