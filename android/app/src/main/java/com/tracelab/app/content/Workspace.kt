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
import com.pico.spatial.core.ecs.AccessibilityComponent
import com.pico.spatial.core.ecs.Entity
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
import com.tracelab.app.scene.transform
import com.tracelab.app.session.Workbench
import com.tracelab.app.session.Workbench.Command
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.scenario.HeroScenario
import com.tracelab.engine.scenario.Pose
import java.io.File
import kotlin.math.atan2

private const val CONTROL_PANEL = "control"
private const val VERIFICATION_PANEL = "verification"
private const val MIN_TRACKED_HEAD_HEIGHT = 0.3f
private const val BOARD_DISTANCE_M = 1.0f
private const val BOARD_DROP_M = 0.04f
private const val PANEL_RADIUS_M = 1.0f
private const val PANEL_BEARING_DEGREES = 30f
private const val PANEL_LIFT_M = 0.08f
private const val PANEL_SCALE = 0.66f
private val C3_HANDLE_Z = (24.0 * BoardScene.S).toFloat()
private val STATUS_OFFSET = Vector3(0f, -0.2f, 0.2f)

@Composable
fun Workspace() {
    val context = LocalContext.current
    val converter = LocalPhysicalLengthConverter.current
    val density = LocalDensity.current
    val hmd = remember { HMDTrackingProvider() }
    val rig = remember { Rig() }
    val bench = remember {
        Workbench(
            assets = { path -> context.assets.open(path).bufferedReader().use { it.readText() } },
            exportDir = File(context.getExternalFilesDir(null), "exports"),
        )
    }

    DisposableEffect(Unit) {
        hmd.start()
        registerSystem<FrameDriverSystem>()
        bench.onPoseInput = rig::placeC3
        bench.start()
        onDispose {
            unregisterSystem<FrameDriverSystem>()
            hmd.stop()
            bench.shutdown()
        }
    }

    fun pxToMm(px: Float) = with(density) { converter.dpToLength(px.toDp(), LengthUnit.Meters) } / BoardScene.S

    SpatialView(
        modifier = Modifier.fillMaxSize().pointerInput(Unit) {
            detectSpatialDragGesture(
                context,
                targetedToEntity = TargetEntity.hit(rig.grab),
                onDragEnd = { bench.send(Command.DragEnd) },
                onDragCancel = { bench.send(Command.DragEnd) },
            ) { drag ->
                bench.send(Command.DragBy(pxToMm(drag.dragAmount.x), pxToMm(drag.dragAmount.y)))
            }
        },
        initial = { content, attachments ->
            rig.root.components.set(FrameDriverComponent { dt -> rig.onFrame(bench, hmd, dt) })
            content.addEntity(rig.root)
            attachments.entity(CONTROL_PANEL)?.let { rig.placePanel(it, -1) }
            attachments.entity(VERIFICATION_PANEL)?.let { rig.placePanel(it, 1) }
            content.setAccessibilityActions(rig.status, "tracelab.workbench") {
                customActions = automationActions(bench, rig).map { (label, run) ->
                    CustomAccessibilityAction(label) {
                        run()
                        true
                    }
                }
            }
            content.setAccessibilityActions(rig.c3Handle, "tracelab.c3") {
                val b = HeroScenario.ALLOWED
                move(
                    bounds = AxisRanges(
                        x = rig.toLocalX(b.minX)..rig.toLocalX(b.maxX),
                        y = rig.toLocalY(b.maxY)..rig.toLocalY(b.minY),
                        z = C3_HANDLE_Z..C3_HANDLE_Z,
                    ),
                    onMoved = { p -> bench.send(Command.Place(rig.toPose(p.x, p.y), "Moved")) },
                )
            }
        },
        attachments = {
            AttachmentPanel(id = CONTROL_PANEL) { ControlPanel(bench.state, bench::send) }
            AttachmentPanel(id = VERIFICATION_PANEL) { VerificationPanel(bench.state, bench::send, onProbe = { rig.probeRequested = true }) }
        },
    )
}

private fun automationActions(bench: Workbench, rig: Rig): List<Pair<String, () -> Unit>> {
    fun send(c: Command): () -> Unit = { bench.send(c) }
    return listOf(
        "Lid A" to send(Command.SelectLid(Enclosure.LID_A)),
        "Lid B" to send(Command.SelectLid(Enclosure.LID_B)),
        "Reset C3" to send(Command.Reset),
        "Nearest clear pose" to send(Command.NearestClear),
    ) + Workbench.TRIALS.mapIndexed { i, t -> "Replay trial ${i + 1}" to send(Command.ReplayRecorded(t)) } + listOf(
        "Try live repair" to send(Command.TryLive),
        "Explode layers" to send(Command.Explode(1f)),
        "Collapse layers" to send(Command.Explode(0f)),
        "Thermal on" to send(Command.Thermal(true)),
        "Thermal off" to send(Command.Thermal(false)),
    ) + listOf(0.5, 1.0, 1.5).map { a -> "Load ${"%.1f".format(java.util.Locale.US, a)} A" to send(Command.Thermal(true, a)) } + listOf(
        "Export board" to send(Command.Export),
        "Open verification" to send(Command.Sheet(true)),
        "Close verification" to send(Command.Sheet(false)),
        "Run ray probes" to { rig.probeRequested = true },
        "Reset metrics" to { bench.metrics.reset() },
    )
}

