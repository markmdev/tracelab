package com.tracelab.app.scene

import android.graphics.Bitmap
import com.pico.spatial.core.math.Vector3
import com.tracelab.app.scene.BoardScene.Companion.BOARD_T
import com.tracelab.app.scene.BoardScene.Companion.S
import com.tracelab.app.scene.BoardScene.Companion.SILK_PX_PER_MM
import com.tracelab.app.scene.BoardScene.Companion.Z_HOLES
import com.tracelab.app.scene.BoardScene.Companion.Z_NEW
import com.tracelab.app.scene.BoardScene.Companion.Z_PADS
import com.tracelab.engine.board.Board
import com.tracelab.engine.board.PadType
import com.tracelab.engine.board.Track
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2
import com.tracelab.engine.scenario.HeroScenario

class LayerGeometry(val name: String, val copper: MeshPrep?, val pads: MeshPrep?, val holes: MeshPrep?, val label: String)

class TrackGeometry(val tracks: List<Track>, val top: MeshPrep?, val bottom: MeshPrep?, val fresh: MeshPrep?)

class BoardGeometry private constructor(
    val board: Board,
    val layers: List<LayerGeometry>,
    val silk: Bitmap,
    val c3Pads: MeshPrep?,
    val c3Silk: Bitmap,
    val initialTracks: TrackGeometry,
) {
    fun recycleBitmaps() {
        silk.recycle()
        c3Silk.recycle()
    }

    companion object {
        val C3_SILK_FRAME = Rect(-6.0, -5.0, 6.0, 5.0)

        fun prepare(board: Board): BoardGeometry {
            val frame = board.outlineBounds
            val editable = board.footprint(HeroScenario.EDITABLE_REF)
            val layers = board.copperLayers.filter { it in BoardScene.COPPER_ORDER }.map { layer(board, it, frame) }
            val silk = Overlays.silkscreen(board.footprints.filter { it !== editable }, frame, SILK_PX_PER_MM)
            val pads = Triangles()
            editable.pads.forEach { Tessellator.shape(pads, it.copperShape(Vec2(0.0, 0.0), 0.0)) }
            val c3Pads = Look.prepare(pads) { x, y -> Vector3(x * S.toFloat(), -y * S.toFloat(), ((BOARD_T + Z_PADS) * S).toFloat()) }
            val c3Silk = Overlays.silkscreen(listOf(editable), C3_SILK_FRAME, SILK_PX_PER_MM) { Vec2(0.0, 0.0) to 0.0 }
            return BoardGeometry(board, layers, silk, c3Pads, c3Silk, tracks(frame, board.tracks, emptySet()))
        }

        fun tracks(frame: Rect, tracks: List<Track>, added: Set<String>): TrackGeometry {
            fun key(t: Track) = "${t.start.x},${t.start.y}-${t.end.x},${t.end.y}"
            fun keyRev(t: Track) = "${t.end.x},${t.end.y}-${t.start.x},${t.start.y}"
            val top = Triangles()
            val bottom = Triangles()
            val fresh = Triangles()
            for (t in tracks) {
                val isNew = key(t) in added || keyRev(t) in added
                val target = when {
                    isNew && t.layer == "F.Cu" -> fresh
                    t.layer == "F.Cu" -> top
                    t.layer == "B.Cu" -> bottom
                    else -> continue
                }
                Tessellator.capsule(target, t.start, t.end, t.width / 2)
            }
            return TrackGeometry(tracks, Look.prepare(top, mapper(frame, 0.0)), Look.prepare(bottom, mapper(frame, 0.0)), Look.prepare(fresh, mapper(frame, Z_NEW)))
        }

        fun mapper(frame: Rect, zMm: Double): (Float, Float) -> Vector3 {
            val cx = frame.center.x
            val cy = frame.center.y
            return { x, y -> Vector3(((x - cx) * S).toFloat(), (-(y - cy) * S).toFloat(), (zMm * S).toFloat()) }
        }

        private fun layer(board: Board, layer: String, frame: Rect): LayerGeometry {
            val editable = board.footprint(HeroScenario.EDITABLE_REF)
            val copper = Triangles()
            val pads = Triangles()
            val holes = Triangles()
            val outer = layer == "F.Cu" || layer == "B.Cu"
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
            val sign = if (layer == "B.Cu") -1.0 else 1.0
            val count = board.tracks.count { it.layer == layer }
            val label = if (count > 0) "$layer · $count track segments" else "$layer · via and through-hole copper only"
            return LayerGeometry(
                name = layer,
                copper = Look.prepare(copper, mapper(frame, 0.0)),
                pads = Look.prepare(pads, mapper(frame, sign * Z_PADS)),
                holes = if (outer) Look.prepare(holes, mapper(frame, sign * Z_HOLES)) else null,
                label = label,
            )
        }
    }
}
