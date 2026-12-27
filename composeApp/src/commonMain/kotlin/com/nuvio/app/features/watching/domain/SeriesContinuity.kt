package com.nuvio.app.features.watching.domain

import com.nuvio.app.core.i18n.localizedPlayLabel
import com.nuvio.app.core.i18n.localizedResumeLabel
import com.nuvio.app.core.i18n.localizedUpNextLabel

const val DefaultContinueWatchingLimit = 20

fun resumeProgressForSeries(
    content: WatchingContentRef,
    progressRecords: List<WatchingProgressRecord>,
): WatchingProgressRecord? = progressRecords
    .filter { record -> record.content == content && !record.isCompleted }
    // A row with no episode for the bare show id resumes nothing: Play would search streams for
    // "any episode". It can only come from an older build or a remote store; see
    // isEpisodelessSeriesEntry.
    .filterNot { record ->
        record.seasonNumber == null && record.episodeNumber == null && record.videoId == content.id
    }
    .maxByOrNull { record -> record.lastUpdatedEpochMs }

private val watchingProgressRecencyComparator = compareBy<WatchingProgressRecord>(
    { it.lastUpdatedEpochMs },
    { normalizeSeasonNumber(it.seasonNumber) },
    { it.episodeNumber ?: 0 },
)

private fun String.isSeriesLikeWatchingContentType(): Boolean =
    trim().lowercase() in setOf("series", "tv", "show", "tvshow")

fun continueWatchingProgressEntries(
    progressRecords: List<WatchingProgressRecord>,
    limit: Int = DefaultContinueWatchingLimit,
    preferFurthestEpisode: Boolean = true,
): List<WatchingProgressRecord> {
    val (seriesEntries, nonSeriesEntries) = progressRecords.partition { record ->
        record.content.type.isSeriesLikeWatchingContentType() ||
            (record.seasonNumber != null && record.episodeNumber != null)
    }
    val latestPerSeries = seriesEntries
        .groupBy { record -> record.content.id.trim() }
        .values
        .mapNotNull { entries -> selectSeriesResumeForContinueWatching(entries, preferFurthestEpisode) }

    return (nonSeriesEntries + latestPerSeries)
        .filterNot { record -> record.isCompleted }
        .sortedByDescending { record -> record.lastUpdatedEpochMs }
        .take(limit)
}

/**
 * Picks the representative progress record for a single series in the Continue Watching list.
 *
 * With [preferFurthestEpisode]=true (the default), a completion only makes an in-progress
 * resume stale when the completed episode is **at or after** the resume episode's position
 * AND was recorded **more recently** than the resume. A rewatch of an earlier episode
 * (completion behind the resume) leaves the resume intact.
 *
 * With [preferFurthestEpisode]=false, any newer completion in the series makes the resume
 * stale — recency alone decides (previous behaviour).
 */
private fun selectSeriesResumeForContinueWatching(
    entries: List<WatchingProgressRecord>,
    preferFurthestEpisode: Boolean,
): WatchingProgressRecord? {
    if (!preferFurthestEpisode) {
        return entries.maxWithOrNull(watchingProgressRecencyComparator)
    }

    // Find the best in-progress (non-completed) candidate that has episode coordinates.
    val bestIncomplete = entries
        .filter { !it.isCompleted && it.seasonNumber != null && it.episodeNumber != null }
        .maxWithOrNull(watchingProgressRecencyComparator)
        ?: return entries.maxWithOrNull(watchingProgressRecencyComparator)

    val resumeSeason = normalizeSeasonNumber(bestIncomplete.seasonNumber)
    val resumeEp = bestIncomplete.episodeNumber!!
    val resumeTime = bestIncomplete.lastUpdatedEpochMs

    // A completion makes the resume stale only when it is at or after the resume's
    // position (same episode or further in the series) AND newer than the resume.
    val hasStaleingCompletion = entries.any { completed ->
        if (!completed.isCompleted || completed.seasonNumber == null || completed.episodeNumber == null) {
            return@any false
        }
        val cs = normalizeSeasonNumber(completed.seasonNumber)
        val ce = completed.episodeNumber
        val atOrAfter = cs > resumeSeason || (cs == resumeSeason && ce >= resumeEp)
        atOrAfter && completed.lastUpdatedEpochMs > resumeTime
    }

    return if (hasStaleingCompletion) {
        // Resume is stale; fall back to the most-recent overall record so the
        // .filterNot(completed) step downstream removes it correctly.
        entries.maxWithOrNull(watchingProgressRecencyComparator)
    } else {
        bestIncomplete
    }
}

