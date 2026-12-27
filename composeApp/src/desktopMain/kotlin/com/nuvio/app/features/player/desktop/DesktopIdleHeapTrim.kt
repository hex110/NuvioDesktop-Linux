package com.nuvio.app.features.player.desktop

import co.touchlab.kermit.Logger
import com.nuvio.app.core.ui.DesktopArtworkCaches
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Returns committed-but-unused heap to the OS at the one moment a collection pause cannot be seen:
 * while the window is hidden or minimised.
 *
 * G1 only uncommits regions at the end of a *full* collection. Nothing in normal operation triggers
 * one, so the heap ratchets up to whatever the busiest moment needed and stays there — measured on
 * a real session, 640 MB committed against a 165 MB live set, holding for hours. `MaxHeapFreeRatio`
 * (set in the launch flags) decides how far a full collection then shrinks it; on that same session
 * the pair took the heap to 260 MB and the process working set down by 390 MB.
 *
 * The launch flags also run this on a timer, but only every 15 minutes, because a full collection
 * is a ~58 ms stop-the-world and on an idle-but-visible window that is a few dropped frames of any
 * animation on screen. Hiding the window removes that objection entirely, so when it happens the
 * trim is free and there is no reason to wait for the timer. Video playback is unaffected either
 * way: the native player owns its own window and threads, outside the JVM.
 *
 * Deliberately a plain [System.gc] rather than anything cleverer — with the JVM's default
 * `ExplicitGCInvokesConcurrent=false` that is exactly the full collection this needs, and it is the
 * same collection the periodic timer performs.
 *
 * The collector is only half the story on this app, though. Decoded animation frames are Skia
 * bitmaps in native memory, which no collection can see or reclaim, and they are much the larger
 * number — several hundred megabytes against the heap's few. So the same moment also drops that
 * cache back to its floor.
 */
internal object DesktopIdleHeapTrim {
    private val log = Logger.withTag("MemoryTrim")
    private const val UnfocusedTrimDelayMs = 60_000L
    /** Wait slightly longer than ManagedBitmapPool's 1.5 s grace period so evicted bitmaps close before trim. */
    private const val ManagedBitmapReaperSettleMs = 1_700L

