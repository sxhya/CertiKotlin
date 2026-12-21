package problems.p022_combination_sum

class Solution {
    fun combinationSum(candidates: IntArray, target: Int): List<List<Int>> {
        val res = mutableListOf<List<Int>>()
        dfs(candidates, target, 0, mutableListOf(), res)
        return res
    }

    private fun dfs(
        nums: IntArray,
        target: Int,
        idx: Int,
        list: MutableList<Int>,
        res: MutableList<List<Int>>
    ) {
        if (target == 0) {
            res.add(ArrayList(list))
            return
        }

        if (idx >= nums.size || target < 0) return

        for (i in idx until nums.size) {
            list.add(nums[i])
            dfs(nums, target - nums[i], i, list, res)
            list.removeAt(list.size - 1)
        }
    }
}
