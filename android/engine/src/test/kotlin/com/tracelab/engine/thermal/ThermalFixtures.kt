package com.tracelab.engine.thermal

import kotlin.math.PI
import kotlin.random.Random

internal object ThermalFixtures {
    const val SIDE = 64
    const val CELL_M = 1.0e-3
    const val AMBIENT_C = 25.0
    const val H_TOP = 10.0
    const val H_BOTTOM = 6.0
    val copperThickness = doubleArrayOf(35e-6, 17.5e-6, 17.5e-6, 35e-6)
    val dielectricThickness = doubleArrayOf(0.2e-3, 1.065e-3, 0.2e-3)
    val singleViaBarrelArea: Float = (PI * (0.175e-3 * 0.175e-3 - 0.15e-3 * 0.15e-3)).toFloat()

    class PowerSource(val x0: Int, val y0: Int, val size: Int, val watts: Float)

    val realisticSources = listOf(
        PowerSource(30, 30, 4, 1.2f),
        PowerSource(10, 44, 3, 0.4f),
        PowerSource(48, 18, 2, 0.25f),
    )

    fun realistic(sources: List<PowerSource> = emptyList()): ThermalProblem {
        val random = Random(20261202)
        val cells = SIDE * SIDE
        val fill = Array(4) { layer ->
            FloatArray(cells) {
                if (layer == 1 || layer == 2) 0.8f + 0.2f * random.nextFloat()
                else if (random.nextFloat() < 0.4f) 0f else random.nextFloat() * 0.7f
            }
        }
        val inside = BooleanArray(cells) { true }
        drillHole(inside, 6, 6, 2)
        drillHole(inside, 57, 57, 2)
        for (j in 0 until 8) for (i in 56 until SIDE) inside[i + j * SIDE] = false
        val vias = FloatArray(cells) { cell ->
            if (inside[cell] && random.nextFloat() < 0.03f) singleViaBarrelArea * (1 + random.nextInt(2)) else 0f
        }
        return problem(fill, inside, vias, powerFrom(sources))
    }

    fun powerFrom(sources: List<PowerSource>): Array<FloatArray> {
        val power = Array(4) { FloatArray(SIDE * SIDE) }
        for (source in sources) {
            val perCell = source.watts / (source.size * source.size)
            for (j in source.y0 until source.y0 + source.size) {
                for (i in source.x0 until source.x0 + source.size) power[0][i + j * SIDE] += perCell
            }
        }
        return power
    }

    fun problem(
        fill: Array<FloatArray>,
        inside: BooleanArray,
        vias: FloatArray,
        power: Array<FloatArray>,
    ) = ThermalProblem(
        nx = SIDE, ny = SIDE, cellX = CELL_M, cellY = CELL_M,
        copperThickness = copperThickness, dielectricThickness = dielectricThickness,
        copperFill = fill, inside = inside, viaBarrelArea = vias, power = power,
        ambientC = AMBIENT_C, hTop = H_TOP, hBottom = H_BOTTOM,
    )

    fun drillHole(inside: BooleanArray, cx: Int, cy: Int, radius: Int) {
        for (j in cy - radius..cy + radius) {
            for (i in cx - radius..cx + radius) {
                val dx = i - cx
                val dy = j - cy
                if (dx * dx + dy * dy <= radius * radius) inside[i + j * SIDE] = false
            }
        }
    }
}
