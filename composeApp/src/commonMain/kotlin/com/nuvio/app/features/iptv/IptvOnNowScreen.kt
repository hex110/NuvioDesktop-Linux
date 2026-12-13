package com.nuvio.app.features.iptv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.NuvioGlass
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.selectionTextColor
import com.nuvio.app.core.ui.smoothBorder
import com.nuvio.app.features.livescores.LiveMatch
import com.nuvio.app.features.livescores.LiveScoreEngine
import com.nuvio.app.features.livescores.LiveTeam
import com.nuvio.app.features.livescores.MatchPhase
import com.nuvio.app.features.tmdb.TmdbService
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * fork:live-tv-on-now - what IptvOnNow.kt works out, drawn in the Live TV tab's own glass: the wall of tiles
 * (live sport with scores, films, the usual channels) and the page a film or a recorded programme opens, with
 * Start from the beginning. IptvScreen owns the highlight and the keys; these only draw and report clicks.
 */

/** The programme page that is open: a film, or anything the provider can play from its start. */
internal data class IptvWallDetail(
    val channel: IptvMergedChannel,
    val entry: IptvEpgEntry?,
    val film: Boolean,
    val match: LiveMatch?,
    /** fork:live-tv-sports-hub - every channel showing [match], the best first; [channel] is one of them. */
    val matchChannels: List<IptvSportMatch.Candidate> = emptyList(),
)

/** One line of the programme page, top to bottom; the arrows walk them in this order. */
internal sealed interface IptvDetailAction {
    /** A recording left part way through: carry on from [positionMs] into it. */
    data class Resume(val entry: IptvEpgEntry, val positionMs: Long) : IptvDetailAction
    data class StartOver(val entry: IptvEpgEntry) : IptvDetailAction
    data object WatchLive : IptvDetailAction

    /** fork:live-tv-on-demand - play it from the start through the add-ons, found on TMDB. */
    data class OnDemand(val entry: IptvEpgEntry) : IptvDetailAction

    /** fork:live-tv-departure - tell me when [entry] starts; or [Switch] to the channel by itself; or take the reminder away. */
    data class Remind(val entry: IptvEpgEntry) : IptvDetailAction
    data class Switch(val entry: IptvEpgEntry) : IptvDetailAction
    data class CancelReminder(val reminder: IptvReminder) : IptvDetailAction

    /** fork:live-tv-decide - follow a programme by its title, or stop. */
    data class Follow(val title: String) : IptvDetailAction
    data class Unfollow(val title: String) : IptvDetailAction

    /** A programme that has finished, still in the provider's recordings. */
    data class Earlier(val entry: IptvEpgEntry) : IptvDetailAction

    /** fork:live-tv-sports-hub - Fix Channel: watch the match on another channel showing it (remembered for the game). */
    data class OtherChannel(val candidate: IptvSportMatch.Candidate) : IptvDetailAction

    /** The match is not on the page's channel: leave it out for this game. */
    data object NotThisChannel : IptvDetailAction

    /** Put the page's channel first for every game [team] plays; or take that back. */
    data class AlwaysForTeam(val team: LiveTeam) : IptvDetailAction
    data class ForgetLink(val link: IptvSportLink, val teamName: String) : IptvDetailAction
}

/** The guide's programmes for a merged channel: the first copy the guide knows. */
internal fun iptvGuideEntries(playlist: IptvPlaylist, channel: IptvMergedChannel): List<IptvEpgEntry> =
    channel.sources.firstNotNullOfOrNull { source -> IptvEpgRepository.guideEntries(playlist, source).takeIf { it.isNotEmpty() } }.orEmpty()

/** fork:live-tv-sports-hub - how many other channels showing a match its page offers. */
private const val MATCH_CHANNELS_SHOWN = 4

/** How many finished programmes the page offers, newest first. */
private const val EARLIER_SHOWN = 5

/** "15:05", "1:05:20": how far into a recording. */
private fun recordingPlace(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    val h = total / 3600
    val m = (total / 60) % 60
    val s = total % 60
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}" else "$m:${s.toString().padStart(2, '0')}"
}

internal fun iptvDetailActions(
    playlist: IptvPlaylist,
    detail: IptvWallDetail,
    now: Long,
    /** fork:live-tv-departure - null with the switch off. */
    reminders: List<IptvReminder>? = null,
    /** fork:live-tv-decide - null with the switch off. */
    follows: List<String>? = null,
    /** fork:live-tv-on-demand - Settings > Live TV > From the start, on demand. */
    onDemand: Boolean = false,
    /** Where a recording of a programme was left ([IptvRepository.catchupPosition]); null when it was not. */
    resumeAt: (IptvEpgEntry) -> Long? = { null },
    /** fork:live-tv-sports-hub - the Fix Channel links; a match's page offers the other channels and the team links. */
    sportLinks: List<IptvSportLink> = emptyList(),
): List<IptvDetailAction> = buildList {
    val entry = detail.entry
    if (reminders != null && entry != null && entry.startMs > now) {
        val set = IptvReminderRules.find(reminders, playlist.id, detail.channel, entry.startMs)
        if (set != null) {
            add(IptvDetailAction.CancelReminder(set))
        } else {
            add(IptvDetailAction.Remind(entry))
            add(IptvDetailAction.Switch(entry))
        }
    }
    val catchup = entry != null && IptvCatchup.available(playlist, detail.channel, entry, now)
    if (catchup && entry != null) {
        resumeAt(entry)?.let { add(IptvDetailAction.Resume(entry, it)) }
        add(IptvDetailAction.StartOver(entry))
    }
    if (onDemand && entry != null && IptvOnDemandRules.worth(entry, now, catchup)) add(IptvDetailAction.OnDemand(entry))
    add(IptvDetailAction.WatchLive)
    val match = detail.match
    if (match != null) {
        detail.matchChannels.filter { it.programme.channel.primary.uid != detail.channel.primary.uid }.take(MATCH_CHANNELS_SHOWN)
            .forEach { add(IptvDetailAction.OtherChannel(it)) }
        add(IptvDetailAction.NotThisChannel)
        val refs = detail.channel.sources.mapTo(HashSet()) { "${playlist.id}:${it.key}" }
        val teamLinks = IptvSportLinks.teamLinks(sportLinks, match, playlist.id)
        listOf(match.home, match.away).forEach { team ->
            val link = teamLinks.firstOrNull { it.key == IptvSportLinks.teamKey(team) }
            if (link != null && link.ref in refs) add(IptvDetailAction.ForgetLink(link, team.shortName)) else add(IptvDetailAction.AlwaysForTeam(team))
        }
    }
    if (follows != null && entry != null) {
        add(if (IptvDecide.isFollowed(follows, entry.title)) IptvDetailAction.Unfollow(entry.title) else IptvDetailAction.Follow(entry.title))
    }
    val source = IptvCatchup.source(playlist, detail.channel) ?: return@buildList
    val from = now - minOf(source.archiveDays * 24 * 3_600_000L, 12 * 3_600_000L)
    iptvGuideEntries(playlist, detail.channel)
        .filter { it.endMs <= now && it.startMs >= from && it != entry }
        .takeLast(EARLIER_SHOWN)
        .asReversed()
        .forEach { add(IptvDetailAction.Earlier(it)) }
}

/** fork:live-tv-sports-hub - Fix Channel for a match on [playlist]: the pinned channels and the uids it is not on. */
internal fun iptvSportFix(
    playlist: IptvPlaylist,
    settings: IptvSettings,
    byRef: Map<String, IptvMergedChannel>,
): (LiveMatch) -> Pair<List<IptvMergedChannel>, Set<Int>> = fix@{ match ->
    if (settings.sportLinks.isEmpty()) return@fix emptyList<IptvMergedChannel>() to emptySet()
    val pinned = IptvSportLinks.pinned(settings.sportLinks, match, playlist.id).mapNotNull { byRef[IptvRepository.channelRef(playlist.id, it)] }
    val excluded = IptvSportLinks.excluded(settings.sportLinks, match, playlist.id)
        .mapNotNullTo(HashSet()) { byRef[IptvRepository.channelRef(playlist.id, it)]?.primary?.uid }
    pinned to excluded
}

