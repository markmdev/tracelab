package com.tracelab.engine.pipeline

import com.tracelab.engine.Fixtures
import com.tracelab.engine.board.Board
import com.tracelab.engine.geom.Vec2
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.mech.Footprint2D
import com.tracelab.engine.mech.Planar
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.scenario.BoardSpec
import com.tracelab.engine.scenario.Boards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class FitSectionsTest {
    private fun board(spec: BoardSpec): Board = Board.parse(File(Fixtures.boardsDir, "${spec.workingDir}/${spec.stem}.kicad_pcb").readText())

    private fun enclosure(spec: BoardSpec, lid: String): Enclosure {
        val b = board(spec)
        val rules = BoardFiles.rules(File(Fixtures.boardsDir, "${spec.workingDir}/${spec.stem}.kicad_pro").readText(), b)
        return RepairVerifier(spec, b, rules, spec.lid(lid)).scenario.enclosure
    }

    private fun distance(p: Vec2, plan: Footprint2D) = Planar.distance(Footprint2D.Circle(p, 0.0), plan)

    private fun solidAt(e: Enclosure, x: Double, y: Double, aboveBoard: Double): String? =
        e.all.firstOrNull { distance(Vec2(x, y), it.plan) < 0 && e.boardTop + aboveBoard > it.zMin && e.boardTop + aboveBoard < it.zMax }?.id

    @Test
    fun thePublishedSectionGeometryIsWhatTheEngineDerivesFromTheBoards() {
        val published = File(Fixtures.boardsDir.parentFile, "bench/fit-sections.json").readText()
        assertEquals(published, FitSections.write(Fixtures.boardsDir))
    }

    @Test
    fun theEnclosureHasAnOpeningABossAndAPlateWhereTheSectionsCutIt() {
        val ice = enclosure(Boards.PICO_ICE, "A")
        for (y in listOf(101.582671, 101.7)) assertEquals("pico-ice x 79 y $y", null, solidAt(ice, 79.0, y, 5.0))
        val fc = enclosure(Boards.FLIGHT_CONTROLLER, "B")
        for (x in listOf(207.575, 208.4)) assertEquals("flight controller x $x y 98.2", "lid boss H3", solidAt(fc, x, 98.2, 8.0))
        val leds = enclosure(Boards.WS2812_CONTROLLER, "A")
        for (x in listOf(122.53, 122.5)) assertEquals("WS2812 x $x y 75", "lid plate 0", solidAt(leds, x, 75.0, 17.0))
    }

    @Test
    fun aSolidIsInTheSectionExactlyWhereTheEngineSaysItIsSolid() {
        var compared = 0
        for (spec in Boards.ALL) for (lid in spec.lids) {
            val e = enclosure(spec, lid.id)
            for (axis in listOf("x", "y")) {
                val (crossLo, crossHi) = if (axis == "x") e.outer.minY to e.outer.maxY else e.outer.minX to e.outer.maxX
                val (lo, hi) = if (axis == "x") e.outer.minX to e.outer.maxX else e.outer.minY to e.outer.maxY
                for (i in 1 until 12) {
                    val at = crossLo + (crossHi - crossLo) * i / 12 + 0.0137
                    for (solid in e.all) {
                        val chord = FitSections.chord(solid.plan, axis, at)
                        var along = lo - 1
                        while (along < hi + 1) {
                            val d = distance(if (axis == "x") Vec2(along, at) else Vec2(at, along), solid.plan)
                            if (abs(d) > 1e-6) {
                                assertEquals("${spec.id} lid ${lid.id} ${solid.id} at $axis $along, cut $at", d < 0, chord != null && along > chord.first && along < chord.second)
                                compared++
                            }
                            along += 0.173
                        }
                    }
                }
            }
        }
        assertTrue("only $compared points compared", compared > 100_000)
    }

    @Test
    fun theInnerCopperSitsWhereTheBoardsStackPutsIt() {
        fun centres(spec: BoardSpec) = (FitSections.board(spec, Fixtures.boardsDir)["copper"] as List<*>).map { it as Map<*, *> }
            .associate { it["layer"] to Math.round(((it["topBelowSurfaceMm"] as Double) + (it["thicknessMm"] as Double) / 2) * 10000) / 10000.0 }
        assertEquals(mapOf("F.Cu" to 0.0275, "In1.Cu" to 0.1625, "In2.Cu" to 1.4375, "B.Cu" to 1.5725), centres(Boards.FLIGHT_CONTROLLER))
        assertEquals(mapOf("F.Cu" to 0.0275, "In1.Cu" to 0.152, "In2.Cu" to 1.4322, "B.Cu" to 1.5567), centres(Boards.PICO_ICE))
        assertEquals(listOf("F.Cu", "B.Cu"), centres(Boards.WS2812_CONTROLLER).keys.toList())
    }
}
