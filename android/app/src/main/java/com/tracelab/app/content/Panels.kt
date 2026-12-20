package com.tracelab.app.content

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Slider
import com.pico.spatial.ui.design.Text
import com.tracelab.app.content.Foundry.CAPS
import com.tracelab.app.content.Foundry.MONO
import com.tracelab.app.content.Foundry.WIDE
import com.tracelab.app.scene.Overlays
import com.tracelab.app.session.AiRun
import com.tracelab.app.session.AttemptKind
import com.tracelab.app.session.AttemptView
import com.tracelab.app.session.Workbench
import com.tracelab.app.session.Workbench.Command
import com.tracelab.app.session.WorkbenchState
import com.tracelab.app.session.us
import com.tracelab.engine.mech.FitStatus
import com.tracelab.engine.mech.FitVerifier
import com.tracelab.engine.mech.SolidKind
import com.tracelab.engine.ai.RepairLoop
import com.tracelab.engine.repair.CheckId
import com.tracelab.engine.scenario.Boards
import kotlin.math.abs

val LEFT_COLUMN_WIDTH = 540.dp
val RIGHT_COLUMN_WIDTH = 540.dp
private val CARD_SHAPE = RoundedCornerShape(5.dp)
private val CONTROL_SHAPE = RoundedCornerShape(4.dp)
private val VIA_ROW = 84.dp
private val CALIPER_RULER_W = 560.dp
private const val RULER_MIN = -4.0
private const val RULER_MAX = 8.0
private const val LOUPE_HALF_MM = 0.25

fun signed(v: Double, digits: Int = 2): String {
    val half = java.math.BigDecimal(abs(v) + HALF_UP_NUDGE).setScale(digits, java.math.RoundingMode.HALF_UP)
    return (if (v < 0 && half.signum() != 0) "−" else "+") + half.toPlainString()
}

private const val HALF_UP_NUDGE = 1e-7

@Composable
private fun T(
    text: String,
    size: TextUnit,
    color: Color,
    family: FontFamily = Foundry.BODY,
    weight: FontWeight = FontWeight.Medium,
    spacing: TextUnit = TextUnit.Unspecified,
    modifier: Modifier = Modifier,
    lines: Int = 1,
    align: TextAlign = TextAlign.Unspecified,
) {
    Text(text, modifier = modifier, fontSize = size, color = color, fontFamily = family, fontWeight = weight, letterSpacing = spacing, maxLines = lines, overflow = TextOverflow.Ellipsis, textAlign = align)
}

@Composable
private fun Caps(text: String, color: Color, size: TextUnit = 13.sp, modifier: Modifier = Modifier) =
    T(text.uppercase(), size, color, CAPS, FontWeight.Bold, 1.2.sp, modifier)

@Composable
private fun MaskCard(width: Dp, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier
            .width(width)
            .clip(CARD_SHAPE)
            .background(Brush.verticalGradient(listOf(Foundry.MASK_TOP, Foundry.MASK, Foundry.MASK_BOTTOM)))
            .border(1.dp, Foundry.COPPER.copy(alpha = 0.35f), CARD_SHAPE)
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

@Composable
private fun CardHeader(title: String, badge: String?, badgeColor: Color = Foundry.COPPER_LIGHT, filled: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(title, 26.sp, Foundry.MASK_INK, WIDE, FontWeight.Black, modifier = Modifier.weight(1f))
            badge?.let {
                Box(
                    Modifier.clip(CONTROL_SHAPE)
                        .background(if (filled) badgeColor else Color.Transparent)
                        .border(1.5.dp, badgeColor, CONTROL_SHAPE)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) { Caps(it, if (filled) Foundry.MASK_BOTTOM else badgeColor, 12.sp) }
            }
        }
        CopperRule()
    }
}

@Composable
private fun CopperRule(alpha: Float = 1f) {
    Box(Modifier.fillMaxWidth().height(2.dp).background(Foundry.COPPER.copy(alpha = alpha)))
}

@Composable
private fun MaskButton(label: String, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.border(1.5.dp, if (primary) Foundry.GOLD else Foundry.MASK_INK_3, CONTROL_SHAPE),
        colors = if (primary) ButtonDefaults.buttonColors(Foundry.CERAMIC_HI, Foundry.CERAMIC_INK) else ButtonDefaults.buttonColors(Foundry.MASK_BOTTOM, if (enabled) Foundry.MASK_INK else Foundry.MASK_INK_3),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        shape = CONTROL_SHAPE,
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).border(2.dp, Foundry.COPPER, CircleShape))
        Spacer(Modifier.width(8.dp))
        T(label, 16.sp, if (primary) Foundry.CERAMIC_INK else Foundry.MASK_INK, Foundry.BODY, FontWeight.SemiBold)
    }
}

