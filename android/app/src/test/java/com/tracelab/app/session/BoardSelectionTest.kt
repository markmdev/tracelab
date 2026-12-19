package com.tracelab.app.session

import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.scenario.Boards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardSelectionTest {
    private fun land(vararg picks: Int): TestBench {
        val t = TestBench()
        picks.forEach { t.send(Command.SelectBoard(it)) }
        t.lanes.settle(t.lanes.loader, t.lanes.worker)
        return t
    }

    @Test
    fun goingBackToTheShownBoardWhileAnotherLoadsStaysOnTheShownBoard() {
        val t = land(1, 0)
        assertEquals(Boards.ALL[0], t.state.spec)
        assertTrue(t.state.verified)
        assertEquals(null, t.state.message)
    }

    @Test
    fun theLastBoardPickedWinsWhenSeveralAreStillLoading() {
        assertEquals(Boards.ALL[2], land(1, 2).state.spec)
        assertEquals(Boards.ALL[1], land(2, 1).state.spec)
        assertEquals(Boards.ALL[0], land(1, 2, 0).state.spec)
        assertEquals(Boards.ALL[1], land(1, 0, 1).state.spec)
    }
}
