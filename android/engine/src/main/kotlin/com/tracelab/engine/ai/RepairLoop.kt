package com.tracelab.engine.ai

import com.tracelab.engine.json.Json
import com.tracelab.engine.repair.RepairVerdict
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.repair.us
import com.tracelab.engine.scenario.Pose

data class ChatMessage(val role: String, val content: String)

data class ModelReply(
    val text: String,
    val model: String,
    val requestId: String,
    val inputTokens: Int,
    val outputTokens: Int,
    val costUsd: Double,
    val millis: Double,
    val stopReason: String,
)

interface ModelTransport {
    val label: String
    fun send(system: String, messages: List<ChatMessage>, maxTokens: Int, timeoutMillis: Long): ModelReply
}

class ProviderRefused(message: String) : Exception(message)

data class Proposal(val ref: String, val pose: Pose, val rationale: String)

object RepairSchema {
    fun parse(text: String, allowedRef: String): Result<Proposal> {
        val end = text.lastIndexOf('}')
        if (end < 0) return Result.failure(IllegalArgumentException("SCHEMA: reply has no JSON object"))
        val obj = lastObject(text, end) ?: return Result.failure(IllegalArgumentException("SCHEMA: reply does not end with a valid JSON object"))
        val ref = obj["ref"] as? String ?: return Result.failure(IllegalArgumentException("SCHEMA: missing string field ref"))
        if (ref != allowedRef) return Result.failure(IllegalArgumentException("SCHEMA: only $allowedRef may move, got $ref"))
        val x = (obj["x"] as? Number)?.toDouble()
        val y = (obj["y"] as? Number)?.toDouble()
        val rot = (obj["rotation"] as? Number)?.toDouble()
        if (x == null || y == null || rot == null || !x.isFinite() || !y.isFinite() || !rot.isFinite()) {
            return Result.failure(IllegalArgumentException("SCHEMA: x, y and rotation must be finite numbers"))
        }
        val extra = obj.keys - setOf("ref", "x", "y", "rotation", "rationale")
        if (extra.isNotEmpty()) return Result.failure(IllegalArgumentException("SCHEMA: unexpected fields $extra"))
        return Result.success(Proposal(ref, Pose(x, y, rot), (obj["rationale"] as? String).orEmpty().take(400)))
    }

    private fun lastObject(text: String, end: Int): Map<String, Any?>? {
        var start = text.lastIndexOf('{', end)
        while (start >= 0) {
            val candidate = runCatching { Json.obj(text.substring(start, end + 1)) }.getOrNull()
            if (candidate != null) return candidate
            start = text.lastIndexOf('{', start - 1)
        }
        return null
    }
}

data class Attempt(
    val call: Int,
    val reply: ModelReply,
    val proposal: Proposal?,
    val schemaError: String?,
    val verdict: RepairVerdict?,
    val feedback: String,
    val late: Boolean = false,
)

data class TrialOutcome(
    val trialId: String,
    val variantId: String,
    val goal: String,
    val attempts: List<Attempt>,
    val accepted: Attempt?,
    val totalMillis: Double,
    val stoppedBecause: String,
    val messages: List<ChatMessage>,
    val system: String,
) {
    val calls get() = attempts.size
    val costUsd get() = attempts.sumOf { it.reply.costUsd }
    val rejectThenAccept: Boolean
        get() = accepted != null && attempts.dropLast(1).any { a ->
            val v = a.verdict
            v != null && v.inBounds && !v.pass && a.proposal?.pose != accepted.proposal?.pose
        }
}

