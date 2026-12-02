package com.tracelab.engine.board

import com.tracelab.engine.Fixtures
import com.tracelab.engine.sexpr.SDocument
import com.tracelab.engine.sexpr.TextPatch
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeroImportTest {
    private val board = Fixtures.upstream

    @Test
    fun pinnedBytesMatchUpstreamHash() {
        val sha = MessageDigest.getInstance("SHA-256").digest(Fixtures.upstreamBytes).joinToString("") { "%02x".format(it) }
        assertEquals("3037e55623d61e58d3b73a73d017a89485bbea39819eb76cae2fa8c66919d090", sha)
    }

    @Test
    fun rawImportMatchesUpstreamCounts() {
        val c = board.counts()
        assertEquals("20240108", board.version)
        assertEquals(65, c.footprints)
        assertEquals(993, c.segments)
        assertEquals(45, c.vias)
        assertEquals(listOf("F.Cu", "In1.Cu", "In2.Cu", "B.Cu"), board.copperLayers)
    }

    @Test
    fun realPartIdentitiesComeFromTheFile() {
        assertEquals("ESP32-WROOM-32E", board.footprint("U1").value)
        assertEquals("MP1584EN", board.footprint("U6").value)
        assertEquals("CH340C", board.footprint("U3").value)
        val c7 = board.footprint("C7").pads.map { board.netName(it.net) }.toSet()
        assertTrue("C7 nets $c7", "+3.3V" in c7)
    }

    @Test
    fun noOpExportIsByteIdentical() {
        val doc = SDocument.parse(String(Fixtures.upstreamBytes, Charsets.UTF_8))
        assertArrayEquals(Fixtures.upstreamBytes, TextPatch(doc).apply().toByteArray(Charsets.UTF_8))
    }

    @Test
    fun padTransformsLandOnRealTrackEnds() {
        val ends = board.tracks.flatMap { listOf(it.start, it.end) }
        val rotatedPads = board.footprints.filter { it.rotation != 0.0 }.flatMap { it.pads }.filter { it.net != 0 }
        val hit = rotatedPads.count { pad -> ends.any { it.near(pad.center(), 2e-3) } }
        assertTrue("only $hit rotated pads hit a track end", hit >= 60)
        val u6 = board.footprint("U6").pads.first { it.number == "1" }.center()
        assertEquals(195.525, u6.x, 1e-9)
        assertEquals(91.825, u6.y, 1e-9)
    }

    @Test
    fun upstreamBoardIsFullyConnectedWithNoDanglingCopper() {
        val report = Connectivity.analyze(CopperModel.of(board))
        assertEquals(emptyList<Any>(), report.danglingTrackEnds.map { "${board.netName(it.first.net)} @ ${it.second}" })
        val split = report.partitions.filter { it.value.size > 1 }.map { (net, groups) -> "${board.netName(net)}: $groups" }
        assertEquals(emptyList<String>(), split)
    }
}
