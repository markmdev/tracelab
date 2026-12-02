package com.tracelab.engine.repair

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.CopperModel
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.board.Track
import com.tracelab.engine.geom.Polygon
import com.tracelab.engine.geom.Vec2
import com.tracelab.engine.mech.FitResult
import com.tracelab.engine.mech.FitStatus
import com.tracelab.engine.mech.FitVerifier
import com.tracelab.engine.mech.ToleranceStack
import com.tracelab.engine.mech.LidVariant
import com.tracelab.engine.route.RerouteResult
import com.tracelab.engine.route.Rerouter
import com.tracelab.engine.rules.AntennaKeepout
import com.tracelab.engine.rules.AntennaReport
import com.tracelab.engine.rules.PathMeasure
import com.tracelab.engine.rules.RoutedPaths
import com.tracelab.engine.rules.Silkscreen
import com.tracelab.engine.scenario.HeroScenario
import com.tracelab.engine.scenario.Pose
import java.util.Locale

enum class CheckId(val title: String) {
    FIT("Lid fit"),
    COPPER("Copper reconnect"),
    RULES("Keep-outs and courtyards"),
    LOOP("Power-path lengths"),
}

data class CheckResult(val id: CheckId, val pass: Boolean, val measured: String, val details: List<String>)

data class RepairVerdict(
    val variant: LidVariant,
    val pose: Pose,
    val inBounds: Boolean,
    val checks: List<CheckResult>,
    val fit: FitResult?,
    val reroute: RerouteResult?,
    val antenna: AntennaReport?,
    val paths: List<PathMeasure>,
    val millis: Double,
) {
    val pass get() = inBounds && checks.size == CheckId.values().size && checks.all { it.pass }

    fun feedback(): String = buildString {
        if (!inBounds) append("OUT_OF_BOUNDS: pose ${pose.label()} is outside the allowed target bounds.\n")
        for (c in checks) append("${c.id} ${if (c.pass) "PASS" else "FAIL"}: ${c.measured}${if (c.details.isEmpty()) "" else " | " + c.details.joinToString("; ")}\n")
    }.trim()
}

class RepairVerifier(val board: Board, val rules: DesignRules, val variant: LidVariant) {
    val scenario = HeroScenario(board, rules, variant)
    private val fit = FitVerifier(scenario.enclosure)
    private val rerouter = Rerouter(board, rules)
    private val baseCourtyards = board.footprints.associate { it.ref to it.courtyard() }
    private val basePaths = pathsFor(board.tracks, null)
    val baselineFit: FitResult = fit.check(scenario.bodies().first { it.ref == scenario.editable })

    fun baselinePaths() = basePaths

    fun placementBlocked(pose: Pose): Boolean {
        val ref = scenario.editable
        val body = scenario.bodies(ref to pose).first { it.ref == ref }
        val status = fit.check(body).status
        if (status != FitStatus.CLEAR && status != FitStatus.UNCOVERED) return true
        val moved = board.footprint(ref).courtyard(Vec2(pose.x, pose.y), pose.rotation) ?: return false
        val outline = board.outline
        return moved.points.any { !outline.contains(it) } || baseCourtyards.any { (r, c) -> r != ref && c != null && c.overlaps(moved) } ||
            Silkscreen.conflicts(board, ref, Vec2(pose.x, pose.y), pose.rotation).isNotEmpty()
    }

