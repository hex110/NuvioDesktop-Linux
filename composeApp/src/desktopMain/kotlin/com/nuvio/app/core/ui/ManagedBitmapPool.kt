package com.nuvio.app.core.ui

import coil3.BitmapImage
import coil3.Extras
import coil3.Image
import coil3.annotation.ExperimentalCoilApi
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import org.jetbrains.skia.Bitmap
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Opt-in marker for decoded bitmaps whose native Skia pixel buffers are freed deterministically
 * once no cache slot and no active painter/reader retains them ([ManagedBitmapPool]).
 *
 * Set on requests issued through [NuvioAsyncImage] and [HeroBackdropPrefetcher]. Any request that
 * does not carry it (e.g. a unit test calling `ImageLoader.execute` directly) keeps ordinary
 * GC-driven finalisation so nothing outside the tracked painter lifecycle can ever race a close.
 */
internal val ManagedBitmapExtra = Extras.Key(default = false)

internal fun ImageRequest.Builder.enableManagedBitmap(): ImageRequest.Builder = apply {
    extras[ManagedBitmapExtra] = true
}

/**
 * Reference-counted deterministic disposal for decoded `org.jetbrains.skia.Bitmap` pixel buffers.
 *
 * Why this exists: every decoded poster/backdrop allocates native C++ memory via `SkPixelRef`
 * (`malloc`/`VirtualAlloc`). On GraalVM Native Image (`-H:MaxSurvivorSpaces=3`), bitmaps that sit
 * in Coil's memory cache for even ~1 s get promoted to Old Gen; evicting them from Coil only drops
 * the Java reference, so hundreds of MB of dead C++ pixels pile up in `unattributedNative` until a
 * full stop-the-world GC runs (measured 2026-12-20: +237 MB of dead evicted bitmaps in 30 s of
 * Basic browsing).
 *
 * Safety invariants:
 *  - Each registered [Bitmap] has an atomic refcount (`refs >= 0`, or [Closed] = -1 once closed).
 *  - Cache slots ([StrongLruMemoryCache], [ScaledBitmapCache]), active Compose painters
 *    ([RememberObserver]), and async readers (`withPin`) each hold a pin (`retain`/`release`).
 *  - When `refs` drops to 0, the bitmap is NOT closed on the spot: it waits [DefaultGracePeriodMs]
 *    in a deferred queue so any in-flight Skiko frame flush or `EngineInterceptor -> EDT` handoff
 *    completes cleanly. A new [retain] during that window cancels the close.
 *  - Only a single CAS (`0 -> Closed`) on the background reaper thread can close a bitmap, so
 *    double-close, revive-after-close, and EDT stalls are impossible.
 */
internal object ManagedBitmapPool {
    internal const val DefaultGracePeriodMs = 1_500L
    private const val SweepIntervalMs = 100L
    private const val Closed = -1

    internal class Lease(
        val bitmap: Bitmap,
        val byteSize: Long,
        nowNanos: Long,
    ) {
        val refs = AtomicInteger(0)
        val queued = AtomicBoolean(false)

        @Volatile
        var unreferencedSinceNanos: Long = nowNanos
    }

    private val registryLock = Any()
    private val registry = IdentityHashMap<Bitmap, Lease>()
    private val pendingClose = ConcurrentLinkedQueue<Lease>()
    private val reaperStarted = AtomicBoolean(false)

    // Telemetry for the current DesktopArtworkTelemetry window.
    private val windowClosedCount = AtomicInteger(0)
    private val windowClosedBytes = AtomicLong(0L)
    private val liveManagedCount = AtomicInteger(0)
    private val liveManagedBytes = AtomicLong(0L)

    // Hooks overridable by unit tests for deterministic clock/close assertions.
    @Volatile
    internal var clockNanos: () -> Long = System::nanoTime

    @Volatile
    internal var gracePeriodMs: Long = DefaultGracePeriodMs

    @Volatile
    internal var closeBitmap: (Bitmap) -> Unit = { bitmap ->
        if (!bitmap.isClosed) bitmap.close()
    }

    @Volatile
    internal var onBytesReclaimed: (Long) -> Unit = { bytes ->
        IdleHeapCollector.noteArtworkFreed(bytes)
    }

