package com.tracelab.engine.route

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.Connectivity
import com.tracelab.engine.board.CopperItem
import com.tracelab.engine.board.CopperModel
import com.tracelab.engine.board.CopperShape
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.board.Pad
import com.tracelab.engine.board.ShapeDistance
import com.tracelab.engine.board.Zone
import com.tracelab.engine.geom.Polygon
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2
import java.util.IdentityHashMap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

enum class Landing { JOINED, NEEDS_REFILL, DETACHED }

data class ZoneLanding(val padId: String, val netName: String, val landing: Landing) {
    fun describe() = when (landing) {
        Landing.JOINED -> "$padId ($netName) lands on the saved $netName fill and keeps every pad it reached through it"
        Landing.NEEDS_REFILL -> "$padId ($netName) lands where the saved $netName fill was cleared for the old layout; only a KiCad zone refill and DRC can confirm it rejoins"
        Landing.DETACHED -> "$padId ($netName) lands off the saved $netName fill it was connected through (keep-out, clearance void or another island)"
    }
}

class FillCheck(val violations: List<Violation>, val landings: List<ZoneLanding>)

class PourCuts(private val board: Board, private val rules: DesignRules) {
    private class Piece(val zone: Zone, val layer: String, val polygon: Polygon) {
        val clearance = zone.node.list("connect_pads")?.doubleValue("clearance") ?: 0.0
        val neck = (zone.node.doubleValue("min_thickness") ?: 0.0) / 2
        val thermalGap = zone.node.list("fill")?.doubleValue("thermal_gap") ?: 0.0
    }
    private class Cutter(val item: CopperItem, val band: Double)
    private class Raster(val frame: Rect, val nx: Int, val ny: Int, val fill: BooleanArray) {
        fun center(i: Int, j: Int) = Vec2(frame.minX + (i + 0.5) * CELL, frame.minY + (j + 0.5) * CELL)
    }

    private val rasters = IdentityHashMap<Polygon, Raster>()
    private val allPieces by lazy {
        board.zones.filter { it.keepout == null && it.net != 0 }.flatMap { z -> z.fills.flatMap { (layer, polys) -> polys.map { Piece(z, layer, it) } } }
    }
    private val piecesByNet by lazy { allPieces.groupBy { it.zone.net } }
    private val touchByPiece = IdentityHashMap<Polygon, List<CopperItem>>()
    private val beforeByNet = HashMap<Int, List<Set<String>>>()
    private val baseline by lazy { CopperModel.of(board, includeFills = false) }

    fun reachesOwnFill(pad: Pad): Boolean {
        val item = baseline.items.firstOrNull { it is CopperItem.PadItem && it.pad === pad } ?: return false
        return pieces(pad.net).any { p -> touchByPiece[p.polygon]?.contains(item) ?: touches(p, CopperShape.Area(p.polygon), item) }
    }

    fun check(edited: CopperModel, newItems: List<CopperItem>, zoneOnly: List<Pad>, vacated: List<CopperItem>): FillCheck {
        val cutters = IdentityHashMap<Polygon, List<Cutter>>()
        for (piece in allPieces) {
            val area = CopperShape.Area(piece.polygon)
            val hits = newItems.filter { piece.layer in it.layers && it.net != piece.zone.net }.mapNotNull { n ->
                val band = max(piece.clearance, rules.clearance(piece.zone.netName, board.netName(n.net)))
                if (n.shape.bounds.inflate(band).intersects(piece.polygon.bounds) && ShapeDistance.between(n.shape, area) < band) Cutter(n, band) else null
            }
            if (hits.isNotEmpty()) cutters[piece.polygon] = hits
        }
        val moved = newItems.filterIsInstance<CopperItem.PadItem>().mapTo(HashSet()) { it.pad }
        val nets = (allPieces.filter { it.polygon in cutters }.map { it.zone.net } + zoneOnly.map { it.net }).toSortedSet()
        val violations = ArrayList<Violation>()
        val landings = ArrayList<ZoneLanding>()
        for (net in nets) {
            val byKey = edited.items.filter { it.net == net }.associateBy { keyOf(it) }
            val fresh = edited.items.filter { it.net == net && (it is CopperItem.PadItem && it.pad in moved || it is CopperItem.TrackItem && it.track.uuid == NEW_TRACK) }
            val links = pieces(net).flatMap { piece ->
                cutters[piece.polygon]?.let { components(piece, it, edited) } ?: listOf(touching(piece, byKey, fresh, moved))
            }
            val after = Connectivity.analyze(edited, setOf(net), links = links).partitions[net].orEmpty()
            val before = before(net)
            val groupOf = HashMap<String, Int>().apply { after.forEachIndexed { k, g -> g.forEach { put(it, k) } } }
            val landingPads = zoneOnly.filter { it.net == net }
            val skip = landingPads.map { it.id }.toSet()
            for (pad in landingPads) {
                val reached = before.first { pad.id in it } - skip
                val kept = reached.all { groupOf[it] == groupOf[pad.id] }
                landings += ZoneLanding(pad.id, board.netName(net), if (kept) Landing.JOINED else unconfirmed(pad, newItems, vacated))
            }
            val kept = before.map { it - skip }.filter { it.isNotEmpty() }
            if (kept.any { g -> g.mapTo(HashSet()) { groupOf[it] }.size > 1 }) {
                val cut = pieces(net).firstOrNull { it.polygon in cutters }
                violations += Violation(
                    Violation.POUR_SPLIT,
                    if (cut == null) "${board.netName(net)} pour" else "${cut.zone.netName} pour on ${cut.layer}",
                    cut?.let { c -> cutters.getValue(c.polygon).joinToString { it.item.label } } ?: "rerouted copper",
                    kept.size.toDouble(),
                    after.map { it - skip }.count { it.isNotEmpty() }.toDouble(),
                    cut?.polygon?.bounds?.center ?: Vec2(0.0, 0.0),
                )
            }
        }
        return FillCheck(violations, landings)
    }

