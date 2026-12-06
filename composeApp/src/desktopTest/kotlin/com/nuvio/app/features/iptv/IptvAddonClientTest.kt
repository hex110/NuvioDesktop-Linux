package com.nuvio.app.features.iptv

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonExtraProperty
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

class IptvAddonClientTest {

    private lateinit var server: MockWebServer
    private val paths = mutableListOf<String>()

    @BeforeTest
    fun start() {
        IptvAddonClient.clearCache()
        server = MockWebServer()
        val now = System.currentTimeMillis()
        val startIso = Instant.ofEpochMilli(now - 600_000L).toString()
        val endIso = Instant.ofEpochMilli(now + 1_200_000L).toString()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                synchronized(paths) { paths += path }
                return when {
                    // The whole list: a channel already under News, and one no genre names.
                    path == "/catalog/tv/live-channels.json" -> MockResponse().setBody(
                        """
                        {
                          "metas": [
                            { "id": "ch.news1", "type": "tv", "name": "News One" },
                            { "id": "ch.extra", "type": "tv", "name": "Extra One" }
                          ]
                        }
                        """.trimIndent(),
                    )
                    path == "/manifest.json" -> MockResponse().setBody(
                        """
                        {
                          "id": "org.test.tv",
                          "name": "Test TV Addon",
                          "behaviorHints": { "epgProvider": true },
                          "catalogs": [
                            {
                              "type": "tv",
                              "id": "live-channels",
                              "name": "⚡ Live Channels (tv)",
                              "extra": [
                                { "name": "genre", "options": ["News", "Sports"] },
                                { "name": "date" }
                              ]
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/catalog/tv/live-channels/genre=News") -> MockResponse().setBody(
                        """
                        {
                          "metas": [
                            { "id": "ch.news1", "type": "tv", "name": "News One", "logo": "https://img.example/n1.png" }
                          ]
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/catalog/tv/live-channels/genre=Sports") -> MockResponse().setBody(
                        """
                        {
                          "metas": [
                            { "id": "ch.sport1", "type": "tv", "name": "Sport One", "poster": "https://img.example/s1.png" }
                          ]
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/catalog/tv/live-channels/date=") -> MockResponse().setBody(
                        """
                        {
                          "metasDetailed": [
                            {
                              "id": "ch.news1",
                              "name": "News One",
                              "videos": [
                                {
                                  "title": "Evening Bulletin",
                                  "overview": "Top stories",
                                  "genres": ["News"],
                                  "startTime": "$startIso",
                                  "endTime": "$endIso"
                                }
                              ]
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                    path == "/stream/tv/ch.news1.json" -> MockResponse().setBody(
                        """
                        {
                          "streams": [
                            { "name": "Support us on Ko-fi", "url": "https://ko-fi.com/test" },
                            {
                              "name": "HD",
                              "url": "https://cdn.example/news1/index.m3u8",
                              "behaviorHints": { "proxyHeaders": { "request": { "Referer": "https://site.example/", "User-Agent": "TestAgent" } } }
                            },
                            { "name": "Backup", "url": "https://cdn.example/news1/stream.ts" }
                          ]
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @AfterTest
    fun stop() {
        IptvAddonClient.clearCache()
        server.shutdown()
    }

    @Test
    fun channelListsFiltersNonLiveAndRequiredSearchCatalogs() {
        val manifest = AddonManifest(
            id = "test",
            name = "My Addon",
            description = "",
            version = "1.0.0",
            resources = listOf(AddonResource(name = "catalog", types = listOf("tv", "movie")), AddonResource(name = "stream", types = listOf("tv"))),
            types = listOf("tv", "movie"),
            catalogs = listOf(
                AddonCatalog(type = "tv", id = "live", name = "⚡ Live TV (tv)"),
                AddonCatalog(type = "tv", id = "replays", name = "Sports Replays"),
                AddonCatalog(type = "movie", id = "movies", name = "Movies"),
                AddonCatalog(type = "tv", id = "live-movies", name = "Live Movies"),
                AddonCatalog(
                    type = "tv",
                    id = "schedule",
                    name = "Schedule",
                    extra = listOf(AddonExtraProperty(name = "date", isRequired = true)),
                ),
                AddonCatalog(
                    type = "tv",
                    id = "search-only",
                    name = "Search TV",
                    extra = listOf(AddonExtraProperty(name = "search", isRequired = true)),
                ),
            ),
            transportUrl = "https://example.com/manifest.json",
        )
        // A list add-on (SIMKL style): a tv catalog of shows, but no streams to play them.
        val listOnly = AddonManifest(
            id = "lists",
            name = "Lists",
            description = "",
            version = "1.0.0",
            resources = listOf(AddonResource(name = "catalog", types = listOf("tv")), AddonResource(name = "meta", types = listOf("tv"))),
            types = listOf("tv"),
            catalogs = listOf(AddonCatalog(type = "tv", id = "binge", name = "Binge-worthy shows")),
            transportUrl = "https://lists.example/manifest.json",
        )
        val choices = IptvAddonClient.channelLists(
            listOf(
                ManagedAddon(manifestUrl = manifest.transportUrl, manifest = manifest, enabled = true),
                ManagedAddon(manifestUrl = listOnly.transportUrl, manifest = listOnly, enabled = true),
            ),
        )
        assertEquals(listOf("live", "live-movies", "schedule"), choices.map { it.catalog.id })
        assertEquals("Live TV", choices.first().listName)
    }

    @Test
    fun loadsAddonChannelsStreamsAndNativeEpg() = runBlocking {
        val playlist = IptvPlaylist(
            id = "addon-1",
            type = IptvPlaylistType.Addon,
            name = "Test TV",
            url = server.url("/manifest.json").toString(),
            addonType = "tv",
            addonCatalog = "live-channels",
        )

        val content = IptvSources.loadPlaylist(playlist)
        // News One is in the News genre and in the whole list: kept once. Extra One is in no genre.
        assertEquals(listOf("ch.news1", "ch.sport1", "ch.extra"), content.channels.map { it.key })
        assertEquals(listOf("News", "Sports", "Test TV"), content.categories.map { it.name })
        // No skip or limit declared: one page per list, and neither extra is sent.
        assertTrue(paths.none { "skip=" in it || "limit=" in it }, paths.toString())
        assertNotNull(content.guideUrl)
        assertTrue(IptvAddonUrls.isEpgUrl(content.guideUrl))

        val news = content.channels.first { it.key == "ch.news1" }
        assertTrue(IptvPlaybackSession.needsLink(playlist, news))
        assertFalse(IptvAddonUrls.decodeRef(news.url) == null)

        val candidates = IptvAddonClient.streamCandidates(playlist, news)
        assertEquals(2, candidates.size)
        assertEquals("https://cdn.example/news1/index.m3u8", candidates[0].url)
        assertEquals(IptvStreamFormat.HLS, candidates[0].format)
        assertEquals("https://cdn.example/news1/stream.ts", candidates[1].url)
        assertEquals(IptvStreamFormat.TS, candidates[1].format)
        assertEquals(mapOf("Referer" to "https://site.example/", "User-Agent" to "TestAgent"), candidates[0].headers)
        assertTrue(candidates[1].headers.isEmpty())

        // Cached for a zap back, but a reconnect (fresh) asks the add-on again.
        fun streamHits() = synchronized(paths) { paths.count { it == "/stream/tv/ch.news1.json" } }
        IptvAddonClient.streamCandidates(playlist, news)
        assertEquals(1, streamHits())
        IptvAddonClient.streamCandidates(playlist, news, fresh = true)
        assertEquals(2, streamHits())

        val guide = IptvSources.loadGuide(content.guideUrl!!, content.channels)
        val entries = guide.entriesFor(news)
        assertEquals(1, entries.size)
        assertEquals("Evening Bulletin", entries.single().title)
        assertEquals(IptvProgrammeKind.NEWS, entries.single().kind)
    }
}

class IptvAddonClientFailureTest {
    private lateinit var server: MockWebServer

    @BeforeTest
    fun start() {
        IptvAddonClient.clearCache()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                when (request.requestUrl?.encodedPath.orEmpty()) {
                    "/stream/tv/html.json" -> MockResponse().setBody("<html>Bad gateway</html>")
                    "/stream/tv/magnet.json" -> MockResponse().setBody("""{"streams":[{"infoHash":"abc"}]}""")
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

    private fun channel(id: String) = IptvChannel(
        uid = 1,
        key = id,
        num = 1,
        name = id,
        categoryId = "c",
        url = IptvAddonUrls.ref(server.url("/manifest.json").toString(), "tv", id),
    )

    private val playlist get() = IptvPlaylist(
        id = "addon-f",
        type = IptvPlaylistType.Addon,
        name = "F",
        url = server.url("/manifest.json").toString(),
        addonType = "tv",
        addonCatalog = "x",
    )

    @Test
    fun unusableAnswersGiveNoCandidates() = runBlocking {
        assertTrue(IptvAddonClient.streamCandidates(playlist, channel("html")).isEmpty())
        assertTrue(IptvAddonClient.streamCandidates(playlist, channel("magnet")).isEmpty())
        assertTrue(IptvAddonClient.streamCandidates(playlist, channel("missing")).isEmpty())
    }
}

/** "All lists": one playlist from every channel list an add-on offers. */
class IptvAddonAllListsTest {

    private lateinit var server: MockWebServer

    @BeforeTest
    fun start() {
        IptvAddonClient.clearCache()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath.orEmpty()) {
                "/manifest.json" -> MockResponse().setBody(
                    """
                    {
                      "id": "org.test.regions",
                      "name": "Regions TV",
                      "resources": ["catalog", { "name": "stream", "types": ["tv"] }],
                      "types": ["tv"],
                      "catalogs": [
                        { "type": "tv", "id": "uk", "name": "Sports - UK" },
                        { "type": "tv", "id": "us", "name": "Sports - US" },
                        { "type": "tv", "id": "find", "name": "Find", "extra": [{ "name": "search", "isRequired": true }] }
                      ]
                    }
                    """.trimIndent(),
                )
                "/catalog/tv/uk.json" -> MockResponse().setBody(
                    """{ "metas": [ { "id": "ch.a", "type": "tv", "name": "A" }, { "id": "ch.b", "type": "tv", "name": "B" } ] }""",
                )
                "/catalog/tv/us.json" -> MockResponse().setBody(
                    """{ "metas": [ { "id": "ch.b", "type": "tv", "name": "B" }, { "id": "ch.c", "type": "tv", "name": "C" } ] }""",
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

    @Test
    fun pickerOffersAllListsFirstOnlyWithTwoOrMoreLists() {
        fun addon(id: String, vararg lists: String): ManagedAddon {
            val manifest = AddonManifest(
                id = id,
                name = id,
                description = "",
                version = "1.0.0",
                resources = listOf(AddonResource(name = "catalog", types = listOf("tv")), AddonResource(name = "stream", types = listOf("tv"))),
                types = listOf("tv"),
                catalogs = lists.map { AddonCatalog(type = "tv", id = it, name = it) },
                transportUrl = "https://$id.example/manifest.json",
            )
            return ManagedAddon(manifestUrl = manifest.transportUrl, manifest = manifest, enabled = true)
        }
        val choices = IptvAddonClient.pickerChoices(listOf(addon("many", "uk", "us"), addon("one", "live")))
        assertEquals(listOf(true, false, false, false), choices.map { it.allLists })
        assertEquals(listOf("*", "uk", "us", "live"), choices.map { it.storedCatalog })
        assertEquals("many", choices.first().listName)
    }

    @Test
    fun loadsEveryListOnceUnderEachListsName() = runBlocking {
        val playlist = IptvPlaylist(
            id = "addon-all",
            type = IptvPlaylistType.Addon,
            name = "Regions",
            url = server.url("/manifest.json").toString(),
            addonType = IptvAddonUrls.ALL_LISTS,
            addonCatalog = IptvAddonUrls.ALL_LISTS,
        )
        val content = IptvSources.loadPlaylist(playlist)
        // B is in both lists: kept once, under the first. The search-only list is not read.
        assertEquals(listOf("ch.a", "ch.b", "ch.c"), content.channels.map { it.key })
        assertEquals(listOf("Sports - UK", "Sports - US"), content.categories.map { it.name })
        val byId = content.categories.associate { it.id to it.name }
        assertEquals(listOf("Sports - UK", "Sports - UK", "Sports - US"), content.channels.map { byId[it.categoryId] })
    }
}
