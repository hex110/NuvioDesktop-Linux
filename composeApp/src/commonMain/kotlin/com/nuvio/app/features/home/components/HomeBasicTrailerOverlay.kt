package com.nuvio.app.features.home.components

import com.nuvio.app.core.ui.LocalScreenCovered
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import co.touchlab.kermit.Logger
import com.nuvio.app.core.format.formatReleaseDateForDisplay
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.features.details.HeroTrailerAudioState
import com.nuvio.app.features.details.formatRuntimeForDisplay
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.trailer.HeroTrailerMetadataService
import com.nuvio.app.features.trailer.TrailerPlaybackSource
import com.nuvio.app.features.trailer.isHlsManifestStream
import com.nuvio.app.features.trailer.resolveNextTrailerSourceAfterError
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update

private val log = Logger.withTag("HomeBasicTrailer")

/**
 * Whether a poster's hover preview card is open. Basic's hero auto-play holds while one is: it fired its full-screen
 * trailer under a card that was opening (or playing its own trailer), which then stood down for it (Dec 7). A counter,
 * as one card can open while the last is still closing.
 */
internal object HomeHoverPreviewState {
    private val openCountFlow = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** How many cards are open; more than zero means one is. */
    val openCount: kotlinx.coroutines.flow.StateFlow<Int> = openCountFlow

    fun cardOpened() = openCountFlow.update { it + 1 }
    fun cardClosed() = openCountFlow.update { (it - 1).coerceAtLeast(0) }
}

/**
 * Basic mode's hero trailer, hosted by the home screen rather than by the hero.
 *
 * The hero cannot host it. In Basic it is an item inside the rows list, so Compose recycles it the
 * moment it scrolls out of view — see [HomeHeroTrailerSurface]'s `onSurfaceDisposed`, which exists
 * because of exactly that. A trailer parented there dies when the user scrolls, and can only be
 * *started* while the hero happens to be on screen, which is the opposite of what this is for: the
 * point is to scroll down to your rows, point at something, and play its trailer.
 *
 * So this sits outside the list, always composed while Basic is the display mode, and plays
 * whatever a [HomeHeroTrailerRequest] names. It is full screen because there is nowhere else for it
 * to go — the hero it would otherwise occupy is somewhere up the list.
 *
 * [heroItem] is what the hero is currently showing, used for a request that names nothing (T with
 * the pointer off the rows) and as the subject of auto-play. Auto-play deliberately stays about the
 * hero and only while [heroOnScreen]: a full-screen video that starts on its own while the user is
 * reading a row three screens down is an ambush, not a feature.
 */