    /** Registers [bitmap] for ref-counted disposal. Idempotent for an already-registered bitmap. */
    fun register(bitmap: Bitmap, byteSize: Long = bitmapByteSize(bitmap)) {
        if (bitmap.isClosed) return
        val now = clockNanos()
        val lease = synchronized(registryLock) {
            if (registry.containsKey(bitmap)) return
            Lease(bitmap = bitmap, byteSize = byteSize.coerceAtLeast(0L), nowNanos = now).also {
                registry[bitmap] = it
            }
        }
        liveManagedCount.incrementAndGet()
        liveManagedBytes.addAndGet(lease.byteSize)
        enqueuePending(lease)
        ensureReaperStarted()
    }

    /** Whether [bitmap] is tracked by this pool. */
    fun isManaged(bitmap: Bitmap): Boolean = synchronized(registryLock) { registry.containsKey(bitmap) }

    /**
     * Acquires a pin on [bitmap]. Returns `true` if [bitmap] is alive and now pinned (or unmanaged
     * and open), or `false` if it has already been closed/claimed for disposal.
     */
    fun retain(bitmap: Bitmap): Boolean {
        val lease = synchronized(registryLock) { registry[bitmap] }
            ?: return !bitmap.isClosed
        while (true) {
            val current = lease.refs.get()
            if (current < 0) return false
            if (lease.refs.compareAndSet(current, current + 1)) return true
        }
    }

    /** Releases a previously acquired pin on [bitmap]. Safe to call on unmanaged bitmaps. */
    fun release(bitmap: Bitmap) {
        val lease = synchronized(registryLock) { registry[bitmap] } ?: return
        while (true) {
            val current = lease.refs.get()
            if (current <= 0) return
            if (current == 1) {
                // Stamp BEFORE dropping refs to 0 so a concurrent sweep() can never observe refs == 0
                // with a stale timestamp from an earlier cycle and close the bitmap with 0 ms grace.
                lease.unreferencedSinceNanos = clockNanos()
            }
            if (lease.refs.compareAndSet(current, current - 1)) {
                if (current == 1) {
                    lease.unreferencedSinceNanos = clockNanos()
                    enqueuePending(lease)
                }
                return
            }
        }
    }

    /** Refreshes the grace timestamp so a bitmap just handed out by a cache hit cannot expire immediately. */
    fun touch(bitmap: Bitmap) {
        val lease = synchronized(registryLock) { registry[bitmap] } ?: return
        lease.unreferencedSinceNanos = clockNanos()
    }

    /** Returns `true` if [bitmap] has been closed or claimed for disposal. */
    fun isClosed(bitmap: Bitmap): Boolean {
        val lease = synchronized(registryLock) { registry[bitmap] }
        if (lease != null && lease.refs.get() < 0) return true
        return bitmap.isClosed
    }

    /** Runs [block] while pinning [bitmap]. Returns `null` without calling [block] if closed. */
    inline fun <T> withPin(bitmap: Bitmap, block: (Bitmap) -> T): T? {
        if (!retain(bitmap)) return null
        return try {
            block(bitmap)
        } finally {
            release(bitmap)
        }
    }

    fun retainImage(image: Image): Boolean {
        val bitmap = (image as? BitmapImage)?.bitmap ?: return true
        return retain(bitmap)
    }

    fun releaseImage(image: Image) {
        val bitmap = (image as? BitmapImage)?.bitmap ?: return
        release(bitmap)
    }

    fun touchImage(image: Image) {
        val bitmap = (image as? BitmapImage)?.bitmap ?: return
        touch(bitmap)
    }

    fun isImageClosed(image: Image): Boolean {
        val bitmap = (image as? BitmapImage)?.bitmap ?: return false
        return isClosed(bitmap)
    }

    /**
     * Closes every managed bitmap that has had `refs == 0` for at least [gracePeriodMs].
     * Returns how many bitmaps were closed on this pass.
     */
    internal fun sweep(nowNanos: Long = clockNanos()): Int {
        val graceNanos = gracePeriodMs.coerceAtLeast(0L) * 1_000_000L
        val stillWaiting = ArrayList<Lease>()
        var closedThisPass = 0

        while (true) {
            val lease = pendingClose.poll() ?: break
            lease.queued.set(false)
            val refs = lease.refs.get()
            if (refs != 0) continue
            val elapsed = nowNanos - lease.unreferencedSinceNanos
            if (elapsed < graceNanos) {
                stillWaiting.add(lease)
                continue
            }
            if (!lease.refs.compareAndSet(0, Closed)) continue

            synchronized(registryLock) { registry.remove(lease.bitmap) }
            runCatching { closeBitmap(lease.bitmap) }
            liveManagedCount.decrementAndGet()
            liveManagedBytes.addAndGet(-lease.byteSize)
            windowClosedCount.incrementAndGet()
            windowClosedBytes.addAndGet(lease.byteSize)
            onBytesReclaimed(lease.byteSize)
            closedThisPass++
        }

        for (lease in stillWaiting) {
            if (lease.refs.get() == 0) enqueuePending(lease)
        }
        return closedThisPass
    }

