package com.nuvio.app.features.iptv

import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.player.PlayerLaunch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.iptv_link_failed
import org.jetbrains.compose.resources.getString
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Meta type of an IPTV playback. It is in `isLiveEventContentType`'s list, so the player keeps no
 * watch progress, writes no Continue Watching row and sends no tracker scrobble for it.
 */
const val IPTV_META_TYPE = "iptv"

private val IptvLog = co.touchlab.kermit.Logger.withTag("IptvPlayback")

/** The toast for a channel whose add-on gave no playable link (on a click in Live TV or a zap in the player). */
internal object IptvLinkFailure {
    suspend fun show(channel: IptvChannel) {
        val name = channel.name.ifBlank { "#${channel.num}" }
        val message = runCatching { getString(Res.string.iptv_link_failed, name) }.getOrElse { "$name: no playable stream" }
        NuvioToastController.show(message = message, durationMillis = 3500L)
    }
}

/**
 * In-memory cooldown for IPTV channel sources that recently failed to resolve or play.
 * Sources in cooldown are deprioritized behind healthy copies (and still tried last when every
 * copy is cooling down) without running background probes against add-ons or providers.
 */
object IptvSourceCooldown {
    const val DEFAULT_COOLDOWN_MS = 30 * 60_000L

    private val failedAt = ConcurrentHashMap<String, Long>()

    fun markFailed(source: IptvChannelSource, nowMs: Long = System.currentTimeMillis()) {
        failedAt[source.sourceKey] = nowMs
    }

    fun markHealthy(source: IptvChannelSource) {
        failedAt.remove(source.sourceKey)
    }

    fun isCoolingDown(
        source: IptvChannelSource,
        nowMs: Long = System.currentTimeMillis(),
        cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    ): Boolean {
        val at = failedAt[source.sourceKey] ?: return false
        if (nowMs - at >= cooldownMs) {
            failedAt.remove(source.sourceKey, at)
            return false
        }
        return true
    }

    /** Healthy sources first (preserving relative order), then sources currently in cooldown. */
    fun order(
        sources: List<IptvChannelSource>,
        nowMs: Long = System.currentTimeMillis(),
        cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    ): List<IptvChannelSource> {
        if (sources.size <= 1) return sources
        val (cooling, healthy) = sources.partition { isCoolingDown(it, nowMs, cooldownMs) }
        return healthy + cooling
    }

    fun clear() {
        failedAt.clear()
    }
}

/**
 * The channel being played and the URLs it can be opened with, in the order to try them (`ts` ⇄
 * `m3u8`, see [iptvStreamCandidates]). The player only knows a URL; this is how it learns that the
 * URL is IPTV (no redirect probe, live mpv options, proxy relay) and what to try when it fails.
 */
object IptvPlaybackSession {
    data class Active(
        val playlist: IptvPlaylist,
        val channel: IptvChannel,
        val candidates: List<IptvStreamCandidate>,
        val index: Int = 0,
        /** The channels channel up/down walks through: the list the user started from. */
        val zapList: List<IptvChannel> = emptyList(),
        /** The channel whose link the portal is being asked for; channel up/down counts from it. */
        val opening: IptvChannel? = null,
        /**
         * fork:live-tv-on-now - a channel's other copies in the playlist, by the first copy's [IptvChannel.uid]
         * ([IptvMergedChannel]). Their URLs follow the channel's own in [candidates], so a copy that will not
         * open, or keeps dropping, hands over to the next without the viewer leaving the channel.
         */
        val alternates: Map<Int, List<IptvChannel>> = emptyMap(),
        /**
         * fork:live-tv-on-now - set while [candidates]' first URL is this programme from the provider's
         * recordings ("start over"); the live URLs follow it. Null once playback is live.
         */
        val catchup: IptvEpgEntry? = null,
        /** The copy whose recording [catchup] plays from (a seek asks it for a new link). */
        val catchupSource: IptvChannel? = null,
        /** Where in [catchup] the recording's link starts, from the programme's start; a seek moves it. */
        val catchupOffsetMs: Long = 0L,
        /** The copy currently supplying [candidates] (may belong to another playlist after cross-playlist failover). */
        val activeSource: IptvChannelSource = IptvChannelSource(playlist, channel),
        /**
         * All known copies of this channel across the current and other loaded playlists, ordered with healthy
         * copies first. Add-on/portal copies are resolved lazily on demand on failover or manual Sources selection.
         */
        val alternateSources: List<IptvChannelSource> = emptyList(),
        /** Source keys already attempted for the current channel in this session. */
        val triedSourceKeys: Set<String> = setOf(activeSource.sourceKey),
        /** Whether [alternateSources] already holds what the other playlists have ([searchOtherPlaylists]). */
        val otherPlaylistsSearched: Boolean = false,
    ) {
        val current: IptvStreamCandidate get() = candidates[index]

        /** The copy [current] plays. */
        val currentSource: IptvChannelSource get() = current.source ?: activeSource
    }

