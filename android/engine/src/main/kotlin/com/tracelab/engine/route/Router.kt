package com.tracelab.engine.route

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.CopperItem
import com.tracelab.engine.board.CopperShape
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.board.PadType
import com.tracelab.engine.board.ShapeDistance
import com.tracelab.engine.board.SpatialGrid
import com.tracelab.engine.geom.Dist
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

data class Violation(val rule: String, val subject: String, val other: String, val required: Double, val actual: Double, val at: Vec2) {
    fun describe() = if (rule == POUR_SPLIT && actual > required) String.format(java.util.Locale.US, "%s: %s cuts the %s from %.0f into %.0f islands", rule, other, subject, required, actual)
    else if (rule == POUR_SPLIT) String.format(java.util.Locale.US, "%s: %s cuts the %s and leaves pads on a different island", rule, other, subject)
    else String.format(java.util.Locale.US, "%s: %s vs %s needs %.3f mm, has %.3f mm", rule, subject, other, required, actual)

    companion object {
        const val POUR_SPLIT = "pour_split"
    }
}

class Obstacles(val board: Board, val rules: DesignRules, items: List<CopperItem>) {
    private val grid = SpatialGrid<CopperItem>(2.0).also { g -> items.forEach { g.add(it, it.shape.bounds) } }
    private val holes = board.footprints.flatMap { fp -> fp.pads.filter { it.type == PadType.NP_THRU_HOLE } }
        .map { it.center() to (it.drill ?: it.size.x) / 2 }
    private val keepouts = board.zones.filter { it.keepout?.tracks == true }

    fun copperViolation(shape: CopperShape, layer: String, net: Int, subject: String, ignore: (CopperItem) -> Boolean = { false }): Violation? {
        val netName = board.netName(net)
        val reach = shape.bounds.inflate(MAX_CLEARANCE)
        for (o in grid.query(reach)) {
            if (o.net == net || layer !in o.layers || ignore(o) || o is CopperItem.FillItem) continue
            val need = rules.clearance(netName, board.netName(o.net)) + SAFETY
            val d = ShapeDistance.between(shape, o.shape)
            if (d < need) return Violation("clearance", subject, o.label, need, d, shape.bounds.center)
        }
        return null
    }

    fun edgeViolation(shape: CopperShape, subject: String): Violation? {
        val need = rules.copperEdgeClearance + SAFETY
        for ((a, b) in board.edgeSegments) {
            val d = ShapeDistance.segmentTo(a, b, shape)
            if (d < need) return Violation("copper_edge_clearance", subject, "board edge", need, d, shape.bounds.center)
        }
        return null
    }

    fun holeViolation(shape: CopperShape, subject: String): Violation? {
        val need = rules.holeClearance + SAFETY
        for ((c, r) in holes) {
            val d = ShapeDistance.pointTo(c, shape) - r
            if (d < need) return Violation("hole_clearance", subject, "hole at ${c.x},${c.y}", need, d, c)
        }
        return null
    }

    fun keepoutViolation(shape: CopperShape, layer: String, subject: String): Violation? {
        for (z in keepouts) {
            if (!z.onLayer(layer, board)) continue
            val d = ShapeDistance.between(shape, CopperShape.Area(z.outline))
            if (d <= 0.0) return Violation("keepout", subject, "${z.owner?.ref ?: "board"} rule area", 0.0, d, shape.bounds.center)
        }
        return null
    }

    fun segmentViolation(a: Vec2, b: Vec2, width: Double, layer: String, net: Int, subject: String): Violation? {
        val s = CopperShape.Capsule(a, b, width / 2)
        return copperViolation(s, layer, net, subject) ?: edgeViolation(s, subject) ?: holeViolation(s, subject) ?: keepoutViolation(s, layer, subject)
    }

    companion object {
        const val SAFETY = 0.005
        const val MAX_CLEARANCE = 1.0
    }
}

data class RoutedPath(val points: List<Vec2>) {
    val length: Double get() = points.zipWithNext().sumOf { (a, b) -> a.dist(b) }
    val bends: Int get() = maxOf(0, points.size - 2)
    val segments: List<Pair<Vec2, Vec2>> get() = points.zipWithNext()
}

object OctilinearRouter {
    private const val BEND_COST = 0.4
    private const val WAYPOINT_PITCH = 0.25
    private const val WAYPOINT_MARGIN = 3.0

    fun twoLeg(a: Vec2, b: Vec2): List<List<Vec2>> {
        val dx = b.x - a.x
        val dy = b.y - a.y
        if (abs(dx) < 1e-9 || abs(dy) < 1e-9 || abs(abs(dx) - abs(dy)) < 1e-9) return listOf(listOf(a, b))
        val d = min(abs(dx), abs(dy))
        val diag = Vec2(sign(dx) * d, sign(dy) * d)
        return listOf(listOf(a, a + diag, b), listOf(a, b - diag, b))
    }

    fun candidates(a: Vec2, b: Vec2): Sequence<RoutedPath> {
        val direct = twoLeg(a, b).map { simplify(it) }
        val box = Rect.around(a, b, WAYPOINT_MARGIN)
        val via = ArrayList<RoutedPath>()
        var x = box.minX
        while (x <= box.maxX) {
            var y = box.minY
            while (y <= box.maxY) {
                val w = Vec2(x, y)
                for (p in twoLeg(a, w)) for (q in twoLeg(w, b)) via += simplify(p + q.drop(1))
                y += WAYPOINT_PITCH
            }
            x += WAYPOINT_PITCH
        }
        return (direct + via).distinctBy { it.points }.sortedBy { it.length + BEND_COST * it.bends }.asSequence()
    }

    fun simplify(points: List<Vec2>): RoutedPath {
        val out = ArrayList<Vec2>()
        for (p in points.map { it.snapped() }) {
            if (out.isNotEmpty() && out.last().near(p, 1e-6)) continue
            if (out.size >= 2) {
                val a = out[out.size - 2]
                val b = out.last()
                if (abs((b - a).cross(p - b)) < 1e-9 && (b - a).dot(p - b) > 0) {
                    out[out.size - 1] = p
                    continue
                }
            }
            out += p
        }
        return RoutedPath(out)
    }

    fun isOctilinear(path: RoutedPath): Boolean = path.segments.all { (a, b) ->
        val dx = abs(b.x - a.x)
        val dy = abs(b.y - a.y)
        dx < 2e-6 || dy < 2e-6 || abs(dx - dy) < 2e-6
    }

    fun selfOverlaps(path: RoutedPath): Boolean {
        val s = path.segments
        for (i in s.indices) for (j in i + 2 until s.size) {
            if (Dist.segmentSegment(s[i].first, s[i].second, s[j].first, s[j].second) < 1e-6) return true
        }
        return false
    }
}
