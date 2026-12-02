package com.tracelab.engine.route

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.CopperItem
import com.tracelab.engine.board.CopperModel
import com.tracelab.engine.board.Pad
import com.tracelab.engine.board.ShapeDistance
import com.tracelab.engine.board.Track
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2

class Branch(
    val pad: Pad,
    val layer: String,
    val net: Int,
    val chain: List<List<Track>>,
    val vertices: List<Vec2>,
    val anchorKind: String,
    val mode: BranchMode = BranchMode.ROUTE,
) {
    val locked get() = mode == BranchMode.LOCKED

    val width: Double get() = chain.flatten().maxOf { it.width }
    val tracks: List<Track> get() = chain.flatten()

    fun removedUpTo(anchorIndex: Int): List<Track> = chain.take(anchorIndex + 1).flatten()

    fun keptLengthAfter(anchorIndex: Int): Double = chain.drop(anchorIndex + 1).sumOf { it.first().length }

    fun originalLength(): Double = chain.sumOf { it.first().length }
}

enum class BranchMode { ROUTE, REMOVE_ONLY, LOCKED }

object BranchFinder {
    private const val EPS = 1e-4

    fun branches(board: Board, model: CopperModel, pad: Pad): List<Branch> {
        if (pad.net == 0) return emptyList()
        val shape = pad.copperShape()
        val padLayers = pad.copperLayers(board)
        val touching = model.items.filterIsInstance<CopperItem.TrackItem>().map { it.track }.filter { t ->
            t.net == pad.net && t.layer in padLayers &&
                (ShapeDistance.pointTo(t.start, shape) <= EPS || ShapeDistance.pointTo(t.end, shape) <= EPS)
        }
        val groups = dedupe(touching)
        val claimed = HashSet<Track>(touching)
        return groups.map { walk(model, pad, it, claimed) }
    }

    private fun dedupe(tracks: List<Track>): List<List<Track>> {
        val out = ArrayList<MutableList<Track>>()
        for (t in tracks) {
            val g = out.firstOrNull { same(it.first(), t) }
            if (g != null) g += t else out += mutableListOf(t)
        }
        return out
    }

    private fun same(a: Track, b: Track) = a.layer == b.layer &&
        ((a.start.near(b.start, EPS) && a.end.near(b.end, EPS)) || (a.start.near(b.end, EPS) && a.end.near(b.start, EPS)))

    private fun walk(model: CopperModel, pad: Pad, first: List<Track>, claimed: MutableSet<Track>): Branch {
        val shape = pad.copperShape()
        val chain = ArrayList<List<Track>>()
        val vertices = ArrayList<Vec2>()
        var group = first
        var from = if (ShapeDistance.pointTo(group[0].start, shape) <= EPS) group[0].start else group[0].end
        while (true) {
            chain += group
            claimed += group
            val firstTrack = chain.size == 1
            val t = group[0]
            val far = if (t.start.near(from, EPS)) t.end else t.start
            vertices += far
            val box = Rect(far.x - EPS, far.y - EPS, far.x + EPS, far.y + EPS)
            val others = model.near(box).filter { o ->
                t.layer in o.layers && o !is CopperItem.FillItem &&
                    !(o is CopperItem.TrackItem && o.track in claimed) &&
                    ShapeDistance.pointTo(far, o.shape) <= EPS
            }
            if (firstTrack && ShapeDistance.pointTo(far, shape) <= EPS) {
                return Branch(pad, t.layer, t.net, chain, vertices, "stub inside ${pad.id}", BranchMode.REMOVE_ONLY)
            }
            if (others.any { it is CopperItem.PadItem && it.pad.footprint === pad.footprint }) {
                return Branch(pad, t.layer, t.net, chain, vertices, "returns to ${pad.footprint.ref}", BranchMode.LOCKED)
            }
            val onClaimed = model.near(box).any { o ->
                o is CopperItem.TrackItem && o.track in claimed && o.track !in group && t.layer == o.track.layer &&
                    ShapeDistance.pointTo(far, o.shape) <= EPS
            }
            val nonTrack = others.filter { it !is CopperItem.TrackItem }
            val tracks = others.filterIsInstance<CopperItem.TrackItem>().map { it.track }
            val endingHere = tracks.filter { it.start.near(far, EPS) || it.end.near(far, EPS) }
            val passing = tracks.filter { it !in endingHere }
            val nextGroups = dedupe(endingHere)
            if (nonTrack.isEmpty() && passing.isEmpty() && nextGroups.size == 1) {
                group = nextGroups[0]
                from = far
                continue
            }
            if (nonTrack.isEmpty() && passing.isEmpty() && nextGroups.isEmpty() && onClaimed) {
                return Branch(pad, t.layer, t.net, chain, vertices, "overlaps another ${pad.id} branch", BranchMode.REMOVE_ONLY)
            }
            val kind = when {
                nonTrack.isNotEmpty() -> nonTrack.first().label
                passing.isNotEmpty() -> "tee on track"
                nextGroups.isEmpty() -> "track end"
                else -> "junction of ${nextGroups.size} tracks"
            }
            return Branch(pad, t.layer, t.net, chain, vertices, kind)
        }
    }
}
