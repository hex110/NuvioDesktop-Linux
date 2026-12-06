package com.nuvio.app.features.settings

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.nuvio.app.core.ui.nuvioSkyBackdrop

/**
 * The desktop settings backdrop: a deep night-blue wash falling off to the theme's page colour,
 * with two faint glows (one in the accent) so the glass headings and cards have something to sit
 * over. Static and built once per size; drawn dithered so the long, shallow gradients over dark
 * values do not band.
 */
internal fun Modifier.settingsSkyBackground(
    background: Color,
    accent: Color,
): Modifier = nuvioSkyBackdrop(background = background, accent = accent)
