package com.tracelab.engine.board

import com.tracelab.engine.Fixtures
import com.tracelab.engine.scenario.Boards
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class DefaultStackupTest {
    private fun cores(board: Board) = board.stackup.filter { it.type == "core" }.map { it.thicknessMm }

    private fun bare(layers: String, thickness: Double) = Board.parse(
        """(kicad_pcb (version 20240108) (generator "pcbnew") (general (thickness $thickness)) (layers $layers))""",
    )

    @Test
    fun ledControllerWithoutAStackupGetsKicadsDefaultCore() {
        val spec = Boards.WS2812_CONTROLLER
        val board = Board.parse(File(Fixtures.boardsDir, "${spec.workingDir}/${spec.stem}.kicad_pcb").readText())
        assertEquals(listOf(1.51), cores(board).map { Math.round(it * 1e6) / 1e6 })
    }

    @Test
    fun defaultCoreSubtractsOnlyEnabledSolderMasks() {
        assertEquals(listOf(1.53), cores(bare("""(0 "F.Cu" signal) (31 "B.Cu" signal)""", 1.6)))
        assertEquals(listOf(1.52), cores(bare("""(0 "F.Cu" signal) (31 "B.Cu" signal) (39 "F.Mask" user)""", 1.6)))
        assertEquals(
            listOf(0.48, 0.48, 0.48),
            cores(bare("""(0 "F.Cu" signal) (1 "In1.Cu" signal) (2 "In2.Cu" signal) (31 "B.Cu" signal) (38 "B.Mask" user) (39 "F.Mask" user)""", 1.6)),
        )
    }
}
