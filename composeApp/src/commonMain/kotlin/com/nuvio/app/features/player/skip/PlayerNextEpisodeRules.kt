package com.nuvio.app.features.player.skip

import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.playbackEpisodeNumber
import com.nuvio.app.features.details.playbackSeasonNumber
import com.nuvio.app.features.details.resolveSeriesEpisodePosition
import com.nuvio.app.features.details.sortedPlaybackEpisodePositions
import com.nuvio.app.features.watching.domain.isoCalendarDateOrNull
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import com.nuvio.app.features.watchprogress.localReleaseDateOrNull

object PlayerNextEpisodeRules {

    fun resolveNextEpisode(
        videos: List<MetaVideo>,
        currentSeason: Int?,
        currentEpisode: Int?,
        currentVideoId: String? = null,
        parentMetaId: String? = null,
    ): MetaVideo? {
        val current = videos.resolveSeriesEpisodePosition(
            parentMetaId = parentMetaId,
            videoId = currentVideoId,
            seasonNumber = currentSeason,
            episodeNumber = currentEpisode,
        ) ?: return null
        val sortedEpisodes = videos.sortedPlaybackEpisodePositions()
        val currentIndex = sortedEpisodes.indexOfFirst { position -> position.video == current.video }
        if (currentIndex < 0) return null
        return sortedEpisodes
            .drop(currentIndex + 1)
            .firstOrNull { candidate ->
                // Never roll from a regular episode into a specials bucket at the end of a run.
                current.seasonNumber <= 0 || candidate.seasonNumber > 0
            }
            ?.video
    }

    /**
     * [resolveNextEpisode], passing over episodes [isSkipped] names (skip-filler). Falls back to the
     * plain next episode when nothing after it is both kept and aired, so a show that ends - or is
     * still airing - in a filler run keeps going instead of stopping.
     */
    fun resolveNextEpisodeSkipping(
        videos: List<MetaVideo>,
        currentSeason: Int?,
        currentEpisode: Int?,
        currentVideoId: String? = null,
        parentMetaId: String? = null,
        isSkipped: ((MetaVideo) -> Boolean)? = null,
        todayIsoDate: String = CurrentDateProvider.todayIsoDate(),
    ): MetaVideo? {
        val next = resolveNextEpisode(videos, currentSeason, currentEpisode, currentVideoId, parentMetaId)
            ?: return null
        if (isSkipped == null || !isSkipped(next)) return next
        val current = videos.resolveSeriesEpisodePosition(
            parentMetaId = parentMetaId,
            videoId = currentVideoId,
            seasonNumber = currentSeason,
            episodeNumber = currentEpisode,
        ) ?: return next
        val sortedEpisodes = videos.sortedPlaybackEpisodePositions()
        val currentIndex = sortedEpisodes.indexOfFirst { position -> position.video == current.video }
        if (currentIndex < 0) return next
        return sortedEpisodes
            .drop(currentIndex + 1)
            .asSequence()
            .filter { candidate -> current.seasonNumber <= 0 || candidate.seasonNumber > 0 }
            .map { it.video }
            .firstOrNull { video -> !isSkipped(video) }
            ?.takeIf { hasEpisodeAired(video = it, allVideos = videos, todayIsoDate = todayIsoDate) }
            ?: next
    }

    fun resolvePreviousEpisode(
        videos: List<MetaVideo>,
        currentSeason: Int?,
        currentEpisode: Int?,
        currentVideoId: String? = null,
        parentMetaId: String? = null,
    ): MetaVideo? {
        val current = videos.resolveSeriesEpisodePosition(
            parentMetaId = parentMetaId,
            videoId = currentVideoId,
            seasonNumber = currentSeason,
            episodeNumber = currentEpisode,
        ) ?: return null
        val sortedEpisodes = videos.sortedPlaybackEpisodePositions()
        val currentIndex = sortedEpisodes.indexOfFirst { position -> position.video == current.video }
        if (currentIndex <= 0) return null
        return sortedEpisodes
            .take(currentIndex)
            .asReversed()
            .firstOrNull { candidate ->
                current.seasonNumber <= 0 || candidate.seasonNumber > 0
            }
            ?.video
    }

