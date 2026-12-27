package com.nuvio.app.core.ui

import coil3.ComponentRegistry
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.annotation.ExperimentalCoilApi
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.svg.SvgDecoder
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coil creates a default disk cache on Android only. On the JVM there is none unless one is built
 * here, so `diskCachePolicy(ENABLED)` alone enabled nothing — every image was re-fetched over the
 * network on a cold start, and animated collection art re-downloaded every time a card left the
 * viewport and came back (animated frames are not held in the memory cache the way a static bitmap
 * is, so scrolling away drops them entirely).
 */
/** The artwork disk cache; called once, by [ImageDiskCacheWarmup]. */
internal fun buildArtworkDiskCache(): DiskCache {
    val cacheDir = DesktopStorage.rootDir.resolve(IMAGE_CACHE_DIR_NAME)
    // Before the cache is opened, not after: the purge edits the journal directly, which is
    // only safe while Coil is not holding it.
    ImageDiskCachePurge.purgeCachedFailures(cacheDir)
    // After the purge, which works on the old single journal; once moved, this finds nothing to do.
    ImageCacheShardMigration.migrateIfNeeded(cacheDir)
    // Read once: Coil sizes a disk cache when it opens it, so a change applies on next launch.
    ImageCacheSettingsRepository.ensureLoaded()
    val totalBytes = ImageCacheSettingsRepository.settings.value.diskCacheGb * BytesPerGb
    val animatedBytes = (totalBytes * AnimatedImageCacheFraction).toLong()
    val animatedDir = DesktopStorage.rootDir.resolve(ANIMATED_IMAGE_CACHE_DIR_NAME)
    return PartitionedImageDiskCache(
        stills = ShardedImageDiskCache.build(cacheDir, totalBytes - animatedBytes),
        animated = CompactImageDiskCache(
            journalDir = animatedDir,
            entryDir = animatedDir,
            maxSize = animatedBytes.coerceAtLeast(1L),
        ),
    )
}

internal actual fun ImageLoader.Builder.configurePlatformImageLoader(): ImageLoader.Builder =
    memoryCache {
        StrongLruMemoryCache(
            initialMaxSize = memoryCacheBudgetBytes(),
            onStored = { ManagedBitmapPool.retainImage(it.image) },
            onEvicted = { ManagedBitmapPool.releaseImage(it.image) },
            onAccessed = { ManagedBitmapPool.touchImage(it.image) },
            isValueInvalid = { ManagedBitmapPool.isImageClosed(it.image) },
        )
            .let(::DesktopArtworkMemoryCache)
            .also(DesktopArtworkCaches::register)
            .also { HeroArtworkMemory.cache = it }
            .also { startArtworkBudgetObserver() }
    }.diskCache {
        // Usually already opened at launch by ImageDiskCacheWarmup; if not, this opens it here.
        ImageDiskCacheWarmup.install(::buildArtworkDiskCache)
        ImageDiskCacheWarmup.cache
    }.components { addDesktopArtworkComponents() }
        // Bound concurrent image decodes so fast scrolling through dozens of poster rows cannot
        // spin up 64 simultaneous Dispatchers.IO threads decoding full-res bitmaps in parallel.
        // Queued requests for scrolled-past rows cancel before touching disk or allocating pixels.
        .decoderCoroutineContext(DesktopArtworkDecodeDispatcher)
        // Per-image wait/fetch/decode timing for every load that leaves the memory cache; see the
        // listener for the log format and why it exists.
        .eventListenerFactory(ImageFetchTimingListener.Factory())

internal actual fun ComponentRegistry.Builder.addPlatformSvgDecoders() {
    // Takes only SVGs that contain an <image>; every other SVG still goes to SvgDecoder.
    add(SvgEmbeddedImageDecoder.Factory())
}

/**
 * The desktop fetch/decode chain, shared with the integration test that drives it against a real
 * HTTP server so the registration order below is what gets tested.
 */