    fun evaluate(pose: Pose): RepairVerdict {
        val started = System.nanoTime()
        val ref = scenario.editable
        if (!scenario.bounds.contains(pose)) {
            return RepairVerdict(variant, pose, false, emptyList(), null, null, null, emptyList(), (System.nanoTime() - started) / 1e6)
        }
        val body = scenario.bodies(ref to pose).first { it.ref == ref }
        val fitResult = fit.check(body)
        val fitPass = fitResult.status == FitStatus.CLEAR || fitResult.status == FitStatus.UNCOVERED
        val fitCheck = CheckResult(
            CheckId.FIT,
            fitPass,
            fitResult.worstCaseMargin?.let { "worst-case closure margin %s mm (nominal %s mm, needs ≥ +0.30)".us(signed(it), signed(fitResult.nominalMargin!!)) } ?: fitResult.status.label,
            listOfNotNull(
                fitResult.governing?.let { "governing feature: ${it.id}" },
                fitResult.lateralGapToNearestRib?.let { "lateral gap to rib %.3f mm (the body leaves the rib's shadow only when this exceeds %.2f mm)".us(it, ToleranceStack().xyStack(body.planTolerance)) },
                "status: ${fitResult.status.label}",
            ),
        )

        val reroute = rerouter.reroute(ref, pose)
        val copperCheck = CheckResult(
            CheckId.COPPER,
            reroute.ok,
            "${reroute.reroutedPads} pads rerouted, ${reroute.newTracks.size} new segments, ${reroute.danglingEnds} dangling ends, ${reroute.violations.size} clearance violations",
            reroute.failures + reroute.violations.map { it.describe() } +
                listOfNotNull(if (!reroute.partitionsPreserved && reroute.failures.isEmpty()) "pad connectivity on touched nets changed" else null),
        )

        val fp = board.footprint(ref)
        val movedCourtyard = fp.courtyard(Vec2(pose.x, pose.y), pose.rotation)
        val courtyardHits = baseCourtyards.filter { (r, c) -> r != ref && c != null && movedCourtyard != null && c.overlaps(movedCourtyard) }.keys.toList()
        val outline = board.outline
        val outside = movedCourtyard?.points?.any { !outline.contains(it) } ?: false
        val editedTracks = editedTracks(reroute)
        val model = CopperModel.of(board, editedTracks, mapOf(fp to (Vec2(pose.x, pose.y) to pose.rotation)), includeFills = false)
        val antenna = AntennaKeepout.check(board, model, baseCourtyards + (ref to movedCourtyard), scenario.enclosure.lid)
        val silk = Silkscreen.conflicts(board, ref, Vec2(pose.x, pose.y), pose.rotation)
        val rulesPass = courtyardHits.isEmpty() && !outside && antenna.clear && silk.isEmpty()
        val rulesCheck = CheckResult(
            CheckId.RULES,
            rulesPass,
            "${courtyardHits.size} courtyard overlaps, ${silk.size} silkscreen-over-pad conflicts, antenna keep-out ${if (antenna.clear) "clear" else "intruded"}",
            courtyardHits.map { "courtyard overlaps $it" } +
                listOfNotNull(if (outside) "courtyard leaves the board outline" else null) +
                antenna.copperIntrusions.map { "copper in ${antenna.module} antenna keep-out: $it" } +
                antenna.courtyardIntrusions.map { "part in antenna keep-out: $it" } +
                antenna.lidMetalOverKeepout.map { "lid metal over antenna keep-out: $it" } + silk,
        )

        val paths = pathsFor(editedTracks, ref to (Vec2(pose.x, pose.y) to pose.rotation))
        val loopIssues = ArrayList<String>()
        for (spec in RoutedPaths.HOT_LOOP) {
            val before = basePaths.first { it.spec == spec }.lengthMm
            val after = paths.first { it.spec == spec }.lengthMm
            if (before == null || after == null || kotlin.math.abs(before - after) > 0.01) loopIssues += "${spec.id} changed: ${fmt(before)} → ${fmt(after)} mm"
        }
        val hotNets = RoutedPaths.HOT_LOOP.map { board.netCode(it.net) }.toSet()
        if (reroute.touchedNets.any { it in hotNets }) loopIssues += "candidate touches a hot-loop net"
        val outBefore = basePaths.first { it.spec == RoutedPaths.OUTPUT }.lengthMm
        val outAfter = paths.first { it.spec == RoutedPaths.OUTPUT }.lengthMm
        if (outBefore == null || outAfter == null) loopIssues += "${RoutedPaths.OUTPUT.id} has no routed path"
        else if (outAfter > outBefore + HeroScenario.OUTPUT_PATH_ALLOWANCE_MM) {
            loopIssues += "${RoutedPaths.OUTPUT.id} %.2f mm exceeds baseline %.2f + %.1f mm".us(outAfter, outBefore, HeroScenario.OUTPUT_PATH_ALLOWANCE_MM)
        }
        val loopCheck = CheckResult(
            CheckId.LOOP,
            loopIssues.isEmpty() && reroute.failures.isEmpty(),
            "L1→C3 routed %s mm (baseline %s, allowance +%.1f); MP1584 hot-loop paths unchanged: %s".us(
                fmt(outAfter), fmt(outBefore), HeroScenario.OUTPUT_PATH_ALLOWANCE_MM, if (loopIssues.none { it.startsWith("HL") }) "yes" else "no",
            ),
            loopIssues,
        )
        return RepairVerdict(variant, pose, true, listOf(fitCheck, copperCheck, rulesCheck, loopCheck), fitResult, reroute, antenna, paths, (System.nanoTime() - started) / 1e6)
    }

    fun editedTracks(r: RerouteResult): List<Track> {
        val removed = r.removedTracks.toSet()
        return board.tracks.filter { it !in removed } + r.newTracks.map { Track(it.start, it.end, it.width, it.layer, it.net, "new", board.root) }
    }

    private fun pathsFor(tracks: List<Track>, override: Pair<String, Pair<Vec2, Double>>?): List<PathMeasure> {
        val pads = RoutedPaths.padIndex(board, override)
        return (RoutedPaths.HOT_LOOP + RoutedPaths.OUTPUT + RoutedPaths.RETURN).map { RoutedPaths.measure(board, tracks, pads, it) }
    }

    fun courtyard(ref: String): Polygon? = baseCourtyards[ref]

    companion object {
        fun signed(v: Double) = (if (v >= 0) "+" else "−") + "%.2f".us(kotlin.math.abs(v))
        fun fmt(v: Double?) = v?.let { "%.2f".us(it) } ?: "unrouted"
    }
}

fun String.us(vararg args: Any?): String = String.format(Locale.US, this, *args)
