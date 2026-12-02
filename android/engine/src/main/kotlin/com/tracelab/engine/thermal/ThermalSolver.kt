package com.tracelab.engine.thermal

import kotlin.math.abs
import kotlin.math.sqrt

class ThermalSolver(val tolerance: Double = 1e-6, val maxIterations: Int = 5000) {

    fun solve(problem: ThermalProblem, warmStart: ThermalSolution? = null): ThermalSolution =
        solve(ThermalSystem(problem), problem.power, warmStart)

    fun solve(system: ThermalSystem, power: Array<FloatArray>, warmStart: ThermalSolution? = null): ThermalSolution {
        system.loadPower(power)
        val b = system.rhs
        val x = system.rise
        val r = system.residual
        val z = system.preconditioned
        val p = system.direction
        val q = system.operatorTimesDirection

        x.fill(0.0)
        val rhsNorm = norm(b)
        if (rhsNorm == 0.0) return finish(system, iterations = 0, relativeResidual = 0.0)
        if (warmStart != null) system.loadWarmStart(warmStart)

        val target = tolerance * rhsNorm
        system.computeResidual(x, r)
        var residualNorm = norm(r)
        var iterations = 0
        var rz = 0.0
        var restart = true
        while (residualNorm > target && iterations < maxIterations) {
            system.precondition(r, z)
            if (restart) {
                rz = dot(r, z)
                z.copyInto(p)
                restart = false
            } else {
                val rzNext = dot(r, z)
                val beta = rzNext / rz
                rz = rzNext
                for (n in p.indices) p[n] = z[n] + beta * p[n]
            }
            system.applyOperator(p, q)
            val alpha = rz / dot(p, q)
            var squared = 0.0
            for (n in x.indices) {
                x[n] += alpha * p[n]
                val updated = r[n] - alpha * q[n]
                r[n] = updated
                squared += updated * updated
            }
            residualNorm = sqrt(squared)
            iterations++
            if (residualNorm <= target) {
                system.computeResidual(x, r)
                residualNorm = norm(r)
                restart = true
            }
        }
        system.computeResidual(x, r)
        return finish(system, iterations, norm(r) / rhsNorm)
    }

    private fun finish(system: ThermalSystem, iterations: Int, relativeResidual: Double): ThermalSolution {
        val inputPower = system.rhs.sum()
        val convectedPower = system.convectedPower(system.rise)
        val imbalance = if (inputPower == 0.0) 0.0 else abs(inputPower - convectedPower) / abs(inputPower)
        return ThermalSolution(
            temperatureC = system.temperatures(system.rise),
            iterations = iterations,
            relativeResidual = relativeResidual,
            powerImbalance = imbalance,
            converged = relativeResidual <= tolerance,
            inputPowerW = inputPower,
            convectedPowerW = convectedPower,
        )
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double {
        var sum = 0.0
        for (n in a.indices) sum += a[n] * b[n]
        return sum
    }

    private fun norm(a: DoubleArray): Double = sqrt(dot(a, a))
}
