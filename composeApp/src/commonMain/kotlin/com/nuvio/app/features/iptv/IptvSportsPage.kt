package com.nuvio.app.features.iptv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.livescores.LiveMatch
import com.nuvio.app.features.livescores.LiveScoreSettingsRepository
import com.nuvio.app.features.livescores.MatchPhase
import com.nuvio.app.features.livescores.teamNameKey
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * fork:live-tv-sports-hub - the Sports page: a strip of days (yesterday to six days ahead), then the day's matches of
 * the page's competitions (IptvSportFixtures) with the channels showing each (IptvSportMatch.candidatesFor, Fix Channel
 * included). Drawn by the wall: the days are Action tiles, the matches Match tiles, so the keys and the match page are
 * the wall's own. The rows are pure ([IptvSportsPage.rows], tested by IptvSportsPageTest).
 */
object IptvSportsPage {
    /** The sidebar section. Not in [IptvWall.SECTIONS]: its rows come from here, not from the wall model. */
    const val SECTION = "__sports__"
    private const val DAY_PREFIX = "sportday:"
    private const val MATCH_COLUMNS = 3
    private val SHORT_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d", Locale.ENGLISH)
    private val SHORT_MONTH_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)
    private val CLOCK_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    fun dayOf(actionId: String): LocalDate? =
        if (actionId.startsWith(DAY_PREFIX)) runCatching { LocalDate.parse(actionId.removePrefix(DAY_PREFIX)) }.getOrNull() else null

    fun dayLabel(day: LocalDate, today: LocalDate): String = when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        today.plusDays(1) -> "Tomorrow"
        else -> day.format(SHORT_DAY)
    }

    fun daySubLabel(day: LocalDate, today: LocalDate): String = when (day) {
        today, today.minusDays(1), today.plusDays(1) -> day.format(SHORT_DAY)
        else -> day.format(SHORT_MONTH_DAY)
    }

    private fun live(m: LiveMatch) = m.phase == MatchPhase.Live || m.phase == MatchPhase.HalfTime
    private fun over(m: LiveMatch) = m.phase == MatchPhase.Finished || m.phase == MatchPhase.Postponed

    private fun chunked(title: String, note: String?, items: List<IptvWallItem>): List<IptvWallRow> =
        items.chunked(MATCH_COLUMNS).mapIndexed { i, chunk -> IptvWallRow(title.takeIf { i == 0 }, note.takeIf { i == 0 }, MATCH_COLUMNS, chunk) }

    private fun count(n: Int) = if (n == 1) "1 match" else "$n matches"

    private fun kickoffSlot(match: LiveMatch, zone: ZoneId): String =
        match.startEpochMs?.takeIf { it > 0L }?.let { Instant.ofEpochMilli(it).atZone(zone).format(CLOCK_TIME) } ?: "TBD"

    /**
     * The page's rows for [day]. [favouriteKeys]: Live Scores' favourite teams ([teamNameKey]); their matches lead.
     * Matches are grouped chronologically as a kick-off timeline (Live now, then each kick-off slot, then Results).
     */
    fun rows(
        days: List<LocalDate>,
        day: LocalDate,
        today: LocalDate,
        matches: List<LiveMatch>,
        channelsFor: (LiveMatch) -> List<IptvSportMatch.Candidate>,
        favouriteKeys: Set<String>,
        loading: Boolean,
        noLeagues: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<IptvWallRow> = buildList {
        add(
            IptvWallRow(
                title = "Sports",
                note = null,
                columns = days.size,
                items = days.map { d ->
                    IptvWallItem.Action("$DAY_PREFIX$d", dayLabel(d, today), daySubLabel(d, today), selected = d == day, enabled = true)
                },
            ),
        )
        if (noLeagues) {
            add(IptvWallRow(null, null, 1, listOf(IptvWallItem.Note("sports:none", "No competitions picked",
                "Follow competitions under Settings > Live TV > Live scores and their matches appear here, with the channels showing them."))))
            return@buildList
        }
        if (matches.isEmpty()) {
            val text = if (loading) "Looking up the fixtures…" else "No matches in your competitions ${if (day == today) "today" else "on ${dayLabel(day, today)}"}."
            add(IptvWallRow(null, null, 1, listOf(IptvWallItem.Note("sports:empty", if (loading) "Loading" else "Nothing on", text))))
            return@buildList
        }
        fun tile(m: LiveMatch) = IptvWallItem.Match(m, channelsFor(m))
        val favourite = matches.filter { teamNameKey(it.home.name) in favouriteKeys || teamNameKey(it.away.name) in favouriteKeys }
        val rest = matches - favourite.toSet()
        if (favourite.isNotEmpty()) addAll(chunked("Your teams", count(favourite.size), favourite.map(::tile)))
        rest.filter(::live).takeIf { it.isNotEmpty() }?.let { addAll(chunked("Live now", count(it.size), it.map(::tile))) }
        val upcoming = rest.filter { it.phase == MatchPhase.Before }.sortedBy { it.startEpochMs ?: Long.MAX_VALUE }
        upcoming.groupBy { kickoffSlot(it, zone) }.forEach { (slot, group) ->
            addAll(chunked(slot, count(group.size), group.map(::tile)))
        }
        rest.filter(::over).takeIf { it.isNotEmpty() }?.let { addAll(chunked("Results", count(it.size), it.map(::tile))) }
    }
}