class RepairLoop(
    private val verifier: RepairVerifier,
    private val transport: ModelTransport,
    private val maxCalls: Int = MAX_CALLS,
    private val deadlineMillis: Long = DEADLINE_MS,
    private val clock: () -> Long = System::nanoTime,
    private val cancelled: () -> Boolean = { false },
) {
    fun run(trialId: String, goal: String): TrialOutcome {
        val started = clock()
        val system = RepairPrompt.system()
        val messages = ArrayList<ChatMessage>()
        messages += ChatMessage("user", RepairPrompt.context(verifier, goal))
        val attempts = ArrayList<Attempt>()
        var accepted: Attempt? = null
        var reason = "call budget spent"
        while (attempts.size < maxCalls) {
            if (cancelled()) {
                reason = "cancelled"
                break
            }
            val remaining = deadlineMillis - (clock() - started) / 1_000_000
            if (remaining <= 0) {
                reason = "deadline"
                break
            }
            val reply = try {
                transport.send(system, messages, MAX_TOKENS, remaining)
            } catch (e: ProviderRefused) {
                reason = "provider refused: ${e.message}"
                break
            }
            if ((clock() - started) / 1_000_000 >= deadlineMillis) {
                attempts += Attempt(attempts.size + 1, reply, null, LATE, null, LATE, late = true)
                reason = "deadline"
                break
            }
            messages += ChatMessage("assistant", reply.text)
            val parsed = RepairSchema.parse(reply.text, verifier.scenario.editable)
            val proposal = parsed.getOrNull()
            val verdict = proposal?.let { verifier.evaluate(it.pose) }
            val feedback = when {
                proposal == null && reply.stopReason == "max_tokens" -> "${parsed.exceptionOrNull()?.message} (reply hit the ${MAX_TOKENS}-token cap before the JSON object; keep reasoning shorter)"
                proposal == null -> "${parsed.exceptionOrNull()?.message} (stop reason: ${reply.stopReason})"
                else -> verdict!!.feedback()
            }
            val attempt = Attempt(attempts.size + 1, reply, proposal, if (proposal == null) feedback else null, verdict, feedback)
            attempts += attempt
            if (verdict?.repaired == true) {
                accepted = attempt
                reason = "accepted"
                break
            }
            messages += ChatMessage("user", RepairPrompt.retry(feedback, attempts.size, maxCalls))
        }
        return TrialOutcome(trialId, verifier.variant.id, goal, attempts, accepted, (clock() - started) / 1e6, reason, messages, system)
    }

    companion object {
        const val MAX_CALLS = 3
        const val DEADLINE_MS = 20_000L
        const val MAX_TOKENS = 700
        const val LATE = "reply arrived after the 20 s limit, so it was not checked"
    }
}

object RepairPrompt {
    fun system() = """
You are the placement co-engineer inside TRACELAB, a PCB and enclosure tool. A machined aluminium lid rib collides with a part on a real KiCad board.
You may move exactly one footprint. You never write KiCad S-expressions, copper, or commands: deterministic Kotlin code reroutes the copper with clearance-aware 45° tracks and runs four checks (FIT, COPPER, RULES, LOOP). It rejects the whole candidate if any check fails.
You may reason in at most 80 words of plain text, then end your reply with ONE JSON object: {"ref": "<ref>", "x": <mm>, "y": <mm>, "rotation": <0 or 180>, "rationale": "<one sentence>"}. Replies are capped at 700 tokens.
Coordinates are KiCad board millimetres: x grows right, y grows DOWN. Stay inside the allowed bounds.
""".trim()

