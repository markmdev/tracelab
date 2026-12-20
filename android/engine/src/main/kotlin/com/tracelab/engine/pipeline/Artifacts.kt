package com.tracelab.engine.pipeline

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.Connectivity
import com.tracelab.engine.board.CopperModel
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.json.Json
import com.tracelab.engine.mech.LidVariant
import com.tracelab.engine.scenario.BoardSpec
import com.tracelab.engine.scenario.Boards
import com.tracelab.engine.repair.NearestClearPose
import com.tracelab.engine.repair.RepairVerdict
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.route.BoardPatcher
import com.tracelab.engine.sexpr.SDocument
import com.tracelab.engine.sexpr.TextPatch
import com.tracelab.engine.thermal.BoardThermalModel
import com.tracelab.engine.thermal.ThermalBenchmark
import com.tracelab.engine.thermal.ThermalSolver
import com.tracelab.engine.thermal.ThermalSystem
import java.io.File
import java.security.MessageDigest

object BoardFiles {
    fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun rules(projectJson: String, board: Board) = DesignRules.fromProject(Json.obj(projectJson), board.nets.values)

    fun cosmeticDerivative(upstream: Board, refs: List<String>): String {
        var text = upstream.doc.text
        for (ref in refs) {
            val board = Board.parse(text)
            val logo = board.footprint(ref)
            require(logo.pads.isEmpty()) { "$ref has pads; refusing a cosmetic-only removal" }
            require(logo.graphics.none { it.layer.endsWith(".Cu") }) { "$ref has copper graphics; refusing a cosmetic-only removal" }
            text = BoardPatcher.removeFootprint(board, ref)
        }
        return text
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
    val usage = "usage: Artifacts <boardsDir> <reportDir> [boardId...]"
    val boards = File(args.getOrNull(0) ?: error(usage))
    val report = File(args.getOrNull(1) ?: error(usage)).apply { mkdirs() }
    val only = args.drop(2).toSet()
    val out = ArrayList<Any?>()
    for (spec in Boards.ALL.filter { only.isEmpty() || it.id in only }) {
        val started = System.nanoTime()
        out += boardArtifacts(spec, boards, report)
        println("${spec.id} done in ${"%.1f".format((System.nanoTime() - started) / 1e9)} s")
    }
    val json = Json.write(linkedMapOf("boards" to out), "  ")
    File(report, "artifacts.json").writeText(json)
    println(json)
}

private fun boardArtifacts(spec: BoardSpec, boards: File, report: File): Map<String, Any?> {
    val upstreamDir = File(boards, "${spec.id}/upstream")
    val derivedDir = File(boards, "${spec.id}/derived")
    val upstreamBytes = File(upstreamDir, "${spec.stem}.kicad_pcb").readBytes()
    val project = File(upstreamDir, "${spec.stem}.kicad_pro").readText()
    val schematic = File(upstreamDir, "${spec.stem}.kicad_sch").readBytes()
    val sha = BoardFiles.sha256(upstreamBytes)
    check(sha == spec.upstreamSha256) { "${spec.id} upstream hash mismatch: $sha" }
    val upstreamText = String(upstreamBytes, Charsets.UTF_8)
    val upstream = Board.parse(upstreamText)
    val noOp = TextPatch(upstream.doc).apply().toByteArray(Charsets.UTF_8).contentEquals(upstreamBytes)
    check(noOp) { "${spec.id} no-op export changed bytes" }

    fun writeProject(dir: File, pcb: String) {
        dir.mkdirs()
        File(dir, "${spec.stem}.kicad_pcb").writeText(pcb)
        File(dir, "${spec.stem}.kicad_pro").writeText(project)
        File(dir, "${spec.stem}.kicad_sch").writeBytes(schematic)
        File(upstreamDir, "LICENSE").copyTo(File(dir, "LICENSE"), overwrite = true)
    }

    val workingText = if (spec.cosmeticRemove.isEmpty()) upstreamText else BoardFiles.cosmeticDerivative(upstream, spec.cosmeticRemove).also { writeProject(File(derivedDir, "cosmetic"), it) }
    val working = Board.parse(workingText)
    val rules = BoardFiles.rules(project, working)
    val variants = spec.lids.map { repairVariant(spec, it, working, workingText, rules, derivedDir, ::writeProject) }
    val thermal = thermalReport(spec, working, report)
    fun counts(b: Board) = b.counts().let { c -> linkedMapOf("footprints" to c.footprints, "segments" to c.segments, "vias" to c.vias, "copperLayers" to c.copperLayers, "copperLayerNames" to b.copperLayers, "zones" to c.zones, "arcs" to c.arcs, "nets" to c.nets) }
    return linkedMapOf(
        "id" to spec.id,
        "title" to spec.title,
        "kind" to spec.kind,
        "provenance" to linkedMapOf("author" to spec.provenance.author, "licence" to spec.provenance.licence, "repo" to spec.provenance.repo, "commit" to spec.provenance.commit, "path" to spec.provenance.path),
        "upstream" to linkedMapOf("sha256" to sha, "version" to upstream.version, "counts" to counts(upstream), "noOpExportByteIdentical" to noOp),
        "working" to linkedMapOf(
            "path" to "boards/${spec.workingDir}/${spec.stem}.kicad_pcb",
            "removed" to spec.cosmeticRemove,
            "sha256" to BoardFiles.sha256(workingText.toByteArray()),
            "counts" to counts(working),
            "layers" to working.copperLayers.map { l -> linkedMapOf("layer" to l, "segments" to working.tracks.count { it.layer == l }, "zones" to working.zones.count { it.keepout == null && it.fills[l].orEmpty().isNotEmpty() }, "nets" to working.tracks.filter { it.layer == l }.map { it.net }.distinct().size) },
        ),
        "editable" to linkedMapOf("ref" to spec.editable.ref, "label" to spec.editable.label, "package" to spec.editable.packageNote),
        "variants" to variants,
        "thermal" to thermal,
    )
}

private fun repairVariant(
    spec: BoardSpec,
    variant: LidVariant,
    board: Board,
    text: String,
    rules: DesignRules,
    derivedDir: File,
    writeProject: (File, String) -> Unit,
): Map<String, Any?> {
    val verifier = RepairVerifier(spec, board, rules, variant)
    val ref = spec.editable.ref
    val baseline = NearestClearPose.search(verifier)
    val planted = linkedMapOf(
        "status" to verifier.baselineFit.status.name,
        "nominalMarginMm" to verifier.baselineFit.nominalMargin,
        "worstCaseMarginMm" to verifier.baselineFit.worstCaseMargin,
        "planGapMm" to verifier.baselineFit.lateralGapToNearestRib,
    )
    val verdict = baseline.verdict ?: return linkedMapOf("variant" to variant.id, "label" to variant.label, "planted" to planted, "baseline" to "no passing pose in bounds", "posesTried" to baseline.posesTried)
    val reroute = verdict.reroute!!
    val repaired = BoardPatcher.apply(board, reroute, ref)
    val negative = BoardPatcher.dropRoute(board, reroute, ref, spec.outputPad)
    val id = variant.id.lowercase()
    writeProject(File(derivedDir, "repaired-lid-$id"), repaired.text)
    writeProject(File(derivedDir, "negative-control-lid-$id"), negative.text)
    val touched = board.footprint(ref).pads.filter { it.net != 0 }.map { board.netName(it.net) }.toSet()
    val repairedBoard = Board.parse(repaired.text)
    val negativeBoard = Board.parse(negative.text)
    val repairedAudit = ExportAudit.touchedNets(board, repairedBoard, touched)
    val negativeAudit = ExportAudit.touchedNets(board, negativeBoard, touched)
    val untouched = ExportAudit.untouchedLinesIdentical(text, repaired.text, repaired.summary.removedUuids, ref)
    val repairedFit = RepairVerifier(spec, repairedBoard, rules, variant).baselineFit
    return linkedMapOf(
        "variant" to variant.id,
        "label" to variant.label,
        "planted" to planted,
        "plantedNominalMarginMm" to verifier.baselineFit.nominalMargin,
        "plantedWorstCaseMarginMm" to verifier.baselineFit.worstCaseMargin,
        "startPose" to verifier.scenario.startPose.let { linkedMapOf("x" to it.x, "y" to it.y, "rotation" to it.rotation) },
        "baselinePose" to poseJson(verdict),
        "repairedFit" to linkedMapOf("status" to verdict.fit?.status?.name, "worstCaseMarginMm" to verdict.fit?.worstCaseMargin, "nominalMarginMm" to verdict.fit?.nominalMargin, "planGapMm" to verdict.fit?.lateralGapToNearestRib, "governing" to verdict.fit?.governing?.id),
        "baselineSearch" to linkedMapOf("posesInBounds" to baseline.posesInBounds, "fullEvaluations" to baseline.fullEvaluations, "millis" to baseline.millis),
        "checks" to verdict.checks.map { linkedMapOf("id" to it.id.name, "pass" to it.pass, "measured" to it.measured, "details" to it.details) },
        "rerouted" to linkedMapOf(
            "pads" to reroute.reroutedPads,
            "zonePads" to reroute.zonePads,
            "routes" to reroute.routes.map { r -> linkedMapOf("pad" to r.padId, "net" to r.netName, "layer" to r.layer, "widthMm" to r.width, "anchor" to listOf(r.anchor.x, r.anchor.y), "anchorKind" to r.anchorKind, "oldLengthMm" to r.oldLength, "newLengthMm" to r.newLength, "points" to r.path.points.map { listOf(it.x, it.y) }) },
            "removedSegments" to repaired.summary.removedSegments,
            "addedSegments" to repaired.summary.addedSegments,
        ),
        "repairedExport" to linkedMapOf(
            "path" to "boards/${spec.id}/derived/repaired-lid-$id/${spec.stem}.kicad_pcb",
            "sha256" to BoardFiles.sha256(repaired.text.toByteArray()),
            "reparsedFitStatus" to repairedFit.status.name,
            "reparsedWorstCaseMarginMm" to repairedFit.worstCaseMargin,
            "touchedNetPartitionsPreserved" to repairedAudit.partitionsPreserved,
            "touchedNetDanglingEnds" to repairedAudit.danglingEnds,
            "newlyIsolatedPads" to repairedAudit.isolatedPads,
            "untouchedRecordsByteIdentical" to untouched,
        ),
        "negativeControl" to linkedMapOf(
            "path" to "boards/${spec.id}/derived/negative-control-lid-$id/${spec.stem}.kicad_pcb",
            "breaks" to "repaired export with the rerouted copper to ${spec.outputPad} left out",
            "droppedPad" to spec.outputPad,
            "sha256" to BoardFiles.sha256(negative.text.toByteArray()),
            "touchedNetPartitionsPreserved" to negativeAudit.partitionsPreserved,
            "touchedNetDanglingEnds" to negativeAudit.danglingEnds,
            "newlyIsolatedPads" to negativeAudit.isolatedPads,
        ),
    )
}

private fun poseJson(v: RepairVerdict) = linkedMapOf("x" to v.pose.x, "y" to v.pose.y, "rotation" to v.pose.rotation)

private fun thermalReport(spec: BoardSpec, board: Board, report: File): Map<String, Any?> {
    val load = spec.load
    val model = BoardThermalModel.build(board, load = load.case(load.default), sourceRefs = load.sourceRefs)
    val system = ThermalSystem(model.problem)
    val solver = ThermalSolver()
    val solutions = load.cases.map { c -> c to solver.solve(system, model.power(c)) }
    val lo = load.steps.first()
    val hi = load.steps.last()
    val bench = ThermalBenchmark.run(model.problem, warmups = 10, runs = 40, powerForRun = { k -> model.power(load.case(lo + (k % 11) * (hi - lo) / 10)) }, solver = solver)
    val csv = "thermal-benchmark-${spec.id}.csv"
    File(report, csv).writeText(bench.toCsv())
    return linkedMapOf(
        "grid" to "${model.nx}x${model.ny}x${model.problem.layers}",
        "cellMm" to listOf(model.problem.cellX * 1000, model.problem.cellY * 1000),
        "unit" to load.unit,
        "steps" to load.steps,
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
        "benchmark" to linkedMapOf("runs" to bench.runs, "warmStarted" to bench.warmStartedFromPreviousRun, "p50Ms" to bench.p50Millis, "p95Ms" to bench.p95Millis, "maxMs" to bench.maxMillis, "allConverged" to bench.allConverged, "csv" to csv),
        "assumptions" to linkedMapOf("ambientC" to 25.0, "hTopWm2K" to 10.0, "hBottomWm2K" to 10.0, "kCopper" to 385.0, "kFr4InPlane" to 0.8, "kFr4Through" to 0.3, "platingMm" to BoardThermalModel.PLATING_MM, "edges" to "insulated", "excluded" to "airflow, radiation, transients, junction temperatures, enclosure heatsinking"),
    )
}