    private val _active = MutableStateFlow<Active?>(null)
    val active: StateFlow<Active?> = _active.asStateFlow()

    private fun candidatesFor(playlist: IptvPlaylist, channel: IptvChannel): List<IptvStreamCandidate> {
        val settings = IptvRepository.settings.value
        val allowed = IptvRepository.contentState(playlist.id).value.content?.account?.allowedFormats.orEmpty()
        return iptvStreamCandidates(playlist, channel, settings.preferredFormat, allowed)
    }

    /** [channel]'s own URLs, then those of its other copies. A portal's links are asked for one at a time, so it gets none. */
    private fun withAlternates(
        playlist: IptvPlaylist,
        channel: IptvChannel,
        own: List<IptvStreamCandidate>,
        alternates: Map<Int, List<IptvChannel>>,
    ): List<IptvStreamCandidate> {
        val others = alternates[channel.uid].orEmpty()
        if (others.isEmpty() || playlist.type == IptvPlaylistType.Stalker || playlist.type == IptvPlaylistType.Addon) return own
        val copies = others.flatMap { other ->
            candidatesFor(playlist, other).map { it.copy(source = IptvChannelSource(playlist, other)) }
        }
        return (own + copies).distinctBy { it.url }
    }

    /** The copies whose URLs are among [candidates]: those are tried there, not a second time from the source queue. */
    private fun copyKeys(candidates: List<IptvStreamCandidate>): Set<String> = candidates.mapNotNullTo(HashSet()) { it.source?.sourceKey }

    /** Whether the playing channel has another copy to hand over to. */
    fun hasAlternates(): Boolean = _active.value?.let { active ->
        active.alternates[active.channel.uid].orEmpty().isNotEmpty() || hasPendingAlternateSources(active)
    } == true

    /** Whether there is an untried copy for lazy failover, or other playlists still to look for one in. */
    fun hasPendingAlternateSources(active: Active? = _active.value): Boolean =
        active != null && (active.alternateSources.any { it.sourceKey !in active.triedSourceKeys } || canSearchOtherPlaylists(active))

    private fun canSearchOtherPlaylists(active: Active): Boolean =
        !active.otherPlaylistsSearched && active.catchup == null && searchesOtherPlaylists()

    private fun searchesOtherPlaylists(): Boolean =
        IptvRepository.settings.value.let { it.tryOtherPlaylists && it.playlists.size > 1 }

    private val searchLock = Mutex()

    /**
     * Settings > Live TV > Try other playlists: adds the playing channel's copies in the other playlists to
     * [Active.alternateSources]. It goes through every channel of them, so it runs off the UI thread and only once
     * the channel has played a few seconds or has failed, never while a channel is being opened.
     */
    suspend fun searchOtherPlaylists(): Unit = searchLock.withLock {
        val current = _active.value ?: return@withLock
        if (!canSearchOtherPlaylists(current)) return@withLock
        val found = otherPlaylistSources(current.playlist, current.channel)
        _active.update { latest ->
            if (latest == null || latest.channel.uid != current.channel.uid || latest.playlist.id != current.playlist.id) {
                latest
            } else {
                val own = latest.alternateSources.ifEmpty { buildSourceQueue(latest.playlist, latest.channel, latest.alternates) }
                latest.copy(
                    alternateSources = if (found.isEmpty()) latest.alternateSources else (own + found).distinctBy { it.sourceKey },
                    otherPlaylistsSearched = true,
                )
            }
        }
    }

