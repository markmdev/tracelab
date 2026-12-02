package com.tracelab.app.content

import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.unit.dp
import com.pico.spatial.core.ecs.AccessibilityComponent
import com.pico.spatial.core.ecs.AttachmentPanelComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.LookAtComponent
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.content.setAccessibilityActions
import com.pico.spatial.ui.foundation.dsl.registerSystem
import com.pico.spatial.ui.foundation.dsl.unregisterSystem
import com.pico.spatial.ui.foundation.geometry.AxisRanges
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.tracelab.app.scene.BoardScene
import com.tracelab.app.scene.FrameDriverComponent
import com.tracelab.app.scene.FrameDriverSystem
import com.tracelab.app.scene.Leader
import com.tracelab.app.scene.Look
import com.tracelab.app.scene.Overlays
import com.tracelab.app.scene.transform
import com.tracelab.app.session.Workbench
import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.mech.FitResult
import com.tracelab.engine.mech.FitStatus
import com.tracelab.engine.mech.SolidKind
import com.tracelab.engine.scenario.Boards
import com.tracelab.engine.scenario.Pose
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private const val TOOLBAR = "toolbar"
private const val LEFT = "left"
private const val RIGHT = "right"
private const val CALIPER = "caliper"
private const val MIN_TRACKED_HEAD_HEIGHT = 0.3f
private const val BOARD_DISTANCE_M = 1.0f
private const val BOARD_DROP_M = 0.04f
private const val READBACK_EVERY_NS = 200_000_000L
private const val MOVE_RANGE_M = 1f

class PanelAnchors {
    @Volatile var fitRowDp = Float.NaN
    @Volatile var stackTopDp = Float.NaN
    @Volatile var stackHeightDp = Float.NaN
}

private class Placement(val position: Vector3, val yawDegrees: Float, val scale: Float)

private object Layout {
    const val SCALE = 0.56f
    val LEFT = Placement(Vector3(-0.35f, 0.21f, 0.1f), 18f, SCALE)
    val RIGHT = Placement(Vector3(0.35f, 0.21f, 0.1f), -18f, SCALE)
    val TOOLBAR = Placement(Vector3(0f, 0.25f, 0.06f), 0f, SCALE)
    val CALIPER = Placement(Vector3(0f, -0.2f, 0.16f), 0f, SCALE)
    const val PILL_FORWARD_M = 0.012f
    const val PILL_FILL = 0.78f
    const val TAG_W_M = 0.07f
    const val TAG_ASPECT = 4.6f
    val TAG_OFFSET = Vector3(0.03f, -0.03f, 0.03f)
    const val LEADER_W_M = 0.0026f
}

