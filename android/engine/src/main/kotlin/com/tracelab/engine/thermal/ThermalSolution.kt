package com.tracelab.engine.thermal

class ThermalSolution(
    val temperatureC: Array<DoubleArray>,
    val iterations: Int,
    val relativeResidual: Double,
    val powerImbalance: Double,
    val converged: Boolean,
    val inputPowerW: Double,
    val convectedPowerW: Double,
) {
    fun peakC(): Double {
        var peak = Double.NEGATIVE_INFINITY
        for (layer in temperatureC) {
            for (t in layer) {
                if (t > peak) peak = t
            }
        }
        return peak
    }

    fun peakRiseC(ambientC: Double): Double = peakC() - ambientC
}
