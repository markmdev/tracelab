package com.tracelab.app.scene

import android.graphics.Bitmap
import com.pico.spatial.core.math.Vector3
import com.tracelab.app.scene.BoardScene.Companion.SILK_PX_PER_MM
import com.tracelab.app.scene.BoardScene.Companion.Z_HOLES
import com.tracelab.app.scene.BoardScene.Companion.Z_NEW
import com.tracelab.app.scene.BoardScene.Companion.Z_PADS
import com.tracelab.engine.board.Board
import com.tracelab.engine.board.PadType
import com.tracelab.engine.board.Track
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2

class LayerStats(val name: String, val copperUm: Int, val nets: Int, val routedMm: Double, val segments: Int, val vias: Int, val pours: Int, val dielectricBelow: String?)

class LayerGeometry(val name: String, val copper: MeshPrep?, val pads: MeshPrep?, val holes: MeshPrep?, val stats: LayerStats)

class TrackGeometry(val tracks: List<Track>, val layers: Map<String, List<Track>>, val copper: Map<String, MeshPrep?>, val fresh: Map<String, MeshPrep?>)

class BoardGeometry private constructor(
    val board: Board,
    val scale: Double,
    val layers: List<LayerGeometry>,
    val silk: Bitmap,
    val partPads: MeshPrep?,
    val partSilk: Bitmap,
    val partSilkFrame: Rect,
    val initialTracks: TrackGeometry,
) {
    fun recycleBitmaps() {
        silk.recycle()
        partSilk.recycle()
    }

    companion object {
        fun prepare(board: Board, editableRef: String, scale: Double): BoardGeometry {
            val frame = board.outlineBounds
            val editable = board.footprint(editableRef)
            val stats = layerStats(board)
            val layers = board.copperLayers.map { layer(board, it, frame, editableRef, scale, stats.getValue(it)) }
            val silk = Overlays.silkscreen(board.footprints.filter { it !== editable }, frame, SILK_PX_PER_MM)
            val pads = Triangles()
            editable.pads.forEach { Tessellator.shape(pads, it.copperShape(Vec2(0.0, 0.0), 0.0)) }
            val top = board.thickness
            val partPads = Look.prepare(pads) { x, y -> Vector3((x * scale).toFloat(), (-y * scale).toFloat(), ((top + Z_PADS) * scale).toFloat()) }
            val local = editable.pads.map { it.local } + editable.graphics.filter { it.layer == "F.SilkS" }.flatMap { it.points }
            val silkFrame = Rect.of(local).inflate(1.0)
            val partSilk = Overlays.silkscreen(listOf(editable), silkFrame, SILK_PX_PER_MM) { Vec2(0.0, 0.0) to 0.0 }
            return BoardGeometry(board, scale, layers, silk, partPads, partSilk, silkFrame, tracks(frame, scale, board.tracks, emptySet(), null))
        }

        fun tracks(frame: Rect, scale: Double, tracks: List<Track>, added: Set<String>, reuse: TrackGeometry?): TrackGeometry {
            fun key(t: Track) = "${t.start.x},${t.start.y}-${t.end.x},${t.end.y}"
            fun keyRev(t: Track) = "${t.end.x},${t.end.y}-${t.start.x},${t.start.y}"
            val byLayer = tracks.groupBy { it.layer }
            val copper = HashMap<String, MeshPrep?>()
            val fresh = HashMap<String, MeshPrep?>()
            val olds = HashMap<String, List<Track>>()
            for ((layer, list) in byLayer) {
                val fresher = list.filter { key(it) in added || keyRev(it) in added }
                val old = if (fresher.isEmpty()) list else list.filter { it !in fresher.toSet() }
                olds[layer] = old
                val reused = reuse?.takeIf { it.layers[layer] == old }?.copper?.get(layer)
                copper[layer] = reused ?: Triangles().let { t ->
                    old.forEach { Tessellator.capsule(t, it.start, it.end, it.width / 2) }
                    Look.prepare(t, mapper(frame, scale, 0.0))
                }
                if (fresher.isNotEmpty()) {
                    val t = Triangles()
                    fresher.forEach { Tessellator.capsule(t, it.start, it.end, it.width / 2) }
                    fresh[layer] = Look.prepare(t, mapper(frame, scale, Z_NEW))
                }
            }
            return TrackGeometry(tracks, olds, copper, fresh)
        }

        fun mapper(frame: Rect, scale: Double, zMm: Double): (Float, Float) -> Vector3 {
            val cx = frame.center.x
            val cy = frame.center.y
            return { x, y -> Vector3(((x - cx) * scale).toFloat(), (-(y - cy) * scale).toFloat(), (zMm * scale).toFloat()) }
        }

        fun layerStats(board: Board): Map<String, LayerStats> {
            val copper = board.stackup.filter { it.type == "copper" }.associate { it.name to it.thicknessMm }
            val dielectrics = board.stackup.filter { it.name.startsWith("dielectric") }
            return board.copperLayers.withIndex().associate { (i, layer) ->
                val tracks = board.tracks.filter { it.layer == layer }
                val zones = board.zones.filter { it.keepout == null && it.owner == null && it.onLayer(layer, board) && it.fills[layer].orEmpty().isNotEmpty() }
                val nets = (tracks.map { it.net } + zones.map { it.net }).filter { it != 0 }.toSet()
                val below = dielectrics.getOrNull(i)?.takeIf { i < board.copperLayers.size - 1 }?.let { d -> "%.2f mm %s".format(java.util.Locale.US, d.thicknessMm, d.type.ifBlank { "dielectric" }) }
                layer to LayerStats(
                    name = layer,
                    copperUm = Math.round((copper[layer] ?: Board.DEFAULT_COPPER_MM) * 1000).toInt(),
                    nets = nets.size,
                    routedMm = tracks.sumOf { it.start.dist(it.end) },
                    segments = tracks.size,
                    vias = board.vias.count { layer in it.spans(board) },
                    pours = zones.size,
                    dielectricBelow = below,
                )
            }
        }

        private fun layer(board: Board, layer: String, frame: Rect, editableRef: String, scale: Double, stats: LayerStats): LayerGeometry {
            val editable = board.footprint(editableRef)
            val copper = Triangles()
            val pads = Triangles()
            val holes = Triangles()
            val outer = layer == board.copperLayers.first() || layer == board.copperLayers.last()
            for (z in board.zones) {
                if (z.keepout != null) continue
                z.fills[layer]?.forEach { Tessellator.polygon(copper, it.points) }
            }
            for (fp in board.footprints) {
                if (fp === editable) continue
                for (pad in fp.pads) {
                    if (layer !in pad.copperLayers(board)) continue
                    val target = if (outer) pads else copper
                    if (!outer && pad.drill != null) {
                        Tessellator.ring(target, pad.center(), maxOf(pad.size.x, pad.size.y) / 2, pad.drill!! / 2)
                    } else {
                        Tessellator.shape(target, pad.copperShape())
                    }
                }
                fp.pads.filter { it.drill != null && it.type != PadType.SMD }.forEach { Tessellator.polygonFan(holes, Tessellator.circle(it.center(), it.drill!! / 2, 16)) }
            }
            for (via in board.vias) {
                if (layer !in via.spans(board)) continue
                Tessellator.ring(if (outer) pads else copper, via.at, via.size / 2, via.drill / 2)
                Tessellator.polygonFan(holes, Tessellator.circle(via.at, via.drill / 2, 12))
            }
            val sign = if (layer == board.copperLayers.last()) -1.0 else 1.0
            return LayerGeometry(
                name = layer,
                copper = Look.prepare(copper, mapper(frame, scale, 0.0)),
                pads = Look.prepare(pads, mapper(frame, scale, sign * Z_PADS)),
                holes = if (outer) Look.prepare(holes, mapper(frame, scale, sign * Z_HOLES)) else null,
                stats = stats,
            )
        }
    }
}
