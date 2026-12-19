package com.tracelab.app.session

import com.tracelab.app.scene.BoardGeometry
import com.tracelab.app.scene.TrackGeometry
import com.tracelab.engine.ai.ModelTransport
import com.tracelab.engine.board.Board
import com.tracelab.engine.board.Track
import java.io.File
import java.util.concurrent.Executor
import java.nio.file.Files

class HeldLane : Executor {
    private val queue = ArrayDeque<Runnable>()
    val size get() = queue.size

    override fun execute(command: Runnable) {
        queue += command
    }

    fun runAll(): Int {
        var n = 0
        while (queue.isNotEmpty()) {
            queue.removeFirst().run()
            n++
        }
        return n
    }
}

class TestLanes : Lanes {
    override val worker = HeldLane()
    override val loader = HeldLane()
    override val heat = HeldLane()
    override val mesh = HeldLane()
    override val ai = HeldLane()
    override val search = HeldLane()
    private val main = ArrayDeque<() -> Unit>()
    private val delayed = ArrayList<() -> Unit>()
    val pendingReveals get() = delayed.size

    override fun post(block: () -> Unit) {
        main += block
    }

    override fun postDelayed(delayMs: Long, block: () -> Unit) {
        delayed += block
    }

    override fun shutdown() = Unit

    fun drainMain() {
        while (main.isNotEmpty()) main.removeFirst()()
    }

    fun settle(vararg lanes: HeldLane) {
        do {
            drainMain()
            val ran = lanes.sumOf { it.runAll() }
            drainMain()
        } while (ran > 0)
    }

    fun fireDelayed() {
        val due = delayed.toList()
        delayed.clear()
        due.forEach { it() }
        drainMain()
    }
}

object NoMeshing : Meshing {
    override fun board(board: Board, editableRef: String, scale: Double): BoardGeometry? = null
    override fun tracks(loaded: LoadedBoard, edited: List<Track>, added: Set<String>): TrackGeometry? = null
}

class TestBench(
    val exportDir: File = Files.createTempDirectory("tracelab-exports").toFile(),
    live: (String) -> ModelTransport = { error("no live transport in this test") },
    boardTexts: Map<String, String> = emptyMap(),
) {
    private val boards = File(System.getProperty("tracelab.boards") ?: error("tracelab.boards is not set"))
    private val assets = File(System.getProperty("tracelab.assets") ?: error("tracelab.assets is not set"))
    val lanes = TestLanes()
    val bench = Workbench(
        assets = { path -> boardTexts[path] ?: (if (path.startsWith("board/")) File(boards, path.removePrefix("board/")) else File(assets, path)).readText() },
        exportDir = exportDir,
        lanes = lanes,
        meshing = NoMeshing,
        liveTransport = live,
    )
    val state get() = bench.state

    init {
        bench.start()
        lanes.settle(lanes.loader, lanes.worker)
        check(bench.state.ready) { "hero board did not load" }
    }

    fun send(c: Workbench.Command) = bench.send(c)

    fun verify() = lanes.settle(lanes.worker)

    fun finishAi() {
        lanes.settle(lanes.ai)
        while (lanes.pendingReveals > 0) lanes.fireDelayed()
        lanes.settle(lanes.worker)
    }

    fun acceptTrial2() {
        send(Workbench.Command.ReplayRecorded("trial-2"))
        finishAi()
        check(state.verdict?.pass == true) { "trial 2 was not accepted" }
    }

    fun files(): List<String> = exportDir.listFiles()?.map { it.name }?.sorted().orEmpty()
}
