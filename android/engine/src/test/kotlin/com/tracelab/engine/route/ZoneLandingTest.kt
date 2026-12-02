package com.tracelab.engine.route

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.scenario.Pose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoneLandingTest {
    private val rules = DesignRules(defaultClearance = 0.2, netClearance = emptyMap(), copperEdgeClearance = 0.3, holeClearance = 0.25, minTrackWidth = 0.15)

    private fun xy(vararg c: Double) = c.toList().chunked(2).joinToString(" ") { (x, y) -> "(xy $x $y)" }

    private fun pad(number: String, x: Double, y: Double, net: Int, size: Double = 1.0) =
        """(pad "$number" smd rect (at $x $y) (size $size $size) (layers "F.Cu" "F.Paste" "F.Mask") ${if (net == 0) "" else "(net $net \"${NETS[net]}\")"})"""

    private fun footprint(ref: String, x: Double, y: Double, vararg pads: String) =
        """(footprint "Fixture:$ref" (layer "F.Cu") (uuid "fp-$ref") (at $x $y) (property "Reference" "$ref" (at 0 0) (layer "F.SilkS") (uuid "ref-$ref")) ${pads.joinToString(" ")})"""

    private fun gnd(outline: String, vararg fills: String) =
        """(zone (net 1) (net_name "GND") (layer "F.Cu") (uuid "zone-gnd") (connect_pads (clearance 0.3)) (min_thickness 0.25) (fill yes (thermal_gap 0.5) (thermal_bridge_width 0.5)) (polygon (pts $outline)) ${fills.joinToString(" ") { "(filled_polygon (layer \"F.Cu\") (pts $it))" }})"""

    private fun pourKeepout(outline: String) =
        """(zone (net 0) (net_name "") (layer "F.Cu") (uuid "zone-keepout") (keepout (tracks allowed) (vias allowed) (pads allowed) (copperpour not_allowed) (footprints allowed)) (polygon (pts $outline)))"""

    private fun board(vararg items: String) = Board.parse(
        """(kicad_pcb (version 20240108) (generator "pcbnew") (generator_version "8.0") (general (thickness 1.6))
            (layers (0 "F.Cu" signal) (31 "B.Cu" signal) (44 "Edge.Cuts" user))
            (net 0 "") (net 1 "GND") (net 2 "SIG")
            (gr_rect (start 0 0) (end 40 32) (layer "Edge.Cuts") (uuid "edge"))
            ${items.joinToString("\n")})""",
    )

    private fun movingPart(x: Double, y: Double, gnd: Boolean = true) =
        footprint("R1", x, y, pad("1", 0.0, -1.0, 2), pad("2", 0.0, 1.0, if (gnd) 1 else 0))

    private val sigToJ1 = """(segment (start 10 15) (end 10 8) (width 0.25) (layer "F.Cu") (net 2) (uuid "sig"))"""
    private val j1 = footprint("J1", 10.0, 8.0, pad("1", 0.0, 0.0, 2))
    private val j2 = footprint("J2", 24.0, 24.0, pad("1", 0.0, 0.0, 1))

    private fun reroute(board: Board, x: Double, y: Double) = Rerouter(board, rules).reroute("R1", Pose(x, y, 0.0))

    @Test
    fun pourOnlyPadMovedIntoAPourKeepoutInsideTheZoneOutlineIsRejected() {
        val b = board(
            movingPart(10.0, 16.0), j1, j2, sigToJ1,
            gnd(xy(5.0, 16.0, 30.0, 16.0, 30.0, 28.0, 5.0, 28.0), xy(5.0, 16.0, 12.0, 16.0, 12.0, 19.0, 16.0, 19.0, 16.0, 16.0, 30.0, 16.0, 30.0, 28.0, 5.0, 28.0)),
            pourKeepout(xy(12.0, 16.0, 16.0, 16.0, 16.0, 19.0, 12.0, 19.0)),
        )
        val onPour = reroute(b, 9.6, 16.0)
        assertTrue(onPour.failures.toString() + onPour.violations, onPour.ok)
        assertEquals(listOf("R1.2"), onPour.zonePads)

        val inKeepout = reroute(b, 14.0, 16.0)
        assertEquals(emptyList<String>(), inKeepout.violations)
        assertFalse(inKeepout.ok)
        assertEquals(emptyList<String>(), inKeepout.zonePads)
        assertEquals(listOf(Landing.DETACHED), inKeepout.zoneLandings.map { it.landing })
    }

    @Test
    fun pourOnlyPadMovedOntoAnotherIslandIsRejectedEvenWhenTheGroupCountStaysTheSame() {
        val b = board(
            movingPart(10.0, 16.0), j1, j2, sigToJ1,
            footprint("J3", 14.0, 18.2, pad("1", 0.0, 0.0, 1, size = 0.6)),
            gnd(
                xy(5.0, 16.0, 30.0, 16.0, 30.0, 28.0, 5.0, 28.0),
                xy(5.0, 16.0, 12.0, 16.0, 12.0, 19.0, 16.0, 19.0, 16.0, 16.0, 30.0, 16.0, 30.0, 28.0, 5.0, 28.0),
                xy(12.6, 16.2, 15.4, 16.2, 15.4, 18.6, 12.6, 18.6),
            ),
        )
        val moved = reroute(b, 14.0, 16.0)
        assertEquals(emptyList<String>(), moved.violations)
        assertFalse(moved.ok)
        assertEquals(listOf(Landing.DETACHED), moved.zoneLandings.map { it.landing })
    }

    @Test
    fun pourOnlyPadLeftInsideItsOldThermalReliefNeedsAKicadRefill() {
        val relief = xy(5.0, 16.0, 9.0, 16.0, 9.0, 18.0, 9.75, 18.0, 9.75, 17.3, 10.25, 17.3, 10.25, 18.0, 11.0, 18.0, 11.0, 16.0, 30.0, 16.0, 30.0, 28.0, 5.0, 28.0)
        val b = board(movingPart(10.0, 16.0), j1, j2, sigToJ1, gnd(xy(5.0, 16.0, 30.0, 16.0, 30.0, 28.0, 5.0, 28.0), relief))
        assertTrue(reroute(b, 10.0, 16.1).ok)

        val inRelief = reroute(b, 10.0, 15.6)
        assertEquals(emptyList<String>(), inRelief.violations)
        assertFalse(inRelief.ok)
        assertEquals(listOf(Landing.NEEDS_REFILL), inRelief.zoneLandings.map { it.landing })
    }

    @Test
    fun slimNeckLeftBesideNewForeignCopperCountsAsASplitPour() {
        val lobes = xy(12.0, 10.0, 20.0, 10.0, 20.0, 14.5, 22.0, 14.5, 22.0, 10.0, 30.0, 10.0, 30.0, 20.0, 22.0, 20.0, 22.0, 15.5, 20.0, 15.5, 20.0, 20.0, 12.0, 20.0)
        val b = board(
            footprint("R1", 21.0, 22.5, pad("1", 0.0, -1.0, 2), pad("2", 0.0, 1.0, 0)),
            footprint("J1", 21.0, 27.0, pad("1", 0.0, 0.0, 2)),
            footprint("J2", 15.0, 12.0, pad("1", 0.0, 0.0, 1)),
            footprint("J3", 27.0, 12.0, pad("1", 0.0, 0.0, 1)),
            """(segment (start 21 21.5) (end 21 27) (width 0.25) (layer "F.Cu") (net 2) (uuid "sig"))""",
            gnd(xy(11.0, 9.0, 31.0, 9.0, 31.0, 21.0, 11.0, 21.0), lobes),
        )
        assertTrue(reroute(b, 21.0, 17.5).ok)

        val beside = reroute(b, 21.0, 16.5)
        assertFalse(beside.ok)
        assertEquals(listOf(Violation.POUR_SPLIT), beside.violations.map { it.rule })
    }

    companion object {
        private val NETS = mapOf(1 to "GND", 2 to "SIG")
    }
}
