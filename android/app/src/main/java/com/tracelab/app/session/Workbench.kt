package com.tracelab.app.session

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tracelab.app.scene.BoardGeometry
import com.tracelab.engine.ai.ModelTransport
import com.tracelab.engine.ai.RecordedRun
import com.tracelab.engine.ai.RecordedTrial
import com.tracelab.engine.ai.RelayTransport
import com.tracelab.engine.ai.RepairLoop
import com.tracelab.engine.ai.ReplayTransport
import com.tracelab.engine.ai.TrialOutcome
import com.tracelab.engine.board.Board
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.board.Track
import com.tracelab.engine.json.Json
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.mech.FitResult
import com.tracelab.engine.mech.FitVerifier
import com.tracelab.engine.mech.LidVariant
import com.tracelab.engine.pipeline.HeroBoard
import com.tracelab.engine.repair.CheckId
import com.tracelab.engine.repair.NearestClearPose
import com.tracelab.engine.repair.RepairVerdict
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.route.BoardPatcher
import com.tracelab.engine.scenario.HeroScenario
import com.tracelab.engine.scenario.Pose
import com.tracelab.engine.thermal.BoardThermalModel
import com.tracelab.engine.thermal.LoadCase
import com.tracelab.engine.thermal.ThermalSolver
import com.tracelab.engine.thermal.ThermalSystem
import java.io.File
import java.util.concurrent.Executors

data class AttemptView(val call: Int, val pose: Pose?, val pass: Boolean, val headline: String, val requestId: String, val millis: Double, val costUsd: Double)

data class AiRun(
    val source: String,
    val trialId: String,
    val goal: String,
    val attempts: List<AttemptView>,
    val status: String,
    val accepted: Boolean,
    val rejectThenAccept: Boolean,
    val totalMillis: Double,
    val costUsd: Double,
)

data class ThermalView(val enabled: Boolean, val amps: Double, val peakRiseC: Double?, val field: FloatArray?, val nx: Int, val ny: Int, val inside: BooleanArray?, val requestedAt: Long = 0L)

data class ProbeReport(val agreed: Int, val total: Int, val worstDeltaMm: Double)

data class ExportView(val fileName: String, val sha256: String, val removed: Int, val added: Int)

data class WorkbenchState(
    val ready: Boolean = false,
    val interactive: Boolean = false,
    val readyMs: Long? = null,
    val loadingStep: String = "Parsing the KiCad 8 board",
    val boardName: String = "ESP32 Flight Controller Rev 2",
    val counts: String = "",
    val lid: LidVariant = Enclosure.LID_B,
    val pose: Pose = Pose(0.0, 0.0, 0.0),
    val dragging: Boolean = false,
    val liveFit: FitResult? = null,
    val verdict: RepairVerdict? = null,
    val evaluating: Boolean = false,
    val poseSource: String = "As designed",
    val ai: AiRun? = null,
    val aiBusy: Boolean = false,
    val explode: Float = 0f,
    val thermal: ThermalView = ThermalView(true, 1.5, null, null, 0, 0, null),
    val probes: ProbeReport? = null,
    val export: ExportView? = null,
    val sheetOpen: Boolean = false,
    val relayUrl: String = DEFAULT_RELAY,
    val message: String? = null,
) {
    val fitPass get() = verdict?.checks?.firstOrNull { it.id == CheckId.FIT }?.pass
    val repaired get() = verdict?.pass == true

    companion object {
        const val DEFAULT_RELAY = "http://10.0.2.2:8787"
    }
}

class SceneModel(
    val board: Board,
    val tracks: List<Track>,
    val pose: Pose,
    val proposalTracks: Set<String>,
)

class Workbench(private val assets: (String) -> String, private val exportDir: File) {
    var state by mutableStateOf(WorkbenchState())
        private set

    var scene: SceneModel? = null
        private set
    var sceneVersion = 0
        private set

