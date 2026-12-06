package com.nuvio.app.features.iptv

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.livescores.LiveCompetition
import com.nuvio.app.features.livescores.LiveMatch
import com.nuvio.app.features.livescores.LiveScoreCatalog
import com.nuvio.app.features.livescores.MatchPhase
import com.nuvio.app.features.livescores.parseEspnScoreboard
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/*
 * fork:live-tv-sports-hub - the Sports page's fixtures: every match of the page's competitions on the day being
 * looked at, whether or not Live Scores is switched on. ESPN's scoreboard answers one day at a time (a `dates=FROM-TO`
 * range is refused with HTTP 400, checked Dec 3, 2026), and its days are US Eastern, so a viewer's day needs that ESPN
 * day and the one either side; each (competition, ESPN day) is fetched once and kept, so moving along the strip reuses
 * them. Held in memory only: the page asks again when it is opened after a restart.
 *
 * How often one is asked again depends on what it holds (see [IptvSportFixtureRules.refreshAfter]): every 30 s while a
 * match is live, every minute just before kick-off, every 10 minutes on a match day, every three hours otherwise, and
 * twelve hours for a past day that is all finished. Only while the page runs [keepFresh]; nothing polls in the background.
 */

/** The pure rules: which competitions, which days, how fresh. Tested by IptvSportFixturesTest. */
object IptvSportFixtureRules {
    const val DAYS_BACK = 1L
    const val DAYS_AHEAD = 6L
    private const val MINUTE = 60_000L
    private val ESPN_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")

    /** The page's competitions: its own list when one was picked, else what Live Scores follows. ESPN-backed only. */
    fun leagues(chosen: Set<String>?, followed: Set<String>): List<LiveCompetition> =
        (chosen ?: followed).mapNotNull(LiveScoreCatalog::byKey).filter { it.espnPath != null }
            .sortedBy { c -> LiveScoreCatalog.competitions.indexOf(c) }

    /** The days on the strip, yesterday first. */
    fun days(today: LocalDate): List<LocalDate> = (-DAYS_BACK..DAYS_AHEAD).map { today.plusDays(it) }

    /** The ESPN days that can hold a match on the viewer's [day]: ESPN's days are US Eastern, so the one either side too. */
    fun espnDays(day: LocalDate): List<LocalDate> = listOf(day.minusDays(1), day, day.plusDays(1))

    fun espnDay(day: LocalDate): String = day.format(ESPN_DAY)

    fun scoreboardUrl(competition: LiveCompetition, espnDay: LocalDate): String? = competition.espnPath?.let {
        "https://site.api.espn.com/apis/site/v2/sports/$it/scoreboard?dates=${espnDay(espnDay)}&limit=500"
    }

    /** What one (competition, ESPN day) is kept under. */
    fun cacheKey(competition: LiveCompetition, espnDay: LocalDate): String = "${competition.key}|${espnDay(espnDay)}"

    /** How long one ESPN day of a competition stays fresh, from what it holds. [past]: the day is over (before yesterday). */
    fun refreshAfter(matches: List<LiveMatch>, now: Long, past: Boolean = false): Long {
        if (past && matches.all { it.phase == MatchPhase.Finished || it.phase == MatchPhase.Postponed }) return 12 * 60 * MINUTE
        fun startsWithin(ms: Long) = matches.any { m ->
            m.phase == MatchPhase.Before && m.startEpochMs != null && m.startEpochMs - now in -60 * MINUTE..ms
        }
        return when {
            matches.any { it.phase == MatchPhase.Live || it.phase == MatchPhase.HalfTime } -> 30_000L
            startsWithin(15 * MINUTE) -> MINUTE
            startsWithin(12 * 60 * MINUTE) -> 10 * MINUTE
            else -> 3 * 60 * MINUTE
        }
    }

    /** [matches] that start on [day] in [zone], earliest first; one entry per match. */
    fun onDay(matches: Collection<LiveMatch>, day: LocalDate, zone: ZoneId): List<LiveMatch> =
        matches.filter { m -> m.startEpochMs?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } == day }
            .distinctBy { it.id }
            .sortedWith(compareBy<LiveMatch> { it.startEpochMs ?: Long.MAX_VALUE }.thenBy { it.home.name })
}

object IptvSportFixtures {
    private val log = Logger.withTag("SportFixtures")

