package com.nuvio.app.features.player.desktop

import co.touchlab.kermit.Logger
import com.nuvio.app.features.home.components.HomeHeroTrailerGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.thread

/**
 * Tells the Home trailers whether Nuvio is the application in front ([HomeHeroTrailerGate.setAppForeground]).
 *
 * Asked of Windows rather than AWT: AWT's window focus moves to "lost" whenever keyboard focus goes into the
 * trailer's own WebView2 HUD or mpv window (non-AWT children), so clicking a trailer's mute button would read as
 * leaving the app. [NativePlayerBridge.isForegroundProcess] counts any window of this process as in front.
 *
 * A poll, as Windows has no foreground-change event short of a WinEvent hook: one cheap call every
 * [PollMillis]. Losing the foreground needs two polls in a row, because the foreground window is briefly
 * nobody's while Windows switches between two of ours (a dialog opening, the player taking over).
 */
internal object DesktopForegroundWatcher {
    private const val PollMillis = 400L
    private val log = Logger.withTag("ForegroundWatcher")

    @Volatile
    private var started = false

    private val _inForeground = MutableStateFlow(true)
    /** True while any Nuvio window is Windows' foreground process (immune to stale AWT focus). */
    val inForeground: StateFlow<Boolean> = _inForeground.asStateFlow()

    fun start() {
        if (started) return
        started = true
        thread(isDaemon = true, name = "nuvio-foreground-watch", priority = Thread.MIN_PRIORITY) {
            var published = true
            var awayPolls = 0
            while (true) {
                val inFront = try {
                    NativePlayerBridge.isForegroundProcess()
                } catch (_: UnsatisfiedLinkError) {
                    // An older bridge: leave the trailers as they were before this existed.
                    log.w { "player bridge has no isForegroundProcess; trailers ignore focus" }
                    HomeHeroTrailerGate.setAppForeground(true)
                    return@thread
                }
                awayPolls = if (inFront) 0 else awayPolls + 1
                val next = inFront || awayPolls < 2
                if (next != published) {
                    published = next
                    _inForeground.value = next
                    log.i { if (next) "Nuvio in front" else "another application in front" }
                    HomeHeroTrailerGate.setAppForeground(next)
                    DesktopIdleHeapTrim.onAppForegroundChanged(next)
                }
                try {
                    Thread.sleep(PollMillis)
                } catch (_: InterruptedException) {
                    return@thread
                }
            }
        }
    }
}
