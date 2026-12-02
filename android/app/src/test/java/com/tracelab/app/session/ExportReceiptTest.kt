package com.tracelab.app.session

import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.pipeline.BoardFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ExportReceiptTest {
    private val heroLidB = "flight_controller_rev2-tracelab-lid-b"

    @Test
    fun anUnwritableDestinationReportsAnErrorAndKeepsTheAppUsable() {
        val blocker = Files.createTempFile("tracelab-not-a-dir", ".bin").toFile()
        val t = TestBench(exportDir = File(blocker, "exports"))
        t.acceptTrial2()
        t.send(Command.Export)
        t.verify()
        val receipt = t.state.export
        assertNotNull(receipt)
        assertFalse(receipt!!.ok)
        assertNull(receipt.sha256)
        t.send(Command.SelectLid("A"))
        t.verify()
        assertEquals("A", t.state.lid.id)
        assertNotNull(t.state.verdict)
    }

    @Test
    fun theHeroExportLeavesAVisibleReceiptAndTheTrial2File() {
        val t = TestBench()
        t.acceptTrial2()
        assertTrue(t.state.exportReady)
        t.send(Command.Export)
        t.verify()
        val receipt = t.state.visibleExport
        assertNotNull(receipt)
        assertTrue(receipt!!.sha256!!.startsWith("b15edc0f55b7"))
        assertTrue(receipt.path.endsWith("Android/data/com.tracelab.app/files/exports/$heroLidB.kicad_pcb"))
        assertEquals(receipt.sha256, BoardFiles.sha256(File(t.exportDir, "$heroLidB.kicad_pcb").readBytes()))
        t.send(Command.DragBy(0.5, 0.0))
        assertNull(t.state.visibleExport)
        assertFalse(t.state.exportReady)
    }
}
