package com.tracelab.engine.repair

import com.tracelab.engine.Fixtures
import com.tracelab.engine.scenario.Boards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NearestClearCountTest {
    @Test
    fun aSearchThatStopsAtTheFirstClearPoseCountsOnlyThePosesItScreened() {
        val expected = mapOf("esp32-fc-rev2/A" to 1571, "esp32-fc-rev2/B" to 2567, "pico-ice/A" to 71, "ws2812-controller/A" to 245)
        val seen = LinkedHashMap<String, Int>()
        for (spec in Boards.ALL) {
            for (v in Fixtures.verifiers(spec)) {
                val where = "${spec.id}/${v.variant.id}"
                var visits = 0
                val result = NearestClearPose.search(v, cancelled = { visits++; false })
                assertTrue("$where found a clear pose", result.verdict!!.repaired)
                assertEquals("$where: poses screened", visits, result.posesTried)
                assertTrue("$where: stopped early, yet reports ${result.posesTried} of ${result.posesInBounds} poses", result.posesTried < result.posesInBounds)
                assertTrue(where, result.fullEvaluations <= result.posesTried)
                seen[where] = result.posesTried
            }
        }
        assertEquals(expected, seen)
    }
}
