package com.tracelab.engine

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.json.Json
import com.tracelab.engine.pipeline.BoardFiles
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.scenario.BoardSpec
import com.tracelab.engine.scenario.Boards
import java.io.File

object Fixtures {
    val spec = Boards.FLIGHT_CONTROLLER
    val lidA = spec.lid("A")
    val lidB = spec.lid("B")
    val boardsDir = File(System.getProperty("tracelab.boards") ?: error("tracelab.boards system property is not set"))
    val upstreamDir = File(boardsDir, "esp32-fc-rev2/upstream")
    val upstreamPcb = File(upstreamDir, "flight_controller_rev2.kicad_pcb")
    val upstreamBytes: ByteArray by lazy { upstreamPcb.readBytes() }
    val upstream: Board by lazy { Board.parse(String(upstreamBytes, Charsets.UTF_8)) }
    val cosmeticDir = File(boardsDir, "esp32-fc-rev2/derived/cosmetic")
    val cosmeticText: String by lazy { File(cosmeticDir, "flight_controller_rev2.kicad_pcb").readText() }
    val cosmetic: Board by lazy { Board.parse(cosmeticText) }
    val assetsDir = File(System.getProperty("tracelab.assets") ?: error("tracelab.assets system property is not set"))
    val rules: DesignRules by lazy {
        DesignRules.fromProject(Json.obj(File(upstreamDir, "flight_controller_rev2.kicad_pro").readText()), upstream.nets.values)
    }

    fun verifiers(spec: BoardSpec, boards: File = boardsDir): List<RepairVerifier> {
        val dir = File(boards, spec.workingDir)
        val board = Board.parse(File(dir, "${spec.stem}.kicad_pcb").readText())
        val rules = BoardFiles.rules(File(dir, "${spec.stem}.kicad_pro").readText(), board)
        return spec.lids.map { RepairVerifier(spec, board, rules, it) }
    }
}
