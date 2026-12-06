package com.nuvio.app.features.librarypvr

import co.touchlab.kermit.Logger
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.locallibrary.LocalFolder
import com.nuvio.app.features.metadata.isAnimeNativeId
import com.nuvio.app.features.locallibrary.LocalLibraryRepository
import com.nuvio.app.features.locallibrary.LocalMatchOverride
import com.nuvio.app.features.locallibrary.LocalMatchState
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamSearchService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Downloads a season pack through the addon that supplied the clicked row.
 *
 * AIOStreams deliberately returns a directly playable URL for only the requested episode. Its
 * structured `streamData` does, however, retain a stable release identity: an infohash for debrid
 * rows and an NZB/release key for Usenet rows. We use that identity to request the same addon once
 * for every other episode and select the matching file from the same release. Each resulting URL
 * then enters the ordinary single-file downloader, exactly like the working Download action.
 */
internal object SeasonPackGrabService {

    private val log = Logger.withTag("SeasonPackGrabService")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private const val SLOT_POLL_MS = 2_000L
    /** One addon request every three seconds: sequential and comfortably below typical host limits. */
    private const val EPISODE_SEARCH_DELAY_MS = 3_000L

    data class Target(
        val contentId: String,
        val contentType: String,
        val title: String,
        val year: Int? = null,
        val poster: String? = null,
        val background: String? = null,
        /**
         * The episode the action was launched from. Scopes folder reuse to its season, so an anime
         * whose seasons live in separate folders does not file this season into an earlier one's.
         */
        val videoId: String? = null,
    )

    /**
     * Season searches in flight, by [searchKey]. A search runs for half a minute or more with
     * nothing on screen but its progress toast, so a second click on the same season used to start
     * a second search beside it: both queried the addon for every episode and each ended in its own
     * toast, which made it impossible to tell what had been queued by what.
     */
    private val running = MutableStateFlow<Set<String>>(emptySet())

    fun searchKey(contentId: String, season: Int?): String = "$contentId:${season ?: "-"}"

    /** Claims [key]; false when a search of that season is already running. */
    fun tryBeginSearch(key: String): Boolean {
        while (true) {
            val current = running.value
            if (key in current) return false
            if (running.compareAndSet(current, current + key)) return true
        }
    }

    fun endSearch(key: String) {
        running.update { it - key }
    }

    /**
     * Finds the same release for every episode in [season]. Only the clicked addon is queried; the
     * current episode reuses [stream], and remaining requests are paced rather than fanned out.
     *
     * @param onProgress called before each episode is checked, with its place in the season.
     */
    suspend fun inspect(
        stream: StreamItem,
        folder: LocalFolder,
        season: Int?,
        currentEpisode: Int?,
        target: Target,
        onProgress: suspend (checked: Int, total: Int) -> Unit = { _, _ -> },
    ): SeasonPackInspectResult {
        fun refuse(reason: String): SeasonPackInspectResult {
            log.w { "season search refused: $reason; ${stream.packIdentityDiagnostics()}" }
            return SeasonPackInspectResult.InvalidLink
        }
        val requestedSeason = season ?: return refuse("no season number")
        val identity = stream.seasonReleaseIdentity()
            ?: return refuse("no release identity (no torrent hash, release key or NZB)")
        if (stream.playableDirectUrl == null) return refuse("no direct link on the row")
        log.i { "season search S$requestedSeason by ${identity.keys.map { it.substringBefore(':') }} via ${stream.addonName}" }

        val meta = MetaDetailsRepository.fetch(target.contentType, target.contentId)
            ?: return SeasonPackInspectResult.Failed(null)
        val episodes = meta.videos
            .filter { it.season == requestedSeason && it.episode != null }
            .distinctBy { it.season to it.episode }
            .sortedBy { it.episode }
        if (episodes.isEmpty()) return SeasonPackInspectResult.NoVideoFiles

        val rows = mutableListOf<SeasonPackEpisode>()
        val alreadyPresent = mutableListOf<Int>()
        val notFound = mutableListOf<Int>()
        var otherEpisodesFound = 0
        var queried = false
        for ((index, video) in episodes.withIndex()) {
            val episode = video.episode ?: continue
            if (episodeAlreadyPresent(target.contentId, folder, requestedSeason, episode)) {
                alreadyPresent += episode
                continue
            }
            onProgress(index + 1, episodes.size)

            val matchingStream = if (episode == currentEpisode) {
                stream
            } else {
                if (queried) delay(EPISODE_SEARCH_DELAY_MS)
                queried = true
                val candidates = StreamSearchService.search(
                    type = target.contentType,
                    videoId = video.id,
                    parentMetaId = target.contentId,
                    season = requestedSeason,
                    episode = episode,
                    addonId = stream.addonId,
                )
                candidates.firstOrNull { candidate ->
                    candidate.playableDirectUrl != null && candidate.matchesSeasonRelease(identity)
                }
            }

            if (matchingStream != null) {
                rows += SeasonPackEpisode(video = video, stream = matchingStream)
                if (episode != currentEpisode) otherEpisodesFound++
            } else {
                notFound += episode
                log.w { "same release not found for S${requestedSeason}E$episode via ${stream.addonName}" }
            }
        }

        val summary = SeasonSearchSummary(
            totalEpisodes = episodes.size,
            alreadyPresent = alreadyPresent,
            notFound = notFound,
            // Every other episode was looked for and none came from this release: the row is one
            // episode's torrent, not a pack, whatever its name suggested.
            singleEpisodeRelease = queried && otherEpisodesFound == 0,
        )
        log.i {
            "season search S$requestedSeason done via ${stream.addonName}: found ${rows.size} of ${episodes.size}" +
                " (already present ${episodeList(alreadyPresent).ifEmpty { "none" }}," +
                " not found ${episodeList(notFound).ifEmpty { "none" }}" +
                (if (summary.singleEpisodeRelease) ", single-episode release" else "") + ")"
        }
        return SeasonPackInspectResult.Success(SeasonPackSession(rows, summary))
    }