    @Volatile
    private var windowVisible = true
    private var trimmedWhileHidden = false
    private val hiddenTrimGeneration = AtomicLong(0L)
    private val unfocusedTrimGeneration = AtomicLong(0L)
    private val unfocusedScheduler by lazy {
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "nuvio-unfocused-trim").apply { isDaemon = true }
        }
    }
    private val scheduleLock = Any()
    private var pendingUnfocusedTask: ScheduledFuture<*>? = null

    /**
     * Call whenever the window's visibility changes. [visible] is false for both a minimised window
     * and one hidden to the tray.
     *
     * Latched so a run of visibility events cannot chain full collections back to back: hiding
     * trims once, and nothing trims again until the window has been shown and hidden anew. The
     * latch is unsynchronised because every caller is on the AWT event thread; keep it that way.
     * (The artwork caches below take their own lock, so keep that call cheap — it runs on the event
     * thread too.)
     */
    fun onWindowVisibilityChanged(visible: Boolean) {
        windowVisible = visible
        // Home trailers stop while nobody can see them, and the hero stops rotating.
        com.nuvio.app.features.home.components.HomeHeroTrailerGate.setWindowVisible(visible)
        com.nuvio.app.core.diagnostics.DesktopIoLog.windowShown = visible
        DesktopArtworkCaches.onWindowVisibilityChanged(visible)
        if (visible) {
            trimmedWhileHidden = false
            hiddenTrimGeneration.incrementAndGet()
            DesktopArtworkCaches.onAppBackgrounded(false)
            return
        }
        if (trimmedWhileHidden) return
        trimmedWhileHidden = true
        val gen = hiddenTrimGeneration.incrementAndGet()
        cancelPendingUnfocusedTrim()
        DesktopArtworkCaches.onAppBackgrounded(true)
        // Native frames went first, in the artwork-cache call above: that is the bigger reclaim,
        // and unlike the heap it is unaffected by whether this collection decides to uncommit
        // anything at all. Off the event thread: a concurrent explicit GC blocks its caller.
        thread(isDaemon = true, name = "nuvio-hidden-heap-trim") {
            evictCleanCachesNow()
            runCatching { Thread.sleep(ManagedBitmapReaperSettleMs) }
            if (hiddenTrimGeneration.get() != gen || isPlaybackBusy()) return@thread
            com.nuvio.app.core.ui.MemoryTrimLog.trim(reason = "window hidden") { System.gc() }
            if (hiddenTrimGeneration.get() != gen || isPlaybackBusy()) return@thread
            trimWorkingSetNow(reason = "window hidden")
        }
    }

    /**
     * Called by [DesktopForegroundWatcher] when another application takes or yields the foreground
     * (e.g. Alt-Tabbing to a game or video editor without minimising Nuvio). After
     * [UnfocusedTrimDelayMs] unfocused with no active playback, drops CPU artwork caches, evicts
     * idle disk/metadata caches + ONNX sessions, runs one idle GC, and asks Windows to release
     * cold private working-set pages onto the Standby list.
     */
    fun onAppForegroundChanged(inForeground: Boolean) {
        if (inForeground) {
            unfocusedTrimGeneration.incrementAndGet()
            cancelPendingUnfocusedTrim()
            DesktopArtworkCaches.onAppBackgrounded(false)
            return
        }
        // Minimised/hidden windows already ran the immediate hidden trim; don't schedule a second pass.
        if (!windowVisible) return
        val gen = unfocusedTrimGeneration.incrementAndGet()
        synchronized(scheduleLock) {
            pendingUnfocusedTask?.cancel(false)
            pendingUnfocusedTask = unfocusedScheduler.schedule(
                { runCatching { performUnfocusedTrim(gen) } },
                UnfocusedTrimDelayMs,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun cancelPendingUnfocusedTrim() {
        synchronized(scheduleLock) {
            pendingUnfocusedTask?.cancel(false)
            pendingUnfocusedTask = null
        }
    }

    private fun isPlaybackBusy(): Boolean =
        DesktopArtworkCaches.isPlaybackActive ||
            com.nuvio.app.features.screensaver.DesktopScreensaver.playerActive

    private fun performUnfocusedTrim(generation: Long) {
        if (unfocusedTrimGeneration.get() != generation || isPlaybackBusy()) return
        DesktopArtworkCaches.onAppBackgrounded(true)
        evictCleanCachesNow()
        runCatching { Thread.sleep(ManagedBitmapReaperSettleMs) }
        if (unfocusedTrimGeneration.get() != generation || isPlaybackBusy()) return
        com.nuvio.app.core.ui.MemoryTrimLog.trim(reason = "app unfocused") { System.gc() }
        if (unfocusedTrimGeneration.get() != generation || isPlaybackBusy()) return
        trimWorkingSetNow(reason = "app unfocused")
    }

    private fun samplePrivateWorkingSetBytes(): Long {
        val out = LongArray(9) { -1L }
        return runCatching {
            if (NativePlayerBridge.processMemoryBreakdown(out)) out[2] else -1L
        }.getOrDefault(-1L)
    }

    private fun trimWorkingSetNow(reason: String) {
        val before = samplePrivateWorkingSetBytes()
        val trimmed = try {
            NativePlayerBridge.trimWorkingSet()
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: Throwable) {
            false
        }
        if (!trimmed) return
        val after = samplePrivateWorkingSetBytes()
        val mb = 1024L * 1024L
        log.i {
            "$reason working-set trim: privateWS ${if (before >= 0) "${before / mb}MB" else "?"} -> " +
                if (after >= 0) "${after / mb}MB" else "?"
        }
    }

    private fun evictCleanCachesNow() {
        val now = System.currentTimeMillis()
        runCatching { com.nuvio.app.core.storage.DesktopStorage.evictIdleStores(now, idleMs = 0L) }
        runCatching { com.nuvio.app.features.details.LightweightMetaDiskCache.evictIfIdle(now, idleMs = 0L) }
        runCatching { com.nuvio.app.features.tmdb.TmdbCardDiskCache.evictIfIdle(now, idleMs = 0L) }
        runCatching { com.nuvio.app.features.mdblist.MdbListMetadataService.evictIfIdle(now, idleMs = 0L) }
        runCatching { com.nuvio.app.features.home.components.HeroBackdropFramer.releaseIdleModels(now, idleMs = 0L) }
    }

    /**
     * Call once a full-player session has settled, after [DesktopArtworkCaches] has dropped to its
     * playback budgets. The collection that follows is what actually frees the native Skia pixels
     * behind the evicted artwork: their Java wrappers are only unreachable until a GC runs their
     * cleaners. Measured on Home after a 4K session: a concurrent cycle took private bytes from
     * 2,029 MB to 1,888 MB with the committed heap unchanged, and a full collection on top of it
     * only reached 1,874 MB — so the concurrent cycle `ExplicitGCInvokesConcurrent` gives us is
     * enough, and it has no stop-the-world pause to hide.
     *
     * On its own daemon thread because a concurrent explicit GC blocks its caller until the cycle
     * completes, and this is called from the UI's coroutine.
     */
    private val _playbackFirstFrameRendered = MutableStateFlow(false)
    /** True once the active player surface has rendered its first frame (`playbackRestart`). */
    val playbackFirstFrameRendered: StateFlow<Boolean> = _playbackFirstFrameRendered.asStateFlow()

    fun notePlaybackOpening() {
        _playbackFirstFrameRendered.value = false
    }

    fun notePlaybackFirstFrameRendered() {
        _playbackFirstFrameRendered.value = true
    }

    fun notePlaybackClosed() {
        _playbackFirstFrameRendered.value = false
    }

    private const val PlaybackMinuteMillis = 60_000L
    private const val PlaybackFiveMinuteExtraMillis = 240_000L
    private val playbackTrimGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    fun onPlaybackStarted() {
        val generation = playbackTrimGeneration.incrementAndGet()
        thread(isDaemon = true, name = "nuvio-playback-heap-trim") {
            evictCleanCachesNow()
            com.nuvio.app.core.ui.MemoryTrimLog.trim(reason = "playback started") { System.gc() }
            // Where the memory is, once the trim has settled and again when playback has filled its
            // buffers: so two builds or two sessions can be compared part by part, not by one total.
            com.nuvio.app.core.diagnostics.MemoryBreakdownSampler.log("playback start")
            runCatching { Thread.sleep(PlaybackMinuteMillis) }
            if (playbackTrimGeneration.get() != generation) return@thread
            com.nuvio.app.core.diagnostics.MemoryBreakdownSampler.log("playback +1 min")
            runCatching { Thread.sleep(PlaybackFiveMinuteExtraMillis) }
            if (playbackTrimGeneration.get() != generation || !DesktopArtworkCaches.isPlaybackActive) return@thread
            com.nuvio.app.core.diagnostics.MemoryBreakdownSampler.log("playback +5 min")
        }
    }
}
