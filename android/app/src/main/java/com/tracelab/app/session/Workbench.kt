package com.tracelab.app.session

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tracelab.app.scene.BoardGeometry
import com.tracelab.app.scene.BoardScene
import com.tracelab.app.scene.LayerStats
import com.tracelab.app.scene.TrackGeometry
import com.tracelab.engine.ai.ModelTransport
import com.tracelab.engine.ai.RecordedRun
import com.tracelab.engine.ai.RecordedTrial
import com.tracelab.engine.ai.RelayTransport
import com.tracelab.engine.ai.RepairLoop
import com.tracelab.engine.ai.ReplayTransport
import com.tracelab.engine.ai.TrialOutcome
import com.tracelab.engine.board.Board
import com.tracelab.engine.board.BoardCounts
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.board.Track
import com.tracelab.engine.json.Json
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.mech.FitResult
import com.tracelab.engine.mech.FitVerifier
import com.tracelab.engine.mech.LidVariant
import com.tracelab.engine.mech.ToleranceStack
import com.tracelab.engine.pipeline.BoardFiles
import com.tracelab.engine.repair.CheckId
import com.tracelab.engine.repair.NearestClearPose
import com.tracelab.engine.repair.RepairVerdict
import com.tracelab.engine.repair.RepairVerifier
import com.tracelab.engine.route.BoardPatcher
import com.tracelab.engine.scenario.BoardSpec
import com.tracelab.engine.scenario.Boards
import com.tracelab.engine.scenario.Pose
import com.tracelab.engine.thermal.BoardThermalModel
import com.tracelab.engine.thermal.ThermalSolver
import com.tracelab.engine.thermal.ThermalSystem
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.ceil

enum class AttemptKind(val tag: String) { SCHEMA("Schema reject"), REJECTED("reject"), ACCEPTED("Accepted") }

data class AttemptView(
    val call: Int,
    val pose: Pose?,
    val kind: AttemptKind,
    val failedCheck: CheckId?,
    val headline: String,
    val planGapMm: Double?,
    val closureMm: Double?,
    val providerMillis: Double,
    val requestId: String,
    val costUsd: Double,
) {
    val tag get() = if (kind == AttemptKind.REJECTED) "${failedCheck?.name ?: "Check"} reject" else kind.tag
}

data class AiRun(
    val source: String,
    val trialId: String,
    val goal: String,
    val attempts: List<AttemptView>,
    val totalCalls: Int,
    val status: String,
    val accepted: Boolean,
    val rejectThenAccept: Boolean,
    val proposalToExportMillis: Double?,
    val costUsd: Double,
)

data class NearestView(val pose: Pose, val pass: Boolean, val posesTried: Int, val fullEvaluations: Int, val millis: Double, val planGapMm: Double?, val closureMm: Double?)

data class ThermalView(
    val enabled: Boolean,
    val amps: Double,
    val peakRiseC: Double?,
    val field: FloatArray?,
    val nx: Int,
    val ny: Int,
    val inside: BooleanArray?,
    val minC: Double,
    val maxC: Double,
    val label: String,
    val requestedAt: Long = 0L,
)

data class ProbeReport(val agreed: Int, val total: Int, val worstDeltaMm: Double)

data class ExportView(val fileName: String, val sha256: String, val removed: Int, val added: Int)

data class WorkbenchState(
    val ready: Boolean = false,
    val interactive: Boolean = false,
    val readyMs: Long? = null,
    val loadingStep: String = "Parsing the KiCad 8 board",
    val spec: BoardSpec = Boards.ALL.first(),
    val counts: BoardCounts? = null,
    val layers: List<LayerStats> = emptyList(),
    val boardThicknessMm: Double = 0.0,
    val lid: LidVariant = Boards.ALL.first().lid(Boards.ALL.first().heroLid),
    val pose: Pose = Pose(0.0, 0.0, 0.0),
    val dragging: Boolean = false,
    val liveFit: FitResult? = null,
    val xyLimitMm: Double = 0.0,
    val verdict: RepairVerdict? = null,
    val evaluating: Boolean = false,
    val poseSource: String = "As designed",
    val ai: AiRun? = null,
    val aiBusy: Boolean = false,
    val nearest: NearestView? = null,
    val explode: Float = 0f,
    val thermal: ThermalView = ThermalView(true, Boards.ALL.first().load.default, null, null, 0, 0, null, 25.0, 95.0, ""),
    val probes: ProbeReport? = null,
    val export: ExportView? = null,
    val sheetOpen: Boolean = false,
    val relayUrl: String = DEFAULT_RELAY,
    val message: String? = null,
) {
    val fitPass get() = verdict?.checks?.firstOrNull { it.id == CheckId.FIT }?.pass
    val repaired get() = verdict?.pass == true
    val boardIndex get() = Boards.ALL.indexOf(spec) + 1

    companion object {
        const val DEFAULT_RELAY = "http://10.0.2.2:8787"
    }
}

