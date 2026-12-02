package com.tracelab.engine.rules

import com.tracelab.engine.Fixtures
import com.tracelab.engine.board.CopperModel
import com.tracelab.engine.geom.Polygon
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.repair.CheckId
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.scenario.HeroScenario
import com.tracelab.engine.scenario.Pose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ElectricalRulesTest {
    private val board = Fixtures.cosmetic
    private val scenario = HeroScenario(board, Fixtures.rules, Enclosure.LID_A)
    private val courtyards = board.footprints.associate { it.ref to it.courtyard() }
    private val keepout = board.footprint("U1").zones.first { it.keepout != null }.outline

    @Test
    fun antennaKeepoutIsClearOnTheShippedBoardAndLid() {
        val r = AntennaKeepout.check(board, CopperModel.of(board, includeFills = false), courtyards, scenario.enclosure.lid)
        assertTrue("$r", r.clear)
        assertEquals(48.0 * 21.19, keepout.area(), 0.5)
    }

    @Test
    fun courtyardInsideAntennaKeepoutIsReported() {
        val b = keepout.bounds
        val intruder = Polygon.rect(Rect(b.center.x - 1, b.center.y - 1, b.center.x + 1, b.center.y + 1))
        val r = AntennaKeepout.check(board, CopperModel.of(board, includeFills = false), courtyards + ("X1" to intruder), scenario.enclosure.lid)
        assertEquals(listOf("X1"), r.courtyardIntrusions)
    }

    @Test
    fun lidWithoutRfWindowPutsMetalOverAntenna() {
        val e = scenario.enclosure
        val closed = Enclosure(e.outline, e.boardThickness, e.mountingHoles, e.variant, null, e.lidOpenings)
        val r = AntennaKeepout.check(board, CopperModel.of(board, includeFills = false), courtyards, closed.lid)
        assertFalse(r.clear)
        assertTrue(r.lidMetalOverKeepout.isNotEmpty())
    }

    @Test
    fun hotLoopAndOutputPathsAreMeasuredInMillimetres() {
        val v = RepairVerifier(board, Fixtures.rules, Enclosure.LID_A)
        val paths = v.baselinePaths().associate { it.spec.id to it.lengthMm }
        for (spec in RoutedPaths.HOT_LOOP) assertTrue("${spec.id} routed", (paths[spec.id] ?: 0.0) > 0.0)
        assertEquals(19.303, paths.getValue("OUT-5V")!!, 0.001)
    }

    @Test
    fun outputPathBeyondAllowanceFailsLoopWhileHotLoopStaysUntouched() {
        val v = RepairVerifier(board, Fixtures.rules, Enclosure.LID_B)
        val verdict = v.evaluate(Pose(208.5, 85.0, 0.0))
        val loop = verdict.checks.first { it.id == CheckId.LOOP }
        val out = verdict.paths.first { it.spec.id == "OUT-5V" }.lengthMm
        assertFalse("${loop.measured} ${loop.details}", loop.pass)
        assertTrue("OUT-5V $out", out == null || out > 19.303 + HeroScenario.OUTPUT_PATH_ALLOWANCE_MM)
        val hot = RoutedPaths.HOT_LOOP.map { it.id }.toSet()
        val before = v.baselinePaths().filter { it.spec.id in hot }.associate { it.spec.id to it.lengthMm }
        val after = verdict.paths.filter { it.spec.id in hot }.associate { it.spec.id to it.lengthMm }
        assertEquals(before, after)
    }
}
