package com.nuvio.app.features.library

import com.nuvio.app.core.i18n.localizedString
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.watched.WatchedItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import nuvio.composeapp.generated.resources.*

/**
 * The Library's History row: titles you watched, the most recently watched first, one card each, with the last
 * episode and when under the poster. Its arrow opens all of them (CatalogRepository serves
 * [LIBRARY_HISTORY_SECTION_TYPE] from the same function).
 *
 * Built from the watched history this device already holds ([com.nuvio.app.features.watched.WatchedRepository]):
 * plays and marks made here, Nuvio Sync's, and the history of the tracker that provides Continue Watching (Trakt,
 * SIMKL, MDBList), which is imported anyway. Showing it costs no request to any of them.
 */
internal const val LIBRARY_HISTORY_SECTION_TYPE = "library_history"

internal data class LibraryHistoryTitle(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val lastWatchedAtEpochMs: Long,
    /** The (season, episode) watched last, or null for a film or a whole-show mark. */
    val lastEpisode: Pair<Int, Int>?,
    /** The saved title, when it is in the library: its art and ids beat what a watched row carries. */
    val saved: LibraryItem? = null,
)

/**
 * One entry per title, most recently watched first. Rows with no time (a source that gave none) are not history
 * events and are left out. A show's own row names it; an episode row carries the episode's title and still, which
 * must not stand for the show ([com.nuvio.app.features.watched.toEpisodeWatchedItem]).
 */
internal fun libraryHistoryTitles(
    items: List<WatchedItem>,
    saved: Map<String, LibraryItem> = emptyMap(),
    /**
     * Metadata already held in memory for a title (MetaDetailsRepository.peekAny: what the hero, details page or a
     * row fetched), never a request. Shows watched episode by episode carry no poster of their own.
     */
    cached: (type: String, id: String) -> MetaDetails? = { _, _ -> null },
): List<LibraryHistoryTitle> {
    val showRows = HashMap<String, WatchedItem>()
    items.forEach { item -> if (item.season == null && item.episode == null) showRows.putIfAbsent(item.id, item) }
    val latest = LinkedHashMap<String, WatchedItem>()
    items.asSequence()
        .filter { it.markedAtEpochMs > 0 }
        .sortedByDescending { it.markedAtEpochMs }
        .forEach { item -> latest.putIfAbsent("${item.type}:${item.id}", item) }
    return latest.values.map { last ->
        val savedItem = saved[last.id]
        val showRow = showRows[last.id]
        val isEpisode = last.season != null && last.episode != null
        val meta = if (savedItem?.poster == null && showRow?.poster == null) cached(last.type, last.id) else null
        LibraryHistoryTitle(
            id = last.id,
            type = last.type,
            // With none of these, the episode row's own name is all there is (often the show's, from a tracker).
            name = savedItem?.name ?: showRow?.name ?: meta?.name?.takeIf { it.isNotBlank() } ?: last.name,
            poster = savedItem?.poster ?: showRow?.poster ?: meta?.poster?.takeIf { it.isNotBlank() }
                ?: last.poster.takeUnless { isEpisode },
            lastWatchedAtEpochMs = last.markedAtEpochMs,
            lastEpisode = if (isEpisode) last.season!! to last.episode!! else null,
            saved = savedItem,
        )
    }
}

/** "S2 E5 · Today · 21:40", "Sun 23 Nov", "Thu 4 Dec 2025": what the card's detail line says. */
internal fun LibraryHistoryTitle.caption(now: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val at = Instant.ofEpochMilli(lastWatchedAtEpochMs).atZone(zone)
    val time = at.format(DateTimeFormatter.ofPattern("HH:mm"))
    val date = at.toLocalDate()
    val whenText = when (ChronoUnit.DAYS.between(date, now)) {
        0L -> localizedString(Res.string.calendar_day_today, time)
        1L -> localizedString(Res.string.calendar_day_yesterday, time)
        else -> at.format(
            DateTimeFormatter.ofPattern(if (date.year == now.year) "EEE d MMM" else "EEE d MMM yyyy", Locale.getDefault()),
        )
    }
    val episode = lastEpisode?.let { (season, number) -> localizedString(Res.string.streams_episode_badge, season, number) }
    return listOfNotNull(episode, whenText).joinToString(" · ")
}

internal fun LibraryHistoryTitle.toMetaPreview(): MetaPreview {
    val imdbId = id.takeIf { it.startsWith("tt") }?.substringBefore(':')
    val item = saved ?: LibraryItem(
        id = id,
        type = type,
        name = name,
        // Nothing else had art: the IMDb id's poster, as the Library's own cards fall back to (basePoster).
        poster = poster ?: imdbId?.let { "https://images.metahub.space/poster/medium/$it/img" },
        imdbId = imdbId,
        savedAtEpochMs = lastWatchedAtEpochMs,
    )
    return item.toMetaPreview().copy(releaseInfo = caption())
}

/**
 * The row, or null with nothing watched. It holds every title: with See more arrows off the row scrolls through
 * all of them, as the other Library rows do; with it on, the shelf shows its usual preview and the arrow opens the rest.
 * (It used to stop at 60, which on an imported SIMKL history reached back about two weeks.)
 */
internal fun libraryHistorySection(titles: List<LibraryHistoryTitle>): HomeCatalogSection? {
    if (titles.isEmpty()) return null
    return HomeCatalogSection(
        key = "library_$LIBRARY_HISTORY_SECTION_TYPE",
        title = localizedString(Res.string.library_history_title),
        subtitle = "",
        addonName = "",
        target = CatalogTarget.Library(
            contentType = titles.first().type,
            sectionType = LIBRARY_HISTORY_SECTION_TYPE,
        ),
        items = titles.map { it.toMetaPreview() },
        availableItemCount = titles.size,
        hasMore = false,
        // All loaded, nothing to fetch: marks the row as one that scrolls on rather than a capped preview.
        paginates = true,
    )
}