@Composable
private fun CeramicChoice(label: String, selected: Boolean, dark: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val bg = when {
        !enabled -> Foundry.CERAMIC_SHADE
        selected -> Foundry.CERAMIC_INK
        dark -> Foundry.MASK_BOTTOM
        else -> Foundry.CERAMIC_HI
    }
    val ink = when {
        !enabled -> Foundry.CERAMIC_INK_3
        selected -> Foundry.CERAMIC_HI
        dark -> Foundry.MASK_INK_2
        else -> Foundry.CERAMIC_INK
    }
    Button(
        onClick = onClick,
        modifier = Modifier.border(if (selected) 2.dp else 1.dp, if (selected) Foundry.GOLD else Foundry.CERAMIC_INK_3, CONTROL_SHAPE),
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(bg, ink),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        shape = CONTROL_SHAPE,
    ) { T(label, 15.sp, ink, MONO, FontWeight.Medium) }
}

@Composable
fun ToolBar(state: WorkbenchState, send: (Command) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ExportReceipt(state)
        Row(
            modifier = Modifier
                .clip(CARD_SHAPE)
                .background(Brush.verticalGradient(listOf(Foundry.CERAMIC_HI, Foundry.CERAMIC)))
                .border(1.dp, Foundry.CERAMIC_SHADE, CARD_SHAPE)
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Caps("Board", Foundry.CERAMIC_INK_3)
            Boards.ALL.forEachIndexed { i, spec ->
                CeramicChoice("${i + 1} ${spec.title.substringBefore(' ')}", selected = state.spec.id == spec.id) { send(Command.SelectBoard(i)) }
            }
            Divider()
            Caps("Lid", Foundry.CERAMIC_INK_3)
            val only = soleLid(state)
            if (only != null) T(only, 15.sp, Foundry.CERAMIC_INK, MONO) else state.spec.lids.forEach { v -> CeramicChoice(v.id, selected = state.lid.id == v.id) { send(Command.SelectLid(v.id)) } }
            Divider()
            Caps("Z-explode", Foundry.CERAMIC_INK_3)
            Slider(value = state.explode, onValueChange = { send(Command.Explode(it)) }, modifier = Modifier.width(150.dp).semantics { contentDescription = "Z-explode" }, valueRange = 0f..1f)
            T("%3.0f %%".us(state.explode * 100), 15.sp, Foundry.CERAMIC_INK, MONO, modifier = Modifier.width(56.dp))
            CeramicChoice(if (state.sheetOpen) "Checks" else "Verification", selected = false) { send(Command.Sheet(!state.sheetOpen)) }
            CeramicChoice("Export .kicad_pcb", selected = state.exportReady, enabled = state.exportReady) { send(Command.Export) }
        }
    }
}

fun soleLid(state: WorkbenchState): String? = state.spec.lids.singleOrNull()?.let { "${it.id} · modeled" }

data class Receipt(val ok: Boolean, val title: String, val file: String, val detail: String, val next: String)

fun receipt(state: WorkbenchState): Receipt? {
    val e = state.visibleExport ?: return null
    val hash = e.sha256?.let { "SHA-256 ${it.take(12)}" }
    return when {
        hash == null -> Receipt(false, "Couldn't save the board", e.fileName, e.error ?: "Unknown error", "The board was not saved. Check storage and export again.")
        e.ok -> Receipt(true, "Saved · KiCad 8 board", e.fileName, hash, "Refill zones (B) in KiCad before DRC")
        else -> Receipt(false, "Board saved · JSON companion failed", e.fileName, hash, "The board file was written. Export again for its .json.")
    }
}

