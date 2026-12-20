package com.tracelab.app.session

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
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil

enum class Cue { CLEAR, REJECT, SAVED }

enum class AttemptKind(val tag: String) {
    SCHEMA("Schema reject"),
    OUT_OF_BOUNDS("Out of bounds"),
    REJECTED("reject"),
    LATE("Too late"),
    ACCEPTED("Accepted"),
}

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
    val needsRelay: Boolean = false,
) {
    val live get() = source == Workbench.LIVE
}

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
    val pending: Boolean = true,
)

data class ProbeReport(val agreed: Int, val total: Int, val worstDeltaMm: Double)

data class Revision(val boardId: String, val lidId: String, val serial: Int)

data class ExportView(
    val revision: Revision,
    val pose: Pose,
    val fileName: String,
    val path: String,
    val sha256: String?,
    val removed: Int,
    val added: Int,
    val error: String?,
) {
    val ok get() = error == null
}

private class ExportJob(
    val revision: Revision,
    val pose: Pose,
    val pcbName: String,
    val pcbBytes: ByteArray,
    val sidecarName: String,
    val sidecar: String,
    val sha256: String,
    val removed: Int,
    val added: Int,
)

private data class ThermalRequest(val epoch: Int, val boardId: String, val amps: Double, val requestedAt: Long)

data class WorkbenchState(
    val ready: Boolean = false,
    val interactive: Boolean = false,
    val readyMs: Long? = null,
    val checksMs: Long? = null,
    val loadingStep: String = "Parsing the KiCad 8 board",
    val spec: BoardSpec = Boards.ALL.first(),
    val counts: BoardCounts? = null,
    val layers: List<LayerStats> = emptyList(),
    val boardThicknessMm: Double = 0.0,
    val lid: LidVariant = Boards.ALL.first().lid(Boards.ALL.first().heroLid),
    val pose: Pose = Pose(0.0, 0.0, 0.0),
    val startPose: Pose = Pose(0.0, 0.0, 0.0),
    val revision: Revision = Revision("", "", 0),
    val dragging: Boolean = false,
    val liveFit: FitResult? = null,
    val xyLimitMm: Double = 0.0,
    val zTolerances: List<Pair<String, Double>> = emptyList(),
    val verdict: RepairVerdict? = null,
    val verdictRevision: Revision? = null,
    val evaluating: Boolean = false,
    val searching: Boolean = false,
    val poseSource: String = "As designed",
    val ai: AiRun? = null,
    val aiBusy: Boolean = false,
    val aiRunId: Int? = null,
    val nearest: NearestView? = null,
    val explode: Float = 0f,
    val thermal: ThermalView = ThermalView(false, Boards.ALL.first().load.default, null, null, 0, 0, null, 25.0, 95.0, ""),
    val boardEpoch: Int = 0,
    val probes: ProbeReport? = null,
    val export: ExportView? = null,
    val sheetOpen: Boolean = false,
    val relayUrl: String = DEFAULT_RELAY,
    val message: String? = null,
) {
    val unedited get() = pose == startPose
    val verified get() = verdict != null && verdictRevision == revision
    val fitPass get() = verdict?.checks?.firstOrNull { it.id == CheckId.FIT }?.pass
    val repaired get() = verified && verdict?.repaired == true
    val exportReady get() = repaired && !dragging && !aiBusy && !evaluating && !searching
    val visibleExport get() = export?.takeIf { it.revision == revision }
    val stackupShown get() = ready && stackupVisible(explode, sheetOpen)
    val checksShown get() = ready && !sheetOpen && !stackupVisible(explode, sheetOpen)
    val boardIndex get() = Boards.ALL.indexOf(spec) + 1

    companion object {
        const val DEFAULT_RELAY = "http://10.0.2.2:8787"
        const val STACKUP_FROM = 0.5f

        fun stackupVisible(explode: Float, sheetOpen: Boolean) = explode > STACKUP_FROM && !sheetOpen
    }
}

class SceneModel(
    val boardId: String,
    val revision: Revision,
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
    val zTolerances: List<Pair<String, Double>>,
    val stats: List<LayerStats>,
    val scale: Double,
) {
    @Volatile var geometry: BoardGeometry? = null
    @Volatile var thermalModel: BoardThermalModel? = null
    @Volatile var thermalSystem: ThermalSystem? = null
    @Volatile var maxC: Double = 95.0
}

