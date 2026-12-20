package com.doorking.gate.core.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

class ThemeContrastTest {

    @Test
    fun lightSchemeMatchesSection31TokenContract() {
        val scheme = BrandLightScheme
        val semantic = LightSemanticColors

        assertHex("#FFFFFF", scheme.surfaceContainerLowest, "light.surfaceContainerLowest")
        assertHex("#F7F9FC", scheme.surfaceBright, "light.surfaceBright")
        assertHex("#F7F9FC", scheme.surface, "light.surface")
        assertHex("#F7F9FC", scheme.background, "light.background")
        assertHex("#F1F4F9", scheme.surfaceContainerLow, "light.surfaceContainerLow")
        assertHex("#EBEEF3", scheme.surfaceContainer, "light.surfaceContainer")
        assertHex("#E6E8EE", scheme.surfaceContainerHigh, "light.surfaceContainerHigh")
        assertHex("#E0E2E8", scheme.surfaceContainerHighest, "light.surfaceContainerHighest")
        assertHex("#D7DAE0", scheme.surfaceDim, "light.surfaceDim")
        assertHex("#DEE3EB", scheme.surfaceVariant, "light.surfaceVariant")

        assertHex("#181C20", scheme.onSurface, "light.onSurface")
        assertHex("#181C20", scheme.onBackground, "light.onBackground")
        assertHex("#42474E", scheme.onSurfaceVariant, "light.onSurfaceVariant")
        assertHex("#72777F", scheme.outline, "light.outline")
        assertHex("#C2C7CF", scheme.outlineVariant, "light.outlineVariant")

        assertHex("#2D3135", scheme.inverseSurface, "light.inverseSurface")
        assertHex("#EFF1F6", scheme.inverseOnSurface, "light.inverseOnSurface")
        assertHex("#96CCFF", scheme.inversePrimary, "light.inversePrimary")

        assertHex("#00639B", scheme.primary, "light.primary")
        assertHex("#FFFFFF", scheme.onPrimary, "light.onPrimary")
        assertHex("#CEE5FF", scheme.primaryContainer, "light.primaryContainer")
        assertHex("#001D33", scheme.onPrimaryContainer, "light.onPrimaryContainer")

        assertHex("#51606F", scheme.secondary, "light.secondary")
        assertHex("#FFFFFF", scheme.onSecondary, "light.onSecondary")
        assertHex("#D5E4F7", scheme.secondaryContainer, "light.secondaryContainer")
        assertHex("#0E1D2A", scheme.onSecondaryContainer, "light.onSecondaryContainer")

        assertHex("#67587A", scheme.tertiary, "light.tertiary")
        assertHex("#FFFFFF", scheme.onTertiary, "light.onTertiary")
        assertHex("#EDDCFF", scheme.tertiaryContainer, "light.tertiaryContainer")
        assertHex("#221533", scheme.onTertiaryContainer, "light.onTertiaryContainer")

        assertHex("#146E3A", semantic.success, "light.success")
        assertHex("#FFFFFF", semantic.onSuccess, "light.onSuccess")
        assertHex("#C8F5D6", semantic.successContainer, "light.successContainer")
        assertHex("#052E15", semantic.onSuccessContainer, "light.onSuccessContainer")

        assertHex("#8C4F00", semantic.warning, "light.warning")
        assertHex("#FFFFFF", semantic.onWarning, "light.onWarning")
        assertHex("#FFE0B5", semantic.warningContainer, "light.warningContainer")
        assertHex("#341A00", semantic.onWarningContainer, "light.onWarningContainer")

        assertHex("#BA1A1A", scheme.error, "light.error")
        assertHex("#FFFFFF", scheme.onError, "light.onError")
        assertHex("#FFDAD6", scheme.errorContainer, "light.errorContainer")
        assertHex("#410002", scheme.onErrorContainer, "light.onErrorContainer")
    }

