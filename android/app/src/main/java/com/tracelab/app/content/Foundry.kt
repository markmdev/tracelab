package com.tracelab.app.content

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.tracelab.app.R

object Foundry {
    val MASK_TOP = Color(0xFF1D2420)
    val MASK = Color(0xFF151B18)
    val MASK_BOTTOM = Color(0xFF0F1411)
    val MASK_INK = Color(0xFFF4F1E8)
    val MASK_INK_2 = Color(0xFFC9C6BA)
    val MASK_INK_3 = Color(0xFF96948A)
    val CERAMIC_HI = Color(0xFFFAF8F3)
    val CERAMIC = Color(0xFFF1EEE6)
    val CERAMIC_SHADE = Color(0xFFE3DED2)
    val CERAMIC_INK = Color(0xFF131412)
    val CERAMIC_INK_2 = Color(0xFF44453F)
    val CERAMIC_INK_3 = Color(0xFF74736A)
    val COPPER_LIGHT = Color(0xFFE9A16B)
    val COPPER = Color(0xFFBF6C39)
    val COPPER_DARK = Color(0xFF874520)
    val GOLD = Color(0xFFC8A04A)
    val CLASH = Color(0xFFFF5B47)
    val CLASH_ON_CERAMIC = Color(0xFFCF2E1B)
    val CLEAR = Color(0xFF3BD489)
    val CLEAR_ON_CERAMIC = Color(0xFF0A7748)
    val AMBER = Color(0xFF9A5B00)
    val STEEL = Color(0xFFB9B6AC)

    @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
    private fun archivo(weight: Int, width: Float) = Font(
        R.font.archivo,
        FontWeight(weight),
        variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)),
    )

    val WIDE = FontFamily(archivo(900, 125f))
    val HEAD = FontFamily(archivo(800, 112f))
    val BODY = FontFamily(archivo(500, 100f), archivo(600, 100f))
    val CAPS = FontFamily(archivo(700, 68f))
    val MONO = FontFamily(Font(R.font.dm_mono, FontWeight.Normal), Font(R.font.dm_mono_medium, FontWeight.Medium))
}