    private suspend fun otherPlaylistSources(playlist: IptvPlaylist, channel: IptvChannel): List<IptvChannelSource> =
        withContext(Dispatchers.Default) {
            val region = IptvRepository.contentState(playlist.id).value.content?.let { IptvRegions.categoryRegions(it)[channel.categoryId] }
            IptvSourceCooldown.order(
                IptvChannelMerge.crossPlaylistAlternates(playlist, channel, region, IptvRepository.loadedContentsExcluding(playlist.id)),
            )
        }

    /** What opening a channel came to: the copy that has a link, and the copies to fall back on. */
    internal class Opened(val play: ResolvedSourcePlay, val sources: List<IptvChannelSource>, val otherPlaylistsSearched: Boolean)

    /** Whether [channel] has to go through [open] (a link to ask for, or a copy that just failed) rather than start at once. */
    internal fun needsOpening(playlist: IptvPlaylist, channel: IptvChannel): Boolean =
        needsLink(playlist, channel) ||
            (searchesOtherPlaylists() && IptvSourceCooldown.isCoolingDown(IptvChannelSource(playlist, channel)))

    /** The first copy of [channel] with a link: its own playlist's, then, when those have none or it failed lately, the others'. */
    internal suspend fun open(playlist: IptvPlaylist, channel: IptvChannel, alternates: Map<Int, List<IptvChannel>>): Opened? {
        val own = buildSourceQueue(playlist, channel, alternates)
        val others = searchesOtherPlaylists()
        val failedLately = others && IptvSourceCooldown.isCoolingDown(IptvChannelSource(playlist, channel))
        val first = if (failedLately) IptvSourceCooldown.order(own + otherPlaylistSources(playlist, channel)) else own
        resolveFirstPlayableSource(first)?.let { return Opened(it, first, otherPlaylistsSearched = failedLately) }
        if (!others || failedLately) return null
        val more = otherPlaylistSources(playlist, channel)
        val play = resolveFirstPlayableSource(more) ?: return null
        return Opened(play.copy(triedKeys = play.triedKeys + own.map { it.sourceKey }), own + more, otherPlaylistsSearched = true)
    }

    /** Builds the deduplicated source queue for [channel] across [playlist] and [otherContents], healthy first. */
    fun buildSourceQueue(
        playlist: IptvPlaylist,
        channel: IptvChannel,
        alternates: Map<Int, List<IptvChannel>> = emptyMap(),
        otherContents: List<IptvPlaylistContent> = emptyList(),
        primaryRegion: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): List<IptvChannelSource> {
        val primary = IptvChannelSource(playlist, channel)
        val samePlaylist = alternates[channel.uid].orEmpty().map { IptvChannelSource(playlist, it) }
        val crossPlaylist = if (otherContents.isEmpty()) {
            emptyList()
        } else {
            IptvChannelMerge.crossPlaylistAlternates(playlist, channel, primaryRegion, otherContents)
        }
        val all = (listOf(primary) + samePlaylist + crossPlaylist).distinctBy { it.sourceKey }
        return IptvSourceCooldown.order(all, nowMs)
    }

    internal data class ResolvedSourcePlay(
        val source: IptvChannelSource,
        val candidates: List<IptvStreamCandidate>,
        val triedKeys: Set<String>,
    )

    /**
     * Resolves [sources] in order on demand until one yields at least one playable candidate.
     * Sources returning no playable links are placed in [IptvSourceCooldown].
     */
    internal suspend fun resolveFirstPlayableSource(
        sources: List<IptvChannelSource>,
        nowMs: Long = System.currentTimeMillis(),
        linkResolver: suspend (IptvPlaylist, IptvChannel, Boolean) -> List<IptvStreamCandidate> = ::linkCandidates,
    ): ResolvedSourcePlay? {
        val tried = LinkedHashSet<String>()
        for (source in sources) {
            tried += source.sourceKey
            val resolved = if (needsLink(source.playlist, source.channel)) {
                linkResolver(source.playlist, source.channel, false)
            } else {
                candidatesFor(source.playlist, source.channel)
            }
            if (resolved.isNotEmpty()) {
                return ResolvedSourcePlay(source, resolved, tried)
            }
            IptvSourceCooldown.markFailed(source, nowMs)
        }
        return null
    }

    /** Whether [session]'s channel is still the active one; uids repeat between playlists, so both are compared. */
    fun isPlaying(session: Active?): Boolean =
        _active.value.let { it?.channel?.uid == session?.channel?.uid && it?.playlist?.id == session?.playlist?.id }

