package com.tracelab.app.content

import com.tracelab.app.session.us
import com.tracelab.engine.mech.FitResult
import com.tracelab.engine.mech.FitStatus
import com.tracelab.engine.mech.FitVerifier
import com.tracelab.engine.repair.CheckId
import com.tracelab.engine.repair.CheckResult
import com.tracelab.engine.repair.RepairVerdict
import com.tracelab.engine.route.Landing
import com.tracelab.engine.route.Violation

data class CheckLine(val id: CheckId, val pass: Boolean?, val value: String, val subs: List<String>) {
    val label get() = id.name.lowercase().replaceFirstChar { it.uppercase() }
}

object CheckText {
    const val SUB_BUDGET = 40


    fun badge(verdict: RepairVerdict?): String? = when {
        verdict == null -> null
        !verdict.inBounds -> "Outside allowed area"
        verdict.checks.isEmpty() -> "No checks run"
        else -> verdict.checks.count { !it.pass }.let { if (it == 0) "4 of 4 pass" else "$it of 4 ${if (it == 1) "fails" else "fail"}" }
    }

    fun lines(verdict: RepairVerdict?, fit: FitResult?, xyLimitMm: Double, unedited: Boolean): List<CheckLine> {
        val checks = verdict?.checks.orEmpty().associateBy { it.id }
        return listOf(fit(checks[CheckId.FIT], fit, xyLimitMm), if (unedited && verdict != null) original(checks[CheckId.COPPER]) else copper(checks[CheckId.COPPER], verdict), rules(checks[CheckId.RULES]), loop(checks[CheckId.LOOP]))
    }

    private fun fit(c: CheckResult?, fit: FitResult?, xyLimitMm: Double): CheckLine {
        val live = fit?.worstCaseMargin?.let { it >= FitVerifier.REQUIRED_MARGIN } ?: (fit?.status == FitStatus.UNCOVERED)
        val pass = if (fit == null) c?.pass else live && c?.pass != false
        return CheckLine(
            CheckId.FIT,
            pass,
            fit?.worstCaseMargin?.let { "${signed(it)} mm worst case" } ?: fit?.status?.label ?: "Checking…",
            listOfNotNull(
                fit?.nominalMargin?.let { "${signed(it)} nominal · needs ≥ ${signed(FitVerifier.REQUIRED_MARGIN)}" },
                fit?.lateralGapToNearestRib?.let { "plan gap ${signed(it, 3)} · needs > %.2f".us(xyLimitMm) },
            ),
        )
    }

    private fun original(c: CheckResult?) = if (c?.pass == false) CheckLine(CheckId.COPPER, false, "Original copper open", listOf(if (c.details.size == 1) "${c.details.single().substringBefore(' ')} has no track or fill" else "${c.details.size} pads have no track or fill", "nothing rerouted"))
    else CheckLine(CheckId.COPPER, c?.pass, "Original copper intact", listOf("Unedited baseline · 0 new segments", "design tracks, nothing rerouted"))

    private fun copper(c: CheckResult?, verdict: RepairVerdict?): CheckLine {
        val r = verdict?.reroute
        if (c == null || r == null) return pending(CheckId.COPPER, verdict)
        val splits = r.violations.count { it.rule == Violation.POUR_SPLIT }
        val clearance = r.violations.size - splits
        val value = if (r.zonePads.isEmpty()) "${r.reroutedPads} pads rerouted" else "${r.reroutedPads} rerouted · ${r.zonePads.size} by pour"
        val detached = r.zoneLandings.count { it.landing == Landing.DETACHED }
        val refill = r.zoneLandings.count { it.landing == Landing.NEEDS_REFILL }
        val second = when {
            r.failures.isNotEmpty() -> "${r.failures.size} pads unreachable"
            detached > 0 -> "$detached pads cut off from their pour"
            refill > 0 -> "$refill pads need a KiCad zone refill"
            splits > 0 -> "$clearance clearance · $splits pour split"
            !r.partitionsPreserved -> "pad connectivity changed"
            r.zonePads.isNotEmpty() -> "$clearance clearance · refill rejoins ${r.zonePads.size}"
            else -> "$clearance clearance violations"
        }
        return CheckLine(CheckId.COPPER, c.pass, value, listOf("${r.newTracks.size} new segments · ${r.danglingEnds} dangling ends", second))
    }

    private val RULES = Regex("""^(\d+) (new )?courtyard overlaps, (\d+) silkscreen-over-pad conflicts, (.+)$""")
    private val LOOP = Regex("""^(.+?) routed (\S+) mm \(baseline (\S+), allowance \+(\S+)\); (.+) unchanged: (yes|no)$""")

    private fun rules(c: CheckResult?): CheckLine {
        if (c == null) return pending(CheckId.RULES, null)
        val m = RULES.matchEntire(c.measured) ?: return CheckLine(CheckId.RULES, c.pass, c.measured.substringBefore(','), emptyList())
        val (overlaps, fresh, silk, antenna) = m.destructured
        return CheckLine(CheckId.RULES, c.pass, "$overlaps ${fresh}courtyard overlaps", listOf("$silk silkscreen-over-pad conflicts", antenna))
    }

    private fun loop(c: CheckResult?): CheckLine {
        if (c == null) return pending(CheckId.LOOP, null)
        val m = LOOP.matchEntire(c.measured) ?: return CheckLine(CheckId.LOOP, c.pass, c.measured.substringBefore(" ("), emptyList())
        val (path, routed, baseline, allowance, protectedLabel, unchanged) = m.destructured
        val label = protectedLabel.removeSuffix(" paths").removeSuffix(" copper")
        return CheckLine(
            CheckId.LOOP,
            c.pass,
            "$path routed $routed mm",
            listOf("baseline $baseline · allowance +$allowance", if (unchanged == "yes") "$label unchanged" else "$label changed"),
        )
    }

    private fun pending(id: CheckId, verdict: RepairVerdict?) = CheckLine(
        id,
        null,
        when {
            verdict == null -> "Checking…"
            !verdict.inBounds -> "Outside allowed area"
            else -> "Not run"
        },
        emptyList(),
    )
}