/**
 * Returns `true` when the in-progress [resumeRecord] should be presented to the user
 * rather than pivoting to Next Up from [latestCompletedEpisode].
 *
 * With [preferFurthestEpisode]=true (the default and the behaviour of the
 * "Up next from furthest episode" setting), a completion only makes the resume stale
 * when the completed episode is **at or after** the resume's position (same S/E or
 * later) **and** was recorded more recently than the resume. A rewatch of an earlier
 * episode (completion behind the resume's position) does not invalidate the resume.
 *
 * With [preferFurthestEpisode]=false (recency mode), any newer completion in the
 * series makes the resume stale, regardless of episode position.
 */
fun shouldPreferResume(
    resumeRecord: WatchingProgressRecord?,
    latestCompletedEpisode: WatchingCompletedEpisode?,
    preferFurthestEpisode: Boolean = true,
): Boolean {
    resumeRecord ?: return false
    latestCompletedEpisode ?: return true

    if (preferFurthestEpisode) {
        val resumeSeason = normalizeSeasonNumber(resumeRecord.seasonNumber)
        val resumeEp = resumeRecord.episodeNumber ?: 0
        val completedSeason = normalizeSeasonNumber(latestCompletedEpisode.seasonNumber)
        val completedEp = latestCompletedEpisode.episodeNumber

        // If the furthest completed episode is behind the resume's position, the
        // resume is not stale — the user is ahead of their last completion.
        val completionIsAtOrAfterResume =
            completedSeason > resumeSeason ||
                (completedSeason == resumeSeason && completedEp >= resumeEp)
        if (!completionIsAtOrAfterResume) return true
    }

    // Completion is at or after the resume position (preferFurthestEpisode=true), or we
    // are in recency mode (preferFurthestEpisode=false): apply the timestamp check.
    return resumeRecord.lastUpdatedEpochMs > latestCompletedEpisode.markedAtEpochMs
}

fun nextReleasedEpisodeAfter(
    content: WatchingContentRef,
    episodes: List<WatchingReleasedEpisode>,
    seasonNumber: Int?,
    episodeNumber: Int?,
    todayIsoDate: String,
    showUnairedNextUp: Boolean = false,
): WatchingReleasedEpisode? {
    val sortedEpisodes = episodes.sortedWith(
        compareBy<WatchingReleasedEpisode>({ normalizeSeasonNumber(it.seasonNumber) }, { it.episodeNumber ?: 0 }),
    )
    val watchedVideoId = buildPlaybackVideoId(content, seasonNumber, episodeNumber)
    var watchedIndex = sortedEpisodes.indexOfFirst { episode ->
        buildPlaybackVideoId(content, episode.seasonNumber, episode.episodeNumber, episode.videoId) == watchedVideoId
    }

    // Fallback: if the seed wasn't found by season+episode (anime with absolute
    // numbering on Trakt vs multi-season on addon), try global index matching.
    if (watchedIndex < 0 && seasonNumber != null && episodeNumber != null) {
        val mainEpisodes = sortedEpisodes.filter { episode -> normalizeSeasonNumber(episode.seasonNumber) > 0 }
        val addonSeasons = mainEpisodes.mapTo(mutableSetOf()) { episode ->
            normalizeSeasonNumber(episode.seasonNumber)
        }
        if (seasonNumber == 1 && addonSeasons.size > 1 && episodeNumber > 0) {
            val globalIndex = episodeNumber - 1
            if (globalIndex in mainEpisodes.indices) {
                watchedIndex = sortedEpisodes.indexOf(mainEpisodes[globalIndex])
            }
        }
    }

    if (watchedIndex < 0) return null

    val watchedEpisodeSeason = sortedEpisodes[watchedIndex].seasonNumber
    val candidates = sortedEpisodes
        .drop(watchedIndex + 1)
        .filter { episode ->
            shouldSurfaceNextEpisode(
                watchedSeasonNumber = watchedEpisodeSeason,
                candidateSeasonNumber = episode.seasonNumber,
                todayIsoDate = todayIsoDate,
                releasedDate = episode.releasedDate,
                showUnairedNextUp = showUnairedNextUp,
            )
        }
    return candidates.firstOrNull { normalizeSeasonNumber(it.seasonNumber) > 0 }
}