    /** Clears cooldown for the active source once playback is confirmed healthy. */
    fun markActiveSourceHealthy() {
        _active.value?.currentSource?.let(IptvSourceCooldown::markHealthy)
    }

    /**
     * Marks the active source in [IptvSourceCooldown] and resolves the next untried copy in [Active.alternateSources]
     * on demand. Returns its first candidate, or null when no untried copy produces a playable stream.
     */
    suspend fun nextAlternateSource(
        failedUrl: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        linkResolver: suspend (IptvPlaylist, IptvChannel, Boolean) -> List<IptvStreamCandidate> = ::linkCandidates,
    ): IptvStreamCandidate? {
        val current = _active.value ?: return null
        if (failedUrl != null && current.candidates.none { it.url == failedUrl }) return null
        // Every URL of the session has been tried by now, the copies' that followed the channel's own included.
        val failed = listOf(current.activeSource) + current.candidates.mapNotNull { it.source }
        failed.forEach { IptvSourceCooldown.markFailed(it, nowMs) }
        val tried = current.triedSourceKeys.toMutableSet().apply { failed.forEach { add(it.sourceKey) } }
        while (true) {
            val playing = _active.value?.takeIf { it.channel.uid == current.channel.uid && it.playlist.id == current.playlist.id } ?: return null
            val source = playing.alternateSources.firstOrNull { it.sourceKey !in tried }
            if (source == null) {
                if (!canSearchOtherPlaylists(playing)) break
                searchOtherPlaylists()
                continue
            }
            tried += source.sourceKey
            val resolved = if (needsLink(source.playlist, source.channel)) {
                linkResolver(source.playlist, source.channel, false)
            } else {
                candidatesFor(source.playlist, source.channel)
            }
            if (resolved.isEmpty()) {
                IptvSourceCooldown.markFailed(source, nowMs)
                continue
            }
            val latest = _active.value
            if (latest == null || !isPlaying(current)) return null
            _active.value = latest.copy(
                candidates = resolved,
                index = 0,
                activeSource = source,
                triedSourceKeys = tried,
                catchup = null,
            )
            IptvLog.i { "failover for '${current.channel.name}': switched to '${source.channel.name}' (${source.playlist.name})" }
            return resolved.first()
        }
        _active.update { latest ->
            if (latest != null && latest.channel.uid == current.channel.uid && latest.playlist.id == current.playlist.id) {
                latest.copy(triedSourceKeys = tried)
            } else {
                latest
            }
        }
        return null
    }

    /**
     * Manually switches to [source] from the player's Sources panel, resolving its links on demand when needed.
     * Returns the first candidate of [source], or null when [source] yields no playable stream.
     */
    suspend fun selectAlternateSource(
        source: IptvChannelSource,
        nowMs: Long = System.currentTimeMillis(),
        linkResolver: suspend (IptvPlaylist, IptvChannel, Boolean) -> List<IptvStreamCandidate> = ::linkCandidates,
    ): IptvStreamCandidate? {
        val current = _active.value ?: return null
        val resolved = if (needsLink(source.playlist, source.channel)) {
            linkResolver(source.playlist, source.channel, false)
        } else {
            candidatesFor(source.playlist, source.channel)
        }
        if (resolved.isEmpty()) {
            IptvSourceCooldown.markFailed(source, nowMs)
            return null
        }
        val latest = _active.value
        if (latest == null || latest.channel.uid != current.channel.uid || latest.playlist.id != current.playlist.id) {
            return null
        }
        _active.value = latest.copy(
            candidates = resolved,
            index = 0,
            activeSource = source,
            triedSourceKeys = latest.triedSourceKeys + source.sourceKey,
            catchup = null,
        )
        return resolved.first()
    }