    /** Drains the current window's reclaimed counters for [DesktopArtworkTelemetry]. */
    internal fun drainTelemetrySummary(): String? {
        val closedCount = windowClosedCount.getAndSet(0)
        val closedBytes = windowClosedBytes.getAndSet(0L)
        val liveCount = liveManagedCount.get().coerceAtLeast(0)
        val liveBytes = liveManagedBytes.get().coerceAtLeast(0L)
        if (closedCount == 0 && liveCount == 0) return null
        var pendingCount = 0
        var pendingBytes = 0L
        synchronized(registryLock) {
            for (lease in registry.values) {
                if (lease.refs.get() == 0) {
                    pendingCount++
                    pendingBytes += lease.byteSize
                }
            }
        }
        val mb = 1024 * 1024
        return "reclaimed=${closedBytes / mb}MB($closedCount) managed=${liveBytes / mb}MB($liveCount) pending=${pendingBytes / mb}MB($pendingCount)"
    }

    internal fun liveStats(): Pair<Int, Long> =
        liveManagedCount.get().coerceAtLeast(0) to liveManagedBytes.get().coerceAtLeast(0L)

    /** Test-only reset. Never call from production code. */
    internal fun resetForTests(
        clock: () -> Long = System::nanoTime,
        graceMs: Long = DefaultGracePeriodMs,
        closer: (Bitmap) -> Unit = { if (!it.isClosed) it.close() },
        onReclaimed: (Long) -> Unit = { IdleHeapCollector.noteArtworkFreed(it) },
    ) {
        synchronized(registryLock) { registry.clear() }
        pendingClose.clear()
        windowClosedCount.set(0)
        windowClosedBytes.set(0L)
        liveManagedCount.set(0)
        liveManagedBytes.set(0L)
        clockNanos = clock
        gracePeriodMs = graceMs
        closeBitmap = closer
        onBytesReclaimed = onReclaimed
    }

    private fun enqueuePending(lease: Lease) {
        if (lease.queued.compareAndSet(false, true)) {
            pendingClose.add(lease)
        }
    }

    private fun ensureReaperStarted() {
        if (!reaperStarted.compareAndSet(false, true)) return
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "nuvio-bitmap-reaper").apply { isDaemon = true }
        }.scheduleWithFixedDelay(
            { runCatching { sweep() } },
            SweepIntervalMs,
            SweepIntervalMs,
            TimeUnit.MILLISECONDS,
        )
    }

    internal fun bitmapByteSize(bitmap: Bitmap): Long =
        bitmap.width.toLong().coerceAtLeast(0L) * bitmap.height.toLong().coerceAtLeast(0L) * 4L
}

/**
 * Strong-reference-only LRU [MemoryCache] with exact store/evict hooks and no weak-reference
 * layer.
 *
 * Coil's default `RealMemoryCache` hides LRU evictions behind its internal strong cache and moves
 * evicted values into a weak map where they can be resurrected later. Neither works with
 * deterministic [Bitmap.close]: every eviction must release the cache's refcount pin exactly once,
 * and an evicted-and-closed bitmap must never be handed back from a weak cache.
 */
