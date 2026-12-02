package com.tracelab.app.session

import com.tracelab.app.session.Workbench.Command
import org.junit.Assert.assertEquals
import org.junit.Test

class CueTest {
    @Test
    fun theRecordedRunSoundsTwoRejectsThenAClear() {
        val t = TestBench()
        val heard = ArrayList<Cue>()
        t.bench.onCue = { heard += it }
        t.acceptTrial2()
        assertEquals(listOf(Cue.REJECT, Cue.REJECT, Cue.CLEAR), heard)
        t.send(Command.Export)
        t.verify()
        assertEquals(Cue.SAVED, heard.last())
    }

    @Test
    fun handMovesOnlySoundWhenTheVerdictFlips() {
        val t = TestBench()
        val heard = ArrayList<Cue>()
        t.bench.onCue = { heard += it }
        t.send(Command.DragBy(0.1, 0.0))
        t.send(Command.DragEnd)
        t.verify()
        assertEquals(emptyList<Cue>(), heard)
        t.send(Command.SelectLid("A"))
        t.verify()
        t.send(Command.NearestClear)
        t.lanes.settle(t.lanes.search, t.lanes.worker)
        assertEquals(listOf(Cue.CLEAR), heard)
        t.send(Command.Reset)
        t.verify()
        assertEquals(listOf(Cue.CLEAR, Cue.REJECT), heard)
    }
}