/** The wall for [playlist], from the guide as it stands; pure once the guide and the settings are read. */
internal fun buildIptvWall(
    playlist: IptvPlaylist,
    content: IptvPlaylistContent,
    merged: List<IptvMergedChannel>,
    settings: IptvSettings,
    matches: List<LiveMatch>,
    now: Long,
    /** fork:live-tv-triage - the categories the triage kept; null = all. The viewer's own channels are never left out. */
    shownCategories: Set<String>? = null,
    /** fork:live-tv-evening - the typed line of Just ask and how many answers "Not that" has passed. */
    ask: String = "",
    askSkips: Int = 0,
): IptvWallModel {
    val categoryNames = content.categoryNames
    val channels = merged.mapNotNull { channel ->
        if (!shownCategories.keeps(channel)) return@mapNotNull null
        val around = iptvGuideEntries(playlist, channel).filter { it.endMs > now - 5 * 60_000L && it.startMs < now + 12 * 3_600_000L }
        if (around.isEmpty()) null else IptvChannelNow(channel, around, categoryNames[channel.primary.categoryId].orEmpty())
    }
    val byRef = HashMap<String, IptvMergedChannel>()
    merged.forEach { channel -> channel.sources.forEach { byRef[IptvRepository.channelRef(playlist.id, it.key)] = channel } }
    val prefix = IptvRepository.channelRef(playlist.id, "")
    // What is usually on at this hour, then the starred channels, then the last ones watched.
    val likely = IptvUsuals.rank(settings.plays.filter { it.ref.startsWith(prefix) }, now) + settings.favourites + settings.recents
    val usuals = likely.asSequence().mapNotNull { byRef[it] }.distinctBy { it.primary.uid }.take(8).toList()
    // fork:live-tv-departure - the board looks at the lineup's channels when there is one, else at every channel.
    val soon = if (settings.departure) {
        val lineupKeys = settings.lineup[playlist.id]?.toHashSet()?.takeIf { settings.lineupOn && it.isNotEmpty() }
        IptvDeparture.buckets(channels, now, only = lineupKeys?.let { keys -> { channel: IptvMergedChannel -> channel.sources.any { it.key in keys } } })
    } else {
        emptyList()
    }
    // fork:live-tv-decide - the four "decide for me" sections, built from the lineup (or the usual channels) and the guide.
    val sections = if (settings.decide) {
        val lineupKeys = settings.lineup[playlist.id]?.toHashSet()?.takeIf { settings.lineupOn && it.isNotEmpty() }
        val inLineup: ((IptvMergedChannel) -> Boolean)? = lineupKeys?.let { keys -> { channel: IptvMergedChannel -> channel.sources.any { it.key in keys } } }
        val own = if (lineupKeys != null) merged.filter { inLineup!!(it) } else (usuals + (settings.favourites + settings.recents).mapNotNull { byRef[it] }).distinctBy { it.primary.uid }
        val past = own.flatMap { channel ->
            iptvGuideEntries(playlist, channel).filter { it.endMs <= now && it.startMs >= now - 24 * 3_600_000L }.map { IptvWallProgramme(channel, it) }
        }.filter { IptvCatchup.available(playlist, it.channel, it.entry, now) }
        val night = IptvDecide.nightOf(now)
        val three = IptvDecide.three(channels, usuals, inLineup, now, IptvDecide.rotationFor(settings.shuffle, night))
        val board = IptvDecide.minutes(channels, past, now, settings.minutes)
        val ahead = if (settings.follows.isEmpty()) emptyList() else merged.flatMap { channel ->
            iptvGuideEntries(playlist, channel).filter { it.endMs > now }.map { IptvWallProgramme(channel, it) }
        }
        IptvDecide.sections(
            three = three,
            board = board,
            minutes = settings.minutes,
            canReshuffle = IptvDecide.canReshuffle(settings.shuffle, night),
            earlier = IptvDecide.earlier(past, settings.follows, now),
            followResults = IptvDecide.follows(settings.follows, ahead, inLineup),
        )
    } else {
        emptyMap()
    }
    // fork:live-tv-evening - Tonight's running order and Just ask, over the lineup (or the usual channels).
    val evening = if (settings.evening) {
        val lineupKeys = settings.lineup[playlist.id]?.toHashSet()?.takeIf { settings.lineupOn && it.isNotEmpty() }
        val ownUids = (usuals + (settings.favourites + settings.recents).mapNotNull { byRef[it] }).map { it.primary.uid }.toHashSet()
        fun allowed(channel: IptvMergedChannel): Boolean =
            if (lineupKeys != null) channel.sources.any { it.key in lineupKeys } else channel.primary.uid in ownUids
        val guide = channels.filter { allowed(it.channel) }.flatMap { on -> on.entries.map { IptvWallProgramme(on.channel, it) } }
        val usualKeys = usuals.map { it.primary.key }.toHashSet()
        val bedMs = IptvRunningOrder.bedtimeMs(now, com.nuvio.app.features.tonight.TonightSettingsRepository.state.value.bedMinuteOfDay)
        val slots = IptvRunningOrder.build(guide, settings.follows, usualKeys, now, bedMs)
        val answer = if (ask.isBlank()) null else IptvAsk.answer(ask, guide, settings.follows, usualKeys, now, askSkips)
        mapOf(
            IptvRunningOrder.SECTION to IptvEveningRows.order(slots, IptvRunningOrder.approved(playlist.id, slots, settings.reminders), bedMs),
            IptvAsk.SECTION to IptvEveningRows.ask(ask, answer),
        )
    } else {
        emptyMap()
    }
    return IptvWall.build(
        channels, matches, usuals, now, soon, sections + evening,
        fix = iptvSportFix(playlist, settings, byRef),
        names = if (matches.isEmpty()) null else IptvSportMatch.ChannelNames.of(merged),
    )
}

/**
 * The wall's model, rebuilt off the UI thread when the guide, the scores or the viewer's lists change, and every
 * couple of minutes as programmes start and end. Null until the first one is ready.
 */
@Composable
internal fun rememberIptvWall(
    playlist: IptvPlaylist,
    content: IptvPlaylistContent?,
    merged: List<IptvMergedChannel>?,
    settings: IptvSettings,
    now: Long,
    guideVersion: Int,
    shownCategories: Set<String>? = null,
    ask: String = "",
    askSkips: Int = 0,
): IptvWallModel? {
    val matches by LiveScoreEngine.followed.collectAsStateWithLifecycle()
    val tick = now / 120_000L
    // What the wall is built from, less the clock, the guide and the scores: a wall built from the same answers a
    // few minutes ago is shown on return while the fresh one is built.
    val answers = listOf(
        playlist.id, shownCategories, settings.plays.size, settings.favourites, settings.recents, settings.departure,
        settings.lineup[playlist.id], settings.decide, settings.minutes, settings.shuffle, settings.follows,
        settings.evening, settings.reminders.size, ask, askSkips,
    )
    val model = produceState(
        remember { merged?.let { IptvWallCache.recent(answers, it, System.currentTimeMillis()) } },
        playlist.id, merged, guideVersion, tick, matches, settings.plays.size, settings.favourites, settings.recents, shownCategories,
        settings.departure, settings.lineup[playlist.id],
        settings.decide, settings.minutes, settings.shuffle, settings.follows,
        settings.evening, settings.reminders.size, ask, askSkips,
    ) {
        value = if (content == null || merged == null) {
            null
        } else {
            withContext(Dispatchers.Default) { buildIptvWall(playlist, content, merged, settings, matches, System.currentTimeMillis(), shownCategories, ask, askSkips) }
                .also { IptvWallCache.put(answers, merged, it) }
        }
    }
    return model.value
}

