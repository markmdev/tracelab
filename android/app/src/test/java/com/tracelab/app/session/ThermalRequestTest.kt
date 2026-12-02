package com.tracelab.app.session

import com.tracelab.app.session.Workbench.Command
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ThermalRequestTest {
    @Test
    fun aLoadChangeHidesThePeakUntilItsOwnSolveArrives() {
        val t = TestBench()
        t.send(Command.Thermal(true))
        t.lanes.settle(t.lanes.heat)
        val low = t.state.thermal.peakRiseC
        assertNotNull(low)
        t.send(Command.LoadStep(0))
        assertEquals(0.5, t.state.thermal.amps, 0.0)
        assertNull(t.state.thermal.peakRiseC)
        t.lanes.settle(t.lanes.heat)
        assertEquals(36.7, t.state.thermal.peakRiseC!!, 0.05)
    }

    @Test
    fun rapidLoadChangesSettleOnTheLastLoadWithItsOwnPeak() {
        val t = TestBench()
        t.lanes.settle(t.lanes.heat)
        t.send(Command.LoadStep(0))
        t.send(Command.LoadStep(2))
        t.send(Command.LoadStep(0))
        t.lanes.heat.runAll()
        t.lanes.drainMain()
        assertEquals(0.5, t.state.thermal.amps, 0.0)
        assertEquals(36.7, t.state.thermal.peakRiseC!!, 0.05)
        t.send(Command.LoadStep(2))
        t.send(Command.SelectBoard(2))
        t.lanes.settle(t.lanes.loader, t.lanes.heat)
        assertEquals("ws2812-controller", t.state.spec.id)
        assertEquals(t.state.spec.load.default, t.state.thermal.amps, 0.0)
    }
}
