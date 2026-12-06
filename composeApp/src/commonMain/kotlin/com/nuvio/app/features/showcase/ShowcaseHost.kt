package com.nuvio.app.features.showcase

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import co.touchlab.kermit.Logger
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeHeroTrailerSurface
import com.nuvio.app.features.preroll.withMetadataLogo
import com.nuvio.app.features.screensaver.ScreensaverSettingsRepository
import com.nuvio.app.features.trailer.HeroTrailerMetadataService
import com.nuvio.app.features.trailer.TrailerPlaybackSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.showcase_hint
import nuvio.composeapp.generated.resources.showcase_no_trailers
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

private val log = Logger.withTag("Showcase")

private const val RESOLVE_TIMEOUT_MS = 25_000L
private const val MAX_TRAILER_MS = 4 * 60_000L
/** A lap where this many titles in a row have no trailer that plays ends Showcase: something is wrong. */
private const val MAX_MISSES_IN_A_ROW = 12
private const val HINT_VISIBLE_MS = 6_000L

/** One trailer on screen: whose it is and what plays. */
private data class ShowcaseItem(val subject: MetaPreview, val source: TrailerPlaybackSource)

/**
 * Draws Showcase over the whole app while [ShowcaseController.active] is on: a black screen
 * playing trailers one after another from the chosen source, lap after lap.
 *
 * The trailer is the same native surface as the Home hero's, kept mounted from one trailer to the
 * next (rebuilding it in between comes up on a black frame). Home's own trailer is held off while
 * this is up, by App's trailer gate, so the two never fight over the window.
 *
 * Keys: OK/Enter opens the title's details; any other key ends Showcase. Mouse movement and input
 * the native surface swallows are caught by the idle timer (`DesktopScreensaver`), which stops it.
 */
@Composable
fun ShowcaseHost(onOpenDetails: (type: String, id: String) -> Unit) {
    val active by ShowcaseController.active.collectAsState()
    if (!active) return

    val settings by ScreensaverSettingsRepository.uiState.collectAsState()
    var shown by remember { mutableStateOf<ShowcaseItem?>(null) }
    var surfaceReady by remember { mutableStateOf(false) }
    var showHint by remember { mutableStateOf(true) }
    val done = remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    var becameReady by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    fun reclaimFocus() { runCatching { focus.requestFocus() } }
    fun finishCurrent() { done.value?.complete(Unit) }

    LaunchedEffect(Unit) {
        reclaimFocus()
        delay(HINT_VISIBLE_MS)
        showHint = false
    }

    LaunchedEffect(Unit) {
        var misses = 0
        coroutineScope {
            while (true) {
                val lap = ShowcaseLineup.build(ScreensaverSettingsRepository.snapshot().showcaseSource, ShowcaseController.shownSnapshot())
                if (lap.isEmpty()) break
                log.i { "lap of ${lap.size} titles" }
                for ((index, candidate) in lap.withIndex()) {
                    val logo = async { runCatching { candidate.withMetadataLogo() }.getOrDefault(candidate) }
                    val source = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
                        runCatching { HeroTrailerMetadataService.resolve(candidate.type, candidate.id) }.getOrNull()
                    }
                    if (source == null) {
                        logo.cancel()
                        if (++misses >= MAX_MISSES_IN_A_ROW) break
                        continue
                    }
                    // Warm the next one so there is no dead air between trailers.
                    lap.getOrNull(index + 1)?.let { next ->
                        launch { runCatching { HeroTrailerMetadataService.resolve(next.type, next.id) } }
                    }
                    val waiter = CompletableDeferred<Unit>()
                    done.value = waiter
                    becameReady = false
                    surfaceReady = false
                    shown = ShowcaseItem(logo.await(), source)
                    withTimeoutOrNull(MAX_TRAILER_MS) { waiter.await() }
                    done.value = null
                    if (becameReady) {
                        misses = 0
                        ShowcaseController.recordShown(candidate)
                    } else {
                        // A media URL that never played is usually a refused one; the next lap asks afresh.
                        HeroTrailerMetadataService.invalidate(candidate.type, candidate.id)
                        if (++misses >= MAX_MISSES_IN_A_ROW) break
                    }
                }
                if (misses >= MAX_MISSES_IN_A_ROW) break
            }
        }
        log.w { "no trailers would play; ending" }
        NuvioToastController.show(getString(Res.string.showcase_no_trailers))
        ShowcaseController.stop("no trailers")
    }

    LaunchedEffect(shown?.source?.videoUrl) { reclaimFocus() }

    val current = shown
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
                when (event.key) {
                    Key.Enter, Key.NumPadEnter, Key.ButtonA, Key.DirectionCenter -> {
                        val subject = shown?.subject
                        ShowcaseController.stop(ShowcaseController.STOP_OPENED_DETAILS)
                        if (subject != null) onOpenDetails(subject.type, subject.id)
                    }
                    else -> ShowcaseController.stop("key")
                }
                true
            },
    ) {
        if (current != null) {
            if (!surfaceReady) {
                val artwork = current.subject.banner ?: current.subject.poster
                if (!artwork.isNullOrBlank()) {
                    NuvioAsyncImage(
                        model = artwork,
                        contentDescription = current.subject.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
            HomeHeroTrailerSurface(
                sourceUrl = current.source.videoUrl,
                sourceAudioUrl = current.source.audioUrl,
                sourceHeaders = current.source.headers,
                playWhenReady = true,
                muted = !settings.showcaseSound,
                volume = 100,
                backgroundColor = Color.Black,
                logoUrl = current.subject.logo,
                title = current.subject.name,
                meta = current.subject.showcaseMetaLine(),
                description = "",
                modifier = Modifier.fillMaxSize(),
                navDismissEdge = "none",
                onReady = {
                    surfaceReady = true
                    becameReady = true
                },
                onEnded = { finishCurrent() },
                onError = {
                    val fallback = current.source.fallback
                    if (fallback != null) {
                        log.i { "playback error for ${current.subject.type}:${current.subject.id}, trying its fallback stream" }
                        shown = ShowcaseItem(current.subject, fallback)
                    } else {
                        finishCurrent()
                    }
                },
                onSurfaceDisposed = { reclaimFocus() },
                normalizeAudio = true,
                revealDelayFrames = 0,
            )
        } else {
            CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.align(Alignment.Center),
            )
        }
        AnimatedVisibility(
            visible = showHint,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 32.dp),
        ) {
            Text(
                text = stringResource(Res.string.showcase_hint),
                style = MaterialTheme.typography.labelLarge,
                color = Color.White.copy(alpha = 0.85f),
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(50))
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            )
        }
    }
}

private fun MetaPreview.showcaseMetaLine(): String =
    listOfNotNull(
        genres.firstOrNull()?.takeIf(String::isNotBlank),
        releaseInfo?.trim()?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) },
    ).joinToString("   •   ")
