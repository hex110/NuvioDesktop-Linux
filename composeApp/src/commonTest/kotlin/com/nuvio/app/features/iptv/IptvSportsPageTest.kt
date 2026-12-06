package com.nuvio.app.features.iptv

import com.nuvio.app.features.livescores.LiveFeed
import com.nuvio.app.features.livescores.LiveMatch
import com.nuvio.app.features.livescores.LiveSport
import com.nuvio.app.features.livescores.LiveTeam
import com.nuvio.app.features.livescores.MatchPhase
import com.nuvio.app.features.livescores.teamNameKey
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IptvSportsPageTest {
    private val today = LocalDate.of(2026, 12, 5)
    private val days = IptvSportFixtureRules.days(today)
    private val utc = ZoneOffset.UTC

    private fun kickoff(hour: Int, minute: Int): Long =
        today.atTime(LocalTime.of(hour, minute)).toInstant(utc).toEpochMilli()

    private fun match(
        id: String,
        home: String,
        away: String,
        phase: MatchPhase,
        competition: String = "Premier League",
        startEpochMs: Long = kickoff(19, 45),
    ) = LiveMatch(
        feed = LiveFeed.Espn, id = id, sport = LiveSport.Football, competitionKey = null, competitionName = competition,
        home = LiveTeam(LiveSport.Football, "h$id", home), away = LiveTeam(LiveSport.Football, "a$id", away),
        homeScore = null, awayScore = null, phase = phase, statusName = "", clock = null, startEpochMs = startEpochMs,
    )

    private fun rows(day: LocalDate, matches: List<LiveMatch>, favourites: Set<String> = emptySet(), loading: Boolean = false, noLeagues: Boolean = false) =
        IptvSportsPage.rows(days, day, today, matches, { emptyList() }, favourites, loading, noLeagues, zone = utc)

    @Test
    fun `the strip names the near days and marks the one shown`() {
        val strip = rows(today, emptyList()).first().items.filterIsInstance<IptvWallItem.Action>()
        assertEquals(listOf("Yesterday", "Today", "Tomorrow", "Mon 7", "Tue 8", "Wed 9", "Thu 10", "Fri 11"), strip.map { it.label })
        assertEquals(listOf("Today"), strip.filter { it.selected }.map { it.label })
        assertEquals(today.plusDays(1), IptvSportsPage.dayOf(strip[2].id))
        assertNull(IptvSportsPage.dayOf("minutes:30"))
    }

    @Test
    fun `today puts favourites first, then live, kickoff slots, and results`() {
        val matches = listOf(
            match("1", "Arsenal", "Chelsea", MatchPhase.Finished),
            match("2", "Everton", "Fulham", MatchPhase.Live),
            match("3", "Liverpool", "Spurs", MatchPhase.Before, startEpochMs = kickoff(20, 0)),
            match("4", "Leeds", "Burnley", MatchPhase.Before, startEpochMs = kickoff(19, 30)),
        )
        val page = rows(today, matches, favourites = setOf(teamNameKey("Liverpool")))
        assertEquals(listOf("Sports", "Your teams", "Live now", "19:30", "Results"), page.map { it.title })
        assertEquals("1 match", page[1].note)
        assertEquals(listOf("3"), page[1].items.map { (it as IptvWallItem.Match).match.id })
        assertEquals(listOf("4"), page[3].items.map { (it as IptvWallItem.Match).match.id })
    }

    @Test
    fun `upcoming matches are grouped chronologically by kickoff slot, three to a row`() {
        val matches = (1..4).map { match("$it", "Home $it", "Away $it", MatchPhase.Before, startEpochMs = kickoff(19, 45)) } +
            match("9", "Rangers", "Celtic", MatchPhase.Before, "Scottish Premiership", startEpochMs = kickoff(19, 30))
        val page = rows(today.plusDays(2), matches)
        assertEquals(listOf("Sports", "19:30", "19:45", null), page.map { it.title })
        assertEquals(listOf(1, 3, 1), page.drop(1).map { it.items.size })
    }

    @Test
    fun `an empty day says why`() {
        assertTrue((rows(today, emptyList(), loading = true)[1].items.single() as IptvWallItem.Note).text.startsWith("Looking up"))
        assertEquals("Nothing on", (rows(today.plusDays(1), emptyList())[1].items.single() as IptvWallItem.Note).title)
        assertEquals("No competitions picked", (rows(today, emptyList(), noLeagues = true)[1].items.single() as IptvWallItem.Note).title)
    }
}