@Composable
private fun ExportReceipt(state: WorkbenchState) {
    val r = receipt(state) ?: return
    val tint = if (r.ok) Foundry.CLEAR else Foundry.CLASH
    Row(
        Modifier.clip(CARD_SHAPE)
            .background(Foundry.MASK_BOTTOM)
            .border(2.dp, tint, CARD_SHAPE)
            .padding(horizontal = 28.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        Box(Modifier.size(52.dp).clip(CONTROL_SHAPE).background(tint), contentAlignment = Alignment.Center) {
            T(if (r.ok) "✓" else "✕", 32.sp, Foundry.MASK_BOTTOM, Foundry.BODY, FontWeight.Bold)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Caps(r.title, tint, 16.sp)
            T(r.file, 26.sp, Foundry.MASK_INK, Foundry.HEAD, FontWeight.ExtraBold)
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                T(r.detail, 20.sp, Foundry.MASK_INK, MONO, FontWeight.Medium)
                T(r.next, 20.sp, Foundry.COPPER_LIGHT, MONO, FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun Divider() {
    Box(Modifier.width(1.dp).height(28.dp).background(Foundry.CERAMIC_SHADE))
}

@Composable
fun LeftColumn(state: WorkbenchState, send: (Command) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (!state.ready) {
            MaskCard(LEFT_COLUMN_WIDTH) {
                CardHeader("TRACELAB", null)
                T("${state.loadingStep}…", 16.sp, Foundry.MASK_INK_2)
            }
            return@Column
        }
        if (state.spec.recordedAi) AiCard(state, send) else RepairCard(state, send)
        ThermalCard(state, send)
    }
}

const val AI_IDLE = "Replay needs no key. Try live needs the optional local relay."

fun aiStatus(state: WorkbenchState) = state.ai?.status ?: state.message ?: AI_IDLE

fun trialLabel(run: AiRun?) = when {
    run == null -> "Trial 2"
    run.live -> "Live run"
    else -> run.trialId.replace("trial-", "Trial ")
}

@Composable
private fun AiCard(state: WorkbenchState, send: (Command) -> Unit) {
    val run = state.ai
    val ref = state.spec.editable.ref
    MaskCard(LEFT_COLUMN_WIDTH) {
        CardHeader("AI REPAIR", run?.source ?: Workbench.RECORDED)
        val trial = trialLabel(run)
        T("$trial · Lid ${state.lid.id}. Claude Sonnet 5.5 proposes one $ref pose at a time. Kotlin checks accept or reject it.", 15.sp, Foundry.MASK_INK_2, lines = 2)
        ViaChain(run, state.xyLimitMm)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MaskButton("Replay", primary = true, enabled = !state.aiBusy) { send(Command.ReplayRecorded("trial-2")) }
            MaskButton("Trial 1", enabled = !state.aiBusy) { send(Command.ReplayRecorded("trial-1")) }
            MaskButton("Try live · relay", enabled = !state.aiBusy) { send(Command.TryLive) }
        }
        SearchRow(state, send, primary = false)
        val seconds = run?.proposalToExportMillis?.takeIf { run.accepted }
        T(
            if (seconds != null) (if (run.live) "Proposal to accept %.1f s · $%.4f" else "Proposal to export %.1f s · $%.4f").us(seconds / 1000, run.costUsd)
            else "Up to ${RepairLoop.MAX_CALLS} calls · ${RepairLoop.DEADLINE_MS / 1000} s limit",
            14.sp,
            if (seconds != null) Foundry.MASK_INK_2 else Foundry.MASK_INK_3,
            MONO,
        )
        T(
            aiStatus(state),
            14.sp,
            when {
                run?.needsRelay == true -> Foundry.COPPER_LIGHT
                run?.accepted == true -> Foundry.CLEAR
                else -> Foundry.MASK_INK_3
            },
            lines = 2,
        )
    }
}

@Composable
private fun ViaChain(run: AiRun?, xyLimit: Double) {
    val calls = run?.totalCalls ?: RepairLoop.MAX_CALLS
    val attempts = run?.attempts.orEmpty()
    Box {
        Canvas(Modifier.width(30.dp).height(VIA_ROW * calls)) {
            val row = VIA_ROW.toPx()
            val r = 11.dp.toPx()
            val cx = size.width / 2
            for (i in 0 until calls - 1) {
                val resolved = i + 1 < attempts.size
                val y0 = row * i + r * 1.4f
                val y1 = row * (i + 1) + r * 1.4f
                drawLine(
                    if (resolved) Foundry.COPPER else Foundry.MASK_INK_3.copy(alpha = 0.5f),
                    Offset(cx, y0 + r),
                    Offset(cx, y1 - r),
                    strokeWidth = 4.dp.toPx(),
                    pathEffect = if (resolved) null else PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
                )
            }
            for (i in 0 until calls) {
                val a = attempts.getOrNull(i)
                val color = when (a?.kind) {
                    null -> Foundry.MASK_INK_3.copy(alpha = 0.6f)
                    AttemptKind.ACCEPTED -> Foundry.CLEAR
                    AttemptKind.OUT_OF_BOUNDS, AttemptKind.LATE -> Foundry.COPPER_LIGHT
                    else -> Foundry.CLASH
                }
                val c = Offset(cx, row * i + r * 1.4f)
                drawCircle(color, r, c, style = Stroke(5.dp.toPx()))
                drawCircle(Foundry.MASK_BOTTOM, r * 0.45f, c)
            }
        }
        Column(Modifier.padding(start = 44.dp)) {
            for (i in 0 until calls) {
                AttemptRow(i + 1, attempts.getOrNull(i), xyLimit)
            }
        }
    }
}

@Composable
private fun AttemptRow(call: Int, a: AttemptView?, xyLimit: Double) {
    Column(Modifier.height(VIA_ROW), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Caps("Call $call", Foundry.MASK_INK, 15.sp)
            a?.let {
                val tint = if (it.kind == AttemptKind.ACCEPTED) Foundry.CLEAR else Foundry.CLASH
                Box(Modifier.clip(CONTROL_SHAPE).background(tint).padding(horizontal = 8.dp, vertical = 2.dp)) { Caps(it.tag, Foundry.MASK_BOTTOM, 12.sp) }
                Spacer(Modifier.weight(1f))
                T("%.1f s".us(it.providerMillis / 1000), 14.sp, Foundry.MASK_INK_3, MONO)
            }
        }
        if (a == null) {
            T("Not run yet", 16.sp, Foundry.MASK_INK_3)
            return@Column
        }
        T(a.pose?.let { "%.2f, %.2f".us(it.x, it.y) } ?: "No pose returned", 20.sp, Foundry.MASK_INK, if (a.pose == null) Foundry.BODY else MONO, FontWeight.Medium)
        val detail = when {
            a.kind == AttemptKind.SCHEMA -> a.headline.substringAfter(". ", a.headline)
            a.kind == AttemptKind.OUT_OF_BOUNDS || a.kind == AttemptKind.LATE -> a.headline
            a.kind == AttemptKind.ACCEPTED && a.planGapMm != null -> "Plan gap %.3f mm. 4 of 4 checks pass.".us(a.planGapMm)
            a.failedCheck == CheckId.FIT && a.planGapMm != null -> "Plan gap %.3f mm. Needs more than %.2f.".us(a.planGapMm, xyLimit)
            else -> a.headline
        }
        T(detail, 14.sp, Foundry.MASK_INK_2)
    }
}

@Composable
private fun RepairCard(state: WorkbenchState, send: (Command) -> Unit) {
    val spec = state.spec
    val n = state.nearest
    MaskCard(LEFT_COLUMN_WIDTH) {
        CardHeader("REPAIR", "Nearest clear")
        T("${spec.editable.label}: ${spec.editable.packageNote}. Kotlin searches the allowed box on a 0.1 mm grid and keeps the closest pose that passes all four checks.", 15.sp, Foundry.MASK_INK_2, lines = 3)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Canvas(Modifier.size(30.dp)) {
                drawCircle(if (n == null) Foundry.MASK_INK_3.copy(alpha = 0.6f) else if (n.pass) Foundry.CLEAR else Foundry.CLASH, 11.dp.toPx(), center, style = Stroke(5.dp.toPx()))
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Caps("Search", Foundry.MASK_INK, 15.sp)
                if (n == null) {
                    T(if (state.searching) "Searching…" else "Not run yet", 16.sp, if (state.searching) Foundry.COPPER_LIGHT else Foundry.MASK_INK_3)
                } else {
                    T("%.2f, %.2f · %.0f°".us(n.pose.x, n.pose.y, n.pose.rotation), 20.sp, Foundry.MASK_INK, MONO)
                    T(listOfNotNull(n.planGapMm?.let { "plan gap %.3f mm".us(it) }, n.closureMm?.let { "closure ${signed(it)} mm" }).joinToString(" · "), 14.sp, Foundry.MASK_INK_2)
                    T("${n.posesTried} poses screened · ${n.fullEvaluations} verified · %.0f ms".us(n.millis), 14.sp, Foundry.MASK_INK_3, MONO)
                }
            }
        }
        SearchRow(state, send, primary = true)
        T(state.message ?: " ", 14.sp, Foundry.MASK_INK_3)
    }
}

@Composable
private fun SearchRow(state: WorkbenchState, send: (Command) -> Unit, primary: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MaskButton(if (state.searching) "Searching…" else "Find nearest clear", primary = primary, enabled = !state.searching) { send(Command.NearestClear) }
        MaskButton("Reset ${state.spec.editable.ref}") { send(Command.Reset) }
    }
}