    /** One ESPN day of a competition, and when it was fetched (for [IptvSportFixtureRules.refreshAfter]). */
    data class Loaded(val matches: List<LiveMatch>, val fetchedAt: Long, val past: Boolean, val failed: Boolean = false)

    private val _loaded = MutableStateFlow<Map<String, Loaded>>(emptyMap())

    /** By [IptvSportFixtureRules.cacheKey]. One that has never been asked for is missing. */
    val loaded: StateFlow<Map<String, Loaded>> = _loaded.asStateFlow()

    private val gate = Semaphore(4)

    private fun keys(competitions: List<LiveCompetition>, day: LocalDate): List<Pair<LiveCompetition, LocalDate>> =
        competitions.flatMap { c -> IptvSportFixtureRules.espnDays(day).map { c to it } }

    /** The matches of [competitions] on [day] in [zone], earliest first. */
    fun day(competitions: List<LiveCompetition>, day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<LiveMatch> {
        val held = _loaded.value
        return IptvSportFixtureRules.onDay(keys(competitions, day).flatMap { (c, d) -> held[IptvSportFixtureRules.cacheKey(c, d)]?.matches.orEmpty() }, day, zone)
    }

    /** Whether every request [day] needs has had an answer (or failed): the page can stop saying "Loading". */
    fun settled(competitions: List<LiveCompetition>, day: LocalDate): Boolean {
        val held = _loaded.value
        return keys(competitions, day).all { (c, d) -> IptvSportFixtureRules.cacheKey(c, d) in held }
    }

    /** Fetches what [day] needs that is due; returns when the next one is due. */
    suspend fun refreshDue(competitions: List<LiveCompetition>, day: LocalDate, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val needed = keys(competitions, day)
        val held = _loaded.value
        val due = needed.filter { (c, d) -> held[IptvSportFixtureRules.cacheKey(c, d)]?.let { now - it.fetchedAt >= wait(it, now) } ?: true }
        coroutineScope {
            due.map { (c, d) -> async { gate.withPermit { fetch(c, d, past = d < today.minusDays(1), now = now) } } }.awaitAll()
        }
        val after = _loaded.value
        return needed.minOfOrNull { (c, d) -> after[IptvSportFixtureRules.cacheKey(c, d)]?.let { it.fetchedAt + wait(it, now) } ?: (now + 60_000L) }
            ?: (now + 3_600_000L)
    }

    /** Keeps [day] of [competitions] fresh for as long as the caller runs (the Sports page's LaunchedEffect, keyed on the day). */
    suspend fun keepFresh(competitions: List<LiveCompetition>, day: LocalDate) {
        if (competitions.isEmpty()) return
        while (true) {
            val next = refreshDue(competitions, day, System.currentTimeMillis())
            delay((next - System.currentTimeMillis()).coerceIn(15_000L, 3_600_000L))
        }
    }

    /** A failed fetch is tried again after a minute, whatever it held before. */
    private fun wait(loaded: Loaded, now: Long): Long =
        if (loaded.failed) 60_000L else IptvSportFixtureRules.refreshAfter(loaded.matches, now, loaded.past)

    private suspend fun fetch(competition: LiveCompetition, espnDay: LocalDate, past: Boolean, now: Long) {
        val key = IptvSportFixtureRules.cacheKey(competition, espnDay)
        val url = IptvSportFixtureRules.scoreboardUrl(competition, espnDay) ?: return
        val text = try {
            withTimeoutOrNull(15_000L) {
                httpRequestRaw(
                    method = "GET",
                    url = url,
                    headers = mapOf("Accept" to "application/json", "User-Agent" to "Mozilla/5.0 NuvioHTPC"),
                    body = "",
                    allowLargeResponse = true,
                    callTimeoutMs = 12_000L,
                )
            }?.takeIf { it.status in 200..299 }?.body
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            log.i { "Fixtures for ${competition.key} failed: ${error.message}" }
            null
        }
        if (text == null) {
            // Keep what was there; only the time of the next try changes.
            _loaded.update { it + (key to (it[key]?.copy(fetchedAt = now, failed = true) ?: Loaded(emptyList(), now, past, failed = true))) }
            return
        }
        val matches = parseEspnScoreboard(text, competition.sport)
            .map { if (it.competitionName == null) it.copy(competitionName = competition.name) else it }
        _loaded.update { it + (key to Loaded(matches, now, past)) }
    }
}
