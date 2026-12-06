package com.nuvio.app.features.showcase

import co.touchlab.kermit.Logger
import com.nuvio.app.features.discover.TmdbBrowse
import com.nuvio.app.features.discover.TmdbBrowseMedia
import com.nuvio.app.features.discover.TmdbBrowseQuery
import com.nuvio.app.features.discover.TmdbBrowseSort
import com.nuvio.app.features.discover.tmdbBrowseRegion
import com.nuvio.app.features.home.HomeRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.library.LibraryClock
import com.nuvio.app.features.screensaver.SHOWCASE_SOURCE_TRENDING
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Showcase: trailers full screen, one after another, for a TV left on with Nuvio open. Started by
 * the idle timer (Settings > Screensaver > Showcase, desktop `DesktopScreensaver`), the tray menu or
 * its shortcut; drawn by [ShowcaseHost] above every screen. Any input ends it.
 *
 * This object only holds whether it is on. App publishes [blocked] (the player, game mode, the
 * launch overlay): Showcase never starts over those, and stops if one of them comes up.
 */
object ShowcaseController {
    private val log = Logger.withTag("Showcase")

    enum class Trigger { Idle, Manual }

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    /** What started the current run; null while off. */
    @Volatile
    var trigger: Trigger? = null
        private set

    /** Wall time the current run started, for the idle timer to tell new input from the input that started it. */
    @Volatile
    var startedAtMs: Long = 0L
        private set

    @Volatile
    private var blocked = false

    /** Titles shown this session, newest last, so the next lap starts with ones not seen yet. */
    private val shown = LinkedHashMap<String, Long>()

    fun setBlocked(value: Boolean) {
        blocked = value
        if (value && _active.value) stop("blocked")
    }

    /** Starts Showcase unless something is in the way; true when it is (now) on. */
    fun start(trigger: Trigger): Boolean {
        if (blocked) {
            log.i { "not started ($trigger): the player or another full-screen view is up" }
            return false
        }
        if (_active.value) return true
        this.trigger = trigger
        startedAtMs = System.currentTimeMillis()
        log.i { "started ($trigger)" }
        _active.value = true
        return true
    }

    /** Why the last run ended ([STOP_OPENED_DETAILS] when it handed over to a title's details); null before any. */
    @Volatile
    var lastStopReason: String? = null
        private set

    const val STOP_OPENED_DETAILS = "opened details"

    fun stop(reason: String) {
        if (!_active.value) return
        log.i { "stopped ($reason)" }
        lastStopReason = reason
        trigger = null
        _active.value = false
    }

    internal fun recordShown(item: MetaPreview) = synchronized(shown) {
        val key = "${item.type}:${item.id}"
        shown.remove(key)
        shown[key] = LibraryClock.nowEpochMs()
        while (shown.size > 500) shown.remove(shown.keys.first())
    }

    internal fun shownSnapshot(): Map<String, Long> = synchronized(shown) { LinkedHashMap(shown) }
}

/** The titles for one lap: [source]'s, shuffled, with the ones already shown this session at the back. */
internal object ShowcaseLineup {
    private val log = Logger.withTag("Showcase")
    private const val TRENDING_PER_KIND = 20

    suspend fun build(source: String, shownAt: Map<String, Long>): List<MetaPreview> {
        val titles = (if (source != SHOWCASE_SOURCE_TRENDING) catalog(source) else emptyList())
            .ifEmpty { trending() }
        return orderForLap(titles, shownAt)
    }

    /** Distinct films and shows, shuffled, then the ones in [shownAt] oldest first. */
    internal fun orderForLap(titles: List<MetaPreview>, shownAt: Map<String, Long>): List<MetaPreview> {
        val playable = titles
            .filter { it.type == "movie" || it.type == "series" }
            .distinctBy { "${it.type}:${it.id}" }
            .shuffled()
        val (seen, fresh) = playable.partition { "${it.type}:${it.id}" in shownAt }
        return fresh + seen.sortedBy { shownAt.getValue("${it.type}:${it.id}") }
    }

    /** The Home row with [key], as loaded; empty when it is not on Home (any more). */
    private fun catalog(key: String): List<MetaPreview> {
        val section = HomeRepository.uiState.value.sections.firstOrNull { it.key == key }
        if (section == null) log.i { "Home row $key not found; using trending" }
        return section?.items.orEmpty()
    }

    private suspend fun trending(): List<MetaPreview> = coroutineScope {
        val region = runCatching { tmdbBrowseRegion() }.getOrDefault("US")
        val kinds = listOf(TmdbBrowseMedia.Movie, TmdbBrowseMedia.Tv).map { media ->
            async {
                runCatching {
                    TmdbBrowse.browse(TmdbBrowseQuery(media = media, sort = TmdbBrowseSort.Trending), 1, region)
                        .items.take(TRENDING_PER_KIND)
                }.onFailure { log.w { "trending ${media.name} failed: ${it.message}" } }
                    .getOrDefault(emptyList())
            }
        }.awaitAll()
        // Films and shows taking turns, rather than all of one then the other.
        val (movies, shows) = kinds[0] to kinds[1]
        (0 until maxOf(movies.size, shows.size)).flatMap { listOfNotNull(movies.getOrNull(it), shows.getOrNull(it)) }
    }
}