@Composable
private fun ThermalCard(state: WorkbenchState, send: (Command) -> Unit) {
    val th = state.thermal
    MaskCard(LEFT_COLUMN_WIDTH) {
        Row(verticalAlignment = Alignment.Bottom) {
            T("THERMAL", 24.sp, Foundry.MASK_INK, WIDE, FontWeight.Black, modifier = Modifier.weight(1f))
            Caps("Peak rise", Foundry.MASK_INK_3)
            Spacer(Modifier.width(10.dp))
            T(th.peakRiseC?.takeIf { th.enabled && !th.pending }?.let { "${signed(it, 1)} °C" } ?: if (th.enabled) "Solving…" else "Off", 30.sp, if (th.pending) Foundry.MASK_INK_3 else Foundry.MASK_INK, WIDE, FontWeight.Black)
        }
        val stops = (0..8).map { k -> Color(Overlays.heat(th.minC + (th.maxC - th.minC) * k / 8, th.minC, th.maxC)) }
        Box(Modifier.fillMaxWidth().height(18.dp).clip(RoundedCornerShape(2.dp)).background(Brush.horizontalGradient(stops)).border(1.dp, Foundry.MASK_INK_3, RoundedCornerShape(2.dp)))
        Row {
            (0..4).forEach { k ->
                val c = th.minC + (th.maxC - th.minC) * k / 4
                T(if (k == 0) "%.0f °C".us(c) else "%.0f".us(c), 14.sp, Foundry.MASK_INK_2, MONO, modifier = Modifier.weight(1f), align = if (k == 4) TextAlign.End else if (k == 0) TextAlign.Start else TextAlign.Center)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.spec.load.steps.forEachIndexed { i, a ->
                CeramicChoice("%.1f %s".us(a, state.spec.load.unit), selected = th.enabled && th.amps == a, dark = true) { send(Command.LoadStep(i)) }
            }
            CeramicChoice(if (th.enabled) "Hide" else "Show", selected = false, dark = true) { send(Command.Thermal(!th.enabled)) }
        }
        T(if (th.enabled) th.label.removePrefix("Example load: ").let { "Modeled heat loss · $it" } else "Heat map hidden. Pick a load to show modeled heat on the board.", 14.sp, Foundry.MASK_INK_2, lines = 2)
    }
}

@Composable
fun RightColumn(state: WorkbenchState, send: (Command) -> Unit, anchors: PanelAnchors, onProbe: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SideEffect {
            if (!state.checksShown) anchors.fitRowDp = Float.NaN
            if (!state.stackupShown) anchors.stack = null
        }
        if (!state.ready) return@Column
        when {
            state.sheetOpen -> VerificationCard(state, onProbe)
            state.stackupShown -> StackupCard(state, anchors)
            else -> ChecksCard(state, anchors)
        }
        if (!state.sheetOpen) TitleBlock(state)
    }
}

