package com.nuvio.app.features.iptv

import com.nuvio.app.features.livescores.LiveFeed
import com.nuvio.app.features.livescores.LiveMatch
import com.nuvio.app.features.livescores.LiveScoreCatalog
import com.nuvio.app.features.livescores.LiveSport
import com.nuvio.app.features.livescores.LiveTeam
import com.nuvio.app.features.livescores.MatchPhase
import com.nuvio.app.features.livescores.espnScoreboard
import com.nuvio.app.features.livescores.parseEspnScoreboard
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IptvSportFixturesTest {
    private val minute = 60_000L
    private val london = ZoneId.of("Europe/London")
    private val now = ZonedDateTime.of(2026, 12, 5, 14, 0, 0, 0, london).toInstant().toEpochMilli()

    private fun match(id: String, phase: MatchPhase, startMin: Long) = LiveMatch(
        feed = LiveFeed.Espn, id = id, sport = LiveSport.Football, competitionKey = "eng.1", competitionName = "Premier League",
        home = LiveTeam(LiveSport.Football, "h$id", "Home $id"), away = LiveTeam(LiveSport.Football, "a$id", "Away $id"),
        homeScore = null, awayScore = null, phase = phase, statusName = "", clock = null, startEpochMs = now + startMin * minute,
    )

    @Test
    fun `the page follows Live Scores until it has its own list`() {
        assertEquals(listOf("eng.1", "uefa.champions"), IptvSportFixtureRules.leagues(null, setOf("uefa.champions", "eng.1", "nope")).map { it.key })
        assertEquals(listOf("eng.2"), IptvSportFixtureRules.leagues(setOf("eng.2"), setOf("eng.1")).map { it.key })
    }

    @Test
    fun `a day needs the ESPN day either side, and the URL names one day`() {
        val day = LocalDate.of(2026, 12, 5)
        assertEquals(listOf(LocalDate.of(2026, 12, 4), day, LocalDate.of(2026, 12, 6)), IptvSportFixtureRules.espnDays(day))
        val pl = LiveScoreCatalog.byKey("eng.1")!!
        assertEquals(
            "https://site.api.espn.com/apis/site/v2/sports/soccer/eng.1/scoreboard?dates=20261205&limit=500",
            IptvSportFixtureRules.scoreboardUrl(pl, day),
        )
        assertEquals(8, IptvSportFixtureRules.days(day).size)
    }

    @Test
    fun `a college league asks for all of Division I, not ESPN's featured games`() {
        val day = LocalDate.of(2026, 12, 5)
        val ncaam = LiveScoreCatalog.byKey("ncaam")!!
        assertEquals(
            "https://site.api.espn.com/apis/site/v2/sports/basketball/mens-college-basketball/scoreboard?dates=20261205&limit=500&groups=50",
            IptvSportFixtureRules.scoreboardUrl(ncaam, day),
        )
        assertEquals("basketball/mens-college-basketball/scoreboard?groups=50", ncaam.espnScoreboard())
        assertEquals("soccer/esp.1/scoreboard", LiveScoreCatalog.byKey("esp.1")!!.espnScoreboard())
        // A college game is filed under its league, found by the id in ESPN's event uid.
        assertEquals("ncaah", LiveScoreCatalog.forEspnLeague(LiveSport.IceHockey, "91")?.key)
        assertEquals("usa.1", LiveScoreCatalog.forEspnLeague(LiveSport.Football, "770")?.key)
    }

    @Test
    fun `matches are sorted into the viewer's own days`() {
        val lateFriday = match("1", MatchPhase.Finished, -14 * 60 - 30) // Friday 23:30 in London
        val saturday = match("2", MatchPhase.Before, 60)
        val early = match("3", MatchPhase.Live, -30)
        val day = LocalDate.of(2026, 12, 5)
        assertEquals(listOf("3", "2"), IptvSportFixtureRules.onDay(listOf(saturday, lateFriday, early, saturday), day, london).map { it.id })
        // In Sydney (11 hours ahead) Friday 23:30 London is already Saturday morning.
        assertTrue("1" in IptvSportFixtureRules.onDay(listOf(lateFriday), day, ZoneId.of("Australia/Sydney")).map { it.id })
    }

    @Test
    fun `fixtures are asked for again sooner the closer the action`() {
        assertEquals(30_000L, IptvSportFixtureRules.refreshAfter(listOf(match("1", MatchPhase.Live, -20), match("2", MatchPhase.Before, 300)), now))
        assertEquals(minute, IptvSportFixtureRules.refreshAfter(listOf(match("1", MatchPhase.Before, 10)), now))
        assertEquals(minute, IptvSportFixtureRules.refreshAfter(listOf(match("1", MatchPhase.Before, -5)), now)) // late kick-off
        assertEquals(10 * minute, IptvSportFixtureRules.refreshAfter(listOf(match("1", MatchPhase.Before, 180)), now))
        assertEquals(180 * minute, IptvSportFixtureRules.refreshAfter(listOf(match("1", MatchPhase.Before, 3 * 24 * 60)), now))
        assertEquals(180 * minute, IptvSportFixtureRules.refreshAfter(emptyList(), now))
        assertEquals(720 * minute, IptvSportFixtureRules.refreshAfter(listOf(match("1", MatchPhase.Finished, -3000)), now, past = true))
    }

    @Test
    fun `a scoreboard match carries its broadcasters`() {
        val text = """
            {"leagues":[{"id":"700","name":"English Premier League"}],
             "events":[{"id":"9","uid":"s:600~l:700~e:9","date":"2026-12-05T15:00Z",
               "competitions":[{"date":"2026-12-05T15:00Z",
                 "status":{"type":{"name":"STATUS_SCHEDULED","state":"pre"}},
                 "broadcasts":[{"market":"national","names":["Peacock","USA Net"]}],
                 "geoBroadcasts":[{"media":{"shortName":"Peacock"}},{"media":{"shortName":"Universo"}}],
                 "competitors":[
                   {"homeAway":"home","score":"0","team":{"id":"1","displayName":"Arsenal","shortDisplayName":"Arsenal"}},
                   {"homeAway":"away","score":"0","team":{"id":"2","displayName":"Chelsea","shortDisplayName":"Chelsea"}}]}]}]}
        """.trimIndent()
        val parsed = parseEspnScoreboard(text, LiveSport.Football).single()
        assertEquals(listOf("Peacock", "USA Net", "Universo"), parsed.broadcasts)
        assertEquals("eng.1", parsed.competitionKey)
        assertEquals(MatchPhase.Before, parsed.phase)
    }
}
