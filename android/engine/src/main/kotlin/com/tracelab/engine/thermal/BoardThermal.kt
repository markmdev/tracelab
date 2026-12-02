package com.tracelab.engine.thermal

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.CopperItem
import com.tracelab.engine.board.CopperModel
import com.tracelab.engine.board.PadType
import com.tracelab.engine.board.ShapeDistance
import com.tracelab.engine.geom.KicadTransform
import com.tracelab.engine.geom.Polygon
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2
import kotlin.math.PI
import kotlin.math.floor

data class DeviceLoss(val ref: String, val watts: Double, val basis: String)

data class LoadCase(
    val id: String,
    val label: String,
    val ambientC: Double,
    val hTop: Double,
    val hBottom: Double,
    val losses: List<DeviceLoss>,
) {
    val totalWatts get() = losses.sumOf { it.watts }

    companion object {
        const val ASSUMED_EFFICIENCY = 0.88

        private fun buck(amps: Double): List<DeviceLoss> {
            val vin = 12.0
            val vout = 5.0
            val duty = vout / vin
            val total = vout * amps * (1 / ASSUMED_EFFICIENCY - 1)
            val diode = 0.45 * amps * (1 - duty)
            val inductor = 0.10 * amps * amps
            val ic = maxOf(0.05, total - diode - inductor)
            return listOf(
                DeviceLoss("U6", ic, "Remainder of an assumed 88 % buck efficiency at $amps A"),
                DeviceLoss("D5", diode, "Schottky 0.45 V × ${amps} A × (1 − D), D = 5/12, assumed"),
                DeviceLoss("L1", inductor, "22 µH DCR 0.10 Ω × I², assumed"),
            )
        }

        fun fiveVoltLoad(amps: Double) = LoadCase(
            id = "LC-%.1fA".format(java.util.Locale.US, amps),
            label = "Example load: 12 V in, 5 V at %.1f A, 3.3 V at 0.30 A".format(java.util.Locale.US, amps),
            ambientC = 25.0,
            hTop = 10.0,
            hBottom = 10.0,
            losses = buck(amps) + listOf(
                DeviceLoss("U2", (5.0 - 3.3) * 0.30, "AMS1117 linear drop (5.0 − 3.3 V) × 0.30 A"),
                DeviceLoss("U1", 3.3 * 0.12, "ESP32 module average 120 mA at 3.3 V, assumed"),
            ),
        )

        val DEFAULT = fiveVoltLoad(1.5)
        val CASES = listOf(fiveVoltLoad(0.5), fiveVoltLoad(1.0), fiveVoltLoad(1.5))
    }
}

