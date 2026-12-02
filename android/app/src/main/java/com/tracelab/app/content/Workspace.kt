package com.tracelab.app.content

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
import java.io.File
import kotlin.math.atan2

private const val CONTROL_PANEL = "control"
private const val VERIFICATION_PANEL = "verification"
private const val MIN_TRACKED_HEAD_HEIGHT = 0.3f
private const val BOARD_DISTANCE_M = 0.72f
private const val BOARD_DROP_M = 0.32f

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
            rig.root.components.set(FrameDriverComponent { rig.onFrame(bench, hmd) })
            content.addEntity(rig.root)
            attachments.entity(CONTROL_PANEL)?.let { panel ->
                rig.root.addChild(panel)
                panel.transform.setPosition(Vector3(-0.58f, 0.12f, 0.1f))
                panel.transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = 24f, roll = 0f))
            }
            attachments.entity(VERIFICATION_PANEL)?.let { panel ->
                rig.root.addChild(panel)
                panel.transform.setPosition(Vector3(0.58f, 0.12f, 0.1f))
                panel.transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = -24f, roll = 0f))
            }
            content.setAccessibilityActions(rig.frame, "tracelab.workbench") {
                customActions = automationActions().map { (label, command) ->
                    CustomAccessibilityAction(label) {
                        if (command == null) rig.probeRequested = true else bench.send(command)
                        true
                    }
                }
            }
            content.setAccessibilityActions(rig.c3, "tracelab.c3") {
                val b = HeroScenario.ALLOWED
                move(
                    bounds = AxisRanges(
                        x = rig.toLocalX(b.minX)..rig.toLocalX(b.maxX),
                        y = rig.toLocalY(b.maxY)..rig.toLocalY(b.minY),
                        z = 0f..0f,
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

private fun automationActions(): List<Pair<String, Command?>> = listOf(
    "Lid A" to Command.SelectLid(Enclosure.LID_A),
    "Lid B" to Command.SelectLid(Enclosure.LID_B),
    "Reset C3" to Command.Reset,
    "Nearest clear pose" to Command.NearestClear,
) + Workbench.TRIALS.mapIndexed { i, t -> "Replay trial ${i + 1}" to Command.ReplayRecorded(t) } + listOf(
    "Try live repair" to Command.TryLive,
    "Explode layers" to Command.Explode(1f),
    "Collapse layers" to Command.Explode(0f),
    "Thermal on" to Command.Thermal(true),
    "Thermal off" to Command.Thermal(false),
    "Export board" to Command.Export,
    "Open verification" to Command.Sheet(true),
    "Close verification" to Command.Sheet(false),
    "Run ray probes" to null,
)

private class Rig {
    val root = Entity().apply { setName("tracelab-root") }
    val frame = Entity().apply {
        setName("tracelab-board")
        components.set(AccessibilityComponent(label = "TRACELAB workbench", value = "ready=false"))
    }
    val c3 = Entity().apply { setName("C3") }
    val grab = Entity().apply { setName("C3 grab") }
    var scene: BoardScene? = null
    var probeRequested = false
    private var anchored = false
    private var applied = -1
    private var centre = 0.0 to 0.0

    init {
        root.transform.setPosition(Vector3(0f, 1.1f, -BOARD_DISTANCE_M))
        root.addChild(frame)
    }

    fun toLocalX(x: Double) = ((x - centre.first) * BoardScene.S).toFloat()
    fun toLocalY(y: Double) = (-(y - centre.second) * BoardScene.S).toFloat()
    fun toPose(x: Float, y: Float) = com.tracelab.engine.scenario.Pose(x / BoardScene.S + centre.first, centre.second - y / BoardScene.S, 0.0)

    fun onFrame(bench: Workbench, hmd: HMDTrackingProvider) {
        anchor(hmd)
        val state = bench.state
        if (!state.ready) {
            frame.components[AccessibilityComponent::class.java]?.value = bench.readback()
            return
        }
        val scene = this.scene ?: BoardScene(bench.board, frame, c3, grab).also {
            this.scene = it
            val c = bench.board.outlineBounds.center
            centre = c.x to c.y
        }
        val model = bench.scene
        if (model != null && applied != bench.sceneVersion) {
            applied = bench.sceneVersion
            scene.apply(model, state.explode, state.liveFit, bench.enclosure, state.thermal, bench.sceneVersion)
        }
        if (probeRequested) {
            probeRequested = false
            bench.send(Command.ProbesMeasured(scene.probes(bench.enclosure, state.pose)))
        }
        scene.publish(bench.readback())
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
