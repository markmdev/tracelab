package com.tracelab.engine.route

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.Connectivity
import com.tracelab.engine.board.CopperItem
import com.tracelab.engine.board.CopperModel
import com.tracelab.engine.board.CopperShape
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.board.ShapeDistance
import com.tracelab.engine.board.Zone
import com.tracelab.engine.geom.Polygon
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

class PourCuts(private val board: Board, private val rules: DesignRules) {
    private class Piece(val zone: Zone, val layer: String, val polygon: Polygon)
    private class Cutter(val item: CopperItem, val band: Double)
    private class Raster(val frame: Rect, val nx: Int, val ny: Int, val fill: BooleanArray) {
        fun center(i: Int, j: Int) = Vec2(frame.minX + (i + 0.5) * CELL, frame.minY + (j + 0.5) * CELL)
    }

    private val rasters = IdentityHashMap<Polygon, Raster>()

    fun splits(edited: CopperModel, newItems: List<CopperItem>): List<Violation> {
        val cut = ArrayList<Pair<Piece, List<Cutter>>>()
        for (z in board.zones) {
            if (z.keepout != null || z.net == 0) continue
            val zoneClearance = z.node.list("connect_pads")?.doubleValue("clearance") ?: 0.0
            val neck = (z.node.doubleValue("min_thickness") ?: 0.0) / 2
            for ((layer, polys) in z.fills) for (poly in polys) {
                val area = CopperShape.Area(poly)
                val cutters = newItems.filter { layer in it.layers && it.net != z.net }.mapNotNull { n ->
                    val band = max(zoneClearance, rules.clearance(z.netName, board.netName(n.net))) + neck
                    if (n.shape.bounds.inflate(band).intersects(poly.bounds) && ShapeDistance.between(n.shape, area) < band) Cutter(n, band) else null
                }
                if (cutters.isNotEmpty()) cut += Piece(z, layer, poly) to cutters
            }
        }
        val out = ArrayList<Violation>()
        val moved = newItems.filterIsInstance<CopperItem.PadItem>().mapTo(HashSet()) { it.pad }
        for ((net, pieces) in cut.groupBy { it.first.zone.net }) {
            val byKey = edited.items.filter { it.net == net }.associateBy { keyOf(it) }
            val fresh = edited.items.filter { it.net == net && (it is CopperItem.PadItem && it.pad in moved || it is CopperItem.TrackItem && it.track.uuid == NEW_TRACK) }
            val cutPolys = Collections.newSetFromMap(IdentityHashMap<Polygon, Boolean>()).apply { pieces.forEach { add(it.first.polygon) } }
            fun touching(piece: Piece): List<CopperItem> {
                val area = CopperShape.Area(piece.polygon)
                val kept = baselineTouch(piece).filter { it !in moved }.mapNotNull { byKey[it] }
                val added = fresh.filter { piece.layer in it.layers && it.shape.bounds.intersects(piece.polygon.bounds) && ShapeDistance.between(it.shape, area) <= TOUCH_EPS }
                return kept + added
            }
            val keptLinks = pieces(net).filter { it.polygon !in cutPolys }.map { touching(it) }
            val before = Connectivity.analyze(edited, setOf(net), links = keptLinks + pieces.map { touching(it.first) }).partitions[net]?.size ?: 0
            val after = Connectivity.analyze(edited, setOf(net), links = keptLinks + pieces.flatMap { (piece, cutters) -> components(piece, cutters, edited) }).partitions[net]?.size ?: 0
            if (after > before) {
                val (piece, cutters) = pieces.first()
                out += Violation(Violation.POUR_SPLIT, "${piece.zone.netName} pour on ${piece.layer}", cutters.joinToString { it.item.label }, before.toDouble(), after.toDouble(), piece.polygon.bounds.center)
            }
        }
        return out
    }

    private val piecesByNet = HashMap<Int, List<Piece>>()
    private val touchByPiece = IdentityHashMap<Polygon, List<Any>>()
    private val baseline by lazy { CopperModel.of(board, includeFills = false) }

    private fun pieces(net: Int) = piecesByNet.getOrPut(net) {
        board.zones.filter { it.keepout == null && it.net == net }.flatMap { z -> z.fills.flatMap { (layer, polys) -> polys.map { Piece(z, layer, it) } } }
    }

