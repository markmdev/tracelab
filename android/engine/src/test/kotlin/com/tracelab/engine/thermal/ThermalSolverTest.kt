package com.tracelab.engine.thermal

import com.tracelab.engine.thermal.ThermalFixtures.AMBIENT_C
import com.tracelab.engine.thermal.ThermalFixtures.H_BOTTOM
import com.tracelab.engine.thermal.ThermalFixtures.H_TOP
import com.tracelab.engine.thermal.ThermalFixtures.SIDE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

class ThermalSolverTest {

    @Test
    fun zeroPowerLeavesEveryInsideNodeAtAmbient() {
        val problem = ThermalFixtures.realistic()
        val hotStart = ThermalSolver().solve(problem.withPower(ThermalFixtures.powerFrom(ThermalFixtures.realisticSources)))

        val solution = ThermalSolver().solve(problem, warmStart = hotStart)

        assertTrue(solution.converged)
        assertEquals(0.0, solution.powerImbalance, 0.0)
        var worst = 0.0
        for (k in 0 until problem.layers) {
            for (cell in 0 until problem.cellCount) {
                if (problem.inside[cell]) worst = max(worst, abs(solution.temperatureC[k][cell] - AMBIENT_C))
            }
        }
        println("zero power: worst |T - ambient| = $worst C, iterations = ${solution.iterations}")
        assertTrue("worst deviation $worst C", worst <= 0.10)
    }

    @Test
    fun uniformSlabMatchesOneDimensionalResistorNetwork() {
        val nx = 45
        val ny = 29
        val cellX = 1.2e-3
        val cellY = 0.8e-3
        val cells = nx * ny
        val totalPowerW = 0.5
        val power = Array(4) { FloatArray(cells) }
        power[0].fill((totalPowerW / cells).toFloat())
        val problem = ThermalProblem(
            nx = nx, ny = ny, cellX = cellX, cellY = cellY,
            copperThickness = ThermalFixtures.copperThickness,
            dielectricThickness = ThermalFixtures.dielectricThickness,
            copperFill = Array(4) { FloatArray(cells) { 0.6f } },
            inside = BooleanArray(cells) { true },
            viaBarrelArea = FloatArray(cells),
            power = power,
            ambientC = AMBIENT_C, hTop = H_TOP, hBottom = H_BOTTOM,
        )

        val solution = ThermalSolver().solve(problem)

        val heatFlux = power[0][0].toDouble() / (cellX * cellY)
        val throughResistancePerArea = ThermalFixtures.dielectricThickness.sumOf { it / problem.kDielectricThrough }
        val bottomPathResistance = throughResistancePerArea + 1.0 / H_BOTTOM
        val expectedTopRise = heatFlux / (H_TOP + 1.0 / bottomPathResistance)

        var worstError = 0.0
        for (cell in 0 until cells) {
            val rise = solution.temperatureC[0][cell] - AMBIENT_C
            worstError = max(worstError, abs(rise - expectedTopRise) / expectedTopRise)
        }
        println(
            "uniform slab ${nx}x$ny: expected top rise $expectedTopRise C, solver ${solution.peakRiseC(AMBIENT_C)} C, " +
                "worst relative error $worstError, iterations ${solution.iterations}, residual ${solution.relativeResidual}",
        )
        assertTrue(solution.converged)
        assertTrue("relative error $worstError", worstError <= 0.02)
    }

    @Test
    fun fourLayerViaFieldMatchesIndependentSorReference() {
        val problem = viaFieldProblem()

        val solution = ThermalSolver().solve(problem)
        val reference = SorReference(problem).solve(relativeTolerance = 1e-11)

        val solverPeakRise = solution.peakRiseC(AMBIENT_C)
        val referencePeakRise = reference.peakRiseC
        val peakError = abs(solverPeakRise - referencePeakRise) / referencePeakRise
        println(
            "via field: solver peak rise $solverPeakRise C, SOR reference $referencePeakRise C " +
                "(${reference.sweeps} sweeps), relative error $peakError, iterations ${solution.iterations}, " +
                "residual ${solution.relativeResidual}, imbalance ${solution.powerImbalance}",
        )
        assertTrue(solution.converged)
        assertTrue("peak error $peakError", peakError <= 0.05)
        assertTrue("power imbalance ${solution.powerImbalance}", solution.powerImbalance <= 0.01)
        assertTrue("relative residual ${solution.relativeResidual}", solution.relativeResidual <= 0.01)
    }

    @Test
    fun warmStartAfterSmallPowerChangeNeedsFewerIterations() {
        val sources = ThermalFixtures.realisticSources
        val problem = ThermalFixtures.realistic(sources)
        val solver = ThermalSolver()
        val system = ThermalSystem(problem)
        val first = solver.solve(system, problem.power)
        val nudged = sources.mapIndexed { index, source ->
            if (index == 0) ThermalFixtures.PowerSource(source.x0, source.y0, source.size, source.watts * 1.05f) else source
        }
        val nudgedPower = ThermalFixtures.powerFrom(nudged)

        val cold = solver.solve(system, nudgedPower)
        val warm = solver.solve(system, nudgedPower, warmStart = first)

        println("warm start: cold ${cold.iterations} iterations, warm ${warm.iterations} iterations")
        assertTrue(cold.converged && warm.converged)
        assertTrue("warm ${warm.iterations} vs cold ${cold.iterations}", warm.iterations < cold.iterations)
        assertEquals(cold.peakC(), warm.peakC(), 1e-3)
    }

