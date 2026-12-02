package com.tracelab.engine.pipeline

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.Connectivity
import com.tracelab.engine.board.CopperModel
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.json.Json
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.mech.LidVariant
import com.tracelab.engine.repair.NearestClearPose
import com.tracelab.engine.repair.RepairVerdict
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.route.BoardPatcher
import com.tracelab.engine.sexpr.SDocument
import com.tracelab.engine.sexpr.TextPatch
import com.tracelab.engine.thermal.BoardThermalModel
import com.tracelab.engine.thermal.LoadCase
import com.tracelab.engine.thermal.ThermalBenchmark
import com.tracelab.engine.thermal.ThermalSolver
import com.tracelab.engine.thermal.ThermalSystem
import java.io.File
import java.security.MessageDigest

object HeroBoard {
    const val STEM = "flight_controller_rev2"
    const val UPSTREAM_SHA256 = "3037e55623d61e58d3b73a73d017a89485bbea39819eb76cae2fa8c66919d090"
    const val LOGO_REF = "G***"

    fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun rules(projectJson: String, board: Board) = DesignRules.fromProject(Json.obj(projectJson), board.nets.values)

    fun cosmeticDerivative(upstream: Board): String {
        val logo = upstream.footprint(LOGO_REF)
        require(logo.pads.isEmpty()) { "logo footprint has pads; refusing a cosmetic-only removal" }
        val copperGraphics = logo.graphics.filter { it.layer.endsWith(".Cu") }
        require(copperGraphics.isEmpty()) { "logo footprint has copper graphics; refusing a cosmetic-only removal" }
        return BoardPatcher.removeFootprint(upstream, LOGO_REF)
    }
}

data class TouchedNetCheck(val partitionsPreserved: Boolean, val danglingEnds: Int, val isolatedPads: List<String>)

object ExportAudit {
    fun touchedNets(before: Board, after: Board, nets: Set<String>): TouchedNetCheck {
        val codesBefore = nets.map { before.netCode(it) }.toSet()
        val codesAfter = nets.map { after.netCode(it) }.toSet()
        val a = Connectivity.analyze(CopperModel.of(before, includeFills = false), codesBefore)
        val b = Connectivity.analyze(CopperModel.of(after, includeFills = false), codesAfter)
        val preserved = nets.all { n -> a.partitions[before.netCode(n)] == b.partitions[after.netCode(n)] }
        val isolated = b.partitions.values.flatten().filter { it.size == 1 }.flatten()
        val isolatedBefore = a.partitions.values.flatten().filter { it.size == 1 }.flatten().toSet()
        return TouchedNetCheck(preserved, b.danglingTrackEnds.size, isolated.filter { it !in isolatedBefore })
    }

    fun untouchedLinesIdentical(before: String, after: String, removedUuids: Collection<String>, movedRef: String): Boolean {
        val a = SDocument.parse(before).root
        val b = SDocument.parse(after).root
        val beforeNodes = a.children.filterIsInstance<com.tracelab.engine.sexpr.SList>()
        val afterText = HashSet<String>()
        for (n in b.children.filterIsInstance<com.tracelab.engine.sexpr.SList>()) afterText += after.substring(n.start, n.end)
        for (n in beforeNodes) {
            val text = before.substring(n.start, n.end)
            val uuid = n.value("uuid")
            if (uuid != null && uuid in removedUuids) continue
            if (n.head == "footprint" && n.lists("property").any { it.string(1) == "Reference" && it.string(2) == movedRef }) continue
            if (text !in afterText) return false
        }
        return true
    }
}

