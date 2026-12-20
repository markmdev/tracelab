package com.tracelab.engine.repair

import com.tracelab.engine.Fixtures
import com.tracelab.engine.board.Board
import com.tracelab.engine.mech.FitStatus
import com.tracelab.engine.mech.FitVerifier
import com.tracelab.engine.pipeline.BoardFiles
import com.tracelab.engine.pipeline.ExportAudit
import com.tracelab.engine.route.BoardPatcher
import com.tracelab.engine.route.Landing
import com.tracelab.engine.route.Rerouter
import com.tracelab.engine.route.Violation
import com.tracelab.engine.route.ZoneLanding
import com.tracelab.engine.scenario.Pose
import com.tracelab.engine.scenario.BoardSpec
import com.tracelab.engine.scenario.Boards
import com.tracelab.engine.sexpr.SDocument
import com.tracelab.engine.sexpr.TextPatch
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BenchmarkBoardsTest {
    private class Loaded(val spec: BoardSpec) {
        val upstreamBytes = File(Fixtures.boardsDir, "${spec.id}/upstream/${spec.stem}.kicad_pcb").readBytes()
        val dir = File(Fixtures.boardsDir, spec.workingDir)
        val text = File(dir, "${spec.stem}.kicad_pcb").readText()
        val board = Board.parse(text)
        val rules = BoardFiles.rules(File(dir, "${spec.stem}.kicad_pro").readText(), board)
        val verifiers = spec.lids.map { RepairVerifier(spec, board, rules, it) }
    }

    private val boards = Boards.ALL.map { Loaded(it) }

    @Test
    fun everyBoardIsPinnedAndRoundTripsByteForByte() {
        for (b in boards) {
            assertEquals(b.spec.id, b.spec.upstreamSha256, BoardFiles.sha256(b.upstreamBytes))
            val doc = SDocument.parse(String(b.upstreamBytes, Charsets.UTF_8))
            assertArrayEquals(b.spec.id, b.upstreamBytes, TextPatch(doc).apply().toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun theToleranceTableEveryLidExplainsIsTheStackItsFitCheckSubtracts() {
        val expected = mapOf(Boards.FLIGHT_CONTROLLER to (0.30 to 0.66), Boards.PICO_ICE to (0.05 to 0.41), Boards.WS2812_CONTROLLER to (0.50 to 0.86))
        for (b in boards) {
            val (packageMm, stackMm) = expected.getValue(b.spec)
            for (v in b.verifiers) {
                val fit = FitVerifier(v.scenario.enclosure)
                val body = v.scenario.body()
                val lines = fit.zTolerances(body)
                val where = "${b.spec.id} lid ${v.variant.id}"
                assertEquals(where, "Package height", lines.last().first)
                assertEquals(where, packageMm, lines.last().second, 1e-9)
                assertEquals(where, stackMm, lines.sumOf { it.second }, 1e-9)
                assertEquals(where, fit.check(body).zStack!!, lines.sumOf { it.second }, 0.0)
            }
        }
    }

    @Test
    fun benchmarkBoardsCoverFourLayerAndPowerDesigns() {
        assertEquals(3, boards.size)
        val pico = boards.single { it.spec == Boards.PICO_ICE }.board
        assertEquals(listOf("F.Cu", "In1.Cu", "In2.Cu", "B.Cu"), pico.copperLayers)
        assertTrue(pico.tracks.count { it.layer == "In2.Cu" } > 100)
        assertTrue(pico.zones.any { it.layers.contains("In1.Cu") })
        assertEquals(2, boards.single { it.spec == Boards.WS2812_CONTROLLER }.board.copperLayers.size)
    }

    @Test
    fun plantedPartIsTheOnlyClashOnEachBoard() {
        for (b in boards) for (v in b.verifiers) {
            val clashes = FitVerifier(v.scenario.enclosure).checkAll(v.scenario.bodies()).filter { it.status == FitStatus.CLASH }.map { it.ref }
            assertEquals("${b.spec.id} ${v.variant.id}", listOf(b.spec.editable.ref), clashes)
            assertFalse(v.evaluate(v.scenario.startPose).pass)
        }
    }

    @Test
    fun nearestClearRepairPassesAllChecksAndExportsCleanly() {
        for (b in boards) for (v in b.verifiers) {
            val verdict = NearestClearPose.search(v).verdict!!
            assertTrue(verdict.feedback(), verdict.pass)
            val ref = b.spec.editable.ref
            val patched = BoardPatcher.apply(b.board, verdict.reroute!!, ref)
            val after = Board.parse(patched.text)
            val fit = RepairVerifier(b.spec, after, b.rules, v.variant).baselineFit
            assertTrue(fit.worstCaseMargin == null || fit.worstCaseMargin!! >= FitVerifier.REQUIRED_MARGIN)
            val audit = ExportAudit.touchedNets(b.board, after, touchedNets(b.board, ref))
            assertTrue(audit.partitionsPreserved)
            assertEquals(0, audit.danglingEnds)
            assertTrue(ExportAudit.untouchedLinesIdentical(b.text, patched.text, patched.summary.removedUuids, ref))
        }
    }

    @Test
    fun negativeControlIsolatesTheOutputPad() {
        for (b in boards) for (v in b.verifiers) {
            val reroute = NearestClearPose.search(v).verdict!!.reroute!!
            val ref = b.spec.editable.ref
            val broken = Board.parse(BoardPatcher.dropRoute(b.board, reroute, ref, b.spec.outputPad).text)
            val audit = ExportAudit.touchedNets(b.board, broken, touchedNets(b.board, ref))
            assertFalse(audit.partitionsPreserved)
            assertTrue("${b.spec.id} ${audit.isolatedPads}", b.spec.outputPad in audit.isolatedPads)
        }
    }

    @Test
    fun rerouteThatSplitsAGroundPourIsRejected() {
        val v = boards.single { it.spec == Boards.PICO_ICE }.verifiers.single()
        val reroute = Rerouter(v.board, v.rules).reroute("R25", Pose(75.8, 101.6, 0.0))
        assertFalse(reroute.ok)
        assertEquals(listOf(Violation.POUR_SPLIT), reroute.violations.map { it.rule })
        assertTrue(reroute.violations.single().subject, reroute.violations.single().subject.startsWith("GND pour on F.Cu"))
    }

    @Test
    fun ledControllerGroundPadLandsOnItsSavedPour() {
        val v = boards.single { it.spec == Boards.WS2812_CONTROLLER }.verifiers.single()
        val reroute = NearestClearPose.search(v).verdict!!.reroute!!
        assertEquals(listOf(ZoneLanding("C3.2", "GND", Landing.JOINED)), reroute.zoneLandings)
    }

    private fun touchedNets(board: Board, ref: String) = board.footprint(ref).pads.filter { it.net != 0 }.map { board.netName(it.net) }.toSet()
}
