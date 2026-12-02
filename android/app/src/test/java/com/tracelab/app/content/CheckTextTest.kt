package com.tracelab.app.content

import com.tracelab.app.session.TestBench
import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.repair.CheckId
import com.tracelab.engine.repair.RepairVerdict
import com.tracelab.engine.scenario.Pose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckTextTest {
    private fun assertFits(lines: List<CheckLine>) {
        for (l in lines) {
            assertTrue("${l.id}: ${l.value}", l.value.length <= 26)
            assertTrue("${l.id}: ${l.subs}", l.subs.size <= 2 && l.subs.all { it.length <= CheckText.SUB_BUDGET && !it.endsWith("…") })
        }
    }

    @Test
    fun theAcceptedHeroReadsEightNewSegmentsOnItsOwnLine() {
        val t = TestBench()
        t.acceptTrial2()
        val lines = CheckText.lines(t.state.verdict, t.state.liveFit, t.state.xyLimitMm, t.state.unedited)
        val copper = lines.first { it.id == CheckId.COPPER }
        assertEquals(listOf("8 new segments · 0 dangling ends", "0 clearance violations"), copper.subs)
        assertEquals("L1→C3 routed 23.47 mm", lines.first { it.id == CheckId.LOOP }.value)
        assertEquals("4 of 4 pass", CheckText.badge(t.state.verdict))
        assertFits(lines)
    }

    @Test
    fun aRejectedPoseAndAZoneOnlyReconnectStayWithinTheCard() {
        val t = TestBench()
        val rejected = CheckText.lines(t.state.verdict, t.state.liveFit, t.state.xyLimitMm, t.state.unedited)
        assertFalse(rejected.first { it.id == CheckId.FIT }.pass!!)
        assertFits(rejected)
        t.send(Command.SelectBoard(2))
        t.lanes.settle(t.lanes.loader, t.lanes.worker)
        t.send(Command.Place(Pose(122.50, 78.10, 90.0), "Moved"))
        t.verify()
        val led = CheckText.lines(t.state.verdict, t.state.liveFit, t.state.xyLimitMm, t.state.unedited)
        assertTrue(led.first { it.id == CheckId.COPPER }.value, led.first { it.id == CheckId.COPPER }.value.contains("by pour"))
        assertFits(led)
    }

    @Test
    fun pendingRowsAreNeutralAndEmptyVerdictsSayWhy() {
        val t = TestBench()
        t.send(Command.DragBy(0.5, 0.0))
        val pending = CheckText.lines(null, t.state.liveFit, t.state.xyLimitMm, false)
        assertTrue(pending.filter { it.id != CheckId.FIT }.all { it.pass == null })
        val lid = t.state.lid
        assertEquals("Outside allowed area", CheckText.badge(RepairVerdict(lid, Pose(0.0, 0.0, 0.0), false, emptyList(), null, null, null, emptyList(), 0.0)))
        assertEquals("No checks run", CheckText.badge(RepairVerdict(lid, Pose(0.0, 0.0, 0.0), true, emptyList(), null, null, null, emptyList(), 0.0)))
        assertNull(CheckText.badge(null))
    }

    @Test
    fun gapsRoundHalfUpLikeTheResultsPage() {
        assertEquals("+0.48", signed(0.47499999999999))
        assertEquals("+0.48", signed(0.475))
        assertEquals("−2.06", signed(-2.06))
        assertEquals("+0.550", signed(0.55, 3))
    }
}
