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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import okio.Path.Companion.toOkioPath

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

@OptIn(ExperimentalCoroutinesApi::class)
internal actual fun ImageLoader.Builder.configurePlatformImageLoader(): ImageLoader.Builder =
    // NUVIO-LINUX: bounded decode dispatcher; see decodeParallelism().
    decoderCoroutineContext(Dispatchers.IO.limitedParallelism(decodeParallelism()))
        .memoryCache {
        MemoryCache.Builder()
            .maxSizeBytes(memoryCacheBudgetBytes())
            .build()
            .let(::DesktopArtworkMemoryCache)
            .also(DesktopArtworkCaches::register)
            .also { HeroArtworkMemory.cache = it }
    }.diskCache {
        // Usually already opened at launch by ImageDiskCacheWarmup; if not, this opens it here.
        ImageDiskCacheWarmup.install(::buildArtworkDiskCache)
        ImageDiskCacheWarmup.cache
    }.components { addDesktopArtworkComponents() }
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
 * How many artwork decodes may run at once.
 *
 * NUVIO-LINUX: Coil is left on its default decoder dispatcher, which is
 * `Dispatchers.IO` -- a 64-thread pool. Entering the home screen prefetches on
 * the order of sixteen posters per collection row, so on a laptop that means
 * dozens of simultaneous full-size decodes (2.4-7.5 ms each, several MB of
 * bitmap apiece) against 12 hardware threads. The work is not just slow, it
 * arrives all at once: the CPU is oversubscribed and the allocation spike drives
 * GC, which this build makes more expensive by shrinking the heap aggressively
 * (-XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30).
 *
 * Bounding it does not reduce the total work, it stops it being attempted
 * simultaneously -- the rows still fill, but the UI thread keeps its frames.
 *
 *   -Dnuvio.decodeParallelism=N
 */
private fun decodeParallelism(): Int {
    System.getProperty("nuvio.decodeParallelism")?.toIntOrNull()?.let {
        return it.coerceIn(1, 64)
    }
    val processors = Runtime.getRuntime().availableProcessors()
    return (processors / 3).coerceIn(2, 8)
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
private fun memoryCacheBudgetBytes(): Long =
    memoryCacheBudgetBytes(
        physicalRamBytes = physicalMemoryBytes() ?: (Runtime.getRuntime().maxMemory() * 4),
        largeArtworkEntries = ImageCacheSettingsRepository.settings.value.memoryUse.largeArtworkEntries,
        displayPixels = largestDisplayPixels(),
    )

/**
 * The poster share ([MemoryCacheRamFraction] of RAM, 64-128 MB) plus room for the hero-size entries
 * [DesktopArtworkMemoryCache] keeps, each about one screen of ARGB pixels. They share one LRU, so
 * without the second term three 4K backdrops (~33 MB each) took ~100 MB of a 128 MB budget and left
 * posters ~28 MB, and on a 16 GB PC (a 68 MB budget) they did not even fit themselves.
 *
 * The hero term uses Memory use as it is when Coil builds the cache; a later change applies its
 * entry cap at once and resizes this budget on the next launch.
 */
internal fun memoryCacheBudgetBytes(physicalRamBytes: Long, largeArtworkEntries: Int, displayPixels: Long): Long {
    val posterBytes = (physicalRamBytes * MemoryCacheRamFraction).toLong()
        .coerceIn(MinMemoryCacheBytes, MaxMemoryCacheBytes)
    return posterBytes + largeArtworkEntries.coerceAtLeast(0) * displayPixels * 4L
}

/** Pixels of the largest attached display; 1920x1080 when AWT cannot say (headless, tests). */
private fun largestDisplayPixels(): Long = runCatching {
    java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        .maxOf { device -> device.displayMode.width.toLong() * device.displayMode.height }
}.getOrNull()?.takeIf { it > 0L } ?: (1920L * 1080L)

/**
 * The poster share: 0.4% of RAM, 64-128 MB (1% and 96-384 MB until 2026-11-28, when it was cut to
 * lower resident memory; not yet measured against poster `reloads`).
 *
 * Raised to 3%/1.5 GB on 2026-09-07 to test whether cache eviction caused the card flashing on
 * collection rows. It did not: with the bigger budget the cache ran at 411/980 MB — real headroom,
 * no pressure — and `reloads` fell from 13-157 to 15 per window while the flashing looked exactly
 * the same. Put back, because a bigger number that buys nothing is RAM taken from everything else.
 *
 * The residual reloads are not eviction at all: animated images are deliberately kept out of this
 * cache (see DesktopArtworkMemoryCache), so they reload however much room there is.
 */
private const val MemoryCacheRamFraction = 0.004
private const val MinMemoryCacheBytes = 64L * 1024 * 1024
private const val MaxMemoryCacheBytes = 128L * 1024 * 1024

private const val IMAGE_CACHE_DIR_NAME = "image_cache"
private const val ANIMATED_IMAGE_CACHE_DIR_NAME = "image_cache_animated"

/**
 * The total is the user's (Settings → Advanced → Cache, 5 GB unless changed). Posters and backdrops
 * are small, but animated collection art is not — one browsing session filled 452 MB of the
 * original 512 MB budget — which is why that art gets its own partition of the total; see
 * PartitionedImageDiskCache.
 */
private const val BytesPerGb = 1024L * 1024 * 1024
