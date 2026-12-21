@file:ArendDefinitions("""
-- answer[i] is the product of every element of nums except nums[i] (problem.md, Statement).
\func productExcept (h : Heap) (nums : Ref) (i : Nat) : Int =>
  productBelow (arrLength h nums) (\lam j => if (eqN j i) (pos 1) (toZ (intAt h nums j)))

-- The product of nums[lo], ..., nums[hi - 1].
\func productRange (h : Heap) (nums : Ref) (lo hi : Nat) : Int =>
  productBelow (natSub hi lo) (\lam j => toZ (intAt h nums (lo Nat.+ j)))

\func fitsInt32 (z : Int) : Bool => (-2147483648 <=Z z) and (z <=Z 2147483647)
""")
package problems.p004_product_of_array_except_self

import certikotlin.spec.*

// Source: https://github.com/neetcode-gh/leetcode/blob/main/kotlin/0238-product-of-array-except-self.kt

class Solution {
    fun productExceptSelf(nums: IntArray): IntArray {
        preconditions(
            """leN 2 (arrLength heap nums)""",
            """leN (arrLength heap nums) 100000""",
            """\Pi (i : Nat) -> ltN i (arrLength heap nums) -> between (-30) 30 (intAt heap nums i)""",
            """\Pi (k : Nat) -> leN k (arrLength heap nums) -> fitsInt32 (productRange heap nums 0 k)""",
            """\Pi (k : Nat) -> leN k (arrLength heap nums) -> fitsInt32 (productRange heap nums k (arrLength heap nums))""",
        )
        postconditions(
            """isArrayOf heap' result kInt""",
            """arrLength heap' result = arrLength heap nums""",
            """\Pi (i : Nat) -> ltN i (arrLength heap nums) -> fitsInt32 (productExcept heap nums i) -> toZ (intAt heap' result i) = productExcept heap nums i""",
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
