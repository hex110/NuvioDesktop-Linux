package com.nuvio.app.features.home.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nuvio.app.features.trailer.TrailerPlaybackSource

/**
 * The trailer in Basic's hover preview card (Settings > Home screen > Play trailer in hover preview), filling the card's
 * 16:9 picture. Drawn as an ordinary Compose image, as upstream does it, not in the native player window the hero
 * trailers use: the card's rounded clip, its fade and logo over the picture, and the pointer all work as for the rest
 * of the card (a native window sat on top of all of them, Dec 7). Put it under the card's fade and logo.
 *
 * Nothing is drawn until the trailer is moving and cropped, then it fades in over the card's artwork. [onFinished]
 * is the trailer ending (failed = false) or not playing at all (failed = true); the card goes back to its artwork.
 */
@Composable
internal expect fun HomePosterHoverTrailerSurface(
    source: TrailerPlaybackSource,
    muted: Boolean,
    volume: Int,
    modifier: Modifier,
    /** Asked once when the direct streams won't open, for the same trailer from a fresh lookup; null plays the fallback. */
    onRefused: suspend (TrailerPlaybackSource) -> TrailerPlaybackSource?,
    onFinished: (failed: Boolean) -> Unit,
)
