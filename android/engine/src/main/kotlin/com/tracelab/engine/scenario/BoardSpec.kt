package com.tracelab.engine.scenario

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.board.Footprint
import com.tracelab.engine.geom.KicadTransform
import com.tracelab.engine.geom.Polygon
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.mech.BodyProxy
import com.tracelab.engine.mech.EnclosureSize
import com.tracelab.engine.mech.LidVariant
import com.tracelab.engine.mech.PackageHeight
import com.tracelab.engine.mech.PackageProxies
import com.tracelab.engine.rules.PathSpec
import com.tracelab.engine.thermal.DeviceLoss
import com.tracelab.engine.thermal.LoadCase
import java.util.Locale

data class Pose(val x: Double, val y: Double, val rotation: Double) {
    fun label() = String.format(Locale.US, "x %.3f, y %.3f, %.0f°", x, y, rotation)
}

data class AllowedBounds(val minX: Double, val maxX: Double, val minY: Double, val maxY: Double, val rotations: List<Double>) {
    fun contains(p: Pose) = p.x in minX..maxX && p.y in minY..maxY && rotations.any { kotlin.math.abs(it - p.rotation) < 1e-9 }
}

data class EditablePart(val ref: String, val label: String, val packageNote: String, val height: PackageHeight? = null)

data class PowerPaths(val protected: List<PathSpec>, val output: PathSpec, val allowanceMm: Double, val protectedLabel: String) {
    val all get() = protected + output
}

data class RfModule(val ref: String, val keepoutLocal: Rect?, val source: String)

data class Openings(val refs: List<String>, val marginMm: Double)

data class LoadModel(val unit: String, val steps: List<Double>, val default: Double, val case: (Double) -> LoadCase) {
    val cases get() = steps.map(case)
    val sourceRefs get() = cases.flatMap { c -> c.losses.map { it.ref } }.distinct()
}

data class Provenance(val author: String, val licence: String, val repo: String, val commit: String, val path: String)

class BoardSpec(
    val id: String,
    val title: String,
    val kind: String,
    val stem: String,
    val upstreamSha256: String,
    val provenance: Provenance,
    val cosmeticRemove: List<String>,
    val editable: EditablePart,
    val bounds: AllowedBounds,
    val lids: List<LidVariant>,
    val heroLid: String,
    val enclosure: EnclosureSize,
    val openings: Openings,
    val rf: RfModule?,
    val paths: PowerPaths,
    val load: LoadModel,
    val heightOverrides: Map<String, PackageHeight> = emptyMap(),
    val recordedAi: Boolean = false,
) {
    val outputPad get() = listOf(paths.output.from, paths.output.to).single { it.substringBefore('.') == editable.ref }
    val workingDir get() = if (cosmeticRemove.isEmpty()) "$id/upstream" else "$id/derived/cosmetic"
    fun lid(id: String) = lids.first { it.id == id }
}

class BoardScenario(val spec: BoardSpec, val board: Board, val rules: DesignRules, val variant: LidVariant) {
    val editable get() = spec.editable.ref
    val footprint = board.footprint(spec.editable.ref)
    val startPose = Pose(footprint.at.x, footprint.at.y, footprint.rotation)
    val bounds get() = spec.bounds

    val rfKeepout: Polygon? by lazy {
        val rf = spec.rf ?: return@lazy null
        val module = board.footprint(rf.ref)
        val local = rf.keepoutLocal ?: return@lazy module.zones.first { it.keepout != null }.outline
        Polygon(listOf(Vec2(local.minX, local.minY), Vec2(local.maxX, local.minY), Vec2(local.maxX, local.maxY), Vec2(local.minX, local.maxY)).map { KicadTransform.toBoard(module.at, module.rotation, it) })
    }

    val enclosure: Enclosure by lazy {
        val holes = board.footprints.filter { it.lib.startsWith("MountingHole") }.sortedWith(compareBy({ it.ref }, { it.at.y }, { it.at.x })).map { it.at }
        val outline = board.outlineBounds
        val window = rfKeepout?.bounds?.let { k -> rfWindow(k, outline) }
        val openings = spec.openings.refs.map { ref -> Rect.of(board.footprint(ref).pads.map { it.center() }).inflate(spec.openings.marginMm) }
        Enclosure(outline, board.thickness, holes, variant, window, openings, spec.enclosure)
    }

    fun bodies() = board.footprints.mapNotNull { proxy(it, null) }

    fun body(pose: Pose? = null): BodyProxy = checkNotNull(proxy(footprint, pose)) { "$editable has no body proxy" }

    private fun proxy(fp: Footprint, pose: Pose?): BodyProxy? {
        val h = spec.heightOverrides[fp.ref] ?: spec.editable.height?.takeIf { fp.ref == editable }
        return if (pose == null) PackageProxies.proxy(fp, height = h) else PackageProxies.proxy(fp, Vec2(pose.x, pose.y), pose.rotation, h)
    }