class Workbench(
    private val assets: (String) -> String,
    private val exportDir: File,
    private val lanes: Lanes = AndroidLanes(),
    private val meshing: Meshing = SceneMeshing,
    private val liveTransport: (String) -> ModelTransport = { url -> RelayTransport(url) },
) {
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
    private var serial = 0
    @Volatile private var liveSerial = 0
    private var aiSerial = 0
    private var aiStopped = AtomicBoolean()
    private var boardEpoch = 0
    private val thermalWanted = AtomicReference<ThermalRequest?>(null)
    @Volatile private var thermalSolved: ThermalRequest? = null
    @Volatile private var closed = false
    private var heardPass: Boolean? = null
    private val loading = HashSet<String>()
    private var wanted = ""
    val metrics = Metrics()
    var pendingInputAt = 0L
        private set
    @Volatile var frameThread = ""
    @Volatile var sceneStats = ""
    @Volatile private var inputThread = ""
    @Volatile private var postThread = ""

    val current: LoadedBoard? get() = boards[state.spec.id]
    fun loaded(id: String): LoadedBoard? = boards[id]
    val verifier: RepairVerifier get() = current!!.verifiers.getValue(state.lid.id)
    val enclosure: Enclosure get() = verifier.scenario.enclosure

    var onStateChanged: (WorkbenchState) -> Unit = {}
    var onCue: (Cue) -> Unit = {}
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

    private val worker get() = lanes.worker
    private val loader get() = lanes.loader
    private val heat get() = lanes.heat
    private val mesh get() = lanes.mesh
    private val ai get() = lanes.ai

    private fun load(spec: BoardSpec, started: Long) {
        if (boards.containsKey(spec.id)) {
            loadedOnMain(spec.id)
            return
        }
        if (!loading.add(spec.id)) return
        loader.execute {
            val loaded = try {
                parse(spec, started)
            } catch (e: Exception) {
                Log.e(TAG, "load ${spec.id} failed", e)
                post {
                    loading.remove(spec.id)
                    state = state.copy(message = "Couldn't load ${spec.title}: ${e.message ?: e.javaClass.simpleName}")
                    onStateChanged(state)
                }
                return@execute
            }
            mesh.execute {
                val g = meshing.board(loaded.board, spec.editable.ref, loaded.scale)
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

    private fun parse(spec: BoardSpec, started: Long): LoadedBoard {
        val dir = "board/${spec.workingDir}"
        val parsed = Board.parse(assets("$dir/${spec.stem}.kicad_pcb"))
        val scale = BoardScene.scaleFor(parsed.outlineBounds)
        Log.i(TAG, "STARTUP ${spec.id} parsed ${SystemClock.uptimeMillis() - started} ms")
        post { if (!state.ready) state = state.copy(loadingStep = "Building the enclosure and copper graph") }
        val rules = BoardFiles.rules(assets("$dir/${spec.stem}.kicad_pro"), parsed)
        val verifiers = spec.lids.associate { it.id to RepairVerifier(spec, parsed, rules, it) }
        val fits = verifiers.mapValues { (_, v) -> FitVerifier(v.scenario.enclosure) }
        val body = verifiers.values.first().scenario.body()
        val fit = fits.values.first()
        return LoadedBoard(spec, parsed, rules, verifiers, fits, fit.planLimit(body), fit.zTolerances(body), BoardGeometry.layerStats(parsed).values.toList(), scale)
    }

    private fun loadedOnMain(id: String) {
        if (wanted == id && (state.spec.id != id || !state.ready || current == null)) show(id)
    }

    private fun nextRevision(spec: BoardSpec = state.spec, lid: LidVariant = state.lid): Revision {
        serial++
        liveSerial = serial
        return Revision(spec.id, lid.id, serial)
    }

    private fun show(id: String) {
        val b = boards.getValue(id)
        val spec = b.spec
        val lid = spec.lid(spec.heroLid)
        val v = b.verifiers.getValue(lid.id)
        val start = v.scenario.startPose
        val model = b.thermalModel
        cancelAi(null)
        boardEpoch++
        heardPass = null
        state = state.copy(
            ready = true,
            spec = spec,
            counts = b.board.counts(),
            layers = b.stats,
            boardThicknessMm = b.board.thickness,
            lid = lid,
            pose = start,
            startPose = start,
            revision = nextRevision(spec, lid),
            dragging = false,
            xyLimitMm = b.xyLimitMm,
            zTolerances = b.zTolerances,
            verdict = null,
            verdictRevision = null,
            evaluating = false,
            searching = false,
            poseSource = "As designed",
            ai = null,
            nearest = null,
            thermal = ThermalView(state.thermal.enabled, spec.load.default, null, null, model?.nx ?: 0, model?.ny ?: 0, model?.problem?.inside, AMBIENT_C, b.maxC, spec.load.case(spec.load.default).label),
            boardEpoch = boardEpoch,
            probes = null,
            export = null,
            message = null,
        )
        publishScene(b.board.tracks, start, null)
        state = state.copy(liveFit = quickFit(start))
        evaluate("As designed")
        if (model != null && state.thermal.enabled) requestThermal(b, spec.load.default)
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
            if (state.thermal.enabled) requestThermal(b, state.thermal.amps)
        }
    }

    fun markInteractive(readyMs: Long) {
        if (state.interactive) return
        state = state.copy(interactive = true, readyMs = readyMs)
        Log.i(TAG, "STARTUP interactive $readyMs ms after process start")
        Boards.ALL.forEach { load(it, SystemClock.uptimeMillis()) }
    }

    fun markChecked(checksMs: Long) {
        if (state.checksMs != null || !state.interactive) return
        state = state.copy(checksMs = checksMs)
        Log.i(TAG, "STARTUP checks shown $checksMs ms after process start")
    }

    fun send(command: Command) {
        if (!state.ready || closed) return
        inputThread = Thread.currentThread().name
        when (command) {
            is Command.SelectBoard -> selectBoard(command.index)
            is Command.SelectLid -> state.spec.lids.firstOrNull { it.id == command.id }?.let { selectLid(it) }
            is Command.DragBy -> {
                if (current == null) return
                pendingInputAt = System.nanoTime()
                metrics.moveEvents++
                dragBy(command.dxMm, command.dyMm)
            }
            Command.DragEnd -> if (state.dragging) {
                state = state.copy(dragging = false)
                evaluate("Dragged")
            }
            is Command.Place -> {
                if (current == null) return
                pendingInputAt = System.nanoTime()
                metrics.moveEvents++
                val p = clamp(command.pose)
                val fit = quickFit(p)
                poseInput(p, fit)
                commitPose(p, command.source, fit = fit)
                evaluate(command.source)
            }
            Command.Reset -> {
                commitPose(verifier.scenario.startPose, "As designed")
                state = state.copy(ai = null)
                evaluate("As designed")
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
        val pending = wanted != state.spec.id
        wanted = spec.id
        if (spec.id == state.spec.id) {
            if (pending) state = state.copy(message = null)
            return
        }
        if (boards.containsKey(spec.id)) {
            show(spec.id)
            return
        }
        state = state.copy(message = "Loading ${spec.title}")
        load(spec, SystemClock.uptimeMillis())
    }

    private fun selectLid(variant: LidVariant) {
        if (variant.id == state.lid.id) return
        cancelAi(null)
        state = state.copy(lid = variant, ai = null, probes = null)
        commitPose(state.pose, state.poseSource)
        evaluate(state.poseSource)
    }

    private fun dragBy(dxMm: Double, dyMm: Double) {
        val p = clamp(Pose(state.pose.x + dxMm, state.pose.y + dyMm, state.pose.rotation))
        val fit = quickFit(p)
        poseInput(p, fit)
        commitPose(p, "Dragged", dragging = true, fit = fit)
    }

    private fun commitPose(p: Pose, source: String, dragging: Boolean = false, fit: FitResult? = null, cancel: Boolean = true) {
        if (cancel) cancelAi("the part was moved by hand")
        state = state.copy(
            revision = nextRevision(),
            pose = p,
            poseSource = source,
            dragging = dragging,
            verdict = null,
            verdictRevision = null,
            evaluating = false,
            searching = false,
            nearest = null,
            probes = state.probes.takeIf { p == state.pose },
            message = null,
            liveFit = fit ?: quickFit(p),
        )
        publishScene(current!!.board.tracks, p, null)
    }

    private fun cancelAi(reason: String?) {
        aiStopped.set(true)
        val run = state.ai
        state = state.copy(
            aiBusy = false,
            aiRunId = null,
            ai = when {
                run == null || reason == null -> null
                state.aiRunId != null -> run.copy(status = "Stopped: $reason", accepted = false)
                else -> run.takeUnless { it.accepted }
            },
        )
    }

    private fun clamp(p: Pose): Pose {
        val b = state.spec.bounds
        fun snap(v: Double) = Math.round(v / SNAP_MM) * SNAP_MM
        val rotation = if (b.rotations.any { kotlin.math.abs(it - p.rotation) < 1e-9 }) p.rotation else state.pose.rotation
        return Pose(snap(p.x.coerceIn(b.minX, b.maxX)), snap(p.y.coerceIn(b.minY, b.maxY)), rotation)
    }

    fun quickFit(p: Pose): FitResult {
        return current!!.fits.getValue(state.lid.id).check(verifier.scenario.body(p))
    }

    private fun evaluate(source: String) {
        val rev = state.revision
        val pose = state.pose
        val v = verifier
        val b = current!!
        state = state.copy(evaluating = true)
        worker.execute {
            if (rev.serial != liveSerial) return@execute
            val t0 = SystemClock.uptimeMillis()
            val result = try {
                val verdict = v.evaluate(pose)
                Result.success(verdict to tracksFor(b, verdict))
            } catch (e: Exception) {
                Log.e(TAG, "evaluate failed", e)
                Result.failure(e)
            }
            Log.i(TAG, "TIMING evaluate $source ${SystemClock.uptimeMillis() - t0} ms")
            post {
                if (state.revision != rev) return@post
                result.fold(
                    onSuccess = { (verdict, tracks) -> applyVerdict(rev, verdict, source, tracks) },
                    onFailure = { e ->
                        state = state.copy(evaluating = false, message = "The checks failed to run: ${e.message ?: e.javaClass.simpleName}")
                        onStateChanged(state)
                    },
                )
            }
        }
    }

    private fun tracksFor(b: LoadedBoard, verdict: RepairVerdict): Pair<List<Track>, TrackGeometry?>? {
        val reroute = verdict.reroute?.takeIf { it.ok && verdict.pass } ?: return null
        val edited = b.verifiers.getValue(verdict.variant.id).editedTracks(reroute)
        val added = reroute.routes.flatMap { r -> r.path.points.zipWithNext().map { (a, c) -> "${a.x},${a.y}-${c.x},${c.y}" } }.toSet()
        return edited to meshing.tracks(b, edited, added)
    }

    private fun applyVerdict(rev: Revision, verdict: RepairVerdict, source: String, tracks: Pair<List<Track>, TrackGeometry?>?) {
        val b = current ?: return
        if (rev != state.revision || verdict.pose != state.pose || verdict.variant.id != state.lid.id) return
        publishScene(tracks?.first ?: b.board.tracks, state.pose, tracks?.second)
        state = state.copy(verdict = verdict, verdictRevision = rev, liveFit = verdict.fit ?: state.liveFit, evaluating = false, poseSource = source)
        if (!source.startsWith(RECORDED) && !source.startsWith(LIVE)) hear(verdict.pass)
        onStateChanged(state)
    }

    private fun hear(pass: Boolean) {
        val before = heardPass
        heardPass = pass
        if (before != null && before != pass) onCue(if (pass) Cue.CLEAR else Cue.REJECT)
    }

    private fun publishScene(tracks: List<Track>, pose: Pose, geometry: TrackGeometry?) {
        scene = SceneModel(state.spec.id, state.revision, tracks, pose, geometry)
        sceneVersion++
    }

    private fun nearestClear() {
        if (state.searching) return
        cancelAi(null)
        val v = verifier
        val b = current!!
        val rev = state.revision
        state = state.copy(searching = true, message = "Searching the allowed box on a %.1f mm grid".us(NearestClearPose.STEP))
        val stale = { closed || liveSerial != rev.serial }
        lanes.search.execute {
            val t0 = SystemClock.uptimeMillis()
            val result = try {
                NearestClearPose.search(v, cancelled = stale).let { r -> Result.success(r to r.verdict?.takeUnless { stale() }?.let { tracksFor(b, it) }) }
            } catch (e: Exception) {
                Log.e(TAG, "nearest clear failed", e)
                Result.failure(e)
            }
            Log.i(TAG, "TIMING nearest ${SystemClock.uptimeMillis() - t0} ms")
            post {
                if (state.revision != rev) return@post
                state = state.copy(searching = false)
                val (search, tracks) = result.getOrElse { e ->
                    state = state.copy(message = "The search failed: ${e.message ?: e.javaClass.simpleName}")
                    onStateChanged(state)
                    return@post
                }
                val verdict = search.verdict
                if (verdict == null) {
                    state = state.copy(message = "No pose in the allowed box passes all four checks")
                } else {
                    commitPose(verdict.pose, "Nearest clear pose")
                    applyVerdict(state.revision, verdict, "Nearest clear pose", tracks)
                    state = state.copy(
                        nearest = NearestView(verdict.pose, verdict.pass, search.posesTried, search.fullEvaluations, search.millis, verdict.fit?.lateralGapToNearestRib, verdict.fit?.worstCaseMargin),
                        message = "Nearest clear pose: ${search.posesTried} poses screened, ${search.fullEvaluations} fully verified in ${"%.0f".us(search.millis)} ms",
                    )
                }
                onStateChanged(state)
            }
        }
    }

    private fun replay(trialId: String) {
        if (state.aiBusy) return
        val trial = recorded.firstOrNull { it.trialId == trialId } ?: return
        val variant = state.spec.lid(trial.variantId)
        if (variant.id != state.lid.id) selectLid(variant)
        runLoop(ReplayTransport(trial.replies), trial.trialId, trial.goal, RECORDED, Long.MAX_VALUE, trial.proposalToExportMillis)
    }

    private fun tryLive() {
        if (state.aiBusy) return
        val goal = "Clear the ${state.lid.label} rib with the smallest move from ${state.spec.editable.ref}'s current position."
        runLoop(liveTransport(state.relayUrl), "live-${System.currentTimeMillis() / 1000}", goal, LIVE, RepairLoop.DEADLINE_MS, null)
    }

    private fun runLoop(transport: ModelTransport, trialId: String, goal: String, source: String, deadline: Long, recordedMillis: Double?) {
        if (state.aiBusy) return
        val v = verifier
        val b = current!!
        commitPose(v.scenario.startPose, "As designed")
        val id = ++aiSerial
        val stopped = AtomicBoolean(false)
        aiStopped = stopped
        state = state.copy(
            aiBusy = true,
            aiRunId = id,
            ai = AiRun(source, trialId, goal, emptyList(), RepairLoop.MAX_CALLS, if (source == LIVE) "Asking Claude Sonnet 5.5 through the local relay" else "Replaying ${trialId.replace('-', ' ')}", false, false, recordedMillis, 0.0),
        )
        evaluate("As designed")
        ai.execute {
            val result = try {
                val outcome = RepairLoop(v, transport, deadlineMillis = deadline, cancelled = { closed || stopped.get() }).run(trialId, goal)
                Result.success(outcome to outcome.accepted?.verdict?.let { tracksFor(b, it) })
            } catch (e: Exception) {
                Log.e(TAG, "AI run failed", e)
                Result.failure(e)
            }
            post {
                if (state.aiRunId != id) return@post
                result.fold(
                    onSuccess = { (outcome, tracks) -> reveal(id, outcome, source, 0, recordedMillis, tracks) },
                    onFailure = { e ->
                        state = state.copy(aiBusy = false, aiRunId = null, ai = state.ai?.copy(status = "Stopped: ${e.message ?: e.javaClass.simpleName}"))
                        onStateChanged(state)
                    },
                )
            }
        }
    }

    private fun attemptView(a: com.tracelab.engine.ai.Attempt): AttemptView {
        val verdict = a.verdict
        val failed = verdict?.checks?.firstOrNull { !it.pass }?.id
        val kind = when {
            a.late -> AttemptKind.LATE
            a.proposal == null -> AttemptKind.SCHEMA
            verdict?.inBounds == false -> AttemptKind.OUT_OF_BOUNDS
            verdict?.repaired == true -> AttemptKind.ACCEPTED
            else -> AttemptKind.REJECTED
        }
        val headline = when (kind) {
            AttemptKind.LATE -> "The reply arrived after the ${RepairLoop.DEADLINE_MS / 1000} s limit, so it was not checked."
            AttemptKind.SCHEMA -> if (a.reply.stopReason == "max_tokens") "No pose returned. The reply hit the ${RepairLoop.MAX_TOKENS}-token cap before the JSON." else "No pose returned. ${a.feedback.lineSequence().first()}"
            AttemptKind.OUT_OF_BOUNDS -> "Outside the allowed area. The part stays where it was."
            AttemptKind.REJECTED -> verdict?.checks?.firstOrNull { !it.pass }?.measured ?: a.feedback.lineSequence().first()
            AttemptKind.ACCEPTED -> "All four checks pass."
        }
        return AttemptView(a.call, a.proposal?.pose, kind, failed, headline, verdict?.fit?.lateralGapToNearestRib, verdict?.fit?.worstCaseMargin, a.reply.millis, a.reply.requestId, a.reply.costUsd)
    }

    private fun reveal(id: Int, outcome: TrialOutcome, source: String, shown: Int, recordedMillis: Double?, tracks: Pair<List<Track>, TrackGeometry?>?) {
        if (state.aiRunId != id) return
        val views = outcome.attempts.take(shown + 1).map(::attemptView)
        val done = shown + 1 >= outcome.attempts.size
        val seconds = (recordedMillis ?: outcome.totalMillis) / 1000
        val needsRelay = done && outcome.accepted == null && source == LIVE && outcome.stoppedBecause.startsWith("provider refused")
        val status = when {
            !done -> "Call ${shown + 1} of ${outcome.attempts.size}: ${retryReason(outcome.attempts[shown])}"
            outcome.accepted != null && recordedMillis != null -> "Accepted on call ${outcome.calls} · the recorded run exported in %.1f s".us(seconds)
            outcome.accepted != null -> "Accepted on call ${outcome.calls} in %.1f s · not saved yet".us(seconds)
            else -> stoppedStatus(outcome.stoppedBecause)
        }
        state = state.copy(
            ai = AiRun(source, outcome.trialId, outcome.goal, views, outcome.attempts.size, status, done && outcome.accepted != null, done && outcome.rejectThenAccept, recordedMillis ?: outcome.totalMillis.takeIf { outcome.accepted != null }, outcome.costUsd, needsRelay),
            aiBusy = !done,
            aiRunId = if (done) null else id,
        )
        val attempt = outcome.attempts.getOrNull(shown)
        if (attempt != null) {
            val accepted = views.last().kind == AttemptKind.ACCEPTED
            heardPass = accepted
            onCue(if (accepted) Cue.CLEAR else Cue.REJECT)
        }
        val verdict = attempt?.verdict
        if (verdict != null && verdict.inBounds) {
            val label = "$source · call ${attempt.call}"
            commitPose(verdict.pose, label, cancel = false)
            applyVerdict(state.revision, verdict, label, if (verdict.pass) tracks else null)
        } else {
            onStateChanged(state)
        }
        if (!done) lanes.postDelayed(REVEAL_MS) { if (!closed) reveal(id, outcome, source, shown + 1, recordedMillis, tracks) }
    }

    private fun retryReason(a: com.tracelab.engine.ai.Attempt): String = when (attemptView(a).kind) {
        AttemptKind.SCHEMA -> if (a.reply.stopReason == "max_tokens") "no pose returned (token limit)" else "no pose returned"
        AttemptKind.OUT_OF_BOUNDS -> "outside the allowed area, retrying"
        AttemptKind.LATE -> "too late to check, retrying"
        else -> "rejected by the Kotlin checks, retrying with measured feedback"
    }

    private fun stoppedStatus(reason: String): String = when {
        reason.contains("relay unreachable") -> "Try live needs the optional local relay on ${WorkbenchState.DEFAULT_RELAY.removePrefix("http://")}. Replay runs offline."
        reason.contains("relay HTTP") -> "The local relay refused the call (${reason.substringAfter("relay ").substringBefore(':')}). Replay runs offline."
        reason.contains("malformed") -> "The local relay sent a malformed reply. Replay runs offline."
        reason == "deadline" -> "Stopped at the ${RepairLoop.DEADLINE_MS / 1000} s limit"
        else -> "Stopped: $reason"
    }

    private fun thermal(enabled: Boolean, amps: Double) {
        if (!enabled) {
            state = state.copy(thermal = state.thermal.copy(enabled = false))
            sceneVersion++
            return
        }
        val b = current ?: return
        if (amps == state.thermal.amps && !state.thermal.pending) {
            state = state.copy(thermal = state.thermal.copy(enabled = true))
            sceneVersion++
            return
        }
        requestThermal(b, amps)
    }

    private fun requestThermal(b: LoadedBoard, amps: Double) {
        val request = ThermalRequest(boardEpoch, b.spec.id, amps, System.nanoTime())
        thermalWanted.set(request)
        state = state.copy(thermal = state.thermal.copy(enabled = true, amps = amps, peakRiseC = null, pending = true, label = b.spec.load.case(amps).label))
        sceneVersion++
        heat.execute { solveWanted(b) }
    }

    private fun solveWanted(b: LoadedBoard) {
        val request = thermalWanted.get() ?: return
        if (request.boardId != b.spec.id || request === thermalSolved) return
        val model = b.thermalModel ?: return
        val system = b.thermalSystem ?: return
        val load = b.spec.load.case(request.amps)
        val s = thermalSolver.solve(system, model.power(load))
        thermalSolved = request
        val top = FloatArray(model.nx * model.ny) { k -> s.temperatureC[0][k].toFloat() }
        val peak = s.peakRiseC(load.ambientC)
        post {
            if (thermalWanted.get() !== request || state.boardEpoch != request.epoch) return@post
            state = state.copy(thermal = ThermalView(state.thermal.enabled, request.amps, peak, top, model.nx, model.ny, model.problem.inside, load.ambientC, b.maxC, load.label, request.requestedAt, pending = false))
            sceneVersion++
            onStateChanged(state)
        }
    }

    private fun poseInput(p: Pose, fit: FitResult) {
        onPoseInput(p, fit)
        metrics.inputMillis += (System.nanoTime() - pendingInputAt) / 1e6
    }

    fun inputApplied(now: Long) {
        frameThread = Thread.currentThread().name
        if (pendingInputAt == 0L) return
        metrics.inputFrameMillis += (now - pendingInputAt) / 1e6
        pendingInputAt = 0L
    }

    private fun export() {
        val s = state
        val verdict = s.verdict
        val reroute = verdict?.reroute
        val b = current
        if (!s.exportReady || verdict == null || reroute == null || b == null) {
            state = s.copy(message = if (s.dragging || s.evaluating) "Export waits until this pose is checked" else "Export needs the current pose to pass all four checks")
            return
        }
        val spec = b.spec
        val stem = "${spec.stem}-tracelab-lid-${s.lid.id.lowercase()}"
        val patched = BoardPatcher.apply(b.board, reroute, spec.editable.ref)
        val bytes = patched.text.toByteArray()
        val sha = BoardFiles.sha256(bytes)
        val sidecar = Json.write(
            linkedMapOf(
                "board" to spec.id,
                "part" to spec.editable.ref,
                "pose" to linkedMapOf("x" to verdict.pose.x, "y" to verdict.pose.y, "rotation" to verdict.pose.rotation),
                "lid" to s.lid.id,
                "sha256" to sha,
                "checks" to verdict.checks.map { linkedMapOf("id" to it.id.name, "pass" to it.pass, "measured" to it.measured) },
                "removedSegments" to patched.summary.removedSegments,
                "addedSegments" to patched.summary.addedSegments,
                "next" to REFILL_NOTE,
            ),
            "  ",
        )
        val job = ExportJob(s.revision, verdict.pose, "$stem.kicad_pcb", bytes, "$stem.json", sidecar, sha, patched.summary.removedSegments, patched.summary.addedSegments)
        worker.execute {
            var boardWritten = false
            val error = try {
                exportDir.mkdirs()
                File(exportDir, job.pcbName).writeBytes(job.pcbBytes)
                boardWritten = true
                File(exportDir, job.sidecarName).writeText(job.sidecar)
                null
            } catch (e: IOException) {
                Log.e(TAG, "export failed", e)
                e.message ?: e.javaClass.simpleName
            } catch (e: SecurityException) {
                Log.e(TAG, "export failed", e)
                e.message ?: e.javaClass.simpleName
            }
            post {
                if (state.revision != job.revision) return@post
                state = state.copy(
                    export = ExportView(job.revision, job.pose, job.pcbName, "$EXPORT_PATH/${job.pcbName}", job.sha256.takeIf { boardWritten }, job.removed, job.added, error),
                    message = null,
                )
                onCue(if (error == null) Cue.SAVED else Cue.REJECT)
                onStateChanged(state)
            }
        }
    }

    private fun post(block: () -> Unit) {
        if (closed) return
        lanes.post {
            if (closed) return@post
            postThread = Thread.currentThread().name
            block()
        }
    }

    fun shutdown() {
        closed = true
        lanes.shutdown()
    }

    fun readback(): String {
        val s = state
        if (!s.ready || !s.interactive) return "ready=false; loading=${s.loadingStep}"
        val v = s.verdict.takeIf { s.verified }
        val fit = s.liveFit
        val checks = v?.checks?.joinToString(",") { "${it.id}:${if (it.pass) "pass" else "fail"}" }.orEmpty()
        val out = v?.paths?.firstOrNull { it.spec.id == s.spec.paths.output.id }?.lengthMm
        val loaded = current != null && current?.geometry != null
        val receipt = s.visibleExport
        return listOf(
            "ready=true",
            "busy=${s.evaluating || s.searching || s.aiBusy || !loaded}",
            "readyMs=${s.readyMs ?: ""}",
            "checksMs=${s.checksMs ?: ""}",
            "board=${s.spec.id}",
            "boardIndex=${s.boardIndex}",
            "lid=${s.lid.id}",
            "ref=${s.spec.editable.ref}",
            "part=${"%.3f,%.3f,%.0f".us(s.pose.x, s.pose.y, s.pose.rotation)}",
            "revision=${s.revision.serial}",
            "verified=${s.verified}",
            "source=${s.poseSource}",
            "fit=${fit?.status?.label.orEmpty()}",
            "nominalMm=${fit?.nominalMargin?.let { "%.2f".us(it) }.orEmpty()}",
            "worstMm=${fit?.worstCaseMargin?.let { "%.2f".us(it) }.orEmpty()}",
            "planGapMm=${fit?.lateralGapToNearestRib?.let { "%.3f".us(it) }.orEmpty()}",
            "xyLimitMm=${"%.2f".us(s.xyLimitMm)}",
            "checks=$checks",
            "verdict=${if (v == null) "" else if (v.pass) "pass" else "fail"}",
            "exportReady=${s.exportReady}",
            "unedited=${s.unedited}",
            "rerouted=${v?.reroute?.takeUnless { s.unedited }?.reroutedPads ?: 0}",
            "newSegments=${v?.reroute?.takeUnless { s.unedited }?.newTracks?.size ?: 0}",
            "searching=${s.searching}",
            "outputMm=${out?.let { "%.2f".us(it) }.orEmpty()}",
            "ai=${s.ai?.let { "${it.source}/${it.trialId}/${it.attempts.size} calls/${if (it.accepted) "accepted" else if (s.aiBusy) "running" else "stopped"}" }.orEmpty()}",
            "aiBusy=${s.aiBusy}",
            "aiStatus=${s.ai?.status?.replace(';', ',').orEmpty()}",
            "aiGapsMm=${s.ai?.attempts?.joinToString(",") { a -> a.planGapMm?.let { "%.3f".us(it) } ?: "none" }.orEmpty()}",
            "aiSeconds=${s.ai?.proposalToExportMillis?.takeIf { s.ai.accepted }?.let { "%.1f".us(it / 1000) }.orEmpty()}",
            "rejectThenAccept=${s.ai?.rejectThenAccept ?: false}",
            "nearest=${s.nearest?.pose?.let { "%.3f,%.3f,%.0f".us(it.x, it.y, it.rotation) }.orEmpty()}",
            "explode=${"%.2f".us(s.explode)}",
            "stackup=${if (s.stackupShown) "shown" else "hidden"}",
            "thermal=${if (s.thermal.enabled) "on" else "off"}",
            "thermalPending=${s.thermal.pending}",
            "peakRiseC=${s.thermal.peakRiseC?.takeIf { s.thermal.enabled && !s.thermal.pending }?.let { "%.1f".us(it) }.orEmpty()}",
            "loadA=${"%.1f".us(s.thermal.amps)}",
            "loadSteps=${s.spec.load.steps.joinToString(",") { "%.1f".us(it) }}",
            "probes=${s.probes?.let { "${it.agreed}/${it.total}" }.orEmpty()}",
            "export=${receipt?.sha256?.take(12).orEmpty()}",
            "exportFile=${receipt?.path.orEmpty()}",
            "exportError=${receipt?.error?.replace(';', ',').orEmpty()}",
            "sheet=${if (s.sheetOpen) "open" else "closed"}",
            "message=${s.message?.replace(';', ',').orEmpty()}",
            "threads=frame:$frameThread,input:$inputThread,post:$postThread",
            "scene=$sceneStats",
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
        const val EXPORT_PATH = "Android/data/com.tracelab.app/files/exports"
        const val REFILL_NOTE = "Open in KiCad 8 and refill zones (B) before running DRC."
        val TRIALS = listOf("trial-1", "trial-2", "trial-3")
    }
}

fun String.us(vararg args: Any?): String = String.format(java.util.Locale.US, this, *args)
