package com.tracelab.app.content

import com.tracelab.app.session.TestBench
import com.tracelab.app.session.Workbench.Command
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelCopyTest {
    @Test
    fun onlyABoardWithTwoLidsOffersALidSwitch() {
        val t = TestBench()
        assertNull("Board 1 has Lid A and Lid B to switch between", soleLid(t.state))
        for (index in 1..2) {
            t.send(Command.SelectBoard(index))
            t.lanes.settle(t.lanes.loader, t.lanes.worker)
            assertEquals(t.state.spec.id, 1, t.state.spec.lids.size)
            assertEquals(t.state.spec.id, "A · modeled", soleLid(t.state))
        }
    }

    @Test
    fun theAiCardReportsTheLocalSearchItNowStarts() {
        val t = TestBench()
        assertEquals(AI_IDLE, aiStatus(t.state))
        t.send(Command.NearestClear)
        assertTrue(aiStatus(t.state), aiStatus(t.state).startsWith("Searching the allowed box"))
        t.lanes.settle(t.lanes.search, t.lanes.worker)
        assertTrue(aiStatus(t.state), aiStatus(t.state).startsWith("Nearest clear pose: "))
        t.send(Command.Reset)
        assertEquals(AI_IDLE, aiStatus(t.state))
        t.acceptTrial2()
        assertTrue(aiStatus(t.state), aiStatus(t.state).startsWith("Accepted on call 3"))
    }
}
