package com.tracelab.app.scene

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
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
    const val MASK_EDGE = 0x0A3F2E
    const val FR4 = 0xB8A66A
    const val COPPER = 0xC9794A
    const val GOLD = 0xE2B65A
    const val NEW_COPPER = 0x38E1C6
    const val HOLE = 0x07090A
    const val EPOXY = 0x1D2124
    const val SHIELD = 0xB9C0C6
    const val CAN = 0xC8CDD2
    const val CAN_SLEEVE = 0x1F3550
    const val UNKNOWN = 0xF0B43C
    const val ALUMINIUM = 0xA9B4BD
    const val CLASH = 0xFF4D4F
    const val AT_RISK = 0xF0B43C
    const val CLEAR = 0x3CCB7F
    const val INK = 0xF2F5F7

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

    fun label(text: String, rgb: Int, widthPx: Int = 640, heightPx: Int = 120, background: Int = 0xD0101418.toInt()): Material {
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(bitmap)
            c.drawRoundRect(RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), heightPx * 0.3f, heightPx * 0.3f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background })
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF000000.toInt() or rgb
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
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

    fun mesh(tris: Triangles, name: String, map: (Float, Float) -> Vector3): MeshResource? {
        if (tris.vertexCount == 0) return null
        val positions = ArrayList<Vector3>(tris.vertexCount)
        val normals = ArrayList<Vector3>(tris.vertexCount)
        val up = Vector3(0f, 0f, 1f)
        for (i in 0 until tris.vertexCount) {
            positions += map(tris.x(i), tris.y(i))
            normals += up
        }
        val model = MeshModel(positions, List(tris.vertexCount) { it }, normals)
        val box = BoundingBox(
            center = Vector3((positions.minOf { it.x } + positions.maxOf { it.x }) / 2, (positions.minOf { it.y } + positions.maxOf { it.y }) / 2, (positions.minOf { it.z } + positions.maxOf { it.z }) / 2),
            halfExtent = Vector3((positions.maxOf { it.x } - positions.minOf { it.x }) / 2 + 0.001f, (positions.maxOf { it.y } - positions.minOf { it.y }) / 2 + 0.001f, (positions.maxOf { it.z } - positions.minOf { it.z }) / 2 + 0.001f),
        )
        return MeshResource.createWithMeshModel(model, box, name).apply { toGlobal() }
    }
}
