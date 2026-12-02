package com.tracelab.app.scene

import com.tracelab.engine.board.Board
import com.tracelab.engine.geom.Polygon
import com.tracelab.engine.geom.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class TessellatorTest {
    private fun area(t: Triangles): Double {
        var sum = 0.0
        for (k in 0 until t.vertexCount / 3) {
            val (ax, ay) = t.x(3 * k).toDouble() to t.y(3 * k).toDouble()
            val (bx, by) = t.x(3 * k + 1).toDouble() to t.y(3 * k + 1).toDouble()
            val (cx, cy) = t.x(3 * k + 2).toDouble() to t.y(3 * k + 2).toDouble()
            sum += abs((bx - ax) * (cy - ay) - (by - ay) * (cx - ax)) / 2
        }
        return sum
    }

    @Test
    fun realZoneFillsTriangulateToTheirExactArea() {
        val boards = File(System.getProperty("tracelab.boards") ?: error("tracelab.boards is not set"))
        val board = Board.parse(File(boards, "esp32-fc-rev2/derived/cosmetic/flight_controller_rev2.kicad_pcb").readText())
        val started = System.nanoTime()
        var polygons = 0
        for (z in board.zones) for ((_, fills) in z.fills) for (poly in fills) {
            val t = Triangles()
            Tessellator.polygon(t, poly.points)
            assertEquals("fill with ${poly.points.size} points", Polygon(poly.points).area(), area(t), Polygon(poly.points).area() * 2e-3 + 1e-3)
            polygons++
        }
        val millis = (System.nanoTime() - started) / 1e6
        assertTrue(polygons > 0)
        assertTrue("tessellation took $millis ms", millis < 3000)
    }

    @Test
    fun capsuleCoversRectangleAndRoundEnds() {
        val t = Triangles()
        Tessellator.capsule(t, Vec2(0.0, 0.0), Vec2(10.0, 0.0), 0.5)
        assertEquals(10.0 * 1.0 + Math.PI * 0.25, area(t), 0.02)
    }
}