class BoardThermalModel(
    val board: Board,
    val frame: Rect,
    val problem: ThermalProblem,
    val sourceCells: Map<String, IntArray>,
) {
    val nx get() = problem.nx
    val ny get() = problem.ny

    fun power(load: LoadCase): Array<FloatArray> {
        val p = Array(problem.layers) { FloatArray(problem.cellCount) }
        for (loss in load.losses) {
            val cells = sourceCells[loss.ref] ?: continue
            val each = (loss.watts / cells.size).toFloat()
            for (c in cells) p[0][c] += each
        }
        return p
    }

    fun cellCenter(i: Int, j: Int) = Vec2(frame.minX + (i + 0.5) * frame.width / nx, frame.minY + (j + 0.5) * frame.height / ny)

    companion object {
        const val GRID = 64
        const val PLATING_MM = 0.025
        private const val SAMPLES = 3

        fun build(board: Board, model: CopperModel = CopperModel.of(board), poses: Map<String, Pair<Vec2, Double>> = emptyMap(), load: LoadCase = LoadCase.DEFAULT): BoardThermalModel {
            val frame = board.outlineBounds
            val nx = GRID
            val ny = GRID
            val cw = frame.width / nx
            val ch = frame.height / ny
            val outline = board.outline
            val layers = board.copperLayers
            val fill = Array(layers.size) { FloatArray(nx * ny) }
            val inside = BooleanArray(nx * ny)
            val barrel = FloatArray(nx * ny)
            val holes = board.footprints.flatMap { fp ->
                val pose = poses[fp.ref]
                fp.pads.filter { it.drill != null && it.type != PadType.SMD }.map { pad ->
                    (if (pose == null) pad.center() else pad.center(pose.first, pose.second)) to pad
                }
            }
            val fillRows = layers.map { name ->
                val polys = model.items.filterIsInstance<CopperItem.FillItem>().filter { it.layer == name }.map { it.polygon }
                Array(ny * SAMPLES) { row -> polys.map { crossings(it, frame.minY + (row + 0.5) / SAMPLES * ch) } }
            }
            for (j in 0 until ny) for (i in 0 until nx) {
                val idx = i + j * nx
                var inCount = 0
                var holeCount = 0
                val counts = IntArray(layers.size)
                for (sj in 0 until SAMPLES) for (si in 0 until SAMPLES) {
                    val p = Vec2(frame.minX + (i + (si + 0.5) / SAMPLES) * cw, frame.minY + (j + (sj + 0.5) / SAMPLES) * ch)
                    if (!outline.contains(p)) continue
                    inCount++
                    if (holes.any { (c, pad) -> p.dist(c) <= pad.drill!! / 2 }) {
                        holeCount++
                        continue
                    }
                    val near = model.near(Rect(p.x, p.y, p.x, p.y)).filter { it !is CopperItem.FillItem }
                    val row = j * SAMPLES + sj
                    for ((l, name) in layers.withIndex()) {
                        val inFill = fillRows[l][row].any { xs -> insideSpans(xs, p.x) }
                        if (inFill || near.any { it.layers.contains(name) && ShapeDistance.pointTo(p, it.shape) <= 0.0 }) counts[l]++
                    }
                }
                val total = SAMPLES * SAMPLES
                inside[idx] = inCount * 2 > total && holeCount * 2 <= inCount
                if (inside[idx]) for (l in layers.indices) fill[l][idx] = counts[l].toFloat() / total
            }
            fun cellOf(p: Vec2): Int? {
                val i = floor((p.x - frame.minX) / cw).toInt()
                val j = floor((p.y - frame.minY) / ch).toInt()
                if (i !in 0 until nx || j !in 0 until ny) return null
                return (i + j * nx).takeIf { inside[it] }
            }
            for (v in board.vias) {
                val r = v.drill / 2
                cellOf(v.at)?.let { barrel[it] += areaOfBarrel(r).toFloat() }
            }
            for ((c, pad) in holes) {
                if (pad.type != PadType.THRU_HOLE) continue
                val r = pad.drill!! / 2
                val ring = (0 until 8).mapNotNull { k -> cellOf(c + Vec2(kotlin.math.cos(k * PI / 4), kotlin.math.sin(k * PI / 4)) * (r + 0.05)) }.distinct()
                if (ring.isEmpty()) continue
                val share = (areaOfBarrel(r) / ring.size).toFloat()
                ring.forEach { barrel[it] += share }
            }
            val sources = HashMap<String, IntArray>()
            for (loss in LoadCase.DEFAULT.losses + load.losses) {
                if (loss.ref in sources) continue
                val fp = board.footprints.firstOrNull { it.ref == loss.ref } ?: continue
                val pose = poses[fp.ref] ?: (fp.at to fp.rotation)
                val body = fp.bodyOutlineLocal() ?: Rect.of(fp.pads.map { it.local })
                val cells = ArrayList<Int>()
                for (j in 0 until ny) for (i in 0 until nx) {
                    val idx = i + j * nx
                    if (!inside[idx]) continue
                    val center = Vec2(frame.minX + (i + 0.5) * cw, frame.minY + (j + 0.5) * ch)
                    if (body.contains(KicadTransform.toLocal(pose.first, pose.second, center))) cells += idx
                }
                if (cells.isEmpty()) cellOf(pose.first)?.let { cells += it }
                sources[loss.ref] = cells.toIntArray()
            }
            val stack = board.stackup
            val cuThickness = stack.filter { it.type == "copper" }.map { it.thicknessMm / 1000.0 }.toDoubleArray()
            val dielectric = stack.filter { it.name.startsWith("dielectric") }.map { it.thicknessMm / 1000.0 }.toDoubleArray()
            val zero = Array(layers.size) { FloatArray(nx * ny) }
            val problem = ThermalProblem(
                nx, ny, cw / 1000.0, ch / 1000.0, cuThickness, dielectric, fill, inside, barrel, zero,
                load.ambientC, load.hTop, load.hBottom,
            )
            val built = BoardThermalModel(board, frame, problem, sources)
            return BoardThermalModel(board, frame, problem.withPower(built.power(load)), sources)
        }

        private fun crossings(poly: Polygon, y: Double): DoubleArray {
            val pts = poly.points
            val xs = ArrayList<Double>()
            for (k in pts.indices) {
                val a = pts[k]
                val b = pts[(k + 1) % pts.size]
                if ((a.y > y) != (b.y > y)) xs += a.x + (y - a.y) * (b.x - a.x) / (b.y - a.y)
            }
            return xs.sorted().toDoubleArray()
        }

        private fun insideSpans(xs: DoubleArray, x: Double): Boolean {
            var count = 0
            for (v in xs) if (v < x) count++ else break
            return count % 2 == 1
        }

        private fun areaOfBarrel(holeRadiusMm: Double): Double {
            val outer = holeRadiusMm / 1000.0
            val inner = (holeRadiusMm - PLATING_MM) / 1000.0
            return PI * (outer * outer - inner * inner)
        }
    }
}

data class CopperFillSummary(val layer: String, val meanFill: Double)

fun BoardThermalModel.fillSummary(): List<CopperFillSummary> = board.copperLayers.mapIndexed { l, name ->
    val inside = problem.inside
    var s = 0.0
    var n = 0
    for (k in inside.indices) if (inside[k]) {
        s += problem.copperFill[l][k]
        n++
    }
    CopperFillSummary(name, s / n)
}