/**
 * The last wall built, so coming back to the Sport or Films stage (or On Now) shows it on the first frame instead of
 * "Reading the guide..." while a fresh one is built. Cleared with the stage cache when idle Live TV is released.
 */
internal object IptvWallCache {
    private class Entry(val answers: List<Any?>, val merged: List<IptvMergedChannel>, val value: IptvWallModel, val builtAt: Long)

    @Volatile
    private var entry: Entry? = null

    fun recent(answers: List<Any?>, merged: List<IptvMergedChannel>, now: Long): IptvWallModel? {
        val current = entry ?: return null
        return current.value.takeIf {
            current.merged === merged && current.answers == answers && now - current.builtAt <= IptvStageModelCache.STALE_SHOWN_MS
        }
    }

    fun put(answers: List<Any?>, merged: List<IptvMergedChannel>, value: IptvWallModel) {
        entry = Entry(answers, merged, value, System.currentTimeMillis())
    }

    fun clear() {
        entry = null
    }
}

/** Film artwork and blurb from TMDB by title; nothing without a TMDB key, and the card then shows the channel's logo. */
internal object IptvFilmArt {
    data class Art(val poster: String?, val backdrop: String?, val overview: String?, val year: String?, val title: String? = null)

    private val none = Art(null, null, null, null, null)
    private val found = ConcurrentHashMap<String, Art>()

    private fun key(title: String, year: Int? = null): String =
        "${IptvOnNow.filmQuery(title).first.lowercase()}:${year ?: ""}"

    /** What is already known, without a request. */
    fun peek(title: String, year: Int? = null): Art? = found[key(title, year)]?.takeIf { it !== none }

    suspend fun find(title: String, yearHint: Int? = null): Art? {
        val (query, titleYear) = IptvOnNow.filmQuery(title)
        val year = yearHint ?: titleYear
        val key = key(title, year)
        found[key]?.let { return it.takeIf { art -> art !== none } }
        if (query.isBlank()) return null
        val wanted = IptvDecide.normalise(query)
        val wantedCompact = wanted.replace(" ", "")
        val results = try {
            withContext(Dispatchers.Default) {
                val primary = TmdbService.searchTitles(query, mediaType = "movie", year = year)
                if (primary.isNotEmpty() || year == null) primary else TmdbService.searchTitles(query, mediaType = "movie", year = null)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            return null // not remembered: the next look may have a connection
        }
        val matching = results.filter { r ->
            listOfNotNull(r.title, r.originalTitle).any { raw ->
                val norm = IptvDecide.normalise(raw)
                norm == wanted || norm.replace(" ", "") == wantedCompact
            }
        }
        val pool = matching.ifEmpty { results }
        val best = pool.sortedWith(
            compareBy<com.nuvio.app.features.tmdb.TmdbSearchResult> { r ->
                val ry = r.releaseDate?.take(4)?.toIntOrNull()
                when {
                    year == null || ry == null -> 1
                    ry == year -> 0
                    kotlin.math.abs(ry - year) == 1 -> 1
                    else -> 2
                }
            }.thenByDescending { it.popularity }.thenByDescending { it.voteCount },
        ).firstOrNull()
        val art = if (best == null) {
            none
        } else {
            Art(
                poster = best.posterPath?.takeIf { it.isNotBlank() }?.let { "https://image.tmdb.org/t/p/w342$it" },
                backdrop = best.backdropPath?.takeIf { it.isNotBlank() }?.let { "https://image.tmdb.org/t/p/w780$it" },
                overview = best.overview?.takeIf { it.isNotBlank() },
                year = best.releaseDate?.take(4)?.takeIf { it.length == 4 },
                title = best.title?.takeIf { it.isNotBlank() },
            )
        }
        found[key] = art
        return art.takeIf { it !== none }
    }
}

@Composable
internal fun rememberFilmArt(title: String, year: Int? = null): IptvFilmArt.Art? =
    produceState<IptvFilmArt.Art?>(IptvFilmArt.peek(title, year), title, year) { value = IptvFilmArt.find(title, year) }.value

/** Segmented pill on the Sport stage header so the user can compare clean glass vs. coloured team-split middle backgrounds. */
@Composable
internal fun SportCardBackgroundToggle(tinted: Boolean, onChange: (Boolean) -> Unit) {
    val tokens = MaterialTheme.nuvio
    val pillShape = RoundedCornerShape(50)
    Row(
        modifier = Modifier
            .clip(pillShape)
            .background(Color.Black.copy(alpha = 0.28f))
            .border(1.dp, Color.White.copy(alpha = 0.10f), pillShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf(false to "Clean middle", true to "Coloured middle").forEach { (value, label) ->
            val active = tinted == value
            Box(
                modifier = Modifier
                    .clip(pillShape)
                    .background(if (active) tokens.colors.accent else Color.Transparent)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onChange(value) },
                    )
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) tokens.colors.onAccent else tokens.colors.textMuted,
                    maxLines = 1,
                )
            }
        }
    }
}

private val SportTileHeight = 138.dp
private val TallSportTileHeight = 224.dp
private val FilmTileHeight = 164.dp
private val ChannelTileHeight = 76.dp

private fun tileHeight(item: IptvWallItem, tallSportCards: Boolean = false): Dp = when (item) {
    is IptvWallItem.Match -> if (tallSportCards) TallSportTileHeight else SportTileHeight
    is IptvWallItem.Programme -> if (item.film) FilmTileHeight else if (tallSportCards) TallSportTileHeight else SportTileHeight
    is IptvWallItem.Channel -> ChannelTileHeight
    is IptvWallItem.Action -> ChannelTileHeight
    is IptvWallItem.Note -> SportTileHeight
}

private fun lengthText(ms: Long): String {
    val minutes = (ms / 60_000L).toInt()
    return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
}

private fun minutesText(ms: Long): String = "${(ms / 60_000L).coerceAtLeast(1)} min"

/** "71 min in" for something on, "Starts in 19 min" for something about to be. */
private fun stateText(entry: IptvEpgEntry, now: Long): String =
    if (entry.startMs <= now) "${minutesText(now - entry.startMs)} in" else "Starts in ${minutesText(entry.startMs - now)}"

/**
 * The wall: titled rows of tiles. [focusRow] and [focusCol] are the keyboard's highlight (row -1 = none);
 * [onActivate] reports a click with the tile's place, so the highlight can follow the mouse.
 */