    /**
     * The season's episodes from one Usenet pack. Its NZB already holds every episode, so nothing
     * is searched: each episode is queued with the same release, and the Usenet engine picks that
     * episode's file from it when the download starts (by its SxxEyy name; an episode the pack
     * does not have fails on its own row rather than taking another file).
     */
    suspend fun usenetPack(
        stream: StreamItem,
        folder: LocalFolder,
        season: Int?,
        currentEpisode: Int?,
        target: Target,
    ): SeasonPackInspectResult {
        val requestedSeason = season ?: return SeasonPackInspectResult.InvalidLink
        if (!stream.needsUsenetPreparation) return SeasonPackInspectResult.InvalidLink
        val meta = MetaDetailsRepository.fetch(target.contentType, target.contentId)
            ?: return SeasonPackInspectResult.Failed(null)
        val episodes = meta.videos
            .filter { it.season == requestedSeason && it.episode != null }
            .distinctBy { it.season to it.episode }
            .sortedBy { it.episode }
        if (episodes.isEmpty()) return SeasonPackInspectResult.NoVideoFiles
        val (present, missing) = episodes.partition {
            episodeAlreadyPresent(target.contentId, folder, requestedSeason, it.episode!!)
        }
        val rows = missing.map { video ->
            SeasonPackEpisode(video = video, stream = stream.forPackEpisode(currentEpisode, video.episode!!))
        }
        val summary = SeasonSearchSummary(
            totalEpisodes = episodes.size,
            alreadyPresent = present.mapNotNull { it.episode },
        )
        return SeasonPackInspectResult.Success(SeasonPackSession(rows, summary))
    }

    /** "E1–E4, E7": the episodes of [episodes], with runs collapsed. */
    fun episodeList(episodes: List<Int>): String {
        if (episodes.isEmpty()) return ""
        val sorted = episodes.distinct().sorted()
        val parts = mutableListOf<String>()
        var start = sorted.first()
        var previous = start
        fun close() {
            parts += when (previous - start) {
                0 -> "E$start"
                1 -> "E$start, E$previous"
                else -> "E$start–E$previous"
            }
        }
        for (episode in sorted.drop(1)) {
            if (episode == previous + 1) {
                previous = episode
            } else {
                close()
                start = episode
                previous = episode
            }
        }
        close()
        return parts.joinToString(", ")
    }

    /**
     * The pack row for another of its episodes. A row searched by other numbering than the
     * episode's own (an anime entry) carries that numbering for the clicked episode; the others
     * sit the same distance from it.
     */
    internal fun StreamItem.forPackEpisode(currentEpisode: Int?, episode: Int): StreamItem {
        val searchedSeason = usenetSeason
        val searchedEpisode = usenetEpisode
        return if (searchedSeason != null && searchedEpisode != null && currentEpisode != null) {
            copy(usenetSeason = searchedSeason, usenetEpisode = searchedEpisode + (episode - currentEpisode))
        } else {
            copy(usenetSeason = null, usenetEpisode = null)
        }
    }

    /** Persists every matched episode immediately, then drains that visible queue in the background. */
    fun enqueue(session: SeasonPackSession, target: Target, folder: LocalFolder): Int {
        if (session.rows.isEmpty()) return 0
        prepareLibraryMatch(folder, target)

        val queuedIds = session.rows.mapNotNull { row ->
            runCatching { enqueuePaused(row, target, folder) }
                .onFailure { error -> log.w(error) { "season grab failed for ${row.video.id}" } }
                .getOrNull()
        }
        if (queuedIds.isEmpty()) return 0

        scope.launch {
            for (downloadId in queuedIds) {
                awaitDownloadSlot()
                val item = DownloadsRepository.uiState.value.items.firstOrNull { it.id == downloadId }
                if (item?.status == DownloadStatus.Paused) {
                    DownloadsRepository.resumeDownload(downloadId)
                }
            }
        }
        return queuedIds.size
    }

