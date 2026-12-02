package com.tracelab.engine.ai

import com.tracelab.engine.board.Board
import com.tracelab.engine.json.Json
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.pipeline.HeroBoard
import com.tracelab.engine.repair.NearestClearPose
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.route.BoardPatcher
import java.io.File

data class TrialPlan(val id: String, val variantId: String, val goal: String)

object LiveTrials {
    val PLANS = listOf(
        TrialPlan("trial-1", Enclosure.LID_A.id, "Clear the Lid A rib with the smallest move from C3's current position."),
        TrialPlan("trial-2", Enclosure.LID_B.id, "Clear the wider, lower Lid B rib with the smallest move from C3's current position."),
        TrialPlan("trial-3", Enclosure.LID_B.id, "Keep C3 as close as possible to the MP1584 output inductor L1 while clearing the Lid B rib."),
    )
}

fun main(args: Array<String>) {
    val usage = "usage: LiveTrials <boardsDir> <reportDir> <relayUrl> <assetsDir>"
    val boards = File(args.getOrNull(0) ?: error(usage))
    val report = File(args.getOrNull(1) ?: error(usage)).apply { mkdirs() }
    val relay = args.getOrNull(2) ?: error(usage)
    val assets = File(args.getOrNull(3) ?: error(usage)).apply { mkdirs() }
    val cosmeticDir = File(boards, "esp32-fc-rev2/derived/cosmetic")
    val text = File(cosmeticDir, "${HeroBoard.STEM}.kicad_pcb").readText()
    val project = File(cosmeticDir, "${HeroBoard.STEM}.kicad_pro").readText()
    val board = Board.parse(text)
    val rules = HeroBoard.rules(project, board)
    val variants = listOf(Enclosure.LID_A, Enclosure.LID_B).associateBy { it.id }
    val verifiers = variants.mapValues { (_, v) -> RepairVerifier(board, rules, v) }
    val transport = RelayTransport(relay)
    val trials = ArrayList<Map<String, Any?>>()
    for (plan in LiveTrials.PLANS) {
        val verifier = verifiers.getValue(plan.variantId)
        val baseline = NearestClearPose.search(verifier)
        val outcome = RepairLoop(verifier, transport).run(plan.id, plan.goal)
        var exportPath: String? = null
        var exportSha: String? = null
        var exportMillis: Double? = null
        val accepted = outcome.accepted
        if (accepted != null) {
            val started = System.nanoTime()
            val patched = BoardPatcher.apply(board, accepted.verdict!!.reroute!!, verifier.scenario.editable)
            val dir = File(boards, "esp32-fc-rev2/derived/live-${plan.id}").apply { mkdirs() }
            File(dir, "${HeroBoard.STEM}.kicad_pcb").writeText(patched.text)
            File(dir, "${HeroBoard.STEM}.kicad_pro").writeText(project)
            File(cosmeticDir, "${HeroBoard.STEM}.kicad_sch").copyTo(File(dir, "${HeroBoard.STEM}.kicad_sch"), overwrite = true)
            File(cosmeticDir, "LICENSE").copyTo(File(dir, "LICENSE"), overwrite = true)
            exportMillis = (System.nanoTime() - started) / 1e6
            exportPath = "boards/esp32-fc-rev2/derived/live-${plan.id}/${HeroBoard.STEM}.kicad_pcb"
            exportSha = HeroBoard.sha256(patched.text.toByteArray())
        }
        val row = LinkedHashMap(RecordedRun.toJson(outcome, exportSha, exportPath))
        row["exportMillis"] = exportMillis
        row["proposalToExportMillis"] = exportMillis?.let { outcome.totalMillis + it }
        row["baseline"] = baseline.verdict?.let { linkedMapOf("x" to it.pose.x, "y" to it.pose.y, "rotation" to it.pose.rotation, "displacementMm" to it.pose.let { p -> Math.hypot(p.x - verifier.scenario.startPose.x, p.y - verifier.scenario.startPose.y) }) }
        row["acceptedDisplacementMm"] = accepted?.proposal?.pose?.let { p -> Math.hypot(p.x - verifier.scenario.startPose.x, p.y - verifier.scenario.startPose.y) }
        trials += row
        println("${plan.id} ${plan.variantId}: ${outcome.stoppedBecause}, calls ${outcome.calls}, ${"%.0f".format(outcome.totalMillis)} ms, rejectThenAccept ${outcome.rejectThenAccept}, cost ${"%.4f".format(outcome.costUsd)}")
        outcome.attempts.forEach { a -> println("  call ${a.call} ${a.reply.requestId} ${a.proposal?.pose?.label() ?: "no proposal"} pass=${a.verdict?.pass == true}") }
    }
    val doc = linkedMapOf(
        "kind" to "TRACELAB recorded AI run",
        "board" to "boards/esp32-fc-rev2/derived/cosmetic/${HeroBoard.STEM}.kicad_pcb",
        "boardSha256" to HeroBoard.sha256(text.toByteArray()),
        "model" to RelayTransport.DEFAULT_MODEL,
        "limits" to linkedMapOf("maxCallsPerTrial" to RepairLoop.MAX_CALLS, "deadlineMs" to RepairLoop.DEADLINE_MS, "maxTokens" to RepairLoop.MAX_TOKENS),
        "trials" to trials,
    )
    val json = Json.write(doc, "  ")
    File(report, "recorded-ai-run.json").writeText(json)
    File(assets, "recorded-ai-run.json").writeText(json)
}
