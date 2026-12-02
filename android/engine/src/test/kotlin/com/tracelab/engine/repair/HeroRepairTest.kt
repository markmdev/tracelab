package com.tracelab.engine.repair

import com.tracelab.engine.Fixtures
import com.tracelab.engine.board.Board
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.mech.FitStatus
import com.tracelab.engine.mech.FitVerifier
import com.tracelab.engine.pipeline.ExportAudit
import com.tracelab.engine.route.BoardPatcher
import com.tracelab.engine.scenario.HeroScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeroRepairTest {
    private val board = Fixtures.cosmetic
    private val verifiers = HeroScenario.VARIANTS.associate { it.id to RepairVerifier(board, Fixtures.rules, it) }

    @Test
    fun plantedClashIsTheOnlyClashOnTheBoard() {
        val expected = mapOf("A" to (-1.20 to -1.86), "B" to (-1.40 to -2.06))
        for ((id, v) in verifiers) {
            val fit = v.baselineFit
            assertEquals(FitStatus.CLASH, fit.status)
            assertEquals(expected.getValue(id).first, fit.nominalMargin!!, 1e-9)
            assertEquals(expected.getValue(id).second, fit.worstCaseMargin!!, 1e-9)
            val clashes = FitVerifier(v.scenario.enclosure).checkAll(v.scenario.bodies()).filter { it.status == FitStatus.CLASH }.map { it.ref }
            assertEquals(listOf("C3"), clashes)
        }
    }

    @Test
    fun plantedPoseFailsFitWithMeasuredFeedback() {
        val v = verifiers.getValue("A").evaluate(verifiers.getValue("A").scenario.startPose)
        assertFalse(v.pass)
        assertTrue(v.feedback(), v.feedback().startsWith("FIT FAIL: worst-case closure margin −1.86 mm"))
    }

    @Test
    fun nearestClearPoseReroutesTwoPadsAndExportsCleanBoard() {
        for (variant in HeroScenario.VARIANTS) {
            val v = verifiers.getValue(variant.id)
            val verdict = NearestClearPose.search(v).verdict!!
            assertTrue(verdict.feedback(), verdict.pass)
            val reroute = verdict.reroute!!
            assertTrue(reroute.reroutedPads >= 2)
            assertEquals(0, reroute.danglingEnds)
            assertTrue(reroute.violations.isEmpty())
            val patched = BoardPatcher.apply(board, reroute, "C3")
            val after = Board.parse(patched.text)
            val again = RepairVerifier(after, Fixtures.rules, variant).baselineFit
            assertTrue(again.worstCaseMargin == null || again.worstCaseMargin!! >= FitVerifier.REQUIRED_MARGIN)
            val audit = ExportAudit.touchedNets(board, after, setOf("+5V", "GND"))
            assertTrue(audit.partitionsPreserved)
            assertEquals(0, audit.danglingEnds)
            assertTrue(audit.isolatedPads.isEmpty())
            assertTrue(ExportAudit.untouchedLinesIdentical(Fixtures.cosmeticText, patched.text, patched.summary.removedUuids, "C3"))
        }
    }

    @Test
    fun footprintOnlyMoveOnLidBIsolatesTheOutputPad() {
        val v = verifiers.getValue(Enclosure.LID_B.id)
        val pose = NearestClearPose.search(v).verdict!!.pose
        val moved = Board.parse(BoardPatcher.moveOnly(board, "C3", pose).text)
        val audit = ExportAudit.touchedNets(board, moved, setOf("+5V", "GND"))
        assertFalse(audit.partitionsPreserved)
        assertTrue(audit.isolatedPads.toString(), "C3.1" in audit.isolatedPads)
    }

    @Test
    fun poseOutsideAllowedBoundsIsRejected() {
        val v = verifiers.getValue("A").evaluate(com.tracelab.engine.scenario.Pose(208.1, 84.0, 0.0))
        assertFalse(v.inBounds)
        assertFalse(v.pass)
    }
}
