package com.meta.vpn.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.meta.vpn.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// Accents — the 6 presets + custom, same names/keys as the web UI
// (ACCENT_NAMES in www/app.js; palettes in www/styles.css).
// ---------------------------------------------------------------------------

enum class AccentKey(val storageName: String, val persianName: String) {
    MINT("mint", "سبز نعنایی"),
    BLUE("blue", "آبی"),
    VIOLET("violet", "بنفش"),
    ORANGE("orange", "نارنجی"),
    ROSE("rose", "صورتی"),
    TEAL("teal", "فیروزه‌ای"),
    CUSTOM("custom", "رنگ دلخواه"),
    ;

    companion object {
        fun fromStored(value: String?): AccentKey =
            entries.firstOrNull { it.storageName == value } ?: MINT
    }
}

enum class ThemeMode(val storageName: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    ;

    companion object {
        fun fromStored(value: String?): ThemeMode =
            entries.firstOrNull { it.storageName == value } ?: SYSTEM
    }
}

// ---------------------------------------------------------------------------
// Color math — a direct port of the helpers in www/app.js (hexToRgb,
// mixHex, relativeLuminance, contrastRatio, adjustForContrast,
// hexToHsv/hsvToHex, deriveCustomAccent), so the native theme derives
// EXACTLY the same custom palette the web UI did. mix() is CSS
// color-mix in sRGB: a + (b - a) * t.
// ---------------------------------------------------------------------------

fun String.toMetaColor(): Color {
    val hex = removePrefix("#")
    require(hex.length == 6) { "Expected #RRGGBB, got $this" }
    val n = hex.toInt(16)
    return Color(red = (n shr 16) and 0xFF, green = (n shr 8) and 0xFF, blue = n and 0xFF)
}

fun Color.toHex(): String {
    val r = (red * 255).roundToInt().coerceIn(0, 255)
    val g = (green * 255).roundToInt().coerceIn(0, 255)
    val b = (blue * 255).roundToInt().coerceIn(0, 255)
    return "#%02x%02x%02x".format(r, g, b)
}

/** CSS color-mix(in srgb, this (1-t), other t). */
fun Color.mix(other: Color, fraction: Float): Color {
    val t = fraction.coerceIn(0f, 1f)
    return Color(
        red = red + (other.red - red) * t,
        green = green + (other.green - green) * t,
        blue = blue + (other.blue - blue) * t,
        alpha = alpha + (other.alpha - alpha) * t,
    )
}

data class Hsv(val h: Float, val s: Float, val v: Float)

fun Color.toHsv(): Hsv {
    val maxC = max(red, max(green, blue))
    val minC = min(red, min(green, blue))
    val d = maxC - minC
    var h = 0f
    if (d != 0f) {
        h = when (maxC) {
            red -> ((green - blue) / d) % 6f
            green -> (blue - red) / d + 2f
            else -> (red - green) / d + 4f
        } * 60f
        if (h < 0) h += 360f
    }
    return Hsv(h, if (maxC == 0f) 0f else d / maxC, maxC)
}