@Composable
internal fun HomeBasicTrailerOverlay(
    enabled: Boolean,
    heroItem: MetaPreview?,
    heroOnScreen: Boolean,
    onDismissed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playerSettings by PlayerSettingsRepository.uiState.collectAsState()
    val homeActive by HomeHeroTrailerGate.homeActive.collectAsState()
    val request by HomeHeroTrailerManualTrigger.requests.collectAsState(initial = null)
    val muted by HeroTrailerAudioState.muted.collectAsState()
    val volume by HeroTrailerAudioState.volume.collectAsState()
    val hoverCardOpen = HomeHoverPreviewState.openCount.collectAsState().value > 0

    var subject by remember { mutableStateOf<MetaPreview?>(null) }
    var source by remember { mutableStateOf<TrailerPlaybackSource?>(null) }
    var playing by remember { mutableStateOf(false) }
    var surfaceReady by remember { mutableStateOf(false) }
    var errorToken by remember { mutableIntStateOf(0) }
    var freshSessionTried by remember { mutableStateOf(false) }
    // The hero title auto-play has already had its turn at, so dismissing a trailer does not simply
    // arm the same timer to start it again a few seconds later.
    var autoplaySpentKey by remember { mutableStateOf<String?>(null) }

    val heroKey = heroItem?.let { "${it.type}:${it.id}" }

    fun stop() {
        playing = false
        surfaceReady = false
        errorToken = 0
        freshSessionTried = false
        source = null
        subject = null
    }

    // Announce that a targeted request has somewhere to land, so the hover preview knows whether to
    // offer its trailer button.
    // Home stays composed under pushed screens; a trailer playing when one opens is put away, as
    // it was when leaving Home disposed it, and a covered Home is no place for a request to land.
    val covered = LocalScreenCovered.current
    val hosting = enabled && !covered
    DisposableEffect(hosting) {
        if (hosting) HomeHeroTrailerManualTrigger.addTargetedHost()
        onDispose { if (hosting) HomeHeroTrailerManualTrigger.removeTargetedHost() }
    }

    LaunchedEffect(enabled, covered) {
        if (!enabled || covered) stop()
    }

    // Nuvio minimised, hidden to the tray or behind another app: the full-screen trailer is put away, as the
    // Adaptive hero's is (its reset effect keys on homeActive). Auto-play counts its delay again once Nuvio is back.
    LaunchedEffect(homeActive) {
        if (!homeActive && playing) {
            log.i { "stopping: Home is not in front" }
            stop()
            onDismissed()
        }
    }

    // Publishes "a trailer is showing" for the Escape mapping and the hover preview's stand-down.
    LaunchedEffect(playing, enabled) {
        if (enabled) {
            HomeHeroTrailerManualTrigger.setActive(playing)
            HomeHeroTrailerManualTrigger.setOnScreen(playing)
        }
    }
    DisposableEffect(enabled) {
        onDispose {
            if (enabled) {
                HomeHeroTrailerManualTrigger.setActive(false)
                HomeHeroTrailerManualTrigger.setOnScreen(false)
            }
        }
    }

    LaunchedEffect(request?.token, enabled) {
        val pending = request ?: return@LaunchedEffect
        if (!enabled || !homeActive) return@LaunchedEffect
        // Toggle: the same input that starts a trailer puts it away.
        if (playing) {
            log.i { "dismissing on request ${pending.token}" }
            stop()
            onDismissed()
            return@LaunchedEffect
        }
        val target = pending.item ?: heroItem ?: return@LaunchedEffect
        if (target.type == "collection") return@LaunchedEffect
        log.i { "resolving ${target.type}:${target.id} (${target.name})" }
        val resolved = HeroTrailerMetadataService.resolve(target.type, target.id)
        if (resolved == null) {
            log.i { "no trailer available for ${target.type}:${target.id}" }
            return@LaunchedEffect
        }
        subject = target
        source = resolved
        surfaceReady = false
        errorToken = 0
        freshSessionTried = false
        playing = true
    }

    LaunchedEffect(
        enabled,
        heroKey,
        heroOnScreen,
        homeActive,
        hoverCardOpen,
        playerSettings.heroTvTrailerEnabled,
        playerSettings.heroTvTrailerDelaySeconds,
    ) {
        if (!enabled || !playerSettings.heroTvTrailerEnabled) return@LaunchedEffect
        if (!homeActive || !heroOnScreen || playing) return@LaunchedEffect
        // Holds while a hover card is open (HomeHoverPreviewState); its delay starts over once the card closes.
        if (hoverCardOpen) return@LaunchedEffect
        val item = heroItem ?: return@LaunchedEffect
        if (item.type == "collection") return@LaunchedEffect
        if (autoplaySpentKey == heroKey) return@LaunchedEffect
        HomeHeroTrailerGate.startupGraceRemainingMillis().let { grace -> if (grace > 0L) delay(grace) }
        delay(playerSettings.heroTvTrailerDelaySeconds.coerceAtLeast(0) * 1_000L)
        if (playing) return@LaunchedEffect
        autoplaySpentKey = heroKey
        val resolved = HeroTrailerMetadataService.resolve(item.type, item.id) ?: return@LaunchedEffect
        subject = item
        source = resolved
        surfaceReady = false
        errorToken = 0
        freshSessionTried = false
        playing = true
    }

    LaunchedEffect(errorToken) {
        if (errorToken == 0) return@LaunchedEffect
        val failedSubject = subject ?: return@LaunchedEffect
        val failedSource = source ?: return@LaunchedEffect
        val recovery = resolveNextTrailerSourceAfterError(
            failedSource = failedSource,
            triedFreshSession = freshSessionTried,
        ) { refused ->
            HeroTrailerMetadataService.replaceRefused(failedSubject.type, failedSubject.id, refused)
        }
        if (recovery != null) {
            freshSessionTried = recovery.triedFreshSession
            val how = when {
                recovery.usedFreshSession -> "fresh session"
                recovery.nextSource.isHlsManifestStream() -> "HLS fallback"
                else -> "fallback"
            }
            log.i { "retrying ${failedSubject.type}:${failedSubject.id} ($how)" }
            source = recovery.nextSource
            surfaceReady = false
        } else {
            log.i { "exhausted trailer fallbacks for ${failedSubject.type}:${failedSubject.id}" }
            HeroTrailerMetadataService.invalidate(failedSubject.type, failedSubject.id)
            stop()
            onDismissed()
        }
    }

    val activeSubject = subject
    val activeSource = source
    if (!enabled || covered || !playing || activeSubject == null || activeSource == null) return

    Box(modifier = modifier.fillMaxSize().background(Color.Black)) {
        // The surface stays 1px until its first frame, so without this the window would show
        // whatever was behind it — in Basic that is the hero, i.e. a different title's artwork.
        if (!surfaceReady) {
            val artwork = activeSubject.banner ?: activeSubject.poster
            if (!artwork.isNullOrBlank()) {
                NuvioAsyncImage(
                    model = artwork,
                    contentDescription = activeSubject.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }

        HomeHeroTrailerSurface(
            sourceUrl = activeSource.videoUrl,
            sourceAudioUrl = activeSource.audioUrl,
            sourceHeaders = activeSource.headers, // fork:trailer-signed-in
            playWhenReady = playing,
            muted = muted,
            volume = volume,
            backgroundColor = Color.Black,
            logoUrl = activeSubject.logo,
            title = activeSubject.name,
            meta = activeSubject.trailerMetaLine(),
            description = activeSubject.description
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                .orEmpty(),
            modifier = Modifier.fillMaxSize(),
            // Nobody navigates during a full-screen trailer, so no edge band steals it away.
            navDismissEdge = "none",
            onReady = { surfaceReady = true },
            onEnded = {
                stop()
                onDismissed()
            },
            onError = {
                log.i { "playback error for ${activeSubject.type}:${activeSubject.id}" }
                surfaceReady = false
                errorToken += 1
            },
            onVolumeChange = { HeroTrailerAudioState.setVolume(it) },
            onSurfaceDisposed = onDismissed,
        )
    }
}

/** The subject's own genre/year/runtime line — never the hero's, which is a different title. */
private fun MetaPreview.trailerMetaLine(): String =
    buildList {
        genres.firstOrNull()?.takeIf(String::isNotBlank)?.let(::add)
        releaseInfo?.takeIf(String::isNotBlank)
            ?.let(::formatReleaseDateForDisplay)?.takeIf(String::isNotBlank)?.let(::add)
        formatRuntimeForDisplay(runtime)?.takeIf(String::isNotBlank)?.let(::add)
    }.joinToString("   •   ")
