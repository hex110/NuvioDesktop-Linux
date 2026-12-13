package com.nuvio.app.features.home.components

import com.nuvio.app.core.ui.LocalScreenCovered
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import com.nuvio.app.core.ui.nuvioGlassHoverSheen
import com.nuvio.app.core.ui.smoothBorder
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.format.formatReleaseDateForDisplay
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.NuvioPosterWatchedOverlay
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.PosterZoomOverlayCoordinator
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.secondaryClick
import com.nuvio.app.features.details.components.DetailIconAction
import com.nuvio.app.features.home.COLLECTION_HERO_TYPE
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.playlist.isPlaylistPreview
import com.nuvio.app.features.home.hoverPreviewEnabledFor
import com.nuvio.app.features.home.hoverPreviewTrailerActive
import com.nuvio.app.features.home.randomPlayCategoryOrNull
import com.nuvio.app.features.home.resolveFocusedHeroItem
import com.nuvio.app.features.locallibrary.isLocalLibraryId
import com.nuvio.app.features.details.HeroTrailerAudioState
import com.nuvio.app.features.trailer.HeroTrailerMetadataService
import com.nuvio.app.features.trailer.TrailerPlaybackSource
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.library.toLibraryItem
import com.nuvio.app.features.watching.application.WatchingActions
import com.nuvio.app.isDesktop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.hero_add_to_library
import nuvio.composeapp.generated.resources.hero_mark_unwatched
import nuvio.composeapp.generated.resources.hero_mark_watched
import nuvio.composeapp.generated.resources.hero_play_trailer
import nuvio.composeapp.generated.resources.hero_remove_from_library
import nuvio.composeapp.generated.resources.home_view_details
import nuvio.composeapp.generated.resources.poster_logo_content_description
import org.jetbrains.compose.resources.stringResource

private const val HoverPreviewOpenDelayMillis = 2_000L
/** How long the pointer rests on a poster before its card trailer is looked up (half the card's open delay). */
private const val HoverTrailerPrefetchDwellMillis = 1_000L
/** Likewise before a missing description or logo is looked up; sooner, as the card only shows what it has on opening. */
private const val HoverDetailsDwellMillis = 400L
private const val HoverPreviewCloseDelayMillis = 120L
private const val HoverPreviewEnterDurationMillis = 260
private const val HoverPreviewExitDurationMillis = 170
private val HoverPreviewWidth = 420.dp
/** How far the card reaches past its poster on each side; also hides the highlighted poster's 4% enlarge. */
private val HoverPreviewOverlap = NuvioTokens.Space.s24
private val HoverPreviewEdgeMargin = NuvioTokens.Space.s16
private const val HoverPreviewPictureAspect = 16f / 9f
/** Roughly what the card's text and buttons take below its picture, with a four-line description. */
private val HoverPreviewTextHeight = 200.dp

/**
 * Whether the row this title came from left out the description or logo its hover card shows, and the metadata layer can
 * be asked for them: not for a folder, playlist, Random Play card or unidentified local file, which it knows nothing of.
 */
internal fun MetaPreview.hoverPreviewLacksDetails(): Boolean =
    (description.isNullOrBlank() || logo.isNullOrBlank()) &&
        type != COLLECTION_HERO_TYPE && !isPlaylistPreview() && randomPlayCategoryOrNull() == null &&
        !metadataId.isLocalLibraryId()

/** This title with only what its row left blank taken from [found]. */
internal fun MetaPreview.withHoverPreviewDetails(found: MetaPreview): MetaPreview = copy(
    description = description?.takeIf { it.isNotBlank() } ?: found.description,
    logo = logo?.takeIf { it.isNotBlank() } ?: found.logo,
    banner = banner?.takeIf { it.isNotBlank() } ?: found.banner,
    releaseInfo = releaseInfo?.takeIf { it.isNotBlank() } ?: found.releaseInfo,
    genres = genres.ifEmpty { found.genres },
)

