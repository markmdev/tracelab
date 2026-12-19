package com.tracelab.engine.profile

import com.tracelab.engine.board.Board
import com.tracelab.engine.mech.FitVerifier
import com.tracelab.engine.pipeline.BoardFiles
import com.tracelab.engine.repair.NearestClearPose
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.scenario.Boards
import com.tracelab.engine.scenario.Pose
import com.tracelab.engine.thermal.BoardThermalModel
import com.tracelab.engine.thermal.ThermalSolver
import com.tracelab.engine.thermal.ThermalSystem
import java.io.File

fun main(args: Array<String>) {
    val usage = "usage: ColdPath <boardsDir> <boardId>"
    val boards = File(args.getOrNull(0) ?: error(usage))
    val spec = Boards.byId(args.getOrNull(1) ?: error(usage))
    val steps = ArrayList<Pair<String, Double>>()
    fun <T> step(name: String, block: () -> T): T {
        val started = System.nanoTime()
        val result = block()
        steps += name to (System.nanoTime() - started) / 1e6
        return result
    }
    val dir = File(boards, spec.workingDir)
    val text = step("read the board file") { File(dir, "${spec.stem}.kicad_pcb").readText() }
    val board = step("parse") { Board.parse(text) }
    val rules = step("design rules") { BoardFiles.rules(File(dir, "${spec.stem}.kicad_pro").readText(), board) }
    val verifiers = step("verifiers, ${spec.lids.size} lid(s)") { spec.lids.associate { it.id to RepairVerifier(spec, board, rules, it) } }
    val v = verifiers.getValue(spec.heroLid)
    val start = v.scenario.startPose
    val verdict = step("four checks at the designed pose") { v.evaluate(start) }
    val fit = FitVerifier(v.scenario.enclosure)
    val moves = 200
    step("$moves pointer moves, fit only") { repeat(moves) { k -> fit.check(v.scenario.body(Pose(start.x + k * 0.001, start.y, start.rotation))) } }
    val search = step("nearest clear search") { NearestClearPose.search(v) }
    val load = spec.load
    val model = step("thermal model") { BoardThermalModel.build(board, load = load.case(load.default), sourceRefs = load.sourceRefs) }
    val system = step("thermal system") { ThermalSystem(model.problem) }
    step("first thermal solve") { ThermalSolver().solve(system, model.power(load.case(load.steps.max()))) }
    println("${spec.id} · one cold JVM run")
    for ((name, ms) in steps) println("  %-36s %8.1f ms".format(name, ms))
    println("  designed pose: " + verdict.checks.joinToString { "${it.id} ${if (it.pass) "pass" else "fail"}" })
    println("  nearest clear: ${search.verdict?.pose?.label()} after ${search.posesTried} poses, ${search.fullEvaluations} fully checked")
}
