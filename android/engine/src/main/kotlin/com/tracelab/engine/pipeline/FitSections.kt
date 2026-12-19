package com.tracelab.engine.pipeline

import com.tracelab.engine.board.Board
import com.tracelab.engine.geom.Polygon
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.json.Json
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.mech.FitVerifier
import com.tracelab.engine.mech.Footprint2D
import com.tracelab.engine.mech.Solid
import com.tracelab.engine.mech.ToleranceStack
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.scenario.BoardSpec
import com.tracelab.engine.scenario.Boards
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

object FitSections {
    private fun mm(v: Double) = Math.round(v * 10000) / 10000.0

    private fun span(r: Rect, axis: String) = if (axis == "x") r.minX to r.maxX else r.minY to r.maxY

    private fun range(p: Pair<Double, Double>) = linkedMapOf("min" to mm(p.first), "max" to mm(p.second))

    fun chord(plan: Footprint2D, axis: String, at: Double): Pair<Double, Double>? = when (plan) {
        is Footprint2D.Box -> {
            check(plan.angleDeg == 0.0) { "an enclosure solid turned ${plan.angleDeg}° has no straight section" }
            val b = plan.bounds
            val (lo, hi) = if (axis == "x") b.minY to b.maxY else b.minX to b.maxX
            if (at < lo || at > hi) null else span(b, axis)
        }
        is Footprint2D.Circle -> {
            val off = at - if (axis == "x") plan.center.y else plan.center.x
            val along = if (axis == "x") plan.center.x else plan.center.y
            if (abs(off) >= plan.radius) null else sqrt(plan.radius * plan.radius - off * off).let { along - it to along + it }
        }
    }

    fun boardSpans(outline: Polygon, axis: String, at: Double): List<Pair<Double, Double>> = outline.edges().mapNotNull { (a, b) ->
        val (a0, a1) = if (axis == "x") a.y to a.x else a.x to a.y
        val (b0, b1) = if (axis == "x") b.y to b.x else b.x to b.y
        if ((a0 > at) != (b0 > at)) a1 + (at - a0) * (b1 - a1) / (b0 - a0) else null
    }.sorted().toList().chunked(2).map { it[0] to it[1] }

    private fun solid(s: Solid, shell: String, boardTop: Double): Map<String, Any?> {
        val plan = when (val p = s.plan) {
            is Footprint2D.Box -> p.bounds.let { linkedMapOf("shape" to "box", "minX" to mm(it.minX), "minY" to mm(it.minY), "maxX" to mm(it.maxX), "maxY" to mm(it.maxY)) }
            is Footprint2D.Circle -> linkedMapOf("shape" to "circle", "x" to mm(p.center.x), "y" to mm(p.center.y), "radiusMm" to p.radius)
        }
        return linkedMapOf<String, Any?>("id" to s.id, "shell" to shell, "kind" to s.kind.name) + plan + linkedMapOf("zMinMm" to mm(s.zMin - boardTop), "zMaxMm" to mm(s.zMax - boardTop))
    }

    private fun copper(board: Board): List<Map<String, Any?>> {
        val total = board.stackup.sumOf { it.thicknessMm }
        check(abs(total - board.thickness) < 1e-6) { "the stack adds up to $total mm, the board says ${board.thickness} mm" }
        var top = 0.0
        return board.stackup.mapNotNull { l ->
            val at = top
            top += l.thicknessMm
            if (l.type == "copper") linkedMapOf("layer" to l.name, "topBelowSurfaceMm" to mm(at), "thicknessMm" to l.thicknessMm) else null
        }
    }

    fun board(spec: BoardSpec, boards: File): Map<String, Any?> {
        val dir = File(boards, spec.workingDir)
        val board = Board.parse(File(dir, "${spec.stem}.kicad_pcb").readText())
        val rules = BoardFiles.rules(File(dir, "${spec.stem}.kicad_pro").readText(), board)
        return linkedMapOf(
            "id" to spec.id,
            "part" to spec.editable.ref,
            "boardThicknessMm" to mm(board.thickness),
            "copper" to copper(board),
            "outline" to board.outline.points.map { listOf(mm(it.x), mm(it.y)) },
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
                val cutAt = if (axis == "x") centre.y else centre.x
                val shells = enclosure.lid.map { it to "lid" } + enclosure.base.map { it to "base" }
                val tolerances = ToleranceStack()
                linkedMapOf(
                    "id" to lid.id,
                    "axis" to axis,
                    "cutAtMm" to mm(cutAt),
                    "designedPose" to v.scenario.startPose.let { linkedMapOf("x" to it.x, "y" to it.y, "rotation" to it.rotation) },
                    "part" to linkedMapOf(
                        "shape" to if (body.plan is Footprint2D.Circle) "cylinder" else "box",
                        "minMm" to mm(bodyMin),
                        "maxMm" to mm(bodyMax),
                        "heightMm" to height.nominal,
                        "heightPlusMm" to height.plusTolerance,
                        "heightSource" to height.source,
                    ),
                    "lid" to linkedMapOf("undersideAboveBoardMm" to mm(enclosure.ceiling - enclosure.boardTop), "plateMm" to Enclosure.PLATE),
                    "solids" to shells.map { (s, shell) -> solid(s, shell, enclosure.boardTop) },
                    "designedCut" to linkedMapOf(
                        "solids" to shells.mapNotNull { (s, _) -> chord(s.plan, axis, cutAt)?.let { linkedMapOf("id" to s.id) + range(it) } },
                        "board" to boardSpans(board.outline, axis, cutAt).map(::range),
                    ),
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
