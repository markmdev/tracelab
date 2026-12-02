package com.tracelab.app.content

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Slider
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.Text
import com.tracelab.app.scene.BoardScene
import com.tracelab.app.session.Workbench
import com.tracelab.app.session.Workbench.Command
import com.tracelab.app.session.WorkbenchState
import com.tracelab.app.session.us
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.mech.FitStatus
import com.tracelab.engine.mech.FitVerifier
import com.tracelab.engine.mech.ToleranceStack

private val PANEL = Color(0xEB0F1416)
private val CARD = Color(0x14FFFFFF)
private val INK = Color(0xFFF2F5F7)
private val MUTED = Color(0xA6F2F5F7)
private val ACCENT = Color(0xFF38E1C6)
private val ON_ACCENT = Color(0xFF06201B)
private val PASS = Color(0xFF3CCB7F)
private val FAIL = Color(0xFFFF6B6E)
private val WARN = Color(0xFFF0B43C)
private val AI_LOG_HEIGHT = 106.dp
private val LABEL_WIDTH = 74.dp
val PANEL_WIDTH = 620.dp

@Composable
fun ControlPanel(state: WorkbenchState, send: (Command) -> Unit) {
    Column(
        modifier = Modifier.width(PANEL_WIDTH).clip(RoundedCornerShape(28.dp)).background(PANEL).padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("TRACELAB", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = INK)
            Text("PCB × enclosure co-pilot", fontSize = 15.sp, color = MUTED)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("${state.boardName} · KiCad 8 · MIT", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = INK)
            Text(if (state.ready) state.counts else "${state.loadingStep}…", fontSize = 13.sp, color = MUTED)
        }
        if (!state.ready) return@Column
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Lid", fontSize = 14.sp, color = MUTED)
            listOf(Enclosure.LID_A, Enclosure.LID_B).forEach { v ->
                Choice(v.label, selected = state.lid.id == v.id) { send(Command.SelectLid(v)) }
            }
        }
        FitBanner(state)
        Card {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("AI repair", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = INK)
                Badge("Recorded AI run")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Workbench.TRIALS.forEachIndexed { i, t ->
                    Button(
                        onClick = { send(Command.ReplayRecorded(t)) },
                        colors = if (i == 0) ButtonDefaults.buttonColors(ACCENT, ON_ACCENT) else ButtonDefaults.buttonColors(CARD, INK),
                    ) { Text(if (i == 0) "Replay repair" else "Trial ${i + 1}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                }
                Button(onClick = { send(Command.TryLive) }) { Text("Try live", fontSize = 14.sp) }
            }
            Column(Modifier.height(AI_LOG_HEIGHT), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val run = state.ai
                if (run == null) {
                    Line("The model proposes one C3 pose at a time. Kotlin checks accept or reject it.", MUTED)
                    Line("Live calls go to Claude Sonnet 5.5 through the relay at ${state.relayUrl.removePrefix("http://")}.", MUTED)
                    return@Column
                }
                run.attempts.forEach { a ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Dot(if (a.pass) PASS else FAIL)
                        Line("Call ${a.call} · ${a.pose?.let { "x %.2f, y %.2f".us(it.x, it.y) } ?: "no pose"} · ${if (a.pass) "accepted" else a.headline}", INK)
                    }
                }
                Line(run.status, if (run.accepted) PASS else MUTED, FontWeight.Medium)
                if (run.attempts.isNotEmpty()) {
                    Line("${run.source} · request ${run.attempts.last().requestId} · ${"$%.4f".us(run.costUsd)}${if (run.rejectThenAccept) " · rejected, then accepted" else ""}", MUTED)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { send(Command.NearestClear) }) { Text("Nearest clear pose", fontSize = 14.sp) }
            Button(onClick = { send(Command.Reset) }) { Text("Reset C3", fontSize = 14.sp) }
            Button(onClick = { send(Command.Sheet(!state.sheetOpen)) }) { Text(if (state.sheetOpen) "Hide checks" else "Verification", fontSize = 14.sp) }
            Button(
                onClick = { send(Command.Export) },
                colors = if (state.repaired) ButtonDefaults.buttonColors(ACCENT, ON_ACCENT) else ButtonDefaults.buttonColors(CARD, MUTED),
            ) { Text("Export", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
        }
        Line(state.export?.let { "Saved ${it.fileName} · sha ${it.sha256.take(12)} · refill zones in KiCad before DRC" } ?: state.message ?: " ", MUTED)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Z-explode", fontSize = 14.sp, color = INK, modifier = Modifier.width(LABEL_WIDTH))
            Slider(value = state.explode, onValueChange = { send(Command.Explode(it)) }, modifier = Modifier.width(320.dp), valueRange = 0f..1f)
            Text("%.0f%%".us(state.explode * 100), fontSize = 13.sp, color = MUTED)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Thermal", fontSize = 14.sp, color = INK, modifier = Modifier.width(LABEL_WIDTH))
            Switch(checked = state.thermal.enabled, onCheckedChange = { send(Command.Thermal(it)) })
            listOf(0.5, 1.0, 1.5).forEach { a ->
                Choice("%.1f A".us(a), selected = state.thermal.amps == a) { send(Command.Thermal(true, a)) }
            }
            state.thermal.peakRiseC?.takeIf { state.thermal.enabled }?.let { Text("peak +%.1f °C".us(it), fontSize = 13.sp, color = WARN) }
        }
    }
}

@Composable
private fun Line(text: String, color: Color, weight: FontWeight = FontWeight.Normal) {
    Text(text, fontSize = 13.sp, color = color, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun FitBanner(state: WorkbenchState) {
    val fit = state.liveFit
    val underRib = fit?.governing?.id?.startsWith("rib") == true
    val color = when {
        fit == null -> MUTED
        !underRib -> PASS
        fit.status == FitStatus.CLASH || fit.status == FitStatus.TOUCHING -> FAIL
        fit.status == FitStatus.AT_RISK -> WARN
        else -> PASS
    }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Dot(color)
            Text(
                when {
                    fit == null -> "Checking fit…"
                    underRib -> "C3 vs rib ${state.lid.id}: ${BoardScene.signedMm(fit.worstCaseMargin!!)} worst case (${BoardScene.signedMm(fit.nominalMargin!!)} nominal)"
                    else -> "C3 clears rib ${state.lid.id} in plan by %.2f mm".us(fit.lateralGapToNearestRib ?: 0.0)
                },
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = INK,
            )
        }
        Text(
            "C3 at x %.2f, y %.2f, %.0f° · ${state.poseSource}${if (state.evaluating) " · verifying…" else ""}".us(state.pose.x, state.pose.y, state.pose.rotation),
            fontSize = 13.sp,
            color = MUTED,
        )
        state.verdict?.let { v ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                v.checks.forEach { c ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Dot(if (c.pass) PASS else FAIL)
                        Text(c.id.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = INK)
                    }
                }
            }
        }
    }
}