@Composable
fun Workspace() {
    val context = LocalContext.current
    val converter = LocalPhysicalLengthConverter.current
    val density = LocalDensity.current
    val hmd = remember { HMDTrackingProvider() }
    val anchors = remember { PanelAnchors() }
    val metresPerDp = converter.dpToLength(1.dp, LengthUnit.Meters)
    val rig = remember { Look.loadFonts(context.resources); Rig(anchors, metresPerDp) }
    val bench = remember {
        Workbench(
            assets = { path -> context.assets.open(path).bufferedReader().use { it.readText() } },
            exportDir = File(context.getExternalFilesDir(null), "exports"),
        )
    }

    DisposableEffect(Unit) {
        hmd.start()
        registerSystem<FrameDriverSystem>()
        bench.onPoseInput = rig::placePart
        bench.start()
        onDispose {
            unregisterSystem<FrameDriverSystem>()
            hmd.stop()
            bench.shutdown()
        }
    }

    fun pxToMm(px: Float) = with(density) { converter.dpToLength(px.toDp(), LengthUnit.Meters) } / rig.scale

    SpatialView(
        modifier = Modifier.fillMaxSize().pointerInput(Unit) {
            detectSpatialDragGesture(
                context,
                targetedToEntity = TargetEntity.any { it in rig.grabs },
                onDragEnd = { bench.send(Command.DragEnd) },
                onDragCancel = { bench.send(Command.DragEnd) },
            ) { drag ->
                bench.send(Command.DragBy(pxToMm(drag.dragAmount.x), pxToMm(drag.dragAmount.y)))
            }
        },
        initial = { content, attachments ->
            rig.root.components.set(FrameDriverComponent { dt -> rig.onFrame(bench, hmd, dt) })
            content.addEntity(rig.root)
            attachments.entity(TOOLBAR)?.let { rig.place(it, Layout.TOOLBAR) }
            attachments.entity(LEFT)?.let { rig.place(it, Layout.LEFT) }
            attachments.entity(RIGHT)?.let { rig.place(it, Layout.RIGHT) }
            attachments.entity(CALIPER)?.let { rig.place(it, Layout.CALIPER) }
            content.setAccessibilityActions(rig.status, "tracelab.workbench") {
                customActions = automationActions(bench, rig).map { (label, run) ->
                    CustomAccessibilityAction(label) {
                        run()
                        true
                    }
                }
            }
            content.setAccessibilityActions(rig.handle, "tracelab.part") {
                move(
                    bounds = AxisRanges(x = -MOVE_RANGE_M..MOVE_RANGE_M, y = -MOVE_RANGE_M..MOVE_RANGE_M, z = -MOVE_RANGE_M..MOVE_RANGE_M),
                    onMoved = { p -> bench.send(Command.Place(rig.toPose(p.x, p.y, bench.state.pose.rotation), "Moved")) },
                )
            }
        },
        attachments = {
            AttachmentPanel(id = TOOLBAR, alignment = AttachmentPanelComponent.Alignment.BOTTOM_CENTER) { ToolBar(bench.ui, bench::send) }
            AttachmentPanel(id = LEFT, alignment = AttachmentPanelComponent.Alignment.TOP_RIGHT) { LeftColumn(bench.ui, bench::send) }
            AttachmentPanel(id = RIGHT, alignment = AttachmentPanelComponent.Alignment.TOP_LEFT) { RightColumn(bench.ui, bench::send, anchors, onProbe = { rig.probeRequested = true }) }
            AttachmentPanel(id = CALIPER, alignment = AttachmentPanelComponent.Alignment.TOP_CENTER) { Caliper(bench.ui) }
        },
    )
}

private fun automationActions(bench: Workbench, rig: Rig): List<Pair<String, () -> Unit>> {
    fun send(c: Command): () -> Unit = { bench.send(c) }
    return Boards.ALL.indices.map { i -> "Board ${i + 1}" to send(Command.SelectBoard(i)) } + listOf(
        "Lid A" to send(Command.SelectLid("A")),
        "Lid B" to send(Command.SelectLid("B")),
        "Reset part" to send(Command.Reset),
        "Nearest clear pose" to send(Command.NearestClear),
    ) + Workbench.TRIALS.mapIndexed { i, t -> "Replay trial ${i + 1}" to send(Command.ReplayRecorded(t)) } + listOf(
        "Try live repair" to send(Command.TryLive),
        "Explode layers" to send(Command.Explode(1f)),
        "Collapse layers" to send(Command.Explode(0f)),
        "Thermal on" to send(Command.Thermal(true)),
        "Thermal off" to send(Command.Thermal(false)),
        "Load low" to send(Command.LoadStep(0)),
        "Load mid" to send(Command.LoadStep(1)),
        "Load high" to send(Command.LoadStep(2)),
        "Export board" to send(Command.Export),
        "Open verification" to send(Command.Sheet(true)),
        "Close verification" to send(Command.Sheet(false)),
        "Run ray probes" to { rig.probeRequested = true },
        "Reset metrics" to { bench.metrics.reset() },
    )
}

private class BoardRig(val id: String, val scene: BoardScene, val container: Entity, val pills: List<Pair<ModelEntity, Leader>>, val tags: Map<FitStatus, Material>)

