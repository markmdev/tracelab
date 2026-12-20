package com.tracelab.app.session

import com.tracelab.app.content.aiStatus
import com.tracelab.app.content.receipt
import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.pipeline.BoardFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PanelTruthTest {
    private val heroLidB = "flight_controller_rev2-tracelab-lid-b"

    private fun onBoard(index: Int): TestBench {
        val t = TestBench()
        t.send(Command.SelectBoard(index))
        t.lanes.settle(t.lanes.loader, t.lanes.worker)
        return t
    }

    private fun search(t: TestBench) {
        t.send(Command.NearestClear)
        t.lanes.settle(t.lanes.search, t.lanes.worker)
        assertTrue(t.state.nearest!!.pass)
    }

    @Test
    fun theVerificationToleranceTableIsTheStackTheFitCheckUsedOnEveryBoard() {
        val expected = listOf("esp32-fc-rev2" to (0.30 to 0.66), "pico-ice" to (0.05 to 0.41), "ws2812-controller" to (0.50 to 0.86))
        expected.forEachIndexed { i, (id, mm) ->
            val t = onBoard(i)
            assertEquals(id, t.state.spec.id)
            val lines = t.state.zTolerances
            assertEquals("$id package height tolerance", "Package height" to mm.first, lines.last().let { it.first to Math.round(it.second * 100) / 100.0 })
            assertEquals("$id Z stack", mm.second, lines.sumOf { it.second }, 1e-9)
            assertEquals("$id: the table adds up to the stack in the fit result", t.state.liveFit!!.zStack!!, lines.sumOf { it.second }, 1e-9)
        }
    }

    @Test
    fun aProbeResultNeverCarriesOverToAnotherLid() {
        val t = TestBench()
        assertEquals("B", t.state.lid.id)
        t.send(Command.ProbesMeasured(ProbeReport(12, 12, 0.004)))
        assertNotNull(t.state.probes)
        t.send(Command.SelectLid("A"))
        assertNull("Lid B's probes are shown under Lid A", t.state.probes)
        t.send(Command.ProbesMeasured(ProbeReport(12, 12, 0.004)))
        t.send(Command.ReplayRecorded("trial-2"))
        assertEquals("B", t.state.lid.id)
        assertNull("Lid A's probes are shown under Lid B after a replay switched lids", t.state.probes)
    }

    @Test
    fun draggingOffTheNearestClearPoseDropsItsSummary() {
        val t = onBoard(2)
        search(t)
        assertTrue(t.state.message!!.startsWith("Nearest clear pose"))
        val start = t.state.startPose
        t.send(Command.DragBy(start.x - t.state.pose.x, start.y - t.state.pose.y))
        t.send(Command.DragEnd)
        t.verify()
        assertFalse("back under the rib the checks fail", t.state.verdict!!.pass)
        assertNull("a clashing pose still shows the search's passing summary", t.state.nearest)
        assertNull("a clashing pose still shows the search's message", t.state.message)
    }

    @Test
    fun switchingLidsDropsTheOtherLidsNearestClearSummary() {
        val t = TestBench()
        t.send(Command.SelectLid("A"))
        t.verify()
        search(t)
        t.send(Command.SelectLid("B"))
        assertNull("Lid A's search summary is shown under Lid B", t.state.nearest)
        assertNull(t.state.message)
    }

    @Test
    fun theLocalSearchOnBoard1ReplacesTheReplayedTrialInsteadOfSittingUnderIt() {
        val t = TestBench()
        t.acceptTrial2()
        assertTrue(t.state.ai!!.accepted)
        search(t)
        assertTrue(t.state.repaired)
        assertNull("the card still credits the recorded trial for the search's pose", t.state.ai)
        t.send(Command.Reset)
        t.verify()
        assertTrue(t.state.unedited)
        assertNull(t.state.nearest)
    }

    @Test
    fun aFailedJsonCompanionNeverClaimsNothingWasWritten() {
        val t = TestBench()
        assertTrue(File(t.exportDir, "$heroLidB.json").mkdirs())
        t.acceptTrial2()
        t.send(Command.Export)
        t.verify()
        val pcb = File(t.exportDir, "$heroLidB.kicad_pcb")
        assertTrue(pcb.isFile)
        val r = receipt(t.state)!!
        val words = "${r.title} ${r.detail} ${r.next}"
        assertFalse(r.ok)
        assertFalse("the board file is on disk, yet the receipt says: $words", words.contains("Nothing was written"))
        assertEquals(pcb.name, r.file)
        assertTrue(words, r.next.startsWith("The board file was written."))
        assertTrue(words, r.detail.contains(BoardFiles.sha256(pcb.readBytes()).take(12)))
    }

    @Test
    fun aFailedBoardWriteSaysTheBoardWasNotSaved() {
        val blocker = java.nio.file.Files.createTempFile("tracelab-not-a-dir", ".bin").toFile()
        val t = TestBench(exportDir = File(blocker, "exports"))
        t.acceptTrial2()
        t.send(Command.Export)
        t.verify()
        val r = receipt(t.state)!!
        assertFalse(r.ok)
        assertTrue(r.next, r.next.startsWith("The board was not saved."))
        assertEquals(emptyList<String>(), t.files())
    }

    @Test
    fun aDragOffAnAcceptedReplayDropsItsAcceptance() {
        val t = TestBench()
        t.acceptTrial2()
        assertTrue(aiStatus(t.state), aiStatus(t.state).startsWith("Accepted on call 3"))
        val start = t.state.startPose
        t.send(Command.DragBy(start.x - t.state.pose.x, start.y - t.state.pose.y))
        t.send(Command.DragEnd)
        t.verify()
        assertFalse("back under the rib the checks fail", t.state.verdict!!.pass)
        assertNull("a clashing pose is still credited to the replay: ${aiStatus(t.state)}", t.state.ai)
    }

    @Test
    fun aLocalSearchStartedAfterAnAcceptedReplayShowsTheSearchNotTheReplay() {
        val t = TestBench()
        t.acceptTrial2()
        t.send(Command.NearestClear)
        assertTrue(t.state.searching)
        assertTrue(aiStatus(t.state), aiStatus(t.state).startsWith("Searching the allowed box"))
    }

    @Test
    fun aDragThatInterruptsAReplayKeepsSayingWhyItStopped() {
        val t = TestBench()
        t.send(Command.ReplayRecorded("trial-2"))
        t.lanes.settle(t.lanes.ai)
        assertTrue(t.state.aiBusy)
        t.send(Command.DragBy(-0.5, 0.0))
        t.send(Command.DragBy(-0.5, 0.0))
        t.send(Command.DragEnd)
        assertFalse(t.state.aiBusy)
        assertEquals("Stopped: the part was moved by hand", aiStatus(t.state))
    }

    @Test
    fun aProbeResultNeverCarriesOverToAnotherPoseUnderTheSameLid() {
        val t = TestBench()
        val probes = ProbeReport(12, 12, 0.004)
        t.send(Command.ProbesMeasured(probes))
        t.send(Command.Reset)
        assertEquals("the part did not move", probes, t.state.probes)
        t.acceptTrial2()
        assertEquals("B", t.state.lid.id)
        assertNull("probes measured at the designed pose are shown for the replayed pose", t.state.probes)
        t.send(Command.ProbesMeasured(probes))
        t.send(Command.DragBy(-0.5, 0.0))
        assertNull("probes measured before the drag are shown for the dragged pose", t.state.probes)
    }

    @Test
    fun aSaveThatLandsAfterANewerSearchLeavesTheSearchResultAlone() {
        val t = TestBench()
        t.acceptTrial2()
        t.send(Command.Export)
        t.send(Command.NearestClear)
        t.lanes.settle(t.lanes.search)
        val found = t.state.message
        assertTrue("$found", found!!.startsWith("Nearest clear pose"))
        t.verify()
        assertTrue(File(t.exportDir, "$heroLidB.kicad_pcb").isFile)
        assertEquals("the late save wiped the newer search's status", found, t.state.message)
        assertNotNull(t.state.nearest)
        assertNull(t.state.visibleExport)
    }
}
