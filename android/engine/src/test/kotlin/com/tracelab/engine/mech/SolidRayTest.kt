package com.tracelab.engine.mech

import com.tracelab.engine.Fixtures
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.scenario.BoardScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class SolidRayTest {
    private val scenario = BoardScenario(Fixtures.spec, Fixtures.upstream, Fixtures.rules, Fixtures.lidA)
    private val enc = scenario.enclosure
    private val top = enc.boardTop

    @Test
    fun bvhQueryMatchesBruteForce() {
        val bvh = SolidBvh(enc.all)
        val rnd = Random(7)
        val o = enc.outer
        repeat(500) {
            val x = o.minX + rnd.nextDouble() * o.width
            val y = o.minY + rnd.nextDouble() * o.height
            val r = Rect(x, y, x + rnd.nextDouble() * 8, y + rnd.nextDouble() * 8)
            assertEquals(enc.all.filter { it.bounds.intersects(r) }.map { it.id }.toSet(), bvh.query(r).map { it.id }.toSet())
        }
    }

    private fun up(x: Double, y: Double) = RayCast.nearest(Ray3(x, y, top, 0.0, 0.0, 1.0), enc.lid)

    @Test
    fun probeRaysMatchEnclosureGeometry() {
        val c3 = scenario.footprint.at
        val ribY = Fixtures.lidA.ribCenterY
        val antenna = enc.rfWindow!!
        val xt30 = enc.lidOpenings.single()
        val hole = Fixtures.upstream.footprints.filter { it.lib.startsWith("MountingHole") }.minBy { it.ref }.at
        val probes = listOf(
            Triple("south half of C3 up to rib A", up(c3.x, c3.y + 2.0), 4.6),
            Triple("rib centreline up", up(205.0, ribY), 4.6),
            Triple("rib north edge up", up(205.0, ribY - 0.999), 4.6),
            Triple("just north of rib up to plate", up(205.0, ribY - 1.001), Fixtures.spec.enclosure.internalHeight),
            Triple("left of rib start up to plate", up(200.9, ribY), Fixtures.spec.enclosure.internalHeight),
            Triple("board middle up to plate", up(170.0, 75.0), Fixtures.spec.enclosure.internalHeight),
            Triple("mounting boss starts at board top", up(hole.x, hole.y), 0.0),
        )
        for ((label, hit, z) in probes) assertEquals(label, z, hit!!.second, 1e-9)
        assertNull("RF window is open to the sky", up(antenna.center.x, antenna.center.y))
        assertNull("XT30 opening is open to the sky", up(xt30.center.x, xt30.center.y))
        val east = RayCast.nearest(Ray3(c3.x, c3.y, top + 8.0, 1.0, 0.0, 0.0), enc.lid)!!
        assertEquals("east wall from C3 at z+8", enc.inner.maxX - c3.x, east.second, 1e-9)
        val below = RayCast.nearest(Ray3(c3.x, c3.y, 0.0, 0.0, 0.0, -1.0), enc.base)!!
        assertEquals("floor below board", Enclosure.STANDOFF, below.second, 1e-9)
        val diag = RayCast.nearest(Ray3(205.0, ribY + 5.0, top, 0.0, -1.0, 1.0), enc.lid)!!
        assertEquals("45° ray from south meets rib underside", SolidKind.LID_RIB, diag.first.kind)
        assertEquals(4.6, diag.second, 1e-9)
    }
}
