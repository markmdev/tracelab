package com.tracelab.engine.pipeline

import com.tracelab.engine.board.Board
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.json.Json
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.mech.FitVerifier
import com.tracelab.engine.mech.Footprint2D
import com.tracelab.engine.mech.ToleranceStack
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.scenario.BoardSpec
import com.tracelab.engine.scenario.Boards
import java.io.File
import kotlin.math.abs

object FitSections {
    private fun mm(v: Double) = Math.round(v * 10000) / 10000.0

    private fun span(r: Rect, axis: String) = if (axis == "x") r.minX to r.maxX else r.minY to r.maxY

    private fun range(p: Pair<Double, Double>) = linkedMapOf("min" to mm(p.first), "max" to mm(p.second))

    fun board(spec: BoardSpec, boards: File): Map<String, Any?> {
        val dir = File(boards, spec.workingDir)
        val board = Board.parse(File(dir, "${spec.stem}.kicad_pcb").readText())
        val rules = BoardFiles.rules(File(dir, "${spec.stem}.kicad_pro").readText(), board)
        return linkedMapOf(
            "id" to spec.id,
            "part" to spec.editable.ref,
            "boardThicknessMm" to mm(board.thickness),
            "lids" to spec.lids.map { lid ->
                val v = RepairVerifier(spec, board, rules, lid)
                val enclosure = v.scenario.enclosure
                val rib = enclosure.plannedRib
                val ribBox = rib.plan.bounds
                val axis = if (ribBox.width <= ribBox.height) "x" else "y"
                val body = v.scenario.body()
                val height = checkNotNull(body.height) { "${spec.id} ${spec.editable.ref} has no height" }
                val (ribMin, ribMax) = span(ribBox, axis)
                val (bodyMin, bodyMax) = span(body.plan.bounds, axis)
                val fit = v.baselineFit
                val gap = if ((bodyMin + bodyMax) / 2 < (ribMin + ribMax) / 2) ribMin - bodyMax else bodyMin - ribMax
                check(abs(gap - fit.lateralGapToNearestRib!!) < 1e-6) { "${spec.id} lid ${lid.id}: the section shows a ${mm(gap)} mm gap, the fit check measured ${fit.lateralGapToNearestRib}" }
                check(abs(rib.zMin - (enclosure.boardTop + height.nominal) - fit.nominalMargin!!) < 1e-6) { "${spec.id} lid ${lid.id}: the section's rib height disagrees with the fit check" }
                val centre = body.plan.bounds.center
                val tolerances = ToleranceStack()
                linkedMapOf(
                    "id" to lid.id,
                    "axis" to axis,
                    "cutAtMm" to mm(if (axis == "x") centre.y else centre.x),
                    "designedPose" to v.scenario.startPose.let { linkedMapOf("x" to it.x, "y" to it.y, "rotation" to it.rotation) },
                    "part" to linkedMapOf(
                        "shape" to if (body.plan is Footprint2D.Circle) "cylinder" else "box",
                        "minMm" to mm(bodyMin),
                        "maxMm" to mm(bodyMax),
                        "heightMm" to height.nominal,
                        "heightPlusMm" to height.plusTolerance,
                        "heightSource" to height.source,
                    ),
                    "rib" to linkedMapOf("minMm" to mm(ribMin), "maxMm" to mm(ribMax), "bottomAboveBoardMm" to mm(rib.zMin - enclosure.boardTop)),
                    "lid" to linkedMapOf("undersideAboveBoardMm" to mm(enclosure.ceiling - enclosure.boardTop), "plateMm" to Enclosure.PLATE),
                    "boardEdgeMm" to range(span(enclosure.outline, axis)),
                    "caseWallMm" to range(span(enclosure.inner, axis)) + ("thicknessMm" to Enclosure.WALL),
                    "tolerance" to linkedMapOf("zStackMm" to mm(tolerances.zStack(height.plusTolerance)), "planLimitMm" to mm(tolerances.xyStack(body.planTolerance)), "requiredClosureMm" to FitVerifier.REQUIRED_MARGIN),
                    "designed" to linkedMapOf("status" to fit.status.name, "governing" to fit.governing?.id, "nominalClosureMm" to mm(fit.nominalMargin), "worstClosureMm" to mm(fit.worstCaseMargin!!), "planGapMm" to mm(fit.lateralGapToNearestRib)),
                )
            },
        )
    }

    fun write(boards: File): String = Json.write(linkedMapOf("boards" to Boards.ALL.map { board(it, boards) }), "  ") + "\n"
}

fun main(args: Array<String>) {
    val usage = "usage: FitSections <boardsDir> <outFile>"
    val boards = File(args.getOrNull(0) ?: error(usage))
    val out = File(args.getOrNull(1) ?: error(usage))
    out.writeText(FitSections.write(boards))
    println("wrote ${out.name}")
}