/**
 * Fills the picture with a centred 16:9 area, cut off at the sides where the picture is taller than that. The trailer is
 * drawn into this rather than into the picture's own shape because the player's black-bar check measures a 16:9 frame.
 */
internal fun Modifier.coverAsWidePicture(): Modifier = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val wide = maxOf(width, (height * HoverPreviewPictureAspect).roundToInt())
    val placeable = measurable.measure(Constraints.fixed(wide, height))
    layout(width, height) { placeable.place((width - wide) / 2, 0) }
}

/**
 * The card's width and least height for the poster it opens over ([anchor], label included): it always covers the
 * whole poster, which a fixed 420 dp card left sticking out underneath at larger poster sizes. The card widens so that
 * a 16:9 picture takes up most of the extra height; HomePosterPreviewCard gives the picture any that is still left.
 */
internal fun hoverPreviewCardSize(anchor: DpSize, window: DpSize): DpSize {
    val maxHeight = window.height - HoverPreviewEdgeMargin * 2
    val height = min(anchor.height + HoverPreviewOverlap * 2, maxHeight)
    val widthForHeight = (height - HoverPreviewTextHeight) * HoverPreviewPictureAspect
    val maxWidth = min(
        window.width - HoverPreviewEdgeMargin * 2,
        (maxHeight - HoverPreviewTextHeight) * HoverPreviewPictureAspect,
    )
    val width = max(anchor.width + HoverPreviewOverlap * 2, widthForHeight)
    return DpSize(width = max(HoverPreviewWidth, min(width, maxWidth)), height = height)
}