    /**
     * Gives the scanner the identity of files placed by a manual stream/season action. Completion
     * triggers the rescan in [DownloadsRepository], so the title appears in Local Library without
     * waiting for a scheduled PVR sweep.
     */
    fun prepareLibraryMatch(folder: LocalFolder, target: Target) {
        val id = target.contentId.trim()
        LocalLibraryRepository.preseedMatchOverride(
            LocalMatchOverride(
                key = LibraryFileNaming.expectedItemKey(
                    folder = folder,
                    title = target.title,
                    year = target.year,
                    existingFolderNames = LibraryDestinationFolders.existingFolderNames(
                        folder = folder,
                        contentId = target.contentId,
                        videoId = target.videoId,
                    ),
                ),
                imdbId = id.takeIf { it.startsWith("tt", ignoreCase = true) },
                tmdbId = id.removePrefixIgnoreCase("tmdb:")?.toIntOrNull(),
                kitsuId = id.removePrefixIgnoreCase("kitsu:")?.substringBefore(':')?.toIntOrNull(),
                malId = id.removePrefixIgnoreCase("mal:")?.substringBefore(':')?.toIntOrNull(),
                title = target.title,
                poster = target.poster,
                background = target.background,
                matchState = LocalMatchState.MANUAL,
            ),
        )
    }

    private suspend fun awaitDownloadSlot() {
        while (true) {
            val limit = LibraryPvrRepository.currentSettings().maxConcurrentDownloads.coerceIn(1, 4)
            val active = DownloadsRepository.uiState.value.items.count {
                it.status == DownloadStatus.Downloading
            }
            if (active < limit) return
            delay(SLOT_POLL_MS)
        }
    }

    private fun enqueuePaused(row: SeasonPackEpisode, target: Target, folder: LocalFolder): String? {
        val season = row.video.season ?: return null
        val episode = row.video.episode ?: return null
        val stream = row.stream
        val extension = stream.behaviorHints.filename?.videoExtension()
            ?: stream.playableDirectUrl
                ?.substringBefore('?')
                ?.substringBefore('#')
                ?.substringAfterLast('/')
                ?.videoExtension()
            ?: "mkv"
        // Same rule as the pack picker: numbering follows the opened structure, not the folder tag.
        // An anime-native id has no season to file under; a franchise meta keeps its real seasons.
        // Reuse the folder this show already occupies, so a season grab lands beside the episodes
        // an earlier grab placed even when the two saw different (or no) release years.
        val existingFolderNames = LibraryDestinationFolders.existingFolderNames(
            folder = folder,
            contentId = target.contentId,
            videoId = row.video.id,
        )
        val relativePath = if (target.contentId.isAnimeNativeId()) {
            LibraryFileNaming.animeEpisodeRelativePath(
                target.title,
                target.year,
                episode,
                extension,
                existingFolderNames,
            )
        } else {
            LibraryFileNaming.episodeRelativePath(
                title = target.title,
                year = target.year,
                season = season,
                episode = episode,
                episodeTitle = row.video.title,
                extension = extension,
                existingFolderNames = existingFolderNames,
            )
        }

        val result = DownloadsRepository.enqueueFromStream(
            contentType = target.contentType,
            videoId = row.video.id,
            parentMetaId = target.contentId,
            parentMetaType = target.contentType,
            title = target.title,
            logo = null,
            poster = target.poster,
            background = target.background,
            seasonNumber = season,
            episodeNumber = episode,
            episodeTitle = row.video.title,
            episodeThumbnail = row.video.thumbnail,
            stream = stream,
            destinationDirOverride = folder.path,
            destinationRelativePath = relativePath,
            bandwidthLimitMbps = LibraryPvrRepository.currentSettings().bandwidthLimitMbps,
            expectedSizeBytes = stream.behaviorHints.videoSize,
            maximumSizeBytes = null,
            isAutomaticDownload = true,
            preserveExistingFileUntilSuccess = true,
            startPaused = true,
        )
        if (!result.isSuccess) {
            log.w { "season grab enqueue rejected for S${season}E$episode: $result" }
            return null
        }
        return DownloadsRepository.uiState.value.items.firstOrNull {
            it.parentMetaId == target.contentId &&
                it.seasonNumber == season &&
                it.episodeNumber == episode
        }?.id
    }