fun hsvToColor(h: Float, s: Float, v: Float): Color {
    val c = v * s
    val x = c * (1 - abs((h / 60f) % 2f - 1))
    val m = v - c
    val (r, g, b) = when {
        h < 60 -> Triple(c, x, 0f)
        h < 120 -> Triple(x, c, 0f)
        h < 180 -> Triple(0f, c, x)
        h < 240 -> Triple(0f, x, c)
        h < 300 -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(red = r + m, green = g + m, blue = b + m)
}

fun Color.relativeLuminance(): Double {
    fun f(v: Float): Double {
        val s = v.toDouble()
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * f(red) + 0.7152 * f(green) + 0.0722 * f(blue)
}

fun contrastRatio(fg: Color, bg: Color): Double {
    val hi = max(fg.relativeLuminance(), bg.relativeLuminance())
    val lo = min(fg.relativeLuminance(), bg.relativeLuminance())
    return (hi + 0.05) / (lo + 0.05)
}

/**
 * Push `fg` toward `toward` (black or white) until it reaches `min`
 * contrast against `bg` (or 14 steps, then return the best effort).
 * Port of adjustForContrast() in www/app.js.
 */
fun adjustForContrast(fg: Color, bg: Color, min: Double, toward: Color): Color {
    var best = fg
    var bestRatio = contrastRatio(fg, bg)
    for (i in 1..14) {
        val cand = fg.mix(toward, i * 0.06f)
        val r = contrastRatio(cand, bg)
        if (r > bestRatio) {
            best = cand
            bestRatio = r
        }
        if (r >= min) return cand
    }
    return best
}

// ---------------------------------------------------------------------------
// Tokens — mint is the default (tokens in www/index.html); presets only
// override the accent set below (www/styles.css accent blocks).
// ---------------------------------------------------------------------------

/** The accent-controlled subset of a scheme (what the CSS blocks override). */
private data class AccentTokens(
    val primary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val surfaceTint: Color,
    val inversePrimary: Color,
    val primaryFixed: Color,
    val primaryFixedDim: Color,
    val onPrimaryFixedVariant: Color,
    // onPrimary / onSecondary are always white (light) / #0F1715 (dark).
    val onPrimary: Color,
    val onSecondary: Color,
)

/**
 * Light surfaces tinted from a base color — the CSS percentages.
 * CSS is `color-mix(in srgb, base N%, #ffffff)` = N% base + (100-N)%
 * white, i.e. white.mix(base, N%) — a PALE tint, never saturated.
 */
private fun lightSurfaces(base: Color): Map<String, Color> {
    val white = Color.White
    return mapOf(
        "surface" to white.mix(base, 0.06f),
        "surfaceDim" to white.mix(base, 0.12f),
        "surfaceBright" to white.mix(base, 0.06f),
        "surfaceLowest" to white.mix(base, 0.03f),
        "surfaceLow" to white.mix(base, 0.08f),
        "surfaceContainer" to white.mix(base, 0.11f),
        "surfaceHigh" to white.mix(base, 0.13f),
        "surfaceHighest" to white.mix(base, 0.15f),
        "surfaceVariant" to white.mix(base, 0.15f),
        "background" to white.mix(base, 0.06f),
    )
}

private fun mintLightScheme(): ColorScheme = lightColorScheme(
    primary = "#006C4C".toMetaColor(),
    onPrimary = Color.White,
    primaryContainer = "#2DBE8C".toMetaColor(),
    onPrimaryContainer = "#004731".toMetaColor(),
    inversePrimary = "#56DDA9".toMetaColor(),
    secondary = "#006C51".toMetaColor(),
    onSecondary = Color.White,
    secondaryContainer = "#82F8CE".toMetaColor(),
    onSecondaryContainer = "#007257".toMetaColor(),
    tertiary = "#7F5700".toMetaColor(),
    onTertiary = Color.White,
    tertiaryContainer = "#DB9D28".toMetaColor(),
    onTertiaryContainer = "#543800".toMetaColor(),
    background = "#F0FCF6".toMetaColor(),
    onBackground = "#131E1A".toMetaColor(),
    surface = "#F0FCF6".toMetaColor(),
    onSurface = "#131E1A".toMetaColor(),
    surfaceVariant = "#D9E5DF".toMetaColor(),
    onSurfaceVariant = "#3D4A42".toMetaColor(),
    surfaceTint = "#006C4C".toMetaColor(),
    inverseSurface = "#28332F".toMetaColor(),
    inverseOnSurface = "#E7F4ED".toMetaColor(),
    error = "#BA1A1A".toMetaColor(),
    onError = Color.White,
    errorContainer = "#FFDAD6".toMetaColor(),
    onErrorContainer = "#93000A".toMetaColor(),
    outline = "#6C7A72".toMetaColor(),
    outlineVariant = "#BBCAC0".toMetaColor(),
    surfaceDim = "#D0DDD7".toMetaColor(),
    surfaceBright = "#F0FCF6".toMetaColor(),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = "#EAF7F0".toMetaColor(),
    surfaceContainer = "#E4F1EA".toMetaColor(),
    surfaceContainerHigh = "#DFEBE5".toMetaColor(),
    surfaceContainerHighest = "#D9E5DF".toMetaColor(),
    primaryFixed = "#75FAC4".toMetaColor(),
    primaryFixedDim = "#56DDA9".toMetaColor(),
    onPrimaryFixed = "#002115".toMetaColor(),
    onPrimaryFixedVariant = "#005139".toMetaColor(),
    secondaryFixed = "#82F8CE".toMetaColor(),
    secondaryFixedDim = "#64DBB3".toMetaColor(),
    onSecondaryFixed = "#002117".toMetaColor(),
    onSecondaryFixedVariant = "#00513D".toMetaColor(),
    tertiaryFixed = "#FFDEAE".toMetaColor(),
    tertiaryFixedDim = "#FDBA45".toMetaColor(),
    onTertiaryFixed = "#281900".toMetaColor(),
    onTertiaryFixedVariant = "#604100".toMetaColor(),
)

private fun mintDarkScheme(): ColorScheme = darkColorScheme(
    primary = "#5FD6AE".toMetaColor(),
    onPrimary = "#0F1715".toMetaColor(),
    primaryContainer = "#2DBE8C".toMetaColor(),
    onPrimaryContainer = "#E7F4ED".toMetaColor(),
    inversePrimary = "#006C4C".toMetaColor(),
    secondary = "#5FD6AE".toMetaColor(),
    onSecondary = "#0F1715".toMetaColor(),
    secondaryContainer = "#1D3A2F".toMetaColor(),
    onSecondaryContainer = "#5FD6AE".toMetaColor(),
    tertiary = "#FDBA45".toMetaColor(),
    onTertiary = "#281900".toMetaColor(),
    tertiaryContainer = "#543800".toMetaColor(),
    onTertiaryContainer = "#FFDEAE".toMetaColor(),
    background = "#0F1715".toMetaColor(),
    onBackground = "#E1EBE7".toMetaColor(),
    surface = "#0F1715".toMetaColor(),
    onSurface = "#E1EBE7".toMetaColor(),
    surfaceVariant = "#223731".toMetaColor(),
    onSurfaceVariant = "#8B9E97".toMetaColor(),
    surfaceTint = "#5FD6AE".toMetaColor(),
    inverseSurface = "#E7F4ED".toMetaColor(),
    inverseOnSurface = "#28332F".toMetaColor(),
    error = "#FF8A80".toMetaColor(),
    onError = "#93000A".toMetaColor(),
    errorContainer = "#5C1A1A".toMetaColor(),
    onErrorContainer = "#FFDAD6".toMetaColor(),
    outline = "#5A6E67".toMetaColor(),
    outlineVariant = "#223731".toMetaColor(),
    surfaceDim = "#0B1512".toMetaColor(),
    surfaceBright = "#172421".toMetaColor(),
    surfaceContainerLowest = "#172421".toMetaColor(),
    surfaceContainerLow = "#172421".toMetaColor(),
    surfaceContainer = "#1D2F2A".toMetaColor(),
    surfaceContainerHigh = "#223731".toMetaColor(),
    surfaceContainerHighest = "#28382F".toMetaColor(),
    // Fixed colors stay the light values in dark mode (same as the web
    // tokens, which define no dark fixed overrides for mint).
    primaryFixed = "#75FAC4".toMetaColor(),
    primaryFixedDim = "#56DDA9".toMetaColor(),
    onPrimaryFixed = "#002115".toMetaColor(),
    onPrimaryFixedVariant = "#005139".toMetaColor(),
    secondaryFixed = "#82F8CE".toMetaColor(),
    secondaryFixedDim = "#64DBB3".toMetaColor(),
    onSecondaryFixed = "#002117".toMetaColor(),
    onSecondaryFixedVariant = "#00513D".toMetaColor(),
    tertiaryFixed = "#FFDEAE".toMetaColor(),
    tertiaryFixedDim = "#FDBA45".toMetaColor(),
    onTertiaryFixed = "#281900".toMetaColor(),
    onTertiaryFixedVariant = "#604100".toMetaColor(),
)

// Preset palettes, copied from the :root[data-accent] / .dark blocks in
// www/styles.css (palettes are one step lighter than run #9, like mint:
// light primary is the old container, light container one step lighter).
private fun presetTokens(key: AccentKey, dark: Boolean): AccentTokens? {
    fun c(hex: String) = hex.toMetaColor()
    val white = Color.White
    val darkOn = "#0F1715".toMetaColor()
    return when (key) {
        AccentKey.BLUE -> if (!dark) AccentTokens(
            primary = c("#2563EB"), primaryContainer = c("#3B82F6"),
            onPrimaryContainer = white, secondary = c("#1D4ED8"),
            secondaryContainer = c("#DBEAFE"), onSecondaryContainer = c("#1E3A8A"),
            surfaceTint = c("#2563EB"), inversePrimary = c("#93C5FD"),
            primaryFixed = c("#BFDBFE"), primaryFixedDim = c("#93C5FD"),
            onPrimaryFixedVariant = c("#1E40AF"),
            onPrimary = white, onSecondary = white,
        ) else AccentTokens(
            primary = c("#60A5FA"), primaryContainer = c("#2563EB"),
            onPrimaryContainer = c("#DBEAFE"), secondary = c("#60A5FA"),
            secondaryContainer = c("#172554"), onSecondaryContainer = c("#93C5FD"),
            surfaceTint = c("#60A5FA"), inversePrimary = c("#1D4ED8"),
            primaryFixed = c("#93C5FD"), primaryFixedDim = c("#60A5FA"),
            onPrimaryFixedVariant = c("#DBEAFE"),
            onPrimary = darkOn, onSecondary = darkOn,
        )
        AccentKey.VIOLET -> if (!dark) AccentTokens(
            primary = c("#7C3AED"), primaryContainer = c("#8B5CF6"),
            onPrimaryContainer = white, secondary = c("#6D28D9"),
            secondaryContainer = c("#EDE9FE"), onSecondaryContainer = c("#5B21B6"),
            surfaceTint = c("#7C3AED"), inversePrimary = c("#C4B5FD"),
            primaryFixed = c("#DDD6FE"), primaryFixedDim = c("#C4B5FD"),
            onPrimaryFixedVariant = c("#5B21B6"),
            onPrimary = white, onSecondary = white,
        ) else AccentTokens(
            primary = c("#A78BFA"), primaryContainer = c("#7C3AED"),
            onPrimaryContainer = c("#EDE9FE"), secondary = c("#A78BFA"),
            secondaryContainer = c("#2E1065"), onSecondaryContainer = c("#C4B5FD"),
            surfaceTint = c("#A78BFA"), inversePrimary = c("#6D28D9"),
            primaryFixed = c("#C4B5FD"), primaryFixedDim = c("#A78BFA"),
            onPrimaryFixedVariant = c("#EDE9FE"),
            onPrimary = darkOn, onSecondary = darkOn,
        )
        AccentKey.ORANGE -> if (!dark) AccentTokens(
            primary = c("#EA580C"), primaryContainer = c("#F97316"),
            onPrimaryContainer = white, secondary = c("#C2410C"),
            secondaryContainer = c("#FFEDD5"), onSecondaryContainer = c("#9A3412"),
            surfaceTint = c("#EA580C"), inversePrimary = c("#FDBA74"),
            primaryFixed = c("#FED7AA"), primaryFixedDim = c("#FDBA74"),
            onPrimaryFixedVariant = c("#9A3412"),
            onPrimary = white, onSecondary = white,
        ) else AccentTokens(
            primary = c("#FB923C"), primaryContainer = c("#EA580C"),
            onPrimaryContainer = c("#FFF7ED"), secondary = c("#FB923C"),
            secondaryContainer = c("#431407"), onSecondaryContainer = c("#FDBA74"),
            surfaceTint = c("#FB923C"), inversePrimary = c("#C2410C"),
            primaryFixed = c("#FDBA74"), primaryFixedDim = c("#FB923C"),
            onPrimaryFixedVariant = c("#FFF7ED"),
            onPrimary = darkOn, onSecondary = darkOn,
        )
        AccentKey.ROSE -> if (!dark) AccentTokens(
            primary = c("#E11D48"), primaryContainer = c("#F43F5E"),
            onPrimaryContainer = white, secondary = c("#BE123C"),
            secondaryContainer = c("#FFE4E6"), onSecondaryContainer = c("#9F1239"),
            surfaceTint = c("#E11D48"), inversePrimary = c("#FDA4AF"),
            primaryFixed = c("#FECDD3"), primaryFixedDim = c("#FDA4AF"),
            onPrimaryFixedVariant = c("#9F1239"),
            onPrimary = white, onSecondary = white,
        ) else AccentTokens(
            primary = c("#FB7185"), primaryContainer = c("#E11D48"),
            onPrimaryContainer = c("#FFF1F2"), secondary = c("#FB7185"),
            secondaryContainer = c("#4C0519"), onSecondaryContainer = c("#FDA4AF"),
            surfaceTint = c("#FB7185"), inversePrimary = c("#BE123C"),
            primaryFixed = c("#FDA4AF"), primaryFixedDim = c("#FB7185"),
            onPrimaryFixedVariant = c("#FFF1F2"),
            onPrimary = darkOn, onSecondary = darkOn,
        )
        AccentKey.TEAL -> if (!dark) AccentTokens(
            primary = c("#0D9488"), primaryContainer = c("#14B8A6"),
            onPrimaryContainer = white, secondary = c("#0F766E"),
            secondaryContainer = c("#CCFBF1"), onSecondaryContainer = c("#115E59"),
            surfaceTint = c("#0D9488"), inversePrimary = c("#5EEAD4"),
            primaryFixed = c("#99F6E4"), primaryFixedDim = c("#5EEAD4"),
            onPrimaryFixedVariant = c("#115E59"),
            onPrimary = white, onSecondary = white,
        ) else AccentTokens(
            primary = c("#2DD4BF"), primaryContainer = c("#0D9488"),
            onPrimaryContainer = c("#F0FDFA"), secondary = c("#2DD4BF"),
            secondaryContainer = c("#134E4A"), onSecondaryContainer = c("#5EEAD4"),
            surfaceTint = c("#2DD4BF"), inversePrimary = c("#0F766E"),
            primaryFixed = c("#99F6E4"), primaryFixedDim = c("#2DD4BF"),
            onPrimaryFixedVariant = c("#F0FDFA"),
            onPrimary = darkOn, onSecondary = darkOn,
        )
        else -> null
    }
}

/**
 * Custom accent derivation — a port of deriveCustomAccent() in
 * www/app.js (BUG 26: preset-strength derivation). The CONTAINER stays
 * the exact picked hex; the primary/secondary/fixed derive from a
 * VIVID version of the pick in HSV space (same hue, saturation lifted
 * to >= 0.85 unless near-gray, value >= 0.92). Light surfaces tint
 * from the vivid base; dark surfaces tint from the primary.
 */
fun deriveCustomAccent(hex: String): Pair<AccentTokens, AccentTokens> {
    val pick = try {
        hex.toMetaColor()
    } catch (_: Exception) {
        "#2DBE8C".toMetaColor()
    }
    val hsv = pick.toHsv()
    val vividS = if (hsv.s < 0.2f) hsv.s else max(hsv.s, 0.85f)
    val vivid = hsvToColor(hsv.h, vividS, max(hsv.v, 0.92f))
    val white = Color.White
    val black = Color.Black
    val darkOn = "#0F1715".toMetaColor()

    // On-container: light tint vs dark shade — whichever reads on it.
    val onLight = pick.mix(white, 0.85f)
    val onDark = pick.mix(black, 0.8f)
    val onContainer = if (contrastRatio(onLight, pick) >= contrastRatio(onDark, pick)) onLight else onDark

    val lightPrimary = adjustForContrast(hsvToColor(hsv.h, vividS, 0.88f), white, 4.5, black)
    val darkPrimary = adjustForContrast(hsvToColor(hsv.h, vividS, 0.96f), "#0B0F0D".toMetaColor(), 4.5, white)
    val lightSecondary = adjustForContrast(hsvToColor(hsv.h, vividS, 0.78f), white, 4.5, black)
    val lightSecondaryContainer = vivid.mix(white, 0.85f)
    val lightOnSecondaryContainer = adjustForContrast(
        vivid.mix(black, 0.55f), lightSecondaryContainer, 4.5, black,
    )
    val darkSecondaryContainer = vivid.mix(black, 0.8f)
    val darkOnSecondaryContainer = adjustForContrast(
        vivid.mix(white, 0.55f), darkSecondaryContainer, 4.5, white,
    )
    val fixed = vivid.mix(white, 0.75f)
    val fixedDim = vivid.mix(white, 0.55f)
    val lightOnFixedVariant = adjustForContrast(vivid.mix(black, 0.55f), fixed, 4.5, black)
    val darkOnFixedVariant = vivid.mix(white, 0.7f)

    val light = AccentTokens(
        primary = lightPrimary, primaryContainer = pick, onPrimaryContainer = onContainer,
        secondary = lightSecondary, secondaryContainer = lightSecondaryContainer,
        onSecondaryContainer = lightOnSecondaryContainer, surfaceTint = lightPrimary,
        inversePrimary = vivid.mix(white, 0.5f), primaryFixed = fixed,
        primaryFixedDim = fixedDim, onPrimaryFixedVariant = lightOnFixedVariant,
        onPrimary = white, onSecondary = white,
    )
    val dark = AccentTokens(
        primary = darkPrimary, primaryContainer = pick, onPrimaryContainer = onContainer,
        secondary = darkPrimary, secondaryContainer = darkSecondaryContainer,
        onSecondaryContainer = darkOnSecondaryContainer, surfaceTint = darkPrimary,
        inversePrimary = vivid.mix(black, 0.55f), primaryFixed = fixed,
        primaryFixedDim = fixedDim, onPrimaryFixedVariant = darkOnFixedVariant,
        onPrimary = darkOn, onSecondary = darkOn,
    )
    return light to dark
}

/**
 * Builds the full scheme for an accent: mint's explicit tokens, or a
 * preset/custom accent overriding the accent set + tinting the neutral
 * surfaces from it (same percentages as the CSS blocks — full
 * strength, so no leftover mint anywhere when a non-mint accent is
 * active; this was the 2026-12-09 «کم رنگ» / «سبز میمونه توش» fix).
 */
fun metaColorScheme(accent: AccentKey, customHex: String, dark: Boolean): ColorScheme {
    val base = if (dark) mintDarkScheme() else mintLightScheme()
    val tokens = when (accent) {
        AccentKey.MINT -> return base
        AccentKey.CUSTOM -> {
            val (light, darkTokens) = deriveCustomAccent(customHex)
            if (dark) darkTokens else light
        }
        else -> presetTokens(accent, dark) ?: return base
    }
    // Surfaces: light mixes the CONTAINER over white (presets) or the
    // VIVID base (custom — a muted pick over white looked untinted,
    // BUG 26); dark mixes the PRIMARY over the dark bases.
    val surfaces: Map<String, Color> = if (!dark) {
        val surfaceBase = if (accent == AccentKey.CUSTOM) {
            val pick = try {
                customHex.toMetaColor()
            } catch (_: Exception) {
                "#2DBE8C".toMetaColor()
            }
            val hsv = pick.toHsv()
            val vividS = if (hsv.s < 0.2f) hsv.s else max(hsv.s, 0.85f)
            hsvToColor(hsv.h, vividS, max(hsv.v, 0.92f))
        } else {
            tokens.primaryContainer
        }
        lightSurfaces(surfaceBase)
    } else {
        // color-mix(primary pct%, base): base + (primary - base) * pct.
        val p = tokens.primary
        mapOf(
            "surface" to "#0F1715".toMetaColor().mix(p, 0.07f),
            "surfaceDim" to "#0B1512".toMetaColor().mix(p, 0.07f),
            "surfaceBright" to "#172421".toMetaColor().mix(p, 0.09f),
            "surfaceLowest" to "#172421".toMetaColor().mix(p, 0.07f),
            "surfaceLow" to "#172421".toMetaColor().mix(p, 0.07f),
            "surfaceContainer" to "#1D2F2A".toMetaColor().mix(p, 0.10f),
            "surfaceHigh" to "#223731".toMetaColor().mix(p, 0.12f),
            "surfaceHighest" to "#28382F".toMetaColor().mix(p, 0.12f),
            "surfaceVariant" to "#223731".toMetaColor().mix(p, 0.12f),
            "background" to "#0F1715".toMetaColor().mix(p, 0.07f),
        )
    }
    return base.copy(
        primary = tokens.primary,
        onPrimary = tokens.onPrimary,
        primaryContainer = tokens.primaryContainer,
        onPrimaryContainer = tokens.onPrimaryContainer,
        secondary = tokens.secondary,
        onSecondary = tokens.onSecondary,
        secondaryContainer = tokens.secondaryContainer,
        onSecondaryContainer = tokens.onSecondaryContainer,
        surfaceTint = tokens.surfaceTint,
        inversePrimary = tokens.inversePrimary,
        primaryFixed = tokens.primaryFixed,
        primaryFixedDim = tokens.primaryFixedDim,
        onPrimaryFixedVariant = tokens.onPrimaryFixedVariant,
        background = surfaces.getValue("background"),
        surface = surfaces.getValue("surface"),
        surfaceDim = surfaces.getValue("surfaceDim"),
        surfaceBright = surfaces.getValue("surfaceBright"),
        surfaceContainerLowest = surfaces.getValue("surfaceLowest"),
        surfaceContainerLow = surfaces.getValue("surfaceLow"),
        surfaceContainer = surfaces.getValue("surfaceContainer"),
        surfaceContainerHigh = surfaces.getValue("surfaceHigh"),
        surfaceContainerHighest = surfaces.getValue("surfaceHighest"),
        surfaceVariant = surfaces.getValue("surfaceVariant"),
    )
}

// ---------------------------------------------------------------------------
// Typography — Vazirmatn for all Persian text (variable font bundled in
// res/font; weights 100–900 in one file, API 26+ picks the variation).
// Line heights carry +12% over the Latin tokens: Persian needs the
// extra vertical rhythm (DESIGN.md). Latin/digits in technical strings
// (IPs, ports) stay Latin — screen builders use a latin-numerals style
// for those.
// ---------------------------------------------------------------------------

val Vazirmatn: FontFamily = FontFamily(
    Font(R.font.vazirmatn_variable, FontWeight.Normal),
    Font(R.font.vazirmatn_variable, FontWeight.Medium),
    Font(R.font.vazirmatn_variable, FontWeight.SemiBold),
    Font(R.font.vazirmatn_variable, FontWeight.Bold),
    Font(R.font.vazirmatn_variable, FontWeight.Black),
)

private val MetaTypography = Typography(
    displayLarge = TextStyle(fontFamily = Vazirmatn, fontWeight = FontWeight.Bold, fontSize = 40.sp, lineHeight = 52.sp),
    headlineLarge = TextStyle(fontFamily = Vazirmatn, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 40.sp),
    headlineMedium = TextStyle(fontFamily = Vazirmatn, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 34.sp),
    titleMedium = TextStyle(fontFamily = Vazirmatn, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 29.sp),
    bodyLarge = TextStyle(fontFamily = Vazirmatn, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 29.sp),
    bodyMedium = TextStyle(fontFamily = Vazirmatn, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 25.sp),
    labelLarge = TextStyle(fontFamily = Vazirmatn, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontFamily = Vazirmatn, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 18.sp),
    labelSmall = TextStyle(fontFamily = Vazirmatn, fontWeight = FontWeight.Medium, fontSize = 10.sp, lineHeight = 16.sp),
)

// Shapes (DESIGN.md): cards 12dp, controls 10dp, chips full pill.
private val MetaShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
)

// ---------------------------------------------------------------------------
// MetaTheme — wraps MaterialTheme + RTL + system bars.
// ---------------------------------------------------------------------------

/**
 * The app theme. `themeMode` follows the stored meta-vpn-theme
 * (system/light/dark); `accent` + `customColor` follow the stored
 * meta-vpn-accent / meta-vpn-custom-color. Layout direction is always
 * RTL (Persian UI). System bars follow the theme (replaces the old
 * SystemBarsPlugin, which died with the Capacitor MainActivity).
 */
@Composable
fun MetaTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    accent: AccentKey = AccentKey.MINT,
    customColor: String = "#2dbe8c",
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colorScheme = metaColorScheme(accent, customColor, darkTheme)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = colorScheme.surface.toArgb()
            window.navigationBarColor = colorScheme.surface.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = !darkTheme
        }
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = MetaTypography,
            shapes = MetaShapes,
            content = {
                // Fill the window so the theme's surface is the canvas.
                Box(modifier = Modifier.fillMaxSize(), content = { content() })
            },
        )
    }
}
