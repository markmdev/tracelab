package com.tracelab.engine.board

import com.tracelab.engine.geom.Dist
import com.tracelab.engine.geom.KicadTransform
import com.tracelab.engine.geom.Vec2
import kotlin.math.max

object ShapeDistance {
    fun segmentTo(a: Vec2, b: Vec2, shape: CopperShape): Double = when (shape) {
        is CopperShape.Capsule -> Dist.segmentSegment(a, b, shape.a, shape.b) - shape.radius
        is CopperShape.Disc -> Dist.pointSegment(shape.c, a, b) - shape.radius
        is CopperShape.RoundRect -> {
            val la = KicadTransform.toLocal(shape.c, shape.angleDeg, a)
            val lb = KicadTransform.toLocal(shape.c, shape.angleDeg, b)
            val inner = Vec2(max(0.0, shape.half.x - shape.radius), max(0.0, shape.half.y - shape.radius))
            Dist.segmentAabb(la, lb, inner) - shape.radius
        }
        is CopperShape.Area -> shape.polygon.segmentDistance(a, b)
    }

    fun pointTo(p: Vec2, shape: CopperShape): Double = segmentTo(p, p, shape)

    fun between(s: CopperShape, t: CopperShape): Double = when (s) {
        is CopperShape.Capsule -> segmentTo(s.a, s.b, t) - s.radius
        is CopperShape.Disc -> segmentTo(s.c, s.c, t) - s.radius
        is CopperShape.RoundRect -> when (t) {
            is CopperShape.Capsule -> segmentTo(t.a, t.b, s) - t.radius
            is CopperShape.Disc -> segmentTo(t.c, t.c, s) - t.radius
            else -> roundRectEdges(s).minOf { (a, b) -> segmentTo(a, b, t) }.let { d -> if (contains(s, centerOf(t)) || contains(t, s.c)) 0.0 else d }
        }
        is CopperShape.Area -> when (t) {
            is CopperShape.Area -> if (s.polygon.overlaps(t.polygon)) 0.0 else s.polygon.edges().minOf { (a, b) -> segmentTo(a, b, t) }
            else -> between(t, s)
        }
    }

    fun contains(shape: CopperShape, p: Vec2): Boolean = pointTo(p, shape) <= 0.0

    private fun centerOf(s: CopperShape): Vec2 = when (s) {
        is CopperShape.Capsule -> (s.a + s.b) * 0.5
        is CopperShape.Disc -> s.c
        is CopperShape.RoundRect -> s.c
        is CopperShape.Area -> s.polygon.points.first()
    }

    private fun roundRectEdges(s: CopperShape.RoundRect): List<Pair<Vec2, Vec2>> {
        val h = s.half
        val local = listOf(Vec2(-h.x, -h.y), Vec2(h.x, -h.y), Vec2(h.x, h.y), Vec2(-h.x, h.y))
        val pts = local.map { KicadTransform.toBoard(s.c, s.angleDeg, it) }
        return (0 until 4).map { pts[it] to pts[(it + 1) % 4] }
    }
}

class DesignRules(
    val defaultClearance: Double,
    val netClearance: Map<String, Double>,
    val copperEdgeClearance: Double,
    val holeClearance: Double,
    val minTrackWidth: Double,
) {
    fun clearance(a: String, b: String) = max(netClearance[a] ?: defaultClearance, netClearance[b] ?: defaultClearance)

    companion object {
        fun fromProject(json: Map<String, Any?>, netNames: Collection<String>): DesignRules {
            @Suppress("UNCHECKED_CAST")
            val board = json["board"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val rules = (board["design_settings"] as Map<String, Any?>)["rules"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val netSettings = json["net_settings"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val classes = (netSettings["classes"] as List<Map<String, Any?>>).associate { it["name"] as String to (it["clearance"] as Number).toDouble() }
            @Suppress("UNCHECKED_CAST")
            val patterns = (netSettings["netclass_patterns"] as? List<Map<String, Any?>>).orEmpty()
            val defaultClearance = classes["Default"] ?: (rules["min_clearance"] as Number).toDouble()
            val perNet = HashMap<String, Double>()
            for (name in netNames) {
                val matched = patterns.filter { name.contains(it["pattern"] as String) }.mapNotNull { classes[it["netclass"] as String] }
                perNet[name] = (matched + defaultClearance).max()
            }
            return DesignRules(
                defaultClearance = defaultClearance,
                netClearance = perNet,
                copperEdgeClearance = (rules["min_copper_edge_clearance"] as Number).toDouble(),
                holeClearance = (rules["min_hole_clearance"] as Number).toDouble(),
                minTrackWidth = (rules["min_track_width"] as Number).toDouble(),
            )
        }
    }
}