@Composable
private fun ChecksCard(state: WorkbenchState, anchors: PanelAnchors) {
    val density = LocalDensity.current.density
    val v = state.verdict.takeIf { state.verified }
    MaskCard(RIGHT_COLUMN_WIDTH) {
        val badge = CheckText.badge(v)
        CardHeader("CHECKS", badge ?: "Checking", if (badge == "4 of 4 pass") Foundry.CLEAR else if (badge == null) Foundry.MASK_INK_3 else Foundry.CLASH, filled = badge != null)
        CheckText.lines(v, state.liveFit, state.xyLimitMm, state.unedited).forEachIndexed { i, line ->
            if (i > 0) CopperRule(0.35f)
            CheckRow(
                line,
                if (line.id == CheckId.FIT) Modifier.onGloballyPositioned { c -> anchors.fitRowDp = (c.positionInRoot().y + c.size.height / 2f) / density } else Modifier,
            )
        }
    }
}

@Composable
private fun CheckRow(line: CheckLine, modifier: Modifier = Modifier) {
    val pass = line.pass
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
            Modifier.size(40.dp).clip(CONTROL_SHAPE)
                .background(if (pass == null) Color.Transparent else if (pass) Foundry.CLEAR else Foundry.CLASH)
                .border(1.5.dp, if (pass == null) Foundry.MASK_INK_3 else Color.Transparent, CONTROL_SHAPE),
            contentAlignment = Alignment.Center,
        ) {
            T(if (pass == null) "·" else if (pass) "✓" else "✕", 22.sp, if (pass == null) Foundry.MASK_INK_3 else Foundry.MASK_BOTTOM, Foundry.BODY, FontWeight.Bold)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Caps(line.label, Foundry.MASK_INK_2, 13.sp)
            T(line.value, 21.sp, if (pass == false) Foundry.CLASH else if (pass == null) Foundry.MASK_INK_2 else Foundry.MASK_INK, Foundry.HEAD, FontWeight.ExtraBold)
            line.subs.forEach { T(it, 16.sp, Foundry.MASK_INK, MONO, FontWeight.Medium) }
        }
    }
}

@Composable
private fun StackupCard(state: WorkbenchState, anchors: PanelAnchors) {
    val density = LocalDensity.current.density
    val layers = state.layers
    val boardId = state.spec.id
    val added = state.verdict.takeIf { state.verified }?.reroute?.takeIf { state.repaired }?.newTracks.orEmpty().groupingBy { it.layer }.eachCount()
    DisposableEffect(boardId) { onDispose { anchors.stack = null } }
    MaskCard(RIGHT_COLUMN_WIDTH) {
        CardHeader("STACKUP", "${layers.size} Cu")
        val cu = layers.map { it.copperUm }.distinct().singleOrNull()?.let { "$it µm" } ?: "mixed"
        T("%.2f mm board · ${layers.size} × $cu Cu · design copper".us(state.boardThicknessMm), 16.sp, Foundry.MASK_INK_2, MONO)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            layers.forEachIndexed { i, layer ->
                LayerRow(layer, added[layer.name] ?: 0, Modifier.onGloballyPositioned { c ->
                    val p = c.positionInRoot()
                    anchors.stackRow(boardId, i, layers.size, p.x / density, (p.y + c.size.height / 2f) / density)
                })
                layer.dielectricBelow?.takeIf { i < layers.size - 1 }?.let { T(it, 13.sp, Foundry.MASK_INK_3, MONO, modifier = Modifier.padding(start = 24.dp)) }
            }
        }
    }
}

