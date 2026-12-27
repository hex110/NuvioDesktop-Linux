package com.nuvio.app.features.home.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import co.touchlab.kermit.Logger
import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.player.desktop.NativePlayerBridge
import com.nuvio.app.features.trailer.TrailerPlaybackSource
import com.nuvio.app.features.trailer.isHlsManifestStream
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorInfo
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import kotlin.math.roundToInt

private val hoverTrailerLog = Logger.withTag("HoverPreviewTrailer")

/** Past this much playback the trailer shows even if its bars were never settled (dark opening logos). */
private const val CropWaitCapMs = 3_000L
/** A trailer with no frame by then never started (a stream that stalls without an error). */
private const val FirstFrameTimeoutNanos = 15_000_000_000L
private const val FadeInMillis = 300

private const val StateLoading = 0
private const val StatePlaying = 1
private const val StateEnded = 2
private const val StateFailed = 3

/**
 * libmpv's software render API through the player bridge (SoftwareTrailerPlayer in player_bridge.cpp), as upstream
 * plays its trailers (d3aae417b) but without JNA, which the native image would need configured. The bridge renders at
 * the picture's size into its own memory; each Compose frame copies the newest one into one of two Skia bitmaps (two,
 * so the one being drawn is never the one being written) and draws it.
 */
@Composable
internal actual fun HomePosterHoverTrailerSurface(
    source: TrailerPlaybackSource,
    muted: Boolean,
    volume: Int,
    modifier: Modifier,
    onRefused: suspend (TrailerPlaybackSource) -> TrailerPlaybackSource?,
    onFinished: (failed: Boolean) -> Unit,
) {
    val latestOnFinished = rememberUpdatedState(onFinished)
    val latestOnRefused = rememberUpdatedState(onRefused)
    // Neither over a film playing on in the corner box nor under Showcase's own trailer.
    val browsePip by com.nuvio.app.features.player.PlayerBrowsePip.active.collectAsState()
    val showcase by com.nuvio.app.features.showcase.ShowcaseController.active.collectAsState()
    if (DesktopHostOs.current != DesktopHostOs.WINDOWS || browsePip || showcase) return

    val effectiveVolume = if (muted) 0 else volume.coerceIn(0, 100)
    // Music steps aside while this trailer is audible, and comes back after.
    com.nuvio.app.features.music.MusicPausedWhileTrailerPlays(audible = effectiveVolume > 0)

    // The source playing now: a failure moves down the resolver's fallback chain (adaptive, HLS, progressive).
    var current by remember(source) { mutableStateOf(source) }
    var askedForFresh by remember(source) { mutableStateOf(false) }
    val playerId = remember(current) {
        try {
            NativePlayerBridge.swTrailerCreate(
                url = current.playbackUrl(),
                options = current.mpvOptions(muted, effectiveVolume).toTypedArray(),
            ).also { hoverTrailerLog.i { "open ${current.videoUrl.take(80)} audio=${current.audioUrl != null}" } }
        } catch (error: UnsatisfiedLinkError) {
            hoverTrailerLog.w { "player bridge has no software trailer: ${error.message}" }
            0L
        }
    }
    DisposableEffect(playerId) {
        onDispose { if (playerId != 0L) NativePlayerBridge.swTrailerDestroy(playerId) }
    }
    LaunchedEffect(playerId) { if (playerId == 0L) latestOnFinished.value(true) }
    LaunchedEffect(playerId, muted, effectiveVolume) {
        if (playerId == 0L) return@LaunchedEffect
        NativePlayerBridge.swTrailerSetProperty(playerId, "mute", if (muted) "yes" else "no")
        NativePlayerBridge.swTrailerSetProperty(playerId, "volume", effectiveVolume.toString())
    }

    var showing by remember(playerId) { mutableStateOf(false) }
    var frame by remember(playerId) { mutableStateOf<ImageBitmap?>(null) }
    var frameTick by remember(playerId) { mutableIntStateOf(0) }
    val alpha by animateFloatAsState(
        targetValue = if (showing) 1f else 0f,
        animationSpec = tween(FadeInMillis),
        label = "hover_trailer_alpha",
    )

    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val size = with(density) { IntSize(maxWidth.toPx().roundToInt(), maxHeight.toPx().roundToInt()) }

        LaunchedEffect(playerId, size) {
            if (playerId == 0L || size.width < 16 || size.height < 16) return@LaunchedEffect
            NativePlayerBridge.swTrailerSetSize(playerId, size.width, size.height)
            // The bridge caps its render at 1080p; the bitmaps follow whatever size it actually renders.
            val scale = minOf(1f, 1920f / size.width, 1080f / size.height)
            val width = (size.width * scale).roundToInt()
            val height = (size.height * scale).roundToInt()
            val bitmaps = Array(2) { frameBitmap(width, height) }
            val images = Array(2) { bitmaps[it].asComposeImageBitmap() }
            var back = 0
            var serial = 0L
            var ended = false
            val startedAt = System.nanoTime()
            try {
                while (true) {
                    withFrameNanos { }
                    val target = bitmaps[back]
                    val address = target.peekPixels()?.addr ?: 0L
                    val copied = NativePlayerBridge.swTrailerCopyFrame(
                        playerId, address, width, height, target.rowBytes.toLong(), serial,
                    )
                    if (copied > 0L) {
                        serial = copied
                        target.notifyPixelsChanged()
                        frame = images[back]
                        frameTick++
                        back = 1 - back
                    }
                    when (NativePlayerBridge.swTrailerState(playerId)) {
                        StateFailed -> {
                            // Only a direct pair that never played: the fallback is slower to start (see replaceRefused).
                            val fresh = if (serial == 0L && current.audioUrl != null && !current.isHlsManifestStream() && !askedForFresh) {
                                latestOnRefused.value(current).also { askedForFresh = true }
                            } else {
                                null
                            }
                            val fallback = current.fallback
                            if (fresh != null) {
                                hoverTrailerLog.i { "failed; opening it from a fresh lookup" }
                                current = fresh
                            } else if (fallback != null) {
                                hoverTrailerLog.i { "failed; trying the fallback source" }
                                current = fallback
                            } else {
                                latestOnFinished.value(true)
                            }
                            return@LaunchedEffect
                        }
                        StateEnded -> if (!ended) {
                            ended = true
                            latestOnFinished.value(false)
                        }
                        StateLoading -> if (System.nanoTime() - startedAt > FirstFrameTimeoutNanos) {
                            hoverTrailerLog.w { "no frame in ${FirstFrameTimeoutNanos / 1_000_000_000L}s" }
                            latestOnFinished.value(true)
                            return@LaunchedEffect
                        }
                    }
                    if (!showing && serial > 0L) {
                        val positionMs = NativePlayerBridge.swTrailerPositionMs(playerId)
                        // Moving and cropped, as the hero trailers wait (heroTrailerCropReady), so it appears already
                        // filling the picture.
                        if (positionMs >= 150L &&
                            (NativePlayerBridge.swTrailerCropSettled(playerId) || positionMs >= CropWaitCapMs)
                        ) {
                            hoverTrailerLog.i { "showing at ${positionMs}ms" }
                            showing = true
                        }
                    }
                }
            } finally {
                // Not closed: a frame already handed to the renderer may still be drawn; the collector frees them.
                frame = null
            }
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            frameTick // read so each new frame redraws
            val image = frame
            if (image != null && alpha > 0.001f) {
                drawImage(
                    image = image,
                    dstSize = IntSize(this.size.width.roundToInt(), this.size.height.roundToInt()),
                    alpha = alpha,
                )
            }
        }
    }
}

