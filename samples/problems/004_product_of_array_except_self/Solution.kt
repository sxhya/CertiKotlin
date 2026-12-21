@file:ArendDefinitions("""
-- answer[i] is the product of every element of nums except nums[i] (problem.md, Statement).
\func productExcept (nums : Arr Int32) (i : Nat) : Int =>
  productBelow (alen nums) (\lam j => if (eqN j i) (pos 1) (toZ (nth nums j)))

-- The product of nums[lo], ..., nums[hi - 1].
\func productRange (nums : Arr Int32) (lo hi : Nat) : Int =>
  productBelow (natSub hi lo) (\lam j => toZ (nth nums (lo Nat.+ j)))

\func fitsInt32 (z : Int) : Bool => (-2147483648 <=Z z) and (z <=Z 2147483647)
""")
package problems.p004_product_of_array_except_self

import certikotlin.spec.*

// Source: https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0238-product-of-array-except-self.kt

class Solution {
    fun productExceptSelf(nums: IntArray): IntArray {
        preconditions(
            """leN 2 (alen nums)""",
            """leN (alen nums) 100000""",
            """\Pi (i : Nat) -> ltN i (alen nums) -> between (-30) 30 (nth nums i)""",
            """\Pi (k : Nat) -> leN k (alen nums) -> fitsInt32 (productRange nums 0 k)""",
            """\Pi (k : Nat) -> leN k (alen nums) -> fitsInt32 (productRange nums k (alen nums))""",
        )
        postconditions(
            """alen result = alen nums""",
            """\Pi (i : Nat) -> ltN i (alen nums) -> fitsInt32 (productExcept nums i) -> toZ (nth result i) = productExcept nums i""",
        )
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
