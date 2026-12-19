package com.tracelab.engine.repair

import com.tracelab.engine.Fixtures
import com.tracelab.engine.ai.ModelReply
import com.tracelab.engine.ai.RepairLoop
import com.tracelab.engine.ai.ReplayTransport
import com.tracelab.engine.board.Board
import com.tracelab.engine.pipeline.BoardFiles
import com.tracelab.engine.route.BoardPatcher
import com.tracelab.engine.route.Rerouter
import com.tracelab.engine.scenario.BoardSpec
import com.tracelab.engine.scenario.Boards
import com.tracelab.engine.scenario.Pose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DesignedCopperTest {
    private class Loaded(val spec: BoardSpec) {
        private val dir = File(Fixtures.boardsDir, spec.workingDir)
        private val project = File(dir, "${spec.stem}.kicad_pro").readText()
        val board = Board.parse(File(dir, "${spec.stem}.kicad_pcb").readText())
        val verifiers = spec.lids.map { verifier(board, it.id) }

        fun verifier(b: Board, lid: String) = RepairVerifier(spec, b, BoardFiles.rules(project, b), spec.lid(lid))
    }

    private val boards = Boards.ALL.map { Loaded(it) }

    private fun check(v: RepairVerdict, id: CheckId) = v.checks.first { it.id == id }

    private fun proposeStayingPut(v: RepairVerifier): Boolean {
        val p = v.scenario.startPose
        val reply = ModelReply("""{"ref":"${v.scenario.editable}","x":${p.x},"y":${p.y},"rotation":${p.rotation.toInt()}}""", "fixture", "fixture", 0, 0, 0.0, 0.0, "end_turn")
        return RepairLoop(v, ReplayTransport(listOf(reply)), maxCalls = 1).run("fixture", "Return the current position").accepted != null
    }

    @Test
    fun aPadLeftWithoutCopperFailsTheCopperCheckAtTheBoardsOwnPose() {
        val open = ArrayList<String>()
        for (b in boards) for (v in b.verifiers) {
            val ref = b.spec.editable.ref
            val reroute = NearestClearPose.search(v).verdict!!.reroute!!
            for (pad in reroute.routes.map { it.padId }.distinct()) {
                val text = BoardPatcher.dropRoute(b.board, reroute, ref, pad).text
                val broken = b.verifier(Board.parse(text), v.variant.id)
                val routerSays = Rerouter(broken.board, broken.rules).reroute(ref, broken.scenario.startPose).failures
                val verdict = broken.evaluate(broken.scenario.startPose)
                val copper = check(verdict, CheckId.COPPER)
                val label = "${b.spec.id} lid ${v.variant.id} without $pad"
                println("OPEN PAD $label: COPPER ${if (copper.pass) "pass" else "fail"} ${copper.details}")
                assertNull("$label keeps the fast path", verdict.reroute)
                assertTrue("$label fits", check(verdict, CheckId.FIT).pass)
                assertEquals("$label: the unmoved check and a full reroute in place disagree", routerSays, copper.details)
                assertEquals(label, routerSays.isEmpty(), copper.pass)
                if (routerSays.isEmpty()) continue
                assertTrue("$label names the pad: ${copper.details}", copper.details.any { it.startsWith("$pad ") })
                assertFalse("$label fails the path check too", check(verdict, CheckId.LOOP).pass)
                assertFalse("$label must not show four green checks", verdict.pass)
                assertFalse("$label: staying put is not a repair", proposeStayingPut(broken))
                open += "${b.spec.id} lid ${v.variant.id} $pad"
            }
        }
        assertTrue(open.toString(), "pico-ice lid A R25.2" in open)
        val controls = Boards.ALL.flatMap { s -> s.lids.map { "${s.id} lid ${it.id} ${s.outputPad}" } }
        assertEquals(4, controls.size)
        assertTrue("$open misses one of $controls", open.containsAll(controls))
    }

    @Test
    fun theSearchNeverHandsBackABoardWithAnOpenPad() {
        val b = boards.single { it.spec == Boards.PICO_ICE }
        val reroute = NearestClearPose.search(b.verifiers.single()).verdict!!.reroute!!
        val broken = b.verifier(Board.parse(BoardPatcher.dropRoute(b.board, reroute, "R25", "R25.2").text), "A")
        assertEquals(Pose(75.8, 101.7, 0.0), broken.scenario.startPose)
        assertNull(NearestClearPose.search(broken).verdict)
    }

    @Test
    fun aCleanBoardThatAlreadyFitsIsVerifiedButNotCalledARepair() {
        for (b in boards) for (v in b.verifiers) {
            val reroute = NearestClearPose.search(v).verdict!!.reroute!!
            val clean = b.verifier(Board.parse(BoardPatcher.apply(b.board, reroute, b.spec.editable.ref).text), v.variant.id)
            val verdict = clean.evaluate(clean.scenario.startPose)
            val label = "${b.spec.id} lid ${v.variant.id}"
            assertNull(label, verdict.reroute)
            assertTrue("$label: ${verdict.feedback()}", verdict.pass)
            assertEquals(RepairVerifier.DESIGNED_COPPER, check(verdict, CheckId.COPPER).measured)
            assertFalse("$label: staying put is not a repair", proposeStayingPut(clean))
        }
    }

    @Test
    fun thePublishedBoardsKeepTheirDesignedCopperAndTheirBaselineLengths() {
        val lengths = HashMap<String, String>()
        for (b in boards) for (v in b.verifiers) {
            val verdict = v.evaluate(v.scenario.startPose)
            assertNull(verdict.reroute)
            assertEquals(listOf(false, true, true, true), verdict.checks.map { it.pass })
            lengths[b.spec.id] = check(verdict, CheckId.LOOP).measured.substringBefore(" (")
        }
        assertEquals("R25→U6 routed 8.27 mm", lengths.getValue("pico-ice"))
    }
}