    @Test
    fun darkSchemeMatchesSection31TokenContract() {
        val scheme = BrandDarkScheme
        val semantic = DarkSemanticColors

        assertHex("#0B0E12", scheme.surfaceContainerLowest, "dark.surfaceContainerLowest")
        assertHex("#101418", scheme.surfaceDim, "dark.surfaceDim")
        assertHex("#101418", scheme.surface, "dark.surface")
        assertHex("#101418", scheme.background, "dark.background")
        assertHex("#181C20", scheme.surfaceContainerLow, "dark.surfaceContainerLow")
        assertHex("#1C2024", scheme.surfaceContainer, "dark.surfaceContainer")
        assertHex("#262A2F", scheme.surfaceContainerHigh, "dark.surfaceContainerHigh")
        assertHex("#31353A", scheme.surfaceContainerHighest, "dark.surfaceContainerHighest")
        assertHex("#363A3F", scheme.surfaceBright, "dark.surfaceBright")
        assertHex("#42474E", scheme.surfaceVariant, "dark.surfaceVariant")

        assertHex("#E0E2E8", scheme.onSurface, "dark.onSurface")
        assertHex("#E0E2E8", scheme.onBackground, "dark.onBackground")
        assertHex("#C2C7CF", scheme.onSurfaceVariant, "dark.onSurfaceVariant")
        assertHex("#9398A0", scheme.outline, "dark.outline")
        assertHex("#42474E", scheme.outlineVariant, "dark.outlineVariant")

        assertHex("#E0E2E8", scheme.inverseSurface, "dark.inverseSurface")
        assertHex("#2D3135", scheme.inverseOnSurface, "dark.inverseOnSurface")
        assertHex("#00639B", scheme.inversePrimary, "dark.inversePrimary")

        assertHex("#96CCFF", scheme.primary, "dark.primary")
        assertHex("#003353", scheme.onPrimary, "dark.onPrimary")
        assertHex("#004A76", scheme.primaryContainer, "dark.primaryContainer")
        assertHex("#CEE5FF", scheme.onPrimaryContainer, "dark.onPrimaryContainer")

        assertHex("#B9C8DA", scheme.secondary, "dark.secondary")
        assertHex("#233240", scheme.onSecondary, "dark.onSecondary")
        assertHex("#3A4857", scheme.secondaryContainer, "dark.secondaryContainer")
        assertHex("#D5E4F7", scheme.onSecondaryContainer, "dark.onSecondaryContainer")

        assertHex("#D2BFE7", scheme.tertiary, "dark.tertiary")
        assertHex("#382A4A", scheme.onTertiary, "dark.onTertiary")
        assertHex("#4F4061", scheme.tertiaryContainer, "dark.tertiaryContainer")
        assertHex("#EDDCFF", scheme.onTertiaryContainer, "dark.onTertiaryContainer")

        assertHex("#7CE2A0", semantic.success, "dark.success")
        assertHex("#00391B", semantic.onSuccess, "dark.onSuccess")
        assertHex("#0E532B", semantic.successContainer, "dark.successContainer")
        assertHex("#C8F5D6", semantic.onSuccessContainer, "dark.onSuccessContainer")

        assertHex("#FFB963", semantic.warning, "dark.warning")
        assertHex("#4F2B00", semantic.onWarning, "dark.onWarning")
        assertHex("#703F00", semantic.warningContainer, "dark.warningContainer")
        assertHex("#FFE0B5", semantic.onWarningContainer, "dark.onWarningContainer")

        assertHex("#FFB4AB", scheme.error, "dark.error")
        assertHex("#690005", scheme.onError, "dark.onError")
        assertHex("#93000A", scheme.errorContainer, "dark.errorContainer")
        assertHex("#FFDAD6", scheme.onErrorContainer, "dark.onErrorContainer")
    }

    @Test
    fun surfaceLaddersAreStrictlyMonotonicInCieLStar() {
        val lightCore = coreSurfaces(BrandLightScheme)
        for (i in 0 until lightCore.lastIndex) {
            val (nameA, colorA) = lightCore[i]
            val (nameB, colorB) = lightCore[i + 1]
            val lA = cieLStar(colorA)
            val lB = cieLStar(colorB)
            assertTrue(
                "Light core ladder must strictly decrease: $nameA (L*=${fmt(lA)}) > $nameB (L*=${fmt(lB)})",
                lA > lB,
            )
        }
        val lightDimL = cieLStar(BrandLightScheme.surfaceDim)
        val lightSurfaceL = cieLStar(BrandLightScheme.surface)
        val lightBrightL = cieLStar(BrandLightScheme.surfaceBright)
        assertTrue(
            "Light boundary: surfaceDim (L*=${fmt(lightDimL)}) < surface (L*=${fmt(lightSurfaceL)})",
            lightDimL < lightSurfaceL,
        )
        assertTrue(
            "Light boundary: surface (L*=${fmt(lightSurfaceL)}) <= surfaceBright (L*=${fmt(lightBrightL)})",
            lightSurfaceL <= lightBrightL,
        )

        val darkCore = coreSurfaces(BrandDarkScheme)
        for (i in 0 until darkCore.lastIndex) {
            val (nameA, colorA) = darkCore[i]
            val (nameB, colorB) = darkCore[i + 1]
            val lA = cieLStar(colorA)
            val lB = cieLStar(colorB)
            assertTrue(
                "Dark core ladder must strictly increase: $nameA (L*=${fmt(lA)}) < $nameB (L*=${fmt(lB)})",
                lA < lB,
            )
        }
        val darkDimL = cieLStar(BrandDarkScheme.surfaceDim)
        val darkSurfaceL = cieLStar(BrandDarkScheme.surface)
        val darkBrightL = cieLStar(BrandDarkScheme.surfaceBright)
        assertTrue(
            "Dark boundary: surfaceDim (L*=${fmt(darkDimL)}) <= surface (L*=${fmt(darkSurfaceL)})",
            darkDimL <= darkSurfaceL,
        )
        assertTrue(
            "Dark boundary: surface (L*=${fmt(darkSurfaceL)}) <= surfaceBright (L*=${fmt(darkBrightL)})",
            darkSurfaceL <= darkBrightL,
        )
    }

