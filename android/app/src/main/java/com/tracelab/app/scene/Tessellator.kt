package com.tracelab.app.scene

import com.tracelab.engine.board.CopperShape
import com.tracelab.engine.geom.Vec2
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class Triangles {
    private var data = FloatArray(4096)
    var size = 0
        private set

    val vertexCount get() = size / 2

    fun add(a: Vec2, b: Vec2, c: Vec2) {
        val cross = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
        if (abs(cross) < 1e-12) return
        ensure(6)
        if (cross < 0) {
            put(a); put(b); put(c)
        } else {
            put(a); put(c); put(b)
        }
    }

    fun x(i: Int) = data[2 * i]
    fun y(i: Int) = data[2 * i + 1]

    private fun put(p: Vec2) {
        data[size++] = p.x.toFloat()
        data[size++] = p.y.toFloat()
    }

    private fun ensure(n: Int) {
        if (size + n > data.size) data = data.copyOf(maxOf(data.size * 2, size + n))
    }
}

object Tessellator {
    private const val ARC_SEGMENTS = 10
    private const val CIRCLE_SEGMENTS = 20

    fun shape(out: Triangles, s: CopperShape) {
        when (s) {
            is CopperShape.Capsule -> capsule(out, s.a, s.b, s.radius)
            is CopperShape.Disc -> polygonFan(out, circle(s.c, s.radius, CIRCLE_SEGMENTS))
            is CopperShape.RoundRect -> polygonFan(out, roundRect(s.c, s.half, s.angleDeg, s.radius))
            is CopperShape.Area -> polygon(out, s.polygon.points)
        }
    }

    fun capsule(out: Triangles, a: Vec2, b: Vec2, r: Double) {
        val d = b - a
        val len = Math.hypot(d.x, d.y)
        if (len < 1e-9) {
            polygonFan(out, circle(a, r, CIRCLE_SEGMENTS))
            return
        }
        val ux = d.x / len
        val uy = d.y / len
        val start = Math.atan2(uy, ux) + Math.PI / 2
        val ring = ArrayList<Vec2>()
        for (k in 0..ARC_SEGMENTS) {
            val t = start + Math.PI * k / ARC_SEGMENTS
            ring += Vec2(a.x + r * cos(t), a.y + r * sin(t))
        }
        for (k in 0..ARC_SEGMENTS) {
            val t = start + Math.PI + Math.PI * k / ARC_SEGMENTS
            ring += Vec2(b.x + r * cos(t), b.y + r * sin(t))
        }
        polygonFan(out, ring)
    }

    fun circle(c: Vec2, r: Double, n: Int) = (0 until n).map { k ->
        val t = 2 * Math.PI * k / n
        Vec2(c.x + r * cos(t), c.y + r * sin(t))
    }

    fun ring(out: Triangles, c: Vec2, outer: Double, inner: Double) {
        val o = circle(c, outer, CIRCLE_SEGMENTS)
        val i = circle(c, inner, CIRCLE_SEGMENTS)
        for (k in o.indices) {
            val n = (k + 1) % o.size
            out.add(o[k], o[n], i[n])
            out.add(o[k], i[n], i[k])
        }
    }

    fun roundRect(c: Vec2, half: Vec2, angleDeg: Double, radius: Double): List<Vec2> {
        val r = radius.coerceIn(0.0, minOf(half.x, half.y))
        val local = ArrayList<Vec2>()
        val corners = listOf(Vec2(half.x - r, half.y - r) to 0.0, Vec2(-(half.x - r), half.y - r) to 90.0, Vec2(-(half.x - r), -(half.y - r)) to 180.0, Vec2(half.x - r, -(half.y - r)) to 270.0)
        for ((cc, start) in corners) {
            if (r < 1e-6) {
                local += cc
                continue
            }
            for (k in 0..4) {
                val t = Math.toRadians(start + 90.0 * k / 4)
                local += Vec2(cc.x + r * cos(t), cc.y + r * sin(t))
            }
        }
        val a = Math.toRadians(angleDeg)
        return local.map { p -> Vec2(c.x + p.x * cos(a) + p.y * sin(a), c.y - p.x * sin(a) + p.y * cos(a)) }
    }

    fun polygonFan(out: Triangles, ring: List<Vec2>) {
        val c = Vec2(ring.sumOf { it.x } / ring.size, ring.sumOf { it.y } / ring.size)
        for (k in ring.indices) out.add(c, ring[k], ring[(k + 1) % ring.size])
    }

    fun polygon(out: Triangles, points: List<Vec2>) {
        val pts = if (points.size > 1 && points.first() == points.last()) points.dropLast(1) else points
        if (pts.size < 3) return
        val edges = pts.indices.map { k -> pts[k] to pts[(k + 1) % pts.size] }.filter { (a, b) -> a.y != b.y }
        val ys = pts.map { it.y }.distinct().sorted()
        val sortedEdges = edges.sortedBy { (a, b) -> minOf(a.y, b.y) }
        var next = 0
        val active = ArrayList<Pair<Vec2, Vec2>>()
        for (s in 0 until ys.size - 1) {
            val y0 = ys[s]
            val y1 = ys[s + 1]
            while (next < sortedEdges.size && minOf(sortedEdges[next].first.y, sortedEdges[next].second.y) <= y0) active += sortedEdges[next++]
            active.removeAll { (a, b) -> maxOf(a.y, b.y) <= y0 }
            val mid = (y0 + y1) / 2
            val crossing = active.filter { (a, b) -> minOf(a.y, b.y) <= y0 && maxOf(a.y, b.y) >= y1 }.sortedBy { xAt(it, mid) }
            var k = 0
            while (k + 1 < crossing.size) {
                val l = crossing[k]
                val r = crossing[k + 1]
                val bl = Vec2(xAt(l, y0), y0)
                val br = Vec2(xAt(r, y0), y0)
                val tl = Vec2(xAt(l, y1), y1)
                val tr = Vec2(xAt(r, y1), y1)
                out.add(bl, br, tr)
                out.add(bl, tr, tl)
                k += 2
            }
        }
    }

    private fun xAt(e: Pair<Vec2, Vec2>, y: Double): Double {
        val (a, b) = e
        return a.x + (b.x - a.x) * (y - a.y) / (b.y - a.y)
    }
}