@OptIn(ExperimentalCoilApi::class)
internal class StrongLruMemoryCache(
    override val initialMaxSize: Long,
    private val onStored: (MemoryCache.Value) -> Boolean = { true },
    private val onEvicted: (MemoryCache.Value) -> Unit = {},
    private val onAccessed: (MemoryCache.Value) -> Unit = {},
    private val isValueInvalid: (MemoryCache.Value) -> Boolean = { false },
) : MemoryCache {

    /** Optional hook invoked outside [lock] whenever a key leaves the cache (eviction, expiry, removal, clear). */
    @Volatile
    internal var onKeyEvicted: ((MemoryCache.Key) -> Unit)? = null

    private val lock = Any()
    private val map = LinkedHashMap<MemoryCache.Key, MemoryCache.Value>(64, 0.75f, true)
    private var currentSize = 0L
    private var currentMaxSize = initialMaxSize.coerceAtLeast(0L)

    override val size: Long
        get() = synchronized(lock) { currentSize }

    override var maxSize: Long
        get() = synchronized(lock) { currentMaxSize }
        set(value) {
            val evicted = synchronized(lock) {
                currentMaxSize = value.coerceAtLeast(0L)
                trimLocked(currentMaxSize)
            }
            notifyEvicted(evicted)
        }

    override val keys: Set<MemoryCache.Key>
        get() = synchronized(lock) { map.keys.toSet() }

    override fun get(key: MemoryCache.Key): MemoryCache.Value? {
        var invalidEvicted: MemoryCache.Value? = null
        val hit = synchronized(lock) {
            val value = map[key] ?: return@synchronized null
            if (isValueInvalid(value)) {
                map.remove(key)
                currentSize -= entrySize(value)
                invalidEvicted = value
                null
            } else {
                value
            }
        }
        if (invalidEvicted != null) {
            onKeyEvicted?.invoke(key)
            onEvicted(invalidEvicted)
        }
        if (hit != null) onAccessed(hit)
        return hit
    }

    override fun set(key: MemoryCache.Key, value: MemoryCache.Value) {
        putIfAccepted(key, value)
    }

    /** Inserts [value] if it fits in [maxSize] and [onStored] accepts it; returns whether it is now stored. */
    internal fun putIfAccepted(key: MemoryCache.Key, value: MemoryCache.Value): Boolean {
        if (isValueInvalid(value)) return false
        val newSize = entrySize(value)
        val evicted = ArrayList<Pair<MemoryCache.Key, MemoryCache.Value>>()
        var stored = false
        synchronized(lock) {
            if (newSize > currentMaxSize) {
                map.remove(key)?.let { old ->
                    currentSize -= entrySize(old)
                    evicted.add(key to old)
                }
            } else if (onStored(value)) {
                // Retain the incoming value BEFORE releasing any replaced value, so overwriting
                // a key with the same Bitmap never drops its refcount to zero in between.
                // Checking onStored() under the lock also guarantees a closed bitmap is never
                // placed into `map` (nor can a later cleanup remove a newer concurrent entry).
                stored = true
                map.put(key, value)?.let { old ->
                    currentSize -= entrySize(old)
                    evicted.add(key to old)
                }
                currentSize += newSize
                evicted.addAll(trimLocked(currentMaxSize))
            }
        }
        notifyEvicted(evicted, skipKeyCallbackFor = if (stored) key else null)
        return stored
    }

    override fun remove(key: MemoryCache.Key): Boolean {
        val removed = synchronized(lock) {
            map.remove(key)?.also { old ->
                currentSize -= entrySize(old)
            }
        } ?: return false
        onKeyEvicted?.invoke(key)
        onEvicted(removed)
        return true
    }

    override fun trimToSize(size: Long) {
        val target = size.coerceAtLeast(0L)
        val evicted = synchronized(lock) { trimLocked(target) }
        notifyEvicted(evicted)
    }

    override fun clear() {
        val evicted = synchronized(lock) {
            if (map.isEmpty()) return
            val snapshot = map.entries.map { it.key to it.value }
            map.clear()
            currentSize = 0L
            snapshot
        }
        notifyEvicted(evicted)
    }

    private fun trimLocked(targetSize: Long): List<Pair<MemoryCache.Key, MemoryCache.Value>> {
        if (currentSize <= targetSize) return emptyList()
        val evicted = ArrayList<Pair<MemoryCache.Key, MemoryCache.Value>>()
        val iterator = map.entries.iterator()
        while (currentSize > targetSize && iterator.hasNext()) {
            val entry = iterator.next()
            iterator.remove()
            currentSize -= entrySize(entry.value)
            evicted.add(entry.key to entry.value)
        }
        return evicted
    }

    private fun notifyEvicted(
        evicted: List<Pair<MemoryCache.Key, MemoryCache.Value>>,
        skipKeyCallbackFor: MemoryCache.Key? = null,
    ) {
        val keyHook = onKeyEvicted
        for ((evictedKey, evictedValue) in evicted) {
            if (keyHook != null && evictedKey != skipKeyCallbackFor) {
                keyHook(evictedKey)
            }
            onEvicted(evictedValue)
        }
    }

    private fun entrySize(value: MemoryCache.Value): Long = value.image.size.coerceAtLeast(0L)
}
