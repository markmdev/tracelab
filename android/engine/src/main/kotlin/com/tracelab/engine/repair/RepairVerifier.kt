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
import com.tracelab.engine.route.Landing
import com.tracelab.engine.route.RerouteResult
import com.tracelab.engine.route.Rerouter
import com.tracelab.engine.route.Violation
import com.tracelab.engine.rules.AntennaKeepout
import com.tracelab.engine.rules.AntennaReport
import com.tracelab.engine.rules.PathMeasure
import com.tracelab.engine.rules.RoutedPaths
import com.tracelab.engine.scenario.BoardScenario
import com.tracelab.engine.scenario.BoardSpec
import com.tracelab.engine.rules.Silkscreen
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

    // WHY: four green checks on a part that never moved verify the board as it was loaded; a repair needs an edit the router accepted.
    val repaired get() = pass && reroute?.ok == true

    fun feedback(): String = buildString {
        if (!inBounds) append("OUT_OF_BOUNDS: pose ${pose.label()} is outside the allowed target bounds.\n")
        for (c in checks) append("${c.id} ${if (c.pass) "PASS" else "FAIL"}: ${c.measured}${if (c.details.isEmpty()) "" else " | " + c.details.joinToString("; ")}\n")
        if (pass && reroute == null) append("UNCHANGED: the part is still at its designed pose ${pose.label()}, so nothing was repaired. Propose a move.\n")
    }.trim()
}

class RepairVerifier(val spec: BoardSpec, val board: Board, val rules: DesignRules, val variant: LidVariant) {
    val scenario = BoardScenario(spec, board, rules, variant)
    private val paths = spec.paths
    private val fit = FitVerifier(scenario.enclosure)
    private val rerouter = Rerouter(board, rules)
    private val baseCourtyards = board.footprints.associate { it.ref to it.courtyard() }
    private val basePaths = pathsFor(board.tracks, null)
    val baselineFit: FitResult = fit.check(scenario.body())

    // WHY: an unmoved part skips the router, so its pads are checked once against the copper the board was loaded with.
    val designedCopper: List<String> by lazy { rerouter.openPads(scenario.editable) }
    private val sameSide = board.footprints.filter { it.isBack == board.footprint(scenario.editable).isBack }.map { it.ref }.toSet()
    private val designedCourtyard = baseCourtyards[scenario.editable]
    private val designedOverlapArea: Map<String, Double> = baseCourtyards.filter { (r, c) -> r != scenario.editable && r in sameSide && c != null && designedCourtyard != null && c.overlaps(designedCourtyard) }
        .mapValues { (_, c) -> overlapArea(c!!, designedCourtyard!!) }
    val designedOverlaps: Set<String> get() = designedOverlapArea.keys
    private val designedOutside = designedCourtyard?.points?.any { !board.outline.contains(it) } ?: false

    private fun newOverlaps(moved: Polygon) = baseCourtyards.filter { (r, c) ->
        r != scenario.editable && r in sameSide && c != null && c.overlaps(moved) && overlapArea(c, moved) > (designedOverlapArea[r] ?: -1.0) + 1e-6
    }.keys.toList()

    private fun overlapArea(a: Polygon, b: Polygon): Double {
        val r = a.bounds
        val t = b.bounds
        val w = minOf(r.maxX, t.maxX) - maxOf(r.minX, t.minX)
        val h = minOf(r.maxY, t.maxY) - maxOf(r.minY, t.minY)
        return if (w > 0 && h > 0) w * h else 0.0
    }

    private fun leavesOutline(moved: Polygon) = !designedOutside && moved.points.any { !board.outline.contains(it) }

    fun baselinePaths() = basePaths

    fun placementBlocked(pose: Pose): Boolean = blockReason(pose) != null

    fun blockReason(pose: Pose): String? {
        val ref = scenario.editable
        val body = scenario.body(pose)
        val fitResult = fit.check(body)
        if (fitResult.status != FitStatus.CLEAR && fitResult.status != FitStatus.UNCOVERED) return "fit ${fitResult.status.name} vs ${fitResult.governing?.id}"
        val moved = board.footprint(ref).courtyard(Vec2(pose.x, pose.y), pose.rotation) ?: return null
        if (leavesOutline(moved)) return "courtyard leaves outline"
        newOverlaps(moved).firstOrNull()?.let { return "courtyard overlaps $it" }
        return Silkscreen.conflicts(board, ref, Vec2(pose.x, pose.y), pose.rotation).firstOrNull()?.let { "silk $it" }
    }

