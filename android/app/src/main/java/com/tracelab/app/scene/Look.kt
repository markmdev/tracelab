package com.tracelab.app.scene

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import com.tracelab.app.R
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MaterialTextureParameter
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3

val Entity.transform: TransformComponent
    get() = components[TransformComponent::class.java]!!

object Look {
    const val MASK = 0x0E6B4C
    const val FR4 = 0xB8A66A
    const val COPPER = 0xC9794A
    const val COPPER_RULE = 0xBF6C39
    const val COPPER_LIGHT = 0xE9A16B
    const val GOLD = 0xE2B65A
    const val VIA_GOLD = 0xC8A04A
    const val NEW_COPPER = 0x3BD489
    const val HOLE = 0x07090A
    const val EPOXY = 0x1D2124
    const val SHIELD = 0x8E979E
    const val CAN = 0xA7AEB4
    const val CAN_SLEEVE = 0x1F3550
    const val UNKNOWN = 0xF0B43C
    const val ALUMINIUM = 0xA9B4BD
    const val CLASH = 0xFF5B47
    const val AT_RISK = 0xF0B43C
    const val CLEAR = 0x3BD489
    const val CERAMIC_HI = 0xFAF8F3
    const val CERAMIC_SHADE = 0xE3DED2
    const val CERAMIC_INK = 0x131412
    const val CERAMIC_INK_2 = 0x44453F
    const val CERAMIC_INK_3 = 0x74736A
    const val CLASH_ON_CERAMIC = 0xCF2E1B
    const val CLEAR_ON_CERAMIC = 0x0A7748
    const val MASK_CARD = 0x151B18
    const val MASK_INK = 0xF4F1E8

    lateinit var wide: Typeface
        private set
    lateinit var caps: Typeface
        private set
    lateinit var body: Typeface
        private set
    lateinit var mono: Typeface
        private set