@Composable
internal fun IptvWallContent(
    playlist: IptvPlaylist,
    rows: List<IptvWallRow>,
    now: Long,
    listState: LazyListState,
    focusRow: Int,
    focusCol: Int,
    onActivate: (row: Int, col: Int, item: IptvWallItem) -> Unit,
    // fork:live-tv-consolidate - right-click on a match, programme or channel tile: its menu, as holding OK does.
    onMenu: ((row: Int, col: Int, item: IptvWallItem) -> Unit)? = null,
    tallSportCards: Boolean = false,
    sportCardTint: Boolean = false,
    posterFilmCards: Boolean = false,
    headerAction: (@Composable () -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(if (posterFilmCards) 14.dp else 12.dp),
    ) {
        itemsIndexed(rows, key = { _, row -> row.items.first().key }) { rowIndex, row ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (row.title != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = if (rowIndex == 0) 0.dp else 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = row.title,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.colors.textPrimary,
                        )
                        if (row.note != null) {
                            Text(text = row.note, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted)
                        }
                        if (rowIndex == 0 && headerAction != null) {
                            Spacer(Modifier.weight(1f))
                            headerAction()
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(if (posterFilmCards) 14.dp else 12.dp)) {
                    row.items.forEachIndexed { col, item ->
                        Box(modifier = Modifier.weight(1f)) {
                            IptvWallTile(
                                playlist = playlist,
                                item = item,
                                now = now,
                                focused = rowIndex == focusRow && col == focusCol,
                                onClick = { onActivate(rowIndex, col, item) },
                                onMenu = onMenu?.takeIf { item !is IptvWallItem.Action && item !is IptvWallItem.Note }
                                    ?.let { menu -> { menu(rowIndex, col, item) } },
                                tallSportCards = tallSportCards,
                                sportCardTint = sportCardTint,
                                posterFilmCards = posterFilmCards,
                            )
                        }
                    }
                    // A short last row keeps its tiles the width of the rows above.
                    repeat(row.columns - row.items.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun IptvWallTile(
    playlist: IptvPlaylist,
    item: IptvWallItem,
    now: Long,
    focused: Boolean,
    onClick: () -> Unit,
    onMenu: (() -> Unit)? = null,
    tallSportCards: Boolean = false,
    sportCardTint: Boolean = false,
    posterFilmCards: Boolean = false,
) {
    val tokens = MaterialTheme.nuvio
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = NuvioGlass.Shape
    // A match the guide has no channel for can be read but not played.
    val dead = (item is IptvWallItem.Match && item.programme == null) || (item is IptvWallItem.Action && !item.enabled) || item is IptvWallItem.Note
    val usePosterCard = posterFilmCards && item is IptvWallItem.Programme && item.film
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (usePosterCard) Modifier else Modifier.height(tileHeight(item, tallSportCards)))
            .iptvGlass(shape, raised = focused || (hovered && !dead))
            // Clipped after the edge: a clip is not anti-aliased here and stair-steps an edge drawn inside it.
            .clip(shape)
            .then(if (focused) Modifier.smoothBorder(1.5.dp, tokens.colors.borderFocus, shape) else Modifier)
            .clickable(interactionSource = interaction, indication = null, enabled = !dead, onClick = onClick)
            .stageSecondary(onMenu),
    ) {
        when (item) {
            is IptvWallItem.Match -> if (tallSportCards) {
                TallMatchTile(item, now, tinted = sportCardTint)
            } else {
                MatchTile(item, now)
            }
            is IptvWallItem.Programme -> if (item.film) {
                val canStartOver = IptvCatchup.available(playlist, item.programme.channel, item.programme.entry, now)
                if (posterFilmCards) {
                    CinemaFilmTile(item.programme, now, canStartOver = canStartOver)
                } else {
                    FilmTile(item.programme, now, canStartOver = canStartOver)
                }
            } else if (tallSportCards) {
                TallSportProgrammeTile(item.programme, now, item.tag, item.over, item.alsoOn, tinted = sportCardTint)
            } else {
                SportProgrammeTile(item.programme, now, item.tag, item.over, item.alsoOn)
            }
            is IptvWallItem.Channel -> ChannelTile(item)
            is IptvWallItem.Action -> ActionTile(item)
            is IptvWallItem.Note -> NoteTile(item)
        }
    }
}

@Composable
private fun LiveDot() {
    Box(Modifier.size(7.dp).clip(CircleShape).background(MaterialTheme.nuvio.colors.accent))
}

@Composable
internal fun ProgressLine(progress: Float, height: Dp = 3.dp) {
    val tokens = MaterialTheme.nuvio
    val fraction = progress.coerceIn(0f, 1f)
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.14f)),
    ) {
        if (fraction > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fraction)
                    .clip(shape)
                    .background(tokens.colors.accent),
            )
        }
    }
}

/** Where a match stands: its clock while it is on, its kick-off time before. Second: whether it is on. */
private fun matchState(match: LiveMatch): Pair<String, Boolean> = when (match.phase) {
    MatchPhase.Live -> (match.clock?.takeIf { it.isNotBlank() } ?: "Live") to true
    MatchPhase.HalfTime -> "Half-time" to true
    MatchPhase.Before -> (match.startEpochMs?.let(::formatTime) ?: "Today") to false
    MatchPhase.Finished -> "Full-time" to false
    MatchPhase.Postponed -> "Postponed" to false
}

@Composable
private fun ScoreLine(name: String, score: Int?, side: IptvSportSide? = null) {
    val tokens = MaterialTheme.nuvio
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // fork:live-tv-sport-art - the team's badge or the fighter's photo.
        if (side != null) IptvCrest(side, 24.dp)
        Text(
            text = name,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = tokens.colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (score != null) {
            Text(
                text = score.toString(),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.textPrimary,
            )
        }
    }
}

@Composable
private fun TileTopLine(left: String, right: String, live: Boolean) {
    val tokens = MaterialTheme.nuvio
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = left,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = tokens.colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (live) LiveDot()
        Text(
            text = right,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = tokens.colors.textPrimary,
            maxLines = 1,
        )
    }
}

@Composable
private fun MatchTile(item: IptvWallItem.Match, now: Long) {
    val tokens = MaterialTheme.nuvio
    val match = item.match
    val (state, live) = matchState(match)
    val showScore = match.phase != MatchPhase.Before && match.phase != MatchPhase.Postponed
    // fork:live-tv-sport-art - badges (or fighters' photos), and a fight night's name kept off the fighter's.
    val info = remember(match.id, match.home.name, match.away.name) { IptvSportTitle.ofMatch(match) }
    val art = rememberSportArt(info)
    val fight = info.people
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        TileTopLine(info.competition ?: match.competitionName ?: match.sport.label, state, live)
        ScoreLine(if (fight) info.sides[0] else match.home.shortName, match.homeScore.takeIf { showScore }, art?.sides?.getOrNull(0))
        ScoreLine(if (fight) info.sides[1] else match.away.shortName, match.awayScore.takeIf { showScore }, art?.sides?.getOrNull(1))
        // fork:live-tv-sports-hub - "Maybe · Sky Sports Football · also on TNT Sports 1" when the guide is not sure.
        val best = item.programme?.channel?.primary
        val others = item.channels.drop(1).map { it.programme.channel.primary.name }.filter { it.isNotBlank() }
        Text(
            text = when {
                best != null -> listOfNotNull(item.level?.label, best.name.ifBlank { "Channel ${best.num}" }).joinToString(" · ") + IptvProgrammeLine.alsoOn(others)
                // fork:live-tv-sports-hub - a result on the Sports page has no channel to go to.
                match.phase == MatchPhase.Finished || match.phase == MatchPhase.Postponed -> match.competitionName.orEmpty()
                match.broadcasts.isNotEmpty() -> "Not in your guide · listed on ${match.broadcasts.first()}"
                else -> "Not found in the guide"
            },
            style = MaterialTheme.typography.bodySmall,
            color = tokens.colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SportProgrammeTile(programme: IptvWallProgramme, now: Long, tag: String? = null, over: Int = 0, alsoOn: List<String> = emptyList()) {
    val tokens = MaterialTheme.nuvio
    val entry = programme.entry
    // fork:live-tv-stage - every programme tile has the same four lines: a label, the title, one metadata line, a progress bar.
    // fork:live-tv-sport-art - a fixture reads as competition and round on top, the two sides as the title, their badges beside.
    val info = rememberSportInfo(entry.title, entry.kind)
    val art = rememberSportArt(info)
    val label = (tag ?: info?.label ?: entry.kind ?: "Live TV").uppercase()
    Column(
        modifier = Modifier.fillMaxSize().alpha(if (over > 0) 0.6f else 1f).padding(horizontal = 16.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                color = tokens.colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (info?.live == true) {
                LiveDot()
                Text("LIVE", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = tokens.colors.textPrimary)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = info?.headline ?: IptvSportTitle.clean(entry.title),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (art != null) IptvMatchup(art, crest = 40.dp)
        }
        Text(
            text = IptvProgrammeLine.text(programme.channel.primary.name.ifBlank { "Channel ${programme.channel.primary.num}" }, entry, now, over, ::formatTime) +
                IptvProgrammeLine.alsoOn(alsoOn),
            style = MaterialTheme.typography.bodySmall,
            color = tokens.colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        ProgressLine(if (programme.onNow(now)) entry.progress(now) else 0f)
    }
}

private val SportLiveTimerColor = Color(0xFF7DD3FC)
private val SportUpcomingTimerColor = Color(0xFFFCD34D)

private fun Modifier.sportSplitBackground(homeName: String, awayName: String): Modifier {
    val home = sportSideColor(homeName, saturation = 0.58f, value = 0.56f)
    val away = sportSideColor(awayName, saturation = 0.58f, value = 0.56f)
    return drawBehind {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val dx = size.width * 0.48f
        val dy = size.height * 0.30f
        drawRect(
            brush = Brush.linearGradient(
                0.00f to home.copy(alpha = 0.30f),
                0.43f to home.copy(alpha = 0.13f),
                0.50f to Color.Black.copy(alpha = 0.30f),
                0.57f to away.copy(alpha = 0.13f),
                1.00f to away.copy(alpha = 0.30f),
                start = Offset(cx - dx, cy - dy),
                end = Offset(cx + dx, cy + dy),
            ),
        )
    }
}

private fun sportEventBrush(name: String): Brush {
    val accent = sportSideColor(name, saturation = 0.54f, value = 0.52f)
    return Brush.verticalGradient(
        0.0f to accent.copy(alpha = 0.22f),
        1.0f to Color.Transparent,
    )
}

@Composable
private fun TallSportHeader(label: String, timerText: String, timerColor: Color) {
    Column(modifier = Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.26f))) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp,
                color = Color.White.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = timerText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = timerColor,
                maxLines = 1,
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.06f)))
    }
}