    fun evaluate(pose: Pose): RepairVerdict {
        val started = System.nanoTime()
        val ref = scenario.editable
        if (!scenario.bounds.contains(pose)) {
            return RepairVerdict(variant, pose, false, emptyList(), null, null, null, emptyList(), (System.nanoTime() - started) / 1e6)
        }
        val body = scenario.body(pose)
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

        // WHY: at the designed pose nothing moved, so the board keeps its own copper and there is nothing to reroute.
        val reroute = if (pose == scenario.startPose) null else rerouter.reroute(ref, pose)
        val copperCheck = if (reroute == null) CheckResult(CheckId.COPPER, designedCopper.isEmpty(), if (designedCopper.isEmpty()) DESIGNED_COPPER else OPEN_COPPER.us(designedCopper.size), designedCopper) else CheckResult(
            CheckId.COPPER,
            reroute.ok,
            "${reroute.reroutedPads} pads rerouted, ${reroute.newTracks.size} new segments, ${reroute.danglingEnds} dangling ends, ${reroute.violations.count { it.rule != Violation.POUR_SPLIT }} clearance violations" +
                (if (reroute.violations.any { it.rule == Violation.POUR_SPLIT }) ", ${reroute.violations.count { it.rule == Violation.POUR_SPLIT }} pour split" else "") +
                (if (reroute.zonePads.isEmpty()) "" else ", ${reroute.zonePads.size} pads rejoin their pour on refill") +
                landingCount(reroute, Landing.NEEDS_REFILL, "need a KiCad zone refill to confirm") +
                landingCount(reroute, Landing.DETACHED, "cut off from their pour"),
            reroute.failures + reroute.violations.map { it.describe() } + reroute.zoneLandings.filter { it.landing != Landing.JOINED }.map { it.describe() } +
                listOfNotNull(if (!reroute.partitionsPreserved && reroute.failures.isEmpty()) "pad connectivity on touched nets changed" else null),
        )

        val fp = board.footprint(ref)
        val movedCourtyard = fp.courtyard(Vec2(pose.x, pose.y), pose.rotation)
        val courtyardHits = movedCourtyard?.let { newOverlaps(it) }.orEmpty()
        val outside = movedCourtyard?.let { leavesOutline(it) } ?: false
        val editedTracks = reroute?.let(::editedTracks) ?: board.tracks
        val model = CopperModel.of(board, editedTracks, mapOf(fp to (Vec2(pose.x, pose.y) to pose.rotation)), includeFills = false)
        val keepout = scenario.rfKeepout
        val antenna = if (keepout == null) null else AntennaKeepout.check(board, model, baseCourtyards + (ref to movedCourtyard), scenario.enclosure.lid, spec.rf!!.ref, keepout)
        val silk = Silkscreen.conflicts(board, ref, Vec2(pose.x, pose.y), pose.rotation)
        val rulesPass = courtyardHits.isEmpty() && !outside && (antenna?.clear ?: true) && silk.isEmpty()
        val antennaText = when {
            antenna == null -> "no RF module on this board"
            antenna.clear -> "antenna keep-out clear"
            else -> "antenna keep-out intruded"
        }
        val rulesCheck = CheckResult(
            CheckId.RULES,
            rulesPass,
            "${courtyardHits.size} ${if (designedOverlaps.isEmpty()) "" else "new "}courtyard overlaps, ${silk.size} silkscreen-over-pad conflicts, $antennaText",
            courtyardHits.map { "courtyard overlaps $it" } +
                listOfNotNull(if (outside) "courtyard leaves the board outline" else null) +
                antenna?.copperIntrusions.orEmpty().map { "copper in ${antenna!!.module} antenna keep-out: $it" } +
                antenna?.courtyardIntrusions.orEmpty().map { "part in antenna keep-out: $it" } +
                antenna?.lidMetalOverKeepout.orEmpty().map { "lid metal over antenna keep-out: $it" } + silk,
        )

        val paths = pathsFor(editedTracks, ref to (Vec2(pose.x, pose.y) to pose.rotation))
        val loopIssues = ArrayList<String>()
        for (spec in this.paths.protected) {
            val before = basePaths.first { it.spec == spec }.lengthMm
            val after = paths.first { it.spec == spec }.lengthMm
            if (before == null || after == null || kotlin.math.abs(before - after) > 0.01) loopIssues += "${spec.id} changed: ${fmt(before)} → ${fmt(after)} mm"
        }
        val protectedNets = this.paths.protected.map { board.netCode(it.net) }.toSet()
        if (reroute != null && reroute.touchedNets.any { it in protectedNets }) loopIssues += "candidate touches a protected net"
        val output = this.paths.output
        val allowance = this.paths.allowanceMm
        val outBefore = basePaths.first { it.spec == output }.lengthMm
        val outAfter = paths.first { it.spec == output }.lengthMm
        if (outBefore == null || outAfter == null) loopIssues += "${output.id} has no routed path"
        else if (outAfter > outBefore + allowance) {
            loopIssues += "${output.id} %.2f mm exceeds baseline %.2f + %.1f mm".us(outAfter, outBefore, allowance)
        }
        val protectedIds = this.paths.protected.map { it.id }.toSet()
        val loopCheck = CheckResult(
            CheckId.LOOP,
            loopIssues.isEmpty() && (reroute?.failures ?: designedCopper).isEmpty(),
            "%s routed %s mm (baseline %s, allowance +%.1f); %s unchanged: %s".us(
                "${output.from.substringBefore('.')}→${output.to.substringBefore('.')}",
                fmt(outAfter), fmt(outBefore), allowance, this.paths.protectedLabel, if (loopIssues.none { it.substringBefore(' ') in protectedIds }) "yes" else "no",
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
        return spec.paths.all.map { RoutedPaths.measure(board, tracks, pads, it) }
    }

    fun courtyard(ref: String): Polygon? = baseCourtyards[ref]

    private fun landingCount(r: RerouteResult, landing: Landing, label: String): String {
        val n = r.zoneLandings.count { it.landing == landing }
        return if (n == 0) "" else ", $n pads $label"
    }

    companion object {
        const val DESIGNED_COPPER = "designed copper kept, nothing rerouted"
        const val OPEN_COPPER = "designed copper is open at %d pads, nothing rerouted"

        fun signed(v: Double) = (if (v >= 0) "+" else "−") + "%.2f".us(kotlin.math.abs(v))
        fun fmt(v: Double?) = v?.let { "%.2f".us(it) } ?: "unrouted"
    }
}

fun String.us(vararg args: Any?): String = String.format(Locale.US, this, *args)
