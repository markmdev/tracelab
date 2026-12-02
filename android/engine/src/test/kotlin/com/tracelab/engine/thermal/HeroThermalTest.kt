package com.tracelab.engine.thermal

import com.tracelab.engine.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeroThermalTest {
    private val model = BoardThermalModel.build(Fixtures.cosmetic)

    @Test
    fun realBoardLossesBalanceAndPeakRiseGrowsWithLoad() {
        val system = ThermalSystem(model.problem)
        val solver = ThermalSolver()
        val peaks = LoadCase.CASES.map { c ->
            val s = solver.solve(system, model.power(c))
            assertTrue(s.converged)
            assertTrue("imbalance ${s.powerImbalance}", s.powerImbalance < 1e-6)
            s.peakRiseC(c.ambientC)
        }
        assertEquals(peaks.sorted(), peaks)
        assertTrue(peaks.toString(), peaks.first() > 5.0)
    }

    @Test
    fun warmedSolvesOnRealBoardStayUnderBudget() {
        val bench = ThermalBenchmark.run(model.problem, warmups = 10, runs = 40, powerForRun = { k -> model.power(LoadCase.fiveVoltLoad(0.5 + (k % 11) * 0.1)) })
        assertEquals(40, bench.runs)
        assertTrue(bench.allConverged)
        assertTrue("p95 ${bench.p95Millis} ms", bench.p95Millis <= 120.0)
    }
}