    @Test
    fun lightSchemeMeetsWcag21AaContrastAcrossAllSurfacesAndPairs() {
        assertSchemeWcagContrast("light", BrandLightScheme, LightSemanticColors)
    }

    @Test
    fun darkSchemeMeetsWcag21AaContrastAcrossAllSurfacesAndPairs() {
        assertSchemeWcagContrast("dark", BrandDarkScheme, DarkSemanticColors)
    }

    @Test
    fun semanticRolesMeetWcag21AaAcrossMonetDynamicNeutralSurfaceBounds() {
        // Standard M3 Monet dynamic neutral light surface tones: Tone 87 (surfaceDim) through Tone 100 (surfaceContainerLowest)
        val lightNeutralTones = listOf(87, 90, 92, 94, 96, 98, 100)
        val lightSemanticForegrounds = listOf(
            "SuccessLight" to SuccessLight,
            "WarningLight" to WarningLight,
        )
        for (tone in lightNeutralTones) {
            val surface = neutralColorForTone(tone)
            for ((name, fg) in lightSemanticForegrounds) {
                val ratio = contrastRatio(fg, surface)
                assertTrue(
                    "$name (${toHex(fg)}) on Monet neutral light Tone $tone (${toHex(surface)}): " +
                        "contrast ${fmt(ratio)}:1 < 4.5:1",
                    ratio >= 4.5,
                )
            }
        }

        // Standard M3 Monet dynamic neutral dark surface tones: Tone 4 (surfaceContainerLowest) through Tone 24 (surfaceBright)
        val darkNeutralTones = listOf(4, 6, 10, 12, 17, 22, 24)
        val darkSemanticForegrounds = listOf(
            "SuccessDark" to SuccessDark,
            "WarningDark" to WarningDark,
        )
        for (tone in darkNeutralTones) {
            val surface = neutralColorForTone(tone)
            for ((name, fg) in darkSemanticForegrounds) {
                val ratio = contrastRatio(fg, surface)
                assertTrue(
                    "$name (${toHex(fg)}) on Monet neutral dark Tone $tone (${toHex(surface)}): " +
                        "contrast ${fmt(ratio)}:1 < 4.5:1",
                    ratio >= 4.5,
                )
            }
        }
        // Also verify explicit #3B3B3B upper dark bound from plan tolerance
        val darkUpperBound = Color(0xFF3B3B3B)
        for ((name, fg) in darkSemanticForegrounds) {
            val ratio = contrastRatio(fg, darkUpperBound)
            assertTrue(
                "$name (${toHex(fg)}) on dark upper bound #3B3B3B: contrast ${fmt(ratio)}:1 < 4.5:1",
                ratio >= 4.5,
            )
        }
    }