private class Rig(private val anchors: PanelAnchors, private val metresPerDp: Float) {
    val root = Entity().apply { setName("tracelab-root") }
    val frame = Entity().apply { setName("tracelab-board") }
    val status = Entity().apply {
        setName("tracelab-status")
        components.set(AccessibilityComponent(label = "TRACELAB workbench", value = "ready=false"))
    }
    val handle = Entity().apply {
        setName("part handle")
        components.set(AccessibilityComponent(label = "Movable part", value = ""))
    }
    private val tagMesh by lazy { MeshResource.createPlane(Layout.TAG_W_M, Layout.TAG_W_M / Layout.TAG_ASPECT) }
    private val tag by lazy {
        ModelEntity(tagMesh, Look.unlit(Look.CERAMIC_HI)).apply {
            setName("part tag")
            root.addChild(this)
            billboard()
        }
    }
    private val traceMat by lazy { Look.unlit(Look.COPPER_RULE) }
    private val ringMat by lazy { Look.unlit(Look.VIA_GOLD) }
    private val partLeader by lazy { Leader("part leader", root, traceMat, ringMat, Layout.LEADER_W_M) }
    private val boards = HashMap<String, BoardRig>()
    private var active: BoardRig? = null
    val grabs = HashSet<Entity>()
    var probeRequested = false
    var scale = Double.NaN
        private set
    private var anchored = false
    private var applied = -1
    private var centre = 0.0 to 0.0
    private var lastPose: Pose? = null
    private var lastFit: FitResult? = null
    private var lastExplode = -1f
    private var lastAnchors = ""
    private var readbackAt = 0L
    private var readbackState: Any? = null
    private var tagShown: Pair<String, FitStatus>? = null

    init {
        root.transform.setPosition(Vector3(0f, 1.5f, -BOARD_DISTANCE_M))
        root.addChild(frame)
        root.addChild(status)
        frame.addChild(handle)
        frame.transform.setEulerAngles(EulerAngles(pitch = BoardScene.TILT_DEGREES, yaw = 0f, roll = 0f))
        status.transform.setPosition(Vector3(0f, -0.2f, 0.2f))
    }