/**
 * Wraps a poster card so that resting the pointer on it opens the preview card: backdrop, logo,
 * metadata line, description, and the three actions the poster's context menu would otherwise be
 * needed for.
 *
 * Availability is a display-mode question rather than a global one — see [hoverPreviewEnabledFor].
 * Wherever it is off, and on every non-desktop target, this is a pass-through that installs no
 * pointer handling at all.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun HomePosterHoverPreview(
    item: MetaPreview,
    isWatched: Boolean,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    if (!isDesktop) {
        content(modifier)
        return
    }

    val homeSettings by remember {
        HomeCatalogSettingsRepository.snapshot()
        HomeCatalogSettingsRepository.uiState
    }.collectAsStateWithLifecycle()

    if (!homeSettings.hoverPreviewEnabledFor()) {
        content(modifier)
        return
    }

    // The zoom overlay is invoked by right-clicking the very card this preview anchors to, so
    // without standing down here the preview would float over the zoomed poster it came from.
    if (PosterZoomOverlayCoordinator.isVisible) {
        content(modifier)
        return
    }

    // Same reasoning for a playing hero trailer, which in Basic fills the window: the preview is a
    // Popup and would otherwise sit on top of the video its own button just started.
    val heroTrailerShowing by HomeHeroTrailerManualTrigger.active.collectAsStateWithLifecycle()
    if (heroTrailerShowing) {
        content(modifier)
        return
    }

    val anchorInteractionSource = remember { MutableInteractionSource() }
    val previewInteractionSource = remember { MutableInteractionSource() }
    val anchorHovered by anchorInteractionSource.collectIsHoveredAsState()
    val previewHovered by previewInteractionSource.collectIsHoveredAsState()
    var previewVisible by remember(item.type, item.id) { mutableStateOf(false) }
    var popupMounted by remember(item.type, item.id) { mutableStateOf(false) }
    var previewDismissedByScroll by remember(item.type, item.id) { mutableStateOf(false) }
    // The item with its missing details filled in, once they are found; and the one the open card shows, settled as it
    // opens so that a late answer never changes a card being read (it is used the next time the card opens).
    var detailedItem by remember(item) { mutableStateOf<MetaPreview?>(null) }
    var cardItem by remember(item.type, item.id) { mutableStateOf(item) }

    // Basic's "Play trailer in hover preview": the card's picture plays the title's trailer while it is open, drawn as
    // part of the card (HomePosterHoverTrailerSurface), so the card's own hover and clicks cover it too.
    // Not while Nuvio is behind another app or minimised (HomeHeroTrailerGate.hoverCardActive): a card left open on
    // alt-tab would otherwise play to nobody.
    val pageInFront by HomeHeroTrailerGate.hoverCardActive.collectAsStateWithLifecycle()
    val trailerEnabled = homeSettings.hoverPreviewTrailerActive() && pageInFront &&
        item.type != "collection" && !item.isPlaylistPreview()
    var trailerSource by remember(item.type, item.id) { mutableStateOf<TrailerPlaybackSource?>(null) }
    var trailerFinished by remember(item.type, item.id) { mutableStateOf(false) }
    // Bumped by the card's trailer button: plays it again from the start, in the card.
    var trailerPlayKey by remember(item.type, item.id) { mutableIntStateOf(0) }
    val trailerMounted = trailerEnabled && trailerSource != null && !trailerFinished
    val hoverTrailerMuted by HeroTrailerAudioState.muted.collectAsStateWithLifecycle()
    val hoverTrailerVolume by HeroTrailerAudioState.volume.collectAsStateWithLifecycle()

    // Looked up as the card opens (the 2 s hover has already shown intent), and forgotten when it closes, so the
    // next opening plays it from the start. Also tells Basic's full-screen trailer to hold its auto-play meanwhile.
    LaunchedEffect(popupMounted, trailerEnabled, trailerPlayKey) {
        trailerSource = null
        trailerFinished = false
        if (!popupMounted || !trailerEnabled) return@LaunchedEffect
        // A stream sized for the card, not the hero's 1440p/4K (see resolve's maxShortSide).
        val resolved = HeroTrailerMetadataService.resolve(
            item.type,
            item.id,
            maxShortSide = HeroTrailerMetadataService.HOVER_CARD_TRAILER_MAX_SHORT_SIDE,
        )
        if (resolved == null) trailerFinished = true else trailerSource = resolved
    }
    DisposableEffect(popupMounted) {
        if (popupMounted) HomeHoverPreviewState.cardOpened()
        onDispose { if (popupMounted) HomeHoverPreviewState.cardClosed() }
    }
    val actionScope = rememberCoroutineScope()
    val libraryItem = remember(item) { item.toLibraryItem(savedAtEpochMs = 0L) }

    // Derived from the library's own state rather than latched when the card opens: a remote
    // library provider applies the change asynchronously, so a latched value would leave the
    // button on its pre-toggle label until the card was reopened.
    val libraryState by LibraryRepository.uiState.collectAsStateWithLifecycle()
    val previewIsSaved = remember(libraryState, item.id, item.type) {
        LibraryRepository.isSaved(item.id, item.type)
    }

    val density = LocalDensity.current
    val positionProvider = remember(density) {
        HomePosterPreviewPositionProvider(
            edgeMarginPx = with(density) { HoverPreviewEdgeMargin.roundToPx() },
            topOverlapPx = with(density) { HoverPreviewOverlap.roundToPx() },
        )
    }
    // Read only once the card is mounted, so a poster being measured recomposes nothing.
    var anchorSize by remember { mutableStateOf(IntSize.Zero) }

    // Home staying composed under a pushed screen: put the preview away as that screen opens, as
    // leaving used to by disposing it, and wait for a fresh hover after.
    val screenCovered = LocalScreenCovered.current
    LaunchedEffect(screenCovered) {
        if (!screenCovered) return@LaunchedEffect
        previewVisible = false
        popupMounted = false
        previewDismissedByScroll = true
    }

    val latestItem by rememberUpdatedState(item)
    LaunchedEffect(anchorHovered, previewHovered, previewDismissedByScroll) {
        if (previewDismissedByScroll) {
            if (!anchorHovered && !previewHovered) {
                previewDismissedByScroll = false
            }
            return@LaunchedEffect
        }
        if (anchorHovered || previewHovered) {
            if (!popupMounted) {
                delay(HoverPreviewOpenDelayMillis)
                cardItem = detailedItem ?: latestItem
                popupMounted = true
                withFrameNanos { }
            }
            previewVisible = true
        } else if (popupMounted) {
            delay(HoverPreviewCloseDelayMillis)
            previewVisible = false
            delay(HoverPreviewExitDurationMillis.toLong())
            popupMounted = false
        }
    }

    // The hero's own lookup, so a title Home has already shown or warmed up answers from the cache. A request the card
    // opens ahead of still finishes (MetaDetailsRepository runs it in its own scope) and is there for the next hover.
    LaunchedEffect(anchorHovered, item) {
        if (!anchorHovered || popupMounted || detailedItem != null || !item.hoverPreviewLacksDetails()) {
            return@LaunchedEffect
        }
        delay(HoverDetailsDwellMillis)
        val found = try {
            resolveFocusedHeroItem(item, normalHomeMode = true, tvdbForShows = false).first
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return@LaunchedEffect
        }
        detailedItem = item.withHoverPreviewDetails(found)
    }

    // The trailer's lookup starts while the card is still waiting to open, once the pointer has settled on the poster
    // (not for every poster swept past), so it is ready, or nearly, when the card opens; the card's own resolve joins
    // it (HeroTrailerMetadataService shares one request per title). It runs on even if the pointer moves away.
    LaunchedEffect(anchorHovered, trailerEnabled) {
        if (!anchorHovered || !trailerEnabled || popupMounted) return@LaunchedEffect
        delay(HoverTrailerPrefetchDwellMillis)
        HeroTrailerMetadataService.resolve(
            item.type,
            item.id,
            maxShortSide = HeroTrailerMetadataService.HOVER_CARD_TRAILER_MAX_SHORT_SIDE,
        )
    }

    val onWatchedClick = remember(item) {
        {
            actionScope.launch {
                WatchingActions.togglePosterWatched(item, origin = "home hover preview")
            }
            Unit
        }
    }
    val onSaveClick = remember(libraryItem) {
        {
            LibraryRepository.toggleSaved(libraryItem)
        }
    }
    // Offered only while a hero has actually announced it will play a trailer for a title it is not
    // showing — today that is Basic's home hero. On a catalog grid, in Collections, or in any mode
    // whose hero already follows focus, nothing would accept the request and the button would be
    // one that visibly does nothing.
    val trailerActionAvailable by HomeHeroTrailerManualTrigger.acceptsTargetedRequests
        .collectAsStateWithLifecycle()
    val onTrailerClick = remember(item) {
        {
            HomeHeroTrailerManualTrigger.trigger(item)
        }
    }
    // With the card's own trailer on, the button plays it here, from the start, instead of full screen.
    val onCardTrailerClick: () -> Unit = {
        trailerPlayKey += 1
    }
    val trailerButton: (() -> Unit)? = when {
        trailerEnabled -> onCardTrailerClick
        trailerActionAvailable -> onTrailerClick
        else -> null
    }
    val trailerActionScope = rememberCoroutineScope()

    Box(modifier = modifier.onSizeChanged { anchorSize = it }) {
        content(Modifier.hoverable(anchorInteractionSource))

        // A popup is its own layer: Home staying composed under a pushed screen does not hide it.
        if (popupMounted && !screenCovered) {
            val windowSize = LocalWindowInfo.current.containerSize
            val cardSize = with(density) {
                hoverPreviewCardSize(
                    anchor = DpSize(anchorSize.width.toDp(), anchorSize.height.toDp()),
                    window = DpSize(windowSize.width.toDp(), windowSize.height.toDp()),
                )
            }
            Popup(
                popupPositionProvider = positionProvider,
                properties = PopupProperties(focusable = false),
            ) {
                AnimatedVisibility(
                    visible = previewVisible,
                    enter = fadeIn(
                        animationSpec = tween(
                            durationMillis = HoverPreviewEnterDurationMillis,
                            easing = NuvioTokens.Motion.decelerate,
                        ),
                    ) + scaleIn(
                        animationSpec = tween(
                            durationMillis = HoverPreviewEnterDurationMillis,
                            easing = NuvioTokens.Motion.emphasized,
                        ),
                        initialScale = 0.9f,
                    ) + slideInVertically(
                        animationSpec = tween(
                            durationMillis = HoverPreviewEnterDurationMillis,
                            easing = NuvioTokens.Motion.decelerate,
                        ),
                        initialOffsetY = { height -> height / 18 },
                    ),
                    exit = fadeOut(
                        animationSpec = tween(HoverPreviewExitDurationMillis),
                    ) + scaleOut(
                        animationSpec = tween(HoverPreviewExitDurationMillis),
                        targetScale = 0.97f,
                    ) + slideOutVertically(
                        animationSpec = tween(HoverPreviewExitDurationMillis),
                        targetOffsetY = { height -> height / 32 },
                    ),
                ) {
                    val dismissByScroll = {
                        previewDismissedByScroll = true
                        previewVisible = false
                        popupMounted = false
                    }
                    HomePosterPreviewCard(
                        item = cardItem,
                        cardSize = cardSize,
                        isWatched = isWatched,
                        isSaved = previewIsSaved,
                        onTrailerClick = trailerButton,
                        pictureTrailer = trailerSource?.takeIf { trailerMounted }?.let { source ->
                            {
                                // Keyed so the button's replay starts a fresh player even for the same source.
                                androidx.compose.runtime.key(trailerPlayKey) {
                                    HomePosterHoverTrailerSurface(
                                        source = source,
                                        muted = hoverTrailerMuted,
                                        volume = hoverTrailerVolume,
                                        modifier = Modifier.fillMaxSize().coverAsWidePicture(),
                                        onRefused = { refused ->
                                            HeroTrailerMetadataService.replaceRefused(
                                                item.type,
                                                item.id,
                                                refused,
                                                maxShortSide = HeroTrailerMetadataService.HOVER_CARD_TRAILER_MAX_SHORT_SIDE,
                                            )
                                        },
                                        onFinished = { failed ->
                                            trailerFinished = true
                                            // Its googlevideo URLs may be dead: the next opening resolves afresh.
                                            if (failed) {
                                                trailerActionScope.launch {
                                                    HeroTrailerMetadataService.invalidate(item.type, item.id)
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        },
                        modifier = Modifier
                            .hoverable(previewInteractionSource)
                            // A scroll under the card means the user has moved on: the row slides
                            // out from behind a preview still anchored to a poster that is no
                            // longer where the pointer is.
                            .onPointerEvent(PointerEventType.Scroll) { dismissByScroll() },
                        onClick = onClick,
                        onLongClick = onLongClick,
                        onWatchedClick = onWatchedClick,
                        onSaveClick = onSaveClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomePosterPreviewCard(
    item: MetaPreview,
    /** Width, and the height it is at least: see [hoverPreviewCardSize]. */
    cardSize: DpSize,
    isWatched: Boolean,
    isSaved: Boolean,
    onTrailerClick: (() -> Unit)?,
    /** The hover trailer, drawn over the artwork and under the fade, logo and watched mark. */
    pictureTrailer: (@Composable () -> Unit)?,
    modifier: Modifier,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    onWatchedClick: () -> Unit,
    onSaveClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val shape = RoundedCornerShape(NuvioTokens.Radius.xl)
    val previewBackground = tokens.colors.background
    val clickInteractionSource = remember { MutableInteractionSource() }
    var logoLoadError by remember(item.type, item.id, item.logo) { mutableStateOf(false) }
    val logoUrl = item.logo?.takeIf { it.isNotBlank() && !logoLoadError }

    Layout(
        modifier = modifier
            .width(cardSize.width)
            .shadow(tokens.elevation.overlay, shape)
            .smoothBorder(tokens.borders.hairline, tokens.colors.borderStrong, shape)
            .nuvioGlassHoverSheen(cornerRadius = NuvioTokens.Radius.xl, peakAlpha = 0.18f)
            .clip(shape)
            .background(previewBackground)
            .clickable(
                interactionSource = clickInteractionSource,
                indication = null,
                enabled = onClick != null,
            ) {
                onClick?.invoke()
            }
            .secondaryClick(onLongClick),
        content = {
            Box(
                modifier = Modifier
                    .clipToBounds()
                    .background(tokens.colors.surface),
            ) {
                val artworkUrl = item.banner ?: item.poster
                if (!artworkUrl.isNullOrBlank()) {
                    NuvioAsyncImage(
                        model = artworkUrl,
                        contentDescription = item.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }

                pictureTrailer?.invoke()

                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0f to Color.Transparent,
                                    0.58f to previewBackground.copy(alpha = 0.08f),
                                    1f to previewBackground.copy(alpha = 0.94f),
                                ),
                            ),
                        ),
                )

                if (logoUrl != null) {
                    NuvioAsyncImage(
                        model = logoUrl,
                        contentDescription = stringResource(Res.string.poster_logo_content_description, item.name),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = NuvioTokens.Space.s18, bottom = NuvioTokens.Space.s14)
                            .width(180.dp)
                            .height(52.dp),
                        alignment = Alignment.CenterStart,
                        contentScale = ContentScale.Fit,
                        clipToBounds = false,
                        onError = { logoLoadError = true },
                    )
                } else {
                    Text(
                        text = item.name,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(horizontal = NuvioTokens.Space.s18, vertical = NuvioTokens.Space.s16),
                        style = MaterialTheme.typography.headlineLarge,
                        color = tokens.colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                NuvioPosterWatchedOverlay(
                    isWatched = isWatched,
                    padding = NuvioTokens.Space.s10,
                )
            }

            Column(
                modifier = Modifier.padding(
                    start = NuvioTokens.Space.s18,
                    top = NuvioTokens.Space.s14,
                    end = NuvioTokens.Space.s18,
                    bottom = NuvioTokens.Space.s18,
                ),
                verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s10),
            ) {
                Text(
                    text = item.previewMetadataLine(),
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                item.genres
                    .take(3)
                    .joinToString(" • ")
                    .takeIf { it.isNotBlank() }
                    ?.let { genres ->
                        Text(
                            text = genres,
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                item.description?.takeIf { it.isNotBlank() }?.let { description ->
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textPrimary,
                        // The extra line fits in the height a card grown past its usual size has anyway.
                        maxLines = if (cardSize.width > HoverPreviewWidth) 4 else 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (onClick != null) {
                    Spacer(modifier = Modifier.height(NuvioTokens.Space.s2))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s10),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val ctaInteraction = remember { MutableInteractionSource() }
                        val ctaPressed by ctaInteraction.collectIsPressedAsState()
                        val ctaScale by androidx.compose.animation.core.animateFloatAsState(
                            targetValue = if (ctaPressed) 0.975f else 1f,
                            animationSpec = androidx.compose.animation.core.spring(
                                dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
                                stiffness = androidx.compose.animation.core.Spring.StiffnessHigh,
                            ),
                            label = "hover_preview_cta_scale",
                        )
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .height(NuvioTokens.Space.s40)
                                .graphicsLayer {
                                    scaleX = ctaScale
                                    scaleY = ctaScale
                                },
                            color = tokens.colors.accent,
                            contentColor = tokens.colors.onAccent,
                            shape = tokens.shapes.button,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable(
                                        interactionSource = ctaInteraction,
                                        indication = androidx.compose.foundation.LocalIndication.current,
                                        onClick = onClick,
                                    )
                                    .padding(horizontal = NuvioTokens.Space.s16),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(Res.string.home_view_details),
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                )
                                Spacer(modifier = Modifier.width(NuvioTokens.Space.s8))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                    contentDescription = null,
                                    modifier = Modifier.size(NuvioTokens.Icon.sm),
                                )
                            }
                        }

                        onTrailerClick?.let { playTrailer ->
                            DetailIconAction(
                                label = stringResource(Res.string.hero_play_trailer),
                                icon = Icons.Default.Movie,
                                active = false,
                                onClick = playTrailer,
                                size = NuvioTokens.Space.s40,
                            )
                        }

                        DetailIconAction(
                            label = if (isWatched) {
                                stringResource(Res.string.hero_mark_unwatched)
                            } else {
                                stringResource(Res.string.hero_mark_watched)
                            },
                            icon = if (isWatched) {
                                Icons.Default.CheckCircle
                            } else {
                                Icons.Default.CheckCircleOutline
                            },
                            active = isWatched,
                            onClick = onWatchedClick,
                            size = NuvioTokens.Space.s40,
                        )

                        DetailIconAction(
                            label = if (isSaved) {
                                stringResource(Res.string.hero_remove_from_library)
                            } else {
                                stringResource(Res.string.hero_add_to_library)
                            },
                            icon = if (isSaved) Icons.Default.Check else Icons.Default.Add,
                            active = isSaved,
                            onClick = onSaveClick,
                            size = NuvioTokens.Space.s40,
                        )
                    }
                }
            }
        },
    ) { (picture, text), constraints ->
        // The text takes what it needs and the picture the rest, so a title with no description gets a taller picture
        // instead of an empty block.
        val width = constraints.maxWidth
        val textPlaceable = text.measure(Constraints(minWidth = width, maxWidth = width))
        val pictureHeight = maxOf(
            (width / HoverPreviewPictureAspect).roundToInt(),
            cardSize.height.roundToPx() - textPlaceable.height,
        )
        val picturePlaceable = picture.measure(Constraints.fixed(width, pictureHeight))
        layout(width, pictureHeight + textPlaceable.height) {
            picturePlaceable.place(0, 0)
            textPlaceable.place(0, pictureHeight)
        }
    }
}