fun decideSeriesPrimaryAction(
    content: WatchingContentRef,
    episodes: List<WatchingReleasedEpisode>,
    progressRecords: List<WatchingProgressRecord>,
    watchedRecords: List<WatchingWatchedRecord>,
    todayIsoDate: String,
    preferFurthestEpisode: Boolean = true,
    showUnairedNextUp: Boolean = false,
    /**
     * The episode an active rewatch has reached. Replaces the history-derived seed, whose furthest
     * episode is the original watch's finale and leaves a rewatched show with nothing after it.
     */
    rewatchSeed: WatchingCompletedEpisode? = null,
): WatchingSeriesPrimaryAction? {
    val resumeRecord = resumeProgressForSeries(
        content = content,
        progressRecords = progressRecords,
    )
    val latestCompletedEpisode = rewatchSeed ?: latestCompletedSeriesEpisode(
        content = content,
        progressRecords = progressRecords,
        watchedRecords = watchedRecords,
        preferFurthestEpisode = preferFurthestEpisode,
    )

    if (shouldPreferResume(
            resumeRecord = resumeRecord,
            latestCompletedEpisode = latestCompletedEpisode,
            preferFurthestEpisode = preferFurthestEpisode,
        )
    ) {
        return resumeRecord?.toResumeAction()
    }

    val nextEpisode = if (latestCompletedEpisode != null) {
        nextReleasedEpisodeAfter(
            content = content,
            episodes = episodes,
            seasonNumber = latestCompletedEpisode.seasonNumber,
            episodeNumber = latestCompletedEpisode.episodeNumber,
            todayIsoDate = todayIsoDate,
            showUnairedNextUp = showUnairedNextUp,
        )
    } else {
        val sorted = episodes
            .sortedWith(compareBy<WatchingReleasedEpisode>({ normalizeSeasonNumber(it.seasonNumber) }, { it.episodeNumber ?: 0 }))
        val released = sorted.filter { episode -> isReleasedBy(todayIsoDate = todayIsoDate, releasedDate = episode.releasedDate) }
        released.firstOrNull { normalizeSeasonNumber(it.seasonNumber) > 0 } ?: released.firstOrNull()
    }

    return nextEpisode?.let { episode ->
        WatchingSeriesPrimaryAction(
            label = if (latestCompletedEpisode != null) {
                upNextLabel(episode.seasonNumber, episode.episodeNumber)
            } else {
                playLabel(episode.seasonNumber, episode.episodeNumber)
            },
            videoId = buildPlaybackVideoId(
                content = content,
                seasonNumber = episode.seasonNumber,
                episodeNumber = episode.episodeNumber,
                fallbackVideoId = episode.videoId,
            ),
            seasonNumber = episode.seasonNumber,
            episodeNumber = episode.episodeNumber,
            episodeTitle = episode.title,
            episodeThumbnail = episode.thumbnail,
            resumePositionMs = null,
        )
    }
}

fun buildPlaybackVideoId(
    content: WatchingContentRef,
    seasonNumber: Int?,
    episodeNumber: Int?,
    fallbackVideoId: String? = null,
): String =
    if (seasonNumber != null && episodeNumber != null) {
        "${content.id}:$seasonNumber:$episodeNumber"
    } else {
        fallbackVideoId?.takeIf { it.isNotBlank() } ?: content.id
    }

fun playLabel(seasonNumber: Int?, episodeNumber: Int?): String =
    localizedPlayLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber)

fun upNextLabel(seasonNumber: Int?, episodeNumber: Int?): String =
    localizedUpNextLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber)

fun resumeLabel(seasonNumber: Int?, episodeNumber: Int?): String =
    localizedResumeLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber)

private fun WatchingProgressRecord.toResumeAction(): WatchingSeriesPrimaryAction =
    WatchingSeriesPrimaryAction(
        label = resumeLabel(seasonNumber = seasonNumber, episodeNumber = episodeNumber),
        videoId = videoId,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        episodeTitle = episodeTitle,
        episodeThumbnail = episodeThumbnail,
        resumePositionMs = lastPositionMs,
    )
