package com.tracelab.engine.board

import com.tracelab.engine.geom.KicadTransform
import com.tracelab.engine.geom.Polygon
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2
import com.tracelab.engine.sexpr.SDocument
import com.tracelab.engine.sexpr.SList
import kotlin.math.min

enum class PadType { SMD, THRU_HOLE, NP_THRU_HOLE, CONNECT }

class Pad(
    val footprint: Footprint,
    val number: String,
    val type: PadType,
    val shape: String,
    val local: Vec2,
    val angleDeg: Double,
    val size: Vec2,
    val drill: Double?,
    val layers: List<String>,
    val net: Int,
    val roundrectRatio: Double,
    val node: SList,
) {
    val id: String get() = "${footprint.ref}.${number.ifEmpty { "EP" }}"

    fun center(at: Vec2 = footprint.at, rotation: Double = footprint.rotation): Vec2 = KicadTransform.toBoard(at, rotation, local)

    fun boardAngle(rotation: Double = footprint.rotation): Double = angleDeg + (rotation - footprint.rotation)

    fun copperLayers(board: Board): List<String> = when (type) {
        PadType.NP_THRU_HOLE -> emptyList()
        else -> layers.flatMap { l ->
            when (l) {
                "*.Cu" -> board.copperLayers
                "F&B.Cu" -> listOf(board.copperLayers.first(), board.copperLayers.last())
                else -> if (l.endsWith(".Cu")) listOf(l) else emptyList()
            }
        }.distinct()
    }

    fun copperShape(at: Vec2 = footprint.at, rotation: Double = footprint.rotation): CopperShape {
        val c = center(at, rotation)
        val angle = boardAngle(rotation)
        return when (shape) {
            "circle" -> CopperShape.Disc(c, size.x / 2)
            "oval" -> CopperShape.RoundRect(c, Vec2(size.x / 2, size.y / 2), angle, min(size.x, size.y) / 2)
            "roundrect" -> CopperShape.RoundRect(c, Vec2(size.x / 2, size.y / 2), angle, min(size.x, size.y) * roundrectRatio)
            else -> CopperShape.RoundRect(c, Vec2(size.x / 2, size.y / 2), angle, 0.0)
        }
    }
}

class FootprintGraphic(val kind: String, val layer: String, val points: List<Vec2>, val width: Double, val filled: Boolean, val text: String?, val angleDeg: Double = 0.0, val hidden: Boolean = false)

class Footprint(
    val ref: String,
    val value: String,
    val lib: String,
    val layer: String,
    val at: Vec2,
    val rotation: Double,
    val uuid: String,
    val node: SList,
    val atNode: SList,
) {
    val pads = ArrayList<Pad>()
    val graphics = ArrayList<FootprintGraphic>()
    val zones = ArrayList<Zone>()
    val isBack get() = layer == "B.Cu"
    val hasExternalModel: Boolean get() = node.lists("model").isNotEmpty()

    fun courtyard(at: Vec2 = this.at, rotation: Double = this.rotation): Polygon? {
        val crt = graphics.filter { it.layer.endsWith("CrtYd") }
        if (crt.isEmpty()) return null
        chainLines(crt)?.let { local -> return Polygon(local.map { KicadTransform.toBoard(at, rotation, it) }) }
        val pts = crt.flatMap { g ->
            if (g.kind == "circle") {
                val c = g.points[0]
                val r = c.dist(g.points[1])
                listOf(Vec2(c.x - r, c.y - r), Vec2(c.x + r, c.y + r), Vec2(c.x - r, c.y + r), Vec2(c.x + r, c.y - r))
            } else {
                g.points
            }
        }.map { KicadTransform.toBoard(at, rotation, it) }
        return convexHull(pts)
    }

    private fun chainLines(crt: List<FootprintGraphic>): List<Vec2>? {
        if (crt.any { it.kind == "circle" || it.kind == "arc" }) return null
        crt.singleOrNull { it.kind == "rect" || it.kind == "poly" }?.let { return it.points }
        if (crt.any { it.kind != "line" }) return null
        val remaining = crt.map { it.points[0] to it.points[1] }.toMutableList()
        val first = remaining.removeAt(0)
        val pts = mutableListOf(first.first, first.second)
        while (remaining.isNotEmpty()) {
            val last = pts.last()
            val i = remaining.indexOfFirst { it.first.near(last, 1e-4) || it.second.near(last, 1e-4) }
            if (i < 0) return null
            val seg = remaining.removeAt(i)
            pts += if (seg.first.near(last, 1e-4)) seg.second else seg.first
        }
        if (!pts.first().near(pts.last(), 1e-4)) return null
        return pts.dropLast(1)
    }

    fun bodyOutlineLocal(): Rect? {
        val fab = graphics.filter { it.layer.endsWith("Fab") && it.kind != "text" }.flatMap { it.points }
        return if (fab.isEmpty()) null else Rect.of(fab)
    }
}