    fun context(v: RepairVerifier, goal: String): String {
        val s = v.scenario
        val fp = s.footprint
        val rib = s.enclosure.plannedRib
        val ribBox = rib.plan.bounds
        val start = s.startPose
        val neighbours = v.board.footprints.filter { it.ref != fp.ref && it.at.dist(fp.at) < 14.0 }.mapNotNull { n ->
            v.courtyard(n.ref)?.bounds?.let { b -> linkedMapOf("ref" to n.ref, "value" to n.value, "courtyard" to listOf(r(b.minX), r(b.minY), r(b.maxX), r(b.maxY))) }
        }
        val pads = fp.pads.filter { it.net != 0 }.map { p ->
            linkedMapOf("pad" to p.id, "net" to v.board.netName(p.net), "offsetFromOrigin" to listOf(r(p.local.x), r(p.local.y)), "size" to listOf(r(p.size.x), r(p.size.y)))
        }
        val paths = v.baselinePaths().first { it.spec == v.spec.paths.output }
        val body = s.body()
        val xyTol = com.tracelab.engine.mech.ToleranceStack().xyStack(body.planTolerance)
        val silkText = v.board.footprints.filter { it.ref != fp.ref && it.at.dist(fp.at) < 14.0 }.flatMap { n ->
            com.tracelab.engine.rules.Silkscreen.shapes(n).filter { it.shape is com.tracelab.engine.board.CopperShape.RoundRect }.map { t ->
                linkedMapOf("label" to t.label, "box" to t.shape.bounds.let { b -> listOf(r(b.minX), r(b.minY), r(b.maxX), r(b.maxY)) })
            }
        }
        val ctx = linkedMapOf(
            "board" to "${v.spec.title} (${v.spec.provenance.licence}, KiCad 8), outline ${r(v.board.outlineBounds.minX)}..${r(v.board.outlineBounds.maxX)} x ${r(v.board.outlineBounds.minY)}..${r(v.board.outlineBounds.maxY)} mm",
            "movable" to linkedMapOf(
                "ref" to fp.ref,
                "value" to fp.value,
                "package" to v.spec.editable.packageNote,
                "currentPose" to linkedMapOf("x" to start.x, "y" to start.y, "rotation" to start.rotation),
                "currentCourtyard" to v.courtyard(fp.ref)?.bounds?.let { listOf(r(it.minX), r(it.minY), r(it.maxX), r(it.maxY)) },
                "pads" to pads,
                "bodyPlanOffsetsFromOrigin" to body.plan.bounds.let { b -> listOf(r(b.minX - start.x), r(b.minY - start.y), r(b.maxX - start.x), r(b.maxY - start.y)) },
            ),
            "allowedBounds" to linkedMapOf("x" to listOf(s.bounds.minX, s.bounds.maxX), "y" to listOf(s.bounds.minY, s.bounds.maxY), "rotation" to s.bounds.rotations),
            "lid" to linkedMapOf(
                "variant" to s.variant.label,
                "rib" to linkedMapOf("xRange" to listOf(r(ribBox.minX), r(ribBox.maxX)), "yRange" to listOf(r(ribBox.minY), r(ribBox.maxY)), "bottomAboveBoardTopMm" to s.variant.ribBottomAboveBoard),
                "ceilingAboveBoardTopMm" to v.spec.enclosure.internalHeight,
                "currentNominalMarginMm" to v.baselineFit.nominalMargin?.let { r(it) },
            ),
            "neighbourCourtyards" to neighbours,
            "neighbourSilkscreenText" to silkText,
            "outputAnchorPad" to linkedMapOf("pad" to v.spec.paths.output.from, "at" to v.board.footprints.flatMap { it.pads }.first { it.id == v.spec.paths.output.from }.center().let { listOf(r(it.x), r(it.y)) }),
            "rules" to listOf(
                "FIT: worst-case closure margin ≥ +0.30 mm after the tolerance stack; the body is under the rib unless its plan stays MORE than ${r(xyTol)} mm from the rib in XY (XY tolerance stack)",
                "COPPER: Kotlin must reconnect every ${fp.ref} pad to its fixed same-net anchors with 45° copper at original widths, ≥${r(v.rules.defaultClearance)} mm copper clearance and ≥${r(v.rules.copperEdgeClearance)} mm pad-to-board-edge clearance; any unreachable pad rejects the candidate",
                "RULES: courtyard inside the board outline, no courtyard overlap, no neighbour silkscreen over ${fp.ref} pads" + (v.spec.rf?.let { ", nothing in the ${it.ref} antenna keep-out" } ?: ""),
                "LOOP: ${v.spec.paths.protectedLabel} untouched; " + (paths.lengthMm?.let { "routed ${v.spec.paths.output.label} path ≤ ${r(it)} + ${v.spec.paths.allowanceMm} mm" } ?: "the ${v.spec.paths.output.label} path has no routed copper on this board, so no pose can pass"),
            ),
            "goal" to goal,
        )
        return "Repair task (JSON context):\n" + Json.write(ctx, "  ")
    }

    fun retry(feedback: String, used: Int, max: Int) =
        "Kotlin verifier rejected that candidate (call $used of $max). Measured results:\n$feedback\nPropose a different pose as one JSON object."

    private fun r(v: Double) = "%.3f".us(v).toDouble()
}
