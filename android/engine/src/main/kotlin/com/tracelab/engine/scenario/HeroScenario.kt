package com.tracelab.engine.scenario

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.mech.LidVariant
import com.tracelab.engine.mech.PackageProxies

data class Pose(val x: Double, val y: Double, val rotation: Double) {
    fun label() = String.format(java.util.Locale.US, "x %.3f, y %.3f, %.0f°", x, y, rotation)
}

data class AllowedBounds(val minX: Double, val maxX: Double, val minY: Double, val maxY: Double, val rotations: List<Double>) {
    fun contains(p: Pose) = p.x in minX..maxX && p.y in minY..maxY && rotations.any { kotlin.math.abs(it - p.rotation) < 1e-9 }
}

class HeroScenario(val board: Board, val rules: DesignRules, val variant: LidVariant) {
    val editable = EDITABLE_REF
    val footprint get() = board.footprint(editable)
    val startPose get() = Pose(footprint.at.x, footprint.at.y, footprint.rotation)
    val bounds = ALLOWED

    val enclosure: Enclosure by lazy {
        val holes = board.footprints.filter { it.lib.startsWith("MountingHole") }.sortedBy { it.ref }.map { it.at }
        val antenna = board.footprint("U1").zones.first { it.keepout != null }.outline.bounds
        val outline = board.outlineBounds
        val window = Rect(antenna.minX, outline.minY - Enclosure.WALL_GAP, antenna.maxX, antenna.maxY)
        val xt30 = board.footprint("J1").pads.map { it.center() }
        val xt30Opening = Rect.of(xt30).inflate(XT30_OPENING_MARGIN)
        Enclosure(outline, board.thickness, holes, variant, window, listOf(xt30Opening))
    }

    fun bodies(override: Pair<String, Pose>? = null) = board.footprints.mapNotNull { fp ->
        val pose = override?.takeIf { it.first == fp.ref }?.second
        if (pose == null) PackageProxies.proxy(fp) else PackageProxies.proxy(fp, Vec2(pose.x, pose.y), pose.rotation)
    }

    companion object {
        const val EDITABLE_REF = "C3"
        const val XT30_OPENING_MARGIN = 4.0
        const val OUTPUT_PATH_ALLOWANCE_MM = 3.0
        val ALLOWED = AllowedBounds(minX = 205.5, maxX = 208.5, minY = 85.0, maxY = 91.0, rotations = listOf(0.0, 180.0))
        val VARIANTS = listOf(Enclosure.LID_A, Enclosure.LID_B)
    }
}