@Composable
fun VerificationPanel(state: WorkbenchState, send: (Command) -> Unit, onProbe: () -> Unit) {
    if (!state.sheetOpen || !state.ready) {
        Box(Modifier.size(1.dp))
        return
    }
    Column(
        modifier = Modifier.width(PANEL_WIDTH).clip(RoundedCornerShape(28.dp)).background(PANEL).padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val v = state.verdict
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Verification", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = INK)
            v?.let {
                val failed = it.checks.count { c -> !c.pass }
                Badge(if (it.pass) "All four checks pass" else "$failed of 4 checks fail", if (it.pass) PASS else FAIL)
            }
        }
        Text("Deterministic Kotlin checks on the real board. The model only proposes a pose.", fontSize = 13.sp, color = MUTED)
        v?.checks?.forEach { c ->
            Card {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Dot(if (c.pass) PASS else FAIL)
                    Text(c.id.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = INK)
                }
                Line(c.measured, INK)
            }
        }
        Card {
            Text("Tolerance stack (Z)", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = INK)
            val stack = ToleranceStack()
            stack.lines(0.30).chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { (label, mm) ->
                        Text(label, fontSize = 12.sp, color = MUTED, modifier = Modifier.width(170.dp))
                        Text("%.2f mm".us(mm), fontSize = 12.sp, color = INK, modifier = Modifier.width(70.dp))
                    }
                }
            }
            Text("Required worst-case margin +%.2f mm · XY stack %.2f mm".us(FitVerifier.REQUIRED_MARGIN, stack.xyStack(0.20)), fontSize = 12.sp, color = INK)
        }
        Card {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Ray probes", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = INK)
                Button(onClick = onProbe) { Text("Run 12 probes", fontSize = 13.sp) }
            }
            Text(
                state.probes?.let { "PICO scene.rayCast and Kotlin BVH agree on ${it.agreed}/${it.total} rays · worst Δ %.3f mm".us(it.worstDeltaMm) } ?: "Compares PICO scene.rayCast against the Kotlin BVH on the lid.",
                fontSize = 12.sp,
                color = if (state.probes?.let { it.agreed == it.total } == true) PASS else MUTED,
            )
        }
        Line("Exports keep every untouched KiCad record byte-identical. Refill zones in KiCad 8 before DRC.", MUTED)
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(CARD).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        colors = if (selected) ButtonDefaults.buttonColors(INK, Color(0xFF0F1416)) else ButtonDefaults.buttonColors(CARD, INK),
    ) { Text(label, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) }
}

@Composable
private fun Badge(label: String, tint: Color = ACCENT) {
    Box(Modifier.clip(CircleShape).background(tint.copy(alpha = 0.18f)).padding(horizontal = 12.dp, vertical = 5.dp)) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = tint)
    }
}

@Composable
private fun Dot(color: Color) {
    Box(Modifier.size(10.dp).clip(CircleShape).background(color))
}
