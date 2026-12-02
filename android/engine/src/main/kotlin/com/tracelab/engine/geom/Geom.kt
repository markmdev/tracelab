package com.tracelab.engine.geom

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class Vec2(val x: Double, val y: Double) {
    operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)
    operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)
    operator fun times(k: Double) = Vec2(x * k, y * k)
    fun dot(o: Vec2) = x * o.x + y * o.y
    fun cross(o: Vec2) = x * o.y - y * o.x
    fun length() = hypot(x, y)
    fun dist(o: Vec2) = hypot(x - o.x, y - o.y)

    fun near(o: Vec2, eps: Double = NM) = abs(x - o.x) <= eps && abs(y - o.y) <= eps

    fun snapped() = Vec2(snap(x), snap(y))

    companion object {
        const val NM = 1e-6
        fun snap(v: Double) = Math.round(v * 1e6) / 1e6
    }
}

data class Rect(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    val width get() = maxX - minX
    val height get() = maxY - minY
    val center get() = Vec2((minX + maxX) / 2, (minY + maxY) / 2)
    fun inflate(d: Double) = Rect(minX - d, minY - d, maxX + d, maxY + d)
    fun intersects(o: Rect) = minX <= o.maxX && o.minX <= maxX && minY <= o.maxY && o.minY <= maxY
    fun contains(p: Vec2) = p.x in minX..maxX && p.y in minY..maxY
    fun union(o: Rect) = Rect(min(minX, o.minX), min(minY, o.minY), max(maxX, o.maxX), max(maxY, o.maxY))

    companion object {
        fun of(points: List<Vec2>) = Rect(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
        fun around(a: Vec2, b: Vec2, pad: Double) = Rect(min(a.x, b.x) - pad, min(a.y, b.y) - pad, max(a.x, b.x) + pad, max(a.y, b.y) + pad)
    }
}

object KicadTransform {
    fun toBoard(origin: Vec2, rotationDeg: Double, local: Vec2): Vec2 {
        val r = Math.toRadians(rotationDeg)
        val c = cos(r)
        val s = sin(r)
        return Vec2(origin.x + local.x * c + local.y * s, origin.y - local.x * s + local.y * c)
    }

    fun toLocal(origin: Vec2, rotationDeg: Double, board: Vec2): Vec2 {
        val r = Math.toRadians(rotationDeg)
        val c = cos(r)
        val s = sin(r)
        val d = board - origin
        return Vec2(d.x * c - d.y * s, d.x * s + d.y * c)
    }
}

object Dist {
    fun pointSegment(p: Vec2, a: Vec2, b: Vec2): Double {
        val ab = b - a
        val len2 = ab.dot(ab)
        if (len2 == 0.0) return p.dist(a)
        val t = ((p - a).dot(ab) / len2).coerceIn(0.0, 1.0)
        return p.dist(a + ab * t)
    }

    fun segmentsIntersect(a: Vec2, b: Vec2, c: Vec2, d: Vec2): Boolean {
        val d1 = (b - a).cross(c - a)
        val d2 = (b - a).cross(d - a)
        val d3 = (d - c).cross(a - c)
        val d4 = (d - c).cross(b - c)
        return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))
    }

    fun segmentSegment(a: Vec2, b: Vec2, c: Vec2, d: Vec2): Double {
        if (segmentsIntersect(a, b, c, d)) return 0.0
        return min(min(pointSegment(a, c, d), pointSegment(b, c, d)), min(pointSegment(c, a, b), pointSegment(d, a, b)))
    }

    fun segmentAabb(a: Vec2, b: Vec2, half: Vec2): Double {
        if (abs(a.x) <= half.x && abs(a.y) <= half.y) return 0.0
        if (abs(b.x) <= half.x && abs(b.y) <= half.y) return 0.0
        val corners = listOf(Vec2(-half.x, -half.y), Vec2(half.x, -half.y), Vec2(half.x, half.y), Vec2(-half.x, half.y))
        var best = Double.MAX_VALUE
        for (k in 0 until 4) {
            best = min(best, segmentSegment(a, b, corners[k], corners[(k + 1) % 4]))
            if (best == 0.0) return 0.0
        }
        return best
    }
}

class Polygon(val points: List<Vec2>) {
    val bounds: Rect by lazy { Rect.of(points) }

    fun contains(p: Vec2): Boolean {
        var inside = false
        var j = points.size - 1
        for (i in points.indices) {
            val pi = points[i]
            val pj = points[j]
            if ((pi.y > p.y) != (pj.y > p.y) && p.x < (pj.x - pi.x) * (p.y - pi.y) / (pj.y - pi.y) + pi.x) inside = !inside
            j = i
        }
        return inside
    }

    fun edges(): Sequence<Pair<Vec2, Vec2>> = points.indices.asSequence().map { points[it] to points[(it + 1) % points.size] }

    fun distanceToBoundary(p: Vec2): Double = edges().minOf { (a, b) -> Dist.pointSegment(p, a, b) }

    fun segmentDistance(a: Vec2, b: Vec2): Double {
        if (contains(a) || contains(b)) return 0.0
        return edges().minOf { (c, d) -> Dist.segmentSegment(a, b, c, d) }
    }

    fun area(): Double {
        var s = 0.0
        for ((a, b) in edges()) s += a.cross(b)
        return abs(s) / 2
    }

    fun overlaps(other: Polygon): Boolean {
        if (!bounds.intersects(other.bounds)) return false
        if (points.any { other.contains(it) } || other.points.any { contains(it) }) return true
        return edges().any { (a, b) -> other.edges().any { (c, d) -> Dist.segmentsIntersect(a, b, c, d) } }
    }

    fun translated(d: Vec2) = Polygon(points.map { it + d })

    companion object {
        fun rect(r: Rect) = Polygon(listOf(Vec2(r.minX, r.minY), Vec2(r.maxX, r.minY), Vec2(r.maxX, r.maxY), Vec2(r.minX, r.maxY)))
        fun circle(c: Vec2, r: Double, n: Int = 24) = Polygon((0 until n).map { k ->
            val a = 2 * Math.PI * k / n
            Vec2(c.x + r * cos(a), c.y + r * sin(a))
        })
    }
}

fun sq(v: Double) = v * v

fun sqrtSafe(v: Double) = sqrt(max(0.0, v))
