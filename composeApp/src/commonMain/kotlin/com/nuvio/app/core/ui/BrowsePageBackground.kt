package com.nuvio.app.core.ui

import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.lerp
import kotlin.math.max

/**
 * How the app's pages paint their background (Settings > Layout > Page background): the browsing
 * pages (Home, Discover, Library, Search, Catalogs, Collections) when Adaptive/TV ambient background
 * is not active, and Settings, Live TV, Music, the calendar and the YouTube tab always.
 */
enum class BrowsePageBackgroundMode {
    /** Plain theme background colour. */
    MatchBackground,

    /** The night-tinted wash and soft accent glows Settings was designed on. The default. */
    SettingsSky,

    /** Tinted gradient following the theme's accent, accent gradient end, and gradient direction. */
    AccentGradient,
    ;

    companion object {
        val Default: BrowsePageBackgroundMode = SettingsSky

        fun fromStorageOrDefault(value: String?): BrowsePageBackgroundMode =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: Default
    }
}

private const val ACCENT_GRADIENT_BACKDROP_STRENGTH = 0.24f
private const val ACCENT_GRADIENT_BACKDROP_TAIL_STRENGTH = 0.04f

/**
 * Endpoint colours for [BrowsePageBackgroundMode.AccentGradient].
 *
 * Keeps the backdrop dark enough for white text and poster art while letting the theme's accent
 * (and optional second gradient stop) sweep in [AccentGradientDirection]. When the theme has no
 * second stop, the gradient eases from a stronger accent tint toward the base background so the
 * chosen direction still reads clearly.
 */
internal fun accentGradientBackdropEndpoints(
    background: Color,
    accent: Color,
    accentGradientEnd: Color?,
): Pair<Color, Color> {
    val start = lerp(background, accent.copy(alpha = 1f), ACCENT_GRADIENT_BACKDROP_STRENGTH)
    val end = if (accentGradientEnd != null) {
        lerp(background, accentGradientEnd.copy(alpha = 1f), ACCENT_GRADIENT_BACKDROP_STRENGTH)
    } else {
        lerp(background, accent.copy(alpha = 1f), ACCENT_GRADIENT_BACKDROP_TAIL_STRENGTH)
    }
    return start to end
}

/**
 * Shared implementation of the Settings sky backdrop: a deep accent-tinted night wash falling off
 * to [background], with two faint radial glows, drawn dithered so dark gradients do not band.
 */
internal fun Modifier.nuvioSkyBackdrop(
    background: Color,
    accent: Color,
): Modifier = drawWithCache {
    val w = size.width
    val h = size.height
    val night = NuvioGlass.night(background, accent)
    val wash = Brush.verticalGradient(
        0f to night,
        0.65f to lerp(background, night, 0.35f),
        1f to background,
    )
    val radius = max(w, h)
    val glowAccent = Brush.radialGradient(
        colors = listOf(accent.copy(alpha = 0.10f), Color.Transparent),
        center = Offset(w * 0.82f, h * 0.12f),
        radius = radius * 0.45f,
    )
    val glowViolet = Brush.radialGradient(
        colors = listOf(Color(0xFF6A4BC4).copy(alpha = 0.08f), Color.Transparent),
        center = Offset(w * 0.18f, h * 0.78f),
        radius = radius * 0.5f,
    )
    val bounds = Outline.Rectangle(size.toRect())
    onDrawBehind {
        drawDitheredOutline(wash, bounds)
        drawDitheredOutline(glowAccent, bounds)
        drawDitheredOutline(glowViolet, bounds)
    }
}

/**
 * Paints a browsing page's background according to [mode] and the current [colors].
 *
 * Callers that support Adaptive/TV ambient background must pass [BrowsePageBackgroundMode.MatchBackground]
 * (or skip this modifier) while ambient background is active.
 */
internal fun Modifier.browsePageBackground(
    mode: BrowsePageBackgroundMode,
    colors: NuvioColorTokens,
): Modifier = when (mode) {
    BrowsePageBackgroundMode.MatchBackground -> background(colors.background)
    BrowsePageBackgroundMode.SettingsSky -> nuvioSkyBackdrop(colors.background, colors.accent)
    BrowsePageBackgroundMode.AccentGradient -> drawWithCache {
        val (start, end) = accentGradientBackdropEndpoints(
            background = colors.background,
            accent = colors.accent,
            accentGradientEnd = colors.accentGradientEnd,
        )
        val brush = colors.accentGradientDirection.brush(start, end)
        val bounds = Outline.Rectangle(size.toRect())
        onDrawBehind {
            drawDitheredOutline(brush, bounds)
        }
    }
}
