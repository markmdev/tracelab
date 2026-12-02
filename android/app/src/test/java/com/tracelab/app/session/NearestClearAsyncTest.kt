package com.tracelab.app.session

import com.tracelab.app.session.Workbench.Command
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NearestClearAsyncTest {
    private fun onBoard3(): TestBench {
        val t = TestBench()
        t.send(Command.SelectBoard(2))
        t.lanes.settle(t.lanes.loader, t.lanes.worker)
        return t
    }

    @Test
    fun theSearchRunsOffTheFrameThreadAndLandsWhenDone() {
        val t = onBoard3()
        val start = t.state.pose
        t.send(Command.NearestClear)
        assertTrue(t.state.searching)
        assertEquals(start, t.state.pose)
        assertEquals(1, t.lanes.search.size)
        t.lanes.settle(t.lanes.search, t.lanes.worker)
        assertFalse(t.state.searching)
        assertNotEquals(start, t.state.pose)
        assertTrue(t.state.repaired)
        assertTrue(t.state.nearest!!.pass)
    }

    @Test
    fun aDragDuringTheSearchWinsAndTheStaleResultIsDropped() {
        val t = onBoard3()
        t.send(Command.NearestClear)
        t.send(Command.DragBy(0.5, 0.0))
        t.send(Command.DragEnd)
        val dragged = t.state.pose
        assertFalse(t.state.searching)
        t.lanes.settle(t.lanes.search, t.lanes.worker)
        assertEquals(dragged, t.state.pose)
        assertNull(t.state.nearest)
        assertFalse(t.state.searching)
        assertTrue(t.state.verified)
    }

    @Test
    fun aBoardSwitchDuringTheSearchDropsItsResult() {
        val t = onBoard3()
        t.send(Command.NearestClear)
        t.send(Command.SelectBoard(0))
        t.lanes.settle(t.lanes.loader, t.lanes.search, t.lanes.worker)
        assertEquals("esp32-fc-rev2", t.state.spec.id)
        assertFalse(t.state.searching)
        assertNull(t.state.nearest)
        assertTrue(t.state.unedited)
    }
}