fun main(args: Array<String>) {
    val boards = File(args.getOrNull(0) ?: error("usage: Artifacts <boardsDir> <reportDir>"))
    val report = File(args.getOrNull(1) ?: error("usage: Artifacts <boardsDir> <reportDir>")).apply { mkdirs() }
    val upstreamDir = File(boards, "esp32-fc-rev2/upstream")
    val derivedDir = File(boards, "esp32-fc-rev2/derived")
    val upstreamBytes = File(upstreamDir, "${HeroBoard.STEM}.kicad_pcb").readBytes()
    val project = File(upstreamDir, "${HeroBoard.STEM}.kicad_pro").readText()
    val schematic = File(upstreamDir, "${HeroBoard.STEM}.kicad_sch").readBytes()
    val sha = HeroBoard.sha256(upstreamBytes)
    check(sha == HeroBoard.UPSTREAM_SHA256) { "upstream hash mismatch: $sha" }
    val upstreamText = String(upstreamBytes, Charsets.UTF_8)
    val upstream = Board.parse(upstreamText)
    val noOp = TextPatch(upstream.doc).apply().toByteArray(Charsets.UTF_8).contentEquals(upstreamBytes)
    check(noOp) { "no-op export changed bytes" }

    fun writeProject(dir: File, pcb: String) {
        dir.mkdirs()
        File(dir, "${HeroBoard.STEM}.kicad_pcb").writeText(pcb)
        File(dir, "${HeroBoard.STEM}.kicad_pro").writeText(project)
        File(dir, "${HeroBoard.STEM}.kicad_sch").writeBytes(schematic)
        File(upstreamDir, "LICENSE").copyTo(File(dir, "LICENSE"), overwrite = true)
    }

    val cosmeticText = HeroBoard.cosmeticDerivative(upstream)
    writeProject(File(derivedDir, "cosmetic"), cosmeticText)
    val cosmetic = Board.parse(cosmeticText)
    val rules = HeroBoard.rules(project, cosmetic)

    val variants = ArrayList<Any?>()
    for (variant in listOf(Enclosure.LID_A, Enclosure.LID_B)) variants += repairVariant(variant, cosmetic, cosmeticText, rules, derivedDir, ::writeProject)

    val thermal = thermalReport(cosmetic, report)

    val manifest = linkedMapOf(
        "upstream" to linkedMapOf(
            "sha256" to sha,
            "version" to upstream.version,
            "counts" to upstream.counts().let { c -> linkedMapOf("footprints" to c.footprints, "segments" to c.segments, "vias" to c.vias, "copperLayers" to c.copperLayers, "copperLayerNames" to upstream.copperLayers, "zones" to c.zones, "arcs" to c.arcs, "nets" to c.nets) },
            "noOpExportByteIdentical" to noOp,
        ),
        "cosmetic" to linkedMapOf(
            "removed" to HeroBoard.LOGO_REF,
            "sha256" to HeroBoard.sha256(cosmeticText.toByteArray()),
            "counts" to cosmetic.counts().let { c -> linkedMapOf("footprints" to c.footprints, "segments" to c.segments, "vias" to c.vias) },
        ),
        "variants" to variants,
        "thermal" to thermal,
    )
    File(report, "artifacts.json").writeText(Json.write(manifest, "  "))
    println(Json.write(manifest, "  "))
}

