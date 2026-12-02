package com.tracelab.app.session

import android.os.Handler
import android.os.Looper
import android.os.Process
import com.tracelab.app.scene.BoardGeometry
import com.tracelab.app.scene.TrackGeometry
import com.tracelab.engine.board.Board
import com.tracelab.engine.board.Track
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

interface Lanes {
    val worker: Executor
    val loader: Executor
    val heat: Executor
    val mesh: Executor
    val ai: Executor
    val search: Executor
    fun post(block: () -> Unit)
    fun postDelayed(delayMs: Long, block: () -> Unit)
    fun shutdown()
}

class AndroidLanes : Lanes {
    private fun lane(name: String): ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, name) }
    override val worker = lane("tracelab-worker")
    override val loader = lane("tracelab-loader")
    override val heat = lane("tracelab-thermal")
    override val mesh = lane("tracelab-mesh")
    override val ai = lane("tracelab-ai")
    override val search: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "tracelab-search")
    }
    private val main = Handler(Looper.getMainLooper())

    override fun post(block: () -> Unit) {
        main.post(block)
    }

    override fun postDelayed(delayMs: Long, block: () -> Unit) {
        main.postDelayed(block, delayMs)
    }

    override fun shutdown() {
        main.removeCallbacksAndMessages(null)
        listOf(worker, loader, ai, heat, mesh, search).forEach { it.shutdownNow() }
    }
}

interface Meshing {
    fun board(board: Board, editableRef: String, scale: Double): BoardGeometry?
    fun tracks(loaded: LoadedBoard, edited: List<Track>, added: Set<String>): TrackGeometry?
}

object SceneMeshing : Meshing {
    override fun board(board: Board, editableRef: String, scale: Double) = BoardGeometry.prepare(board, editableRef, scale)

    override fun tracks(loaded: LoadedBoard, edited: List<Track>, added: Set<String>) =
        BoardGeometry.tracks(loaded.board.outlineBounds, loaded.scale, edited, added, loaded.geometry?.initialTracks)
}
