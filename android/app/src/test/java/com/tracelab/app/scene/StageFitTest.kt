package com.tracelab.app.scene

import com.tracelab.engine.board.Board
import com.tracelab.engine.pipeline.BoardFiles
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.scenario.Boards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StageFitTest {
    private val boardsDir = File(System.getProperty("tracelab.boards") ?: error("tracelab.boards is not set"))

    private class Case(val id: String, val board: Board, val enclosure: com.tracelab.engine.mech.Enclosure, val scale: Double)

    private val cases by lazy {
        Boards.ALL.flatMap { spec ->
            val dir = File(boardsDir, spec.workingDir)
            val board = Board.parse(File(dir, "${spec.stem}.kicad_pcb").readText())
            val rules = BoardFiles.rules(File(dir, "${spec.stem}.kicad_pro").readText(), board)
            spec.lids.map { lid -> Case("${spec.id}/${lid.id}", board, RepairVerifier(spec, board, rules, lid).scenario.enclosure, BoardScene.scaleFor(board.outlineBounds)) }
        }
    }

    private fun box(c: Case, explode: Float): ScreenBox {
        val t = StageGeometry.transform(c.board, c.enclosure, c.scale, explode)
        return ReferenceView.box(StageGeometry.corners(c.board, c.enclosure, c.scale, explode), t)
    }

    @Test
    fun theCollapsedCompositionKeepsNearlyItsFullSize() {
        for (c in cases) assertTrue(c.id, StageGeometry.transform(c.board, c.enclosure, c.scale, 0f).scale >= 0.85)
    }

    @Test
    fun theStageEasesContinuouslyAsLayersOpen() {
        for (c in cases) {
            var last = StageGeometry.transform(c.board, c.enclosure, c.scale, 0f)
            for (i in 1..100) {
                val t = StageGeometry.transform(c.board, c.enclosure, c.scale, i / 100f)
                assertTrue("${c.id} step $i", kotlin.math.abs(t.scale - last.scale) < 0.02 && kotlin.math.abs(t.dy - last.dy) < 0.01)
                assertTrue("${c.id} step $i", t.scale <= last.scale + 1e-9)
                last = t
            }
        }
    }

    @Test
    fun explodedGeometryStaysInsideTheStageBetweenToolbarAndColumns() {
        val stage = ReferenceView.STAGE
        for (c in cases) {
            for (e in listOf(0f, 0.25f, 0.49f, 0.51f, 0.75f, 1f)) {
                val b = box(c, e)
                val k = StageGeometry.transform(c.board, c.enclosure, c.scale, e).scale
                println("${c.id} explode=$e scale=${"%.3f".format(k)} box=${"%.0f..%.0f x %.0f..%.0f".format(b.minX, b.maxX, b.minY, b.maxY)}")
                assertTrue("${c.id} at $e: $b", stage.contains(b))
            }
        }
    }

    @Test
    fun theStageScalesUniformlyAndDragInputsInvertIt() {
        for (c in cases) {
            val t = StageGeometry.transform(c.board, c.enclosure, c.scale, 1f)
            assertTrue(c.id, t.scale in 0.2..1.0)
            val p = P3(0.01, -0.02, 0.003)
            val q = t.apply(p)
            assertEquals(p.x, (q.x - t.dx) / t.scale, 1e-12)
            assertEquals(p.y, (q.y - t.dy) / t.scale, 1e-12)
        }
    }
}
