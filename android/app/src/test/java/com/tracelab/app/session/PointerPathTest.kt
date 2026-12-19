package com.tracelab.app.session

import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.scenario.Boards
import com.tracelab.engine.scenario.Pose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerPathTest {
    // WHY: the app's unit tests compile against android.jar, which has no java.lang.management; the JVM running them does.
    private val threads = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
    private val bytes = Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)

    private fun allocatedNow() = bytes.invoke(threads, Thread.currentThread().id) as Long

    private fun allocated(times: Int, block: (Int) -> Unit): Long {
        repeat(times) { block(it) }
        val before = allocatedNow()
        repeat(times) { block(it) }
        return (allocatedNow() - before) / times
    }

    @Test
    fun aPointerMoveBuildsOneBodyNotTheWholeBoard() {
        val t = TestBench()
        Boards.ALL.forEachIndexed { i, spec ->
            t.send(Command.SelectBoard(i))
            t.lanes.settle(t.lanes.loader, t.lanes.worker)
            assertEquals(spec, t.state.spec)
            val scenario = t.bench.verifier.scenario
            val start = scenario.startPose
            val pose = { k: Int -> Pose(start.x + (k % 7) * 0.05, start.y, start.rotation) }
            assertEquals(t.bench.verifier.baselineFit, t.bench.quickFit(start))
            val move = allocated(400) { t.bench.quickFit(pose(it)) }
            val board = allocated(400) { scenario.bodies() }
            println("ALLOCATION ${spec.id.padEnd(18)} pointer move %6d B | every footprint %7d B | %dx".format(move, board, board / move.coerceAtLeast(1)))
            assertTrue("${spec.id}: a pointer move allocates $move B, the whole board's bodies $board B", move * 3 < board)
        }
    }
}
