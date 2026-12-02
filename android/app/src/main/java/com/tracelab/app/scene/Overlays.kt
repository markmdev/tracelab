package com.tracelab.app.scene

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.tracelab.engine.board.Footprint
import com.tracelab.engine.geom.KicadTransform
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2

object Overlays {
    private const val HEAT_FADE_FROM = 0.03
    private const val HEAT_OPAQUE_AT = 0.4
    private const val MIN_HEAT_ALPHA = 36
    private const val MAX_HEAT_ALPHA = 225
    private const val SILK = 0xFFF4F1E8.toInt()
    private val STOPS = listOf(
        0.0 to intArrayOf(0, 0, 4),
        0.25 to intArrayOf(87, 16, 110),
        0.5 to intArrayOf(188, 55, 84),
        0.75 to intArrayOf(249, 142, 9),
        1.0 to intArrayOf(252, 255, 164),
    )

    fun silkscreen(footprints: List<Footprint>, frame: Rect, pxPerMm: Float, placement: (Footprint) -> Pair<Vec2, Double> = { it.at to it.rotation }): Bitmap {
        val w = (frame.width * pxPerMm).toInt().coerceAtLeast(2)
        val h = (frame.height * pxPerMm).toInt().coerceAtLeast(2)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SILK
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SILK
            typeface = Look.caps
            textAlign = Paint.Align.CENTER
        }
        fun px(p: Vec2) = floatArrayOf(((p.x - frame.minX) * pxPerMm).toFloat(), ((p.y - frame.minY) * pxPerMm).toFloat())
        for (fp in footprints) {
            val (at, rot) = placement(fp)
            fun b(p: Vec2) = px(KicadTransform.toBoard(at, rot, p))
            for (g in fp.graphics) {
                if (g.layer != "F.SilkS" || g.hidden) continue
                stroke.strokeWidth = (maxOf(g.width, 0.12) * pxPerMm).toFloat()
                when (g.kind) {
                    "line", "arc" -> g.points.zipWithNext().forEach { (p, q) ->
                        val a = b(p)
                        val e = b(q)
                        c.drawLine(a[0], a[1], e[0], e[1], stroke)
                    }
                    "rect", "poly" -> {
                        val path = Path()
                        g.points.forEachIndexed { k, p -> b(p).let { if (k == 0) path.moveTo(it[0], it[1]) else path.lineTo(it[0], it[1]) } }
                        path.close()
                        c.drawPath(path, stroke)
                    }
                    "circle" -> {
                        val ctr = b(g.points[0])
                        c.drawCircle(ctr[0], ctr[1], (g.points[0].dist(g.points[1]) * pxPerMm).toFloat(), stroke)
                    }
                    "text" -> {
                        val t = g.text ?: continue
                        if (t.isBlank()) continue
                        val p = b(g.points[0])
                        text.textSize = (g.width * pxPerMm * 1.25).toFloat()
                        c.save()
                        c.rotate((-(g.angleDeg + (rot - fp.rotation))).toFloat(), p[0], p[1])
                        c.drawText(t, p[0], p[1] - (text.ascent() + text.descent()) / 2, text)
                        c.restore()
                    }
                }
            }
        }
        return bitmap
    }

    fun heat(t: Double, minC: Double, maxC: Double): Int {
        val f = ((t - minC) / (maxC - minC)).coerceIn(0.0, 1.0)
        val k = STOPS.indexOfLast { it.first <= f }.coerceAtMost(STOPS.size - 2)
        val (f0, c0) = STOPS[k]
        val (f1, c1) = STOPS[k + 1]
        val u = (f - f0) / (f1 - f0)
        fun ch(i: Int) = (c0[i] + (c1[i] - c0[i]) * u).toInt().coerceIn(0, 255)
        return Color.rgb(ch(0), ch(1), ch(2))
    }

    fun thermal(field: FloatArray, inside: BooleanArray, nx: Int, ny: Int, minC: Double, maxC: Double): Bitmap {
        val small = Bitmap.createBitmap(nx, ny, Bitmap.Config.ARGB_8888)
        try {
            for (j in 0 until ny) for (i in 0 until nx) {
                val k = j * nx + i
                small.setPixel(i, j, if (inside[k]) (heat(field[k].toDouble(), minC, maxC) and 0x00FFFFFF) or (heatAlpha(field[k].toDouble(), minC, maxC) shl 24) else Color.TRANSPARENT)
            }
            return Bitmap.createScaledBitmap(small, nx * 8, ny * 8, true)
        } finally {
            small.recycle()
        }
    }

    private fun heatAlpha(c: Double, minC: Double, maxC: Double): Int {
        val from = minC + (maxC - minC) * HEAT_FADE_FROM
        val opaque = minC + (maxC - minC) * HEAT_OPAQUE_AT
        val u = ((c - from) / (opaque - from)).coerceIn(0.0, 1.0)
        return (MIN_HEAT_ALPHA + u * (MAX_HEAT_ALPHA - MIN_HEAT_ALPHA)).toInt()
    }

    fun pill(stats: LayerStats, wPx: Int, pillPx: Int, footerPx: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(wPx, pillPx + footerPx, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        val h = pillPx.toFloat()
        val w = wPx.toFloat()
        val r = h * 0.05f
        c.drawRoundRect(RectF(0f, 0f, w, h), r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() or Look.CERAMIC_HI })
        c.drawRect(0f, h * 0.88f, w, h, Paint().apply { color = 0xFF000000.toInt() or Look.CERAMIC_SHADE })
        c.drawRect(0f, 0f, h * 0.07f, h, Paint().apply { color = 0xFF000000.toInt() or Look.COPPER_RULE })
        val name = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF000000.toInt() or Look.CERAMIC_INK
            typeface = Look.wide
            textSize = h * 0.34f
        }
        c.drawText(stats.name, h * 0.22f, h * 0.5f - (name.ascent() + name.descent()) / 2, name)
        val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF000000.toInt() or Look.CERAMIC_INK
            typeface = Look.mono
            textSize = h * 0.15f
        }
        val x = w * 0.36f
        val first = "${stats.copperUm} µm Cu" + if (stats.nets > 0) " · ${stats.nets} nets" else ""
        val second = when {
            stats.segments > 0 -> "%,.0f mm routed".format(java.util.Locale.US, stats.routedMm) + if (stats.pours > 0) " · ${stats.pours} pours" else ""
            stats.pours > 0 -> "${stats.pours} pours · no routed tracks"
            else -> "no routed copper"
        }
        c.drawText(first, x, h * 0.42f, mono)
        mono.color = 0xFF000000.toInt() or Look.CERAMIC_INK_2
        c.drawText(second, x, h * 0.66f, mono)
        val badgeW = h * 0.62f
        val box = RectF(w - badgeW - h * 0.12f, h * 0.14f, w - h * 0.12f, h * 0.76f)
        val routed = stats.segments > 0
        c.drawRoundRect(box, h * 0.04f, h * 0.04f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (routed) 0xFF131412.toInt() else 0xFF000000.toInt() or Look.CERAMIC_INK_3
            style = if (routed) Paint.Style.FILL else Paint.Style.STROKE
            strokeWidth = h * 0.015f
        })
        val count = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (routed) 0xFF000000.toInt() or Look.CERAMIC_HI else 0xFF000000.toInt() or Look.CERAMIC_INK_2
            typeface = Look.wide
            textAlign = Paint.Align.CENTER
            textSize = h * 0.24f
        }
        val n = if (routed) stats.segments else stats.vias
        while (count.measureText("$n") > badgeW * 0.86f) count.textSize *= 0.92f
        c.drawText("$n", box.centerX(), box.top + box.height() * 0.52f, count)
        count.typeface = Look.caps
        count.textSize = h * 0.1f
        c.drawText(if (routed) "SEG" else "VIAS", box.centerX(), box.top + box.height() * 0.86f, count)
        stats.dielectricBelow?.let { d ->
            val foot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF000000.toInt() or Look.MASK_INK
                typeface = Look.mono
                textSize = footerPx * 0.5f
            }
            c.drawRect(h * 0.22f, h, h * 0.22f + h * 0.012f, h + footerPx, Paint().apply { color = 0xFF000000.toInt() or Look.COPPER_RULE })
            c.drawText(d, h * 0.3f, h + footerPx * 0.62f, foot)
        }
        return bitmap
    }

    fun tag(text: String, sub: String, status: Int, wPx: Int, hPx: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        val h = hPx.toFloat()
        c.drawRoundRect(RectF(0f, 0f, wPx.toFloat(), h), h * 0.08f, h * 0.08f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() or Look.CERAMIC_HI })
        c.drawRect(h * 0.22f, h * 0.32f, h * 0.58f, h * 0.68f, Paint().apply { color = 0xFF000000.toInt() or status })
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF000000.toInt() or Look.CERAMIC_INK
            typeface = Look.wide
            textSize = h * 0.46f
        }
        val base = h * 0.5f - (p.ascent() + p.descent()) / 2
        c.drawText(text, h * 0.8f, base, p)
        val x = h * 0.8f + p.measureText(text) + h * 0.28f
        p.typeface = Look.mono
        p.textSize = h * 0.36f
        p.color = 0xFF000000.toInt() or Look.CERAMIC_INK_2
        c.drawText(sub, x, base, p)
        return bitmap
    }
}
