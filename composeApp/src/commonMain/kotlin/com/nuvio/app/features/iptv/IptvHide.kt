package com.nuvio.app.features.iptv

import kotlinx.serialization.Serializable

/*
 * fork:live-tv-hide - groups and single channels the viewer hid, for any kind of playlist (Xtream, M3U, Stalker,
 * add-on). A provider's "Adult" or "XXX" group can be hidden this way. Unlike the triage and "Never again", a hidden
 * group or channel is gone everywhere: the lists, the stages, the guide, search, the phone remote and channel up
 * and down. IptvRepository filters a playlist's channels once when it publishes them, so nothing downstream has to
 * ask. The names are kept so Settings can list what is hidden without the channel list in memory.
 */

/** What was hidden in one playlist: groups by category id and channels by key, each with the name it had. */
@Serializable
data class IptvHidden(
    val groups: Map<String, String> = emptyMap(),
    val channels: Map<String, String> = emptyMap(),
) {
    val isEmpty: Boolean get() = groups.isEmpty() && channels.isEmpty()
}

object IptvHideRules {
    /** Whether [hidden] leaves [channel] out: its group is hidden, or the channel itself is. */
    fun hides(hidden: IptvHidden?, channel: IptvChannel): Boolean =
        hidden != null && (channel.categoryId in hidden.groups || channel.key in hidden.channels)

    /**
     * [content] without what [hidden] holds. A group left empty by hidden channels goes too, as an empty provider
     * group does. Returns [content] itself when nothing is left out, so caches keyed on it stay valid.
     */
    fun visible(content: IptvPlaylistContent, hidden: IptvHidden?): IptvPlaylistContent {
        if (hidden == null || hidden.isEmpty) return content
        val channels = content.channels.filterNot { hides(hidden, it) }
        if (channels.size == content.channels.size) return content
        val used = channels.mapTo(HashSet()) { it.categoryId }
        return IptvPlaylistContent(
            playlist = content.playlist,
            categories = content.categories.filter { it.id in used },
            channels = channels,
            account = content.account,
            guideUrl = content.guideUrl,
            fetchedAt = content.fetchedAt,
        )
    }

    /** [hidden] with [categoryId] (named [name]) hidden. */
    fun hideGroup(hidden: IptvHidden?, categoryId: String, name: String): IptvHidden =
        (hidden ?: IptvHidden()).let { it.copy(groups = it.groups + (categoryId to name)) }

    /** [hidden] with every copy of [channel] hidden. */
    fun hideChannel(hidden: IptvHidden?, channel: IptvMergedChannel): IptvHidden =
        (hidden ?: IptvHidden()).let { h -> h.copy(channels = h.channels + channel.sources.associate { it.key to it.name }) }

    /** [hidden] without [categoryId]; null when nothing is left hidden. */
    fun showGroup(hidden: IptvHidden?, categoryId: String): IptvHidden? =
        hidden?.copy(groups = hidden.groups - categoryId)?.takeUnless { it.isEmpty }

    /** [hidden] without the channel [key]; null when nothing is left hidden. */
    fun showChannel(hidden: IptvHidden?, key: String): IptvHidden? =
        hidden?.copy(channels = hidden.channels - key)?.takeUnless { it.isEmpty }

    /** A group as Settings lists it: shown ones from the channel list, hidden ones too (by their stored name). */
    data class Group(val id: String, val name: String, val channels: Int?, val hidden: Boolean)

    /**
     * Every group of a playlist for the Settings list, in the provider's order, hidden ones included. [all] is the
     * whole channel list (null when it is not in memory: then only the hidden groups are known).
     */
    fun groups(all: IptvPlaylistContent?, hidden: IptvHidden?): List<Group> {
        val hiddenGroups = hidden?.groups.orEmpty()
        // distinctBy: a provider can list one category id twice, and the Settings list keys rows by id.
        val listed = all?.categories.orEmpty().distinctBy { it.id }.map { category ->
            Group(category.id, category.name, all?.byCategory?.get(category.id)?.size, category.id in hiddenGroups)
        }
        val known = listed.mapTo(HashSet()) { it.id }
        // A hidden group the provider no longer lists still shows, so it can be taken off the list.
        val gone = hiddenGroups.filterKeys { it !in known }.map { (id, name) -> Group(id, name, null, hidden = true) }
        return listed + gone
    }
}
