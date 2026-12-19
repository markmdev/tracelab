package com.tracelab.app.session

import com.tracelab.app.content.CheckText
import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.repair.CheckId
import com.tracelab.engine.scenario.Boards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColdStartTest {
    private fun line(t: TestBench, id: CheckId) = CheckText.lines(t.state.verdict.takeIf { t.state.verified }, t.state.liveFit, t.state.xyLimitMm, t.state.unedited).first { it.id == id }

    @Test
    fun theFirstChecksLandWithoutReroutingAnUnmovedPart() {
        val t = TestBench()
        assertTrue(t.state.verified)
        assertNull(t.state.verdict!!.reroute)
        assertEquals(listOf(false, true, true, true), t.state.verdict!!.checks.map { it.pass })
        assertEquals("Original copper intact", line(t, CheckId.COPPER).value)
        assertFalse(t.state.exportReady)
    }

    @Test
    fun everyBoardSwitchShowsTheBaselineLengthForItsUneditedCopper() {
        val t = TestBench()
        val expected = listOf("L1→C3 routed 19.30 mm" to "baseline 19.30 · allowance +4.5", "R25→U6 routed 8.27 mm" to "baseline 8.27 · allowance +4.0", "F1→C3 routed 8.79 mm" to "baseline 8.79 · allowance +8.0")
        Boards.ALL.indices.forEach { i ->
            t.send(Command.SelectBoard(i))
            t.lanes.settle(t.lanes.loader, t.lanes.worker)
            assertTrue(Boards.ALL[i].id, t.state.verified)
            assertNull(Boards.ALL[i].id, t.state.verdict!!.reroute)
            val loop = line(t, CheckId.LOOP)
            assertEquals(expected[i].first, loop.value)
            assertEquals(expected[i].second, loop.subs.first())
        }
    }

    @Test
    fun resetReturnsToTheDesignedCopperAndAMoveBringsTheRouterBack() {
        val t = TestBench()
        t.acceptTrial2()
        assertNotNull(t.state.verdict!!.reroute)
        assertTrue(t.state.exportReady)
        t.send(Command.Reset)
        t.verify()
        assertNull(t.state.verdict!!.reroute)
        assertFalse(t.state.exportReady)
        t.send(Command.DragBy(0.5, 0.0))
        t.send(Command.DragEnd)
        t.verify()
        assertNotNull(t.state.verdict!!.reroute)
    }
}