@Composable
private fun TallSportFooter(
    channelText: String,
    extraCount: Int,
    rightText: String?,
    progress: Float?,
) {
    val tokens = MaterialTheme.nuvio
    Column(modifier = Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.38f))) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.08f)))
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 9.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = channelText,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.88f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (extraCount > 0) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(Color.White.copy(alpha = 0.11f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "+$extraCount more",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.86f),
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (!rightText.isNullOrBlank()) {
                    Text(
                        text = rightText,
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.colors.textMuted,
                        maxLines = 1,
                    )
                }
            }
            if (progress != null) {
                ProgressLine(progress, height = 3.5.dp)
            }
        }
    }
}

@Composable
private fun TallMatchupStage(
    home: IptvSportSide,
    away: IptvSportSide,
    homeName: String,
    awayName: String,
    centerText: String,
    isScore: Boolean,
    tinted: Boolean,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val bgModifier = if (tinted) Modifier.sportSplitBackground(homeName, awayName) else Modifier
    Row(
        modifier = modifier.fillMaxWidth().then(bgModifier).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            IptvCrest(home, size = 54.dp, circular = true)
            Text(
                text = homeName,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.textPrimary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = if (isScore) 0.12f else 0.08f))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(50))
                .padding(horizontal = if (isScore) 10.dp else 8.dp, vertical = if (isScore) 4.dp else 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = centerText,
                style = if (isScore) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (isScore) tokens.colors.textPrimary else Color.White.copy(alpha = 0.72f),
                maxLines = 1,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            IptvCrest(away, size = 54.dp, circular = true)
            Text(
                text = awayName,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.textPrimary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TallSportProgrammeTile(
    programme: IptvWallProgramme,
    now: Long,
    tag: String? = null,
    over: Int = 0,
    alsoOn: List<String> = emptyList(),
    tinted: Boolean = false,
) {
    val tokens = MaterialTheme.nuvio
    val entry = programme.entry
    val info = rememberSportInfo(entry.title, entry.kind)
    val art = rememberSportArt(info)
    val label = (tag ?: info?.label ?: entry.kind ?: "Live TV").uppercase()
    val onNow = programme.onNow(now)
    val timerText = when {
        onNow -> "LIVE · ${formatTime(entry.endMs)}"
        entry.startMs > now -> stateText(entry, now)
        else -> formatTime(entry.endMs)
    }
    val timerColor = when {
        onNow -> SportLiveTimerColor
        entry.startMs > now -> SportUpcomingTimerColor
        else -> tokens.colors.textMuted
    }
    val channelName = programme.channel.primary.name.ifBlank { "Channel ${programme.channel.primary.num}" }
    val headline = info?.headline ?: IptvSportTitle.clean(entry.title)

    Column(modifier = Modifier.fillMaxSize().alpha(if (over > 0) 0.6f else 1f)) {
        TallSportHeader(label = label, timerText = timerText, timerColor = timerColor)
        if (art != null && art.sides.size >= 2) {
            TallMatchupStage(
                home = art.sides[0],
                away = art.sides[1],
                homeName = art.sides[0].name,
                awayName = art.sides[1].name,
                centerText = "VS",
                isScore = false,
                tinted = tinted,
                modifier = Modifier.weight(1f),
            )
        } else {
            val bgModifier = if (tinted) Modifier.background(sportEventBrush(headline)) else Modifier
            val logo = IptvLogos.good(programme.channel.primary.logo)
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().then(bgModifier).padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (logo != null) {
                        NuvioAsyncImage(
                            model = logo,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize().padding(10.dp),
                            contentScale = ContentScale.Fit,
                        )
                    } else {
                        Icon(
                            Icons.Rounded.SportsSoccer,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.82f),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = headline,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.textPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        TallSportFooter(
            channelText = channelName,
            extraCount = alsoOn.size,
            rightText = if (onNow) stateText(entry, now) else formatTime(entry.startMs),
            progress = if (onNow) entry.progress(now) else 0f,
        )
    }
}

@Composable
private fun TallMatchTile(item: IptvWallItem.Match, now: Long, tinted: Boolean = false) {
    val tokens = MaterialTheme.nuvio
    val match = item.match
    val (state, live) = matchState(match)
    val showScore = match.phase != MatchPhase.Before && match.phase != MatchPhase.Postponed
    val info = remember(match.id, match.home.name, match.away.name) { IptvSportTitle.ofMatch(match) }
    val art = rememberSportArt(info)
    val fight = info.people
    val homeName = if (fight) info.sides[0] else match.home.shortName
    val awayName = if (fight) info.sides[1] else match.away.shortName
    val homeSide = art?.sides?.getOrNull(0) ?: IptvSportSide(homeName, null, fight)
    val awaySide = art?.sides?.getOrNull(1) ?: IptvSportSide(awayName, null, fight)
    val label = (info.competition ?: match.competitionName ?: match.sport.label).uppercase()
    val timerText = if (live) "LIVE · $state" else state
    val timerColor = when {
        live -> SportLiveTimerColor
        match.phase == MatchPhase.Before -> SportUpcomingTimerColor
        else -> tokens.colors.textMuted
    }
    val centerText = if (showScore && match.homeScore != null && match.awayScore != null) {
        "${match.homeScore} - ${match.awayScore}"
    } else {
        "VS"
    }
    val best = item.programme?.channel?.primary
    val othersCount = item.channels.drop(1).count { it.programme.channel.primary.name.isNotBlank() }
    val channelText = when {
        best != null -> listOfNotNull(item.level?.label, best.name.ifBlank { "Channel ${best.num}" }).joinToString(" · ")
        match.phase == MatchPhase.Finished || match.phase == MatchPhase.Postponed -> match.competitionName.orEmpty()
        match.broadcasts.isNotEmpty() -> "Not in guide · ${match.broadcasts.first()}"
        else -> "Not found in the guide"
    }
    val prog = item.programme
    val rightText = prog?.let { if (it.onNow(now)) stateText(it.entry, now) else formatTime(it.entry.startMs) }
    val progress = prog?.let { if (it.onNow(now)) it.entry.progress(now) else 0f }

    Column(modifier = Modifier.fillMaxSize()) {
        TallSportHeader(label = label, timerText = timerText, timerColor = timerColor)
        TallMatchupStage(
            home = homeSide,
            away = awaySide,
            homeName = homeName,
            awayName = awayName,
            centerText = centerText,
            isScore = showScore && match.homeScore != null && match.awayScore != null,
            tinted = tinted,
            modifier = Modifier.weight(1f),
        )
        TallSportFooter(
            channelText = channelText,
            extraCount = if (best != null) othersCount else 0,
            rightText = rightText,
            progress = progress,
        )
    }
}

private val FixtureCardHeight = 206.dp

/**
 * Fixtures page timeline: compact centered day pill bar at the top, followed by a left kick-off time rail
 * paired with a 3-column grid of match cards (competition header, circular team crests, plain-text channel footer).
 */
@Composable
internal fun IptvFixturesContent(
    rows: List<IptvWallRow>,
    now: Long,
    listState: LazyListState,
    focusRow: Int,
    focusCol: Int,
    onActivate: (row: Int, col: Int, item: IptvWallItem) -> Unit,
    onMenu: ((row: Int, col: Int, item: IptvWallItem) -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        itemsIndexed(rows, key = { _, row -> row.items.first().key }) { rowIndex, row ->
            val first = row.items.firstOrNull()
            when {
                rowIndex == 0 && first is IptvWallItem.Action -> {
                    Box(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp), contentAlignment = Alignment.Center) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.Black.copy(alpha = 0.30f))
                                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(16.dp))
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            row.items.forEachIndexed { col, item ->
                                if (item is IptvWallItem.Action) {
                                    FixtureDayPill(
                                        item = item,
                                        focused = rowIndex == focusRow && col == focusCol,
                                        onClick = { onActivate(rowIndex, col, item) },
                                    )
                                }
                            }
                        }
                    }
                }
                first is IptvWallItem.Note -> {
                    val shape = NuvioGlass.Shape
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(SportTileHeight)
                            .iptvGlass(shape, raised = rowIndex == focusRow)
                            .clip(shape),
                    ) {
                        NoteTile(first)
                    }
                }
                else -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = if (row.title != null && rowIndex > 1) 4.dp else 0.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        // Left kick-off time / section rail
                        Column(
                            modifier = Modifier.width(140.dp).padding(top = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            val title = row.title
                            if (title != null) {
                                val titleColor = when (title) {
                                    "Live now" -> SportLiveTimerColor
                                    "Results" -> tokens.colors.textMuted
                                    else -> tokens.colors.textPrimary
                                }
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = titleColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (row.note != null) {
                                    Text(
                                        text = row.note,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.colors.textMuted,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        // Right 3-column fixture cards
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            row.items.forEachIndexed { col, item ->
                                Box(modifier = Modifier.weight(1f)) {
                                    if (item is IptvWallItem.Match) {
                                        FixtureTimelineCard(
                                            item = item,
                                            now = now,
                                            showKickoffInHeader = row.title == "Your teams",
                                            focused = rowIndex == focusRow && col == focusCol,
                                            onClick = { onActivate(rowIndex, col, item) },
                                            onMenu = onMenu?.let { menu -> { menu(rowIndex, col, item) } },
                                        )
                                    }
                                }
                            }
                            repeat(row.columns - row.items.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FixtureDayPill(item: IptvWallItem.Action, focused: Boolean, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pillShape = RoundedCornerShape(12.dp)
    val bg = when {
        item.selected -> tokens.colors.accent
        hovered -> Color.White.copy(alpha = 0.08f)
        else -> Color.Transparent
    }
    Column(
        modifier = Modifier
            .clip(pillShape)
            .background(bg)
            .then(if (focused) Modifier.smoothBorder(1.5.dp, tokens.colors.borderFocus, pillShape) else Modifier)
            .clickable(interactionSource = interaction, indication = null, enabled = item.enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text(
            text = item.label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = if (item.selected) tokens.colors.onAccent else tokens.colors.textPrimary,
            maxLines = 1,
        )
        if (!item.note.isNullOrBlank()) {
            Text(
                text = item.note,
                style = MaterialTheme.typography.labelSmall,
                color = if (item.selected) tokens.colors.onAccent.copy(alpha = 0.85f) else tokens.colors.textMuted,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun FixtureTimelineCard(
    item: IptvWallItem.Match,
    now: Long,
    showKickoffInHeader: Boolean,
    focused: Boolean,
    onClick: () -> Unit,
    onMenu: (() -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = NuvioGlass.Shape
    val match = item.match
    val dead = item.programme == null
    val (state, live) = matchState(match)
    val showScore = match.phase != MatchPhase.Before && match.phase != MatchPhase.Postponed
    val info = remember(match.id, match.home.name, match.away.name) { IptvSportTitle.ofMatch(match) }
    val art = rememberSportArt(info)
    val fight = info.people
    val homeName = if (fight) info.sides[0] else match.home.shortName
    val awayName = if (fight) info.sides[1] else match.away.shortName
    val homeSide = art?.sides?.getOrNull(0) ?: IptvSportSide(homeName, null, fight)
    val awaySide = art?.sides?.getOrNull(1) ?: IptvSportSide(awayName, null, fight)
    val competition = (info.competition ?: match.competitionName ?: match.sport.label).uppercase()
    val headerRight = when {
        live -> state
        match.phase == MatchPhase.Finished -> "FT"
        match.phase == MatchPhase.Postponed -> "PPD"
        showKickoffInHeader -> state
        else -> ""
    }
    val headerRightColor = when {
        live -> SportLiveTimerColor
        match.phase == MatchPhase.Before -> SportUpcomingTimerColor
        else -> tokens.colors.textMuted
    }
    val hasScore = showScore && match.homeScore != null && match.awayScore != null
    val centerText = if (hasScore) "${match.homeScore} - ${match.awayScore}" else "VS"

    val best = item.programme?.channel?.primary
    val others = item.channels.drop(1).map { it.programme.channel.primary.name }.filter { it.isNotBlank() }
    val footerText = when {
        best != null -> listOfNotNull(item.level?.label, best.name.ifBlank { "Channel ${best.num}" }).joinToString(" · ") + IptvProgrammeLine.alsoOn(others)
        match.phase == MatchPhase.Finished -> "Full-time"
        match.phase == MatchPhase.Postponed -> "Postponed"
        match.broadcasts.isNotEmpty() -> "Not in your guide · listed on ${match.broadcasts.first()}"
        else -> "Not found in the guide"
    }
    val footerColor = when {
        best != null -> Color.White.copy(alpha = 0.88f)
        match.broadcasts.isNotEmpty() -> Color.White.copy(alpha = 0.65f)
        else -> tokens.colors.textMuted
    }
    val liveProgress = item.programme?.takeIf { it.onNow(now) }?.entry?.progress(now)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(FixtureCardHeight)
            .iptvGlass(shape, raised = focused || (hovered && !dead))
            .clip(shape)
            .then(if (focused) Modifier.smoothBorder(1.5.dp, tokens.colors.borderFocus, shape) else Modifier)
            .clickable(interactionSource = interaction, indication = null, enabled = !dead, onClick = onClick)
            .stageSecondary(onMenu),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Shaded Header (no coloured dot)
            TallSportHeader(label = competition, timerText = headerRight, timerColor = headerRightColor)
            // Middle Stage (clean glass, circular crests)
            Row(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    IptvCrest(homeSide, size = 48.dp, circular = true)
                    Text(
                        text = homeName,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.textPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = if (hasScore) 0.12f else 0.08f))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(50))
                        .padding(horizontal = if (hasScore) 10.dp else 8.dp, vertical = if (hasScore) 4.dp else 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = centerText,
                        style = if (hasScore) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (hasScore) tokens.colors.textPrimary else Color.White.copy(alpha = 0.72f),
                        maxLines = 1,
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    IptvCrest(awaySide, size = 48.dp, circular = true)
                    Text(
                        text = awayName,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.textPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            // Shaded Footer (plain text, no pill)
            Column(modifier = Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.38f))) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.08f)))
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = footerText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (best != null) FontWeight.Medium else FontWeight.Normal,
                        color = footerColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (liveProgress != null) {
                        ProgressLine(liveProgress, height = 3.dp)
                    }
                }
            }
        }
    }
}

/** fork:live-tv-decide - a button: a minutes choice, Reshuffle. */
@Composable
private fun ActionTile(item: IptvWallItem.Action) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier.fillMaxSize().alpha(if (item.enabled) 1f else 0.5f).padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = item.label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = if (item.selected) tokens.colors.accent else tokens.colors.textPrimary,
        )
        if (item.note != null) Text(text = item.note, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted, maxLines = 1)
        if (item.selected) ProgressLine(1f)
    }
}

/** fork:live-tv-decide - a tile of words only. */
@Composable
private fun NoteTile(item: IptvWallItem.Note) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier.fillMaxSize().alpha(0.6f).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = item.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = tokens.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(text = item.text, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

/** A channel's logo in the dark well the channel list uses; an icon when there is none. */
@Composable
private fun LogoWell(logo: String?, modifier: Modifier, icon: ImageVector = Icons.Rounded.LiveTv) {
    val tokens = MaterialTheme.nuvio
    Box(
        modifier = modifier.clip(RoundedCornerShape(8.dp)).background(tokens.colors.background.copy(alpha = 0.6f)),
        contentAlignment = Alignment.Center,
    ) {
        if (logo != null) {
            NuvioAsyncImage(model = logo, contentDescription = null, modifier = Modifier.fillMaxSize().padding(4.dp), contentScale = ContentScale.Fit)
        } else {
            Icon(icon, contentDescription = null, tint = tokens.colors.textMuted, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun StartOverLabel(text: String, strong: Boolean) {
    val tokens = MaterialTheme.nuvio
    val colour = if (strong) tokens.colors.textPrimary else tokens.colors.textSecondary
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(Icons.Rounded.Replay, contentDescription = null, tint = colour, modifier = Modifier.size(14.dp))
        Text(text = text, style = MaterialTheme.typography.bodySmall, color = colour, maxLines = 1)
    }
}

@Composable
private fun CinemaFilmTile(programme: IptvWallProgramme, now: Long, canStartOver: Boolean) {
    val tokens = MaterialTheme.nuvio
    val entry = programme.entry
    val art = rememberFilmArt(entry.title, entry.year)
    val title = art?.title ?: remember(entry.title) { IptvOnNow.filmQuery(entry.title).first.ifBlank { entry.title } }
    val onNow = programme.onNow(now)
    val upcoming = entry.startMs > now
    val statusText = stateText(entry, now)
    val metaLine = listOfNotNull(
        art?.year ?: entry.year?.toString(),
        lengthText(entry.endMs - entry.startMs),
    ).joinToString(" · ")
    val channelName = programme.channel.primary.name.ifBlank { "Channel ${programme.channel.primary.num}" }

    Column(modifier = Modifier.fillMaxWidth()) {
        // 2:3 Poster stage
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .background(tokens.colors.background.copy(alpha = 0.72f)),
            contentAlignment = Alignment.Center,
        ) {
            val logo = IptvLogos.good(programme.channel.primary.logo)
            when {
                art?.poster != null -> NuvioAsyncImage(
                    model = art.poster,
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
                logo != null -> Column(
                    modifier = Modifier.fillMaxSize().padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    NuvioAsyncImage(
                        model = logo,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        contentScale = ContentScale.Fit,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.textPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                else -> Column(
                    modifier = Modifier.fillMaxSize().padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Rounded.Movie, contentDescription = null, tint = tokens.colors.textMuted, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.textPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Floating timing badge (top-left)
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (upcoming) Color(0xFFF59E0B) else Color.Black.copy(alpha = 0.74f))
                    .then(if (!upcoming) Modifier.border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp)) else Modifier)
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (upcoming) Color(0xFF0E1116) else SportLiveTimerColor,
                    maxLines = 1,
                )
            }

            // Floating Start Over icon (top-right)
            if (canStartOver) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.74f))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Replay, contentDescription = "Start over", tint = Color.White, modifier = Modifier.size(13.dp))
                }
            }
        }

        // Shaded footer tray
        Column(modifier = Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.44f))) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.08f)))
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = channelName,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.80f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                ProgressLine(if (onNow) entry.progress(now) else 0f, height = 3.dp)
            }
        }
    }
}