    fun place(panel: Entity, p: Placement) {
        root.addChild(panel)
        panel.transform.setScaleVector(Vector3(p.scale, p.scale, p.scale))
        panel.transform.setPosition(p.position)
        panel.transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = p.yawDegrees, roll = 0f))
    }

    private fun rightPoint(uDp: Float, vDp: Float, forward: Float = 0f): Vector3 {
        val p = Layout.RIGHT
        val k = metresPerDp * p.scale
        val x = uDp * k
        val y = -vDp * k
        val a = Math.toRadians(p.yawDegrees.toDouble())
        return Vector3(
            (p.position.x + x * cos(a) + forward * sin(a)).toFloat(),
            p.position.y + y,
            (p.position.z - x * sin(a) + forward * cos(a)).toFloat(),
        )
    }

    fun placePart(p: Pose, fit: FitResult?) {
        val b = active ?: return
        b.scene.placePart(p)
        handle.transform.setPosition(Vector3(toLocalX(p.x), toLocalY(p.y), (b.scene.partTop(p).z)))
        lastPose = p
        lastFit = fit
        val enclosure = currentEnclosure ?: return
        b.scene.showFit(p, fit, enclosure)
        decorate(b, p, fit)
    }

    private var currentEnclosure: com.tracelab.engine.mech.Enclosure? = null

    private fun decorate(b: BoardRig, p: Pose, fit: FitResult?) {
        val top = BoardScene.tilt(b.scene.partTop(p))
        tag.enabled = true
        tag.transform.setPosition(Vector3(top.x + Layout.TAG_OFFSET.x, top.y + Layout.TAG_OFFSET.y, top.z + Layout.TAG_OFFSET.z))
        val status = when {
            fit == null -> FitStatus.UNKNOWN
            fit.governing?.kind == SolidKind.LID_RIB && (fit.status == FitStatus.CLASH || fit.status == FitStatus.TOUCHING) -> FitStatus.CLASH
            fit.governing?.kind == SolidKind.LID_RIB && fit.status == FitStatus.AT_RISK -> FitStatus.AT_RISK
            else -> FitStatus.CLEAR
        }
        if (tagShown != b.id to status) {
            tagShown = b.id to status
            tag.components.set(ModelComponent(tagMesh, b.tags.getValue(status)))
        }
        val row = anchors.fitRowDp
        partLeader.visible = !row.isNaN() && b.scene.explode < 0.5f
        if (partLeader.visible) partLeader.route(Vector3(top.x, top.y, top.z), rightPoint(0f, row))
    }

    private fun layoutPills(b: BoardRig) {
        val top = anchors.stackTopDp
        val height = anchors.stackHeightDp
        val show = b.scene.explode > 0.1f && !top.isNaN() && !height.isNaN()
        val names = b.scene.layerNames()
        val slot = height / names.size
        b.pills.forEachIndexed { j, (pill, leader) ->
            pill.enabled = show
            leader.visible = show
            if (!show) return@forEachIndexed
            val centre = rightPoint(PILL_U_DP, top + (j + 0.5f) * slot, Layout.PILL_FORWARD_M)
            pill.transform.setPosition(centre)
            val pillW = PILL_W_DP * metresPerDp * Layout.RIGHT.scale
            val layerIndex = names.size - 1 - j
            val edge = BoardScene.tilt(b.scene.layerEdge(layerIndex))
            leader.route(edge, Vector3(centre.x - pillW / 2, centre.y, centre.z))
        }
    }

    private fun build(bench: Workbench, id: String): BoardRig? {
        boards[id]?.let { return it }
        val loaded = bench.loaded(id) ?: return null
        val t0 = SystemClock.uptimeMillis()
        val container = Entity().apply { setName("board $id") }
        frame.addChild(container)
        val scenario = loaded.verifiers.values.first().scenario
        val scene = BoardScene(loaded.board, scenario, loaded.scale, container)
        grabs += scene.grab
        val stats = loaded.stats.associateBy { it.name }
        val pillW = PILL_W_DP * metresPerDp * Layout.RIGHT.scale
        val pills = scene.layerNames().reversed().map { name ->
            val bitmap = Overlays.pill(stats.getValue(name), PILL_PX_W, PILL_PX_H, PILL_PX_FOOT)
            val material = try {
                Look.texture(bitmap)
            } finally {
                bitmap.recycle()
            }
            val pill = ModelEntity(MeshResource.createPlane(pillW, pillW * (PILL_PX_H + PILL_PX_FOOT) / PILL_PX_W), material).apply {
                setName("$name pill")
                enabled = false
            }
            root.addChild(pill)
            pill.billboard()
            pill to Leader("$name leader", root, traceMat, ringMat, Layout.LEADER_W_M)
        }
        val spec = loaded.spec
        val value = spec.editable.label.removePrefix(spec.editable.ref).trim()
        val tags = mapOf(FitStatus.CLASH to Look.CLASH_ON_CERAMIC, FitStatus.AT_RISK to Look.AT_RISK, FitStatus.CLEAR to Look.CLEAR_ON_CERAMIC, FitStatus.UNKNOWN to Look.CERAMIC_INK_3).mapValues { (_, rgb) ->
            val bitmap = Overlays.tag(spec.editable.ref, value, rgb, TAG_PX_W, (TAG_PX_W / Layout.TAG_ASPECT).toInt())
            try {
                Look.texture(bitmap)
            } finally {
                bitmap.recycle()
            }
        }
        val rig = BoardRig(id, scene, container, pills, tags)
        container.enabled = false
        rig.pills.forEach { (pill, leader) ->
            pill.enabled = false
            leader.visible = false
        }
        boards[id] = rig
        Log.i(Workbench.TAG, "STARTUP scene shell $id ${SystemClock.uptimeMillis() - t0} ms")
        return rig
    }

    private fun activate(b: BoardRig, bench: Workbench) {
        if (active === b) return
        active?.let { old ->
            old.container.enabled = false
            old.pills.forEach { (pill, leader) ->
                pill.enabled = false
                leader.visible = false
            }
        }
        active = b
        b.container.enabled = true
        val loaded = bench.loaded(b.id)!!
        scale = loaded.scale
        val c = loaded.board.outlineBounds.center
        centre = c.x to c.y
        applied = -1
        lastExplode = -1f
    }

    fun toLocalX(x: Double) = ((x - centre.first) * scale).toFloat()
    fun toLocalY(y: Double) = (-(y - centre.second) * scale).toFloat()
    fun toPose(x: Float, y: Float, rotation: Double) = Pose(x / scale + centre.first, centre.second - y / scale, rotation)

    private var shownField: FloatArray? = null

    fun onFrame(bench: Workbench, hmd: HMDTrackingProvider, dt: Float) {
        bench.inputApplied(System.nanoTime())
        anchor(hmd)
        bench.metrics.frame(dt)
        val state = bench.state
        val id = state.spec.id
        val b = if (state.ready) build(bench, id) else null
        if (b == null) {
            publish(bench)
            return
        }
        activate(b, bench)
        val geometry = bench.loaded(id)?.geometry
        if (!b.scene.attached && geometry != null) {
            val t0 = SystemClock.uptimeMillis()
            b.scene.attach(geometry)
            Log.i(Workbench.TAG, "STARTUP copper attached $id ${SystemClock.uptimeMillis() - t0} ms")
        }
        val model = bench.scene
        if (!b.scene.attached || model == null || model.boardId != id) {
            publish(bench)
            return
        }
        if (applied != bench.sceneVersion) {
            applied = bench.sceneVersion
            currentEnclosure = bench.enclosure
            b.scene.apply(model, state.explode, state.liveFit, bench.enclosure, state.thermal, bench.sceneVersion)
            val pose = model.pose
            handle.transform.setPosition(Vector3(toLocalX(pose.x), toLocalY(pose.y), b.scene.partTop(pose).z))
            decorate(b, pose, state.liveFit)
            val field = state.thermal.field
            if (field != null && field !== shownField && state.thermal.enabled) {
                if (shownField != null) bench.metrics.thermalMillis += (System.nanoTime() - state.thermal.requestedAt) / 1e6
                shownField = field
            }
            if (shownField != null) bench.markInteractive(SystemClock.uptimeMillis() - Process.getStartUptimeMillis())
        }
        val anchorKey = "${anchors.fitRowDp}/${anchors.stackTopDp}/${anchors.stackHeightDp}"
        if (lastExplode != b.scene.explode || anchorKey != lastAnchors) {
            lastExplode = b.scene.explode
            lastAnchors = anchorKey
            layoutPills(b)
            decorate(b, model.pose, state.liveFit)
        }
        if (probeRequested) {
            probeRequested = false
            bench.send(Command.ProbesMeasured(b.scene.probes(bench.enclosure, state.pose, state.spec.enclosure.internalHeight)))
        }
        publish(bench)
    }

    private fun publish(bench: Workbench) {
        bench.publishUi()
        val now = System.nanoTime()
        val state = bench.state
        if (state === readbackState && now - readbackAt < READBACK_EVERY_NS) return
        readbackState = state
        readbackAt = now
        val a = status.components[AccessibilityComponent::class.java] ?: return
        val value = bench.readback()
        if (a.value != value) a.value = value
    }

    private fun anchor(hmd: HMDTrackingProvider) {
        if (anchored) return
        val pose = hmd.latestData?.hmdPose ?: return
        // WHY: the emulator's first HMD samples report the head at floor level before tracking settles.
        if (pose.position.y < MIN_TRACKED_HEAD_HEIGHT) return
        val ahead = pose.rotation.rotateVector(Vector3(0f, 0f, -1f))
        val yaw = Math.toDegrees(atan2(-ahead.x.toDouble(), -ahead.z.toDouble())).toFloat()
        val flat = kotlin.math.sqrt(ahead.x * ahead.x + ahead.z * ahead.z).coerceAtLeast(1e-4f)
        root.transform.setPosition(Vector3(pose.position.x + ahead.x / flat * BOARD_DISTANCE_M, pose.position.y - BOARD_DROP_M, pose.position.z + ahead.z / flat * BOARD_DISTANCE_M))
        root.transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = yaw, roll = 0f))
        anchored = true
    }

    companion object {
        const val PILL_PX_W = 1040
        const val PILL_PX_H = 220
        const val PILL_PX_FOOT = 64
        const val TAG_PX_W = 520
        val PILL_U_DP = RIGHT_COLUMN_WIDTH.value / 2
        val PILL_W_DP = RIGHT_COLUMN_WIDTH.value * 0.55f

        // WHY: LookAtComponent.setViewerAsTarget writes to the native entity, so it only works once the component is attached.
        fun Entity.billboard() {
            components.set(LookAtComponent().apply { alignLocalUpToWorldUp = true })
            components[LookAtComponent::class.java]!!.setViewerAsTarget()
        }
    }
}