sealed class CopperShape {
    abstract val bounds: Rect

    data class Capsule(val a: Vec2, val b: Vec2, val radius: Double) : CopperShape() {
        override val bounds get() = Rect.around(a, b, radius)
    }

    data class Disc(val c: Vec2, val radius: Double) : CopperShape() {
        override val bounds get() = Rect(c.x - radius, c.y - radius, c.x + radius, c.y + radius)
    }

    data class RoundRect(val c: Vec2, val half: Vec2, val angleDeg: Double, val radius: Double) : CopperShape() {
        override val bounds: Rect
            get() {
                val r = Math.toRadians(angleDeg)
                val ex = kotlin.math.abs(half.x * kotlin.math.cos(r)) + kotlin.math.abs(half.y * kotlin.math.sin(r))
                val ey = kotlin.math.abs(half.x * kotlin.math.sin(r)) + kotlin.math.abs(half.y * kotlin.math.cos(r))
                return Rect(c.x - ex, c.y - ey, c.x + ex, c.y + ey)
            }
    }

    data class Area(val polygon: Polygon) : CopperShape() {
        override val bounds get() = polygon.bounds
    }
}

class Track(val start: Vec2, val end: Vec2, val width: Double, val layer: String, val net: Int, val uuid: String, val node: SList) {
    val shape get() = CopperShape.Capsule(start, end, width / 2)
    val length get() = start.dist(end)
}

class Via(val at: Vec2, val size: Double, val drill: Double, val layers: List<String>, val net: Int, val uuid: String, val node: SList) {
    fun spans(board: Board): List<String> {
        val i = board.copperLayers.indexOf(layers.first())
        val j = board.copperLayers.indexOf(layers.last())
        return board.copperLayers.subList(minOf(i, j), maxOf(i, j) + 1)
    }
}

class KeepoutRules(val tracks: Boolean, val vias: Boolean, val pads: Boolean, val copperPour: Boolean, val footprints: Boolean)

class Zone(
    val net: Int,
    val netName: String,
    val layers: List<String>,
    val outline: Polygon,
    val fills: Map<String, List<Polygon>>,
    val keepout: KeepoutRules?,
    val owner: Footprint?,
    val node: SList,
) {
    fun onLayer(layer: String, board: Board) = layers.any { it == layer || (it == "*.Cu" && layer in board.copperLayers) || (it == "F&B.Cu" && (layer == board.copperLayers.first() || layer == board.copperLayers.last())) }
}

class StackLayer(val name: String, val type: String, val thicknessMm: Double)

// WHY: boards saved without a (stackup) block use KiCad 8.0.9's BuildDefaultStackupList: 35 µm copper, 10 µm per enabled
// solder mask, and the rest split evenly between dielectrics in whole nanometres.
private fun defaultStackup(copper: List<String>, layers: Set<String>, thickness: Double): List<StackLayer> {
    val masks = listOf("F.Mask" to "Top Solder Mask", "B.Mask" to "Bottom Solder Mask").filter { it.first in layers }
    val remainingNm = nm(thickness) - copper.size * nm(Board.DEFAULT_COPPER_MM) - masks.size * nm(Board.DEFAULT_MASK_MM)
    val dielectric = (remainingNm / maxOf(1, copper.size - 1)) / 1e6
    val cores = copper.flatMapIndexed { i, name ->
        listOfNotNull(StackLayer(name, "copper", Board.DEFAULT_COPPER_MM), if (i < copper.size - 1) StackLayer("dielectric ${i + 1}", "core", dielectric) else null)
    }
    fun mask(name: String) = masks.filter { it.first == name }.map { StackLayer(it.first, it.second, Board.DEFAULT_MASK_MM) }
    return mask("F.Mask") + cores + mask("B.Mask")
}

private fun nm(mm: Double) = Math.round(mm * 1e6)

class Board(val doc: SDocument) {
    val root: SList = doc.root
    val version: String = root.value("version") ?: error("missing version")
    val generatorVersion: String? = root.value("generator_version")
    val thickness: Double = root.list("general")?.doubleValue("thickness") ?: 1.6
    val copperLayers: List<String>
    val nets: Map<Int, String>
    val footprints = ArrayList<Footprint>()
    val tracks = ArrayList<Track>()
    val arcs = ArrayList<SList>()
    val vias = ArrayList<Via>()
    val zones = ArrayList<Zone>()
    val edgeSegments = ArrayList<Pair<Vec2, Vec2>>()
    val stackup = ArrayList<StackLayer>()

