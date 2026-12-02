package com.tracelab.engine.mech

import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

sealed class Footprint2D {
    abstract val bounds: Rect

    data class Box(val center: Vec2, val half: Vec2, val angleDeg: Double = 0.0) : Footprint2D() {
        override val bounds: Rect
            get() {
                val r = Math.toRadians(angleDeg)
                val ex = abs(half.x * cos(r)) + abs(half.y * sin(r))
                val ey = abs(half.x * sin(r)) + abs(half.y * cos(r))
                return Rect(center.x - ex, center.y - ey, center.x + ex, center.y + ey)
            }

        fun corners(): List<Vec2> {
            val r = Math.toRadians(angleDeg)
            val u = Vec2(cos(r), -sin(r))
            val v = Vec2(sin(r), cos(r))
            return listOf(
                center - u * half.x - v * half.y,
                center + u * half.x - v * half.y,
                center + u * half.x + v * half.y,
                center - u * half.x + v * half.y,
            )
        }

        fun toLocal(p: Vec2): Vec2 {
            val r = Math.toRadians(angleDeg)
            val d = p - center
            return Vec2(d.x * cos(r) - d.y * sin(r), d.x * sin(r) + d.y * cos(r))
        }
    }

    data class Circle(val center: Vec2, val radius: Double) : Footprint2D() {
        override val bounds get() = Rect(center.x - radius, center.y - radius, center.x + radius, center.y + radius)
    }

    fun inflated(d: Double): Footprint2D = when (this) {
        is Box -> Box(center, Vec2(half.x + d, half.y + d), angleDeg)
        is Circle -> Circle(center, radius + d)
    }
}

object Planar {
    fun distance(a: Footprint2D, b: Footprint2D): Double = when (a) {
        is Footprint2D.Circle -> when (b) {
            is Footprint2D.Circle -> a.center.dist(b.center) - a.radius - b.radius
            is Footprint2D.Box -> pointBox(a.center, b) - a.radius
        }
        is Footprint2D.Box -> when (b) {
            is Footprint2D.Circle -> pointBox(b.center, a) - b.radius
            is Footprint2D.Box -> boxBox(a, b)
        }
    }

    fun pointBox(p: Vec2, b: Footprint2D.Box): Double {
        val l = b.toLocal(p)
        val dx = abs(l.x) - b.half.x
        val dy = abs(l.y) - b.half.y
        return if (dx <= 0 && dy <= 0) max(dx, dy) else hypot(max(dx, 0.0), max(dy, 0.0))
    }

    private fun boxBox(a: Footprint2D.Box, b: Footprint2D.Box): Double {
        val depth = penetration(a, b)
        if (depth >= 0) return -depth
        val ca = a.corners()
        val cb = b.corners()
        var best = Double.MAX_VALUE
        for (i in 0 until 4) for (j in 0 until 4) {
            best = min(best, com.tracelab.engine.geom.Dist.segmentSegment(ca[i], ca[(i + 1) % 4], cb[j], cb[(j + 1) % 4]))
        }
        return best
    }

    private fun axes(b: Footprint2D.Box): List<Vec2> {
        val r = Math.toRadians(b.angleDeg)
        return listOf(Vec2(cos(r), -sin(r)), Vec2(sin(r), cos(r)))
    }

    private fun interval(corners: List<Vec2>, axis: Vec2): Pair<Double, Double> {
        val p = corners.map { it.dot(axis) }
        return p.min() to p.max()
    }

    fun overlaps(a: Footprint2D.Box, b: Footprint2D.Box): Boolean = penetration(a, b) > 0

    private fun penetration(a: Footprint2D.Box, b: Footprint2D.Box): Double {
        val ca = a.corners()
        val cb = b.corners()
        var least = Double.MAX_VALUE
        for (axis in axes(a) + axes(b)) {
            val (a0, a1) = interval(ca, axis)
            val (b0, b1) = interval(cb, axis)
            least = min(least, min(a1, b1) - max(a0, b0))
        }
        return least
    }
}