@OptIn(ExperimentalCoilApi::class)
internal fun ComponentRegistry.Builder.addDesktopArtworkComponents() {
    // Order matters: factories are tried in registration order and the first non-null wins, and
    // Coil appends its own defaults after these. Animation is offered the source first; whatever
    // it declines falls to the high-quality still decoder, which would otherwise have gone to
    // Coil's own - the one that reduces with nearest-neighbour.
    add(GithubRawImageMapper)
    // First of all: a poster on a network share is refused before anything reads it (NTLM leak).
    add(NetworkShareImageGuard())
    // Outermost of the rest, so a background refresh starts after the request that asked for it is in memory.
    add(ImageRevalidationStartInterceptor())
    add(HeroBackdropPrefetchJoinInterceptor())
    add(DesktopArtworkSizeInterceptor())
    // Ahead of the network-facing interceptors: a URL the server already answered 400/404 for
    // fails at once instead of being requested again.
    add(ImageNotFoundInterceptor())
    // Retries outside the stale-copy fallback: a poster with a copy on disk falls back to it at once on a transient
    // failure, and only one with nothing to show is retried. The other way round, every background refresh that met a
    // restarting poster service was sent twice more before its stale copy was used (ImageCacheHeadersIntegrationTest).
    add(TransientImageErrorRetryInterceptor())
    // After the size interceptor, so a stale-copy retry keeps the memory key it was sized under.
    add(ImageStaleIfErrorInterceptor())
    // First of the decoders: a background refresh only writes the disk cache.
    add(BackgroundRevalidationDecoder.Factory())
    // SVG decoders MUST be registered inside this single components {} block: in Coil 3, a second
    // components {} call replaces the previous ComponentRegistry, which previously wiped out
    // SvgDecoder and sent .svg logos to HighQualityBitmapDecoder (Failed to Image::makeFromEncoded).
    addPlatformSvgDecoders()
    add(SvgDecoder.Factory())
    add(AnimatedSkiaImageDecoder.Factory())
    add(HighQualityBitmapDecoder.Factory())
    // Coil finds a Ktor fetcher through the JVM ServiceLoader on its own, but only ever with
    // `CacheStrategy.DEFAULT`. Registering one here — ahead of the service-loader entry, which
    // is appended after everything added explicitly — is the only way to choose the strategy.
    //
    // The concurrent-request strategy makes identical in-flight requests share one download; see
    // CoalescingRequestStrategy.
    //
    // Wrapped so the disk strategy can see which loader and request it is serving, which it needs
    // to start a background refresh of a stale entry (ImageBackgroundRevalidation).
    add(
        ScopedNetworkFetcherFactory(
            KtorNetworkFetcherFactory(
                cacheStrategy = { ImageDiskCacheStrategy },
                concurrentRequestStrategy = { SharedImageRequestCoalescing },
            ),
        ),
    )
}

/**
 * How many bytes of *decoded* artwork to keep in memory.
 *
 * Coil only sizes this sensibly on Android. Its non-Android default is 15% of
 * `totalAvailableMemoryBytes()`, and on this platform that function returns a hardcoded 512 MB
 * literal rather than anything about the machine — so leaving it unset gave every Windows user
 * exactly **76.8 MB**, whether they had 8 GB of RAM or 128 GB.
 *
 * Artwork is decoded close to its physical display size. Keep the established browsing budget
 * for smooth back-navigation; DesktopArtworkCaches temporarily lowers it while playback or a
 * hidden window makes most of the artwork inactive. The animation cache owns its frames itself.
 *
 * This is separate from, and much smaller than, the disk cache — that one holds compressed
 * bytes on disk, which is not the resource that runs out here.
 */
private val budgetObserverStarted = AtomicBoolean(false)

private fun startArtworkBudgetObserver() {
    if (!budgetObserverStarted.compareAndSet(false, true)) return
    CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
        combine(
            ImageCacheSettingsRepository.settings,
            HomeCatalogSettingsRepository.uiState,
        ) { cacheSettings, homeSettings ->
            Triple(
                cacheSettings.memoryUse,
                cacheSettings.backdropResolution.maxWidthPx,
                homeSettings.adaptiveHeroEnabled || homeSettings.tvModeEnabled,
            )
        }.distinctUntilChanged().collect { (memoryUse, maxWidthPx, focusFollowingHero) ->
            val budget = memoryCacheBudgetBytes(
                physicalRamBytes = physicalMemoryBytes() ?: (Runtime.getRuntime().maxMemory() * 4),
                memoryUse = memoryUse,
                displayPixels = largestDisplayPixels(),
                backdropMaxWidthPx = maxWidthPx,
                focusFollowingHero = focusFollowingHero,
            )
            DesktopArtworkCaches.updateBrowsingBudget(budget)
        }
    }
}

private fun isHomeHeroFocusFollowing(): Boolean {
    val home = HomeCatalogSettingsRepository.uiState.value
    return home.adaptiveHeroEnabled || home.tvModeEnabled
}

/**
 * How many hero-size backdrops to keep in memory at once.
 *
 * Adaptive and TV Mode follow focus across cards and prefetch neighbours, so they keep the full
 * [MemoryUse.largeArtworkEntries] cap (2 / 3 / 6). Basic mode never changes the Home hero on card
 * focus — and Home's own hero stays pinned while `KeptAliveLayer` holds Home — so caching several
 * closed Details backdrops buys nothing; Basic caps at 1 on Lean/Balanced (2 on Generous).
 */
