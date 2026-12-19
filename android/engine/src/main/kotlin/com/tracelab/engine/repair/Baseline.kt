package com.tracelab.engine.repair

import com.tracelab.engine.scenario.Pose
import kotlin.math.hypot

data class BaselineResult(val verdict: RepairVerdict?, val posesTried: Int, val fullEvaluations: Int, val millis: Double, val cancelled: Boolean = false)

object NearestClearPose {
    const val STEP = 0.1

    fun search(verifier: RepairVerifier, step: Double = STEP, cancelled: () -> Boolean = { false }): BaselineResult {
        val started = System.nanoTime()
        val s = verifier.scenario
        val start = s.startPose
        val b = s.bounds
        val poses = ArrayList<Pose>()
        var x = b.minX
        while (x <= b.maxX + 1e-9) {
            var y = b.minY
            while (y <= b.maxY + 1e-9) {
                for (r in b.rotations) poses += Pose(Math.round(x * 1000) / 1000.0, Math.round(y * 1000) / 1000.0, r)
                y += step
            }
            x += step
        }
        val ordered = poses.sortedWith(compareBy<Pose> { hypot(it.x - start.x, it.y - start.y) }.thenBy { if (it.rotation == start.rotation) 0 else 1 })
        var full = 0
        for (p in ordered) {
            if (cancelled()) return BaselineResult(null, poses.size, full, (System.nanoTime() - started) / 1e6, cancelled = true)
            if (verifier.placementBlocked(p)) continue
            full++
            val v = verifier.evaluate(p)
            if (v.repaired) return BaselineResult(v, poses.size, full, (System.nanoTime() - started) / 1e6)
        }
        return BaselineResult(null, poses.size, full, (System.nanoTime() - started) / 1e6)
    }
}