    lateinit var board: Board
        private set
    private lateinit var rules: DesignRules
    private lateinit var verifiers: Map<String, RepairVerifier>
    private lateinit var fitVerifiers: Map<String, FitVerifier>
    private lateinit var recorded: List<RecordedTrial>
    private var thermalModel: BoardThermalModel? = null
    private var thermalSystem: ThermalSystem? = null
    private val thermalSolver = ThermalSolver()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "tracelab-worker") }
    private val heat = Executors.newSingleThreadExecutor { r -> Thread(r, "tracelab-thermal") }
    private val mesh = Executors.newSingleThreadExecutor { r -> Thread(r, "tracelab-mesh") }
    var geometry: BoardGeometry? = null
        private set
    var parsed: Board? = null
        private set
    val metrics = Metrics()
    var pendingInputAt = 0L
        private set
    private val ai = Executors.newSingleThreadExecutor { r -> Thread(r, "tracelab-ai") }
    private val main = Handler(Looper.getMainLooper())
    private var evaluationTicket = 0

    val verifier: RepairVerifier get() = verifiers.getValue(state.lid.id)
    val enclosure: Enclosure get() = verifier.scenario.enclosure

    var onStateChanged: (WorkbenchState) -> Unit = {}
    var onPoseInput: (Pose) -> Unit = {}

    fun start() {
        val started = SystemClock.uptimeMillis()
        worker.execute {
            val text = assets("board/${HeroBoard.STEM}.kicad_pcb")
            val parsed = Board.parse(text)
            post { this.parsed = parsed }
            heat.execute { buildThermal(parsed) }
            mesh.execute {
                val g = BoardGeometry.prepare(parsed)
                Log.i(TAG, "STARTUP geometry ${SystemClock.uptimeMillis() - started} ms")
                post { geometry = g }
            }
            val r = HeroBoard.rules(assets("board/${HeroBoard.STEM}.kicad_pro"), parsed)
            Log.i(TAG, "STARTUP parsed ${SystemClock.uptimeMillis() - started} ms")
            post { state = state.copy(loadingStep = "Building the enclosure and copper graph") }
            val v = HeroScenario.VARIANTS.associate { it.id to RepairVerifier(parsed, r, it) }
            val f = v.mapValues { (_, verifier) -> FitVerifier(verifier.scenario.enclosure) }
            val trials = RecordedRun.parse(assets(RECORDED_RUN))
            val start = v.getValue(state.lid.id).scenario.startPose
            val c = parsed.counts()
            Log.i(TAG, "STARTUP verifiers ${SystemClock.uptimeMillis() - started} ms")
            post {
                board = parsed
                rules = r
                verifiers = v
                fitVerifiers = f
                recorded = trials
                publishScene(parsed.tracks, start, emptySet())
                state = state.copy(
                    ready = true,
                    counts = "${c.footprints} footprints · ${c.segments} segments · ${c.vias} vias · ${c.copperLayers} Cu layers",
                    pose = start,
                )
                state = state.copy(liveFit = quickFit(start))
                evaluate(start, "As designed")
                onStateChanged(state)
            }
        }
    }

    private fun buildThermal(parsed: Board) {
        val started = SystemClock.uptimeMillis()
        val model = BoardThermalModel.build(parsed)
        val system = ThermalSystem(model.problem)
        thermalModel = model
        thermalSystem = system
        Log.i(TAG, "STARTUP thermal model ${SystemClock.uptimeMillis() - started} ms")
        solveThermal(state.thermal.amps, System.nanoTime())
    }

    fun markInteractive(readyMs: Long) {
        if (state.interactive) return
        state = state.copy(interactive = true, readyMs = readyMs)
        Log.i(TAG, "STARTUP interactive $readyMs ms after process start")
    }

    fun send(command: Command) {
        if (!state.ready) return
        when (command) {
            is Command.SelectLid -> selectLid(command.variant)
            is Command.DragBy -> {
                pendingInputAt = System.nanoTime()
                metrics.moveEvents++
                dragBy(command.dxMm, command.dyMm)
            }
            Command.DragEnd -> {
                state = state.copy(dragging = false)
                evaluate(state.pose, "Dragged")
            }
            is Command.Place -> {
                pendingInputAt = System.nanoTime()
                metrics.moveEvents++
                val p = clamp(command.pose)
                poseInput(p)
                state = state.copy(pose = p, poseSource = command.source, liveFit = quickFit(p), export = null)
                publishScene(board.tracks, p, emptySet())
                evaluate(p, command.source)
            }
            Command.Reset -> {
                val p = verifier.scenario.startPose
                state = state.copy(pose = p, poseSource = "As designed", ai = null, export = null, liveFit = quickFit(p))
                evaluate(p, "As designed")
            }
            Command.NearestClear -> nearestClear()
            is Command.ReplayRecorded -> replay(command.trialId)
            Command.TryLive -> tryLive()
            is Command.Explode -> {
                state = state.copy(explode = command.fraction.coerceIn(0f, 1f))
                sceneVersion++
            }
            is Command.Thermal -> thermal(command.enabled, command.amps ?: state.thermal.amps)
            Command.Export -> export()
            is Command.Sheet -> state = state.copy(sheetOpen = command.open)
            is Command.ProbesMeasured -> state = state.copy(probes = command.report)
        }
        onStateChanged(state)
    }

    private fun selectLid(variant: LidVariant) {
        if (variant.id == state.lid.id) return
        state = state.copy(lid = variant, ai = null, export = null)
        val p = state.pose
        state = state.copy(liveFit = quickFit(p))
        evaluate(p, state.poseSource)
        sceneVersion++
    }

    private fun dragBy(dxMm: Double, dyMm: Double) {
        val p = clamp(Pose(state.pose.x + dxMm, state.pose.y + dyMm, state.pose.rotation))
        poseInput(p)
        state = state.copy(pose = p, dragging = true, poseSource = "Dragged", liveFit = quickFit(p), export = null)
        publishScene(board.tracks, p, emptySet())
    }

    private fun clamp(p: Pose): Pose {
        val b = HeroScenario.ALLOWED
        fun snap(v: Double) = Math.round(v / SNAP_MM) * SNAP_MM
        return Pose(snap(p.x.coerceIn(b.minX, b.maxX)), snap(p.y.coerceIn(b.minY, b.maxY)), if (p.rotation in b.rotations) p.rotation else 0.0)
    }

    fun quickFit(p: Pose): FitResult {
        val s = verifier.scenario
        return fitVerifiers.getValue(state.lid.id).check(s.bodies(s.editable to p).first { it.ref == s.editable })
    }

    private fun evaluate(pose: Pose, source: String, then: (RepairVerdict) -> Unit = {}) {
        val ticket = ++evaluationTicket
        val v = verifier
        state = state.copy(evaluating = true)
        worker.execute {
            val verdict = v.evaluate(pose)
            post {
                if (ticket != evaluationTicket) return@post
                applyVerdict(verdict, source)
                then(verdict)
            }
        }
    }

    private fun applyVerdict(verdict: RepairVerdict, source: String) {
        val edited = verdict.reroute?.takeIf { it.ok && verdict.pass }?.let { verifier.editedTracks(it) }
        val added = verdict.reroute?.routes.orEmpty().flatMap { r -> r.path.points.zipWithNext().map { (a, b) -> "${a.x},${a.y}-${b.x},${b.y}" } }.toSet()
        publishScene(edited ?: board.tracks, verdict.pose, if (edited == null) emptySet() else added)
        state = state.copy(pose = verdict.pose, verdict = verdict, liveFit = verdict.fit, evaluating = false, poseSource = source)
        onStateChanged(state)
    }

    private fun publishScene(tracks: List<Track>, pose: Pose, added: Set<String>) {
        scene = SceneModel(board, tracks, pose, added)
        sceneVersion++
    }

    private fun nearestClear() {
        val v = verifier
        state = state.copy(evaluating = true, message = "Searching the allowed box on a 0.1 mm grid")
        worker.execute {
            val result = NearestClearPose.search(v)
            post {
                val verdict = result.verdict
                if (verdict == null) {
                    state = state.copy(evaluating = false, message = "No pose in the allowed box passes all four checks")
                } else {
                    applyVerdict(verdict, "Nearest clear pose")
                    state = state.copy(message = "Nearest clear pose: ${result.posesTried} poses screened, ${result.fullEvaluations} fully verified in ${"%.0f".format(result.millis)} ms")
                }
                onStateChanged(state)
            }
        }
    }

    private fun replay(trialId: String) {
        val trial = recorded.firstOrNull { it.trialId == trialId } ?: return
        val variant = HeroScenario.VARIANTS.first { it.id == trial.variantId }
        if (variant.id != state.lid.id) state = state.copy(lid = variant)
        runLoop(ReplayTransport(trial.replies), trial.trialId, trial.goal, "Recorded AI run", Long.MAX_VALUE)
    }

    private fun tryLive() {
        val goal = "Clear the ${state.lid.label} rib with the smallest move from C3's current position."
        runLoop(RelayTransport(state.relayUrl), "live-${System.currentTimeMillis() / 1000}", goal, "Live AI", RepairLoop.DEADLINE_MS)
    }

    private fun runLoop(transport: ModelTransport, trialId: String, goal: String, source: String, deadline: Long) {
        if (state.aiBusy) return
        val v = verifier
        val start = v.scenario.startPose
        state = state.copy(
            aiBusy = true,
            pose = start,
            export = null,
            liveFit = quickFit(start),
            ai = AiRun(source, trialId, goal, emptyList(), if (source == "Live AI") "Asking Claude Sonnet 5.5 through the local relay" else "Replaying ${trialId.replace('-', ' ')}", false, false, 0.0, 0.0),
        )
        publishScene(board.tracks, start, emptySet())
        ai.execute {
            val outcome = RepairLoop(v, transport, deadlineMillis = deadline).run(trialId, goal)
            post { reveal(outcome, source, 0) }
        }
    }

    private fun reveal(outcome: TrialOutcome, source: String, shown: Int) {
        val views = outcome.attempts.take(shown + 1).map { a ->
            AttemptView(
                a.call,
                a.proposal?.pose,
                a.verdict?.pass == true,
                a.feedback.lineSequence().firstOrNull { it.contains("FAIL") } ?: a.feedback.lineSequence().first(),
                a.reply.requestId,
                a.reply.millis,
                a.reply.costUsd,
            )
        }
        val done = shown + 1 >= outcome.attempts.size
        val status = when {
            !done -> "Call ${shown + 1} of ${outcome.attempts.size}: Kotlin checks rejected it, retrying with measured feedback"
            outcome.accepted != null -> "Accepted on call ${outcome.calls} · ${"%.1f".format(outcome.totalMillis / 1000)} s · four Kotlin checks pass"
            else -> "Stopped: ${outcome.stoppedBecause}"
        }
        state = state.copy(
            ai = AiRun(source, outcome.trialId, outcome.goal, views, status, done && outcome.accepted != null, done && outcome.rejectThenAccept, outcome.totalMillis, outcome.costUsd),
            aiBusy = !done,
        )
        val attempt = outcome.attempts.getOrNull(shown)
        val verdict = attempt?.verdict
        if (verdict != null) applyVerdict(verdict, "$source · call ${attempt.call}") else onStateChanged(state)
        if (!done) main.postDelayed({ reveal(outcome, source, shown + 1) }, REVEAL_MS)
    }

    private fun thermal(enabled: Boolean, amps: Double) {
        if (!enabled) {
            state = state.copy(thermal = state.thermal.copy(enabled = false))
            sceneVersion++
            return
        }
        val requested = System.nanoTime()
        state = state.copy(thermal = state.thermal.copy(enabled = true, amps = amps))
        sceneVersion++
        heat.execute { solveThermal(amps, requested) }
    }

    private fun solveThermal(amps: Double, requestedAt: Long) {
        val model = thermalModel ?: return
        val system = thermalSystem ?: return
        val load = LoadCase.fiveVoltLoad(amps)
        val s = thermalSolver.solve(system, model.power(load))
        val top = FloatArray(model.nx * model.ny) { k -> s.temperatureC[0][k].toFloat() }
        post {
            if (state.thermal.amps != amps) return@post
            state = state.copy(thermal = ThermalView(state.thermal.enabled, amps, s.peakRiseC(load.ambientC), top, model.nx, model.ny, model.problem.inside, requestedAt))
            sceneVersion++
            onStateChanged(state)
        }
    }

    private fun poseInput(p: Pose) {
        onPoseInput(p)
        metrics.inputMillis += (System.nanoTime() - pendingInputAt) / 1e6
    }

    fun inputApplied(now: Long) {
        if (pendingInputAt == 0L) return
        metrics.inputFrameMillis += (now - pendingInputAt) / 1e6
        pendingInputAt = 0L
    }

    private fun export() {
        val verdict = state.verdict ?: return
        val reroute = verdict.reroute
        if (!verdict.pass || reroute == null) {
            state = state.copy(message = "Export needs a pose that passes all four checks")
            return
        }
        val lid = state.lid.id
        worker.execute {
            val patched = BoardPatcher.apply(board, reroute, verifier.scenario.editable)
            val name = "${HeroBoard.STEM}-tracelab-lid-${lid.lowercase()}.kicad_pcb"
            exportDir.mkdirs()
            File(exportDir, name).writeText(patched.text)
            File(exportDir, "${HeroBoard.STEM}-tracelab-lid-${lid.lowercase()}.json").writeText(
                Json.write(
                    linkedMapOf(
                        "pose" to linkedMapOf("x" to verdict.pose.x, "y" to verdict.pose.y, "rotation" to verdict.pose.rotation),
                        "lid" to lid,
                        "checks" to verdict.checks.map { linkedMapOf("id" to it.id.name, "pass" to it.pass, "measured" to it.measured) },
                        "removedSegments" to patched.summary.removedSegments,
                        "addedSegments" to patched.summary.addedSegments,
                        "next" to "Open in KiCad 8 and refill zones (B) before running DRC.",
                    ),
                    "  ",
                ),
            )
            val sha = HeroBoard.sha256(patched.text.toByteArray())
            post {
                state = state.copy(export = ExportView(name, sha, patched.summary.removedSegments, patched.summary.addedSegments), message = null)
                onStateChanged(state)
            }
        }
    }

    private fun post(block: () -> Unit) {
        main.post(block)
    }

    fun shutdown() {
        worker.shutdownNow()
        ai.shutdownNow()
        heat.shutdownNow()
        mesh.shutdownNow()
    }

    fun readback(): String {
        val s = state
        if (!s.ready || !s.interactive) return "ready=false; loading=${s.loadingStep}"
        val v = s.verdict
        val fit = s.liveFit
        val checks = v?.checks?.joinToString(",") { "${it.id}:${if (it.pass) "pass" else "fail"}" }.orEmpty()
        val out = v?.paths?.firstOrNull { it.spec.id == "OUT-5V" }?.lengthMm
        return listOf(
            "ready=true",
            "busy=${s.evaluating || s.aiBusy}",
            "readyMs=${s.readyMs ?: ""}",
            "lid=${s.lid.id}",
            "c3=${"%.3f,%.3f,%.0f".us(s.pose.x, s.pose.y, s.pose.rotation)}",
            "source=${s.poseSource}",
            "fit=${fit?.status?.label.orEmpty()}",
            "nominalMm=${fit?.nominalMargin?.let { "%.2f".us(it) }.orEmpty()}",
            "worstMm=${fit?.worstCaseMargin?.let { "%.2f".us(it) }.orEmpty()}",
            "ribGapMm=${fit?.lateralGapToNearestRib?.let { "%.2f".us(it) }.orEmpty()}",
            "checks=$checks",
            "verdict=${if (v == null) "" else if (v.pass) "pass" else "fail"}",
            "rerouted=${v?.reroute?.reroutedPads ?: 0}",
            "out5vMm=${out?.let { "%.2f".us(it) }.orEmpty()}",
            "ai=${s.ai?.let { "${it.source}/${it.trialId}/${it.attempts.size} calls/${if (it.accepted) "accepted" else if (s.aiBusy) "running" else "stopped"}" }.orEmpty()}",
            "rejectThenAccept=${s.ai?.rejectThenAccept ?: false}",
            "explode=${"%.2f".us(s.explode)}",
            "thermal=${if (s.thermal.enabled) "on" else "off"}",
            "peakRiseC=${s.thermal.peakRiseC?.takeIf { s.thermal.enabled }?.let { "%.1f".us(it) }.orEmpty()}",
            "probes=${s.probes?.let { "${it.agreed}/${it.total}" }.orEmpty()}",
            "export=${s.export?.sha256?.take(12).orEmpty()}",
            "sheet=${if (s.sheetOpen) "open" else "closed"}",
            "loadA=${"%.1f".us(s.thermal.amps)}",
            metrics.readback(),
        ).joinToString("; ")
    }

    sealed class Command {
        data class SelectLid(val variant: LidVariant) : Command()
        data class DragBy(val dxMm: Double, val dyMm: Double) : Command()
        data object DragEnd : Command()
        data class Place(val pose: Pose, val source: String) : Command()
        data object Reset : Command()
        data object NearestClear : Command()
        data class ReplayRecorded(val trialId: String) : Command()
        data object TryLive : Command()
        data class Explode(val fraction: Float) : Command()
        data class Thermal(val enabled: Boolean, val amps: Double? = null) : Command()
        data object Export : Command()
        data class Sheet(val open: Boolean) : Command()
        data class ProbesMeasured(val report: ProbeReport) : Command()
    }

    companion object {
        const val RECORDED_RUN = "recorded-ai-run.json"
        const val TAG = "TRACELAB"
        const val SNAP_MM = 0.05
        const val REVEAL_MS = 1400L
        val TRIALS = listOf("trial-1", "trial-2", "trial-3")
    }
}

fun String.us(vararg args: Any?): String = String.format(java.util.Locale.US, this, *args)
