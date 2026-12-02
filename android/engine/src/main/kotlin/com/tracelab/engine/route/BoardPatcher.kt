package com.tracelab.engine.route

import com.tracelab.engine.board.Board
import com.tracelab.engine.board.Footprint
import com.tracelab.engine.scenario.Pose
import com.tracelab.engine.sexpr.SList
import com.tracelab.engine.sexpr.TextPatch
import java.util.Locale
import java.util.UUID

data class PatchSummary(val movedFootprint: String, val from: Pose, val to: Pose, val removedSegments: Int, val addedSegments: Int, val removedUuids: List<String>, val addedUuids: List<String>)

class PatchedBoard(val text: String, val summary: PatchSummary)

object BoardPatcher {
    fun fmt(v: Double): String {
        val s = String.format(Locale.US, "%.6f", v).trimEnd('0').trimEnd('.')
        return if (s == "-0") "0" else s
    }

    fun removeFootprint(board: Board, ref: String): String {
        val patch = TextPatch(board.doc)
        patch.removeLine(board.footprint(ref).node, "remove $ref")
        return patch.apply()
    }

    fun apply(board: Board, result: RerouteResult, ref: String): PatchedBoard = patch(board, result, ref, result.newTracks)

    fun dropRoute(board: Board, result: RerouteResult, ref: String, padId: String): PatchedBoard {
        require(result.routes.any { it.padId == padId }) { "no rerouted copper for $padId" }
        return patch(board, result, ref, result.newTracks.filter { it.forPad != padId })
    }

    private fun patch(board: Board, result: RerouteResult, ref: String, tracks: List<NewTrack>): PatchedBoard {
        require(result.ok) { "refusing to export a candidate that failed rerouting" }
        val patch = TextPatch(board.doc)
        val fp = board.footprint(ref)
        moveFootprint(patch, fp, result.pose)
        val removed = result.removedTracks
        removed.forEach { patch.removeLine(it.node, "remove owned stub ${it.uuid}") }
        val lastSegment = board.tracks.last { it !in removed }
        val added = ArrayList<String>()
        val text = StringBuilder()
        for (t in tracks) {
            val uuid = UUID.nameUUIDFromBytes("tracelab:${t.layer}:${t.net}:${fmt(t.start.x)},${fmt(t.start.y)}:${fmt(t.end.x)},${fmt(t.end.y)}".toByteArray()).toString()
            added += uuid
            text.append("\t(segment\n")
                .append("\t\t(start ${fmt(t.start.x)} ${fmt(t.start.y)})\n")
                .append("\t\t(end ${fmt(t.end.x)} ${fmt(t.end.y)})\n")
                .append("\t\t(width ${fmt(t.width)})\n")
                .append("\t\t(layer \"${t.layer}\")\n")
                .append("\t\t(net ${t.net})\n")
                .append("\t\t(uuid \"$uuid\")\n")
                .append("\t)\n")
        }
        patch.insertAfterLine(lastSegment.node, text.toString(), "add rerouted copper")
        return PatchedBoard(
            patch.apply(),
            PatchSummary(ref, Pose(fp.at.x, fp.at.y, fp.rotation), result.pose, removed.size, tracks.size, removed.map { it.uuid }, added),
        )
    }

    private fun moveFootprint(patch: TextPatch, fp: Footprint, pose: Pose) {
        val rot = if (pose.rotation == 0.0) "" else " ${fmt(pose.rotation)}"
        patch.replace(fp.atNode, "(at ${fmt(pose.x)} ${fmt(pose.y)}$rot)", "move ${fp.ref}")
        val delta = pose.rotation - fp.rotation
        if (delta == 0.0) return
        for (pad in fp.pads) rotateAt(patch, pad.node.list("at")!!, delta, "rotate pad ${pad.id}")
        for (p in fp.node.lists("property") + fp.node.lists("fp_text")) p.list("at")?.let { rotateAt(patch, it, delta, "rotate text") }
    }

    private fun rotateAt(patch: TextPatch, at: SList, delta: Double, reason: String) {
        val angle = normalize((at.double(3) ?: 0.0) + delta)
        val a = if (angle == 0.0) "" else " ${fmt(angle)}"
        patch.replace(at, "(at ${at.string(1)} ${at.string(2)}$a)", reason)
    }

    private fun normalize(a: Double): Double {
        var x = a % 360.0
        if (x > 180.0) x -= 360.0
        if (x <= -180.0) x += 360.0
        return x
    }
}
