package com.tracelab.engine.ai

import com.tracelab.engine.Fixtures
import com.tracelab.engine.repair.RepairVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepairLoopLifecycleTest {
    private val verifier by lazy { RepairVerifier(Fixtures.spec, Fixtures.cosmetic, Fixtures.rules, Fixtures.lidB) }

    private fun reply(text: String) = ModelReply(text, "fake", "req_test", 10, 10, 0.0, 1.0, "end_turn")
    private fun pose(x: Double, y: Double) = reply("{\"ref\": \"C3\", \"x\": $x, \"y\": $y, \"rotation\": 0}")
    private val fitReject = pose(208.40, 86.90)
    private val accept = pose(208.40, 86.80)

    private class Scripted(private val clock: LongArray, private val steps: List<Pair<Long, ModelReply>>) : ModelTransport {
        override val label = "scripted"
        val budgets = ArrayList<Long>()
        override fun send(system: String, messages: List<ChatMessage>, maxTokens: Int, timeoutMillis: Long): ModelReply {
            val (takesMs, reply) = steps[budgets.size]
            budgets += timeoutMillis
            clock[0] += takesMs * 1_000_000
            return reply
        }
    }

    private fun run(vararg steps: Pair<Long, ModelReply>): Pair<TrialOutcome, Scripted> {
        val clock = longArrayOf(0L)
        val t = Scripted(clock, steps.toList())
        return RepairLoop(verifier, t, clock = { clock[0] }).run("t", "goal") to t
    }

    @Test
    fun theRemainingDeadlineIsHandedToEachCall() {
        val (outcome, t) = run(7_000L to fitReject, 1_000L to accept)
        assertEquals(listOf(20_000L, 13_000L), t.budgets)
        assertEquals("accepted", outcome.stoppedBecause)
    }

    @Test
    fun aPassingReplyThatArrivesAfterTheDeadlineIsNotAccepted() {
        val (outcome, _) = run(5_000L to fitReject, 16_000L to accept)
        assertNull(outcome.accepted)
        assertEquals("deadline", outcome.stoppedBecause)
        assertTrue(outcome.attempts.none { it.verdict?.pass == true })
    }

    @Test
    fun onlyAnInBoundsCheckedRejectCountsAsRejectThenAccept() {
        assertTrue(run(1L to fitReject, 1L to accept).first.rejectThenAccept)
        assertFalse(run(1L to reply("Thinking about the rib"), 1L to accept).first.rejectThenAccept)
        assertFalse(run(1L to pose(10.0, 10.0), 1L to accept).first.rejectThenAccept)
    }

    @Test
    fun aRunCancelledBeforeItsFirstCallSendsNothing() {
        val clock = longArrayOf(0L)
        val t = Scripted(clock, listOf(1L to accept))
        val outcome = RepairLoop(verifier, t, clock = { clock[0] }, cancelled = { true }).run("t", "goal")
        assertEquals(emptyList<Long>(), t.budgets)
        assertEquals(0, outcome.calls)
        assertNull(outcome.accepted)
        assertEquals("cancelled", outcome.stoppedBecause)
    }

    @Test
    fun aRunCancelledDuringACallSendsNoRetry() {
        val clock = longArrayOf(0L)
        val t = Scripted(clock, listOf(1L to fitReject, 1L to accept))
        val outcome = RepairLoop(verifier, t, clock = { clock[0] }, cancelled = { t.budgets.isNotEmpty() }).run("t", "goal")
        assertEquals(1, t.budgets.size)
        assertNull(outcome.accepted)
        assertEquals("cancelled", outcome.stoppedBecause)
    }
}