    /**
     * Starts [entry] on [channel] from its beginning, out of the provider's recordings; null when the provider
     * keeps none for it. The live URLs follow the recording's, so a recording that will not open plays the
     * channel live instead, and [finishCatchup] joins the live channel when the recording runs out.
     */
    fun launchCatchup(
        playlist: IptvPlaylist,
        channel: IptvMergedChannel,
        entry: IptvEpgEntry,
        zapList: List<IptvChannel> = emptyList(),
        alternates: Map<Int, List<IptvChannel>> = emptyMap(),
        /**
         * Carry on from where this programme was left ([IptvRepository.catchupPosition]); false plays it from the start.
         * Only the programme page's Start from the beginning asks for false: everywhere else a programme left part way
         * through carries on.
         */
        resume: Boolean = true,
    ): PlayerLaunch? {
        val source = IptvCatchup.source(playlist, channel) ?: return null
        // A few seconds back, so the resumed picture picks up a moment before where it was left.
        val from = if (resume) IptvRepository.catchupPosition(playlist.id, channel.primary.key, entry)?.let { (it - 5_000L).coerceAtLeast(0L) } else null
        val link = IptvCatchup.link(playlist, source, entry, serverZone(playlist), fromMs = entry.startMs + (from ?: 0L)) ?: return null
        IptvLog.i {
            "catch-up '${entry.title}' on ${channel.primary.key}: " +
                (if (from != null) "carrying on at ${from / 1000}s (link from ${(link.startMs - entry.startMs) / 1000}s)" else if (resume) "from the start (no place kept)" else "from the start (asked)")
        }
        val live = withAlternates(playlist, channel.primary, candidatesFor(playlist, channel.primary), alternates)
        val launch = launchFor(playlist, channel.primary, zapList, listOf(IptvStreamCandidate(link.url, link.format)) + live, alternates) ?: return null
        _active.update { it?.copy(catchup = entry, catchupSource = source, catchupOffsetMs = link.startMs - entry.startMs) }
        return launch.copy(title = entry.title, streamTitle = channel.primary.name.ifBlank { launch.streamTitle })
    }

    private fun serverZone(playlist: IptvPlaylist): String? =
        IptvRepository.contentState(playlist.id).value.content?.account?.timezone

    /**
     * A seek inside the recording to [programmeMs] from the programme's start: the recording's link is replaced by one
     * that starts there (the live URLs still follow it), and the URL to open is returned; null when nothing is being
     * caught up. The new link can start a little before [programmeMs] (Xtream names minutes): [Active.catchupOffsetMs].
     */
    fun seekCatchup(programmeMs: Long, nowMs: Long = System.currentTimeMillis()): String? {
        val current = _active.value ?: return null
        val entry = current.catchup ?: return null
        val source = current.catchupSource ?: return null
        val link = IptvCatchup.link(current.playlist, source, entry, serverZone(current.playlist), entry.startMs + programmeMs, nowMs)
            ?: return null
        val candidates = current.candidates.toMutableList()
        candidates[current.index] = IptvStreamCandidate(link.url, link.format)
        _active.value = current.copy(candidates = candidates, catchupOffsetMs = link.startMs - entry.startMs)
        return link.url
    }

    /** The recording ran out: the URL that joins the channel live, or null when nothing was being caught up. */
    fun finishCatchup(): String? {
        val current = _active.value ?: return null
        if (current.catchup == null) return null
        val next = (current.index + 1).takeIf { it < current.candidates.size } ?: return null
        _active.value = current.copy(index = next, catchup = null)
        return current.candidates[next].url
    }

    /** Whether opening [channel] means asking its portal or add-on for a link first. */
    fun needsLink(playlist: IptvPlaylist, channel: IptvChannel): Boolean =
        (playlist.type == IptvPlaylistType.Stalker && StalkerUrls.needsLink(channel.url)) ||
            playlist.type == IptvPlaylistType.Addon

    /**
     * Asks the playing playlist's portal or add-on for [channel]'s link now. [fresh] skips an add-on's
     * short-lived link cache (a reconnect after the cached link failed).
     */
    suspend fun linkCandidates(channel: IptvChannel, fresh: Boolean = false): List<IptvStreamCandidate> {
        val current = _active.value ?: return emptyList()
        return linkCandidates(current.playlist, channel, fresh)
    }

    suspend fun linkCandidates(playlist: IptvPlaylist, channel: IptvChannel, fresh: Boolean = false): List<IptvStreamCandidate> =
        when (playlist.type) {
            IptvPlaylistType.Addon -> IptvAddonClient.streamCandidates(playlist, channel, fresh)
            else -> StalkerClient.streamCandidates(playlist, channel)
        }

    fun needsLink(channel: IptvChannel): Boolean = _active.value?.let { needsLink(it.playlist, channel) } == true

    fun setOpening(channel: IptvChannel?) {
        _active.update { it?.copy(opening = channel) }
    }

