package com.tracelab.app.scene

import com.tracelab.engine.board.Board
import com.tracelab.engine.mech.Enclosure
import kotlin.math.cos
import kotlin.math.sin

data class P3(val x: Double, val y: Double, val z: Double)

data class StageTransform(val scale: Double, val dx: Double, val dy: Double, val dz: Double) {
    fun apply(p: P3) = P3(p.x * scale + dx, p.y * scale + dy, p.z * scale + dz)

    fun lerp(to: StageTransform, t: Double) = StageTransform(
        scale + (to.scale - scale) * t,
        dx + (to.dx - dx) * t,
        dy + (to.dy - dy) * t,
        dz + (to.dz - dz) * t,
    )

    companion object {
        val IDENTITY = StageTransform(1.0, 0.0, 0.0, 0.0)
    }
}

data class ScreenBox(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    val width get() = maxX - minX
    val height get() = maxY - minY
    fun contains(b: ScreenBox) = b.minX >= minX - EPS && b.maxX <= maxX + EPS && b.minY >= minY - EPS && b.maxY <= maxY + EPS

    companion object {
        private const val EPS = 0.5
        fun of(points: List<Pair<Double, Double>>) = ScreenBox(points.minOf { it.first }, points.minOf { it.second }, points.maxOf { it.first }, points.maxOf { it.second })
    }
}

object ReferenceView {
    const val FOCAL_PX = 1035.0
    const val CENTRE_X = 960.0
    const val CENTRE_Y = 540.0
    const val EYE_RIGHT_OF_ROOT_M = 0.032
    const val EYE_ABOVE_ROOT_M = 0.04
    const val EYE_BEHIND_ROOT_M = 1.0
    val STAGE = ScreenBox(540.0, 334.0, 1306.0, 824.0)

    fun project(p: P3): Pair<Double, Double> {
        val depth = EYE_BEHIND_ROOT_M - p.z
        return CENTRE_X + FOCAL_PX * (p.x - EYE_RIGHT_OF_ROOT_M) / depth to CENTRE_Y - FOCAL_PX * (p.y - EYE_ABOVE_ROOT_M) / depth
    }

    fun box(points: List<P3>, t: StageTransform = StageTransform.IDENTITY) = ScreenBox.of(points.map { project(t.apply(it)) })
}

object StageFit {
    private const val MIN_SCALE = 0.2
    private const val SEARCH_STEPS = 32
    private const val PLACE_STEPS = 8

    fun tilt(p: P3, degrees: Double = BoardScene.TILT_DEGREES.toDouble()): P3 {
        val a = Math.toRadians(degrees)
        return P3(p.x, p.y * cos(a) - p.z * sin(a), p.y * sin(a) + p.z * cos(a))
    }

    fun fit(points: List<P3>, stage: ScreenBox = ReferenceView.STAGE): StageTransform {
        if (stage.contains(ReferenceView.box(points))) return StageTransform.IDENTITY
        var lo = MIN_SCALE
        var hi = 1.0
        repeat(SEARCH_STEPS) {
            val k = (lo + hi) / 2
            if (place(points, k, stage) != null) lo = k else hi = k
        }
        return place(points, lo, stage) ?: StageTransform(lo, 0.0, 0.0, 0.0)
    }

    private fun place(points: List<P3>, k: Double, stage: ScreenBox): StageTransform? {
        var t = StageTransform(k, 0.0, 0.0, 0.0)
        repeat(PLACE_STEPS) {
            val b = ReferenceView.box(points, t)
            if (b.width > stage.width || b.height > stage.height) return null
            val sx = when {
                b.minX < stage.minX -> stage.minX - b.minX
                b.maxX > stage.maxX -> stage.maxX - b.maxX
                else -> 0.0
            }
            val sy = when {
                b.minY < stage.minY -> stage.minY - b.minY
                b.maxY > stage.maxY -> stage.maxY - b.maxY
                else -> 0.0
            }
            if (sx == 0.0 && sy == 0.0) return t
            val depth = ReferenceView.EYE_BEHIND_ROOT_M - points.map { t.apply(it).z }.average()
            t = t.copy(dx = t.dx + sx * depth / ReferenceView.FOCAL_PX, dy = t.dy - sy * depth / ReferenceView.FOCAL_PX)
        }
        return t.takeIf { stage.contains(ReferenceView.box(points, it)) }
    }
}

object StageGeometry {
    fun corners(board: Board, enclosure: Enclosure, scale: Double, explode: Float): List<P3> {
        val frame = board.outlineBounds
        val cx = frame.center.x
        val cy = frame.center.y
        val layers = board.copperLayers.size
        val lift = explode * BoardScene.EXPLODE_GAP_M / scale * (layers - 1)
        val lidLift = lift * BoardScene.LID_LIFT
        var minX = frame.minX
        var maxX = frame.maxX
        var minY = frame.minY
        var maxY = frame.maxY
        var top = board.thickness + lift
        for (solid in enclosure.lid) {
            val b = solid.plan.bounds
            minX = minOf(minX, b.minX)
            maxX = maxOf(maxX, b.maxX)
            minY = minOf(minY, b.minY)
            maxY = maxOf(maxY, b.maxY)
            top = maxOf(top, solid.zMax + lidLift)
        }
        val bottom = -BoardScene.Z_MASK
        val out = ArrayList<P3>(8)
        for (x in listOf(minX, maxX)) for (y in listOf(minY, maxY)) for (z in listOf(bottom, top)) {
            out += StageFit.tilt(P3((x - cx) * scale, -(y - cy) * scale, z * scale))
        }
        return out
    }

    fun transform(board: Board, enclosure: Enclosure, scale: Double, explode: Float): StageTransform =
        StageFit.fit(corners(board, enclosure, scale, explode))
}