private fun frameBitmap(width: Int, height: Int): Bitmap = Bitmap().apply {
    allocPixels(ImageInfo(ColorInfo(ColorType.BGRA_8888, ColorAlphaType.OPAQUE, ColorSpace.sRGB), width, height))
    erase(0xFF000000.toInt())
}

/**
 * What mpv opens: the video, or an EDL joining the separate audio stream to it as the windowed player does
 * (player_bridge.cpp, "edl://"), lengths in bytes so commas and semicolons in the URLs stay in them.
 */
private fun TrailerPlaybackSource.playbackUrl(): String {
    val audio = audioUrl?.takeIf { it.isNotBlank() } ?: return videoUrl
    fun quoted(value: String) = "%${value.encodeToByteArray().size}%$value"
    return "edl://${quoted(videoUrl)};!new_stream;${quoted(audio)}"
}

/** The hero trailers' audio (level, mute, loudness chain) and googlevideo reconnects, plus this source's headers. */
private fun TrailerPlaybackSource.mpvOptions(muted: Boolean, volume: Int): List<String> = buildList {
    addAll(heroTrailerAudioInitOptions(muted, volume, normalizeAudio = true, preshow = false, sourceUrl = videoUrl))
    addAll(youtubeStreamMpvOptions(videoUrl))
    if (headers.isNotEmpty()) {
        // mpv's list syntax: entries split on commas, so commas and backslashes in a value are escaped.
        val fields = headers.entries.joinToString(",") { (name, value) ->
            "$name: $value".replace("\\", "\\\\").replace(",", "\\,")
        }
        add("http-header-fields=$fields")
    }
}
