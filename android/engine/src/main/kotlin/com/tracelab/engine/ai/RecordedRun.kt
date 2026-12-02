package com.tracelab.engine.ai

import com.tracelab.engine.json.Json

data class RecordedTrial(val trialId: String, val variantId: String, val goal: String, val replies: List<ModelReply>, val totalMillis: Double, val proposalToExportMillis: Double?)

object RecordedRun {
    fun toJson(outcome: TrialOutcome, exportSha: String?, exportPath: String?): Map<String, Any?> = linkedMapOf(
        "trialId" to outcome.trialId,
        "variant" to outcome.variantId,
        "goal" to outcome.goal,
        "stoppedBecause" to outcome.stoppedBecause,
        "totalMillis" to outcome.totalMillis,
        "calls" to outcome.calls,
        "costUsd" to outcome.costUsd,
        "accepted" to (outcome.accepted != null),
        "rejectThenAccept" to outcome.rejectThenAccept,
        "export" to linkedMapOf("path" to exportPath, "sha256" to exportSha),
        "attempts" to outcome.attempts.map { a ->
            linkedMapOf(
                "call" to a.call,
                "model" to a.reply.model,
                "requestId" to a.reply.requestId,
                "inputTokens" to a.reply.inputTokens,
                "outputTokens" to a.reply.outputTokens,
                "costUsd" to a.reply.costUsd,
                "providerMillis" to a.reply.millis,
                "stopReason" to a.reply.stopReason,
                "reply" to a.reply.text,
                "proposal" to a.proposal?.let { linkedMapOf("ref" to it.ref, "x" to it.pose.x, "y" to it.pose.y, "rotation" to it.pose.rotation, "rationale" to it.rationale) },
                "pass" to (a.verdict?.pass == true),
                "checks" to a.verdict?.checks?.map { linkedMapOf("id" to it.id.name, "pass" to it.pass, "measured" to it.measured, "details" to it.details) },
                "feedback" to a.feedback,
                "verifierMillis" to a.verdict?.millis,
            )
        },
        "system" to outcome.system,
        "messages" to outcome.messages.map { linkedMapOf("role" to it.role, "content" to it.content) },
    )

    @Suppress("UNCHECKED_CAST")
    fun parse(text: String): List<RecordedTrial> {
        val root = Json.obj(text)
        return (root["trials"] as List<Map<String, Any?>>).map { t ->
            RecordedTrial(
                t["trialId"] as String,
                t["variant"] as String,
                t["goal"] as String,
                (t["attempts"] as List<Map<String, Any?>>).map { a ->
                    ModelReply(
                        text = a["reply"] as String,
                        model = a["model"] as String,
                        requestId = a["requestId"] as String,
                        inputTokens = (a["inputTokens"] as Number).toInt(),
                        outputTokens = (a["outputTokens"] as Number).toInt(),
                        costUsd = (a["costUsd"] as Number).toDouble(),
                        millis = (a["providerMillis"] as Number).toDouble(),
                        stopReason = a["stopReason"] as String,
                    )
                },
                (t["totalMillis"] as Number).toDouble(),
                (t["proposalToExportMillis"] as Number?)?.toDouble(),
            )
        }
    }
}
