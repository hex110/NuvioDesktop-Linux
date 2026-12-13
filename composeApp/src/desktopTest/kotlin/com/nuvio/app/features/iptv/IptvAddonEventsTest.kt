package com.nuvio.app.features.iptv

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

/** A sports add-on (Sports Streams' shape): 24/7 channels and single matches in the same `sport` lists. */
class IptvAddonEventsTest {

    private lateinit var server: MockWebServer
    private val kickoff = DateTimeFormatter.ofPattern("dd MMM yyyy · HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC)

    private fun at(ms: Long) = kickoff.format(Instant.ofEpochMilli(ms))

    @BeforeTest
    fun start() {
        IptvAddonClient.clearCache()
        val now = System.currentTimeMillis()
        val soon = at(now + 5 * 60_000L)
        val later = at(now + 3 * 60 * 60_000L)
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath.orEmpty()) {
                "/manifest.json" -> MockResponse().setBody(
                    """
                    {
                      "id": "community.sports.test",
                      "name": "Sports Streams",
                      "types": ["sport"],
                      "resources": [
                        { "name": "catalog", "types": ["sport"] },
                        { "name": "stream", "types": ["sport"], "idPrefixes": ["streamed", "leaf"] }
                      ],
                      "catalogs": [
                        { "type": "sport", "id": "sports_live", "name": "Live Now", "extra": [{ "name": "search" }, { "name": "skip" }] },
                        { "type": "sport", "id": "sports_football", "name": "Football", "extra": [{ "name": "skip" }] }
                      ]
                    }
                    """.trimIndent(),
                )
                "/catalog/sport/sports_live.json" -> MockResponse().setBody(
                    """
                    { "metas": [
                      { "id": "leaf:tsn-1", "type": "sport", "name": "CA : TSN 1", "genres": ["Sports"],
                        "description": "Live IPTV Recording\nLIVE NOW", "releaseInfo": "LIVE" },
                      { "id": "streamed:fio-cag", "type": "sport", "name": "Fiorentina vs Cagliari", "genres": ["Football", "Serie A"],
                        "description": "Fiorentina vs Cagliari\nLIVE NOW", "releaseInfo": "LIVE" },
                      { "id": "streamed:nyi-col", "type": "sport", "name": "New York Islanders vs Colorado Avalanche", "genres": ["Hockey"],
                        "description": "LIVE NOW", "releaseInfo": "LIVE" }
                    ] }
                    """.trimIndent(),
                )
                "/catalog/sport/sports_football.json" -> MockResponse().setBody(
                    """
                    { "metas": [
                      { "id": "leaf:sky-news", "type": "sport", "name": "SKY SPORTS NEWS HQ", "genres": ["Football"], "releaseInfo": "LIVE" },
                      { "id": "streamed:fio-cag", "type": "sport", "name": "Fiorentina vs Cagliari", "genres": ["Football"], "releaseInfo": "LIVE" },
                      { "id": "streamed:soon", "type": "sport", "name": "Venezia vs Sassuolo", "genres": ["Football"], "releaseInfo": "$soon" },
                      { "id": "streamed:later", "type": "sport", "name": "Millwall vs Sheffield United", "genres": ["Football"], "releaseInfo": "$later" }
                    ] }
                    """.trimIndent(),
                )
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    @AfterTest
    fun stop() {
        IptvAddonClient.clearCache()
        server.shutdown()
    }

    private fun playlist(catalog: String, type: String) = IptvPlaylist(
        id = "sports",
        type = IptvPlaylistType.Addon,
        name = "Sports Streams",
        url = server.url("/manifest.json").toString(),
        addonType = type,
        addonCatalog = catalog,
    )

    @Test
    fun allListsPutChannelsTogetherAndMatchesUnderTheirSportFromShortlyBeforeKickOff() = runBlocking {
        val content = IptvSources.loadPlaylist(playlist(IptvAddonUrls.ALL_LISTS, IptvAddonUrls.ALL_LISTS))
        val byId = content.categories.associate { it.id to it.name }
        val group = content.channels.associate { it.key to byId[it.categoryId] }
        assertEquals(
            mapOf(
                "leaf:tsn-1" to "Sports Streams",
                "streamed:fio-cag" to "Football",
                "streamed:nyi-col" to "Hockey",
                "leaf:sky-news" to "Sports Streams",
                "streamed:soon" to "Football",
            ),
            group,
        )
        // Three hours off: left out until the playlist is read again nearer the time.
        assertFalse(content.channels.any { it.key == "streamed:later" })
        val soon = content.channels.single { it.key == "streamed:soon" }
        assertTrue(soon.name.endsWith(" · Venezia vs Sassuolo"), soon.name)
        assertEquals("Fiorentina vs Cagliari", content.channels.single { it.key == "streamed:fio-cag" }.name)
        // A match is played through the add-on's sport streams.
        assertEquals("sport", IptvAddonUrls.decodeRef(soon.url)?.type)
        assertTrue(IptvAddonEvents.hasEvents(content))
    }

    @Test
    fun aSportsListIsOfferedAsAChannelList() {
        assertTrue(IptvAddonClient.isChannelList(com.nuvio.app.features.addons.AddonCatalog(type = "sport", id = "sports_live", name = "Live Now")))
    }

    @Test
    fun readsKickOffAndLiveMarks() {
        assertEquals(Instant.parse("2026-12-07T17:30:00Z").toEpochMilli(), IptvAddonEvents.startMs("07 Dec 2026 · 17:30 UTC", ""))
        assertEquals(Instant.parse("2026-12-08T19:45:00Z").toEpochMilli(), IptvAddonEvents.startMs("", "2026-12-08T19:45:00Z"))
        assertNull(IptvAddonEvents.startMs("LIVE", ""))
        assertTrue(IptvAddonEvents.isLive("LIVE", ""))
        assertTrue(IptvAddonEvents.isLive("", "Fiorentina vs Cagliari\nLIVE NOW"))
        assertFalse(IptvAddonEvents.isLive("07 Dec 2026 · 17:30 UTC", "Fiorentina vs Cagliari"))
        assertTrue(IptvAddonEvents.isEvent("Hibernian vs Rangers", null))
        assertTrue(IptvAddonEvents.isEvent("Lakers @ Celtics", null))
        assertFalse(IptvAddonEvents.isEvent("AU : FOX SPORTS 502 HD", null))
    }

    @Test
    fun aMatchShowsFromFifteenMinutesBeforeUntilItIsOver() {
        val now = 1_000_000_000_000L
        assertTrue(IptvAddonEvents.showNow(live = true, startMs = now + 86_400_000L, now = now))
        assertTrue(IptvAddonEvents.showNow(live = false, startMs = now + 10 * 60_000L, now = now))
        assertFalse(IptvAddonEvents.showNow(live = false, startMs = now + 20 * 60_000L, now = now))
        assertFalse(IptvAddonEvents.showNow(live = false, startMs = now - 6 * 60 * 60_000L, now = now))
        assertTrue(IptvAddonEvents.showNow(live = false, startMs = null, now = now))
        val start = Instant.parse("2026-12-07T17:30:00Z").toEpochMilli()
        assertEquals("17:30 · A vs B", IptvAddonEvents.displayName("A vs B", live = false, startMs = start, zone = ZoneOffset.UTC))
        assertEquals("A vs B", IptvAddonEvents.displayName("A vs B", live = true, startMs = start, zone = ZoneOffset.UTC))
    }
}