    init {
        val layerNames = root.list("layers")!!.children.filterIsInstance<SList>().mapNotNull { it.string(1) }
        copperLayers = layerNames.filter { it.endsWith(".Cu") }
        nets = root.lists("net").associate { it.string(1)!!.toInt() to it.string(2)!! }
        root.list("setup")?.list("stackup")?.lists("layer")?.forEach { l ->
            stackup += StackLayer(l.string(1)!!, l.value("type") ?: "", l.doubleValue("thickness") ?: 0.0)
        }
        if (stackup.isEmpty()) stackup += defaultStackup(copperLayers, layerNames.toSet(), thickness)
        for (child in root.children) {
            if (child !is SList) continue
            when (child.head) {
                "footprint" -> footprints += parseFootprint(child)
                "segment" -> tracks += Track(xy(child.list("start")!!), xy(child.list("end")!!), child.doubleValue("width")!!, child.value("layer")!!, child.list("net")!!.string(1)!!.toInt(), child.value("uuid") ?: "", child)
                "arc" -> arcs += child
                "via" -> vias += Via(xy(child.list("at")!!), child.doubleValue("size")!!, child.doubleValue("drill")!!, child.list("layers")!!.atoms(), child.list("net")!!.string(1)!!.toInt(), child.value("uuid") ?: "", child)
                "zone" -> zones += parseZone(child, null)
                "gr_rect" -> if (child.value("layer") == "Edge.Cuts") {
                    val a = xy(child.list("start")!!)
                    val b = xy(child.list("end")!!)
                    val c = listOf(a, Vec2(b.x, a.y), b, Vec2(a.x, b.y))
                    for (k in 0 until 4) edgeSegments += c[k] to c[(k + 1) % 4]
                }
                "gr_line" -> if (child.value("layer") == "Edge.Cuts") edgeSegments += xy(child.list("start")!!) to xy(child.list("end")!!)
                "gr_arc" -> if (child.value("layer") == "Edge.Cuts") {
                    val pts = listOf(xy(child.list("start")!!), xy(child.list("mid")!!), xy(child.list("end")!!))
                    edgeSegments += pts[0] to pts[1]
                    edgeSegments += pts[1] to pts[2]
                }
            }
        }
        footprints.forEach { fp -> zones += fp.zones }
    }

    val outlineBounds: Rect get() = Rect.of(edgeSegments.flatMap { listOf(it.first, it.second) })

    val outline: Polygon get() = chainOutline()

    fun footprint(ref: String): Footprint = footprints.first { it.ref == ref }

    fun netName(net: Int) = nets[net] ?: ""

    fun netCode(name: String) = nets.entries.first { it.value == name }.key

    fun counts() = BoardCounts(
        footprints = footprints.size,
        segments = tracks.size,
        vias = vias.size,
        copperLayers = copperLayers.size,
        arcs = arcs.size,
        zones = root.lists("zone").size,
        nets = nets.size,
    )

    private fun chainOutline(): Polygon {
        val remaining = edgeSegments.toMutableList()
        val first = remaining.removeAt(0)
        val pts = mutableListOf(first.first, first.second)
        while (remaining.isNotEmpty()) {
            val last = pts.last()
            val i = remaining.indexOfFirst { it.first.near(last, 1e-4) || it.second.near(last, 1e-4) }
            if (i < 0) break
            val s = remaining.removeAt(i)
            pts += if (s.first.near(last, 1e-4)) s.second else s.first
        }
        if (pts.size > 2 && pts.first().near(pts.last(), 1e-4)) pts.removeAt(pts.size - 1)
        return Polygon(pts)
    }