    fun shouldShowNextEpisodeCard(
        positionMs: Long,
        durationMs: Long,
        skipIntervals: List<SkipInterval>,
        thresholdMode: NextEpisodeThresholdMode,
        thresholdPercent: Float,
        thresholdMinutesBeforeEnd: Float,
    ): Boolean {
        // An error clip or debrid placeholder is not the episode, so it never leads into the next.
        if (durationMs <= 0L || isShortPlaceholderDuration(durationMs)) return false
        val outroSegments = skipIntervals.filter {
            it.type in OUTRO_SEGMENT_TYPES && it.startTime * 1_000.0 < durationMs
        }

        if (outroSegments.isNotEmpty()) {
            val latestOutroEndMs = (outroSegments.maxOf { it.endTime } * 1_000.0).toLong()
            val postOutroGapMs = durationMs - latestOutroEndMs

            // Calculate the user's configured threshold as milliseconds from end.
            val userThresholdMs = when (thresholdMode) {
                NextEpisodeThresholdMode.PERCENTAGE -> {
                    val clampedPercent = thresholdPercent.coerceIn(97f, 100f)
                    ((1.0 - clampedPercent / 100.0) * durationMs).toLong()
                }
                NextEpisodeThresholdMode.MINUTES_BEFORE_END -> {
                    val clampedMinutes = thresholdMinutesBeforeEnd.coerceIn(0f, 3.5f)
                    (clampedMinutes * 60_000f).toLong()
                }
            }

            return if (postOutroGapMs > userThresholdMs) {
                when (thresholdMode) {
                    NextEpisodeThresholdMode.PERCENTAGE -> {
                        val clampedPercent = thresholdPercent.coerceIn(97f, 100f)
                        (positionMs.toDouble() / durationMs.toDouble()) >= (clampedPercent / 100.0)
                    }
                    NextEpisodeThresholdMode.MINUTES_BEFORE_END -> {
                        val clampedMinutes = thresholdMinutesBeforeEnd.coerceIn(0f, 3.5f)
                        val remainingMs = durationMs - positionMs
                        remainingMs <= (clampedMinutes * 60_000f).toLong()
                    }
                }
            } else {
                // Outro ends close to the file end — fire at earliest outro start.
                positionMs / 1_000.0 >= outroSegments.minOf { it.startTime }
            }
        }

        // Fallback to the settings threshold when no outro data exists.
        return when (thresholdMode) {
            NextEpisodeThresholdMode.PERCENTAGE -> {
                val clampedPercent = thresholdPercent.coerceIn(97f, 100f)
                (positionMs.toDouble() / durationMs.toDouble()) >= (clampedPercent / 100.0)
            }
            NextEpisodeThresholdMode.MINUTES_BEFORE_END -> {
                val clampedMinutes = thresholdMinutesBeforeEnd.coerceIn(0f, 3.5f)
                val remainingMs = durationMs - positionMs
                remainingMs <= (clampedMinutes * 60_000f).toLong()
            }
        }
    }

    fun hasEpisodeAired(
        raw: String?,
        todayIsoDate: String = CurrentDateProvider.todayIsoDate(),
    ): Boolean = classifyEpisodeAirStatus(raw, todayIsoDate) != EpisodeAirStatus.Unaired

    /**
     * Series-aware aired check.
     *
     * Metadata providers (TMDB, TVDB, AIOMetadata) routinely list announced future seasons and
     * upcoming episodes with no `released` date (TBA). When the series has no release dates on any
     * episode (e.g. local library or a minimal addon), undated episodes stay playable; when the
     * series *does* carry release dates, an undated episode only counts as aired if a strictly
     * later main-season episode has already aired.
     */
    fun hasEpisodeAired(
        video: MetaVideo,
        allVideos: List<MetaVideo>,
        todayIsoDate: String = CurrentDateProvider.todayIsoDate(),
    ): Boolean {
        val todayDate = isoCalendarDateOrNull(todayIsoDate) ?: CurrentDateProvider.todayIsoDate()
        when (classifyEpisodeAirStatus(video.released, todayDate)) {
            EpisodeAirStatus.Aired -> return true
            EpisodeAirStatus.Unaired -> return false
            EpisodeAirStatus.Unknown -> Unit
        }

        var hasAnyReleaseDate = false
        val targetSeason = video.playbackSeasonNumber()
        val targetEpisode = video.playbackEpisodeNumber()
        val canInferFromLaterAired =
            targetSeason != null && targetEpisode != null && targetSeason > 0 && targetEpisode > 0

        for (candidate in allVideos) {
            val status = classifyEpisodeAirStatus(candidate.released, todayDate)
            if (status != EpisodeAirStatus.Unknown) {
                hasAnyReleaseDate = true
            }
            if (canInferFromLaterAired && status == EpisodeAirStatus.Aired) {
                val candidateSeason = candidate.playbackSeasonNumber()
                val candidateEpisode = candidate.playbackEpisodeNumber()
                if (candidateSeason != null && candidateEpisode != null && candidateSeason > 0 && candidateEpisode > 0 &&
                    (candidateSeason > targetSeason || (candidateSeason == targetSeason && candidateEpisode > targetEpisode))
                ) {
                    return true
                }
            }
        }

        return !hasAnyReleaseDate
    }