private fun MetaPreview.previewMetadataLine(): String =
    buildList {
        if (!isPlaylistPreview()) add(type.replaceFirstChar(Char::uppercase))
        releaseInfo
            ?.takeIf { it.isNotBlank() }
            ?.let(::formatReleaseDateForDisplay)
            ?.takeIf { it.isNotBlank() }
            ?.let(::add)
        imdbRating
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let { add("IMDb $it") }
    }.joinToString(" • ")

/**
 * One axis of the card's position: [preferred], kept [margin] inside the window. Over a poster that itself runs into
 * that margin or off the window (Home's last visible row), the card goes to the edge with it, or a strip of the poster
 * would show beside the card.
 */
internal fun hoverPreviewOffset(
    preferred: Int,
    cardLength: Int,
    anchorStart: Int,
    anchorEnd: Int,
    windowLength: Int,
    margin: Int,
): Int {
    val first = anchorStart.coerceIn(0, margin)
    val last = windowLength - (windowLength - anchorEnd).coerceIn(0, margin) - cardLength
    return preferred.coerceIn(first, last.coerceAtLeast(first))
}

private class HomePosterPreviewPositionProvider(
    private val edgeMarginPx: Int,
    private val topOverlapPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        return IntOffset(
            x = hoverPreviewOffset(
                preferred = anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2,
                cardLength = popupContentSize.width,
                anchorStart = anchorBounds.left,
                anchorEnd = anchorBounds.right,
                windowLength = windowSize.width,
                margin = edgeMarginPx,
            ),
            y = hoverPreviewOffset(
                preferred = anchorBounds.top - topOverlapPx,
                cardLength = popupContentSize.height,
                anchorStart = anchorBounds.top,
                anchorEnd = anchorBounds.bottom,
                windowLength = windowSize.height,
                margin = edgeMarginPx,
            ),
        )
    }
}