private class Rig {
    val root = Entity().apply { setName("tracelab-root") }
    val frame = Entity().apply { setName("tracelab-board") }
    val status = Entity().apply {
        setName("tracelab-status")
        components.set(AccessibilityComponent(label = "TRACELAB workbench", value = "ready=false"))
    }
    val c3 = Entity().apply { setName("C3") }
    val grab = Entity().apply { setName("C3 grab") }
    val c3Handle = Entity().apply {
        setName("C3 handle")
        components.set(AccessibilityComponent(label = "C3 100 µF bulk capacitor", value = ""))
    }
    var scene: BoardScene? = null
    var probeRequested = false
    private var anchored = false
    private var applied = -1
    private var centre = 0.0 to 0.0

    init {
        root.transform.setPosition(Vector3(0f, 1.5f, -BOARD_DISTANCE_M))
        root.addChild(frame)
        root.addChild(status)
        frame.addChild(c3Handle)
        status.transform.setPosition(STATUS_OFFSET)
    }

    fun placePanel(panel: Entity, side: Int) {
        val bearing = Math.toRadians(PANEL_BEARING_DEGREES.toDouble())
        root.addChild(panel)
        panel.transform.setScaleVector(Vector3(PANEL_SCALE, PANEL_SCALE, PANEL_SCALE))
        panel.transform.setPosition(Vector3(side * PANEL_RADIUS_M * kotlin.math.sin(bearing).toFloat(), PANEL_LIFT_M, BOARD_DISTANCE_M - PANEL_RADIUS_M * kotlin.math.cos(bearing).toFloat()))
        panel.transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = -side * PANEL_BEARING_DEGREES, roll = 0f))
    }

    fun placeC3(p: Pose) {
        scene?.placeC3(p)
        c3Handle.transform.setPosition(Vector3(toLocalX(p.x), toLocalY(p.y), C3_HANDLE_Z))
    }

    fun toLocalX(x: Double) = ((x - centre.first) * BoardScene.S).toFloat()
    fun toLocalY(y: Double) = (-(y - centre.second) * BoardScene.S).toFloat()
    fun toPose(x: Float, y: Float) = Pose(x / BoardScene.S + centre.first, centre.second - y / BoardScene.S, 0.0)

    private var shownField: FloatArray? = null

    fun onFrame(bench: Workbench, hmd: HMDTrackingProvider, dt: Float) {
        anchor(hmd)
        bench.metrics.frame(dt)
        val state = bench.state
        val board = bench.parsed
        val scene = this.scene ?: board?.let {
            val t0 = SystemClock.uptimeMillis()
            BoardScene(it, frame, c3, grab).also { built ->
                this.scene = built
                val c = it.outlineBounds.center
                centre = c.x to c.y
                Log.i(Workbench.TAG, "STARTUP scene shell ${SystemClock.uptimeMillis() - t0} ms")
            }
        }
        val geometry = bench.geometry
        if (scene != null && !scene.attached && geometry != null) {
            val t0 = SystemClock.uptimeMillis()
            scene.attach(geometry)
            Log.i(Workbench.TAG, "STARTUP copper attached ${SystemClock.uptimeMillis() - t0} ms")
        }
        if (scene == null || !scene.attached || !state.ready) {
            publish(bench.readback())
            return
        }
        val model = bench.scene
        if (model != null && applied != bench.sceneVersion) {
            applied = bench.sceneVersion
            scene.apply(model, state.explode, state.liveFit, bench.enclosure, state.thermal, bench.sceneVersion)
            placeC3(model.pose)
            val now = System.nanoTime()
            bench.inputApplied(now)
            val field = state.thermal.field
            if (field != null && field !== shownField && state.thermal.enabled) {
                if (shownField != null) bench.metrics.thermalMillis += (now - state.thermal.requestedAt) / 1e6
                shownField = field
            }
            if (shownField != null) bench.markInteractive(SystemClock.uptimeMillis() - Process.getStartUptimeMillis())
        }
        if (probeRequested) {
            probeRequested = false
            bench.send(Command.ProbesMeasured(scene.probes(bench.enclosure, state.pose)))
        }
        publish(bench.readback())
    }

    private fun publish(readback: String) {
        val a = status.components[AccessibilityComponent::class.java] ?: return
        if (a.value != readback) a.value = readback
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
}