internal fun effectiveLargeArtworkEntries(memoryUse: MemoryUse, focusFollowingHero: Boolean): Int {
    val configured = memoryUse.largeArtworkEntries.coerceAtLeast(0)
    if (focusFollowingHero) return configured
    val basicCap = if (memoryUse == MemoryUse.Generous) 2 else 1
    return minOf(configured, basicCap)
}

internal fun currentLargeArtworkEntriesCap(): Int =
    effectiveLargeArtworkEntries(
        memoryUse = ImageCacheSettingsRepository.settings.value.memoryUse,
        focusFollowingHero = isHomeHeroFocusFollowing(),
    )

private fun memoryCacheBudgetBytes(): Long {
    ImageCacheSettingsRepository.ensureLoaded()
    val settings = ImageCacheSettingsRepository.settings.value
    return memoryCacheBudgetBytes(
        physicalRamBytes = physicalMemoryBytes() ?: (Runtime.getRuntime().maxMemory() * 4),
        memoryUse = settings.memoryUse,
        displayPixels = largestDisplayPixels(),
        backdropMaxWidthPx = settings.backdropResolution.maxWidthPx,
        focusFollowingHero = isHomeHeroFocusFollowing(),
    )
}

/**
 * The poster share (0.4% of RAM, floored at 24 MB and capped by [MemoryUse.posterCacheMb]:
 * 32 / 48 / 96 MB for Lean / Balanced / Generous) plus room for the active hero-size entries
 * ([effectiveLargeArtworkEntries]), capped by [backdropMaxWidthPx] when Backdrop Resolution is
 * lowered.
 *
 * Cold poster decodes from `CompactImageDiskCache` take 1-8 ms on the native build, and a full 4K
 * Home screen of posters is ~21 MB — so holding 128 MB of CPU-side posters from closed Details
 * pages wasted ~80-100 MB with no smoothness benefit.
 */
internal fun memoryCacheBudgetBytes(
    physicalRamBytes: Long,
    memoryUse: MemoryUse,
    displayPixels: Long,
    backdropMaxWidthPx: Int? = null,
    focusFollowingHero: Boolean = true,
): Long {
    val maxPosterBytes = memoryUse.posterCacheMb.toLong() * BytesPerMb
    val posterBytes = (physicalRamBytes * MemoryCacheRamFraction).toLong()
        .coerceIn(minOf(MinMemoryCacheBytes, maxPosterBytes), maxPosterBytes)
    val largeEntries = effectiveLargeArtworkEntries(memoryUse, focusFollowingHero)
    val heroPixels = effectiveHeroPixels(displayPixels, backdropMaxWidthPx)
    return posterBytes + largeEntries.coerceAtLeast(0) * heroPixels * 4L
}

internal fun effectiveHeroPixels(displayPixels: Long, backdropMaxWidthPx: Int?): Long {
    if (backdropMaxWidthPx == null || backdropMaxWidthPx <= 0) return displayPixels
    val capWidth = backdropMaxWidthPx.toLong()
    val capHeight = (capWidth * 9L) / 16L
    return minOf(displayPixels, capWidth * capHeight)
}

/** Pixels of the largest attached display; 1920x1080 when AWT cannot say (headless, tests). */
private fun largestDisplayPixels(): Long = runCatching {
    java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        .maxOf { device -> device.displayMode.width.toLong() * device.displayMode.height }
}.getOrNull()?.takeIf { it > 0L } ?: (1920L * 1080L)

private const val MemoryCacheRamFraction = 0.004
private const val MinMemoryCacheBytes = 24L * 1024 * 1024
private const val BytesPerMb = 1024L * 1024L

private const val IMAGE_CACHE_DIR_NAME = "image_cache"
private const val ANIMATED_IMAGE_CACHE_DIR_NAME = "image_cache_animated"

/** NUVIO-LINUX: `-Dnuvio.decodeParallelism=N` overrides how many artwork decodes run at once. */
internal val DesktopArtworkDecodeParallelism: Int =
    System.getProperty("nuvio.decodeParallelism")?.toIntOrNull()?.coerceIn(1, 64)
        ?: Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

@OptIn(ExperimentalCoroutinesApi::class)
private val DesktopArtworkDecodeDispatcher =
    Dispatchers.IO.limitedParallelism(DesktopArtworkDecodeParallelism)

/**
 * The total is the user's (Settings → Advanced → Cache, 5 GB unless changed). Posters and backdrops
 * are small, but animated collection art is not — one browsing session filled 452 MB of the
 * original 512 MB budget — which is why that art gets its own partition of the total; see
 * PartitionedImageDiskCache.
 */
private const val BytesPerGb = 1024L * 1024 * 1024