    private fun rfWindow(k: Rect, outline: Rect): Rect {
        val gap = Enclosure.WALL_GAP
        val toEdge = listOf(k.minY - outline.minY, outline.maxX - k.maxX, outline.maxY - k.maxY, k.minX - outline.minX)
        return when (toEdge.indexOf(toEdge.min())) {
            0 -> Rect(k.minX, outline.minY - gap, k.maxX, k.maxY)
            1 -> Rect(k.minX, k.minY, outline.maxX + gap, k.maxY)
            2 -> Rect(k.minX, k.minY, k.maxX, outline.maxY + gap)
            else -> Rect(outline.minX - gap, k.minY, k.maxX, k.maxY)
        }
    }
}

object Boards {
    private fun f(v: Double) = String.format(Locale.US, "%.1f", v)

    val FLIGHT_CONTROLLER = BoardSpec(
        id = "esp32-fc-rev2",
        title = "ESP32 Flight Controller Rev 2",
        kind = "4-layer drone flight controller · MP1584 buck · ESP32 RF",
        stem = "flight_controller_rev2",
        upstreamSha256 = "3037e55623d61e58d3b73a73d017a89485bbea39819eb76cae2fa8c66919d090",
        provenance = Provenance("Shazmeen Siddiqui", "MIT", "https://github.com/shazmeenShz/ESP32-Flight-Controller", "d6dfbbb90a5bd5004c119a9a1ffc37b7ca904f28", "Rev2/KiCad/flight_controller_rev2.kicad_pcb"),
        cosmeticRemove = listOf("G***"),
        editable = EditablePart("C3", "C3 100 µF", "aluminium electrolytic, body Ø6.3 mm, height 5.8 mm (+0.30 mm assumed tolerance)"),
        bounds = AllowedBounds(minX = 205.5, maxX = 208.5, minY = 85.0, maxY = 91.0, rotations = listOf(0.0, 180.0)),
        lids = listOf(
            LidVariant("A", "Lid A · rib at y 93.0", ribCenterY = 93.0, ribWidth = 2.0, ribBottomAboveBoard = 4.6, ribStartX = 201.0),
            LidVariant("B", "Lid B · wide rib at y 92.0", ribCenterY = 92.0, ribWidth = 3.0, ribBottomAboveBoard = 4.4, ribStartX = 202.5),
        ),
        heroLid = "B",
        enclosure = EnclosureSize(internalHeight = 12.5, partingAboveBoard = 6.0, bossRadius = 3.0),
        openings = Openings(listOf("J1"), 4.0),
        rf = RfModule("U1", null, "keep-out zone in the ESP32-WROOM footprint"),
        paths = PowerPaths(
            protected = listOf(
                PathSpec("HL-VIN", "Input cap C16 to MP1584 VIN", "C16.1", "U6.7", "/VIN"),
                PathSpec("HL-SW", "MP1584 SW to diode D5", "U6.1", "D5.2", "Net-(D5-A)"),
                PathSpec("HL-SW-L", "MP1584 SW to inductor L1", "U6.1", "L1.2", "Net-(D5-A)"),
            ),
            output = PathSpec("OUT-5V", "Inductor L1 to bulk cap C3", "L1.1", "C3.1", "+5V"),
            allowanceMm = 4.5,
            protectedLabel = "MP1584 hot-loop paths",
        ),
        load = LoadModel("A", listOf(0.5, 1.0, 1.5), 1.5, LoadCase::fiveVoltLoad),
        recordedAi = true,
    )

