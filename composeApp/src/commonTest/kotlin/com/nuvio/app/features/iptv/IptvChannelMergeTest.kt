package com.nuvio.app.features.iptv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class IptvChannelMergeTest {
    private fun channel(uid: Int, name: String, category: String = "c") =
        IptvChannel(uid = uid, key = "k$uid", num = uid, name = name, categoryId = category)

    @Test
    fun `copies of one channel become one row, best quality first`() {
        val merged = IptvChannelMerge.merge(
            listOf(
                channel(1, "BBC One SD"),
                channel(2, "BBC One HD"),
                channel(3, "BBC One FHD"),
                channel(4, "BBC One (backup)"),
                channel(5, "BBC Two HD"),
            ),
        )
        assertEquals(2, merged.size)
        assertEquals(listOf("BBC One FHD", "BBC One HD", "BBC One SD", "BBC One (backup)"), merged[0].sources.map { it.name })
        assertEquals("FHD · 4 sources", merged[0].sourcesLabel())
        assertEquals("HD", merged[1].sourcesLabel())
    }

    @Test
    fun `a region prefix and raised letters do not split a channel`() {
        assertEquals(IptvChannelMerge.mergeKey("UK: BBC One HD", null), IptvChannelMerge.mergeKey("UK | BBC One ᶠᴴᴰ", null))
        assertEquals(IptvChannelMerge.mergeKey("[UK] Sky Sports F1 HEVC", null), IptvChannelMerge.mergeKey("UK - Sky Sports F1 1080p", null))
        // The category's region stands in for a missing prefix.
        assertEquals(IptvChannelMerge.mergeKey("UK: ITV1 HD", "GB"), IptvChannelMerge.mergeKey("ITV 1", "GB"))
    }

    @Test
    fun `different channels stay apart`() {
        assertNotEquals(IptvChannelMerge.mergeKey("BBC One HD", null), IptvChannelMerge.mergeKey("BBC One +1 HD", null))
        assertNotEquals(IptvChannelMerge.mergeKey("UK: Eurosport 1", null), IptvChannelMerge.mergeKey("DE: Eurosport 1", null))
        assertNotEquals(IptvChannelMerge.mergeKey("Sky Sports Main Event HD", null), IptvChannelMerge.mergeKey("Sky Sports Main Event UHD", null))
        assertNotEquals(IptvChannelMerge.mergeKey("BBC One", "GB"), IptvChannelMerge.mergeKey("BBC One", "US"))
    }

    @Test
    fun `a channel with no real name is never merged`() {
        assertNull(IptvChannelMerge.mergeKey("", null))
        assertNull(IptvChannelMerge.mergeKey("HD", null))
        assertNull(IptvChannelMerge.mergeKey("#####", null))
        assertEquals(2, IptvChannelMerge.merge(listOf(channel(1, ""), channel(2, ""))).size)
    }

    @Test
    fun `order follows where each channel first appears`() {
        val merged = IptvChannelMerge.merge(listOf(channel(1, "ITV1 SD"), channel(2, "BBC One"), channel(3, "ITV1 FHD")))
        assertEquals(listOf("ITV1 FHD", "BBC One"), merged.map { it.primary.name })
        assertEquals(listOf(channel(1, "ITV1 SD")), merged[0].alternates)
    }

    @Test
    fun `quality labels`() {
        assertEquals("FHD", IptvChannelMerge.qualityLabel("Film4 1080p"))
        assertEquals("FHD", IptvChannelMerge.qualityLabel("Film4 Full HD"))
        assertEquals("4K", IptvChannelMerge.qualityLabel("Sky Sports UHD"))
        assertNull(IptvChannelMerge.qualityLabel("Film4"))
        // "HD" inside another word is not a quality.
        assertNull(IptvChannelMerge.qualityLabel("Shdow TV"))
    }

    @Test
    fun `mirror copy markers and decorative symbols merge while distinct channel numbers stay apart`() {
        assertEquals(IptvChannelMerge.mergeKey("Cinema One Full HD", null), IptvChannelMerge.mergeKey("Cinema One FHD", null))
        assertEquals(IptvChannelMerge.mergeKey("Cinema One [1]", null), IptvChannelMerge.mergeKey("Cinema One [2]", null))
        assertEquals(IptvChannelMerge.mergeKey("Cinema One [Option 2]", null), IptvChannelMerge.mergeKey("Cinema One - Link 1", null))
        assertEquals(IptvChannelMerge.mergeKey("Cinema One (Opção 2)", null), IptvChannelMerge.mergeKey("Cinema One (Alt 1)", null))
        assertEquals(IptvChannelMerge.mergeKey("⚽ Sports One HD ✔️", null), IptvChannelMerge.mergeKey("Sports One FHD", null))

        // Plain channel numbers must remain separate channels.
        assertNotEquals(IptvChannelMerge.mergeKey("Sports 1 HD", null), IptvChannelMerge.mergeKey("Sports 2 HD", null))
        assertNotEquals(IptvChannelMerge.mergeKey("Cinema 1", null), IptvChannelMerge.mergeKey("Cinema 2", null))

        assertNotEquals(IptvChannelMerge.mergeKey("ESPN (2)", null), IptvChannelMerge.mergeKey("ESPN", null))
        // A marker's word in a channel's own name is part of the name.
        assertNotEquals(IptvChannelMerge.mergeKey("Mirror Now", null), IptvChannelMerge.mergeKey("NOW HD", null))
        assertNotEquals(IptvChannelMerge.mergeKey("Link TV", null), IptvChannelMerge.mergeKey("TV", null))

        // Clean copy outranks mirror/option copies of the same quality.
        val merged = IptvChannelMerge.merge(
            listOf(
                channel(1, "Cinema One HD [2]"),
                channel(2, "Cinema One HD (Option 1)"),
                channel(3, "Cinema One HD"),
            ),
        )
        assertEquals(1, merged.size)
        assertEquals("Cinema One HD", merged.first().primary.name)
    }

    @Test
    fun `cross playlist alternates match across playlists and respect explicit region mismatches`() {
        val primaryPlaylist = IptvPlaylist(id = "p1", type = IptvPlaylistType.Addon, name = "Addon A", url = "http://a/manifest.json")
        val secondPlaylist = IptvPlaylist(id = "p2", type = IptvPlaylistType.Addon, name = "Addon B", url = "http://b/manifest.json")
        val thirdPlaylist = IptvPlaylist(id = "p3", type = IptvPlaylistType.M3u, name = "M3U C", url = "http://c/list.m3u")

        val primary = channel(1, "News 24 HD", category = "gb")
        val secondContent = IptvPlaylistContent.build(
            playlist = secondPlaylist,
            categories = listOf(IptvCategory("all", "General")),
            channels = listOf(
                channel(10, "News 24 SD", category = "all"),
                channel(11, "News 24 FHD", category = "all"),
                channel(12, "Other Channel", category = "all"),
            ),
        )
        val thirdContent = IptvPlaylistContent.build(
            playlist = thirdPlaylist,
            categories = listOf(IptvCategory("us", "US | News"), IptvCategory("uk", "UK | News")),
            channels = listOf(
                channel(20, "News 24 HD", category = "us"),
                channel(21, "News 24 [2]", category = "uk"),
            ),
        )

        val matches = IptvChannelMerge.crossPlaylistAlternates(
            primaryPlaylist = primaryPlaylist,
            primaryChannel = primary,
            primaryRegion = "GB",
            otherContents = listOf(secondContent, thirdContent),
        )

        // Second playlist (untagged region) matches FHD before SD; third playlist matches UK copy only, skipping US.
        assertEquals(listOf("News 24 FHD", "News 24 SD", "News 24 [2]"), matches.map { it.channel.name })
        assertEquals(listOf("p2", "p2", "p3"), matches.map { it.playlist.id })
    }
}
