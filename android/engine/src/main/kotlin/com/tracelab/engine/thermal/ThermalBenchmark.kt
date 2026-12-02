package com.tracelab.engine.thermal

import java.util.Locale
import kotlin.math.ceil

class BenchmarkResult(
    val millis: DoubleArray,
    val iterations: IntArray,
    val relativeResiduals: DoubleArray,
    val powerImbalances: DoubleArray,
    val converged: BooleanArray,
    val systemBuildMillis: Double,
    val coldSolveMillis: Double,
    val coldSolveIterations: Int,
    val warmStartedFromPreviousRun: Boolean,
) {
    val runs: Int get() = millis.size
    val p50Millis: Double get() = percentile(0.50)
    val p95Millis: Double get() = percentile(0.95)
    val maxMillis: Double get() = millis.maxOrNull() ?: Double.NaN
    val allConverged: Boolean get() = converged.all { it }

    fun percentile(fraction: Double): Double {
        val sorted = millis.sortedArray()
        val rank = ceil(fraction * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    fun toCsv(): String = buildString {
        append("run,millis,iterations,relative_residual,power_imbalance,converged\n")
        for (run in 0 until runs) {
            append(
                String.format(
                    Locale.ROOT, "%d,%.4f,%d,%.3e,%.3e,%b\n",
                    run, millis[run], iterations[run], relativeResiduals[run], powerImbalances[run], converged[run],
                ),
            )
        }
    }
}

object ThermalBenchmark {
    fun run(
        problem: ThermalProblem,
        warmups: Int,
        runs: Int,
        powerForRun: (Int) -> Array<FloatArray>,
        solver: ThermalSolver = ThermalSolver(),
    ): BenchmarkResult {
        require(warmups >= 0 && runs > 0) { "need warmups >= 0 and runs > 0, got $warmups and $runs" }
        val buildStart = System.nanoTime()
        val system = ThermalSystem(problem)
        val buildMillis = elapsedMillis(buildStart)

        val coldStart = System.nanoTime()
        var previous = solver.solve(system, problem.power)
        val coldMillis = elapsedMillis(coldStart)
        val coldIterations = previous.iterations

        for (warmup in 0 until warmups) {
            previous = solver.solve(system, powerForRun(warmup), previous)
        }

        val millis = DoubleArray(runs)
        val iterations = IntArray(runs)
        val residuals = DoubleArray(runs)
        val imbalances = DoubleArray(runs)
        val converged = BooleanArray(runs)
        for (run in 0 until runs) {
            val power = powerForRun(warmups + run)
            val start = System.nanoTime()
            val solution = solver.solve(system, power, previous)
            millis[run] = elapsedMillis(start)
            iterations[run] = solution.iterations
            residuals[run] = solution.relativeResidual
            imbalances[run] = solution.powerImbalance
            converged[run] = solution.converged
            previous = solution
        }
        return BenchmarkResult(
            millis, iterations, residuals, imbalances, converged,
            systemBuildMillis = buildMillis,
            coldSolveMillis = coldMillis,
            coldSolveIterations = coldIterations,
            warmStartedFromPreviousRun = true,
        )
    }

    private fun elapsedMillis(startNanos: Long): Double = (System.nanoTime() - startNanos) / 1e6
}