    fun loadFonts(res: Resources) {
        fun archivo(weight: Int, width: Int): Typeface {
            val font = Font.Builder(res, R.font.archivo).setFontVariationSettings("'wght' $weight, 'wdth' $width").setWeight(weight).build()
            return Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).build()
        }
        wide = archivo(900, 125)
        caps = archivo(700, 68)
        body = archivo(600, 100)
        mono = Typeface.CustomFallbackBuilder(FontFamily.Builder(Font.Builder(res, R.font.dm_mono_medium).build()).build()).build()
    }

    fun color(rgb: Int, alpha: Float = 1f) = Color4(((rgb shr 16) and 0xFF) / 255f, ((rgb shr 8) and 0xFF) / 255f, (rgb and 0xFF) / 255f, alpha)

    fun pbr(rgb: Int, metallic: Float, roughness: Float, alpha: Float = 1f, emissive: Float = 0f): Material =
        PhysicallyBasedMaterial.create(if (alpha < 1f) BlendingMode.TRANSPARENT else BlendingMode.OPAQUE).apply {
            setBaseColor(color(rgb, alpha))
            setMetallic(metallic)
            setRoughness(roughness)
            if (emissive > 0f) setEmissiveColor(Color4(((rgb shr 16) and 0xFF) / 255f * emissive, ((rgb shr 8) and 0xFF) / 255f * emissive, (rgb and 0xFF) / 255f * emissive, 1f))
            setCullingMode(MaterialCullingMode.NONE)
            toGlobal()
        }

    fun unlit(rgb: Int, alpha: Float = 1f): Material =
        UnlitMaterial.create(if (alpha < 1f) BlendingMode.TRANSPARENT else BlendingMode.OPAQUE).apply {
            setBaseColor(color(rgb, alpha))
            setCullingMode(MaterialCullingMode.NONE)
            toGlobal()
        }

    fun texture(bitmap: Bitmap, lit: Boolean = false): Material {
        val texture = TextureResource.create(bitmap).apply { toGlobal() }
        return if (lit) {
            PhysicallyBasedMaterial.create(BlendingMode.TRANSPARENT).apply {
                setBaseColor(Color4(1f, 1f, 1f, 1f))
                setBaseColorTextureParameter(MaterialTextureParameter(texture))
                setRoughness(0.7f)
                setMetallic(0f)
                toGlobal()
            }
        } else {
            UnlitMaterial.create(BlendingMode.TRANSPARENT).apply {
                setBaseColor(Color4(1f, 1f, 1f, 1f))
                setBaseColorTextureParameter(MaterialTextureParameter(texture))
                setCullingMode(MaterialCullingMode.NONE)
                toGlobal()
            }
        }
    }

    fun label(text: String, rgb: Int, widthPx: Int = 640, heightPx: Int = 120, background: Int = 0xFF000000.toInt() or CERAMIC_HI): Material {
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(bitmap)
            c.drawRoundRect(RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), heightPx * 0.08f, heightPx * 0.08f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background })
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF000000.toInt() or rgb
                typeface = mono
                textAlign = Paint.Align.CENTER
                textSize = heightPx * 0.52f
            }
            while (p.measureText(text) > widthPx * 0.92f) p.textSize *= 0.92f
            c.drawText(text, widthPx / 2f, heightPx / 2f - (p.ascent() + p.descent()) / 2, p)
            return texture(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    fun prepare(tris: Triangles, map: (Float, Float) -> Vector3): MeshPrep? {
        if (tris.vertexCount == 0) return null
        val slots = HashMap<Long, Int>(tris.vertexCount)
        val positions = ArrayList<Vector3>()
        val indices = ArrayList<Int>(tris.vertexCount)
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        for (i in 0 until tris.vertexCount) {
            val x = tris.x(i)
            val y = tris.y(i)
            val key = (x.toRawBits().toLong() shl 32) or (y.toRawBits().toLong() and 0xFFFFFFFFL)
            indices += slots.getOrPut(key) {
                val v = map(x, y)
                positions += v
                minX = minOf(minX, v.x); maxX = maxOf(maxX, v.x)
                minY = minOf(minY, v.y); maxY = maxOf(maxY, v.y)
                minZ = minOf(minZ, v.z); maxZ = maxOf(maxZ, v.z)
                positions.size - 1
            }
        }
        val up = Vector3(0f, 0f, 1f)
        val box = BoundingBox(
            center = Vector3((minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2),
            halfExtent = Vector3((maxX - minX) / 2 + 0.001f, (maxY - minY) / 2 + 0.001f, (maxZ - minZ) / 2 + 0.001f),
        )
        return MeshPrep(MeshModel(positions, indices, List(positions.size) { up }), box)
    }

    fun cylinder(height: Float, radius: Float, segments: Int): MeshPrep {
        val positions = ArrayList<Vector3>(segments * 2)
        for (k in 0 until segments) {
            val t = 2 * Math.PI * k / segments
            val x = (radius * kotlin.math.cos(t)).toFloat()
            val z = (radius * kotlin.math.sin(t)).toFloat()
            positions += Vector3(x, -height / 2, z)
            positions += Vector3(x, height / 2, z)
        }
        val indices = ArrayList<Int>(segments * 6)
        for (k in 0 until segments) {
            val n = (k + 1) % segments
            indices += listOf(2 * k, 2 * n, 2 * k + 1, 2 * k + 1, 2 * n, 2 * n + 1)
        }
        val normals = positions.map { Vector3(it.x / radius, 0f, it.z / radius) }
        return MeshPrep(MeshModel(positions, indices, normals), BoundingBox(Vector3(0f, 0f, 0f), Vector3(radius, height / 2, radius)))
    }

    fun mesh(prep: MeshPrep, name: String): MeshResource = MeshResource.createWithMeshModel(prep.model, prep.box, name).apply { toGlobal() }
}

class MeshPrep(val model: MeshModel, val box: BoundingBox)
