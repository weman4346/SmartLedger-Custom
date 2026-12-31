package com.smartledger.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.material3.Text
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal object CosmicPalette {
    val SpaceMid = Color(0xFF0E1A3E)
    val SpaceAbyss = Color(0xFF060B1E)
    val SunCore = Color(0xFFFFF8DC)
    val SunGold = Color(0xFFFFD56B)
    val SunAmber = Color(0xFFFF9B2E)
    val SunTextPrimary = Color(0xFFFFFDF7)
    val SunTextSecondary = Color(0xFFFFEEC4)
    val EtchedAmberPrimary = Color(0xFF3A1A03)
    val EtchedAmberSecondary = Color(0xD64D2508)
    val EtchedSolarGlow = Shadow(Color(0x88FFE6A0), Offset.Zero, blurRadius = 10f)

    val Mars = Color(0xFFFF6648)
    val MarsCore = Color(0xFFFFC2B0)
    val Emerald = Color(0xFF28D5AA)
    val EmeraldCore = Color(0xFFACFFE2)
    val Ice = Color(0xFF408EFF)
    val IceCore = Color(0xFFC1E8FF)
    val Amethyst = Color(0xFFAA72FA)
    val AmethystCore = Color(0xFFE2CFFF)
    val Ring = Color(0xFFFFB33E)
    val GlassCardElevated = Color(0xF1162140)
    val TextPrimary = Color(0xDEF0F4FF)
    val TextSecondary = Color(0xB8B8C7E6)
    val TextMuted = Color(0x8594A5CC)
    val ExpenseCoral = Color(0xFFE89690)
    val IncomeEmerald = Color(0xFF84D8B0)
    val WarningAmber = Color(0xFFF3C86A)

    val TextShadow = Shadow(Color(0x6B030612), Offset(0f, 1.5f), blurRadius = 14f)
    val ControlShadow = Shadow(Color(0x66030612), Offset(0f, 1.5f), blurRadius = 12f)
    val TabularStyle = TextStyle(fontFeatureSettings = "tnum", shadow = TextShadow)
}

internal fun cny(value: Double, signed: Boolean = false): String {
    val sign = when {
        value <= -0.005 -> "-"
        signed && value >= 0.005 -> "+"
        else -> ""
    }
    return sign + "¥" + String.format(Locale.US, "%,.2f", abs(value))
}

/** Measure the whole line once. Even large font scales and long balances keep their cents. */
@Composable
internal fun FittedLine(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    Layout(
        modifier = modifier,
        content = { Text(text, style = style, maxLines = 1, softWrap = false) }
    ) { measurables, constraints ->
        val line = measurables.single().measure(Constraints())
        val scale = minOf(
            1f,
            constraints.maxWidth.toFloat() / line.width.coerceAtLeast(1),
            constraints.maxHeight.toFloat() / line.height.coerceAtLeast(1)
        )
        val width = (line.width * scale).roundToInt().coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = (line.height * scale).roundToInt().coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            line.placeWithLayer((width - line.width) / 2, (height - line.height) / 2) {
                scaleX = scale
                scaleY = scale
            }
        }
    }
}