    private fun baselineTouch(piece: Piece): List<Any> = touchByPiece.getOrPut(piece.polygon) {
        val area = CopperShape.Area(piece.polygon)
        baseline.near(piece.polygon.bounds).filter {
            it.net == piece.zone.net && piece.layer in it.layers && ShapeDistance.between(it.shape, area) <= TOUCH_EPS
        }.map { keyOf(it) }
    }

    private fun keyOf(item: CopperItem): Any = when (item) {
        is CopperItem.PadItem -> item.pad
        is CopperItem.TrackItem -> item.track
        is CopperItem.ViaItem -> item.via
        is CopperItem.FillItem -> item.polygon
    }

    private fun components(piece: Piece, cutters: List<Cutter>, edited: CopperModel): List<List<CopperItem>> {
        val r = rasters.getOrPut(piece.polygon) { rasterize(piece.polygon) }
        val open = r.fill.copyOf()
        for (c in cutters) forCells(r, c.item.shape.bounds.inflate(c.band)) { i, j ->
            if (ShapeDistance.pointTo(r.center(i, j), c.item.shape) < c.band) open[i + j * r.nx] = false
        }
        val label = IntArray(open.size) { -1 }
        var count = 0
        val stack = ArrayDeque<Int>()
        for (start in open.indices) {
            if (!open[start] || label[start] >= 0) continue
            label[start] = count
            stack.addLast(start)
            while (stack.isNotEmpty()) {
                val k = stack.removeLast()
                val i = k % r.nx
                val j = k / r.nx
                for ((di, dj) in STEPS) {
                    val a = i + di
                    val b = j + dj
                    if (a !in 0 until r.nx || b !in 0 until r.ny) continue
                    val n = a + b * r.nx
                    if (open[n] && label[n] < 0) {
                        label[n] = count
                        stack.addLast(n)
                    }
                }
            }
            count++
        }
        val groups = Array(count) { ArrayList<CopperItem>() }
        for (item in edited.near(r.frame)) {
            if (item.net != piece.zone.net || piece.layer !in item.layers) continue
            val hit = HashSet<Int>()
            forCells(r, item.shape.bounds.inflate(CELL)) { i, j ->
                val k = i + j * r.nx
                if (label[k] >= 0 && ShapeDistance.pointTo(r.center(i, j), item.shape) <= TOUCH) hit += label[k]
            }
            hit.forEach { groups[it] += item }
        }
        return groups.filter { it.size > 1 }
    }

    private fun rasterize(poly: Polygon): Raster {
        val b = poly.bounds
        val nx = ceil(b.width / CELL).toInt().coerceAtLeast(1)
        val ny = ceil(b.height / CELL).toInt().coerceAtLeast(1)
        val fill = BooleanArray(nx * ny)
        val pts = poly.points
        for (j in 0 until ny) {
            val y = b.minY + (j + 0.5) * CELL
            val xs = ArrayList<Double>()
            for (k in pts.indices) {
                val p = pts[k]
                val q = pts[(k + 1) % pts.size]
                if ((p.y > y) != (q.y > y)) xs += p.x + (y - p.y) * (q.x - p.x) / (q.y - p.y)
            }
            xs.sort()
            for (s in 0 until xs.size - 1 step 2) {
                val from = ceil((xs[s] - b.minX) / CELL - 0.5).toInt().coerceAtLeast(0)
                val to = floor((xs[s + 1] - b.minX) / CELL - 0.5).toInt().coerceAtMost(nx - 1)
                for (i in from..to) fill[i + j * nx] = true
            }
        }
        return Raster(b, nx, ny, fill)
    }

    private inline fun forCells(r: Raster, box: Rect, f: (Int, Int) -> Unit) {
        val i0 = floor((box.minX - r.frame.minX) / CELL).toInt().coerceAtLeast(0)
        val i1 = floor((box.maxX - r.frame.minX) / CELL).toInt().coerceAtMost(r.nx - 1)
        val j0 = floor((box.minY - r.frame.minY) / CELL).toInt().coerceAtLeast(0)
        val j1 = floor((box.maxY - r.frame.minY) / CELL).toInt().coerceAtMost(r.ny - 1)
        for (j in j0..j1) for (i in i0..i1) f(i, j)
    }

    companion object {
        const val CELL = 0.025
        private const val TOUCH = CELL
        private const val TOUCH_EPS = 1e-4
        const val NEW_TRACK = "new"
        private val STEPS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
    }
}