@Composable
private fun LayerRow(layer: com.tracelab.app.scene.LayerStats, added: Int, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().height(56.dp).clip(CONTROL_SHAPE)
            .background(Brush.verticalGradient(listOf(Foundry.CERAMIC_HI, Foundry.CERAMIC)))
            .border(1.dp, Foundry.CERAMIC_SHADE, CONTROL_SHAPE),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(6.dp).fillMaxHeight().background(Foundry.COPPER))
        Spacer(Modifier.width(14.dp))
        T(layer.name, 22.sp, Foundry.CERAMIC_INK, WIDE, FontWeight.Black, modifier = Modifier.width(118.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            T("${layer.copperUm} µm Cu" + if (layer.nets > 0) " · ${layer.nets} nets" else "", 14.sp, Foundry.CERAMIC_INK, MONO, FontWeight.Medium)
            T(
                when {
                    layer.segments > 0 -> "%,.0f mm routed".us(layer.routedMm) + if (layer.pours > 0) " · ${layer.pours} pours" else ""
                    layer.pours > 0 -> "${layer.pours} pours · no tracks"
                    else -> "no routed copper"
                },
                14.sp,
                Foundry.CERAMIC_INK_2,
                MONO,
            )
        }
        if (added > 0) {
            Box(Modifier.clip(CONTROL_SHAPE).background(Foundry.CLEAR_ON_CERAMIC).padding(horizontal = 8.dp, vertical = 4.dp)) { T("+$added new", 13.sp, Foundry.CERAMIC_HI, MONO, FontWeight.Medium) }
            Spacer(Modifier.width(8.dp))
        }
        Column(
            Modifier.width(64.dp).padding(end = 10.dp).clip(CONTROL_SHAPE).background(if (layer.segments > 0) Foundry.CERAMIC_INK else Color.Transparent)
                .border(1.dp, Foundry.CERAMIC_INK_3, CONTROL_SHAPE).padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            T("${layer.segments}", 18.sp, if (layer.segments > 0) Foundry.CERAMIC_HI else Foundry.CERAMIC_INK_2, WIDE, FontWeight.Black)
            T("seg", 10.sp, if (layer.segments > 0) Foundry.CERAMIC_SHADE else Foundry.CERAMIC_INK_3, MONO)
        }
    }
}

@Composable
private fun TitleBlock(state: WorkbenchState) {
    val spec = state.spec
    val c = state.counts
    MaskCard(RIGHT_COLUMN_WIDTH) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T("TRACELAB", 30.sp, Foundry.MASK_INK, WIDE, FontWeight.Black, modifier = Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Caps("PCB × enclosure", Foundry.MASK_INK_3, 11.sp)
                Caps("co-pilot", Foundry.MASK_INK_3, 11.sp)
            }
        }
        CopperRule()
        T(spec.title, 21.sp, Foundry.MASK_INK, Foundry.HEAD, FontWeight.ExtraBold)
        T(spec.kind, 14.sp, Foundry.MASK_INK_2)
        Row(Modifier.fillMaxWidth()) {
            listOf(c?.footprints to "Footprints", c?.segments to "Segments", c?.vias to "Vias", c?.copperLayers to "Cu layers").forEach { (n, label) ->
                Column(Modifier.weight(1f)) {
                    T(n?.toString() ?: "—", 26.sp, Foundry.MASK_INK, WIDE, FontWeight.Black)
                    Caps(label, Foundry.MASK_INK_3, 11.sp)
                }
            }
        }
        CopperRule(0.35f)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            T("KiCad 8", 14.sp, Foundry.MASK_INK_2, MONO)
            T(spec.provenance.licence, 14.sp, Foundry.MASK_INK_2, MONO)
            T("Lid ${state.lid.id}", 14.sp, Foundry.MASK_INK_2, MONO)
            T("${spec.editable.ref} %.2f, %.2f".us(state.pose.x, state.pose.y), 14.sp, Foundry.MASK_INK, MONO)
        }
        T("Modeled benchmark lid · ${state.lid.label.substringAfter(" · ")} · board by ${spec.provenance.author}", 13.sp, Foundry.MASK_INK_2, MONO, lines = 2)
    }
}