    /** A new link for the playing channel when it needs one, for a reconnect; null to reuse the URL. */
    suspend fun renewLink(): String? {
        val current = _active.value ?: return null
        val source = current.activeSource
        if (!needsLink(source.playlist, source.channel)) return null
        // fresh: an add-on's cached link is the one that just stopped working.
        val candidates = linkCandidates(source.playlist, source.channel, fresh = true).takeIf { it.isNotEmpty() } ?: return null
        if (_active.value?.let { it.channel.uid == current.channel.uid && it.activeSource == source } != true) return null
        _active.update { it?.copy(candidates = candidates, index = 0) }
        return candidates.first().url
    }

    /**
     * Starts a session for [channel] and builds its player launch; null when it has no playable URL.
     * [zapList] is what channel up/down steps through (the tab's current list); empty means the
     * whole playlist.
     */
    fun launchFor(
        playlist: IptvPlaylist,
        channel: IptvChannel,
        zapList: List<IptvChannel> = emptyList(),
        candidates: List<IptvStreamCandidate> = candidatesFor(playlist, channel),
        alternates: Map<Int, List<IptvChannel>> = emptyMap(),
        activeSource: IptvChannelSource = IptvChannelSource(playlist, channel),
        alternateSources: List<IptvChannelSource> = emptyList(),
        triedSourceKeys: Set<String> = setOf(activeSource.sourceKey),
        otherPlaylistsSearched: Boolean = false,
    ): PlayerLaunch? {
        @Suppress("NAME_SHADOWING")
        val candidates = if (activeSource.playlist.id == playlist.id && activeSource.channel.uid == channel.uid) {
            withAlternates(playlist, channel, candidates, alternates)
        } else {
            candidates
        }
        if (candidates.isEmpty()) return null
        val effectiveAlternates = alternateSources.ifEmpty {
            val same = alternates[channel.uid].orEmpty()
            if (same.isNotEmpty() && (playlist.type == IptvPlaylistType.Addon || playlist.type == IptvPlaylistType.Stalker)) {
                (listOf(activeSource) + same.map { IptvChannelSource(playlist, it) }).distinctBy { it.sourceKey }
            } else {
                emptyList()
            }
        }
        _active.value = Active(
            playlist = playlist,
            channel = channel,
            candidates = candidates,
            zapList = zapList,
            alternates = alternates,
            activeSource = activeSource,
            alternateSources = effectiveAlternates,
            triedSourceKeys = triedSourceKeys + copyKeys(candidates),
            otherPlaylistsSearched = otherPlaylistsSearched,
        )
        IptvRepository.recordRecent(playlist.id, channel.key)
        val title = channel.name.ifBlank { "#${channel.num}" }
        val id = "iptv:${playlist.id}:${channel.key}"
        return PlayerLaunch(
            title = title,
            sourceUrl = candidates.first().url,
            sourceHeaders = mergeIptvHeaders(activeSource.channel.requestHeaders(), candidates.first().headers),
            logo = channel.logo,
            poster = channel.logo,
            streamTitle = activeSource.playlist.name.ifBlank { title },
            providerName = activeSource.playlist.name.ifBlank { "IPTV" },
            contentType = IPTV_META_TYPE,
            videoId = id,
            parentMetaId = id,
            parentMetaType = IPTV_META_TYPE,
            disableProgressTracking = true,
        )
    }

    /** Whether [url] is one of the current channel's URLs. */
    fun isIptvUrl(url: String?): Boolean =
        url != null && _active.value?.candidates?.any { it.url == url } == true

    /**
     * The channel (primary or alternate copy) associated with [url] in the active IPTV session, or
     * null when [url] is not part of the active session.
     */
    fun channelForUrl(url: String?): IptvChannel? {
        if (url == null) return null
        val current = _active.value ?: return null
        val candidate = current.candidates.firstOrNull { it.url == url } ?: return null
        // The copy's own channel, which may be another playlist's: its ClearKey and headers go with its URL.
        return candidate.source?.channel ?: current.activeSource.channel
    }

    /**
     * The HTTP headers for opening [url] on the playing channel: the channel's own, then the link's (an add-on
     * stream's proxy headers win over the channel's default user agent). Null when nothing is playing.
     */
    fun headersFor(url: String): Map<String, String>? {
        val current = _active.value ?: return null
        val candidate = current.candidates.firstOrNull { it.url == url }
        val channel = candidate?.source?.channel ?: current.activeSource.channel
        return mergeIptvHeaders(channel.requestHeaders(), candidate?.headers.orEmpty())
    }

