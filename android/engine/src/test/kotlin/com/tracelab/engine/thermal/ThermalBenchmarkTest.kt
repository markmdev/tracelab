package com.tracelab.engine.thermal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalBenchmarkTest {

    @Test
    fun warmedSolvesOnSynthetic4x64x64BoardStayUnderBudget() {
        val sources = ThermalFixtures.realisticSources
        val problem = ThermalFixtures.realistic(sources)
        val runs = 40

        val result = ThermalBenchmark.run(problem, warmups = 20, runs = runs, powerForRun = { run ->
            val scale = 1f + 0.05f * (run % 7)
            ThermalFixtures.powerFrom(
                sources.mapIndexed { index, source ->
                    if (index == run % sources.size) {
                        ThermalFixtures.PowerSource(source.x0, source.y0, source.size, source.watts * scale)
                    } else {
                        source
                    }
                },
            )
        })

        println(result.toCsv())
        println(
            "benchmark 4x64x64: build ${"%.2f".format(result.systemBuildMillis)} ms, " +
                "cold ${"%.2f".format(result.coldSolveMillis)} ms (${result.coldSolveIterations} iterations), " +
                "warm p50 ${"%.3f".format(result.p50Millis)} ms, p95 ${"%.3f".format(result.p95Millis)} ms, " +
                "max ${"%.3f".format(result.maxMillis)} ms, iterations ${result.iterations.min()}..${result.iterations.max()}",
        )
        assertEquals(runs, result.runs)
        assertTrue(result.warmStartedFromPreviousRun)
        assertTrue("every timed run must converge", result.allConverged)
        assertTrue("p95 ${result.p95Millis} ms", result.p95Millis <= 120.0)
        assertTrue(result.toCsv().startsWith("run,millis,iterations,relative_residual,power_imbalance,converged\n"))
    }
}
