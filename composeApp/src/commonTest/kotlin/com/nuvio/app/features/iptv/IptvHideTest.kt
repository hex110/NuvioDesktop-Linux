package com.nuvio.app.features.iptv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IptvHideTest {
    private val playlist = IptvPlaylist(id = "p", type = IptvPlaylistType.Stalker, name = "Portal")
    private fun channel(uid: Int, key: String, category: String) = IptvChannel(uid = uid, key = key, num = uid, name = "Ch $key", categoryId = category)

    private val content = IptvPlaylistContent.build(
        playlist,
        listOf(IptvCategory("news", "News"), IptvCategory("xxx", "Adult 18+"), IptvCategory("sport", "Sport")),
        listOf(channel(1, "n1", "news"), channel(2, "a1", "xxx"), channel(3, "a2", "xxx"), channel(4, "s1", "sport"), channel(5, "s2", "sport")),
    )

    @Test
    fun `nothing hidden gives back the same list`() {
        assertSame(content, IptvHideRules.visible(content, null))
        assertSame(content, IptvHideRules.visible(content, IptvHidden()))
        // A hidden group the provider no longer has changes nothing either.
        assertSame(content, IptvHideRules.visible(content, IptvHidden(groups = mapOf("gone" to "Gone"))))
    }

    @Test
    fun `a hidden group takes its channels and its place in the groups with it`() {
        val shown = IptvHideRules.visible(content, IptvHideRules.hideGroup(null, "xxx", "Adult 18+"))
        assertEquals(listOf("news", "sport"), shown.categories.map { it.id })
        assertEquals(listOf("n1", "s1", "s2"), shown.channels.map { it.key })
        assertEquals(null, shown.byKey["a1"])
        assertEquals(null, shown.byCategory["xxx"])
        // The whole list and the guide's address are kept.
        assertEquals(content.guideUrl, shown.guideUrl)
        assertEquals(content.fetchedAt, shown.fetchedAt)
    }

    @Test
    fun `a hidden channel goes, and a group it empties goes too`() {
        val onlyNews = IptvMergedChannel(listOf(channel(1, "n1", "news")))
        val shown = IptvHideRules.visible(content, IptvHideRules.hideChannel(null, onlyNews))
        assertEquals(listOf("xxx", "sport"), shown.categories.map { it.id })
        assertEquals(listOf("a1", "a2", "s1", "s2"), shown.channels.map { it.key })
    }

    @Test
    fun `hiding a merged channel hides every copy, with its name kept for Settings`() {
        val twin = IptvMergedChannel(listOf(channel(4, "s1", "sport"), channel(5, "s2", "sport")))
        val hidden = IptvHideRules.hideChannel(null, twin)
        assertEquals(mapOf("s1" to "Ch s1", "s2" to "Ch s2"), hidden.channels)
        assertTrue(IptvHideRules.hides(hidden, channel(5, "s2", "sport")))
    }

    @Test
    fun `showing the last hidden thing again leaves nothing stored`() {
        val hidden = IptvHideRules.hideGroup(null, "xxx", "Adult 18+")
        assertNull(IptvHideRules.showGroup(hidden, "xxx"))
        val both = IptvHideRules.hideChannel(hidden, IptvMergedChannel(listOf(channel(1, "n1", "news"))))
        assertEquals(IptvHidden(channels = mapOf("n1" to "Ch n1")), IptvHideRules.showGroup(both, "xxx"))
        assertNull(IptvHideRules.showChannel(IptvHidden(channels = mapOf("n1" to "Ch n1")), "n1"))
    }

    @Test
    fun `Settings lists every group in the provider's order, hidden ones marked, and ones the provider dropped last`() {
        val hidden = IptvHidden(groups = mapOf("xxx" to "Adult 18+", "old" to "Old group"))
        val groups = IptvHideRules.groups(content, hidden)
        assertEquals(listOf("news", "xxx", "sport", "old"), groups.map { it.id })
        assertEquals(listOf(false, true, false, true), groups.map { it.hidden })
        assertEquals(listOf(1, 2, 2, null), groups.map { it.channels })
        // Without the list in memory only the hidden groups are known.
        assertEquals(listOf("xxx", "old"), IptvHideRules.groups(null, hidden).map { it.id })
    }

    @Test
    fun `a category id the provider lists twice gives one Settings row`() {
        // The Settings list keys rows by group id: a repeat would crash it.
        val twice = IptvPlaylistContent.build(
            playlist,
            listOf(IptvCategory("news", "News"), IptvCategory("news", "News again"), IptvCategory("sport", "Sport")),
            listOf(channel(1, "n1", "news"), channel(4, "s1", "sport")),
        )
        assertEquals(listOf("news", "sport"), IptvHideRules.groups(twice, null).map { it.id })
    }

    @Test
    fun `the player's group lists follow what is hidden`() {
        val shown = IptvHideRules.visible(content, IptvHidden(groups = mapOf("xxx" to "Adult 18+")))
        assertEquals(listOf(IptvGroups.FAVOURITES, IptvGroups.RECENT, IptvGroups.ALL, "news", "sport"), IptvGroups.ids(shown))
        val settings = IptvSettings(favourites = listOf("p:a1", "p:n1"))
        assertEquals(listOf("n1"), IptvGroups.channels(shown, IptvGroups.FAVOURITES, settings).map { it.key })
    }
}
