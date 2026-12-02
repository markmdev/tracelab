package com.tracelab.engine.ai

import com.tracelab.engine.Fixtures
import com.tracelab.engine.pipeline.BoardFiles
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.route.BoardPatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RecordedRunReplayTest {
    private val text = File(Fixtures.assetsDir, "recorded-ai-run.json").readText()

    @Test
    fun recordedRunReplaysToTheSameVerdictsAndExports() {
        val doc = com.tracelab.engine.json.Json.obj(text)
        assertEquals(BoardFiles.sha256(Fixtures.cosmeticText.toByteArray()), doc["boardSha256"])
        @Suppress("UNCHECKED_CAST")
        val recorded = (doc["trials"] as List<Map<String, Any?>>).associateBy { it["trialId"] as String }
        val variants = Fixtures.spec.lids.associateBy { it.id }
        val trials = RecordedRun.parse(text)
        assertEquals(3, trials.size)
        assertTrue(trials.map { it.variantId }.toSet().size >= 2)
        for (t in trials) {
            val verifier = RepairVerifier(Fixtures.spec, Fixtures.cosmetic, Fixtures.rules, variants.getValue(t.variantId))
            val outcome = RepairLoop(verifier, ReplayTransport(t.replies), deadlineMillis = Long.MAX_VALUE).run(t.trialId, t.goal)
            val rec = recorded.getValue(t.trialId)
            @Suppress("UNCHECKED_CAST")
            val recPass = (rec["attempts"] as List<Map<String, Any?>>).map { it["pass"] as Boolean }
            assertEquals(t.trialId, recPass, outcome.attempts.map { it.verdict?.pass == true })
            assertEquals(rec["rejectThenAccept"], outcome.rejectThenAccept)
            assertEquals((rec["proposalToExportMillis"] as Number).toDouble(), t.proposalToExportMillis!!, 0.0)
            assertTrue(outcome.calls <= RepairLoop.MAX_CALLS)
            val accepted = outcome.accepted ?: continue
            val sha = BoardFiles.sha256(BoardPatcher.apply(Fixtures.cosmetic, accepted.verdict!!.reroute!!, "C3").text.toByteArray())
            @Suppress("UNCHECKED_CAST")
            assertEquals(t.trialId, (rec["export"] as Map<String, Any?>)["sha256"], sha)
        }
    }
}