@Composable
private fun VerificationCard(state: WorkbenchState, onProbe: () -> Unit) {
    val v = state.verdict.takeIf { state.verified }
    MaskCard(RIGHT_COLUMN_WIDTH) {
        val badge = CheckText.badge(v)
        CardHeader("VERIFICATION", badge ?: "Checking", if (badge == "4 of 4 pass") Foundry.CLEAR else if (badge == null) Foundry.MASK_INK_3 else Foundry.CLASH, filled = badge != null)
        T("Deterministic Kotlin checks on the real board. The model only proposes a pose.", 14.sp, Foundry.MASK_INK_2, lines = 2)
        v?.checks?.forEach { c ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Caps(c.id.title, if (c.pass) Foundry.CLEAR else Foundry.CLASH, 13.sp)
                T(c.measured, 14.sp, Foundry.MASK_INK, MONO, lines = 3)
            }
        }
        CopperRule(0.35f)
        Caps("Tolerance stack · Z", Foundry.MASK_INK_2)
        state.zTolerances.chunked(2).forEach { pair ->
            Row {
                pair.forEach { (label, mm) ->
                    T(label, 13.sp, Foundry.MASK_INK_3, modifier = Modifier.width(170.dp))
                    T("%.2f mm".us(mm), 13.sp, Foundry.MASK_INK, MONO, modifier = Modifier.width(78.dp))
                }
            }
        }
        T("Required worst-case margin ${signed(FitVerifier.REQUIRED_MARGIN)} mm · XY stack %.2f mm".us(state.xyLimitMm), 13.sp, Foundry.MASK_INK, MONO)
        CopperRule(0.35f)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Caps("Ray probes", Foundry.MASK_INK_2)
            MaskButton("Run 12 probes") { onProbe() }
        }
        T(
            state.probes?.let { "PICO scene.rayCast and the Kotlin BVH agree on ${it.agreed}/${it.total} rays on Lid ${state.lid.id} · worst Δ %.3f mm".us(it.worstDeltaMm) } ?: "Compares PICO scene.rayCast against the Kotlin BVH on this lid.",
            13.sp,
            if (state.probes?.let { it.agreed == it.total } == true) Foundry.CLEAR else Foundry.MASK_INK_3,
            lines = 2,
        )
        T("Exports keep every untouched KiCad record byte-identical. Refill zones in KiCad 8 before DRC.", 13.sp, Foundry.MASK_INK_3, lines = 2)
    }
}

@Composable
fun Caliper(state: WorkbenchState) {
    if (!state.ready) {
        Box(Modifier.size(1.dp))
        return
    }
    val fit = state.liveFit
    val underRib = fit?.governing?.kind == SolidKind.LID_RIB
    val z = fit?.worstCaseMargin
    val xy = fit?.lateralGapToNearestRib
    val zPass = z != null && z >= FitVerifier.REQUIRED_MARGIN
    val xyPass = xy != null && xy > state.xyLimitMm
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        Column(
            Modifier.width(250.dp)
                .clip(CARD_SHAPE)
                .background(Brush.verticalGradient(listOf(Foundry.CERAMIC_HI, Foundry.CERAMIC)))
                .border(1.dp, Foundry.CERAMIC_SHADE, CARD_SHAPE)
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            val pass = if (underRib) zPass else xyPass || fit?.status == FitStatus.UNCOVERED
            Row {
                Caps("Rib ${state.lid.id} · ${if (pass) "clear" else (fit?.status?.label ?: "checking")}", Foundry.CERAMIC_INK_2, 13.sp, Modifier.weight(1f))
                Caps("mm", Foundry.CERAMIC_INK_3, 13.sp)
            }
            val hero = if (underRib) z else xy
            T(hero?.let { signed(it) } ?: "—", 56.sp, if (pass) Foundry.CLEAR_ON_CERAMIC else Foundry.CLASH_ON_CERAMIC, WIDE, FontWeight.Black)
            T(if (underRib) "worst-case closure · Z" else "plan gap to rib · XY", 14.sp, Foundry.CERAMIC_INK_2, MONO)
        }
        Ruler(z, xy, state.xyLimitMm, zPass, xyPass)
        Loupe(xy, state.xyLimitMm)
    }
}

