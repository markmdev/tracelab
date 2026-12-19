package com.tracelab.engine.route

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.Connectivity
import com.tracelab.engine.board.CopperItem
import com.tracelab.engine.board.CopperModel
import com.tracelab.engine.board.DesignRules
import com.tracelab.engine.board.Footprint
import com.tracelab.engine.board.Pad
import com.tracelab.engine.board.CopperShape
import com.tracelab.engine.board.Track
import com.tracelab.engine.geom.Vec2
import com.tracelab.engine.scenario.Pose

data class NewTrack(val start: Vec2, val end: Vec2, val width: Double, val layer: String, val net: Int, val forPad: String)

data class BranchRoute(
    val padId: String,
    val netName: String,
    val layer: String,
    val width: Double,
    val anchor: Vec2,
    val anchorKind: String,
    val removed: List<Track>,
    val path: RoutedPath,
    val oldLength: Double,
) {
    val newLength get() = path.length
}

data class RerouteResult(
    val pose: Pose,
    val routes: List<BranchRoute>,
    val removedOnly: List<Track>,
    val failures: List<String>,
    val violations: List<Violation>,
    val reroutedPads: Int,
    val zoneLandings: List<ZoneLanding>,
    val connectedPads: Int,
    val danglingEnds: Int,
    val partitionsPreserved: Boolean,
    val touchedNets: Set<Int>,
    val millis: Double,
) {
    val zonePads: List<String> get() = zoneLandings.filter { it.landing == Landing.JOINED }.map { it.padId }
    val ok get() = failures.isEmpty() && violations.isEmpty() && danglingEnds == 0 && partitionsPreserved && reroutedPads >= 1 && reroutedPads + zonePads.size == connectedPads
    val removedTracks: List<Track> get() = (routes.flatMap { it.removed } + removedOnly).distinct()
    val newTracks: List<NewTrack>
        get() = routes.flatMap { r -> r.path.segments.map { (a, b) -> NewTrack(a, b, r.width, r.layer, r.removed.first().net, r.padId) } }
}

class Rerouter(private val board: Board, private val rules: DesignRules) {
    private val baseModel = CopperModel.of(board)
    private val noFillBaseline = CopperModel.of(board, includeFills = false)
    private val pourCuts = PourCuts(board, rules)

    fun branchesOf(fp: Footprint): Map<String, List<Branch>> = fp.pads.filter { it.net != 0 }.associate { pad ->
        pad.id to BranchFinder.branches(board, baseModel, pad)
    }

    private fun open(pad: Pad, branches: List<Branch>) = branches.isEmpty() && !pourCuts.reachesOwnFill(pad)

    private fun openMessage(pad: Pad) = "${pad.id} (${board.netName(pad.net)}) has neither tracks nor ${board.netName(pad.net)} fill to follow"

    fun openPads(ref: String): List<String> {
        val fp = board.footprint(ref)
        val branches = branchesOf(fp)
        return fp.pads.filter { it.net != 0 && open(it, branches.getValue(it.id)) }.map(::openMessage)
    }

    fun reroute(ref: String, pose: Pose, maxCandidatesPerAnchor: Int = 4000): RerouteResult {
        val started = System.nanoTime()
        val fp = board.footprint(ref)
        val branches = branchesOf(fp)
        val failures = ArrayList<String>()
        val touchedNets = fp.pads.filter { it.net != 0 }.map { it.net }.toSet()
        val allChains = branches.values.flatten().flatMap { it.tracks }.toSet()
        val movedPads = fp.pads.associateWith { it.copperShape(Vec2(pose.x, pose.y), pose.rotation) }
        val zoneOnly = ArrayList<Pad>()
        for (pad in fp.pads.filter { it.net != 0 }) {
            val bs = branches.getValue(pad.id)
            if (open(pad, bs)) failures += openMessage(pad) else if (bs.isEmpty()) zoneOnly += pad
            bs.filter { it.locked }.forEach { failures += "${pad.id} branch ${it.anchorKind}; locked" }
        }
        val routes = ArrayList<BranchRoute>()
        if (failures.isEmpty()) {
            val ordered = branches.values.flatten().filter { it.mode == BranchMode.ROUTE }.sortedByDescending { b -> b.vertices.last().dist(b.pad.center(Vec2(pose.x, pose.y), pose.rotation)) }
            for (b in ordered) {
                val start = b.pad.center(Vec2(pose.x, pose.y), pose.rotation).snapped()
                val routed = routeBranch(b, start, fp, movedPads, allChains, routes, maxCandidatesPerAnchor)
                if (routed == null) failures += "${b.pad.id} (${board.netName(b.net)}) could not reach any anchor on its branch to ${b.anchorKind} with clearance-aware 45° copper"
                else routes += routed
            }
        }
        val removeOnly = branches.values.flatten().filter { it.mode == BranchMode.REMOVE_ONLY }.flatMap { it.tracks }
        val clearance = if (failures.isEmpty()) finalCheck(fp, pose, routes, removeOnly) else emptyList()
        val fills = if (failures.isEmpty() && clearance.isEmpty()) fillCheck(fp, pose, routes, removeOnly, zoneOnly) else null
        val violations = clearance + fills?.violations.orEmpty()
        var dangling = 0
        var preserved = false
        if (failures.isEmpty()) {
            val removed = (routes.flatMap { it.removed } + removeOnly).toSet()
            val edited = board.tracks.filter { it !in removed } + routes.flatMap { r -> r.path.segments.map { (a, c) -> syntheticTrack(a, c, r) } }
            val model = CopperModel.of(board, edited, mapOf(fp to (Vec2(pose.x, pose.y) to pose.rotation)), includeFills = false)
            val after = Connectivity.analyze(model, touchedNets)
            val before = Connectivity.analyze(noFillBaseline, touchedNets)
            dangling = after.danglingTrackEnds.size
            preserved = touchedNets.all { after.partitions[it] == before.partitions[it] }
        }
        val rerouted = routes.map { it.padId }.distinct().size
        val connected = fp.pads.filter { it.net != 0 }.map { it.id }.distinct().size
        return RerouteResult(pose, routes, removeOnly, failures, violations, rerouted, fills?.landings.orEmpty(), connected, dangling, preserved, touchedNets, (System.nanoTime() - started) / 1e6)
    }

