package com.smartledger.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteTest {
    @Test fun darkTextAndControlsKeepContrast() = checkPalette(ledgerDark, ledgerDarkScheme)
    @Test fun lightTextAndControlsKeepContrast() = checkPalette(ledgerLight, ledgerLightScheme)

    private fun checkPalette(colors: ExtendedColors, scheme: ColorScheme) = with(colors) {
        fun readable(text: Color, background: Color) {
            val a = text.luminance()
            val b = background.luminance()
            val contrast = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
            assertTrue("$text on $background has contrast $contrast", contrast >= 4.5f)
        }
        assertEquals(accent, scheme.primary)
        assertEquals(surface, scheme.surface)
        for (base in listOf(surface, background, surfaceHover)) {
            for (ink in listOf(foreground, foregroundSecondary, accent, expense, income)) readable(ink, base)
        }
        readable(scheme.onPrimary, accent)
        readable(accent, accentDim)
        readable(income, incomeDim)
        readable(expense, expenseDim)
        readable(navSelected, accentDim)
        readable(navUnselected, surface)
    }
}
