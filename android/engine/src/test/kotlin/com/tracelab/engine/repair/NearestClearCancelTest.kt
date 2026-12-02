package com.tracelab.engine.repair

import com.tracelab.engine.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NearestClearCancelTest {
    private val verifier = RepairVerifier(Fixtures.spec, Fixtures.cosmetic, Fixtures.rules, Fixtures.lidA)

    @Test
    fun aStaleSearchStopsBeforeVerifyingAnyPose() {
        val result = NearestClearPose.search(verifier, cancelled = { true })
        assertTrue(result.cancelled)
        assertNull(result.verdict)
        assertEquals(0, result.fullEvaluations)
    }

    @Test
    fun aSearchCancelledMidwayStopsAtTheNextPose() {
        var checks = 0
        val result = NearestClearPose.search(verifier, cancelled = { ++checks > 3 })
        assertTrue(result.cancelled)
        assertNull(result.verdict)
        assertTrue("${result.fullEvaluations}", result.fullEvaluations <= 3)
    }
}