    private fun syntheticTrack(a: Vec2, b: Vec2, r: BranchRoute) =
        Track(a, b, r.width, r.layer, r.removed.first().net, PourCuts.NEW_TRACK, board.root)

    private fun routeBranch(
        b: Branch,
        start: Vec2,
        fp: Footprint,
        movedPads: Map<Pad, CopperShape>,
        allChains: Set<Track>,
        done: List<BranchRoute>,
        cap: Int,
    ): BranchRoute? {
        val items = ArrayList<CopperItem>()
        for (item in CopperModel.of(board, board.tracks.filter { it !in allChains || it.net != b.net }, includeFills = false).items) {
            if (item is CopperItem.PadItem && item.pad.footprint === fp) continue
            items += item
        }
        for ((pad, shape) in movedPads) {
            val layers = pad.copperLayers(board)
            if (layers.isNotEmpty()) items += CopperItem.PadItem(pad, layers, shape)
        }
        for (r in done) for ((a, c) in r.path.segments) items += CopperItem.TrackItem(syntheticTrack(a, c, r))
        val obstacles = Obstacles(board, rules, items)
        var best: BranchRoute? = null
        var bestCost = Double.MAX_VALUE
        for ((k, anchor) in b.vertices.withIndex()) {
            val kept = b.keptLengthAfter(k)
            for (path in OctilinearRouter.candidates(start, anchor.snapped()).take(cap)) {
                val cost = path.length + kept
                if (cost >= bestCost) break
                if (OctilinearRouter.selfOverlaps(path)) continue
                val bad = path.segments.firstNotNullOfOrNull { (p, q) -> obstacles.segmentViolation(p, q, b.width, b.layer, b.net, b.pad.id) }
                if (bad != null) continue
                best = BranchRoute(b.pad.id, board.netName(b.net), b.layer, b.width, anchor, if (k == b.vertices.lastIndex) b.anchorKind else "vertex ${k + 1} of branch", b.removedUpTo(k), path, b.originalLength())
                bestCost = cost
                break
            }
        }
        return best
    }

    private fun finalCheck(fp: Footprint, pose: Pose, routes: List<BranchRoute>, removeOnly: List<Track>): List<Violation> {
        val removed = (routes.flatMap { it.removed } + removeOnly).toSet()
        val items = ArrayList<CopperItem>()
        for (item in CopperModel.of(board, board.tracks.filter { it !in removed }, includeFills = false).items) {
            if (item is CopperItem.PadItem && item.pad.footprint === fp) continue
            items += item
        }
        val newItems = newCopper(fp, pose, routes)
        val obstacles = Obstacles(board, rules, items + newItems)
        val out = ArrayList<Violation>()
        for (n in newItems) {
            for (layer in n.layers) {
                val v = obstacles.copperViolation(n.shape, layer, n.net, n.label) { it === n }
                    ?: obstacles.edgeViolation(n.shape, n.label)
                    ?: obstacles.holeViolation(n.shape, n.label)
                    ?: obstacles.keepoutViolation(n.shape, layer, n.label)
                if (v != null) {
                    out += v
                    break
                }
            }
        }
        return out
    }

    private fun fillCheck(fp: Footprint, pose: Pose, routes: List<BranchRoute>, removeOnly: List<Track>, zoneOnly: List<Pad>): FillCheck {
        val removed = (routes.flatMap { it.removed } + removeOnly).toSet()
        val edited = CopperModel.of(
            board,
            board.tracks.filter { it !in removed } + routes.flatMap { r -> r.path.segments.map { (a, c) -> syntheticTrack(a, c, r) } },
            mapOf(fp to (Vec2(pose.x, pose.y) to pose.rotation)),
            includeFills = false,
        )
        val newItems = newCopper(fp, pose, routes)
        val vacated = fp.pads.mapNotNull { pad -> pad.copperLayers(board).takeIf { it.isNotEmpty() }?.let { CopperItem.PadItem(pad, it, pad.copperShape()) } } +
            removed.map { CopperItem.TrackItem(it) }
        return pourCuts.check(edited, newItems, zoneOnly, vacated)
    }

    private fun newCopper(fp: Footprint, pose: Pose, routes: List<BranchRoute>): List<CopperItem> {
        val newItems = ArrayList<CopperItem>()
        for (pad in fp.pads) {
            val layers = pad.copperLayers(board)
            if (layers.isNotEmpty()) newItems += CopperItem.PadItem(pad, layers, pad.copperShape(Vec2(pose.x, pose.y), pose.rotation))
        }
        for (r in routes) for ((a, c) in r.path.segments) newItems += CopperItem.TrackItem(syntheticTrack(a, c, r))
        return newItems
    }
}
