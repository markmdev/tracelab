package com.tracelab.app.content

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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

@Composable
fun ControlPanel(state: WorkbenchState, send: (Command) -> Unit) {
    Column(
        modifier = Modifier.width(620.dp).clip(RoundedCornerShape(28.dp)).background(PANEL).padding(horizontal = 26.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("TRACELAB", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = INK)
            Text("PCB × enclosure co-pilot", fontSize = 15.sp, color = MUTED)
        }
        Text("${state.boardName} · KiCad 8 · MIT", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = INK)
        if (!state.ready) {
            Text("${state.loadingStep}…", fontSize = 15.sp, color = MUTED)
            return@Column
        }
        Text(state.counts, fontSize = 13.sp, color = MUTED)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Lid", fontSize = 14.sp, color = MUTED)
            listOf(Enclosure.LID_A, Enclosure.LID_B).forEach { v ->
                Choice(v.label, selected = state.lid.id == v.id) { send(Command.SelectLid(v)) }
            }
        }
        FitBanner(state)
        Card {
            Text("AI repair", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = INK)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Workbench.TRIALS.forEachIndexed { i, t ->
                    Button(
                        onClick = { send(Command.ReplayRecorded(t)) },
                        colors = if (i == 0) ButtonDefaults.buttonColors(ACCENT, ON_ACCENT) else ButtonDefaults.buttonColors(CARD, INK),
                    ) { Text(if (i == 0) "Replay repair" else "Trial ${i + 1}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                }
                Badge("Recorded AI run")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { send(Command.TryLive) }) { Text("Try live repair", fontSize = 14.sp) }
                Text("Claude Sonnet 5.5 via relay at ${state.relayUrl.removePrefix("http://")}", fontSize = 12.sp, color = MUTED)
            }
            state.ai?.let { run ->
                Text(run.goal, fontSize = 13.sp, color = MUTED)
                run.attempts.forEach { a ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Dot(if (a.pass) PASS else FAIL)
                        Text(
                            "Call ${a.call} · ${a.pose?.let { "x %.2f, y %.2f".us(it.x, it.y) } ?: "no pose"} · ${if (a.pass) "accepted" else a.headline.take(70)}",
                            fontSize = 13.sp,
                            color = INK,
                        )
                    }
                }
                Text(run.status, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = if (run.accepted) PASS else MUTED)
                if (run.attempts.isNotEmpty()) {
                    Text(
                        "${run.source} · request ${run.attempts.last().requestId} · ${"$%.4f".us(run.costUsd)}${if (run.rejectThenAccept) " · rejected, then a different pose accepted" else ""}",
                        fontSize = 12.sp,
                        color = MUTED,
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { send(Command.NearestClear) }) { Text("Nearest clear pose", fontSize = 14.sp) }
            Button(onClick = { send(Command.Reset) }) { Text("Reset C3", fontSize = 14.sp) }
            Button(onClick = { send(Command.Sheet(!state.sheetOpen)) }) { Text(if (state.sheetOpen) "Hide verification" else "Verification", fontSize = 14.sp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Z-explode", fontSize = 14.sp, color = INK)
            Slider(value = state.explode, onValueChange = { send(Command.Explode(it)) }, modifier = Modifier.width(300.dp), valueRange = 0f..1f)
            Text("%.0f%%".us(state.explode * 100), fontSize = 13.sp, color = MUTED)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Thermal", fontSize = 14.sp, color = INK)
            Switch(checked = state.thermal.enabled, onCheckedChange = { send(Command.Thermal(it)) })
            listOf(0.5, 1.0, 1.5).forEach { a ->
                Choice("%.1f A".us(a), selected = state.thermal.amps == a) { send(Command.Thermal(true, a)) }
            }
            state.thermal.peakRiseC?.takeIf { state.thermal.enabled }?.let { Text("peak +%.1f °C".us(it), fontSize = 13.sp, color = WARN) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { send(Command.Export) },
                colors = if (state.repaired) ButtonDefaults.buttonColors(ACCENT, ON_ACCENT) else ButtonDefaults.buttonColors(CARD, MUTED),
            ) { Text("Export .kicad_pcb", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
            Text(
                state.export?.let { "Saved ${it.fileName} · sha ${it.sha256.take(12)} · refill zones in KiCad before DRC" } ?: state.message.orEmpty(),
                fontSize = 12.sp,
                color = MUTED,
            )
        }
    }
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
        modifier = Modifier.width(600.dp).clip(RoundedCornerShape(28.dp)).background(PANEL).padding(horizontal = 26.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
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
                Text(c.measured, fontSize = 13.sp, color = INK)
                c.details.take(3).forEach { Text(it, fontSize = 12.sp, color = MUTED) }
            }
        }
        Card {
            Text("Tolerance stack (Z)", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = INK)
            val stack = ToleranceStack()
            stack.lines(0.30).forEach { (label, mm) ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label, fontSize = 12.sp, color = MUTED, modifier = Modifier.width(260.dp))
                    Text("%.2f mm".us(mm), fontSize = 12.sp, color = INK)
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
        Text("Exports keep every untouched KiCad record byte-identical. Refill zones (B) in KiCad 8 before running DRC.", fontSize = 12.sp, color = MUTED)
        Button(onClick = { send(Command.Sheet(false)) }) { Text("Close", fontSize = 14.sp) }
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