data class Solid(val id: String, val plan: Footprint2D, val zMin: Double, val zMax: Double, val zTolerance: Double, val kind: SolidKind) {
    val bounds get() = plan.bounds
}

enum class SolidKind { LID_PLATE, LID_RIB, LID_BOSS, LID_WALL, BASE_FLOOR, BASE_STANDOFF, BASE_WALL }

class SolidBvh(solids: List<Solid>) {
    private class Node(val bounds: Rect, val left: Node?, val right: Node?, val leaf: Solid?)

    private val root: Node? = build(solids)

    private fun build(items: List<Solid>): Node? {
        if (items.isEmpty()) return null
        if (items.size == 1) return Node(items[0].bounds, null, null, items[0])
        val b = items.map { it.bounds }.reduce(Rect::union)
        val sorted = if (b.width >= b.height) items.sortedBy { it.bounds.center.x } else items.sortedBy { it.bounds.center.y }
        val mid = sorted.size / 2
        val l = build(sorted.subList(0, mid))!!
        val r = build(sorted.subList(mid, sorted.size))!!
        return Node(b, l, r, null)
    }

    fun query(r: Rect): List<Solid> {
        val out = ArrayList<Solid>()
        fun visit(n: Node?) {
            if (n == null || !n.bounds.intersects(r)) return
            n.leaf?.let { out += it }
            visit(n.left)
            visit(n.right)
        }
        visit(root)
        return out
    }

    fun nodesVisitedFor(r: Rect): Int {
        var count = 0
        fun visit(n: Node?) {
            if (n == null) return
            count++
            if (!n.bounds.intersects(r)) return
            visit(n.left)
            visit(n.right)
        }
        visit(root)
        return count
    }
}

data class Ray3(val ox: Double, val oy: Double, val oz: Double, val dx: Double, val dy: Double, val dz: Double)

object RayCast {
    fun hit(ray: Ray3, s: Solid): Double? {
        val (tz0, tz1) = slab(ray.oz, ray.dz, s.zMin, s.zMax) ?: return null
        val (tp0, tp1) = when (val p = s.plan) {
            is Footprint2D.Box -> {
                val o = p.toLocal(Vec2(ray.ox, ray.oy))
                val r = Math.toRadians(p.angleDeg)
                val d = Vec2(ray.dx * cos(r) - ray.dy * sin(r), ray.dx * sin(r) + ray.dy * cos(r))
                val sx = slab(o.x, d.x, -p.half.x, p.half.x) ?: return null
                val sy = slab(o.y, d.y, -p.half.y, p.half.y) ?: return null
                max(sx.first, sy.first) to min(sx.second, sy.second)
            }
            is Footprint2D.Circle -> {
                val ox = ray.ox - p.center.x
                val oy = ray.oy - p.center.y
                val a = ray.dx * ray.dx + ray.dy * ray.dy
                val c = ox * ox + oy * oy - p.radius * p.radius
                if (a == 0.0) {
                    if (c > 0) return null
                    Double.NEGATIVE_INFINITY to Double.POSITIVE_INFINITY
                } else {
                    val b = ox * ray.dx + oy * ray.dy
                    val disc = b * b - a * c
                    if (disc < 0) return null
                    val sq = sqrt(disc)
                    (-b - sq) / a to (-b + sq) / a
                }
            }
        }
        val t0 = max(tz0, tp0)
        val t1 = min(tz1, tp1)
        if (t0 > t1 || t1 < 0) return null
        return max(t0, 0.0)
    }

    private fun slab(o: Double, d: Double, lo: Double, hi: Double): Pair<Double, Double>? {
        if (d == 0.0) return if (o in lo..hi) Double.NEGATIVE_INFINITY to Double.POSITIVE_INFINITY else null
        val a = (lo - o) / d
        val b = (hi - o) / d
        return min(a, b) to max(a, b)
    }

    fun nearest(ray: Ray3, solids: List<Solid>): Pair<Solid, Double>? =
        solids.mapNotNull { s -> hit(ray, s)?.let { s to it } }.minByOrNull { it.second }
}
