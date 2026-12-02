package com.tracelab.engine.mech

import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2

data class ToleranceStack(
    val boardThickness: Double = 0.16,
    val standoffHeight: Double = 0.05,
    val lidSeat: Double = 0.05,
    val lidMachining: Double = 0.05,
    val solderAndPlacementZ: Double = 0.05,
    val placementXY: Double = 0.10,
    val boardFloatXY: Double = 0.10,
    val featureXY: Double = 0.05,
) {
    fun zStack(packagePlus: Double) = boardThickness + standoffHeight + lidSeat + lidMachining + solderAndPlacementZ + packagePlus

    fun xyStack(bodyPlan: Double) = placementXY + boardFloatXY + featureXY + bodyPlan

    fun lines(packagePlus: Double): List<Pair<String, Double>> = listOf(
        "Board thickness" to boardThickness,
        "Standoff height" to standoffHeight,
        "Lid seat" to lidSeat,
        "Lid machining" to lidMachining,
        "Solder and placement (Z)" to solderAndPlacementZ,
        "Package height" to packagePlus,
    )
}

data class LidVariant(val id: String, val label: String, val ribCenterY: Double, val ribWidth: Double, val ribBottomAboveBoard: Double, val ribStartX: Double, val ribEndX: Double? = null)

data class EnclosureSize(val internalHeight: Double, val partingAboveBoard: Double, val bossRadius: Double)

class Enclosure(
    val outline: Rect,
    val boardThickness: Double,
    val mountingHoles: List<Vec2>,
    val variant: LidVariant,
    val rfWindow: Rect?,
    val lidOpenings: List<Rect>,
    val size: EnclosureSize,
) {
    val boardTop get() = boardThickness
    val ceiling get() = boardThickness + size.internalHeight
    val partingZ get() = boardThickness + size.partingAboveBoard
    val inner get() = outline.inflate(WALL_GAP)
    val outer get() = inner.inflate(WALL)

    val plannedRib: Solid
        get() {
            val end = variant.ribEndX ?: inner.maxX
            return Solid(
                "rib ${variant.id}",
                Footprint2D.Box(Vec2((variant.ribStartX + end) / 2, variant.ribCenterY), Vec2((end - variant.ribStartX) / 2, variant.ribWidth / 2)),
                boardTop + variant.ribBottomAboveBoard,
                ceiling,
                LID_MACHINING,
                SolidKind.LID_RIB,
            )
        }

    val lid: List<Solid> by lazy {
        val out = ArrayList<Solid>()
        plateTiles().forEachIndexed { i, r -> out += box("lid plate $i", r, ceiling, ceiling + PLATE, SolidKind.LID_PLATE) }
        out += walls("lid wall", partingZ, ceiling, SolidKind.LID_WALL)
        out += plannedRib
        mountingHoles.forEachIndexed { i, h ->
            out += Solid("lid boss H${i + 1}", Footprint2D.Circle(h, size.bossRadius), boardTop, ceiling, LID_MACHINING, SolidKind.LID_BOSS)
        }
        out
    }

    val base: List<Solid> by lazy {
        val out = ArrayList<Solid>()
        out += box("base floor", outer, -STANDOFF - FLOOR, -STANDOFF, SolidKind.BASE_FLOOR)
        out += walls("base wall", -STANDOFF, partingZ, SolidKind.BASE_WALL)
        mountingHoles.forEachIndexed { i, h ->
            out += Solid("standoff H${i + 1}", Footprint2D.Circle(h, size.bossRadius), -STANDOFF, 0.0, STANDOFF_TOL, SolidKind.BASE_STANDOFF)
        }
        out
    }

    val all: List<Solid> get() = lid + base

    private fun box(id: String, r: Rect, z0: Double, z1: Double, kind: SolidKind) =
        Solid(id, Footprint2D.Box(r.center, Vec2(r.width / 2, r.height / 2)), z0, z1, LID_MACHINING, kind)

    private fun walls(prefix: String, z0: Double, z1: Double, kind: SolidKind): List<Solid> {
        val i = inner
        val o = outer
        val sides = listOf(
            "north" to Rect(o.minX, o.minY, o.maxX, i.minY),
            "south" to Rect(o.minX, i.maxY, o.maxX, o.maxY),
            "west" to Rect(o.minX, i.minY, i.minX, i.maxY),
            "east" to Rect(i.maxX, i.minY, o.maxX, i.maxY),
        )
        val cut = rfWindow?.let { w ->
            Rect(
                if (w.minX <= i.minX + EPS) o.minX else w.minX,
                if (w.minY <= i.minY + EPS) o.minY else w.minY,
                if (w.maxX >= i.maxX - EPS) o.maxX else w.maxX,
                if (w.maxY >= i.maxY - EPS) o.maxY else w.maxY,
            )
        }
        return sides.flatMap { (name, r) ->
            val parts = cut?.let { subtract(r, it) } ?: listOf(r)
            if (parts.size == 1 && parts[0] == r) listOf(box("$prefix $name", r, z0, z1, kind)) else parts.mapIndexed { k, p -> box("$prefix $name $k", p, z0, z1, kind) }
        }
    }

    private fun plateTiles(): List<Rect> {
        var tiles = listOf(inner)
        for (hole in listOfNotNull(rfWindow) + lidOpenings) tiles = tiles.flatMap { subtract(it, hole) }
        return tiles
    }

    private fun subtract(r: Rect, h: Rect): List<Rect> {
        if (!r.intersects(h)) return listOf(r)
        val out = ArrayList<Rect>()
        if (h.minY > r.minY) out += Rect(r.minX, r.minY, r.maxX, h.minY)
        if (h.maxY < r.maxY) out += Rect(r.minX, h.maxY, r.maxX, r.maxY)
        val y0 = maxOf(r.minY, h.minY)
        val y1 = minOf(r.maxY, h.maxY)
        if (h.minX > r.minX) out += Rect(r.minX, y0, h.minX, y1)
        if (h.maxX < r.maxX) out += Rect(h.maxX, y0, r.maxX, y1)
        return out.filter { it.width > 1e-9 && it.height > 1e-9 }
    }

    companion object {
        const val PLATE = 2.0
        const val WALL = 2.0
        const val WALL_GAP = 0.5
        const val STANDOFF = 5.0
        const val FLOOR = 2.0
        const val TOOL_RADIUS = 1.0
        const val LID_MACHINING = 0.05
        const val STANDOFF_TOL = 0.05
        private const val EPS = 1e-6

    }
}