    /**
     * After [failedUrl] failed: the next URL to try for the same channel, or null when every format
     * has been tried.
     */
    fun nextCandidateAfter(failedUrl: String): IptvStreamCandidate? {
        val current = _active.value ?: return null
        val failedIndex = current.candidates.indexOfFirst { it.url == failedUrl }.takeIf { it >= 0 } ?: return null
        val next = failedIndex + 1
        // Past the streams failover tries on its own, the rest are only for the Sources panel.
        if (next >= current.candidates.size || !current.candidates[next].autoTry) return null
        // Past a recording that would not open, what plays is the live channel.
        _active.value = current.copy(index = next, catchup = null)
        return current.candidates[next]
    }

    /**
     * fork:live-tv-stream-picker - an add-on channel's streams to choose between in the player's Sources panel: the
     * add-on's links when it gave more than one, and nothing while a recording plays or for any other kind of playlist.
     */
    fun streamChoices(active: Active? = _active.value): List<IptvStreamCandidate> =
        active?.takeIf { it.activeSource.playlist.type == IptvPlaylistType.Addon && it.catchup == null && it.candidates.size > 1 }?.candidates.orEmpty()

    /** Other merged copies of the playing channel (same playlist or cross-playlist) for the player's Sources panel. */
    fun otherAlternateSources(active: Active? = _active.value): List<IptvChannelSource> =
        active?.takeIf { it.catchup == null }?.alternateSources?.filter { it.sourceKey != active.currentSource.sourceKey }.orEmpty()

    /** Whether the player's Sources panel has multiple streams or alternate channel copies to choose from. */
    fun hasSourceChoices(active: Active? = _active.value): Boolean =
        streamChoices(active).isNotEmpty() || otherAlternateSources(active).isNotEmpty()

    /** Makes the [index]th of [streamChoices] the playing link; returns it, or null when there is none. */
    fun selectCandidate(index: Int): IptvStreamCandidate? {
        val current = _active.value ?: return null
        val choice = streamChoices(current).getOrNull(index) ?: return null
        _active.value = current.copy(index = index)
        return choice
    }

    /** The channel [delta] steps from the playing one in the zap list, wrapping round; null if none. */
    fun neighbour(delta: Int): IptvChannel? {
        val current = _active.value ?: return null
        val list = zapListOf(current)
        if (list.size < 2) return null
        val from = current.opening ?: current.channel
        val at = list.indexOfFirst { it.uid == from.uid }.takeIf { it >= 0 } ?: return list.first()
        return list[Math.floorMod(at + delta, list.size)]
    }

    /** The channel numbered [number] in the playing playlist (not just the zap list), if any. */
    fun byNumber(number: Int): IptvChannel? {
        val current = _active.value ?: return null
        val all = IptvRepository.contentState(current.playlist.id).value.content?.channels ?: current.zapList
        // fork:live-tv-lineup - with Your 40 on, a typed number is the lineup's place.
        val settings = IptvRepository.settings.value
        val keys = settings.lineup[current.playlist.id]
        if (settings.lineupOn && !keys.isNullOrEmpty()) {
            val key = keys.getOrNull(number - 1) ?: return null
            return all.firstOrNull { it.key == key }
        }
        return all.firstOrNull { it.num == number }
    }

    /** Channel up/down now walks [list] (a category picked in the player's channel switcher). */
    fun setZapList(list: List<IptvChannel>) {
        _active.value = _active.value?.copy(zapList = list)
    }

