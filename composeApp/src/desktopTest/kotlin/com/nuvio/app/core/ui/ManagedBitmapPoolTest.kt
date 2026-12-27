package com.nuvio.app.core.ui

import coil3.asImage
import coil3.memory.MemoryCache
import org.jetbrains.skia.Bitmap
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ManagedBitmapPoolTest {

    private var nowMs = 1_000L
    private val reclaimedLog = mutableListOf<Long>()
    private val closedBitmaps = mutableListOf<Bitmap>()

    @BeforeTest
    fun setUp() {
        nowMs = 1_000L
        reclaimedLog.clear()
        closedBitmaps.clear()
        IdleHeapCollector.resetArtworkDecoded()
        ManagedBitmapPool.resetForTests(
            clock = { nowMs * 1_000_000L },
            graceMs = 1_000L,
            closer = { bitmap ->
                closedBitmaps += bitmap
                if (!bitmap.isClosed) bitmap.close()
            },
            onReclaimed = { bytes ->
                reclaimedLog += bytes
                IdleHeapCollector.noteArtworkFreed(bytes)
            },
        )
    }

    @AfterTest
    fun tearDown() {
        ManagedBitmapPool.resetForTests()
        IdleHeapCollector.resetArtworkDecoded()
    }

    private fun newBitmap(width: Int = 16, height: Int = 16): Bitmap =
        Bitmap().apply {
            allocN32Pixels(width, height)
            setImmutable()
        }

    private fun newCache(maxBytes: Long): DesktopArtworkMemoryCache =
        DesktopArtworkMemoryCache(
            StrongLruMemoryCache(
                initialMaxSize = maxBytes,
                onStored = { ManagedBitmapPool.retainImage(it.image) },
                onEvicted = { ManagedBitmapPool.releaseImage(it.image) },
                onAccessed = { ManagedBitmapPool.touchImage(it.image) },
                isValueInvalid = { ManagedBitmapPool.isImageClosed(it.image) },
            ),
            maxLargeEntries = { 2 },
        )

    @Test
    fun `evicted bitmap stays open during grace period and closes once grace elapses`() {
        val bytes = 64L * 64L * 4L // 16 KB
        val cache = newCache(bytes)
        val first = newBitmap(64, 64).also(ManagedBitmapPool::register)
        val second = newBitmap(64, 64).also(ManagedBitmapPool::register)

        cache[MemoryCache.Key("first")] = MemoryCache.Value(first.asImage())
        assertFalse(first.isClosed)

        // Inserting second overflows maxSize and evicts first.
        cache[MemoryCache.Key("second")] = MemoryCache.Value(second.asImage())
        assertNull(cache[MemoryCache.Key("first")])
        assertFalse(first.isClosed, "must not close immediately on eviction")

        nowMs += 999L
        assertEquals(0, ManagedBitmapPool.sweep())
        assertFalse(first.isClosed, "still within grace period")

        nowMs += 1L
        assertEquals(1, ManagedBitmapPool.sweep())
        assertTrue(first.isClosed, "evicted bitmap must close once grace elapses")
        assertFalse(second.isClosed, "cached bitmap must remain open")
        assertEquals(listOf(bytes), reclaimedLog)
    }

    @Test
    fun `pinned bitmap survives eviction until painter releases it`() {
        val bytes = 64L * 64L * 4L
        val cache = newCache(bytes)
        val first = newBitmap(64, 64).also(ManagedBitmapPool::register)
        val second = newBitmap(64, 64).also(ManagedBitmapPool::register)

        cache[MemoryCache.Key("first")] = MemoryCache.Value(first.asImage())
        assertTrue(ManagedBitmapPool.retain(first), "painter acquires pin")

        // Evict from cache while painter still holds a pin.
        cache[MemoryCache.Key("second")] = MemoryCache.Value(second.asImage())
        nowMs += 5_000L
        assertEquals(0, ManagedBitmapPool.sweep())
        assertFalse(first.isClosed, "pinned bitmap must never close while drawn")

        // Painter leaves composition.
        ManagedBitmapPool.release(first)
        nowMs += 500L
        assertEquals(0, ManagedBitmapPool.sweep())
        assertFalse(first.isClosed)

        nowMs += 500L
        assertEquals(1, ManagedBitmapPool.sweep())
        assertTrue(first.isClosed)
    }

    @Test
    fun `re-pinning during grace period cancels pending close`() {
        val bitmap = newBitmap(32, 32).also(ManagedBitmapPool::register)

        nowMs += 800L
        assertEquals(0, ManagedBitmapPool.sweep())
        assertTrue(ManagedBitmapPool.retain(bitmap), "re-pinned before grace expired")

        nowMs += 5_000L
        assertEquals(0, ManagedBitmapPool.sweep())
        assertFalse(bitmap.isClosed)

        ManagedBitmapPool.release(bitmap)
        nowMs += 1_000L
        assertEquals(1, ManagedBitmapPool.sweep())
        assertTrue(bitmap.isClosed)
    }

    @Test
    fun `withPin prevents concurrent close and returns null once closed`() {
        val bitmap = newBitmap(16, 16).also(ManagedBitmapPool::register)

        val result = ManagedBitmapPool.withPin(bitmap) { pinned ->
            nowMs += 10_000L
            assertEquals(0, ManagedBitmapPool.sweep(), "cannot close while pinned inside withPin")
            assertFalse(pinned.isClosed)
            42
        }
        assertEquals(42, result)

        nowMs += 1_000L
        assertEquals(1, ManagedBitmapPool.sweep())
        assertTrue(bitmap.isClosed)
        assertNull(ManagedBitmapPool.withPin(bitmap) { 99 }, "closed bitmap cannot be re-pinned")
    }

    @Test
    fun `double release cannot underflow or prematurely close a still-pinned bitmap`() {
        val bitmap = newBitmap(16, 16).also(ManagedBitmapPool::register)
        assertTrue(ManagedBitmapPool.retain(bitmap))
        ManagedBitmapPool.release(bitmap)
        ManagedBitmapPool.release(bitmap) // spurious extra release

        assertTrue(ManagedBitmapPool.retain(bitmap))
        nowMs += 5_000L
        assertEquals(0, ManagedBitmapPool.sweep())
        assertFalse(bitmap.isClosed)

        ManagedBitmapPool.release(bitmap)
        nowMs += 1_000L
        assertEquals(1, ManagedBitmapPool.sweep())
        assertTrue(bitmap.isClosed)
    }

    @Test
    fun `same bitmap stored under two keys stays alive until both keys are evicted`() {
        val bytes = 64L * 64L * 4L
        val cache = newCache(bytes * 4)
        val shared = newBitmap(64, 64).also(ManagedBitmapPool::register)
        val image = shared.asImage()

        cache[MemoryCache.Key("k1")] = MemoryCache.Value(image)
        cache[MemoryCache.Key("k2")] = MemoryCache.Value(image)

        assertTrue(cache.remove(MemoryCache.Key("k1")))
        nowMs += 5_000L
        assertEquals(0, ManagedBitmapPool.sweep())
        assertFalse(shared.isClosed, "still referenced by k2")

        assertTrue(cache.remove(MemoryCache.Key("k2")))
        nowMs += 1_000L
        assertEquals(1, ManagedBitmapPool.sweep())
        assertTrue(shared.isClosed)
    }

    @Test
    fun `shrinking maxSize during playback deterministically closes evicted bitmaps`() {
        val entryBytes = 64L * 64L * 4L
        val cache = newCache(entryBytes * 3)
        val b1 = newBitmap(64, 64).also(ManagedBitmapPool::register)
        val b2 = newBitmap(64, 64).also(ManagedBitmapPool::register)
        val b3 = newBitmap(64, 64).also(ManagedBitmapPool::register)

        cache[MemoryCache.Key("1")] = MemoryCache.Value(b1.asImage())
        cache[MemoryCache.Key("2")] = MemoryCache.Value(b2.asImage())
        cache[MemoryCache.Key("3")] = MemoryCache.Value(b3.asImage())

        // Simulate playback budget reduction to 1 entry.
        cache.maxSize = entryBytes
        assertNull(cache[MemoryCache.Key("1")])
        assertNull(cache[MemoryCache.Key("2")])
        assertNotNull(cache[MemoryCache.Key("3")])

        nowMs += 1_000L
        assertEquals(2, ManagedBitmapPool.sweep())
        assertTrue(b1.isClosed)
        assertTrue(b2.isClosed)
        assertFalse(b3.isClosed)
    }

    @Test
    fun `unmanaged bitmaps are unaffected by pool operations`() {
        val unmanaged = newBitmap(16, 16)
        assertFalse(ManagedBitmapPool.isManaged(unmanaged))
        assertTrue(ManagedBitmapPool.retain(unmanaged))
        ManagedBitmapPool.release(unmanaged)
        nowMs += 10_000L
        assertEquals(0, ManagedBitmapPool.sweep())
        assertFalse(unmanaged.isClosed)
        unmanaged.close()
    }

    @Test
    fun `reclaiming bitmaps reduces IdleHeapCollector unfinalized artwork backlog`() {
        val bytes = 256L * 256L * 4L
        IdleHeapCollector.noteArtworkDecoded(bytes * 2)
        assertEquals(bytes * 2, IdleHeapCollector.artworkDecodedPendingBytes())

        val bitmap = newBitmap(256, 256).also(ManagedBitmapPool::register)
        nowMs += 1_000L
        assertEquals(1, ManagedBitmapPool.sweep())
        assertTrue(bitmap.isClosed)
        assertEquals(bytes, IdleHeapCollector.artworkDecodedPendingBytes())

        // Clamps cleanly at zero if freed exceeds decoded counter.
        IdleHeapCollector.noteArtworkFreed(bytes * 10)
        assertEquals(0L, IdleHeapCollector.artworkDecodedPendingBytes())
    }

    @Test
    fun `hero backdrop prefetch requests opt into ManagedBitmapPool and close on eviction`() = kotlinx.coroutines.runBlocking {
        val file = java.nio.file.Files.createTempFile("nuvio-prefetch-managed", ".jpg").toFile()
        javax.imageio.ImageIO.write(java.awt.image.BufferedImage(128, 72, java.awt.image.BufferedImage.TYPE_INT_RGB), "jpg", file)
        val cache = newCache(16L * 1024L * 1024L)
        val context = coil3.PlatformContext.INSTANCE
        val loader = coil3.ImageLoader.Builder(context)
            .memoryCache { cache }
            .components {
                add(HeroBackdropPrefetchJoinInterceptor())
                add(HighQualityBitmapDecoder.Factory())
            }.build()
        try {
            val result = loader.execute(
                coil3.request.ImageRequest.Builder(context)
                    .data(file)
                    .size(128, 72)
                    .apply { extras[com.nuvio.app.features.home.components.HeroBackdropPrefetcher.PrefetchExtra] = true }
                    .build(),
            ) as coil3.request.SuccessResult
            val bmp = (result.image as coil3.BitmapImage).bitmap
            assertTrue(ManagedBitmapPool.isManaged(bmp), "prefetched hero backdrop must be managed")
            assertFalse(bmp.isClosed)

            cache.clear()
            nowMs += 1_000L
            assertEquals(1, ManagedBitmapPool.sweep())
            assertTrue(bmp.isClosed, "evicted prefetched hero backdrop must close deterministically")
        } finally {
            loader.shutdown()
            file.delete()
        }
    }

    @Test
    fun `trimmed hero logos inherit ManagedBitmapPool tracking`() {
        assertEquals(1_500L, ManagedBitmapPool.DefaultGracePeriodMs)
        val input = Bitmap().apply {
            allocN32Pixels(64, 64)
            org.jetbrains.skia.Canvas(this).apply {
                clear(0x00000000)
                val paint = org.jetbrains.skia.Paint().apply { color = 0xFFFFFFFF.toInt() }
                drawRect(org.jetbrains.skia.Rect.makeXYWH(20f, 20f, 20f, 20f), paint)
                paint.close()
            }
            setImmutable()
        }.also(ManagedBitmapPool::register)

        val trimmed = trimTransparentEdges(input)
        assertTrue(trimmed !== input, "expected transparent borders to be cropped")
        assertTrue(ManagedBitmapPool.isManaged(trimmed), "trimmed logo output must be tracked by ManagedBitmapPool")

        nowMs += 1_000L
        assertEquals(2, ManagedBitmapPool.sweep())
        assertTrue(input.isClosed)
        assertTrue(trimmed.isClosed)
    }

    @Test
    fun `StrongLruMemoryCache rejects closed bitmap without replacing existing entry`() {
        val bytes = 64L * 64L * 4L * 4L
        val cache = newCache(bytes)
        val live = newBitmap(64, 64).also(ManagedBitmapPool::register)
        val dead = newBitmap(64, 64).also(ManagedBitmapPool::register)
        nowMs += 1_000L
        // Pin live so only dead closes on sweep.
        assertTrue(ManagedBitmapPool.retain(live))
        assertEquals(1, ManagedBitmapPool.sweep())
        assertTrue(dead.isClosed)

        val key = MemoryCache.Key("same-key")
        cache[key] = MemoryCache.Value(live.asImage())
        ManagedBitmapPool.release(live)
        // Attempting to store a closed bitmap under the same key must be rejected, preserving `live`.
        cache[key] = MemoryCache.Value(dead.asImage())
        assertTrue(cache[key]?.image === live.asImage() || (cache[key]?.image as? coil3.BitmapImage)?.bitmap === live)
    }

    @Test
    fun `DesktopArtworkMemoryCache largeKeys drops ghost keys on rejection and LRU eviction`() {
        // Capacity fits 2 large (1024x1024 = 4 MiB) entries; maxLargeEntries = 2.
        val largeBytes = 1024L * 1024L * 4L
        val cache = newCache(largeBytes * 2)
        val a = newBitmap(1024, 1024).also(ManagedBitmapPool::register)
        val b = newBitmap(1024, 1024).also(ManagedBitmapPool::register)
        val c = newBitmap(1024, 1024).also(ManagedBitmapPool::register)

        cache[MemoryCache.Key("a")] = MemoryCache.Value(a.asImage())
        // Shrink to 0 so `b` is rejected and `a` is evicted; neither should linger as ghost largeKeys.
        cache.maxSize = 0L
        cache[MemoryCache.Key("b")] = MemoryCache.Value(b.asImage())
        assertEquals(0L, cache.size)

        // Restore budget for 2 large entries and insert b and c: both must stay cached.
        cache.maxSize = largeBytes * 2
        cache[MemoryCache.Key("b")] = MemoryCache.Value(b.asImage())
        cache[MemoryCache.Key("c")] = MemoryCache.Value(c.asImage())
        assertTrue(cache[MemoryCache.Key("b")] != null, "b must not be evicted by ghost largeKeys")
        assertTrue(cache[MemoryCache.Key("c")] != null, "c must remain cached")
    }
}
