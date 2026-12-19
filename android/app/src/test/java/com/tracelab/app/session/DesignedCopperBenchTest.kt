package com.tracelab.app.session

import com.tracelab.app.content.CheckText
import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.board.Board
import com.tracelab.engine.pipeline.BoardFiles
import com.tracelab.engine.repair.CheckId
import com.tracelab.engine.repair.NearestClearPose
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.route.BoardPatcher
import com.tracelab.engine.scenario.Boards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DesignedCopperBenchTest {
    private val spec = Boards.PICO_ICE
    private val path = "board/${spec.workingDir}/${spec.stem}.kicad_pcb"
    private val dir = File(System.getProperty("tracelab.boards")!!, spec.workingDir)
    private val board = Board.parse(File(dir, "${spec.stem}.kicad_pcb").readText())
    private val reroute = NearestClearPose.search(RepairVerifier(spec, board, BoardFiles.rules(File(dir, "${spec.stem}.kicad_pro").readText(), board), spec.lid(spec.heroLid))).verdict!!.reroute!!

    private fun open(text: String): TestBench {
        val t = TestBench(boardTexts = mapOf(path to text))
        t.send(Command.SelectBoard(Boards.ALL.indexOf(spec)))
        t.lanes.settle(t.lanes.loader, t.lanes.worker)
        assertEquals(spec, t.state.spec)
        assertTrue(t.state.verified)
        assertTrue(t.state.unedited)
        assertNull(t.state.verdict!!.reroute)
        return t
    }

    private fun copper(t: TestBench) = CheckText.lines(t.state.verdict, t.state.liveFit, t.state.xyLimitMm, t.state.unedited).first { it.id == CheckId.COPPER }

    @Test
    fun aLoadedBoardWithAnOpenPadShowsCopperFailingAndIsNotRepaired() {
        val t = open(BoardPatcher.dropRoute(board, reroute, "R25", "R25.2").text)
        val line = copper(t)
        assertEquals(false, line.pass)
        assertEquals("Original copper open", line.value)
        assertTrue(line.subs.toString(), line.subs.any { "R25.2" in it })
        assertFalse(t.state.verdict!!.pass)
        assertFalse(t.state.repaired)
        assertFalse(t.state.exportReady)
        t.send(Command.Export)
        t.verify()
        assertTrue(t.files().isEmpty())
    }

    @Test
    fun aCleanBoardThatAlreadyFitsIsNotMarkedRepairedUntilThePartMoves() {
        val t = open(BoardPatcher.apply(board, reroute, "R25").text)
        val line = copper(t)
        assertEquals(true, line.pass)
        assertEquals("Original copper intact", line.value)
        assertTrue(t.state.verdict!!.pass)
        assertFalse(t.state.repaired)
        assertFalse(t.state.exportReady)
    }
}