    /** Linear-time batch equivalent of [hasEpisodeAired] over a series' episode list. */
    fun filterAiredEpisodes(
        videos: List<MetaVideo>,
        todayIsoDate: String = CurrentDateProvider.todayIsoDate(),
    ): List<MetaVideo> {
        if (videos.isEmpty()) return emptyList()
        val todayDate = isoCalendarDateOrNull(todayIsoDate) ?: CurrentDateProvider.todayIsoDate()
        val statuses = videos.map { video -> classifyEpisodeAirStatus(video.released, todayDate) }
        if (statuses.none { it != EpisodeAirStatus.Unknown }) return videos

        var latestAiredSeason = Int.MIN_VALUE
        var latestAiredEpisode = Int.MIN_VALUE
        videos.forEachIndexed { index, video ->
            if (statuses[index] != EpisodeAirStatus.Aired) return@forEachIndexed
            val season = video.playbackSeasonNumber() ?: return@forEachIndexed
            val episode = video.playbackEpisodeNumber() ?: return@forEachIndexed
            if (season > 0 && episode > 0 &&
                (season > latestAiredSeason || (season == latestAiredSeason && episode > latestAiredEpisode))
            ) {
                latestAiredSeason = season
                latestAiredEpisode = episode
            }
        }

        return videos.filterIndexed { index, video ->
            when (statuses[index]) {
                EpisodeAirStatus.Aired -> true
                EpisodeAirStatus.Unaired -> false
                EpisodeAirStatus.Unknown -> {
                    if (latestAiredSeason == Int.MIN_VALUE) {
                        false
                    } else {
                        val season = video.playbackSeasonNumber()
                        val episode = video.playbackEpisodeNumber()
                        season != null && episode != null && season > 0 && episode > 0 &&
                            (season < latestAiredSeason || (season == latestAiredSeason && episode < latestAiredEpisode))
                    }
                }
            }
        }
    }

    private enum class EpisodeAirStatus {
        Aired,
        Unaired,
        Unknown,
    }

    private val yearMonthRegex = Regex("""^(\d{4})-(\d{2})$""")
    private val bareYearRegex = Regex("""^(\d{4})$""")

    private fun classifyEpisodeAirStatus(raw: String?, todayIsoDate: String): EpisodeAirStatus {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return EpisodeAirStatus.Unknown
        val todayDate = isoCalendarDateOrNull(todayIsoDate) ?: CurrentDateProvider.todayIsoDate()

        localReleaseDateOrNull(value)?.let { releaseDate ->
            return if (releaseDate <= todayDate) EpisodeAirStatus.Aired else EpisodeAirStatus.Unaired
        }

        if (value.length > 10 && value[10] == ' ') {
            isoCalendarDateOrNull(value.substring(0, 10))?.let { releaseDate ->
                return if (releaseDate <= todayDate) EpisodeAirStatus.Aired else EpisodeAirStatus.Unaired
            }
        }

        yearMonthRegex.matchEntire(value)?.let { match ->
            val month = match.groupValues[2].toIntOrNull()
            if (month != null && month in 1..12) {
                return if (value <= todayDate.substring(0, 7)) {
                    EpisodeAirStatus.Aired
                } else {
                    EpisodeAirStatus.Unaired
                }
            }
        }

        bareYearRegex.matchEntire(value)?.let {
            val year = value.toIntOrNull()
            val todayYear = todayDate.substring(0, 4).toIntOrNull()
            if (year != null && todayYear != null) {
                return if (year <= todayYear) EpisodeAirStatus.Aired else EpisodeAirStatus.Unaired
            }
        }

        return EpisodeAirStatus.Unknown
    }

    val OUTRO_SEGMENT_TYPES = setOf("outro", "ed", "mixed-ed")
}

internal expect fun currentDateComponents(): DateComponents

data class DateComponents(val year: Int, val month: Int, val day: Int)
