package com.tracelab.app.scene

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.tracelab.engine.geom.Vec2
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sign

class Leader(name: String, parent: Entity, private val trace: Material, ring: Material, private val widthM: Float) {
    val holder = Entity().apply { setName(name) }
    private val segments = List(MAX_SEGMENTS) { ModelEntity(UNIT.value, trace).apply { enabled = false } }
    private val via = ModelEntity(RING.value, ring)
    private val pad = ModelEntity(UNIT.value, trace)

    init {
        parent.addChild(holder)
        segments.forEach { holder.addChild(it) }
        holder.addChild(via)
        holder.addChild(pad)
        via.transform.setScaleVector(Vector3(widthM * VIA_SCALE, widthM * VIA_SCALE, 1f))
        pad.transform.setScaleVector(Vector3(widthM * 2.4f, widthM * 2.4f, widthM * 0.4f))
    }

    var visible: Boolean
        get() = holder.enabled
        set(v) {
            holder.enabled = v
        }

    fun route(start: Vector3, end: Vector3) {
        val dx = (end.x - start.x).toDouble()
        val dz = (end.z - start.z).toDouble()
        val run = hypot(dx, dz)
        val yaw = Math.toDegrees(atan2(-dz, dx)).toFloat()
        holder.transform.setPosition(start)
        holder.transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = yaw, roll = 0f))
        val points = octilinear(run, (end.y - start.y).toDouble())
        segments.forEachIndexed { i, e ->
            val a = points.getOrNull(i)
            val b = points.getOrNull(i + 1)
            e.enabled = a != null && b != null && a.dist(b) > 1e-6
            if (!e.enabled) return@forEachIndexed
            val len = a!!.dist(b!!)
            e.transform.setPosition(Vector3(((a.x + b.x) / 2).toFloat(), ((a.y + b.y) / 2).toFloat(), 0f))
            e.transform.setScaleVector(Vector3(len.toFloat() + widthM, widthM, widthM * 0.4f))
            e.transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = 0f, roll = Math.toDegrees(atan2(b.y - a.y, b.x - a.x)).toFloat()))
        }
        via.transform.setPosition(Vector3(0f, 0f, widthM * 0.3f))
        val last = points.last()
        pad.transform.setPosition(Vector3(last.x.toFloat(), last.y.toFloat(), 0f))
    }

    companion object {
        const val MAX_SEGMENTS = 4
        private const val VIA_SCALE = 2.2f
        private val UNIT = lazy { MeshResource.createBox(Vector3(1f, 1f, 1f)) }
        private val RING = lazy {
            val t = Triangles()
            Tessellator.ring(t, Vec2(0.0, 0.0), 1.0, 0.55)
            Look.mesh(Look.prepare(t) { x, y -> Vector3(x, y, 0f) }!!, "via ring")
        }

        fun octilinear(run: Double, rise: Double): List<Vec2> {
            if (abs(rise) < 1e-4 || run < 1e-4) return listOf(Vec2(0.0, 0.0), Vec2(run, rise))
            val d = minOf(abs(rise), run * 0.5) / 2
            val sy = sign(rise)
            return listOf(
                Vec2(0.0, 0.0),
                Vec2(d, sy * d),
                Vec2(d, rise - sy * d),
                Vec2(2 * d, rise),
                Vec2(run, rise),
            )
        }
    }
}