    /** Makes [channel] the playing one; returns the URL to open, or null when it has none. */
    fun switchTo(
        channel: IptvChannel,
        link: List<IptvStreamCandidate>? = null,
        activeSource: IptvChannelSource? = null,
        alternateSources: List<IptvChannelSource> = emptyList(),
        triedSourceKeys: Set<String>? = null,
        otherPlaylistsSearched: Boolean = false,
    ): String? {
        val current = _active.value ?: return null
        val source = activeSource ?: IptvChannelSource(current.playlist, channel)
        val candidates = if (source.playlist.id == current.playlist.id && source.channel.uid == channel.uid) {
            withAlternates(current.playlist, channel, link ?: candidatesFor(current.playlist, channel), current.alternates)
        } else {
            link ?: candidatesFor(source.playlist, source.channel)
        }
        if (candidates.isEmpty()) return null
        val effectiveAlternates = alternateSources.ifEmpty {
            val same = current.alternates[channel.uid].orEmpty()
            if (same.isNotEmpty() && (current.playlist.type == IptvPlaylistType.Addon || current.playlist.type == IptvPlaylistType.Stalker)) {
                (listOf(source) + same.map { IptvChannelSource(current.playlist, it) }).distinctBy { it.sourceKey }
            } else {
                emptyList()
            }
        }
        _active.value = current.copy(
            channel = channel,
            candidates = candidates,
            index = 0,
            opening = null,
            catchup = null,
            activeSource = source,
            alternateSources = effectiveAlternates,
            triedSourceKeys = (triedSourceKeys ?: setOf(source.sourceKey)) + copyKeys(candidates),
            otherPlaylistsSearched = otherPlaylistsSearched,
        )
        IptvRepository.recordRecent(current.playlist.id, channel.key)
        return candidates.first().url
    }

    private fun zapListOf(active: Active): List<IptvChannel> =
        active.zapList.ifEmpty { IptvRepository.contentState(active.playlist.id).value.content?.channels.orEmpty() }

    fun clear() {
        _active.value = null
        IptvRepository.scheduleIdleEvictionIfOffTab()
    }
}

/**
 * Playback requests from screens that cannot reach the navigation controller (the Live TV settings
 * page now, the Live TV tab later). App collects these and opens the player.
 */
object IptvPlaybackRequests {
    private val _requests = MutableSharedFlow<PlayerLaunch>(extraBufferCapacity = 1)
    val requests: SharedFlow<PlayerLaunch> = _requests.asSharedFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var linkJob: Job? = null

    /**
     * fork:live-tv-departure - set while a live channel plays: takes a launch into the running player. The app opens
     * no second player over the first, so without it a reminder that switches at the start did nothing while another
     * channel was on.
     */
    @Volatile
    var inPlayer: ((PlayerLaunch) -> Unit)? = null

    /** False when the channel has no playable URL. [zapList]: see [IptvPlaybackSession.launchFor]. */
    fun play(
        playlist: IptvPlaylist,
        channel: IptvChannel,
        zapList: List<IptvChannel> = emptyList(),
        /** fork:live-tv-on-now - see [IptvPlaybackSession.Active.alternates]. */
        alternates: Map<Int, List<IptvChannel>> = emptyMap(),
    ): Boolean {
        linkJob?.cancel()
        if (IptvPlaybackSession.needsOpening(playlist, channel)) {
            linkJob = scope.launch {
                val launch = IptvPlaybackSession.open(playlist, channel, alternates)?.let {
                    IptvPlaybackSession.launchFor(
                        playlist = playlist,
                        channel = channel,
                        zapList = zapList,
                        candidates = it.play.candidates,
                        alternates = alternates,
                        activeSource = it.play.source,
                        alternateSources = it.sources,
                        triedSourceKeys = it.play.triedKeys,
                        otherPlaylistsSearched = it.otherPlaylistsSearched,
                    )
                }
                if (launch != null) {
                    _requests.tryEmit(launch)
                } else {
                    // An add-on that answered with no playable link (or not at all): say so, rather than
                    // leave the click doing nothing.
                    IptvLog.w { "no playable link for '${channel.name}' (${playlist.type})" }
                    IptvLinkFailure.show(channel)
                }
            }
            return true
        }
        val launch = IptvPlaybackSession.launchFor(playlist, channel, zapList, alternates = alternates) ?: return false
        return _requests.tryEmit(launch)
    }

    /** fork:live-tv-on-now - [entry] from its beginning (see [IptvPlaybackSession.launchCatchup]); false when it cannot be. */
    fun playCatchup(
        playlist: IptvPlaylist,
        channel: IptvMergedChannel,
        entry: IptvEpgEntry,
        zapList: List<IptvChannel> = emptyList(),
        alternates: Map<Int, List<IptvChannel>> = emptyMap(),
        /** See [IptvPlaybackSession.launchCatchup]. */
        resume: Boolean = true,
    ): Boolean {
        linkJob?.cancel()
        val launch = IptvPlaybackSession.launchCatchup(playlist, channel, entry, zapList, alternates, resume) ?: return false
        return _requests.tryEmit(launch)
    }
}
