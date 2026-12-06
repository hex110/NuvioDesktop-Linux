package com.nuvio.app.features.library

import com.nuvio.app.features.watched.WatchedItem
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibraryHistoryTest {
    private fun at(date: String, hour: Int) =
        LocalDate.parse(date).atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun episode(id: String, s: Int, e: Int, ms: Long) = WatchedItem(
        id = id, type = "series", name = "Episode $e title", poster = "thumb-$e", season = s, episode = e,
        markedAtEpochMs = ms,
    )

    @Test
    fun `one card per title, most recently watched first, undated rows left out`() {
        val items = listOf(
            episode("tt1", 1, 1, at("2026-11-29", 20)),
            episode("tt1", 1, 2, at("2026-11-30", 21)),
            WatchedItem(id = "tt2", type = "movie", name = "A Film", poster = "film", markedAtEpochMs = at("2026-11-30", 18)),
            WatchedItem(id = "tt1", type = "series", name = "The Show", poster = "show-poster", markedAtEpochMs = 0L),
            WatchedItem(id = "tt3", type = "movie", name = "No Date", markedAtEpochMs = 0L),
        )
        val titles = libraryHistoryTitles(items)

        assertEquals(listOf("tt1", "tt2"), titles.map { it.id })
        assertEquals("The Show", titles[0].name)
        assertEquals("show-poster", titles[0].poster)
        assertEquals(1 to 2, titles[0].lastEpisode)
        assertNull(titles[1].lastEpisode)
    }

    @Test
    fun `a saved title wins, and an episode still never stands for the show`() {
        val items = listOf(episode("tt9", 2, 5, at("2026-11-30", 10)))
        assertNull(libraryHistoryTitles(items).single().poster)
        val saved = LibraryItem(id = "tt9", type = "series", name = "Saved Show", poster = "saved", savedAtEpochMs = 1L)
        val title = libraryHistoryTitles(items, mapOf("tt9" to saved)).single()
        assertEquals("Saved Show", title.name)
        assertEquals("saved", title.poster)
    }

    @Test
    fun `a show watched only episode by episode still gets a poster`() {
        // Sweetpea on 2026-12-01: every row an episode with no art, no show row, not saved.
        val items = listOf(episode("tt11218290", 2, 6, at("2026-11-30", 10)).copy(poster = null, name = "Sweetpea"))
        val bare = libraryHistoryTitles(items).single()
        assertEquals("https://images.metahub.space/poster/medium/tt11218290/img", bare.toMetaPreview().poster)

        val cached = com.nuvio.app.features.details.MetaDetails(
            id = "tt11218290", type = "series", name = "Sweetpea", poster = "https://image.tmdb.org/sweetpea.jpg",
        )
        val fromCache = libraryHistoryTitles(items, cached = { _, _ -> cached }).single()
        assertEquals("https://image.tmdb.org/sweetpea.jpg", fromCache.poster)
    }

    @Test
    fun `caption says the episode and when`() {
        val title = LibraryHistoryTitle(
            id = "tt1", type = "series", name = "Show", poster = null,
            lastWatchedAtEpochMs = at("2026-11-23", 21), lastEpisode = 2 to 5,
        )
        val caption = title.caption(now = LocalDate.parse("2026-12-01"), zone = ZoneOffset.UTC)
        assertTrue(caption.startsWith("S2 E5 · "), caption)
        assertTrue("23" in caption, caption)
    }
}