    private fun unconfirmed(pad: Pad, newItems: List<CopperItem>, vacated: List<CopperItem>): Landing {
        val shape = newItems.filterIsInstance<CopperItem.PadItem>().first { it.pad === pad }.shape
        val box = shape.bounds
        val corners = listOf(Vec2(box.minX, box.minY), Vec2(box.maxX, box.minY), Vec2(box.maxX, box.maxY), Vec2(box.minX, box.maxY))
        val refillable = pieces(pad.net).any { piece ->
            piece.layer in pad.copperLayers(board) &&
                corners.all { piece.zone.outline.contains(it) } &&
                board.zones.none { z -> z.keepout?.copperPour == true && z.onLayer(piece.layer, board) && ShapeDistance.between(shape, CopperShape.Area(z.outline)) <= 0.0 } &&
                vacated.any { v -> piece.layer in v.layers && clearedAround(piece, v, pad.net)?.let { ShapeDistance.between(shape, v.shape) < it } == true }
        }
        return if (refillable) Landing.NEEDS_REFILL else Landing.DETACHED
    }

    private fun clearedAround(piece: Piece, item: CopperItem, net: Int): Double? = when {
        item.net != net -> max(piece.clearance, rules.clearance(piece.zone.netName, board.netName(item.net))) + piece.neck
        item is CopperItem.PadItem -> piece.thermalGap
        else -> null
    }

    private fun pieces(net: Int) = piecesByNet[net].orEmpty()

    private fun before(net: Int) = beforeByNet.getOrPut(net) {
        Connectivity.analyze(baseline, setOf(net), links = pieces(net).map { baselineTouch(it) }).partitions[net].orEmpty()
    }

    private fun touching(piece: Piece, byKey: Map<Any, CopperItem>, fresh: List<CopperItem>, moved: Set<Pad>): List<CopperItem> {
        val area = CopperShape.Area(piece.polygon)
        val kept = baselineTouch(piece).map { keyOf(it) }.filter { it !in moved }.mapNotNull { byKey[it] }
        val added = fresh.filter { piece.layer in it.layers && it.shape.bounds.intersects(piece.polygon.bounds) && ShapeDistance.between(it.shape, area) <= TOUCH_EPS }
        return kept + added
    }

    private fun baselineTouch(piece: Piece): List<CopperItem> = touchByPiece.getOrPut(piece.polygon) {
        val area = CopperShape.Area(piece.polygon)
        baseline.near(piece.polygon.bounds).filter { touches(piece, area, it) }
    }

    private fun touches(piece: Piece, area: CopperShape.Area, item: CopperItem) =
        item.net == piece.zone.net && piece.layer in item.layers && ShapeDistance.between(item.shape, area) <= TOUCH_EPS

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
        dropSlivers(r, open, cutters, piece.neck - CELL)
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

    private fun dropSlivers(r: Raster, open: BooleanArray, cutters: List<Cutter>, radius: Double) {
        if (radius <= 0) return
        val reach = ceil(radius / CELL).toInt()
        val disc = (-reach..reach).flatMap { dj -> (-reach..reach).map { di -> di to dj } }.filter { (di, dj) -> (di * di + dj * dj) * CELL * CELL <= radius * radius }
        val core = ByteArray(open.size)
        fun isCore(i: Int, j: Int): Boolean {
            if (i !in 0 until r.nx || j !in 0 until r.ny) return false
            val k = i + j * r.nx
            if (core[k] == UNKNOWN) core[k] = if (disc.all { (di, dj) -> val a = i + di; val b = j + dj; a in 0 until r.nx && b in 0 until r.ny && open[a + b * r.nx] }) CORE else THIN
            return core[k] == CORE
        }
        val shut = ArrayList<Int>()
        for (c in cutters) forCells(r, c.item.shape.bounds.inflate(c.band + 2 * radius + CELL)) { i, j ->
            if (open[i + j * r.nx] && disc.none { (di, dj) -> isCore(i + di, j + dj) }) shut += i + j * r.nx
        }
        shut.forEach { open[it] = false }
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
        private const val UNKNOWN: Byte = 0
        private const val CORE: Byte = 1
        private const val THIN: Byte = 2
    }
}
