package com.tracelab.engine.repair

import com.tracelab.engine.Fixtures
import com.tracelab.engine.route.Rerouter
import com.tracelab.engine.scenario.Boards
import com.tracelab.engine.scenario.Pose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignedPoseTest {
    private val verifiers = Boards.ALL.flatMap { Fixtures.verifiers(it) }

    private fun best(runs: Int, block: () -> Unit): Double = (1..runs).minOf {
        val started = System.nanoTime()
        block()
        (System.nanoTime() - started) / 1e6
    }

    @Test
    fun theDesignedPoseKeepsItsOwnCopperOnEveryBoardAndLid() {
        assertEquals(4, verifiers.size)
        for (v in verifiers) {
            val name = "${v.spec.id} lid ${v.variant.id}"
            val verdict = v.evaluate(v.scenario.startPose)
            val checks = verdict.checks.associateBy { it.id }
            assertNull(name, verdict.reroute)
            assertEquals(name, RepairVerifier.DESIGNED_COPPER, checks.getValue(CheckId.COPPER).measured)
            assertTrue(name, checks.getValue(CheckId.COPPER).pass)
            assertFalse(name, checks.getValue(CheckId.FIT).pass)
            assertEquals(name, v.baselineFit, verdict.fit)
            assertTrue(name, checks.getValue(CheckId.RULES).pass)
            assertTrue(name, checks.getValue(CheckId.LOOP).pass)
            assertFalse(name, verdict.pass)
            for (base in v.baselinePaths()) assertEquals("$name ${base.spec.id}", base.lengthMm, verdict.paths.first { it.spec == base.spec }.lengthMm)
        }
    }

    @Test
    fun theUneditedLengthIsTheBaselineLengthNotARerouteOfIt() {
        val pico = verifiers.single { it.spec == Boards.PICO_ICE }
        val loop = pico.evaluate(pico.scenario.startPose).checks.first { it.id == CheckId.LOOP }.measured
        assertTrue(loop, loop.startsWith("R25→U6 routed 8.27 mm (baseline 8.27,"))
    }

    @Test
    fun anyMoveOffTheDesignedPoseIsRerouted() {
        for (v in verifiers) {
            val start = v.scenario.startPose
            val bounds = v.scenario.bounds
            val nudged = Pose(if (start.x + 0.05 <= bounds.maxX) start.x + 0.05 else start.x - 0.05, start.y, start.rotation)
            assertTrue(v.spec.id, bounds.contains(nudged))
            assertNotNull(v.spec.id, v.evaluate(nudged).reroute)
        }
    }

    @Test
    fun theMovedPartAloneMatchesItsEntryInTheWholeBoardList() {
        for (v in verifiers) {
            val s = v.scenario
            assertEquals(v.spec.id, s.bodies().first { it.ref == s.editable }, s.body())
            assertEquals(v.spec.id, s.body(), s.body(s.startPose))
        }
    }

    @Test
    fun checkingTheDesignedPoseCostsAFractionOfReroutingIt() {
        for (v in verifiers.filter { it.variant.id == it.spec.heroLid }) {
            val start = v.scenario.startPose
            val router = Rerouter(v.board, v.rules)
            val reroute = best(5) { router.reroute(v.scenario.editable, start) }
            val checks = best(5) { v.evaluate(start) }
            println("TIMING designed pose %-18s reroute %7.2f ms | all four checks %6.2f ms | %.0fx".format(v.spec.id, reroute, checks, reroute / checks))
            assertTrue("${v.spec.id}: checks $checks ms vs reroute $reroute ms", checks * 2 < reroute)
        }
    }

    @Test
    fun aPointerMoveProxiesOnePartNotTheWholeBoard() {
        for (v in verifiers.filter { it.variant.id == it.spec.heroLid }) {
            val s = v.scenario
            val start = s.startPose
            val moves = 300
            val whole = best(5) { repeat(moves) { s.bodies() } } / moves
            val one = best(5) { repeat(moves) { k -> s.body(Pose(start.x + k * 0.001, start.y, start.rotation)) } } / moves
            println("TIMING body proxy   %-18s whole board %7.1f µs | moved part %5.2f µs | %.0fx".format(v.spec.id, whole * 1000, one * 1000, whole / one))
            assertTrue("${v.spec.id}: one $one ms vs whole $whole ms", one * 4 < whole)
        }
    }
}
