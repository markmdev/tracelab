package com.tracelab.engine.board

import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2
import kotlin.math.floor

sealed class CopperItem {
    abstract val net: Int
    abstract val layers: List<String>
    abstract val shape: CopperShape
    abstract val label: String

    class PadItem(val pad: Pad, override val layers: List<String>, override val shape: CopperShape) : CopperItem() {
        override val net get() = pad.net
        override val label get() = pad.id
    }

    class TrackItem(val track: Track) : CopperItem() {
        override val net get() = track.net
        override val layers get() = listOf(track.layer)
        override val shape get() = track.shape
        override val label get() = "track ${track.uuid.take(8)}"
    }

    class ViaItem(val via: Via, override val layers: List<String>) : CopperItem() {
        override val net get() = via.net
        override val shape get() = CopperShape.Disc(via.at, via.size / 2)
        override val label get() = "via ${via.uuid.take(8)}"
    }

    class FillItem(val zone: Zone, val layer: String, val polygon: com.tracelab.engine.geom.Polygon) : CopperItem() {
        override val net get() = zone.net
        override val layers get() = listOf(layer)
        override val shape get() = CopperShape.Area(polygon)
        override val label get() = "${zone.netName} fill on $layer"
    }
}

class SpatialGrid<T>(private val cell: Double) {
    private val cells = HashMap<Long, MutableList<T>>()

    private fun key(i: Int, j: Int) = (i.toLong() shl 32) or (j.toLong() and 0xffffffffL)

    fun add(item: T, r: Rect) {
        for (i in floor(r.minX / cell).toInt()..floor(r.maxX / cell).toInt()) {
            for (j in floor(r.minY / cell).toInt()..floor(r.maxY / cell).toInt()) cells.getOrPut(key(i, j)) { ArrayList() } += item
        }
    }

    fun query(r: Rect): Set<T> {
        val out = LinkedHashSet<T>()
        for (i in floor(r.minX / cell).toInt()..floor(r.maxX / cell).toInt()) {
            for (j in floor(r.minY / cell).toInt()..floor(r.maxY / cell).toInt()) cells[key(i, j)]?.let { out.addAll(it) }
        }
        return out
    }
}

class CopperModel(val board: Board, val items: List<CopperItem>) {
    private val grid = SpatialGrid<CopperItem>(2.0).also { g -> items.forEach { g.add(it, it.shape.bounds) } }

    fun near(r: Rect): Set<CopperItem> = grid.query(r)

    companion object {
        fun of(
            board: Board,
            tracks: List<Track> = board.tracks,
            padOverride: Map<Footprint, Pair<Vec2, Double>> = emptyMap(),
            includeFills: Boolean = true,
            fillFilter: (Zone, String) -> Boolean = { _, _ -> true },
        ): CopperModel {
            val items = ArrayList<CopperItem>()
            for (fp in board.footprints) {
                val pose = padOverride[fp]
                for (pad in fp.pads) {
                    val layers = pad.copperLayers(board)
                    if (layers.isEmpty()) continue
                    items += CopperItem.PadItem(pad, layers, if (pose == null) pad.copperShape() else pad.copperShape(pose.first, pose.second))
                }
            }
            tracks.forEach { items += CopperItem.TrackItem(it) }
            board.vias.forEach { items += CopperItem.ViaItem(it, it.spans(board)) }
            if (includeFills) {
                for (z in board.zones) {
                    if (z.keepout != null) continue
                    for ((layer, polys) in z.fills) if (fillFilter(z, layer)) polys.forEach { items += CopperItem.FillItem(z, layer, it) }
                }
            }
            return CopperModel(board, items)
        }
    }
}

data class ConnectivityReport(
    val partitions: Map<Int, List<Set<String>>>,
    val danglingTrackEnds: List<Pair<Track, Vec2>>,
    val shorts: List<Pair<String, String>>,
) {
    fun padsSplit(net: Int) = (partitions[net]?.size ?: 0) > 1
}

object Connectivity {
    private const val EPS = 1e-4

    fun analyze(model: CopperModel, nets: Set<Int>? = null, findShorts: Boolean = false, links: List<List<CopperItem>> = emptyList()): ConnectivityReport {
        val items = model.items
        val index = items.withIndex().associate { (i, it) -> it to i }
        val parent = IntArray(items.size) { it }
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            var c = x
            while (parent[c] != r) {
                val n = parent[c]
                parent[c] = r
                c = n
            }
            return r
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[ra] = rb
        }
        val dangling = ArrayList<Pair<Track, Vec2>>()
        val shorts = ArrayList<Pair<String, String>>()
        for ((i, item) in items.withIndex()) {
            if (nets != null && item.net !in nets) continue
            val others = model.near(item.shape.bounds.inflate(EPS))
            if (item is CopperItem.TrackItem) {
                for (end in listOf(item.track.start, item.track.end)) {
                    var touched = false
                    for (o in model.near(Rect(end.x - EPS, end.y - EPS, end.x + EPS, end.y + EPS))) {
                        if (o === item || item.track.layer !in o.layers) continue
                        if (ShapeDistance.pointTo(end, o.shape) <= EPS) {
                            touched = true
                            if (o.net == item.net) union(i, index.getValue(o))
                        }
                    }
                    if (!touched) dangling += item.track to end
                }
                for (o in others) {
                    if (o === item || o is CopperItem.TrackItem || item.track.layer !in o.layers) continue
                    if (o.net == item.net && ShapeDistance.between(item.shape, o.shape) <= EPS) union(i, index.getValue(o))
                }
                continue
            }
            for (o in others) {
                if (o === item || o is CopperItem.TrackItem) continue
                if (o.layers.none { it in item.layers }) continue
                if (item is CopperItem.FillItem && o is CopperItem.FillItem) continue
                if (ShapeDistance.between(item.shape, o.shape) > EPS) continue
                if (o.net == item.net) union(i, index.getValue(o)) else if (findShorts) shorts += item.label to o.label
            }
        }
        for (group in links) group.zipWithNext { a, b -> union(index.getValue(a), index.getValue(b)) }
        val partitions = HashMap<Int, MutableMap<Int, MutableSet<String>>>()
        for ((i, item) in items.withIndex()) {
            if (item !is CopperItem.PadItem || item.net == 0) continue
            if (nets != null && item.net !in nets) continue
            partitions.getOrPut(item.net) { HashMap() }.getOrPut(find(i)) { sortedSetOf() } += item.pad.id
        }
        return ConnectivityReport(
            partitions.mapValues { (_, groups) -> groups.values.sortedBy { it.first() } },
            dangling,
            shorts,
        )
    }
}
