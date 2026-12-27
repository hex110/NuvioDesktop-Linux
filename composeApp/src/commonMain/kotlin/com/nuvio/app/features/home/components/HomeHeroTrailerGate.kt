package com.nuvio.app.features.home.components

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.TimeSource

/**
 * Gates the TV-mode hero trailer auto-play timer so it only counts down while the user is
 * genuinely dwelling on the home screen:
 *
 * - [focusNonce] increments on every focus move, so navigating to another item (even rows
 *   without an adaptive hero, like continue watching) restarts the dwell timer instead of
 *   accumulating toward an unwanted auto-play.
 * - [homeActive] is false whenever the home tab isn't the foreground screen, so leaving for
 *   settings/search/etc. resets the timer and it never fires the moment you return. It is also
 *   false while the window is minimised or hidden to the tray ([setWindowVisible]): a trailer
 *   nobody can see would otherwise keep playing, and the hero keep rotating and loading the next
 *   one, for as long as Nuvio sits in the background (a Dec 2026 report of ~135 MB an hour idle).
 *   And while another application is in front ([setAppForeground]): alt-tabbing away leaves the
 *   window on screen, so the visibility check alone let a queued trailer start behind the other app.
 * - [startupGraceRemainingMillis] swallows the dwell time accumulated during the app's first
 *   few seconds, so a trailer never auto-plays while continue-watching and other home assets
 *   are still loading and focus has settled on the hero by default rather than by intent.
 */
object HomeHeroTrailerGate {
    /** Dwell time during this window after startup does not count toward auto-play. */
    const val StartupGraceMillis = 5_000L

    // Anchored at first access, which is the home screen's first composition — i.e. when the
    // initial assets begin loading.
    private val startupMark = TimeSource.Monotonic.markNow()

    private val _focusNonce = MutableStateFlow(0)
    val focusNonce: StateFlow<Int> = _focusNonce.asStateFlow()

    private var screenActive = true
    private var windowVisible = true
    private var appForeground = true
    private val _homeActive = MutableStateFlow(true)
    val homeActive: StateFlow<Boolean> = _homeActive.asStateFlow()

    private val _appInView = MutableStateFlow(true)
    /** True while the window is visible (not minimized/hidden) AND Nuvio is the foreground app. */
    val appInView: StateFlow<Boolean> = _appInView.asStateFlow()

    private var catalogActive = false
    private val _hoverCardActive = MutableStateFlow(true)

    /**
     * Whether a poster's hover card may play its trailer: wherever [homeActive] allows one, and on a row's See more
     * page. Separate from [homeActive], which would let the hero left composed under that page start its own.
     */
    val hoverCardActive: StateFlow<Boolean> = _hoverCardActive.asStateFlow()

    fun notifyFocusChanged() {
        _focusNonce.value += 1
    }

    /** [catalogActive]: a row's See more page is in front instead, with nothing open over it. */
    fun setHomeActive(active: Boolean, catalogActive: Boolean = false) = synchronized(this) {
        screenActive = active
        this.catalogActive = catalogActive
        publish()
    }

    /** False while the window is minimised or hidden to the tray; called on the AWT thread. */
    fun setWindowVisible(visible: Boolean) = synchronized(this) {
        windowVisible = visible
        publish()
    }

    /** False while another application's window is in front (DesktopForegroundWatcher); any thread. */
    fun setAppForeground(foreground: Boolean) = synchronized(this) {
        appForeground = foreground
        publish()
    }

    private fun publish() {
        val inView = windowVisible && appForeground
        _appInView.value = inView
        _homeActive.value = screenActive && inView
        _hoverCardActive.value = (screenActive || catalogActive) && inView
    }

    /** Milliseconds the dwell timer must additionally wait out before counting, or 0 once past. */
    fun startupGraceRemainingMillis(): Long =
        (StartupGraceMillis - startupMark.elapsedNow().inWholeMilliseconds).coerceAtLeast(0L)
}