    private fun assertSchemeWcagContrast(
        label: String,
        scheme: ColorScheme,
        semantic: DoorkingSemanticColors,
    ) {
        val core = coreSurfaces(scheme)
        val allSurfaces = core + listOf(
            "surfaceDim" to scheme.surfaceDim,
            "surfaceBright" to scheme.surfaceBright,
        )
        val foregrounds = listOf(
            "onSurface" to scheme.onSurface,
            "onSurfaceVariant" to scheme.onSurfaceVariant,
            "primary" to scheme.primary,
            "secondary" to scheme.secondary,
            "tertiary" to scheme.tertiary,
            "success" to semantic.success,
            "warning" to semantic.warning,
            "error" to scheme.error,
        )

        for ((fgName, fgColor) in foregrounds) {
            for ((surfName, surfColor) in allSurfaces) {
                val ratio = contrastRatio(fgColor, surfColor)
                assertTrue(
                    "$label $fgName (${toHex(fgColor)}) on $surfName (${toHex(surfColor)}): " +
                        "contrast ${fmt(ratio)}:1 < 4.5:1",
                    ratio >= 4.5,
                )
            }
        }

        for ((surfName, surfColor) in core) {
            val ratio = contrastRatio(scheme.outline, surfColor)
            assertTrue(
                "$label outline (${toHex(scheme.outline)}) on $surfName (${toHex(surfColor)}): " +
                    "contrast ${fmt(ratio)}:1 < 3.0:1",
                ratio >= 3.0,
            )
        }

        val pairs = listOf(
            Triple("onPrimary/primary", scheme.onPrimary, scheme.primary),
            Triple("onPrimaryContainer/primaryContainer", scheme.onPrimaryContainer, scheme.primaryContainer),
            Triple("onSecondary/secondary", scheme.onSecondary, scheme.secondary),
            Triple("onSecondaryContainer/secondaryContainer", scheme.onSecondaryContainer, scheme.secondaryContainer),
            Triple("onTertiary/tertiary", scheme.onTertiary, scheme.tertiary),
            Triple("onTertiaryContainer/tertiaryContainer", scheme.onTertiaryContainer, scheme.tertiaryContainer),
            Triple("onSuccess/success", semantic.onSuccess, semantic.success),
            Triple("onSuccessContainer/successContainer", semantic.onSuccessContainer, semantic.successContainer),
            Triple("onWarning/warning", semantic.onWarning, semantic.warning),
            Triple("onWarningContainer/warningContainer", semantic.onWarningContainer, semantic.warningContainer),
            Triple("onError/error", scheme.onError, scheme.error),
            Triple("onErrorContainer/errorContainer", scheme.onErrorContainer, scheme.errorContainer),
            Triple("inverseOnSurface/inverseSurface", scheme.inverseOnSurface, scheme.inverseSurface),
            Triple("inversePrimary/inverseSurface", scheme.inversePrimary, scheme.inverseSurface),
        )
        for ((pairName, fg, bg) in pairs) {
            val ratio = contrastRatio(fg, bg)
            assertTrue(
                "$label pair $pairName (${toHex(fg)} on ${toHex(bg)}): contrast ${fmt(ratio)}:1 < 4.5:1",
                ratio >= 4.5,
            )
        }
    }

    private fun coreSurfaces(scheme: ColorScheme): List<Pair<String, Color>> = listOf(
        "surfaceContainerLowest" to scheme.surfaceContainerLowest,
        "surface" to scheme.surface,
        "surfaceContainerLow" to scheme.surfaceContainerLow,
        "surfaceContainer" to scheme.surfaceContainer,
        "surfaceContainerHigh" to scheme.surfaceContainerHigh,
        "surfaceContainerHighest" to scheme.surfaceContainerHighest,
    )

    private fun assertHex(expected: String, actual: Color, role: String) {
        assertEquals("Hex mismatch for $role", expected, toHex(actual))
    }

    private fun toHex(color: Color): String {
        val r = (color.red * 255f).roundToInt().coerceIn(0, 255)
        val g = (color.green * 255f).roundToInt().coerceIn(0, 255)
        val b = (color.blue * 255f).roundToInt().coerceIn(0, 255)
        return String.format(Locale.US, "#%02X%02X%02X", r, g, b)
    }

    private fun linearize(channel: Double): Double =
        if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)

    private fun relativeLuminance(color: Color): Double {
        val r = linearize(color.red.toDouble())
        val g = linearize(color.green.toDouble())
        val b = linearize(color.blue.toDouble())
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val l1 = relativeLuminance(a)
        val l2 = relativeLuminance(b)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun cieLStar(color: Color): Double {
        val y = relativeLuminance(color)
        val threshold = 216.0 / 24389.0
        val f = if (y > threshold) cbrt(y) else (24389.0 / 27.0 * y + 16.0) / 116.0
        return 116.0 * f - 16.0
    }

    private fun neutralColorForTone(tone: Int): Color {
        val y = if (tone <= 8) {
            tone.toDouble() / (24389.0 / 27.0)
        } else {
            ((tone.toDouble() + 16.0) / 116.0).pow(3.0)
        }
        val srgb = if (y <= 0.0031308) {
            12.92 * y
        } else {
            1.055 * y.pow(1.0 / 2.4) - 0.055
        }
        val v = (srgb * 255.0).roundToInt().coerceIn(0, 255)
        return Color(v, v, v)
    }

    private fun fmt(value: Double): String = String.format(Locale.US, "%.2f", value)
}
