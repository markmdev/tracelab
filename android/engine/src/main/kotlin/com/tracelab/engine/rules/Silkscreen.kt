package com.tracelab.engine.rules

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.CopperShape
import com.tracelab.engine.board.Footprint
import com.tracelab.engine.board.ShapeDistance
import com.tracelab.engine.geom.KicadTransform
import com.tracelab.engine.geom.Vec2

data class SilkShape(val owner: String, val label: String, val shape: CopperShape)

object Silkscreen {
    const val MARGIN = 0.05
    private const val CHAR_ADVANCE = 0.9

    fun shapes(fp: Footprint, at: Vec2 = fp.at, rotation: Double = fp.rotation, layer: String = "F.SilkS"): List<SilkShape> {
        val out = ArrayList<SilkShape>()
        fun b(p: Vec2) = KicadTransform.toBoard(at, rotation, p)
        for (g in fp.graphics.filter { it.layer == layer && !it.hidden }) {
            val r = maxOf(g.width, 0.12) / 2
            when (g.kind) {
                "line" -> out += SilkShape(fp.ref, "${fp.ref} silk line", CopperShape.Capsule(b(g.points[0]), b(g.points[1]), r))
                "rect", "poly" -> g.points.indices.forEach { k ->
                    out += SilkShape(fp.ref, "${fp.ref} silk outline", CopperShape.Capsule(b(g.points[k]), b(g.points[(k + 1) % g.points.size]), r))
                }
                "arc" -> g.points.zipWithNext().forEach { (p, q) -> out += SilkShape(fp.ref, "${fp.ref} silk arc", CopperShape.Capsule(b(p), b(q), r)) }
                "circle" -> {
                    val c = g.points[0]
                    val rad = c.dist(g.points[1])
                    val pts = (0 until 16).map { k -> c + Vec2(kotlin.math.cos(k * Math.PI / 8), kotlin.math.sin(k * Math.PI / 8)) * rad }
                    pts.indices.forEach { k -> out += SilkShape(fp.ref, "${fp.ref} silk circle", CopperShape.Capsule(b(pts[k]), b(pts[(k + 1) % pts.size]), r)) }
                }
                "text" -> {
                    val text = g.text ?: continue
                    if (text.isBlank()) continue
                    val half = Vec2(text.length * CHAR_ADVANCE * g.width / 2, g.width / 2)
                    out += SilkShape(fp.ref, "${fp.ref} silk text '$text'", CopperShape.RoundRect(b(g.points[0]), half, g.angleDeg + (rotation - fp.rotation), 0.0))
                }
            }
        }
        return out
    }

    fun conflicts(board: Board, ref: String, at: Vec2, rotation: Double): List<String> {
        val moved = board.footprint(ref)
        val movedPads = moved.pads.filter { p -> p.copperLayers(board).contains("F.Cu") }.map { it to it.copperShape(at, rotation) }
        val movedSilk = shapes(moved, at, rotation)
        val out = LinkedHashSet<String>()
        for (fp in board.footprints) {
            if (fp === moved) continue
            for (s in shapes(fp)) for ((pad, shape) in movedPads) {
                if (ShapeDistance.between(s.shape, shape) < MARGIN) out += "${s.label} over moved pad ${pad.id}"
            }
            for (pad in fp.pads.filter { it.copperLayers(board).contains("F.Cu") }) {
                val shape = pad.copperShape()
                for (s in movedSilk) if (ShapeDistance.between(s.shape, shape) < MARGIN) out += "${s.label} over pad ${pad.id}"
            }
        }
        return out.toList()
    }
}
