package com.nuvio.app.features.usenet

import co.touchlab.kermit.Logger
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.kitsu.KitsuService
import com.nuvio.app.features.metadata.MediaIdResolver
import com.nuvio.app.features.metadata.ResolvedMediaIds
import com.nuvio.app.features.metadata.explicitFranchiseCoords
import com.nuvio.app.features.metadata.isAnimeNativeId
import com.nuvio.app.features.metadata.nativeAnimeBase
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamScoreContexts
import com.nuvio.app.features.streams.StreamScoreRepository
import com.nuvio.app.features.streams.StreamScorer
import com.nuvio.app.features.tmdb.TmdbService
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Built-in Usenet search (NuvioTV's BuiltInUsenetService, ported in its core): the user's
 * Newznab indexers are searched for the title, the releases filtered and sorted by the Usenet
 * settings, and listed as one source group whose rows play through the Usenet engine with the
 * user's own NNTP providers.
 *
 * Kept from the TV: ID-first searches with a title fallback, the season search for packs,
 * indexer priorities with optional fallback, duplicate hiding, and the filters and sorts.
 * Not ported (yet): the "available"/"unavailable" badges from releases tried before, season-pack
 * per-episode sizes, the progressive result display and the usage statistics.
 */
object BuiltInUsenet {
    const val GROUP_ID = "usenet:built-in"
    const val GROUP_NAME = "Built-in Usenet"

    private val log = Logger.withTag("BuiltInUsenet")
    val client = NewznabClient { UsenetSettingsRepository.engine.userAgent }
    // Shares live indexer searches between background preloading and an interactive picker load
    // that opens while the preload is still in flight, avoiding duplicate Newznab API hits.
    private val inFlightSearches = ConcurrentHashMap<String, CompletableDeferred<List<UsenetRelease>?>>()

    /** On, with a provider and an indexer, and the title is one the search can look up. */
    fun canSearch(type: String, videoId: String): Boolean =
        UsenetSettingsRepository.sources.ready && builtInUsenetCanSearch(type, videoId)

    /** True when built-in Usenet is ready and at least one enabled indexer opted into preloading. */
    fun canPrefetch(type: String, videoId: String): Boolean {
        val sources = UsenetSettingsRepository.sources
        return sources.ready &&
            sources.indexers.any { it.enabled && it.allowPrefetch } &&
            builtInUsenetCanSearch(type, videoId)
    }

    /**
     * Preloads releases from enabled indexers whose [UsenetIndexer.allowPrefetch] is enabled,
     * warming [NewznabClient]'s per-indexer search cache so opening the picker serves them at 0 ms.
     */
    suspend fun prefetch(type: String, videoId: String, season: Int?, episode: Int?): AddonStreamGroup? {
        val config = UsenetSettingsRepository.sources
        if (!config.ready) return null
        val indexers = config.indexers.filter { it.enabled && it.allowPrefetch }
        if (indexers.isEmpty()) return null
        val streams = searchIndexers(type, videoId, season, episode, config, indexers, throwOnAllFailed = false)
        return AddonStreamGroup(
            addonName = GROUP_NAME,
            addonId = GROUP_ID,
            streams = streams,
            isLoading = false,
        )
    }

    fun loadingGroup(): AddonStreamGroup =
        AddonStreamGroup(addonName = GROUP_NAME, addonId = GROUP_ID, streams = emptyList(), isLoading = true)

    /** Searches and returns the finished group; an empty group with an error when nothing could be asked. */
    suspend fun group(type: String, videoId: String, season: Int?, episode: Int?): AddonStreamGroup = try {
        val streams = search(type, videoId, season, episode)
        AddonStreamGroup(addonName = GROUP_NAME, addonId = GROUP_ID, streams = streams, isLoading = false)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AddonStreamGroup(
            addonName = GROUP_NAME,
            addonId = GROUP_ID,
            streams = emptyList(),
            isLoading = false,
            error = e.message ?: "Usenet search failed",
        )
    }

    /**
     * Searches all enabled indexers and calls [onUpdate] as each indexer answers, so fast indexers
     * appear in the picker immediately instead of waiting behind the slowest one.
     */
    suspend fun searchProgressive(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        onUpdate: suspend (AddonStreamGroup) -> Unit,
    ) {
        try {
            val config = UsenetSettingsRepository.sources
            if (!config.ready) {
                onUpdate(AddonStreamGroup(GROUP_NAME, GROUP_ID, emptyList(), isLoading = false))
                return
            }
            val series = !type.equals("movie", ignoreCase = true)
            val (idSeason, idEpisode) = episodeNumbers(videoId)
            val callerSeason = season ?: idSeason
            val callerEpisode = episode ?: idEpisode
            val request = metadata(
                UsenetSearchRequest(
                    season = callerSeason,
                    episode = callerEpisode,
                    series = series,
                ),
                videoId = videoId,
                type = type,
            )
            val searched = searchedEpisode(series, callerSeason, callerEpisode, request)
            val indexers = config.indexers.filter { it.enabled }
            if (indexers.isEmpty()) {
                onUpdate(AddonStreamGroup(GROUP_NAME, GROUP_ID, emptyList(), isLoading = false))
                return
            }
            val subject = UsenetStreamFormat.Subject(request.title, request.year, series)
            val engine = UsenetSettingsRepository.engine
            val releases = mutableListOf<UsenetRelease>()
            var failures = 0
            val lock = Mutex()

            fun formatStreams(snapshot: List<UsenetRelease>): List<StreamItem> {
                // Across indexers: one indexer's release named with a newer series' year tells another's bare names apart.
                val listed = if (series) {
                    NewznabProtocol.withoutNamesakeReleases(request, NewznabProtocol.seriesResultsOf(request, snapshot))
                } else {
                    snapshot
                }
                val candidates = if (config.hideDuplicates) {
                    NewznabProtocol.withoutDuplicates(listed, config, series = series)
                } else {
                    listed
                }
                return NewznabProtocol.arrange(candidates, config, series = series)
                    .filterNot { UsenetCompressedReleases.isCompressed(it.nzbUrl) && engine.skipsCompressed(it.size.takeIf { size -> size > 0 }) }
                    .map { it.toStream(config, series, subject, searched) }
            }

            if (config.indexerFallback) {
                val isAnime = request.anime != null || type.equals("anime", ignoreCase = true)
                val byPriority = indexers.groupBy { it.priority }.toSortedMap()
                val priorities = byPriority.values.toList()
                for ((groupIndex, group) in priorities.withIndex()) {
                    var remainingInGroup = group.size
                    coroutineScope {
                        group.forEach { indexer ->
                            launch {
                                val found = searchOne(indexer, request, config)
                                // Sent while holding the lock, so updates arrive in the order they were made: one sent
                                // after it could land behind a later, longer list and briefly undo it.
                                lock.withLock {
                                    remainingInGroup -= 1
                                    if (found == null) failures += 1 else releases += found
                                    if (found != null && found.isNotEmpty()) {
                                        val streams = formatStreams(releases.toList())
                                        val morePriorities = groupIndex < priorities.lastIndex &&
                                            !hasViableFallbackRelease(streams, config, series, isAnime)
                                        // Only while more is to come: the update after the loop is the one "done", sent
                                        // once (it was sent twice, running the auto-play pick twice).
                                        if (remainingInGroup > 0 || morePriorities) {
                                            onUpdate(AddonStreamGroup(GROUP_NAME, GROUP_ID, streams, isLoading = true))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (hasViableFallbackRelease(formatStreams(releases), config, series, isAnime)) break
                }
            } else {
                var remaining = indexers.size
                coroutineScope {
                    indexers.forEach { indexer ->
                        launch {
                            val found = searchOne(indexer, request, config)
                            // Sent while holding the lock: see the fallback branch above.
                            lock.withLock {
                                remaining -= 1
                                if (found == null) failures += 1 else releases += found
                                if (remaining > 0 && found != null && found.isNotEmpty()) {
                                    onUpdate(AddonStreamGroup(GROUP_NAME, GROUP_ID, formatStreams(releases.toList()), isLoading = true))
                                }
                            }
                        }
                    }
                }
            }

            if (releases.isEmpty() && failures == indexers.size) {
                onUpdate(AddonStreamGroup(GROUP_NAME, GROUP_ID, emptyList(), isLoading = false, error = "No indexer answered"))
            } else {
                onUpdate(AddonStreamGroup(GROUP_NAME, GROUP_ID, formatStreams(releases), isLoading = false))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onUpdate(
                AddonStreamGroup(
                    addonName = GROUP_NAME,
                    addonId = GROUP_ID,
                    streams = emptyList(),
                    isLoading = false,
                    error = e.message ?: "Usenet search failed",
                ),
            )
        }
    }

    suspend fun search(type: String, videoId: String, season: Int?, episode: Int?): List<StreamItem> {
        val config = UsenetSettingsRepository.sources
        if (!config.ready) return emptyList()
        return searchIndexers(
            type = type,
            videoId = videoId,
            season = season,
            episode = episode,
            config = config,
            indexers = config.indexers.filter { it.enabled },
            throwOnAllFailed = true,
        )
    }

    private suspend fun searchIndexers(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        config: UsenetSourceConfiguration,
        indexers: List<UsenetIndexer>,
        throwOnAllFailed: Boolean,
    ): List<StreamItem> {
        if (indexers.isEmpty()) return emptyList()
        val series = !type.equals("movie", ignoreCase = true)
        val (idSeason, idEpisode) = episodeNumbers(videoId)
        val callerSeason = season ?: idSeason
        val callerEpisode = episode ?: idEpisode
        val request = metadata(
            UsenetSearchRequest(
                season = callerSeason,
                episode = callerEpisode,
                series = series,
            ),
            videoId = videoId,
            type = type,
        )
        val searched = searchedEpisode(series, callerSeason, callerEpisode, request)
        val byPriority = indexers.groupBy { it.priority }.toSortedMap()
        val releases = mutableListOf<UsenetRelease>()
        var failures = 0
        val subject = UsenetStreamFormat.Subject(request.title, request.year, series)
        val engine = UsenetSettingsRepository.engine
        val isAnime = request.anime != null || type.equals("anime", ignoreCase = true)
        fun format(snapshot: List<UsenetRelease>): List<StreamItem> {
            val listed = if (series) {
                NewznabProtocol.withoutNamesakeReleases(request, NewznabProtocol.seriesResultsOf(request, snapshot))
            } else {
                snapshot
            }
            val candidates = if (config.hideDuplicates) {
                NewznabProtocol.withoutDuplicates(listed, config, series = series)
            } else {
                listed
            }
            return NewznabProtocol.arrange(candidates, config, series = series)
                .filterNot { UsenetCompressedReleases.isCompressed(it.nzbUrl) && engine.skipsCompressed(it.size.takeIf { size -> size > 0 }) }
                .map { it.toStream(config, series, subject, searched) }
        }
        coroutineScope {
            if (config.indexerFallback) {
                // Lower priorities only when the higher ones found no viable release.
                for ((_, group) in byPriority) {
                    val found = group.map { indexer -> async { searchOne(indexer, request, config) } }.awaitAll()
                    failures += found.count { it == null }
                    releases += found.filterNotNull().flatten()
                    if (hasViableFallbackRelease(format(releases), config, series, isAnime)) break
                }
            } else {
                val found = indexers.map { indexer -> async { searchOne(indexer, request, config) } }.awaitAll()
                failures += found.count { it == null }
                releases += found.filterNotNull().flatten()
            }
        }
        if (throwOnAllFailed && releases.isEmpty() && failures == indexers.size) {
            error("No indexer answered")
        }
        return format(releases)
    }

    /**
     * Whether [streams] already contains at least one release good enough to skip lower-priority
     * indexers. When stream scoring is enabled, requires a non-rejected release meeting the
     * configured minimum score for this content type; when scoring is off, any surviving release
     * counts.
     */
    private fun hasViableFallbackRelease(
        streams: List<StreamItem>,
        config: UsenetSourceConfiguration,
        series: Boolean,
        isAnime: Boolean,
    ): Boolean {
        if (streams.isEmpty()) return false
        val profile = StreamScoreRepository.profile
        if (!profile.enabled) return true
        val minScore = config.fallbackMinScoreFor(series = series, isAnime = isAnime)
        val context = StreamScoreContexts.forPlayback(isEpisode = series).copy(isAnimation = isAnime)
        return streams.any { stream ->
            val score = StreamScorer.score(stream, profile, context)
            !score.rejected && score.total >= minScore
        }
    }

    private suspend fun searchOne(
        indexer: UsenetIndexer,
        request: UsenetSearchRequest,
        config: UsenetSourceConfiguration,
    ): List<UsenetRelease>? {
        val fetchLimit = config.indexerResults(indexer)
        // No UsenetStats here: the live search already counted these releases.
        client.cachedSearch(indexer, request, fetchLimit)?.let { cached ->
            log.i { "${indexer.name}: ${cached.size} releases (cached)" }
            return cached
        }
        val flightKey = client.searchCacheKey(indexer, request, fetchLimit)
        val mine = CompletableDeferred<List<UsenetRelease>?>()
        val existing = inFlightSearches.putIfAbsent(flightKey, mine)
        if (existing != null) {
            existing.await()?.let { joined ->
                log.i { "${indexer.name}: ${joined.size} releases (joined preload)" }
                return joined.map { it.copy(indexerId = indexer.id, indexerName = indexer.name) }
            }
            // The prior attempt failed or was cancelled; re-check cache then fall through.
            client.cachedSearch(indexer, request, fetchLimit)?.let { return it }
            return searchOneLive(indexer, request, fetchLimit)
        }
        var outcome: List<UsenetRelease>? = null
        return try {
            searchOneLive(indexer, request, fetchLimit).also { outcome = it }
        } finally {
            inFlightSearches.remove(flightKey, mine)
            mine.complete(outcome)
        }
    }

    private suspend fun searchOneLive(
        indexer: UsenetIndexer,
        request: UsenetSearchRequest,
        fetchLimit: Int,
    ): List<UsenetRelease>? {
        val started = System.nanoTime()
        fun elapsedMs() = (System.nanoTime() - started) / 1_000_000
        return try {
            val caps = client.capabilities(indexer)
            client.search(indexer, request, caps, fetchLimit).also { found ->
                val ms = elapsedMs()
                client.cacheSearch(indexer, request, fetchLimit, found)
                UsenetStats.search(indexer.id, ms, found.size)
                UsenetStats.found(found)
                log.i { "${indexer.name}: ${found.size} releases in $ms ms" }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IndexerCooldownException) {
            // Paused for its limit: not asked, so neither a search nor a failure.
            log.i { "${indexer.name}: skipped (limit pause)" }
            null
        } catch (e: Exception) {
            val ms = elapsedMs()
            UsenetStats.search(indexer.id, ms, null)
            // Never the message of an HTTP failure: it can name the URL, which carries the key.
            log.i { "${indexer.name}: search failed after $ms ms (${e.javaClass.simpleName})" }
            null
        }
    }

    /** Fills in the ids, title and year the indexers are asked with, and for anime its numbering. */
    private suspend fun metadata(request: UsenetSearchRequest, videoId: String, type: String): UsenetSearchRequest = coroutineScope {
        val parentId = parentContentId(videoId)
        val native = parentId.isAnimeNativeId()
        val peekedMeta = MetaDetailsRepository.peek(type, parentId)
        // Start TV namesake lookup alongside id/metadata resolution when the title is already in memory.
        val prefetchedTitle = peekedMeta?.name?.takeIf { request.series && !native && it.isNotBlank() }
        val prefetchedNamesakes = prefetchedTitle?.let { query ->
            async { withTimeoutOrNull(NAMESAKE_LOOKUP_TIMEOUT_MS) { quietly { TmdbService.fetchTvSearch(query) } } }
        }
        // Anime entry ids (kitsu:, mal:, ...) are mapped to the show's IMDb, TVDB and TMDB ids and
        // its season, the same way the stream addons are asked.
        val ids = quietly {
            MediaIdResolver.resolve(
                contentType = type,
                parentMetaId = parentId,
                videoId = videoId,
                sourceSeasonNumber = if (native && request.series) request.season ?: 1 else request.season,
                sourceEpisodeNumber = request.episode,
                isAnimeHint = type.equals("anime", ignoreCase = true),
            )
        }
        val meta = peekedMeta ?: quietly { MetaDetailsRepository.fetch(type, parentId) }
        val tmdb = ids?.tmdb?.toString()
            ?: meta?.tmdbId?.toString()
            ?: quietly { TmdbService.ensureTmdbId(parentId, type) }
        val tmdbInt = tmdb?.toIntOrNull()
        val imdb = ids?.imdb
            ?: meta?.imdbId?.takeIf { it.startsWith("tt") }
            ?: parentId.takeIf { it.startsWith("tt") }
            ?: tmdbInt?.let { quietly { TmdbService.tmdbToImdb(it, type) } }
        val tvdb = ids?.tvdb?.toString() ?: meta?.tvdbId?.trim()?.takeIf { it.toIntOrNull() != null }
        val names = tmdbInt?.let { quietly { TmdbService.fetchOtherTitles(it, if (request.series) "series" else "movie") } }
        // An anime entry's meta names the entry ("... 2nd Season"); TMDB names the show.
        val title = if (native) names?.title ?: meta?.name else meta?.name ?: names?.title
        var ownEpisodeFacts: UsenetEpisodeFacts? = null
        val namesakes = if (request.series && !title.isNullOrBlank()) {
            val tvResults = if (prefetchedNamesakes != null && prefetchedTitle.equals(title, ignoreCase = true)) {
                prefetchedNamesakes.await()
            } else {
                prefetchedNamesakes?.cancel()
                withTimeoutOrNull(NAMESAKE_LOOKUP_TIMEOUT_MS) { quietly { TmdbService.fetchTvSearch(title) } }
            }
            val found = tvResults?.filter {
                it.id != tmdbInt && (NewznabProtocol.sameName(it.name, title) || NewznabProtocol.sameName(it.originalName, title))
            }
            // The searched episode of the series and of its best-known namesakes, briefly: their air days
            // and names tell whose a release name without a year is (NuvioTV PR #4991).
            val known = found.orEmpty().filter { it.voteCount >= NewznabProtocol.MIN_NAMESAKE_VOTES }
                .sortedByDescending { it.voteCount }.take(MAX_NAMESAKE_EPISODES).map { it.id }
            val season = request.season
            val episode = request.episode
            val episodes = if (tmdbInt == null || season == null || episode == null || known.isEmpty()) emptyMap()
                else withTimeoutOrNull(NAMESAKE_EPISODE_WAIT_MS) {
                    (known + tmdbInt).map { show -> async { show to episodeFacts(show, season, episode) } }.awaitAll().toMap()
                }.orEmpty()
            ownEpisodeFacts = episodes[tmdbInt]
            found?.map {
                UsenetNamesake(
                    year = yearOf(it.firstAirDate),
                    countries = it.originCountry.toSet(),
                    votes = it.voteCount,
                    episode = episodes[it.id],
                )
            }
        } else {
            prefetchedNamesakes?.cancel()
            null
        }
        val year = yearOf(if (request.series) names?.firstAirDate else names?.releaseDate)
            ?: meta?.releaseInfo?.let { YEAR.find(it)?.value?.toIntOrNull() }
        val lastYear = yearOf(names?.lastAirDate)
        fun seasonYearRangeFor(tmdbSeason: Int?): Pair<Int?, Int?> {
            val seasonAirYears = names?.seasonAirYears ?: return null to null
            val start = tmdbSeason?.takeIf { it > 0 }?.let { seasonAirYears[it] } ?: return null to null
            val laterSeasonStart = seasonAirYears.entries
                .filter { it.key > tmdbSeason }
                .minByOrNull { it.key }
                ?.value
            val end = (laterSeasonStart ?: lastYear)?.coerceAtLeast(start) ?: start
            return start to end
        }
        val (baseSeasonYear, baseSeasonEndYear) = seasonYearRangeFor(request.season)
        val base = request.copy(
            imdbId = imdb,
            tmdbId = tmdb,
            tvdbId = tvdb,
            title = title,
            originalTitle = names?.originalTitle?.takeIf { !it.equals(title, ignoreCase = true) },
            otherTitles = names?.alternativeTitles,
            translatedTitles = names?.translatedTitles.orEmpty(),
            year = year,
            seasonYear = baseSeasonYear,
            seasonEndYear = baseSeasonEndYear,
            lastYear = lastYear,
            countries = names?.originCountry.orEmpty().toSet(),
            namesakes = namesakes,
            votes = names?.voteCount,
            episodeFacts = ownEpisodeFacts,
        )
        if (!request.series || ids?.isAnime != true) return@coroutineScope base
        val numbered = animeNumbering(base, ids, native = native && videoId.explicitFranchiseCoords() == null,
            entryName = meta?.name.takeIf { native })
        // seasonAirYears is keyed by TMDB season number; animeNumbering prefers TVDB season numbers,
        // so only look up when we have the TMDB season (or when TVDB did not remap it).
        val tmdbSeasonForYear = ids.tmdbSeason
            ?: numbered.season?.takeIf { ids.tvdbSeason == null }
        val (resolvedSeasonYear, resolvedSeasonEndYear) = seasonYearRangeFor(tmdbSeasonForYear)
        if (resolvedSeasonYear == numbered.seasonYear && resolvedSeasonEndYear == numbered.seasonEndYear) {
            numbered
        } else {
            numbered.copy(seasonYear = resolvedSeasonYear, seasonEndYear = resolvedSeasonEndYear)
        }
    }

    private fun yearOf(date: String?): Int? = date?.take(4)?.toIntOrNull()

    /**
     * The searched season and episode when they differ from the caller's numbering (e.g. a native
     * anime catalog entry whose second season starts at S1E1); null when they match or for movies.
     */
    internal fun searchedEpisode(
        series: Boolean,
        callerSeason: Int?,
        callerEpisode: Int?,
        request: UsenetSearchRequest,
    ): Pair<Int, Int>? {
        if (!series) return null
        val s = request.season ?: return null
        val e = request.episode ?: return null
        return if (s != callerSeason || e != callerEpisode) s to e else null
    }

    /**
     * Places an anime episode in each numbering its releases use: the TVDB season and episode
     * (scene releases, ID searches), the episode within the entry and the one counted from the
     * show's start (fansub releases). [native] requests number within the entry, others by season.
     */
    private suspend fun animeNumbering(
        request: UsenetSearchRequest,
        ids: ResolvedMediaIds,
        native: Boolean,
        entryName: String?,
    ): UsenetSearchRequest {
        val episode = request.episode ?: return request
        val tmdb = request.tmdbId?.toIntOrNull()
        val counts = tmdb?.let { quietly { TmdbService.fetchSeasonEpisodeCounts(it) } }
        val entryEpisode: Int?
        val seasonEpisode: Pair<Int, Int>?
        val tmdbEpisode: Pair<Int, Int>?
        if (native) {
            entryEpisode = episode
            tmdbEpisode = ids.tmdbSeason?.let { it to episode + (ids.tmdbEpisodeOffset ?: 0) }
            seasonEpisode = ids.tvdbSeason?.let { it to episode + (ids.tvdbEpisodeOffset ?: 0) }
                ?: tmdbEpisode
                // No season known: the entry is taken to be the whole show, placed in TMDB's seasons.
                ?: counts?.let { seasonOf(episode, it) }
        } else {
            val season = request.season ?: return request
            seasonEpisode = season to episode
            tmdbEpisode = null
            entryEpisode = when (season) {
                ids.tvdbSeason -> episode - (ids.tvdbEpisodeOffset ?: 0)
                ids.tmdbSeason -> episode - (ids.tmdbEpisodeOffset ?: 0)
                else -> null
            }?.takeIf { it >= 1 }
        }
        val startsShow = animeEntryStartsShow(ids.tvdbSeason, ids.tmdbSeason, ids.tvdbEpisodeOffset, ids.tmdbEpisodeOffset)
        val absolute = animeAbsoluteEpisode(native, startsShow, entryEpisode, tmdbEpisode ?: seasonEpisode, counts)
        val showNames = listOfNotNull(request.title, request.originalTitle) + request.otherTitles.orEmpty()
        val kitsuNames = ids.kitsu?.let { quietly { KitsuService.fetchTitles(it) } }.orEmpty()
        // An entry named like the show cannot tell its own count from the show's, unless they agree.
        val entryTitles = (listOfNotNull(entryName) + kitsuNames).distinctBy { it.lowercase(Locale.ROOT) }
            .filter { name -> entryEpisode == absolute || showNames.none { it.equals(name, ignoreCase = true) } }
        val others = listOfNotNull(
            tmdbEpisode,
            absolute?.let { 1 to it },
        ).filter { it != seasonEpisode }.distinct()
        return request.copy(
            season = seasonEpisode?.first,
            episode = seasonEpisode?.second,
            anime = UsenetAnimeNumbering(
                entryEpisode = entryEpisode,
                absoluteEpisode = absolute,
                entryTitles = entryTitles,
                otherCoordinates = others,
            ),
        )
    }

    /** A lookup the search can do without: its failure leaves the field unknown. */
    private suspend fun <T> quietly(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** The title's id from an episode id: tt123:1:2 is tt123, tmdb:10:1:2 is tmdb:10, kitsu:7:5 is kitsu:7. */
    private fun parentContentId(videoId: String): String {
        val parts = videoId.split(':')
        return when {
            videoId.startsWith("tmdb:") || videoId.startsWith("tvdb:") -> parts.take(2).joinToString(":")
            videoId.isAnimeNativeId() -> videoId.nativeAnimeBase()
            else -> parts.first()
        }
    }

    private fun UsenetRelease.toStream(
        config: UsenetSourceConfiguration,
        series: Boolean,
        subject: UsenetStreamFormat.Subject,
        searched: Pair<Int, Int>? = null,
    ): StreamItem {
        val raw = StreamItem(
            name = "Usenet",
            title = title,
            addonName = GROUP_NAME,
            addonId = GROUP_ID,
            streamType = "usenet",
            audioLanguages = audioLanguages.toList(),
            behaviorHints = StreamBehaviorHints(
                bingeGroup = bingeGroup(title, series),
                videoSize = size.takeIf { it > 0 },
                filename = title,
            ),
            nzbUrl = nzbUrl,
            usenetAlternates = alternates,
            usenetPassword = password,
            usenetSeason = searched?.first,
            usenetEpisode = searched?.second,
            usenetIndexer = indexerName.takeIf { it.isNotBlank() },
            usenetPublishedAt = publishedAt.takeIf { it > 0 },
        )
        return UsenetStreamFormat.format(
            raw,
            subject,
            indexerName,
            publishedAt,
            config.showReleaseNames,
            kept = UsenetSettingsRepository.engine.cacheNzb && UsenetKeptNzbs.isKept(nzbUrl),
        )
    }

    /** One upload's episodes share a binge group, so the next episode plays from the same upload. */
    fun bingeGroup(title: String?, series: Boolean = true): String? {
        val name = title?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        if (!series) return "$GROUP_NAME|$name"
        val upload = NewznabProtocol.episodeTemplate(name)?.first
            ?: name.takeIf { NewznabProtocol.packSeasons(it).isNotEmpty() } ?: return null
        return "$GROUP_NAME|$upload"
    }

    private const val NAMESAKE_LOOKUP_TIMEOUT_MS = 3_000L
    /** How many of a series' namesakes, the best known first, have their episode looked up. */
    private const val MAX_NAMESAKE_EPISODES = 3
    /** How long a series' metadata waits for its namesakes' episodes. */
    private const val NAMESAKE_EPISODE_WAIT_MS = 1_500L

    /** Episode [season]x[episode] of series [tmdbId]; null when it has none or TMDB did not answer. */
    private suspend fun episodeFacts(tmdbId: Int, season: Int, episode: Int): UsenetEpisodeFacts? =
        quietly { TmdbService.fetchSeasonEpisodeAirFacts(tmdbId, season) }
            ?.firstOrNull { it.number == episode }?.let { found ->
                val aired = found.airDate?.let { day ->
                    runCatching {
                        java.time.LocalDate.parse(day).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
                    }.getOrNull()
                }
                UsenetEpisodeFacts(aired, found.name)
            }
    private val YEAR = Regex("(19|20)\\d{2}")
}
