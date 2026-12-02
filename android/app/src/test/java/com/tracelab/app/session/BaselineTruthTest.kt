package com.tracelab.app.session

import com.tracelab.app.content.CheckText
import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.repair.CheckId
import com.tracelab.engine.scenario.Boards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineTruthTest {
    private fun copper(t: TestBench) = CheckText.lines(t.state.verdict.takeIf { t.state.verified }, t.state.liveFit, t.state.xyLimitMm, t.state.unedited).first { it.id == CheckId.COPPER }

    private fun field(t: TestBench, key: String) = t.bench.also { it.markInteractive(1) }.readback().split("; ").first { it.startsWith("$key=") }.substringAfter('=')

    @Test
    fun everyBoardOpensOnItsOriginalCopperWithNothingRerouted() {
        val t = TestBench()
        Boards.ALL.indices.forEach { i ->
            t.send(Command.SelectBoard(i))
            t.lanes.settle(t.lanes.loader, t.lanes.worker)
            assertEquals(Boards.ALL[i].id, t.state.spec.id)
            assertTrue(t.state.verified)
            assertTrue(t.state.unedited)
            val line = copper(t)
            assertEquals(Boards.ALL[i].id, "Original copper intact", line.value)
            assertTrue(line.subs.toString(), line.subs.first() == "Unedited baseline · 0 new segments")
            assertEquals(true, line.pass)
            assertEquals("0", field(t, "rerouted"))
            assertEquals("0", field(t, "newSegments"))
        }
    }

    @Test
    fun movingThePartReportsTheRerouteAndResetRestoresTheBaseline() {
        val t = TestBench()
        t.acceptTrial2()
        assertFalse(t.state.unedited)
        val line = copper(t)
        assertEquals("2 pads rerouted", line.value)
        assertEquals("8 new segments · 0 dangling ends", line.subs.first())
        assertEquals("8", field(t, "newSegments"))
        t.send(Command.Reset)
        t.verify()
        assertTrue(t.state.unedited)
        assertEquals("Original copper intact", copper(t).value)
    }

    @Test
    fun callOneOfTheRecordedRunSaysNoPoseWasReturned() {
        val t = TestBench()
        t.send(Command.ReplayRecorded("trial-2"))
        t.lanes.settle(t.lanes.ai)
        assertEquals("Call 1 of 3: no pose returned (token limit)", t.state.ai!!.status)
        t.lanes.fireDelayed()
        assertTrue(t.state.ai!!.status, t.state.ai!!.status.startsWith("Call 2 of 3: rejected by the Kotlin checks"))
    }

    @Test
    fun thermalOverlayStartsOffAndStaysOffAcrossBoardsUntilALoadIsPicked() {
        val t = TestBench()
        assertFalse(t.state.thermal.enabled)
        t.send(Command.SelectBoard(2))
        t.lanes.settle(t.lanes.loader, t.lanes.worker)
        assertFalse(t.state.thermal.enabled)
        t.send(Command.LoadStep(0))
        assertTrue(t.state.thermal.enabled)
    }
}
