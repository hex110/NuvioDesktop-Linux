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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.iptv_sports_live_now
import nuvio.composeapp.generated.resources.iptv_sports_loading
import nuvio.composeapp.generated.resources.iptv_sports_loading_more
import nuvio.composeapp.generated.resources.iptv_sports_match_many
import nuvio.composeapp.generated.resources.iptv_sports_match_one
import nuvio.composeapp.generated.resources.iptv_sports_no_competitions_body
import nuvio.composeapp.generated.resources.iptv_sports_no_competitions_title
import nuvio.composeapp.generated.resources.iptv_sports_no_matches_day
import nuvio.composeapp.generated.resources.iptv_sports_no_matches_today
import nuvio.composeapp.generated.resources.iptv_sports_nothing_on
import nuvio.composeapp.generated.resources.iptv_sports_results
import nuvio.composeapp.generated.resources.iptv_sports_title
import nuvio.composeapp.generated.resources.iptv_sports_today
import nuvio.composeapp.generated.resources.iptv_sports_tomorrow
import nuvio.composeapp.generated.resources.iptv_sports_yesterday
import nuvio.composeapp.generated.resources.iptv_sports_your_teams
import nuvio.composeapp.generated.resources.iptv_stage_looking_up_fixtures
import org.jetbrains.compose.resources.stringResource

/*
 * fork:live-tv-sports-hub - the Sports page: a strip of days (yesterday to six days ahead), then the day's matches of
 * the page's competitions (IptvSportFixtures) with the channels showing each (IptvSportMatch.candidatesFor, Fix Channel
 * included). Drawn by the wall: the days are Action tiles, the matches Match tiles, so the keys and the match page are
 * the wall's own. The rows are pure ([IptvSportsPage.rows], tested by IptvSportsPageTest).
 */