private fun repairVariant(
    variant: LidVariant,
    board: Board,
    text: String,
    rules: DesignRules,
    derivedDir: File,
    writeProject: (File, String) -> Unit,
): Map<String, Any?> {
    val verifier = RepairVerifier(board, rules, variant)
    val baseline = NearestClearPose.search(verifier)
    val verdict = baseline.verdict ?: return linkedMapOf("variant" to variant.id, "baseline" to "no passing pose in bounds", "posesTried" to baseline.posesTried)
    val reroute = verdict.reroute!!
    val repaired = BoardPatcher.apply(board, reroute, verifier.scenario.editable)
    val negative = BoardPatcher.moveOnly(board, verifier.scenario.editable, verdict.pose)
    val id = variant.id.lowercase()
    writeProject(File(derivedDir, "repaired-lid-$id"), repaired.text)
    writeProject(File(derivedDir, "negative-control-lid-$id"), negative.text)
    val touched = board.footprint(verifier.scenario.editable).pads.filter { it.net != 0 }.map { board.netName(it.net) }.toSet()
    val repairedBoard = Board.parse(repaired.text)
    val negativeBoard = Board.parse(negative.text)
    val repairedAudit = ExportAudit.touchedNets(board, repairedBoard, touched)
    val negativeAudit = ExportAudit.touchedNets(board, negativeBoard, touched)
    val untouched = ExportAudit.untouchedLinesIdentical(text, repaired.text, repaired.summary.removedUuids, verifier.scenario.editable)
    val reverify = RepairVerifier(repairedBoard, rules, variant)
    val repairedFit = reverify.baselineFit
    return linkedMapOf(
        "variant" to variant.id,
        "label" to variant.label,
        "plantedNominalMarginMm" to verifier.baselineFit.nominalMargin,
        "plantedWorstCaseMarginMm" to verifier.baselineFit.worstCaseMargin,
        "baselinePose" to poseJson(verdict),
        "baselineSearch" to linkedMapOf("posesInBounds" to baseline.posesTried, "fullEvaluations" to baseline.fullEvaluations, "millis" to baseline.millis),
        "checks" to verdict.checks.map { linkedMapOf("id" to it.id.name, "pass" to it.pass, "measured" to it.measured, "details" to it.details) },
        "rerouted" to linkedMapOf(
            "pads" to reroute.reroutedPads,
            "routes" to reroute.routes.map { r -> linkedMapOf("pad" to r.padId, "net" to r.netName, "widthMm" to r.width, "anchor" to listOf(r.anchor.x, r.anchor.y), "anchorKind" to r.anchorKind, "oldLengthMm" to r.oldLength, "newLengthMm" to r.newLength, "points" to r.path.points.map { listOf(it.x, it.y) }) },
            "removedSegments" to repaired.summary.removedSegments,
            "addedSegments" to repaired.summary.addedSegments,
        ),
        "repairedExport" to linkedMapOf(
            "path" to "boards/esp32-fc-rev2/derived/repaired-lid-$id/${HeroBoard.STEM}.kicad_pcb",
            "sha256" to HeroBoard.sha256(repaired.text.toByteArray()),
            "reparsedFitStatus" to repairedFit.status.name,
            "reparsedWorstCaseMarginMm" to repairedFit.worstCaseMargin,
            "touchedNetPartitionsPreserved" to repairedAudit.partitionsPreserved,
            "touchedNetDanglingEnds" to repairedAudit.danglingEnds,
            "newlyIsolatedPads" to repairedAudit.isolatedPads,
            "untouchedRecordsByteIdentical" to untouched,
        ),
        "negativeControl" to linkedMapOf(
            "path" to "boards/esp32-fc-rev2/derived/negative-control-lid-$id/${HeroBoard.STEM}.kicad_pcb",
            "sha256" to HeroBoard.sha256(negative.text.toByteArray()),
            "touchedNetPartitionsPreserved" to negativeAudit.partitionsPreserved,
            "touchedNetDanglingEnds" to negativeAudit.danglingEnds,
            "newlyIsolatedPads" to negativeAudit.isolatedPads,
        ),
    )
}

private fun poseJson(v: RepairVerdict) = linkedMapOf("x" to v.pose.x, "y" to v.pose.y, "rotation" to v.pose.rotation)

private fun thermalReport(board: Board, report: File): Map<String, Any?> {
    val model = BoardThermalModel.build(board)
    val system = ThermalSystem(model.problem)
    val solver = ThermalSolver()
    val cases = LoadCase.CASES
    val solutions = cases.map { c -> c to solver.solve(system, model.power(c)) }
    val bench = ThermalBenchmark.run(model.problem, warmups = 10, runs = 40, powerForRun = { k ->
        val amps = 0.5 + (k % 11) * 0.1
        model.power(LoadCase.fiveVoltLoad(amps))
    }, solver = solver)
    File(report, "thermal-benchmark.csv").writeText(bench.toCsv())
    return linkedMapOf(
        "grid" to "${model.nx}x${model.ny}x${model.problem.layers}",
        "cellMm" to listOf(model.problem.cellX * 1000, model.problem.cellY * 1000),
        "cases" to solutions.map { (c, s) ->
            linkedMapOf(
                "id" to c.id,
                "label" to c.label,
                "inputW" to c.totalWatts,
                "peakRiseC" to s.peakRiseC(c.ambientC),
                "iterations" to s.iterations,
                "relativeResidual" to s.relativeResidual,
                "powerImbalance" to s.powerImbalance,
                "losses" to c.losses.map { linkedMapOf("ref" to it.ref, "watts" to it.watts, "basis" to it.basis) },
            )
        },
        "benchmark" to linkedMapOf("runs" to bench.runs, "warmStarted" to bench.warmStartedFromPreviousRun, "p50Ms" to bench.p50Millis, "p95Ms" to bench.p95Millis, "maxMs" to bench.maxMillis, "allConverged" to bench.allConverged, "csv" to "thermal-benchmark.csv"),
        "assumptions" to linkedMapOf("ambientC" to 25.0, "hTopWm2K" to 10.0, "hBottomWm2K" to 10.0, "kCopper" to 385.0, "kFr4InPlane" to 0.8, "kFr4Through" to 0.3, "platingMm" to BoardThermalModel.PLATING_MM, "edges" to "insulated", "excluded" to "airflow, radiation, transients, junction temperatures, enclosure heatsinking"),
    )
}