/** The Sports page's rows for [playlist] on [day] (null = today), kept fresh while the page is shown. */
@Composable
internal fun rememberIptvSportsRows(
    playlist: IptvPlaylist,
    merged: List<IptvMergedChannel>?,
    settings: IptvSettings,
    day: LocalDate?,
    now: Long,
    guideVersion: Int,
): List<IptvWallRow> {
    val zone = remember { ZoneId.systemDefault() }
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val shown = day ?: today
    val liveScores by LiveScoreSettingsRepository.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { LiveScoreSettingsRepository.ensureLoaded() }
    val leagues = remember(settings.sportLeagues, liveScores.followed) { IptvSportFixtureRules.leagues(settings.sportLeagues, liveScores.followed) }
    LaunchedEffect(leagues, shown) { IptvSportFixtures.keepFresh(leagues, shown) }
    val loaded by IptvSportFixtures.loaded.collectAsStateWithLifecycle()
    val favouriteKeys = remember(liveScores.favourites) { liveScores.favourites.mapTo(HashSet()) { teamNameKey(it.name) } }
    val tick = now / 30_000L
    val rows by produceState(emptyList<IptvWallRow>(), playlist.id, merged, leagues, shown, loaded, guideVersion, settings.sportLinks, settings.plays.size, favouriteKeys, tick) {
        value = withContext(Dispatchers.Default) {
            val at = System.currentTimeMillis()
            val matches = IptvSportFixtures.day(leagues, shown, zone)
            val channels = merged.orEmpty()
            val byRef = HashMap<String, IptvMergedChannel>()
            channels.forEach { channel -> channel.sources.forEach { byRef[IptvRepository.channelRef(playlist.id, it.key)] = channel } }
            // Only programmes around a match can show it: a couple of hours either side of the day's kick-offs.
            val starts = matches.mapNotNull { it.startEpochMs }
            val programmes = if (starts.isEmpty()) emptyList() else {
                val from = minOf(starts.min(), at) - 3 * 3_600_000L
                val to = starts.max() + 3 * 3_600_000L
                channels.flatMap { channel ->
                    iptvGuideEntries(playlist, channel).filter { it.endMs > from && it.startMs < to }.map { IptvWallProgramme(channel, it) }
                }
            }
            val prefix = IptvRepository.channelRef(playlist.id, "")
            val usualUids = (IptvUsuals.rank(settings.plays.filter { it.ref.startsWith(prefix) }, at) + settings.favourites)
                .asSequence().mapNotNull { byRef[it]?.primary?.uid }.distinct().take(8).toList()
            val fix = iptvSportFix(playlist, settings, byRef)
            IptvSportsPage.rows(
                days = IptvSportFixtureRules.days(today),
                day = shown,
                today = today,
                matches = matches,
                channelsFor = { match ->
                    // A finished match has no channel to go to (catch-up comes from its programme page later).
                    if (match.phase == MatchPhase.Finished) emptyList() else {
                        val (pinned, excluded) = fix(match)
                        IptvSportMatch.candidatesFor(match, programmes, at, usualUids, pinned, excluded)
                    }
                },
                favouriteKeys = favouriteKeys,
                loading = !IptvSportFixtures.settled(leagues, shown),
                noLeagues = leagues.isEmpty(),
                zone = zone,
            )
        }
    }
    return rows
}