data class IptvSportsLabels(
    val title: String = "Sports",
    val loadingMore: String = "Loading more…",
    val today: String = "Today",
    val yesterday: String = "Yesterday",
    val tomorrow: String = "Tomorrow",
    val noCompetitionsTitle: String = "No competitions picked",
    val noCompetitionsBody: String = "Follow competitions under Settings > Live TV > Live scores and their matches appear here, with the channels showing them.",
    val lookingUpFixtures: String = "Looking up the fixtures…",
    val loading: String = "Loading",
    val nothingOn: String = "Nothing on",
    val noMatchesToday: String = "No matches in your competitions today.",
    val noMatchesDayTemplate: String = "No matches in your competitions on %1\$s.",
    val yourTeams: String = "Your teams",
    val liveNow: String = "Live now",
    val results: String = "Results",
    val oneMatch: String = "1 match",
    val manyMatchesTemplate: String = "%1\$d matches",
)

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

    fun dayLabel(day: LocalDate, today: LocalDate, labels: IptvSportsLabels = IptvSportsLabels()): String = when (day) {
        today -> labels.today
        today.minusDays(1) -> labels.yesterday
        today.plusDays(1) -> labels.tomorrow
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

    private fun count(n: Int, labels: IptvSportsLabels) =
        if (n == 1) labels.oneMatch else labels.manyMatchesTemplate.replace("%1\$d", n.toString())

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
        labels: IptvSportsLabels = IptvSportsLabels(),
    ): List<IptvWallRow> = buildList {
        add(
            IptvWallRow(
                title = labels.title,
                // Some competitions still to answer while others' matches already show.
                note = if (loading && matches.isNotEmpty() && !noLeagues) labels.loadingMore else null,
                columns = days.size,
                items = days.map { d ->
                    IptvWallItem.Action("$DAY_PREFIX$d", dayLabel(d, today, labels), daySubLabel(d, today), selected = d == day, enabled = true)
                },
            ),
        )
        if (noLeagues) {
            add(IptvWallRow(null, null, 1, listOf(IptvWallItem.Note("sports:none", labels.noCompetitionsTitle, labels.noCompetitionsBody))))
            return@buildList
        }
        if (matches.isEmpty()) {
            val text = if (loading) {
                labels.lookingUpFixtures
            } else if (day == today) {
                labels.noMatchesToday
            } else {
                labels.noMatchesDayTemplate.replace("%1\$s", dayLabel(day, today, labels))
            }
            add(IptvWallRow(null, null, 1, listOf(IptvWallItem.Note("sports:empty", if (loading) labels.loading else labels.nothingOn, text))))
            return@buildList
        }
        fun tile(m: LiveMatch) = IptvWallItem.Match(m, channelsFor(m))
        val favourite = matches.filter { teamNameKey(it.home.name) in favouriteKeys || teamNameKey(it.away.name) in favouriteKeys }
        val rest = matches - favourite.toSet()
        if (favourite.isNotEmpty()) addAll(chunked(labels.yourTeams, count(favourite.size, labels), favourite.map(::tile)))
        rest.filter(::live).takeIf { it.isNotEmpty() }?.let { addAll(chunked(labels.liveNow, count(it.size, labels), it.map(::tile))) }
        val upcoming = rest.filter { it.phase == MatchPhase.Before }.sortedBy { it.startEpochMs ?: Long.MAX_VALUE }
        upcoming.groupBy { kickoffSlot(it, zone) }.forEach { (slot, group) ->
            addAll(chunked(slot, count(group.size, labels), group.map(::tile)))
        }
        rest.filter(::over).takeIf { it.isNotEmpty() }?.let { addAll(chunked(labels.results, count(it.size, labels), it.map(::tile))) }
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
    // The rest of the strip, once the day first shown has answered (or after a few seconds), so moving along it is instant.
    LaunchedEffect(leagues, today) {
        withTimeoutOrNull(5_000L) { IptvSportFixtures.loaded.first { IptvSportFixtures.settled(leagues, shown) } }
        IptvSportFixtures.prefetch(leagues, IptvSportFixtureRules.days(today), shown, zone)
    }
    val favouriteKeys = remember(liveScores.favourites) { liveScores.favourites.mapTo(HashSet()) { teamNameKey(it.name) } }
    val labels = IptvSportsLabels(
        title = stringResource(Res.string.iptv_sports_title),
        loadingMore = stringResource(Res.string.iptv_sports_loading_more),
        today = stringResource(Res.string.iptv_sports_today),
        yesterday = stringResource(Res.string.iptv_sports_yesterday),
        tomorrow = stringResource(Res.string.iptv_sports_tomorrow),
        noCompetitionsTitle = stringResource(Res.string.iptv_sports_no_competitions_title),
        noCompetitionsBody = stringResource(Res.string.iptv_sports_no_competitions_body),
        lookingUpFixtures = stringResource(Res.string.iptv_stage_looking_up_fixtures),
        loading = stringResource(Res.string.iptv_sports_loading),
        nothingOn = stringResource(Res.string.iptv_sports_nothing_on),
        noMatchesToday = stringResource(Res.string.iptv_sports_no_matches_today),
        noMatchesDayTemplate = stringResource(Res.string.iptv_sports_no_matches_day, "%1\$s"),
        yourTeams = stringResource(Res.string.iptv_sports_your_teams),
        liveNow = stringResource(Res.string.iptv_sports_live_now),
        results = stringResource(Res.string.iptv_sports_results),
        oneMatch = stringResource(Res.string.iptv_sports_match_one),
        manyMatchesTemplate = stringResource(Res.string.iptv_sports_match_many, 0).replace("0", "%1\$d"),
    )
    val tick = now / 30_000L
    val computed by produceState<Pair<LocalDate, List<IptvWallRow>>?>(null, playlist.id, merged, leagues, shown, guideVersion, settings.sportLinks, settings.plays.size, favouriteKeys, labels, tick) {
        // Rebuilt when one of this day's own fetches lands, not on every fetch (the strip's prefetch lands dozens), and
        // each build runs to the end before the next starts: restarting on each answer, as before, meant a build that
        // goes through the whole guide was cancelled over and over and the page said Loading until the fetching stopped.
        IptvSportFixtures.loaded.map { IptvSportFixtures.dayVersion(leagues, shown, it) }.distinctUntilChanged().conflate().collect {
            value = shown to withContext(Dispatchers.Default) {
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
                    val found = ArrayList<IptvWallProgramme>()
                    channels.forEachIndexed { i, channel ->
                        // A day clicked meanwhile drops this build rather than waiting for it.
                        if (i % 1_024 == 0) ensureActive()
                        iptvGuideEntries(playlist, channel).forEach { if (it.endMs > from && it.startMs < to) found += IptvWallProgramme(channel, it) }
                    }
                    found
                }
                val prefix = IptvRepository.channelRef(playlist.id, "")
                val usualUids = (IptvUsuals.rank(settings.plays.filter { it.ref.startsWith(prefix) }, at) + settings.favourites)
                    .asSequence().mapNotNull { byRef[it]?.primary?.uid }.distinct().take(8).toList()
                val fix = iptvSportFix(playlist, settings, byRef)
                // fork:live-tv-sport-names - event channels named for the game, which often have no guide.
                val names = if (matches.isEmpty()) null else IptvSportMatch.ChannelNames.of(channels)
                IptvSportsPage.rows(
                    days = IptvSportFixtureRules.days(today),
                    day = shown,
                    today = today,
                    matches = matches,
                    channelsFor = { match ->
                        // A finished match has no channel to go to (catch-up comes from its programme page later).
                        if (match.phase == MatchPhase.Finished) emptyList() else {
                            val (pinned, excluded) = fix(match)
                            IptvSportMatch.candidatesFor(match, programmes, at, usualUids, pinned, excluded, names)
                        }
                    },
                    favouriteKeys = favouriteKeys,
                    loading = !IptvSportFixtures.settled(leagues, shown),
                    noLeagues = leagues.isEmpty(),
                    zone = zone,
                    labels = labels,
                )
            }
        }
    }
    val done = computed
    if (done != null && done.first == shown) return done.second
    // A day just picked and not worked out yet: mark it on the strip at once, and say it is loading rather than
    // leave the last day's matches up under it.
    return remember(shown, today, leagues, done, labels) {
        val strip = IptvSportsPage.rows(
            days = IptvSportFixtureRules.days(today), day = shown, today = today, matches = emptyList(),
            channelsFor = { emptyList() }, favouriteKeys = emptySet(), loading = true, noLeagues = leagues.isEmpty(), zone = zone, labels = labels,
        )
        // Already held (the strip was fetched ahead): keep the last day's rows for the moment it takes, without a flash.
        if (done != null && IptvSportFixtures.settled(leagues, shown)) strip.take(1) + done.second.drop(1) else strip
    }
}
