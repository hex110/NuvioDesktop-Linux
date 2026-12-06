package com.nuvio.app.features.iptv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

/** fork:live-tv-hide - a hidden group stays out of the published list across a refresh and a restart, and comes back. */
class IptvHideRepositoryTest {

    @Test
    fun `a hidden group is left out of the list, survives a refresh and a reload, and can be shown again`() {
        var requests = 0
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.encodedPath) {
                "/list.m3u" -> {
                    requests++
                    MockResponse().setBody(
                        """
                        #EXTM3U
                        #EXTINF:-1 group-title="News",World News
                        http://h/news.ts
                        #EXTINF:-1 group-title="XXX Adult",Late One
                        http://h/a1.ts
                        #EXTINF:-1 group-title="XXX Adult",Late Two
                        http://h/a2.ts
                        #EXTINF:-1 group-title="Sport",Sports One
                        http://h/sport.ts
                        """.trimIndent(),
                    )
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        IptvRepository.onProfileChanged()
        IptvRepository.settings.value.playlists.forEach { IptvRepository.removePlaylist(it.id) }
        val playlist = IptvRepository.addPlaylist(
            IptvPlaylist(id = "", type = IptvPlaylistType.M3u, name = "Hide TV", url = server.url("/list.m3u").toString()),
        )
        fun shown() = assertNotNull(IptvRepository.contentState(playlist.id).value.content)
        try {
            runBlocking { IptvRepository.refresh(playlist.id, force = true) }
            val adult = shown().categories.first { it.name == "XXX Adult" }
            assertEquals(4, shown().channels.size)

            IptvRepository.hideGroup(playlist.id, adult.id, adult.name)
            assertEquals(listOf("News", "Sport"), shown().categories.map { it.name })
            assertEquals(listOf("World News", "Sports One"), shown().channels.map { it.name })
            // Settings still lists it, with its channels, so it can be switched back on.
            val listed = IptvRepository.groupsForHiding(playlist.id)
            assertEquals(listOf("News" to false, "XXX Adult" to true, "Sport" to false), listed.map { it.name to it.hidden })
            assertEquals(2, listed.first { it.hidden }.channels)

            // A refresh from the provider brings the group back from the server, and it stays hidden.
            runBlocking { IptvRepository.refresh(playlist.id, force = true) }
            assertEquals(2, requests)
            assertEquals(listOf("News", "Sport"), shown().categories.map { it.name })

            // A restart: settings come back from storage and the list from the disk cache, still without the group.
            IptvRepository.onProfileChanged()
            IptvRepository.ensureLoaded()
            assertEquals(adult.name, IptvRepository.hidden(playlist.id)?.groups?.get(adult.id))
            runBlocking { IptvRepository.contentForBackgroundUse(playlist.id) }
            assertEquals(listOf("News", "Sport"), shown().categories.map { it.name })

            // One channel too, then both shown again.
            val sport = IptvMergedChannel(listOf(shown().channels.first { it.name == "Sports One" }))
            IptvRepository.hideChannel(playlist.id, sport)
            assertEquals(listOf("World News"), shown().channels.map { it.name })
            IptvRepository.showGroup(playlist.id, adult.id)
            IptvRepository.showChannel(playlist.id, sport.primary.key)
            assertEquals(4, shown().channels.size)
            assertNull(IptvRepository.hidden(playlist.id))
        } finally {
            IptvRepository.removePlaylist(playlist.id)
            server.shutdown()
        }
    }
}
