package com.nuvio.app.features.iptv

import com.nuvio.app.features.livescores.LiveFeed
import com.nuvio.app.features.livescores.LiveMatch
import com.nuvio.app.features.livescores.LiveSport
import com.nuvio.app.features.livescores.LiveTeam
import com.nuvio.app.features.livescores.MatchPhase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IptvSportLinksTest {
    private val minute = 60_000L
    private val now = 1_800_000_000_000L

    private fun merged(uid: Int, name: String) =
        IptvMergedChannel(listOf(IptvChannel(uid = uid, key = "k$uid", num = uid, name = name, categoryId = "c", streamId = "$uid")))

    private fun entry(title: String, startMin: Long, lengthMin: Long) = IptvEpgEntry(title, now + startMin * minute, now + (startMin + lengthMin) * minute, null)

    private val game = LiveMatch(
        feed = LiveFeed.Espn, id = "401", sport = LiveSport.Football, competitionKey = "eng.1", competitionName = "Premier League",
        home = LiveTeam(LiveSport.Football, "h", "Manchester United", "Man United"), away = LiveTeam(LiveSport.Football, "a", "Liverpool"),
        homeScore = 0, awayScore = 0, phase = MatchPhase.Live, statusName = "", clock = "12'", startEpochMs = now - 12 * minute,
    )

    private fun link(scope: IptvSportLinkScope, key: String, channelKey: String, at: Long = now, playlist: String = "p") =
        IptvSportLink(scope, key, "$playlist:$channelKey", at = at)

    @Test
    fun `a game has one picked channel, and picking it takes back a not`() {
        var links = IptvSportLinks.add(emptyList(), link(IptvSportLinkScope.NotGame, "401", "k2"), now)
        links = IptvSportLinks.add(links, link(IptvSportLinkScope.NotGame, "401", "k3"), now)
        links = IptvSportLinks.add(links, link(IptvSportLinkScope.Game, "401", "k1"), now)
        links = IptvSportLinks.add(links, link(IptvSportLinkScope.Game, "401", "k2"), now)
        assertEquals(listOf("k2"), IptvSportLinks.pinned(links, game, "p"))
        assertEquals(setOf("k3"), IptvSportLinks.excluded(links, game, "p"))
    }

    @Test
    fun `old game links go, team links stay`() {
        val old = now - IptvSportLinks.GAME_KEEP_MS - 1
        var links = listOf(link(IptvSportLinkScope.Game, "300", "k1", at = old), link(IptvSportLinkScope.Team, "liverpool", "k5", at = old))
        links = IptvSportLinks.add(links, link(IptvSportLinkScope.NotGame, "401", "k2"), now)
        assertEquals(listOf(IptvSportLinkScope.Team, IptvSportLinkScope.NotGame), links.map { it.scope })
    }

    @Test
    fun `team links apply to the team's games on their own playlist only`() {
        val links = listOf(
            link(IptvSportLinkScope.Team, IptvSportLinks.teamKey(game.away), "k5"),
            link(IptvSportLinkScope.Team, IptvSportLinks.teamKey(game.home), "k9", playlist = "other"),
            link(IptvSportLinkScope.Game, "401", "k1"),
        )
        assertEquals(listOf("k1", "k5"), IptvSportLinks.pinned(links, game, "p"))
        assertEquals(listOf("k9"), IptvSportLinks.pinned(links, game, "other"))
    }

    @Test
    fun `pinned channels come first and excluded ones are left out`() {
        val tnt = IptvWallProgramme(merged(1, "TNT Sports 1"), entry("Live: Man Utd v Liverpool", -20, 150))
        val sky = IptvWallProgramme(merged(2, "Sky Sports Main Event"), entry("Live: Man Utd v Liverpool", -20, 150))
        val noGuide = merged(3, "Sports Event 4")
        val found = IptvSportMatch.candidatesFor(game, listOf(tnt, sky), now, pinned = listOf(noGuide), excludedUids = setOf(1))
        assertEquals(listOf("Sports Event 4", "Sky Sports Main Event"), found.map { it.programme.channel.primary.name })
        assertEquals(IptvSportMatch.Level.Pinned, found[0].level)
        // A pinned channel with no guide entry gets one made from the match.
        assertEquals("Man United v Liverpool", found[0].programme.entry.title)
        assertTrue(found[0].programme.onNow(now))
    }

    @Test
    fun `a pinned channel keeps its own programme when the guide has one`() {
        val sky = IptvWallProgramme(merged(2, "Sky Sports Main Event"), entry("Super Sunday", -30, 180))
        val tnt = IptvWallProgramme(merged(1, "TNT Sports 1"), entry("Live: Man Utd v Liverpool", -20, 150))
        val found = IptvSportMatch.candidatesFor(game, listOf(tnt, sky), now, pinned = listOf(sky.channel))
        assertEquals(listOf(sky, tnt), found.map { it.programme })
    }

    @Test
    fun `a channel named for the game is found without a guide`() {
        val event = merged(10, "EPL 03: Man Utd vs Liverpool 15:00")
        val otherSpelling = merged(12, "EPL 05: Liverpool v Manchester Utd.")
        val clubTv = merged(13, "Liverpool FC TV")
        val highlights = merged(14, "Man Utd v Liverpool Highlights")
        val other = merged(15, "EPL 04: Chelsea vs Arsenal")
        val names = IptvSportMatch.ChannelNames(listOf(event, otherSpelling, clubTv, highlights, other))
        val found = IptvSportMatch.candidatesFor(game, emptyList(), now, names = names)
        val byName = found.associate { it.programme.channel.primary.name to it.level }
        assertEquals(IptvSportMatch.Level.Showing, byName["EPL 03: Man Utd vs Liverpool 15:00"])
        assertEquals(IptvSportMatch.Level.Showing, byName["EPL 05: Liverpool v Manchester Utd."])
        assertTrue("Liverpool FC TV" !in byName, "a club's own channel is not a game")
        assertTrue("Man Utd v Liverpool Highlights" !in byName)
        assertTrue("EPL 04: Chelsea vs Arsenal" !in byName)
        // Made up from the match, on now while the game is live.
        assertTrue(found.first().programme.onNow(now))
    }

    @Test
    fun `one side and a versus is a maybe, and the guide's programme wins over the name`() {
        val maybe = merged(20, "Event 7: Liverpool vs Gunners")
        val guided = merged(21, "Man Utd v Liverpool")
        val guideProgramme = IptvWallProgramme(guided, entry("Live: Man Utd v Liverpool", -20, 150))
        val names = IptvSportMatch.ChannelNames(listOf(maybe, guided))
        val found = IptvSportMatch.candidatesFor(game, listOf(guideProgramme), now, names = names, excludedUids = emptySet())
        assertEquals(listOf("Man Utd v Liverpool", "Event 7: Liverpool vs Gunners"), found.map { it.programme.channel.primary.name })
        assertEquals(guideProgramme, found[0].programme)
        assertEquals(IptvSportMatch.Level.Maybe, found[1].level)
        // Fix Channel's "not on" still applies to a channel found by name.
        assertTrue(IptvSportMatch.candidatesFor(game, emptyList(), now, excludedUids = setOf(20), names = names).none { it.programme.channel.primary.uid == 20 })
    }
}
