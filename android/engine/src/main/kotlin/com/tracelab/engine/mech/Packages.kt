package com.tracelab.engine.mech

import com.tracelab.engine.board.Footprint
import com.tracelab.engine.geom.KicadTransform
import com.tracelab.engine.geom.Vec2

data class PackageHeight(val nominal: Double, val plusTolerance: Double, val source: String)

data class BodyProxy(
    val ref: String,
    val plan: Footprint2D,
    val height: PackageHeight?,
    val bottomSide: Boolean,
    val planTolerance: Double,
) {
    val known get() = height != null
}

object PackageProxies {
    private val elec = Regex("""C_Elec_([0-9.]+)x([0-9.]+)""")
    private val buzzer = Regex("""Buzzer_([0-9.]+)x([0-9.]+)""")

    private val table: List<Pair<Regex, PackageHeight>> = listOf(
        Regex("C_0603") to PackageHeight(0.80, 0.10, "EIA 0603 MLCC typical thickness"),
        Regex("C_0805") to PackageHeight(1.25, 0.20, "EIA 0805 MLCC typical thickness"),
        Regex("R_0603") to PackageHeight(0.45, 0.10, "EIA 0603 chip resistor typical thickness"),
        Regex("Fuse_1206") to PackageHeight(1.00, 0.20, "EIA 1206 chip fuse, assumed"),
        Regex("SOIC-16") to PackageHeight(1.75, 0.0, "JEDEC MS-012 max body height"),
        Regex("SOIC-8-1EP") to PackageHeight(1.70, 0.0, "SOIC-8 EP max body height"),
        Regex("SOT-223") to PackageHeight(1.80, 0.0, "JEDEC TO-261 max body height"),
        Regex("SOT-23-6") to PackageHeight(1.45, 0.0, "SOT-23-6 max body height"),
        Regex("SOT-23") to PackageHeight(1.12, 0.0, "JEDEC TO-236 max body height"),
        Regex("D_SMA") to PackageHeight(2.44, 0.0, "JEDEC DO-214AC max body height"),
        Regex("D_SMB") to PackageHeight(2.62, 0.0, "JEDEC DO-214AA max body height"),
        Regex("D_SOD-123") to PackageHeight(1.35, 0.0, "SOD-123 max body height"),
        Regex("QFN-24_4x4mm") to PackageHeight(0.95, 0.05, "MPU-6050 QFN 4x4x0.9 package"),
        Regex("WS2812B") to PackageHeight(1.60, 0.10, "WS2812B 5x5x1.6 package"),
        Regex("ESP32-WROOM") to PackageHeight(3.10, 0.15, "Espressif WROOM 18x25.5x3.1 module"),
        Regex("SWPA6028S") to PackageHeight(2.80, 0.0, "Sunlord SWPA6028S max height"),
        Regex("USB_C_Receptacle_GCT_USB4105") to PackageHeight(3.31, 0.10, "GCT USB4105 top-mount receptacle"),
        Regex("PinHeader_.*_P2.54mm_Vertical") to PackageHeight(8.50, 0.20, "2.54 mm vertical header, 2.5 mm body + 6 mm pin, assumed"),
    )

    fun height(lib: String): PackageHeight? {
        elec.find(lib)?.let { m -> return PackageHeight(m.groupValues[2].toDouble(), 0.30, "D x H from footprint name, +0.30 mm assumed tolerance") }
        buzzer.find(lib)?.let { m -> return PackageHeight(m.groupValues[2].toDouble(), 0.30, "D x H from footprint name, +0.30 mm assumed tolerance") }
        return table.firstOrNull { it.first.containsMatchIn(lib) }?.second
    }

    fun proxy(fp: Footprint, at: Vec2 = fp.at, rotation: Double = fp.rotation): BodyProxy? {
        if (fp.lib.startsWith("MountingHole") || fp.pads.isEmpty()) return null
        val h = height(fp.lib)
        elec.find(fp.lib)?.let { m ->
            return BodyProxy(fp.ref, Footprint2D.Circle(at, m.groupValues[1].toDouble() / 2), h, fp.isBack, BODY_PLAN_TOLERANCE)
        }
        buzzer.find(fp.lib)?.let { m ->
            return BodyProxy(fp.ref, Footprint2D.Circle(KicadTransform.toBoard(at, rotation, fabCenter(fp)), m.groupValues[1].toDouble() / 2), h, fp.isBack, BODY_PLAN_TOLERANCE)
        }
        val local = fp.bodyOutlineLocal() ?: return null
        val c = KicadTransform.toBoard(at, rotation, local.center)
        return BodyProxy(fp.ref, Footprint2D.Box(c, Vec2(local.width / 2, local.height / 2), rotation), h, fp.isBack, BODY_PLAN_TOLERANCE)
    }

    private fun fabCenter(fp: Footprint): Vec2 {
        val circle = fp.graphics.firstOrNull { it.layer.endsWith("Fab") && it.kind == "circle" }
        return circle?.points?.first() ?: (fp.bodyOutlineLocal()?.center ?: Vec2(0.0, 0.0))
    }

    const val BODY_PLAN_TOLERANCE = 0.20
}