    private fun viaFieldProblem(): ThermalProblem {
        val cells = SIDE * SIDE
        val fill = Array(4) { FloatArray(cells) }
        fill[1].fill(1f)
        fill[2].fill(1f)
        for (j in 0 until SIDE) {
            for (i in 0 until SIDE) {
                if (j % 8 == 3) fill[0][i + j * SIDE] = 0.5f
                if (i % 8 == 5) fill[3][i + j * SIDE] = 0.5f
            }
        }
        val hotspot = 28 until 34
        for (j in hotspot) for (i in hotspot) fill[0][i + j * SIDE] = 1f
        val inside = BooleanArray(cells) { true }
        ThermalFixtures.drillHole(inside, 10, 52, 2)
        val vias = FloatArray(cells)
        for (j in 29 until 33) for (i in 29 until 33) vias[i + j * SIDE] = ThermalFixtures.singleViaBarrelArea
        val power = Array(4) { FloatArray(cells) }
        for (j in 30 until 32) for (i in 30 until 32) power[0][i + j * SIDE] = 0.25f
        return ThermalFixtures.problem(fill, inside, vias, power)
    }

    private class SorReference(private val problem: ThermalProblem) {
        class Result(val peakRiseC: Double, val sweeps: Int)

        private val nx = problem.nx
        private val ny = problem.ny
        private val layers = problem.layers
        private val toEast = Array(layers) { DoubleArray(nx * ny) }
        private val toNorth = Array(layers) { DoubleArray(nx * ny) }
        private val toBelow = Array(layers) { DoubleArray(nx * ny) }
        private val toAmbient = Array(layers) { DoubleArray(nx * ny) }
        private val rise = Array(layers) { DoubleArray(nx * ny) }

        init {
            val area = problem.cellX * problem.cellY
            for (k in 0 until layers) {
                val halfDielectric = 0.5 * ((problem.dielectricThickness.getOrNull(k - 1) ?: 0.0) +
                    (problem.dielectricThickness.getOrNull(k) ?: 0.0))
                fun sheet(cell: Int) =
                    problem.kCopper * problem.copperThickness[k] * problem.copperFill[k][cell] +
                        problem.kDielectricInPlane * halfDielectric
                for (j in 0 until ny) {
                    for (i in 0 until nx) {
                        val c = i + j * nx
                        if (!problem.inside[c]) continue
                        if (i + 1 < nx && problem.inside[c + 1]) {
                            val halfA = 0.5 * problem.cellX / (sheet(c) * problem.cellY)
                            val halfB = 0.5 * problem.cellX / (sheet(c + 1) * problem.cellY)
                            toEast[k][c] = 1.0 / (halfA + halfB)
                        }
                        if (j + 1 < ny && problem.inside[c + nx]) {
                            val halfA = 0.5 * problem.cellY / (sheet(c) * problem.cellX)
                            val halfB = 0.5 * problem.cellY / (sheet(c + nx) * problem.cellX)
                            toNorth[k][c] = 1.0 / (halfA + halfB)
                        }
                        if (k + 1 < layers) {
                            val t = problem.dielectricThickness[k]
                            toBelow[k][c] = problem.kDielectricThrough * area / t +
                                problem.kCopper * problem.viaBarrelArea[c] / t
                        }
                        if (k == 0) toAmbient[k][c] = problem.hTop * area
                        if (k == layers - 1) toAmbient[k][c] = problem.hBottom * area
                    }
                }
            }
        }

        fun solve(relativeTolerance: Double): Result {
            val omega = 1.97
            val powerNorm = sqrt(problem.power.sumOf { layer -> layer.sumOf { it.toDouble() * it } })
            var sweeps = 0
            while (true) {
                for (k in 0 until layers) {
                    for (c in 0 until nx * ny) {
                        if (!problem.inside[c]) continue
                        val (conductance, weighted) = neighbourSums(k, c)
                        val target = (problem.power[k][c] + weighted) / (conductance + toAmbient[k][c])
                        rise[k][c] += omega * (target - rise[k][c])
                    }
                }
                sweeps++
                if (sweeps % 200 == 0 && residualNorm() <= relativeTolerance * powerNorm) break
                check(sweeps < 400_000) { "SOR reference did not converge" }
            }
            var peak = Double.NEGATIVE_INFINITY
            for (k in 0 until layers) for (c in 0 until nx * ny) if (problem.inside[c]) peak = max(peak, rise[k][c])
            return Result(peak, sweeps)
        }

        private fun residualNorm(): Double {
            var squared = 0.0
            for (k in 0 until layers) {
                for (c in 0 until nx * ny) {
                    if (!problem.inside[c]) continue
                    val (conductance, weighted) = neighbourSums(k, c)
                    val r = problem.power[k][c] + weighted - (conductance + toAmbient[k][c]) * rise[k][c]
                    squared += r * r
                }
            }
            return sqrt(squared)
        }

        private fun neighbourSums(k: Int, c: Int): Pair<Double, Double> {
            var conductance = 0.0
            var weighted = 0.0
            fun link(g: Double, neighbourRise: Double) {
                conductance += g
                weighted += g * neighbourRise
            }
            val i = c % nx
            val j = c / nx
            if (i + 1 < nx) link(toEast[k][c], rise[k][c + 1])
            if (i > 0) link(toEast[k][c - 1], rise[k][c - 1])
            if (j + 1 < ny) link(toNorth[k][c], rise[k][c + nx])
            if (j > 0) link(toNorth[k][c - nx], rise[k][c - nx])
            if (k + 1 < layers) link(toBelow[k][c], rise[k + 1][c])
            if (k > 0) link(toBelow[k - 1][c], rise[k - 1][c])
            return conductance to weighted
        }
    }
}
