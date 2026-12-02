package com.tracelab.app.session

import com.tracelab.app.content.CheckText
import com.tracelab.app.content.trialLabel
import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.ai.ChatMessage
import com.tracelab.engine.ai.ModelReply
import com.tracelab.engine.ai.ModelTransport
import com.tracelab.engine.ai.RelayTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

class AiLifecycleTest {
    private class Scripted(private val texts: List<String>) : ModelTransport {
        override val label = "scripted"
        private var next = 0
        override fun send(system: String, messages: List<ChatMessage>, maxTokens: Int, timeoutMillis: Long): ModelReply =
            ModelReply(texts[next++], "fake", "req_test", 1, 1, 0.0, 1.0, "end_turn")
    }

    private fun pose(x: Double, y: Double) = "{\"ref\": \"C3\", \"x\": $x, \"y\": $y, \"rotation\": 0}"

    private fun assertRecovers(t: TestBench) {
        assertFalse(t.state.aiBusy)
        t.send(Command.ReplayRecorded("trial-2"))
        assertTrue(t.state.aiBusy)
        t.finishAi()
        assertFalse(t.state.aiBusy)
        assertTrue(t.state.verdict?.pass == true)
    }

    @Test
    fun aLidSwitchDuringTheRequestCancelsTheRun() {
        val t = TestBench()
        t.send(Command.ReplayRecorded("trial-2"))
        t.send(Command.SelectLid("A"))
        val pose = t.state.pose
        t.finishAi()
        assertEquals("A", t.state.lid.id)
        assertEquals(pose, t.state.pose)
        assertRecovers(t)
    }

    @Test
    fun aDragDuringTheRevealCancelsTheRun() {
        val t = TestBench()
        t.send(Command.ReplayRecorded("trial-2"))
        t.lanes.settle(t.lanes.ai)
        t.send(Command.DragBy(-0.5, 0.0))
        t.send(Command.DragEnd)
        val pose = t.state.pose
        t.finishAi()
        assertEquals(pose, t.state.pose)
        assertRecovers(t)
    }

    @Test
    fun aBoardSwitchDuringARunIsHonouredAndCancelsIt() {
        val t = TestBench()
        t.send(Command.ReplayRecorded("trial-2"))
        t.send(Command.SelectBoard(2))
        t.lanes.settle(t.lanes.loader)
        assertEquals("ws2812-controller", t.state.spec.id)
        t.finishAi()
        assertEquals("ws2812-controller", t.state.spec.id)
        assertFalse(t.state.aiBusy)
        t.send(Command.SelectBoard(0))
        assertRecovers(t)
    }

    @Test
    fun aLateBoardLoadWhileAiStartsLeavesNothingWedged() {
        val t = TestBench()
        t.send(Command.SelectBoard(1))
        t.send(Command.ReplayRecorded("trial-2"))
        t.lanes.settle(t.lanes.loader)
        t.finishAi()
        assertEquals("pico-ice", t.state.spec.id)
        assertFalse(t.state.aiBusy)
    }

    @Test
    fun aSecondReplayWhileBusyDoesNotTouchTheLid() {
        val t = TestBench()
        t.send(Command.ReplayRecorded("trial-2"))
        t.send(Command.ReplayRecorded("trial-1"))
        assertEquals("B", t.state.lid.id)
        assertEquals("trial-2", t.state.ai?.trialId)
        t.finishAi()
        assertTrue(t.state.verdict?.pass == true)
    }

    @Test
    fun aMissingRelayStopsCleanlyAndPointsAtReplay() {
        val port = ServerSocket(0).use { it.localPort }
        val t = TestBench(live = { RelayTransport("http://127.0.0.1:$port") })
        t.send(Command.TryLive)
        t.finishAi()
        assertFalse(t.state.aiBusy)
        assertTrue(t.state.ai!!.status, t.state.ai!!.status.contains("local relay"))
        assertRecovers(t)
    }

    @Test
    fun anOfflineTryLiveLeavesNoCheckStuckOnChecking() {
        val port = ServerSocket(0).use { it.localPort }
        val t = TestBench(live = { RelayTransport("http://127.0.0.1:$port") })
        t.send(Command.TryLive)
        t.finishAi()
        assertFalse(t.state.aiBusy)
        assertTrue(t.state.ai!!.needsRelay)
        assertTrue(t.state.verified)
        val lines = CheckText.lines(t.state.verdict.takeIf { t.state.verified }, t.state.liveFit, t.state.xyLimitMm, t.state.unedited)
        assertEquals(4, lines.size)
        lines.forEach { assertTrue("${it.id}: ${it.value}", it.pass != null && it.value != "Checking…") }
        assertEquals("Live run", trialLabel(t.state.ai))
    }

    @Test
    fun anUnexpectedTransportCrashEndsTheRunInsteadOfTheApp() {
        val t = TestBench(live = { object : ModelTransport {
            override val label = "broken"
            override fun send(system: String, messages: List<ChatMessage>, maxTokens: Int, timeoutMillis: Long): ModelReply = throw IllegalStateException("bad envelope")
        } })
        t.send(Command.TryLive)
        t.finishAi()
        assertFalse(t.state.aiBusy)
        assertTrue(t.state.ai!!.status.startsWith("Stopped"))
    }

    @Test
    fun anOutOfBoundsProposalNeverMovesThePartOutsideTheEnvelope() {
        val t = TestBench(live = { Scripted(listOf(pose(10.0, 10.0), pose(208.40, 86.80))) })
        val bounds = t.state.spec.bounds
        t.send(Command.TryLive)
        t.lanes.settle(t.lanes.ai)
        val p = t.state.pose
        assertTrue("$p", p.x in bounds.minX..bounds.maxX && p.y in bounds.minY..bounds.maxY)
        assertEquals(1, t.state.ai!!.attempts.size)
        t.finishAi()
        assertTrue(t.state.verdict?.pass == true)
        assertFalse(t.state.ai!!.rejectThenAccept)
    }
}
