package com.tracelab.engine.ai

import com.tracelab.engine.scenario.Pose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RepairSchemaTest {
    private fun err(text: String) = RepairSchema.parse(text, "C3").exceptionOrNull()!!.message!!

    @Test
    fun takesTheLastObjectAfterShortReasoning() {
        val p = RepairSchema.parse("Body {edge} at 91.5, so move up.\n```json\n{\"ref\": \"C3\", \"x\": 208.2, \"y\": 88.3, \"rotation\": 0, \"rationale\": \"clear {rib}\"}\n```", "C3").getOrThrow()
        assertEquals(Pose(208.2, 88.3, 0.0), p.pose)
        assertEquals("clear {rib}", p.rationale)
    }

    @Test
    fun rejectsTruncatedReplies() = assertTrue(err("Reasoning... {\"ref\": \"C3\", \"x\": 208").startsWith("SCHEMA"))

    @Test
    fun rejectsAnyOtherFootprint() = assertTrue(err("{\"ref\": \"U1\", \"x\": 1, \"y\": 2, \"rotation\": 0}").contains("only C3"))

    @Test
    fun rejectsUnexpectedFields() = assertTrue(err("{\"ref\": \"C3\", \"x\": 1, \"y\": 2, \"rotation\": 0, \"layer\": \"B.Cu\"}").contains("unexpected"))

    @Test
    fun rejectsMissingOrNonNumericCoordinates() = assertTrue(err("{\"ref\": \"C3\", \"x\": \"208\", \"y\": 2, \"rotation\": 0}").contains("finite numbers"))

    @Test
    fun rejectsEmptyReply() = assertEquals("SCHEMA: reply has no JSON object", err(""))
}
