package com.tracelab.engine.rules

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.CopperItem
import com.tracelab.engine.board.CopperModel
import com.tracelab.engine.board.CopperShape
import com.tracelab.engine.board.Pad
import com.tracelab.engine.board.ShapeDistance
import com.tracelab.engine.board.Track
import com.tracelab.engine.geom.Polygon
import com.tracelab.engine.geom.Vec2
import com.tracelab.engine.mech.Footprint2D
import com.tracelab.engine.mech.Solid
import java.util.PriorityQueue

data class AntennaReport(
    val module: String,
    val keepout: Polygon,
    val copperIntrusions: List<String>,
    val courtyardIntrusions: List<String>,
    val lidMetalOverKeepout: List<String>,
) {
    val clear get() = copperIntrusions.isEmpty() && courtyardIntrusions.isEmpty() && lidMetalOverKeepout.isEmpty()
}

object AntennaKeepout {
    fun check(board: Board, model: CopperModel, courtyards: Map<String, Polygon?>, lid: List<Solid>, moduleRef: String = "U1"): AntennaReport {
        val module = board.footprint(moduleRef)
        val zone = module.zones.first { it.keepout != null }
        val poly = zone.outline
        val area = CopperShape.Area(poly)
        val copper = model.near(poly.bounds).filter { item ->
            item.layers.any { zone.onLayer(it, board) } &&
                !(item is CopperItem.PadItem && item.pad.footprint === module) &&
                ShapeDistance.between(item.shape, area) <= 0.0
        }.map { it.label }.distinct()
        val crt = courtyards.filter { (ref, c) -> ref != moduleRef && c != null && c.overlaps(poly) }.keys.toList()
        val lidOver = lid.filter { s ->
            val p = when (val plan = s.plan) {
                is Footprint2D.Box -> Polygon(plan.corners())
                is Footprint2D.Circle -> Polygon.circle(plan.center, plan.radius)
            }
            p.overlaps(poly) && overlapArea(p, poly) > 1e-6
        }.map { it.id }
        return AntennaReport(module.value, poly, copper, crt, lidOver)
    }

    private fun overlapArea(a: Polygon, b: Polygon): Double {
        val r = a.bounds
        val s = b.bounds
        val w = minOf(r.maxX, s.maxX) - maxOf(r.minX, s.minX)
        val h = minOf(r.maxY, s.maxY) - maxOf(r.minY, s.minY)
        return if (w > 0 && h > 0) w * h else 0.0
    }
}

data class PathSpec(val id: String, val label: String, val from: String, val to: String, val net: String)

data class PathMeasure(val spec: PathSpec, val lengthMm: Double?)

object RoutedPaths {
    val HOT_LOOP = listOf(
        PathSpec("HL-VIN", "Input cap C16 to MP1584 VIN", "C16.1", "U6.7", "/VIN"),
        PathSpec("HL-SW", "MP1584 SW to diode D5", "U6.1", "D5.2", "Net-(D5-A)"),
        PathSpec("HL-SW-L", "MP1584 SW to inductor L1", "U6.1", "L1.2", "Net-(D5-A)"),
    )
    val OUTPUT = PathSpec("OUT-5V", "Inductor L1 to bulk cap C3", "L1.1", "C3.1", "+5V")
    val RETURN = PathSpec("RET-GND", "Input cap C16 return to D5 (track-only)", "C16.2", "D5.1", "GND")

    fun measure(board: Board, tracks: List<Track>, pads: Map<String, Pair<Pad, CopperShape>>, spec: PathSpec): PathMeasure {
        val net = board.netCode(spec.net)
        val a = pads[spec.from] ?: return PathMeasure(spec, null)
        val b = pads[spec.to] ?: return PathMeasure(spec, null)
        val ts = tracks.filter { it.net == net }
        val nodes = ArrayList<Vec2>()
        fun node(p: Vec2): Int {
            val i = nodes.indexOfFirst { it.near(p, 1e-4) }
            if (i >= 0) return i
            nodes += p
            return nodes.size - 1
        }
        val edges = HashMap<Int, MutableList<Pair<Int, Double>>>()
        fun link(i: Int, j: Int, w: Double) {
            edges.getOrPut(i) { ArrayList() } += j to w
            edges.getOrPut(j) { ArrayList() } += i to w
        }
        val src = node(a.second.bounds.center)
        val dst = node(b.second.bounds.center)
        for (t in ts) {
            val i = node(t.start)
            val j = node(t.end)
            link(i, j, t.length)
        }
        for ((idx, p) in nodes.withIndex().toList()) {
            if (idx == src || idx == dst) continue
            if (ShapeDistance.pointTo(p, a.second) <= 1e-4) link(src, idx, 0.0)
            if (ShapeDistance.pointTo(p, b.second) <= 1e-4) link(dst, idx, 0.0)
            for (t in ts) {
                if (t.start.near(p, 1e-4) || t.end.near(p, 1e-4)) continue
                if (ShapeDistance.pointTo(p, t.shape) <= 1e-4) {
                    link(idx, node(t.start), p.dist(t.start))
                    link(idx, node(t.end), p.dist(t.end))
                }
            }
        }
        val dist = DoubleArray(nodes.size) { Double.MAX_VALUE }
        dist[src] = 0.0
        val pq = PriorityQueue<Pair<Int, Double>>(compareBy { it.second })
        pq += src to 0.0
        while (pq.isNotEmpty()) {
            val (u, d) = pq.poll()
            if (d > dist[u]) continue
            if (u == dst) return PathMeasure(spec, d)
            for ((v, w) in edges[u].orEmpty()) if (d + w < dist[v]) {
                dist[v] = d + w
                pq += v to dist[v]
            }
        }
        return PathMeasure(spec, null)
    }

    fun padIndex(board: Board, override: Pair<String, Pair<Vec2, Double>>? = null): Map<String, Pair<Pad, CopperShape>> =
        board.footprints.flatMap { fp ->
            val pose = override?.takeIf { it.first == fp.ref }?.second
            fp.pads.map { p -> p.id to (p to if (pose == null) p.copperShape() else p.copperShape(pose.first, pose.second)) }
        }.toMap()
}