@Composable
private fun Ruler(z: Double?, xy: Double?, xyLimit: Double, zPass: Boolean, xyPass: Boolean) {
    val span = RULER_MAX - RULER_MIN
    fun frac(v: Double) = ((v - RULER_MIN) / span).coerceIn(0.0, 1.0).toFloat()
    Column(Modifier.width(CALIPER_RULER_W), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row {
            Caps("Z · closure margin · ", Foundry.MASK_INK, 13.sp)
            Caps("needs ≥ ${signed(FitVerifier.REQUIRED_MARGIN)}", Foundry.COPPER_LIGHT, 13.sp)
            Spacer(Modifier.weight(1f))
            T(z?.let { "${signed(it)} mm" } ?: "", 15.sp, if (zPass) Foundry.CLEAR else Foundry.CLASH, MONO)
        }
        Box {
            Canvas(Modifier.width(CALIPER_RULER_W).height(96.dp)) {
                val w = size.width
                val beamTop = 34.dp.toPx()
                val beamH = 28.dp.toPx()
                fun x(v: Double) = frac(v) * w
                drawRect(Foundry.STEEL, Offset(0f, beamTop), androidx.compose.ui.geometry.Size(w, beamH))
                var mm = RULER_MIN
                while (mm <= RULER_MAX + 1e-9) {
                    val major = Math.round(mm) % 2 == 0L
                    drawLine(Foundry.CERAMIC_INK, Offset(x(mm), beamTop), Offset(x(mm), beamTop + if (major) beamH * 0.45f else beamH * 0.25f), strokeWidth = 1.5f)
                    mm += 0.5
                }
                drawLine(Foundry.CERAMIC_INK, Offset(x(0.0), beamTop - 30.dp.toPx()), Offset(x(0.0), beamTop + beamH + 30.dp.toPx()), strokeWidth = 2.dp.toPx())
                val barH = 22.dp.toPx()
                z?.let { v ->
                    val c = if (zPass) Foundry.CLEAR else Foundry.CLASH
                    drawRect(c.copy(alpha = 0.75f), Offset(minOf(x(0.0), x(v)), beamTop - barH - 4.dp.toPx()), androidx.compose.ui.geometry.Size(abs(x(v) - x(0.0)), barH))
                    drawLine(c, Offset(x(v), beamTop - barH - 8.dp.toPx()), Offset(x(v), beamTop), strokeWidth = 3.dp.toPx())
                }
                xy?.let { v ->
                    val c = if (xyPass) Foundry.CLEAR else Foundry.CLASH
                    drawRect(c.copy(alpha = 0.75f), Offset(minOf(x(0.0), x(v)), beamTop + beamH + 4.dp.toPx()), androidx.compose.ui.geometry.Size(abs(x(v) - x(0.0)), barH))
                    drawLine(c, Offset(x(v), beamTop + beamH), Offset(x(v), beamTop + beamH + barH + 8.dp.toPx()), strokeWidth = 3.dp.toPx())
                }
                limitMark(x(FitVerifier.REQUIRED_MARGIN), beamTop - 2.dp.toPx(), down = true)
                limitMark(x(xyLimit), beamTop + beamH + 2.dp.toPx(), down = false)
            }
            Box(Modifier.width(CALIPER_RULER_W).height(96.dp)) {
                var mm = RULER_MIN
                while (mm <= RULER_MAX + 1e-9) {
                    val label = if (mm == 0.0) "0" else if (mm > 0) "+%.0f".us(mm) else "−%.0f".us(-mm)
                    T(label, 12.sp, Foundry.CERAMIC_INK, MONO, modifier = Modifier.offset(x = CALIPER_RULER_W * frac(mm) + 3.dp, y = 50.dp))
                    mm += 2.0
                }
            }
        }
        Row {
            Caps("XY · plan gap to rib · ", Foundry.MASK_INK, 13.sp)
            Caps("needs > %.2f".us(xyLimit), Foundry.COPPER_LIGHT, 13.sp)
            Spacer(Modifier.weight(1f))
            T(xy?.let { "${signed(it, 3)} mm" } ?: "", 15.sp, if (xyPass) Foundry.CLEAR else Foundry.CLASH, MONO)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.limitMark(x: Float, y: Float, down: Boolean) {
    val s = 7.dp.toPx()
    val path = androidx.compose.ui.graphics.Path().apply {
        moveTo(x - s, if (down) y - s * 1.4f else y + s * 1.4f)
        lineTo(x + s, if (down) y - s * 1.4f else y + s * 1.4f)
        lineTo(x, y)
        close()
    }
    drawPath(path, Foundry.COPPER_LIGHT)
}

@Composable
private fun Loupe(xy: Double?, limit: Double) {
    val pass = xy != null && xy > limit
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Caps("XY × 10", Foundry.MASK_INK_2, 12.sp)
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(132.dp)) {
                val r = size.minDimension / 2
                drawCircle(Foundry.MASK_BOTTOM, r)
                drawCircle(Foundry.GOLD, r, style = Stroke(2.dp.toPx()))
                val w = size.width
                fun x(v: Double) = ((v - (limit - LOUPE_HALF_MM)) / (2 * LOUPE_HALF_MM)).coerceIn(0.0, 1.0).toFloat() * w
                var mm = limit - LOUPE_HALF_MM
                var k = 0
                while (mm <= limit + LOUPE_HALF_MM + 1e-9) {
                    val major = k % 5 == 0
                    val h = if (major) r * 0.5f else r * 0.25f
                    drawLine(Foundry.MASK_INK_3, Offset(x(mm), r - h / 2), Offset(x(mm), r + h / 2), strokeWidth = 1.5f)
                    mm += 0.01
                    k++
                }
                drawLine(Foundry.COPPER_LIGHT, Offset(x(limit), r * 0.25f), Offset(x(limit), r * 1.75f), strokeWidth = 2.5.dp.toPx())
                xy?.let { v -> drawCircle(if (pass) Foundry.CLEAR else Foundry.CLASH, 8.dp.toPx(), Offset(x(v), r)) }
            }
        }
        T(xy?.let { "%.3f".us(it) } ?: "—", 16.sp, if (pass) Foundry.CLEAR else Foundry.CLASH, MONO)
        T("limit %.2f".us(limit), 12.sp, Foundry.COPPER_LIGHT, MONO)
    }
}