    val PICO_ICE = BoardSpec(
        id = "pico-ice",
        title = "pico-ice Rev 3",
        kind = "4-layer iCE40 FPGA + RP2040 stick · populated In1/In2",
        stem = "pico-ice",
        upstreamSha256 = "71471afa7c6aea83338bfd1e36d463f3a8efba5c6cce07795d70bea1a53675b8",
        provenance = Provenance("tinyVision.ai", "MIT", "https://github.com/tinyvision-ai-inc/pico-ice", "00e13360969d01fbb9663e4ea17f723c1a8e8400", "Board/Rev3/pico-ice.kicad_pcb"),
        cosmeticRemove = emptyList(),
        editable = EditablePart("R25", "R25 27 Ω", "0402 chip resistor in the FPGA CDONE line, body 1.0 × 0.5 mm, height 0.55 mm"),
        bounds = AllowedBounds(minX = 74.6, maxX = 77.0, minY = 100.6, maxY = 102.6, rotations = listOf(0.0, 180.0)),
        lids = listOf(LidVariant("A", "Benchmark lid · simulated fence at x 76.8", ribCenterY = 101.6, ribWidth = 2.4, ribBottomAboveBoard = 0.15, ribStartX = 76.8, ribEndX = 77.1)),
        heroLid = "A",
        enclosure = EnclosureSize(internalHeight = 4.0, partingAboveBoard = 2.0, bossRadius = 1.8),
        openings = Openings(listOf("J2", "J3", "J1"), 2.2),
        rf = null,
        paths = PowerPaths(
            protected = listOf(
                PathSpec("PWR-VBUS", "USB VBUS into polyfuse PTC1", "C3.1", "PTC1.1", "VBUS"),
                PathSpec("PWR-FUSE", "Polyfuse PTC1 to Schottky D5", "PTC1.2", "D5.1", "Net-(D5-K)"),
            ),
            output = PathSpec("CDONE", "R25 to FPGA CDONE pin", "R25.1", "U6.7", "/ICE_DONE"),
            allowanceMm = 4.0,
            protectedLabel = "USB power-path copper",
        ),
        load = LoadModel("A", listOf(0.1, 0.2, 0.3), 0.3) { a ->
            LoadCase(
                id = "USB-${f(a * 1000)}mA",
                label = "Example load: USB 5 V, ${f(a * 1000)} mA through PTC1 and D5",
                ambientC = 25.0, hTop = 10.0, hBottom = 10.0,
                losses = listOf(
                    DeviceLoss("PTC1", 0.5 * a * a, "Polyfuse MF-FSMF035X, 0.5 Ω × I², assumed"),
                    DeviceLoss("D5", 0.35 * a, "Schottky 1N5819WS 0.35 V × I, assumed"),
                    DeviceLoss("U4", (4.65 - 3.3) * 0.8 * a, "3.3 V LDO NCP115, (4.65 − 3.3 V) × 80 % of I, assumed"),
                    DeviceLoss("U1", (5.0 - 1.2) * 0.03, "1.2 V LDO NCP115, 30 mA FPGA core, assumed"),
                    DeviceLoss("U6", 1.2 * 0.03 + 3.3 * 0.2 * a, "iCE40UP5K core 30 mA + I/O 20 % of I, assumed"),
                    DeviceLoss("U3", 3.3 * 0.025, "RP2040 at 25 mA, assumed"),
                ),
            )
        },
        heightOverrides = mapOf("SW2" to PackageHeight(2.5, 0.10, "C&K PTS820 J25K, 2.5 mm"), "SW1" to PackageHeight(2.5, 0.10, "C&K PTS820 J25K, 2.5 mm")),
    )

    val WS2812_CONTROLLER = BoardSpec(
        id = "ws2812-controller",
        title = "WS2812 Wi-Fi LED Controller",
        kind = "2-layer ESP-12F RF + 5 V LED power board",
        stem = "WS2812Controller",
        upstreamSha256 = "31d6cbbaee22e63e6eb2d76a59b484ae7100193ba779c24e3d5b0503fa294366",
        provenance = Provenance("Matthias Kleine", "MIT", "https://github.com/klein0r/pcb-ws2812-wifi-controller", "becf48ba00bd2d265ff2fd53a1c020a8aa84677a", "WS2812Controller.kicad_pcb"),
        cosmeticRemove = emptyList(),
        editable = EditablePart("C3", "C3 1000 µF", "radial electrolytic, body Ø8 mm, height 11.5 mm assumed (8 × 11.5 mm can)", PackageHeight(11.5, 0.50, "Ø8 × 11.5 mm 1000 µF can, assumed")),
        bounds = AllowedBounds(minX = 120.0, maxX = 126.0, minY = 75.0, maxY = 80.0, rotations = listOf(90.0, 270.0)),
        lids = listOf(LidVariant("A", "Benchmark lid · edge rib at y 71.0", ribCenterY = 71.0, ribWidth = 1.4, ribBottomAboveBoard = 10.0, ribStartX = 112.0)),
        heroLid = "A",
        enclosure = EnclosureSize(internalHeight = 16.0, partingAboveBoard = 8.0, bossRadius = 3.0),
        openings = Openings(listOf("J1", "J3"), 1.0),
        rf = RfModule("U2", Rect(-8.12, -12.12, 8.12, -4.8), "KEEP-OUT ZONE drawn on Dwgs.User in the ESP-12E footprint"),
        paths = PowerPaths(
            protected = listOf(PathSpec("RAIL-3V3", "AMS1117 3.3 V out to ESP-12F VCC", "U1.2", "U2.8", "+3V3")),
            output = PathSpec("BULK-5V", "Fuse F1 to bulk cap C3", "F1.1", "C3.1", "+5V"),
            allowanceMm = 8.0,
            protectedLabel = "3.3 V rail copper",
        ),
        load = LoadModel("A", listOf(1.0, 2.0, 3.0), 3.0) { a ->
            LoadCase(
                id = "LED-${f(a)}A",
                label = "Example load: 5 V LED strip at ${f(a)} A through F1",
                ambientC = 25.0, hTop = 10.0, hBottom = 10.0,
                losses = listOf(
                    DeviceLoss("F1", 0.05 * a * a, "5 × 20 mm fuse, 0.05 Ω × I², assumed"),
                    DeviceLoss("U1", (5.0 - 3.3) * 0.08, "AMS1117 (5.0 − 3.3 V) × 80 mA ESP-12F average, assumed"),
                    DeviceLoss("U2", 3.3 * 0.08, "ESP-12F average 80 mA at 3.3 V, assumed"),
                    DeviceLoss("U3", 5.0 * 0.01, "74AHCT125 at 10 mA, assumed"),
                ),
            )
        },
    )

    val ALL = listOf(FLIGHT_CONTROLLER, PICO_ICE, WS2812_CONTROLLER)

    fun byId(id: String) = ALL.first { it.id == id }
}