@Composable
private fun FilmTile(programme: IptvWallProgramme, now: Long, canStartOver: Boolean) {
    val tokens = MaterialTheme.nuvio
    val entry = programme.entry
    val art = rememberFilmArt(entry.title, entry.year)
    val title = art?.title ?: remember(entry.title) { IptvOnNow.filmQuery(entry.title).first.ifBlank { entry.title } }
    Row(modifier = Modifier.fillMaxSize().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
            modifier = Modifier
                .width(92.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(12.dp))
                .background(tokens.colors.background.copy(alpha = 0.6f)),
            contentAlignment = Alignment.Center,
        ) {
            when {
                art?.poster != null -> NuvioAsyncImage(
                    model = art.poster,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
                programme.channel.primary.logo != null -> NuvioAsyncImage(
                    model = programme.channel.primary.logo,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().padding(10.dp),
                    contentScale = ContentScale.Fit,
                )
                else -> Icon(Icons.Rounded.Movie, contentDescription = null, tint = tokens.colors.textMuted, modifier = Modifier.size(24.dp))
            }
        }
        Column(modifier = Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(art?.year, lengthText(entry.endMs - entry.startMs)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted,
                maxLines = 1,
            )
            Text(
                text = programme.channel.primary.name,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            Text(text = stateText(entry, now), style = MaterialTheme.typography.bodySmall, color = tokens.colors.textSecondary, maxLines = 1)
            if (programme.onNow(now)) {
                ProgressLine(entry.progress(now))
                if (canStartOver) StartOverLabel("Start over", strong = false)
            } else {
                Text(text = "Ends ${formatTime(entry.endMs)}", style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ChannelTile(item: IptvWallItem.Channel) {
    val tokens = MaterialTheme.nuvio
    val channel = item.channel.primary
    val name = channel.name.ifBlank { "Channel ${channel.num}" }
    val now = System.currentTimeMillis()
    Row(
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LogoWell(channel.logo, Modifier.size(width = 56.dp, height = 36.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = item.entry?.title ?: name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.entry != null) ProgressLine(item.entry.progress(now))
            Text(
                text = listOfNotNull(name.takeIf { item.entry != null }, item.channel.sourcesLabel()).joinToString(" · ").ifEmpty { "No guide information" },
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** One line of the programme page: accent glass for the thing the page is for, plain glass for the rest. */
@Composable
private fun DetailActionRow(icon: ImageVector, label: String, note: String?, accent: Boolean, focused: Boolean, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = NuvioGlass.Shape
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .iptvGlass(shape, raised = focused || hovered, selected = accent && !hovered, selectedTint = tokens.colors.accent.copy(alpha = 0.42f))
            .then(if (accent) Modifier.border(1.dp, tokens.colors.accent.copy(alpha = 0.85f), shape) else Modifier)
            // Clipped after the edge: a clip is not anti-aliased here and stair-steps an edge drawn inside it.
            .clip(shape)
            .then(if (focused) Modifier.smoothBorder(1.5.dp, tokens.colors.borderFocus, shape) else Modifier)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tokens.colors.textPrimary, modifier = Modifier.size(18.dp))
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = tokens.colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (note != null) {
            Text(text = note, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textSecondary, maxLines = 1)
        }
    }
}

/**
 * The page a film or a recorded programme opens: what it is and how far in, then Start from the beginning, Watch
 * live, and the channel's earlier programmes when the provider still has them. [focusedAction]: the keyboard's
 * highlight in [actions], -1 for none.
 */
@Composable
internal fun IptvProgrammeDetail(
    playlist: IptvPlaylist,
    detail: IptvWallDetail,
    actions: List<IptvDetailAction>,
    now: Long,
    focusedAction: Int,
    onAction: (IptvDetailAction) -> Unit,
    onBack: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val entry = detail.entry
    val channel = detail.channel.primary
    val channelName = channel.name.ifBlank { "Channel ${channel.num}" }
    val art = if (detail.film && entry != null) rememberFilmArt(entry.title) else null
    val match = detail.match
    val title = when {
        match != null -> "${match.home.shortName} v ${match.away.shortName}"
        entry == null -> channelName
        detail.film -> IptvOnNow.filmQuery(entry.title).first.ifBlank { entry.title }
        else -> entry.title
    }
    val onNow = entry != null && entry.startMs <= now && entry.endMs > now
    val canStartOver = actions.any { it is IptvDetailAction.StartOver || it is IptvDetailAction.OnDemand }
    // fork:live-tv-on-demand - looked up as the page opens, so the row can say what TMDB found.
    val demandEntry = actions.firstNotNullOfOrNull { (it as? IptvDetailAction.OnDemand)?.entry }
    val demand = produceState<Pair<Boolean, IptvOnDemandTarget?>>(false to demandEntry?.let { IptvOnDemand.peek(it, detail.film) }, demandEntry, detail.film) {
        if (demandEntry != null) value = true to IptvOnDemand.find(demandEntry, detail.film)
    }.value

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IptvHeaderButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", focused = false, onClick = onBack)
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(modifier = Modifier.weight(0.42f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .iptvGlass(NuvioGlass.Shape)
                        .clip(NuvioGlass.Shape),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        art?.backdrop != null -> NuvioAsyncImage(
                            model = art.backdrop,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                        channel.logo != null -> NuvioAsyncImage(
                            model = channel.logo,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize().padding(40.dp),
                            contentScale = ContentScale.Fit,
                        )
                        else -> Icon(Icons.Rounded.LiveTv, contentDescription = null, tint = tokens.colors.textMuted, modifier = Modifier.size(40.dp))
                    }
                }
                art?.overview?.let { overview ->
                    Text(
                        text = overview,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textSecondary,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Column(
                modifier = Modifier.weight(0.58f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = listOfNotNull(channelName, detail.channel.sourcesLabel(), art?.year, entry?.let { lengthText(it.endMs - it.startMs) })
                        .joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (match != null && match.homeScore != null && match.awayScore != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val (state, live) = matchState(match)
                        if (live) LiveDot()
                        Text(
                            text = "${match.homeScore} - ${match.awayScore}  ·  $state",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.colors.textPrimary,
                        )
                    }
                }
                if (entry != null) {
                    Text(
                        text = if (onNow) {
                            "Started ${formatTime(entry.startMs)} · ${stateText(entry, now)} · ends ${formatTime(entry.endMs)}"
                        } else {
                            "${formatTime(entry.startMs)} to ${formatTime(entry.endMs)}"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textPrimary,
                    )
                    if (onNow) ProgressLine(entry.progress(now), height = 4.dp)
                }
                Spacer(Modifier.height(4.dp))
                var earlierTitled = false
                actions.forEachIndexed { index, action ->
                    val focused = index == focusedAction
                    when (action) {
                        is IptvDetailAction.Resume -> DetailActionRow(
                            icon = Icons.Rounded.PlayArrow,
                            label = "Carry on where you left off",
                            note = "${recordingPlace(action.positionMs)} in",
                            accent = true,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        is IptvDetailAction.StartOver -> DetailActionRow(
                            icon = Icons.Rounded.Replay,
                            label = "Start from the beginning",
                            note = formatTime(action.entry.startMs),
                            accent = true,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        is IptvDetailAction.Remind -> DetailActionRow(
                            icon = Icons.Rounded.Notifications,
                            label = "Remind me when it starts",
                            note = "a card ${IptvReminderRules.LEAD_MS / 60_000L} min before ${formatTime(action.entry.startMs)}",
                            accent = true,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        is IptvDetailAction.Switch -> DetailActionRow(
                            icon = Icons.Rounded.PlayArrow,
                            label = "Switch to it at ${formatTime(action.entry.startMs)}",
                            note = "Nuvio puts the channel on by itself",
                            accent = false,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        is IptvDetailAction.CancelReminder -> DetailActionRow(
                            icon = Icons.Rounded.NotificationsOff,
                            label = "Cancel the ${if (action.reminder.autoSwitch) "switch" else "reminder"} for ${formatTime(action.reminder.startMs)}",
                            note = if (action.reminder.autoSwitch) "set to switch by itself" else "set to remind you",
                            accent = true,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        is IptvDetailAction.OnDemand -> DetailActionRow(
                            icon = Icons.Rounded.Replay,
                            label = demand.second?.let(IptvOnDemandRules::playLabel)?.replaceFirstChar { it.uppercase() } ?: "From the start, on demand",
                            note = when {
                                demand.second != null -> "${demand.second?.name} on TMDB · your add-ons pick the source"
                                !demand.first -> "Looking it up on TMDB…"
                                else -> "Not found on TMDB"
                            },
                            accent = demand.second != null,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        IptvDetailAction.WatchLive -> DetailActionRow(
                            icon = Icons.Rounded.PlayArrow,
                            label = if (onNow) "Watch live" else "Go to the channel",
                            note = if (onNow && entry != null) stateText(entry, now) else null,
                            accent = !canStartOver,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        is IptvDetailAction.Follow -> DetailActionRow(
                            icon = Icons.Rounded.Notifications,
                            label = "Follow \"${action.title}\"",
                            note = "Following shows where it is on",
                            accent = false,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        is IptvDetailAction.Unfollow -> DetailActionRow(
                            icon = Icons.Rounded.NotificationsOff,
                            label = "Stop following \"${action.title}\"",
                            note = null,
                            accent = false,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        is IptvDetailAction.OtherChannel -> DetailActionRow(
                            icon = Icons.Rounded.PlayArrow,
                            label = "Watch on ${action.candidate.programme.channel.primary.name.ifBlank { "Channel ${action.candidate.programme.channel.primary.num}" }}",
                            note = listOfNotNull(
                                if (action.candidate.level == IptvSportMatch.Level.Maybe) "the guide names one side" else null,
                                "remembered for this game",
                            ).joinToString(" · "),
                            accent = false,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        IptvDetailAction.NotThisChannel -> DetailActionRow(
                            icon = Icons.Rounded.Close,
                            label = "Not on $channelName",
                            note = "left out for this game",
                            accent = false,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        is IptvDetailAction.AlwaysForTeam -> DetailActionRow(
                            icon = Icons.Rounded.LiveTv,
                            label = "Always use $channelName for ${action.team.shortName}",
                            note = "first for every ${action.team.shortName} game",
                            accent = false,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        is IptvDetailAction.ForgetLink -> DetailActionRow(
                            icon = Icons.Rounded.Close,
                            label = "Stop always using $channelName for ${action.teamName}",
                            note = null,
                            accent = false,
                            focused = focused,
                            onClick = { onAction(action) },
                        )
                        is IptvDetailAction.Earlier -> {
                            if (!earlierTitled) {
                                earlierTitled = true
                                Text(
                                    text = "Earlier on $channelName",
                                    modifier = Modifier.padding(top = 8.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.colors.textPrimary,
                                )
                            }
                            DetailActionRow(
                                icon = Icons.Rounded.PlayArrow,
                                label = action.entry.title,
                                note = formatTime(action.entry.startMs),
                                accent = false,
                                focused = focused,
                                onClick = { onAction(action) },
                            )
                        }
                    }
                }
                if (onNow && !canStartOver) {
                    Text(
                        text = if (playlist.type != IptvPlaylistType.Stalker) {
                            "This provider keeps no catch-up for $channelName, so it can only be joined live."
                        } else {
                            "This portal keeps no catch-up Nuvio can reach, so it can only be joined live."
                        },
                        modifier = Modifier.padding(top = 4.dp).alpha(0.9f),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textMuted,
                    )
                }
            }
        }
    }
}