    private fun parseFootprint(n: SList): Footprint {
        val atNode = n.list("at")!!
        val props = n.lists("property").associate { it.string(1)!! to (it.string(2) ?: "") }
        val fp = Footprint(
            ref = props["Reference"] ?: n.lists("fp_text").firstOrNull { it.string(1) == "reference" }?.string(2) ?: "?",
            value = props["Value"] ?: "",
            lib = n.string(1) ?: "",
            layer = n.value("layer") ?: "F.Cu",
            at = xy(atNode),
            rotation = atNode.double(3) ?: 0.0,
            uuid = n.value("uuid") ?: "",
            node = n,
            atNode = atNode,
        )
        for (c in n.children) {
            if (c !is SList) continue
            when (c.head) {
                "pad" -> {
                    val at = c.list("at")!!
                    val size = c.list("size")!!
                    val drill = c.list("drill")
                    fp.pads += Pad(
                        footprint = fp,
                        number = c.string(1) ?: "",
                        type = when (c.string(2)) {
                            "thru_hole" -> PadType.THRU_HOLE
                            "np_thru_hole" -> PadType.NP_THRU_HOLE
                            "connect" -> PadType.CONNECT
                            else -> PadType.SMD
                        },
                        shape = c.string(3) ?: "rect",
                        local = xy(at),
                        angleDeg = at.double(3) ?: 0.0,
                        size = Vec2(size.double(1)!!, size.double(2)!!),
                        drill = drill?.children?.drop(1)?.firstNotNullOfOrNull { (it as? com.tracelab.engine.sexpr.SAtom)?.text?.toDoubleOrNull() },
                        layers = c.list("layers")?.atoms() ?: emptyList(),
                        net = c.list("net")?.string(1)?.toInt() ?: 0,
                        roundrectRatio = c.doubleValue("roundrect_rratio") ?: 0.25,
                        node = c,
                    )
                }
                "fp_line" -> fp.graphics += FootprintGraphic("line", c.value("layer") ?: "", listOf(xy(c.list("start")!!), xy(c.list("end")!!)), strokeWidth(c), false, null)
                "fp_rect" -> {
                    val a = xy(c.list("start")!!)
                    val b = xy(c.list("end")!!)
                    fp.graphics += FootprintGraphic("rect", c.value("layer") ?: "", listOf(a, Vec2(b.x, a.y), b, Vec2(a.x, b.y)), strokeWidth(c), c.value("fill") == "solid", null)
                }
                "fp_circle" -> fp.graphics += FootprintGraphic("circle", c.value("layer") ?: "", listOf(xy(c.list("center")!!), xy(c.list("end")!!)), strokeWidth(c), c.value("fill") == "solid", null)
                "fp_arc" -> fp.graphics += FootprintGraphic("arc", c.value("layer") ?: "", listOf(xy(c.list("start")!!), xy(c.list("mid")!!), xy(c.list("end")!!)), strokeWidth(c), false, null)
                "fp_poly" -> fp.graphics += FootprintGraphic("poly", c.value("layer") ?: "", c.list("pts")!!.lists("xy").map(::xy), strokeWidth(c), c.value("fill") == "solid", null)
                "fp_text" -> fp.graphics += textGraphic(c, c.string(2))
                "zone" -> fp.zones += parseZone(c, fp)
            }
        }
        n.lists("property").filter { it.list("at") != null }.forEach { p -> fp.graphics += textGraphic(p, p.string(2)) }
        return fp
    }

    private fun textGraphic(n: SList, text: String?): FootprintGraphic {
        val at = n.list("at")!!
        val size = n.list("effects")?.list("font")?.list("size")?.double(1) ?: 1.0
        val hidden = n.list("hide") != null || n.list("effects")?.atoms()?.contains("hide") == true || n.list("effects")?.list("hide") != null
        return FootprintGraphic("text", n.value("layer") ?: "", listOf(xy(at)), size, false, text, at.double(3) ?: 0.0, hidden)
    }

    private fun parseZone(n: SList, owner: Footprint?): Zone {
        val layers = n.list("layers")?.atoms() ?: listOfNotNull(n.value("layer"))
        val outline = Polygon(n.list("polygon")!!.list("pts")!!.lists("xy").map(::xy))
        val fills = n.lists("filled_polygon").groupBy({ it.value("layer") ?: layers.first() }, { Polygon(it.list("pts")!!.lists("xy").map(::xy)) })
        val keep = n.list("keepout")?.let { k ->
            fun na(name: String) = k.value(name) == "not_allowed"
            KeepoutRules(na("tracks"), na("vias"), na("pads"), na("copperpour"), na("footprints"))
        }
        return Zone(n.list("net")?.string(1)?.toInt() ?: 0, n.value("net_name") ?: "", layers, outline, fills, keep, owner, n)
    }

    private fun strokeWidth(n: SList) = n.list("stroke")?.doubleValue("width") ?: n.doubleValue("width") ?: 0.0

    companion object {
        const val DEFAULT_COPPER_MM = 0.035
        const val DEFAULT_MASK_MM = 0.01
        fun parse(text: String) = Board(SDocument.parse(text))

        fun xy(n: SList) = Vec2(n.double(1)!!, n.double(2)!!)
    }
}

data class BoardCounts(val footprints: Int, val segments: Int, val vias: Int, val copperLayers: Int, val arcs: Int, val zones: Int, val nets: Int)

fun convexHull(points: List<Vec2>): Polygon {
    val pts = points.distinct().sortedWith(compareBy<Vec2> { it.x }.thenBy { it.y })
    if (pts.size < 3) return Polygon(pts)
    val lower = ArrayList<Vec2>()
    for (p in pts) {
        while (lower.size >= 2 && (lower[lower.size - 1] - lower[lower.size - 2]).cross(p - lower[lower.size - 2]) <= 0) lower.removeAt(lower.size - 1)
        lower += p
    }
    val upper = ArrayList<Vec2>()
    for (p in pts.asReversed()) {
        while (upper.size >= 2 && (upper[upper.size - 1] - upper[upper.size - 2]).cross(p - upper[upper.size - 2]) <= 0) upper.removeAt(upper.size - 1)
        upper += p
    }
    return Polygon(lower.dropLast(1) + upper.dropLast(1))
}