class SceneModel(
    val boardId: String,
    val tracks: List<Track>,
    val pose: Pose,
    val trackGeometry: TrackGeometry?,
)

class LoadedBoard(
    val spec: BoardSpec,
    val board: Board,
    val rules: DesignRules,
    val verifiers: Map<String, RepairVerifier>,
    val fits: Map<String, FitVerifier>,
    val xyLimitMm: Double,
    val stats: List<LayerStats>,
    val scale: Double,
) {
    @Volatile var geometry: BoardGeometry? = null
    @Volatile var thermalModel: BoardThermalModel? = null
    @Volatile var thermalSystem: ThermalSystem? = null
    @Volatile var maxC: Double = 95.0
}

class Workbench(private val assets: (String) -> String, private val exportDir: File) {
    var state = WorkbenchState()
        private set

    var ui by mutableStateOf(state)
        private set

    fun publishUi() {
        if (ui !== state) ui = state
    }

    var scene: SceneModel? = null
        private set
    var sceneVersion = 0
        private set

    private val boards = ConcurrentHashMap<String, LoadedBoard>()
    private var recorded: List<RecordedTrial> = emptyList()
    private val thermalSolver = ThermalSolver()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "tracelab-worker") }
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "tracelab-loader") }
    private val heat = Executors.newSingleThreadExecutor { r -> Thread(r, "tracelab-thermal") }
    private val mesh = Executors.newSingleThreadExecutor { r -> Thread(r, "tracelab-mesh") }
    private val ai = Executors.newSingleThreadExecutor { r -> Thread(r, "tracelab-ai") }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var evaluationTicket = 0
    private val loading = HashSet<String>()
    private var wanted = ""
    val metrics = Metrics()
    var pendingInputAt = 0L
        private set

    val current: LoadedBoard? get() = boards[state.spec.id]
    fun loaded(id: String): LoadedBoard? = boards[id]
    val verifier: RepairVerifier get() = current!!.verifiers.getValue(state.lid.id)
    val enclosure: Enclosure get() = verifier.scenario.enclosure

    var onStateChanged: (WorkbenchState) -> Unit = {}
    var onPoseInput: (Pose, FitResult?) -> Unit = { _, _ -> }

    fun start() {
        val first = Boards.ALL.first()
        wanted = first.id
        load(first, SystemClock.uptimeMillis())
        worker.execute {
            val trials = RecordedRun.parse(assets(RECORDED_RUN))
            post { recorded = trials }
        }
    }

    private fun load(spec: BoardSpec, started: Long) {
        if (boards.containsKey(spec.id)) {
            loadedOnMain(spec.id)
            return
        }
        if (!loading.add(spec.id)) return
        loader.execute {
            val dir = "board/${spec.workingDir}"
            val parsed = Board.parse(assets("$dir/${spec.stem}.kicad_pcb"))
            val scale = BoardScene.scaleFor(parsed.outlineBounds)
            Log.i(TAG, "STARTUP ${spec.id} parsed ${SystemClock.uptimeMillis() - started} ms")
            post { if (!state.ready) state = state.copy(loadingStep = "Building the enclosure and copper graph") }
            val rules = BoardFiles.rules(assets("$dir/${spec.stem}.kicad_pro"), parsed)
            val verifiers = spec.lids.associate { it.id to RepairVerifier(spec, parsed, rules, it) }
            val fits = verifiers.mapValues { (_, v) -> FitVerifier(v.scenario.enclosure) }
            val body = verifiers.values.first().scenario.bodies().first { it.ref == spec.editable.ref }
            val loaded = LoadedBoard(spec, parsed, rules, verifiers, fits, ToleranceStack().xyStack(body.planTolerance), BoardGeometry.layerStats(parsed).values.toList(), scale)
            mesh.execute {
                val g = BoardGeometry.prepare(parsed, spec.editable.ref, scale)
                Log.i(TAG, "STARTUP ${spec.id} geometry ${SystemClock.uptimeMillis() - started} ms")
                loaded.geometry = g
                post { sceneVersion++ }
            }
            heat.execute { buildThermal(loaded, started) }
            Log.i(TAG, "STARTUP ${spec.id} verifiers ${SystemClock.uptimeMillis() - started} ms")
            post {
                boards[spec.id] = loaded
                loading.remove(spec.id)
                loadedOnMain(spec.id)
            }
        }
    }

    private fun loadedOnMain(id: String) {
        if (wanted == id && (state.spec.id != id || !state.ready || current == null)) show(id)
    }

    private fun show(id: String) {
        val b = boards.getValue(id)
        val spec = b.spec
        val lid = spec.lid(spec.heroLid)
        val v = b.verifiers.getValue(lid.id)
        val start = v.scenario.startPose
        val model = b.thermalModel
        evaluationTicket++
        state = state.copy(
            ready = true,
            spec = spec,
            counts = b.board.counts(),
            layers = b.stats,
            boardThicknessMm = b.board.thickness,
            lid = lid,
            pose = start,
            dragging = false,
            xyLimitMm = b.xyLimitMm,
            verdict = null,
            evaluating = false,
            poseSource = "As designed",
            ai = null,
            aiBusy = false,
            nearest = null,
            explode = state.explode,
            thermal = ThermalView(true, spec.load.default, null, null, model?.nx ?: 0, model?.ny ?: 0, model?.problem?.inside, AMBIENT_C, b.maxC, spec.load.case(spec.load.default).label),
            probes = null,
            export = null,
            message = null,
        )
        publishScene(b.board.tracks, start, null)
        state = state.copy(liveFit = quickFit(start))
        evaluate(start, "As designed")
        if (model != null) thermal(true, spec.load.default)
        onStateChanged(state)
    }

    private fun buildThermal(b: LoadedBoard, started: Long) {
        val load = b.spec.load
        val model = BoardThermalModel.build(b.board, load = load.case(load.default), sourceRefs = load.sourceRefs)
        val system = ThermalSystem(model.problem)
        val hottest = load.case(load.steps.max())
        val peak = thermalSolver.solve(system, model.power(hottest)).peakRiseC(hottest.ambientC)
        b.maxC = AMBIENT_C + maxOf(LEGEND_STEP_C, ceil(peak * LEGEND_HEADROOM / LEGEND_STEP_C) * LEGEND_STEP_C)
        b.thermalModel = model
        b.thermalSystem = system
        Log.i(TAG, "STARTUP ${b.spec.id} thermal model ${SystemClock.uptimeMillis() - started} ms")
        post {
            if (state.spec.id != b.spec.id) return@post
            state = state.copy(thermal = state.thermal.copy(nx = model.nx, ny = model.ny, inside = model.problem.inside, maxC = b.maxC))
            heat.execute { solveThermal(b, state.thermal.amps, System.nanoTime()) }
        }
    }

    fun markInteractive(readyMs: Long) {
        if (state.interactive) return
        state = state.copy(interactive = true, readyMs = readyMs)
        Log.i(TAG, "STARTUP interactive $readyMs ms after process start")
        Boards.ALL.forEach { load(it, SystemClock.uptimeMillis()) }
    }

    fun send(command: Command) {
        if (!state.ready) return
        when (command) {
            is Command.SelectBoard -> selectBoard(command.index)
            is Command.SelectLid -> state.spec.lids.firstOrNull { it.id == command.id }?.let { selectLid(it) }
            is Command.DragBy -> {
                if (current == null) return
                pendingInputAt = System.nanoTime()
                metrics.moveEvents++
                dragBy(command.dxMm, command.dyMm)
            }
            Command.DragEnd -> {
                state = state.copy(dragging = false)
                evaluate(state.pose, "Dragged")
            }
            is Command.Place -> {
                if (current == null) return
                pendingInputAt = System.nanoTime()
                metrics.moveEvents++
                val p = clamp(command.pose)
                val fit = quickFit(p)
                poseInput(p, fit)
                state = state.copy(pose = p, poseSource = command.source, liveFit = fit, export = null)
                publishScene(current!!.board.tracks, p, null)
                evaluate(p, command.source)
            }
            Command.Reset -> {
                val p = verifier.scenario.startPose
                state = state.copy(pose = p, poseSource = "As designed", ai = null, nearest = null, export = null, liveFit = quickFit(p))
                publishScene(current!!.board.tracks, p, null)
                evaluate(p, "As designed")
            }
            Command.NearestClear -> nearestClear()
            is Command.ReplayRecorded -> if (state.spec.recordedAi) replay(command.trialId)
            Command.TryLive -> if (state.spec.recordedAi) tryLive()
            is Command.Explode -> {
                state = state.copy(explode = command.fraction.coerceIn(0f, 1f))
                sceneVersion++
            }
            is Command.Thermal -> thermal(command.enabled, command.amps ?: state.thermal.amps)
            is Command.LoadStep -> state.spec.load.steps.getOrNull(command.index)?.let { thermal(true, it) }
            Command.Export -> export()
            is Command.Sheet -> state = state.copy(sheetOpen = command.open)
            is Command.ProbesMeasured -> state = state.copy(probes = command.report)
        }
        onStateChanged(state)
    }

    private fun selectBoard(index: Int) {
        val spec = Boards.ALL.getOrNull(index) ?: return
        if (spec.id == state.spec.id || state.aiBusy) return
        if (boards.containsKey(spec.id)) {
            wanted = spec.id
            show(spec.id)
            return
        }
        wanted = spec.id
        state = state.copy(message = "Loading ${spec.title}")
        load(spec, SystemClock.uptimeMillis())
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
        val fit = quickFit(p)
        poseInput(p, fit)
        state = state.copy(pose = p, dragging = true, poseSource = "Dragged", liveFit = fit, export = null)
        publishScene(current!!.board.tracks, p, null)
    }

    private fun clamp(p: Pose): Pose {
        val b = state.spec.bounds
        fun snap(v: Double) = Math.round(v / SNAP_MM) * SNAP_MM
        val rotation = if (b.rotations.any { kotlin.math.abs(it - p.rotation) < 1e-9 }) p.rotation else state.pose.rotation
        return Pose(snap(p.x.coerceIn(b.minX, b.maxX)), snap(p.y.coerceIn(b.minY, b.maxY)), rotation)
    }

    fun quickFit(p: Pose): FitResult {
        val s = verifier.scenario
        return current!!.fits.getValue(state.lid.id).check(s.bodies(s.editable to p).first { it.ref == s.editable })
    }

    private fun evaluate(pose: Pose, source: String) {
        val ticket = ++evaluationTicket
        val v = verifier
        val b = current!!
        state = state.copy(evaluating = true)
        worker.execute {
            if (ticket != evaluationTicket) return@execute
            val t0 = SystemClock.uptimeMillis()
            val verdict = v.evaluate(pose)
            val t1 = SystemClock.uptimeMillis()
            val tracks = tracksFor(b, verdict)
            Log.i(TAG, "TIMING evaluate $source ${t1 - t0} ms tracks ${SystemClock.uptimeMillis() - t1} ms")
            post {
                if (ticket != evaluationTicket) return@post
                applyVerdict(verdict, source, tracks)
            }
        }
    }

    private fun tracksFor(b: LoadedBoard, verdict: RepairVerdict): Pair<List<Track>, TrackGeometry?>? {
        val reroute = verdict.reroute?.takeIf { it.ok && verdict.pass } ?: return null
        val edited = verifierFor(b, verdict.variant.id).editedTracks(reroute)
        val added = reroute.routes.flatMap { r -> r.path.points.zipWithNext().map { (a, c) -> "${a.x},${a.y}-${c.x},${c.y}" } }.toSet()
        return edited to BoardGeometry.tracks(b.board.outlineBounds, b.scale, edited, added, b.geometry?.initialTracks)
    }

    private fun verifierFor(b: LoadedBoard, lid: String) = b.verifiers.getValue(lid)

    private fun applyVerdict(verdict: RepairVerdict, source: String, tracks: Pair<List<Track>, TrackGeometry?>?) {
        val b = current ?: return
        publishScene(tracks?.first ?: b.board.tracks, verdict.pose, tracks?.second)
        state = state.copy(pose = verdict.pose, verdict = verdict, liveFit = verdict.fit, evaluating = false, poseSource = source)
        onStateChanged(state)
    }

    private fun publishScene(tracks: List<Track>, pose: Pose, geometry: TrackGeometry?) {
        scene = SceneModel(state.spec.id, tracks, pose, geometry)
        sceneVersion++
    }

    private fun nearestClear() {
        val v = verifier
        val b = current!!
        val ticket = ++evaluationTicket
        state = state.copy(evaluating = true, message = "Searching the allowed box on a %.1f mm grid".us(NearestClearPose.STEP))
        worker.execute {
            val t0 = SystemClock.uptimeMillis()
            val result = NearestClearPose.search(v)
            val t1 = SystemClock.uptimeMillis()
            val tracks = result.verdict?.let { tracksFor(b, it) }
            Log.i(TAG, "TIMING nearest ${t1 - t0} ms tracks ${SystemClock.uptimeMillis() - t1} ms")
            post {
                if (ticket != evaluationTicket) return@post
                val verdict = result.verdict
                if (verdict == null) {
                    state = state.copy(evaluating = false, message = "No pose in the allowed box passes all four checks")
                } else {
                    applyVerdict(verdict, "Nearest clear pose", tracks)
                    state = state.copy(
                        nearest = NearestView(verdict.pose, verdict.pass, result.posesTried, result.fullEvaluations, result.millis, verdict.fit?.lateralGapToNearestRib, verdict.fit?.worstCaseMargin),
                        message = "Nearest clear pose: ${result.posesTried} poses screened, ${result.fullEvaluations} fully verified in ${"%.0f".us(result.millis)} ms",
                    )
                }
                onStateChanged(state)
            }
        }
    }

    private fun replay(trialId: String) {
        val trial = recorded.firstOrNull { it.trialId == trialId } ?: return
        val variant = state.spec.lid(trial.variantId)
        if (variant.id != state.lid.id) state = state.copy(lid = variant)
        runLoop(ReplayTransport(trial.replies), trial.trialId, trial.goal, RECORDED, Long.MAX_VALUE, trial.proposalToExportMillis)
    }

    private fun tryLive() {
        val goal = "Clear the ${state.lid.label} rib with the smallest move from ${state.spec.editable.ref}'s current position."
        runLoop(RelayTransport(state.relayUrl), "live-${System.currentTimeMillis() / 1000}", goal, LIVE, RepairLoop.DEADLINE_MS, null)
    }

    private fun runLoop(transport: ModelTransport, trialId: String, goal: String, source: String, deadline: Long, recordedMillis: Double?) {
        if (state.aiBusy) return
        val v = verifier
        val b = current!!
        val start = v.scenario.startPose
        val ticket = ++evaluationTicket
        state = state.copy(
            aiBusy = true,
            pose = start,
            export = null,
            nearest = null,
            liveFit = quickFit(start),
            ai = AiRun(source, trialId, goal, emptyList(), RepairLoop.MAX_CALLS, if (source == LIVE) "Asking Claude Sonnet 5.5 through the local relay" else "Replaying ${trialId.replace('-', ' ')}", false, false, recordedMillis, 0.0),
        )
        publishScene(current!!.board.tracks, start, null)
        ai.execute {
            val outcome = RepairLoop(v, transport, deadlineMillis = deadline).run(trialId, goal)
            val tracks = outcome.accepted?.verdict?.let { tracksFor(b, it) }
            post {
                if (ticket != evaluationTicket) return@post
                reveal(outcome, source, 0, recordedMillis, tracks)
            }
        }
    }

    private fun attemptView(a: com.tracelab.engine.ai.Attempt): AttemptView {
        val verdict = a.verdict
        val failed = verdict?.checks?.firstOrNull { !it.pass }?.id
        val kind = when {
            a.proposal == null -> AttemptKind.SCHEMA
            verdict?.pass == true -> AttemptKind.ACCEPTED
            else -> AttemptKind.REJECTED
        }
        val headline = when (kind) {
            AttemptKind.SCHEMA -> if (a.reply.stopReason == "max_tokens") "No pose returned. The reply hit the ${RepairLoop.MAX_TOKENS}-token cap before the JSON." else "No pose returned. ${a.feedback.lineSequence().first()}"
            AttemptKind.REJECTED -> verdict?.checks?.firstOrNull { !it.pass }?.measured ?: a.feedback.lineSequence().first()
            AttemptKind.ACCEPTED -> "All four checks pass."
        }
        return AttemptView(a.call, a.proposal?.pose, kind, failed, headline, verdict?.fit?.lateralGapToNearestRib, verdict?.fit?.worstCaseMargin, a.reply.millis, a.reply.requestId, a.reply.costUsd)
    }

    private fun reveal(outcome: TrialOutcome, source: String, shown: Int, recordedMillis: Double?, tracks: Pair<List<Track>, TrackGeometry?>?) {
        val views = outcome.attempts.take(shown + 1).map(::attemptView)
        val done = shown + 1 >= outcome.attempts.size
        val seconds = (recordedMillis ?: outcome.totalMillis) / 1000
        val status = when {
            !done -> "Call ${shown + 1} of ${outcome.attempts.size}: rejected by the Kotlin checks, retrying with measured feedback"
            outcome.accepted != null && recordedMillis != null -> "Accepted on call ${outcome.calls} · exported in %.1f s".us(seconds)
            outcome.accepted != null -> "Accepted on call ${outcome.calls} · %.1f s live".us(seconds)
            else -> "Stopped: ${outcome.stoppedBecause}"
        }
        state = state.copy(
            ai = AiRun(source, outcome.trialId, outcome.goal, views, outcome.attempts.size, status, done && outcome.accepted != null, done && outcome.rejectThenAccept, recordedMillis ?: outcome.totalMillis.takeIf { outcome.accepted != null }, outcome.costUsd),
            aiBusy = !done,
        )
        val attempt = outcome.attempts.getOrNull(shown)
        val verdict = attempt?.verdict
        if (verdict != null) applyVerdict(verdict, "$source · call ${attempt.call}", if (verdict.pass) tracks else null) else onStateChanged(state)
        if (!done) {
            val ticket = evaluationTicket
            main.postDelayed({ if (ticket == evaluationTicket) reveal(outcome, source, shown + 1, recordedMillis, tracks) }, REVEAL_MS)
        }
    }

    private fun thermal(enabled: Boolean, amps: Double) {
        if (!enabled) {
            state = state.copy(thermal = state.thermal.copy(enabled = false))
            sceneVersion++
            return
        }
        val b = current ?: return
        val requested = System.nanoTime()
        state = state.copy(thermal = state.thermal.copy(enabled = true, amps = amps, label = b.spec.load.case(amps).label))
        sceneVersion++
        heat.execute { solveThermal(b, amps, requested) }
    }

    private fun solveThermal(b: LoadedBoard, amps: Double, requestedAt: Long) {
        val model = b.thermalModel ?: return
        val system = b.thermalSystem ?: return
        val load = b.spec.load.case(amps)
        val s = thermalSolver.solve(system, model.power(load))
        val top = FloatArray(model.nx * model.ny) { k -> s.temperatureC[0][k].toFloat() }
        post {
            if (state.spec.id != b.spec.id || state.thermal.amps != amps) return@post
            state = state.copy(thermal = ThermalView(state.thermal.enabled, amps, s.peakRiseC(load.ambientC), top, model.nx, model.ny, model.problem.inside, load.ambientC, b.maxC, load.label, requestedAt))
            sceneVersion++
            onStateChanged(state)
        }
    }

    private fun poseInput(p: Pose, fit: FitResult) {
        onPoseInput(p, fit)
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
        val b = current ?: return
        val spec = b.spec
        val lid = state.lid.id.lowercase()
        worker.execute {
            val patched = BoardPatcher.apply(b.board, reroute, spec.editable.ref)
            val name = "${spec.stem}-tracelab-lid-$lid.kicad_pcb"
            exportDir.mkdirs()
            File(exportDir, name).writeText(patched.text)
            File(exportDir, "${spec.stem}-tracelab-lid-$lid.json").writeText(
                Json.write(
                    linkedMapOf(
                        "board" to spec.id,
                        "part" to spec.editable.ref,
                        "pose" to linkedMapOf("x" to verdict.pose.x, "y" to verdict.pose.y, "rotation" to verdict.pose.rotation),
                        "lid" to state.lid.id,
                        "checks" to verdict.checks.map { linkedMapOf("id" to it.id.name, "pass" to it.pass, "measured" to it.measured) },
                        "removedSegments" to patched.summary.removedSegments,
                        "addedSegments" to patched.summary.addedSegments,
                        "next" to "Open in KiCad 8 and refill zones (B) before running DRC.",
                    ),
                    "  ",
                ),
            )
            val sha = BoardFiles.sha256(patched.text.toByteArray())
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
        loader.shutdownNow()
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
        val out = v?.paths?.firstOrNull { it.spec.id == s.spec.paths.output.id }?.lengthMm
        val loaded = current != null && current?.geometry != null
        return listOf(
            "ready=true",
            "busy=${s.evaluating || s.aiBusy || !loaded}",
            "readyMs=${s.readyMs ?: ""}",
            "board=${s.spec.id}",
            "boardIndex=${s.boardIndex}",
            "lid=${s.lid.id}",
            "ref=${s.spec.editable.ref}",
            "part=${"%.3f,%.3f,%.0f".us(s.pose.x, s.pose.y, s.pose.rotation)}",
            "source=${s.poseSource}",
            "fit=${fit?.status?.label.orEmpty()}",
            "nominalMm=${fit?.nominalMargin?.let { "%.2f".us(it) }.orEmpty()}",
            "worstMm=${fit?.worstCaseMargin?.let { "%.2f".us(it) }.orEmpty()}",
            "planGapMm=${fit?.lateralGapToNearestRib?.let { "%.3f".us(it) }.orEmpty()}",
            "xyLimitMm=${"%.2f".us(s.xyLimitMm)}",
            "checks=$checks",
            "verdict=${if (v == null) "" else if (v.pass) "pass" else "fail"}",
            "rerouted=${v?.reroute?.reroutedPads ?: 0}",
            "outputMm=${out?.let { "%.2f".us(it) }.orEmpty()}",
            "ai=${s.ai?.let { "${it.source}/${it.trialId}/${it.attempts.size} calls/${if (it.accepted) "accepted" else if (s.aiBusy) "running" else "stopped"}" }.orEmpty()}",
            "aiGapsMm=${s.ai?.attempts?.joinToString(",") { a -> a.planGapMm?.let { "%.3f".us(it) } ?: "none" }.orEmpty()}",
            "aiSeconds=${s.ai?.proposalToExportMillis?.takeIf { s.ai.accepted }?.let { "%.1f".us(it / 1000) }.orEmpty()}",
            "rejectThenAccept=${s.ai?.rejectThenAccept ?: false}",
            "nearest=${s.nearest?.pose?.let { "%.3f,%.3f,%.0f".us(it.x, it.y, it.rotation) }.orEmpty()}",
            "explode=${"%.2f".us(s.explode)}",
            "thermal=${if (s.thermal.enabled) "on" else "off"}",
            "peakRiseC=${s.thermal.peakRiseC?.takeIf { s.thermal.enabled }?.let { "%.1f".us(it) }.orEmpty()}",
            "loadA=${"%.1f".us(s.thermal.amps)}",
            "loadSteps=${s.spec.load.steps.joinToString(",") { "%.1f".us(it) }}",
            "probes=${s.probes?.let { "${it.agreed}/${it.total}" }.orEmpty()}",
            "export=${s.export?.sha256?.take(12).orEmpty()}",
            "sheet=${if (s.sheetOpen) "open" else "closed"}",
            metrics.readback(),
        ).joinToString("; ")
    }

    sealed class Command {
        data class SelectBoard(val index: Int) : Command()
        data class SelectLid(val id: String) : Command()
        data class DragBy(val dxMm: Double, val dyMm: Double) : Command()
        data object DragEnd : Command()
        data class Place(val pose: Pose, val source: String) : Command()
        data object Reset : Command()
        data object NearestClear : Command()
        data class ReplayRecorded(val trialId: String) : Command()
        data object TryLive : Command()
        data class Explode(val fraction: Float) : Command()
        data class Thermal(val enabled: Boolean, val amps: Double? = null) : Command()
        data class LoadStep(val index: Int) : Command()
        data object Export : Command()
        data class Sheet(val open: Boolean) : Command()
        data class ProbesMeasured(val report: ProbeReport) : Command()
    }

    companion object {
        const val RECORDED_RUN = "recorded-ai-run.json"
        const val RECORDED = "Recorded AI run"
        const val LIVE = "Live AI"
        const val TAG = "TRACELAB"
        const val SNAP_MM = 0.05
        const val REVEAL_MS = 2500L
        const val AMBIENT_C = 25.0
        const val LEGEND_STEP_C = 5.0
        const val LEGEND_HEADROOM = 1.15
        val TRIALS = listOf("trial-1", "trial-2", "trial-3")
    }
}

fun String.us(vararg args: Any?): String = String.format(java.util.Locale.US, this, *args)