    /** Shared with [StreamPackGrabService], whose plan pre-unticks episodes that are already handled. */
    internal fun episodeAlreadyPresent(
        contentId: String,
        folder: LocalFolder,
        season: Int,
        episode: Int,
    ): Boolean {
        val local = LocalLibraryRepository.uiState.value.items.any { item ->
            item.folderId == folder.id &&
                item.contentId == contentId &&
                item.files.any { it.season == season && it.episode == episode }
        }
        if (local) return true
        return DownloadsRepository.uiState.value.items.any { download ->
            if (
                download.parentMetaId != contentId ||
                download.seasonNumber != season ||
                download.episodeNumber != episode
            ) {
                return@any false
            }
            downloadBlocksSeasonEpisode(
                status = download.status,
                completedFileExists = download.status == DownloadStatus.Completed &&
                    DownloadsRepository.playableLocalFileUri(download) != null,
            )
        }
    }
}

/** A stale Completed database row must not prevent replacing a file deleted outside Nuvio. */
internal fun downloadBlocksSeasonEpisode(
    status: DownloadStatus,
    completedFileExists: Boolean,
): Boolean = when (status) {
    DownloadStatus.Downloading, DownloadStatus.Paused -> true
    DownloadStatus.Completed -> completedFileExists
    DownloadStatus.Failed -> false
}

private fun String.removePrefixIgnoreCase(prefix: String): String? =
    takeIf { it.startsWith(prefix, ignoreCase = true) }?.drop(prefix.length)

internal data class SeasonReleaseIdentity(
    val keys: Set<String>,
    val serviceId: String?,
)

/** Stable identifiers that survive AIOStreams' per-episode URL generation. */
internal fun StreamItem.seasonReleaseIdentity(): SeasonReleaseIdentity? {
    val keys = buildSet {
        // resolvedSourceInfoHash, not p2pInfoHash: an addon that already turned the torrent into a
        // debrid link (AIOStreams' torz links) often leaves the hash only in the link's path, and the
        // whole season's links share it. Reading only the structured fields refused those rows with
        // "did not provide a stable season-pack identity" (reported 2026-12-05).
        resolvedSourceInfoHash?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            ?.let { add("torrent:$it") }
        streamData?.nzbUrl?.trim()?.takeIf { it.isNotBlank() }
            ?.let { add("nzb:$it") }
        streamData?.releaseKey?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            ?.let { add("release:$it") }
    }
    if (keys.isEmpty()) return null
    return SeasonReleaseIdentity(
        keys = keys,
        serviceId = streamData?.serviceId?.trim()?.lowercase()?.takeIf { it.isNotBlank() },
    )
}

/**
 * Which identity fields a row carries, for the log when a season grab refuses it. Presence only:
 * the links themselves can hold API keys.
 */
internal fun StreamItem.packIdentityDiagnostics(): String = buildString {
    append("addon=").append(addonName)
    append(" infoHash=").append(!infoHash.isNullOrBlank())
    append(" clientResolveHash=").append(!clientResolve?.infoHash.isNullOrBlank())
    append(" streamDataHash=").append(!streamData?.torrent?.infoHash.isNullOrBlank())
    append(" magnet=").append(torrentMagnetUri != null)
    append(" urlPathHash=").append(p2pInfoHash == null && resolvedSourceInfoHash != null)
    append(" releaseKey=").append(!streamData?.releaseKey.isNullOrBlank())
    append(" nzb=").append(!streamData?.nzbUrl.isNullOrBlank() || nzbUrl != null)
    append(" directUrl=").append(playableDirectUrl != null)
    append(" localResolve=").append(needsLocalDebridResolve)
}

internal fun StreamItem.matchesSeasonRelease(identity: SeasonReleaseIdentity): Boolean {
    val candidate = seasonReleaseIdentity() ?: return false
    if (candidate.keys.intersect(identity.keys).isEmpty()) return false
    return candidate.serviceId == null || identity.serviceId == null || candidate.serviceId == identity.serviceId
}

internal data class SeasonPackEpisode(
    val video: MetaVideo,
    val stream: StreamItem,
)

internal data class SeasonPackSession(
    val rows: List<SeasonPackEpisode>,
    val summary: SeasonSearchSummary = SeasonSearchSummary(),
)

/** What a season search found beyond the episodes it can queue, for the result toast. */
internal data class SeasonSearchSummary(
    val totalEpisodes: Int = 0,
    /** Episodes skipped because they are already queued, downloading or in the library. */
    val alreadyPresent: List<Int> = emptyList(),
    /** Episodes the addon returned no row of the same release for. */
    val notFound: List<Int> = emptyList(),
    /** The other episodes were searched and none came from this release. */
    val singleEpisodeRelease: Boolean = false,
)

internal sealed interface SeasonPackInspectResult {
    data class Success(val session: SeasonPackSession) : SeasonPackInspectResult
    data object InvalidLink : SeasonPackInspectResult
    data object NoVideoFiles : SeasonPackInspectResult
    data class Failed(val message: String?) : SeasonPackInspectResult
}
