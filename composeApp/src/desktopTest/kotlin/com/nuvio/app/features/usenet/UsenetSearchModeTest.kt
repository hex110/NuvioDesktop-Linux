package com.nuvio.app.features.usenet

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * The search modes against an indexer that answers IDs and titles differently: it files the
 * episode under the title only, and a season pack only under "Show S07".
 */
class UsenetSearchModeTest {
    private val asked = CopyOnWriteArrayList<Map<String, String>>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/api") { exchange ->
            val params = exchange.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }.associate {
                it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            asked += params
            val body = when {
                params["t"] == "caps" -> CAPS
                params["imdbid"] == "8084058" -> rss(item("Suits.S01E02.2011.1080p.WEB-DL-DBTV", "/get?id=wrong-series"))
                params["imdbid"] == "0290978" -> rss(item("The.Office.US.S01E01.1080p.WEB-DL-GRP", "/get?id=wrong-office"))
                params["imdbid"] == "0167261" -> rss(item("The.Ring.2002.1080p.BluRay-GRP", "/get?id=wrong-movie"))
                params["q"] == "The Two Towers" -> rss(
                    item("The.Two.Towers.2002.1080p.BluRay-GRP", "/get?id=towers", imdb = "0167261"),
                    item("The.Two.Towers.2002.720p.WEB-GRP", "/get?id=namesake", imdb = "0999999"),
                )
                params["imdbid"] != null || params["tvdbid"] != null -> rss() // The ID search finds nothing here.
                params["q"] == "A Show S07E05" -> rss(item("A.Show.S07E05.1080p.WEB-DL-GRP", "/get?id=episode"))
                params["q"] == "A Show S07" -> rss(item("A.Show.S07.1080p.WEB-DL-GRP", "/get?id=pack"))
                params["q"] == "Suits S01E02" -> rss(item("Suits.2018.S01E02.1080p.NF.WEB-DL-TSRG", "/get?id=suits-2018"))
                params["q"] == "The Office S01E01" -> rss(item("The.Office.UK.S01E01.1080p.BluRay-GRP", "/get?id=office-uk"))
                else -> rss()
            }
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val client = NewznabClient()
    private val request = UsenetSearchRequest(imdbId = "tt1", title = "A Show", series = true, season = 7, episode = 5)

    private fun indexer(mode: UsenetSearchMode) = UsenetIndexer(
        id = mode.name, name = mode.name, apiUrl = "http://127.0.0.1:${server.address.port}/api", apiKey = "k", searchMode = mode,
    )

    private fun search(mode: UsenetSearchMode): List<String> = runBlocking {
        val indexer = indexer(mode)
        client.search(indexer, request, client.capabilities(indexer)).map { it.nzbUrl.substringAfter("id=") }.sorted()
    }

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun `automatic falls back to the title when the id search finds nothing, packs included`() {
        assertEquals(listOf("episode", "pack"), search(UsenetSearchMode.AUTO))
        assertTrue(asked.any { it["imdbid"] == "1" }, "the id search came first")
    }

    @Test
    fun `id only never asks by title`() {
        assertEquals(emptyList(), search(UsenetSearchMode.ID))
        assertTrue(asked.none { it["q"] != null })
    }

    @Test
    fun `title only never asks by id`() {
        assertEquals(listOf("episode", "pack"), search(UsenetSearchMode.TITLE))
        assertTrue(asked.none { it["imdbid"] != null || it["tvdbid"] != null })
    }

    @Test
    fun `both asks by id and by title and merges`() {
        assertEquals(listOf("episode", "pack"), search(UsenetSearchMode.BOTH))
        assertTrue(asked.any { it["imdbid"] != null } && asked.any { it["q"] == "A Show S07E05" })
    }

    @Test
    fun `an id search returning only another series falls back to title in auto mode`() = runBlocking {
        val indexer = indexer(UsenetSearchMode.AUTO)
        val koreanSuits = UsenetSearchRequest(
            imdbId = "tt8084058",
            title = "Suits",
            year = 2018,
            seasonYear = 2018,
            series = true,
            season = 1,
            episode = 2,
        )
        val found = client.search(indexer, koreanSuits, client.capabilities(indexer))
        assertEquals(listOf("Suits.2018.S01E02.1080p.NF.WEB-DL-TSRG"), found.map { it.title })
        assertTrue(asked.any { it["imdbid"] == "8084058" })
        assertTrue(asked.any { it["q"] == "Suits S01E02" })
    }

    @Test
    fun `an id search returning only a country-mismatched namesake still falls back to title in auto mode`() = runBlocking {
        val indexer = indexer(UsenetSearchMode.AUTO)
        val officeUk = UsenetSearchRequest(
            imdbId = "tt0290978",
            title = "The Office",
            year = 2001,
            seasonYear = 2001,
            countries = setOf("GB"),
            namesakes = listOf(UsenetNamesake(2005, setOf("US"), 5765)),
            series = true,
            season = 1,
            episode = 1,
        )
        val found = client.search(indexer, officeUk, client.capabilities(indexer))
        assertTrue(asked.any { it["imdbid"] == "0290978" })
        assertTrue(asked.any { it["q"] == "The Office S01E01" })
        assertEquals(
            listOf("The.Office.UK.S01E01.1080p.BluRay-GRP"),
            NewznabProtocol.seriesResultsOf(officeUk, found).map { it.title },
        )
    }

    @Test
    fun `a movie filed under the wrong id falls back to the title, without its namesake`() = runBlocking {
        val indexer = indexer(UsenetSearchMode.AUTO)
        val towers = UsenetSearchRequest(imdbId = "tt0167261", title = "The Two Towers", otherTitles = emptyList(), year = 2002)
        val found = client.search(indexer, towers, client.capabilities(indexer))
        assertEquals(listOf("towers"), found.map { it.nzbUrl.substringAfter("id=") })
        assertTrue(asked.filter { it["t"] != "caps" }.all { it["extended"] == "1" })
    }

    private companion object {
        const val CAPS = """<caps><limits max="100"/><searching><search available="yes"/>
            <tv-search available="yes" supportedParams="q,imdbid,season,ep"/><movie-search available="yes" supportedParams="q,imdbid"/>
            </searching></caps>"""

        fun item(title: String, link: String, imdb: String = "0") = """<item><title>$title</title><pubDate>Fri, 09 Oct 2026 12:00:00 +0000</pubDate>
            <enclosure type="application/x-nzb" url="$link" length="1000"/><newznab:attr name="size" value="2000000000"/><newznab:attr name="imdb" value="$imdb"/></item>"""

        fun rss(vararg items: String) = """<rss xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/"><channel>
            <newznab:response offset="0" total="${items.size}"/>${items.joinToString("")}</channel></rss>"""
    }
}
