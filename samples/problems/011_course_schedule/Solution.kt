package problems.p011_course_schedule

// Source: https://github.com/JustAnotherSoftwareDeveloper/leetcode-solutions/blob/master/solutions/src/CourseSchedule.kt
// Kahn's algorithm: repeatedly remove courses with no remaining prerequisites; if every course
// is eventually removed, the prerequisite graph has no cycle and all courses can be finished.
class Solution {
    fun canFinish(numCourses: Int, prerequisites: Array<IntArray>): Boolean {
        val postReq: MutableMap<Int, MutableSet<Int>> = mutableMapOf()
        val preReq: MutableMap<Int, MutableSet<Int>> = mutableMapOf()
        for (i in 0 until numCourses) {
            preReq[i] = mutableSetOf()
            postReq[i] = mutableSetOf()
        }
        prerequisites.forEach {
            postReq[it[1]]!!.add(it[0])
            preReq[it[0]]!!.add(it[1])
        }

        val queue = preReq.filter { it.value.isEmpty() }.map { it.key }.toMutableList()

        while (queue.isNotEmpty()) {
            val course = queue.removeAt(0)
            val children = postReq[course]!!
            children.filter {
                preReq[it]!!.remove(course)
                preReq[it]!!.isEmpty()
            }.forEach { queue.add(it) }
        }

        return preReq.all { it.value.isEmpty() }
    }
}
