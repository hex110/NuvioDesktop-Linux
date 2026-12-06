package com.nuvio.app.features.iptv

import com.nuvio.app.features.livescores.LiveMatch
import com.nuvio.app.features.livescores.LiveTeam
import com.nuvio.app.features.livescores.teamNameKey
import kotlinx.serialization.Serializable

/*
 * fork:live-tv-sports-hub - Fix Channel: the viewer's word on where a match is, when the guide gets it wrong.
 * "Watch on <other channel>" from a match's page remembers that channel for the game; "Always use <channel> for <team>"
 * puts it first for every game the team plays; "Not on <channel>" drops it for the game. A link names one playlist's
 * channel ([IptvRepository.channelRef]), so it only applies on that playlist. Pure rules; tested by IptvSportLinksTest.
 */

@Serializable
enum class IptvSportLinkScope {
    /** This game is on this channel. [IptvSportLink.key] = the match id. */
    Game,

    /** Every game of this team is on this channel. [IptvSportLink.key] = [teamNameKey] of the team. */
    Team,

    /** This game is not on this channel. [IptvSportLink.key] = the match id. */
    NotGame,
}

@Serializable
data class IptvSportLink(
    val scope: IptvSportLinkScope,
    val key: String,
    /** `playlistId:channelKey`. */
    val ref: String,
    val channelName: String = "",
    /** What the link is for, for Settings: "Man Utd v Liverpool", "Manchester United". */
    val label: String = "",
    val at: Long = 0L,
)

object IptvSportLinks {
    /** A game's own links are forgotten this long after they were made: the game is long over. */
    const val GAME_KEEP_MS = 3 * 24 * 3_600_000L

    fun teamKey(team: LiveTeam): String = teamNameKey(team.name)

    /** Adds [link], replacing one with the same scope and key (a game or team has one channel; a game many "not"s), and drops stale game links. */
    fun add(links: List<IptvSportLink>, link: IptvSportLink, now: Long): List<IptvSportLink> {
        val kept = links.filterNot { old ->
            (old.scope != IptvSportLinkScope.Team && now - old.at > GAME_KEEP_MS) ||
                (old.scope == link.scope && old.key == link.key && (link.scope != IptvSportLinkScope.NotGame || old.ref == link.ref)) ||
                // Picking a channel for a game takes back a "not" on it, and the other way round.
                (old.key == link.key && old.ref == link.ref && old.scope != IptvSportLinkScope.Team && link.scope != IptvSportLinkScope.Team)
        }
        return kept + link
    }

    fun remove(links: List<IptvSportLink>, link: IptvSportLink): List<IptvSportLink> =
        links.filterNot { it.scope == link.scope && it.key == link.key && it.ref == link.ref }

    /** The team links that apply to [match], home side first. */
    fun teamLinks(links: List<IptvSportLink>, match: LiveMatch, playlistId: String): List<IptvSportLink> {
        val prefix = "$playlistId:"
        return listOf(match.home, match.away).mapNotNull { team ->
            val key = teamKey(team)
            links.firstOrNull { it.scope == IptvSportLinkScope.Team && it.key == key && it.ref.startsWith(prefix) }
        }
    }

    /** The channel keys [match] is pinned to on [playlistId], best first: the game's own pick, then each team's. */
    fun pinned(links: List<IptvSportLink>, match: LiveMatch, playlistId: String): List<String> {
        val prefix = "$playlistId:"
        val game = links.filter { it.scope == IptvSportLinkScope.Game && it.key == match.id && it.ref.startsWith(prefix) }
        return (game + teamLinks(links, match, playlistId)).map { it.ref.removePrefix(prefix) }.distinct()
    }

    /** The channel keys the viewer said [match] is not on. */
    fun excluded(links: List<IptvSportLink>, match: LiveMatch, playlistId: String): Set<String> {
        val prefix = "$playlistId:"
        return links.filter { it.scope == IptvSportLinkScope.NotGame && it.key == match.id && it.ref.startsWith(prefix) }
            .mapTo(HashSet()) { it.ref.removePrefix(prefix) }
    }

    fun matchLabel(match: LiveMatch): String = "${match.home.shortName} v ${match.away.shortName}"
}
