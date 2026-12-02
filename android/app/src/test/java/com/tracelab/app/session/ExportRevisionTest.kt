package com.tracelab.app.session

import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.json.Json
import com.tracelab.engine.pipeline.BoardFiles
import com.tracelab.engine.scenario.Pose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ExportRevisionTest {
    private val heroLidB = "flight_controller_rev2-tracelab-lid-b"

    @Test
    fun movingBackUnderTheRibThenExportingBeforeVerificationWritesNothing() {
        val t = TestBench()
        val start = t.state.pose
        t.acceptTrial2()
        t.send(Command.Place(start, "Moved"))
        t.send(Command.Export)
        t.verify()
        assertEquals(emptyList<String>(), t.files())
        assertFalse(t.state.verdict?.pass == true)
    }

    @Test
    fun switchingLidThenExportingBeforeVerificationWritesNothing() {
        val t = TestBench()
        t.acceptTrial2()
        t.send(Command.SelectLid("A"))
        assertNull(t.state.verdict)
        t.send(Command.Export)
        t.verify()
        assertEquals(emptyList<String>(), t.files())
    }

    @Test
    fun anEarlierVerificationNeverSnapsThePartBackMidDrag() {
        val t = TestBench()
        val p1 = Pose(t.state.pose.x - 1.0, t.state.pose.y, t.state.pose.rotation)
        t.send(Command.Place(p1, "Moved"))
        t.send(Command.DragBy(0.0, -1.0))
        val dragged = t.state.pose
        t.verify()
        assertTrue(t.state.dragging)
        assertEquals(dragged, t.state.pose)
        assertNull(t.state.verdict)
    }

    @Test
    fun anExportStartedBeforeABoardSwitchKeepsItsOwnBoardLidAndPose() {
        val t = TestBench()
        t.acceptTrial2()
        val pose = t.state.pose
        t.send(Command.Export)
        t.send(Command.SelectBoard(1))
        t.lanes.settle(t.lanes.loader)
        assertEquals("pico-ice", t.state.spec.id)
        t.verify()
        val pcb = File(t.exportDir, "$heroLidB.kicad_pcb")
        val sidecar = Json.obj(File(t.exportDir, "$heroLidB.json").readText())
        assertEquals("esp32-fc-rev2", sidecar["board"])
        assertEquals("B", sidecar["lid"])
        @Suppress("UNCHECKED_CAST")
        val p = sidecar["pose"] as Map<String, Any?>
        assertEquals(pose.x, (p["x"] as Number).toDouble(), 1e-9)
        assertEquals(pose.y, (p["y"] as Number).toDouble(), 1e-9)
        assertEquals(BoardFiles.sha256(pcb.readBytes()), sidecar["sha256"])
        assertNull(t.state.export)
    }
}
