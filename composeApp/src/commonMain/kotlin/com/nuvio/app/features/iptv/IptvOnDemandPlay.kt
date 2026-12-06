package com.nuvio.app.features.iptv

import com.nuvio.app.core.deeplink.buildMetaDeepLinkUrl
import com.nuvio.app.core.deeplink.handleAppUrl
import com.nuvio.app.features.remote.RemoteEpisodePlay
import com.nuvio.app.features.remote.RemotePlayMode
import com.nuvio.app.features.remote.RemotePlayerHub
import com.nuvio.app.features.tmdb.TmdbService
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * fork:live-tv-on-demand - the TMDB look-up (remembered for the session, misses too) and the hand-off to the app's
 * own player: the same path as a title's page, from the start, with the source the viewer's add-ons pick.
 */
object IptvOnDemand {
    private val none = IptvOnDemandTarget("", "", "", null, null, null, null)
    private const val MAX_SEASONS = 30
    private val found = ConcurrentHashMap<String, IptvOnDemandTarget>()

    private fun key(q: IptvOnDemandQuery) = "${if (q.film) "m" else "s"}:${IptvDecide.normalise(q.title)}:${q.year ?: ""}:${q.season ?: ""}:${q.episode ?: ""}"

    /** What is already known for [entry], without a request. */
    fun peek(entry: IptvEpgEntry, filmHint: Boolean = false): IptvOnDemandTarget? =
        IptvOnDemandRules.query(entry, filmHint)?.let { found[key(it)] }?.takeIf { it !== none }

    /** Looks [entry] up on TMDB; null when nothing matches closely enough. */
    suspend fun find(entry: IptvEpgEntry, filmHint: Boolean = false): IptvOnDemandTarget? {
        val q = IptvOnDemandRules.query(entry, filmHint) ?: return null
        val k = key(q)
        found[k]?.let { return it.takeIf { t -> t !== none } }
        val target = try {
            withContext(Dispatchers.Default) { lookUp(q) }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            return null // not remembered: the next look may have a connection
        }
        found[k] = target ?: none
        return target
    }

    private fun resultYear(r: com.nuvio.app.features.tmdb.TmdbSearchResult, movie: Boolean): Int? =
        (if (movie) r.releaseDate else r.firstAirDate)?.take(4)?.toIntOrNull()

    private fun pickBest(
        results: List<com.nuvio.app.features.tmdb.TmdbSearchResult>,
        wanted: String,
        movie: Boolean,
        year: Int?,
        allowLocalizedFallback: Boolean = false,
    ): com.nuvio.app.features.tmdb.TmdbSearchResult? {
        val wantedCompact = wanted.replace(" ", "")
        fun matchesTitle(r: com.nuvio.app.features.tmdb.TmdbSearchResult): Boolean {
            val candidates = if (movie) listOfNotNull(r.title, r.originalTitle) else listOfNotNull(r.name, r.originalName)
            return candidates.any { raw ->
                val norm = IptvDecide.normalise(raw)
                norm == wanted || norm.replace(" ", "") == wantedCompact
            }
        }
        val exact = results.filter(::matchesTitle)
        val pool = when {
            exact.isNotEmpty() -> exact
            // TMDB indexes localized titles (e.g. "La mummia - Il ritorno" -> "The Mummy Returns")
            // and returns the English title; trust top popular movie hits when searching a known film.
            movie && (year != null || allowLocalizedFallback) -> results.take(3).filter { it.voteCount >= 5 || it.popularity >= 1.5 }.ifEmpty { results.take(1) }
            else -> emptyList()
        }
        if (pool.isEmpty()) return null
        return pool.sortedWith(
            compareBy<com.nuvio.app.features.tmdb.TmdbSearchResult> { r ->
                val ry = resultYear(r, movie)
                when {
                    year == null || ry == null -> 1
                    ry == year -> 0
                    kotlin.math.abs(ry - year) == 1 -> 1
                    else -> 2
                }
            }.thenByDescending { it.popularity }.thenByDescending { it.voteCount },
        ).firstOrNull()
    }

    private suspend fun searchMovie(
        title: String,
        wanted: String,
        year: Int?,
        allowLocalizedFallback: Boolean,
    ): com.nuvio.app.features.tmdb.TmdbSearchResult? {
        val primary = TmdbService.searchTitles(title, mediaType = "movie", year = year)
        pickBest(primary, wanted, movie = true, year = year, allowLocalizedFallback = allowLocalizedFallback)?.let { return it }
        if (year != null) {
            val fallback = TmdbService.searchTitles(title, mediaType = "movie", year = null)
            pickBest(fallback, wanted, movie = true, year = year, allowLocalizedFallback = allowLocalizedFallback)?.let { return it }
        }
        return null
    }

    private suspend fun lookUp(q: IptvOnDemandQuery): IptvOnDemandTarget? {
        val wanted = IptvDecide.normalise(q.title)
        var resolvedMovie = q.film
        var best = if (q.film) {
            searchMovie(q.title, wanted, q.year, allowLocalizedFallback = true)
        } else {
            val tvResults = TmdbService.searchTitles(q.title, mediaType = "tv")
            pickBest(tvResults, wanted, movie = false, year = q.year)
        }
        // Guides on movie channels often omit the Film category; fall back to TMDB movie when no TV match exists.
        if (best == null && !q.film && q.season == null && q.episode == null) {
            val movieHit = searchMovie(q.title, wanted, q.year, allowLocalizedFallback = false)
            if (movieHit != null) {
                best = movieHit
                resolvedMovie = true
            }
        }
        best ?: return null
        val imdb = TmdbService.tmdbToImdb(best.id, if (resolvedMovie) "movie" else "tv") ?: return null
        // No numbers in the guide: find the episode by the name its description starts with.
        var season = if (resolvedMovie) null else q.season
        var episode = if (resolvedMovie) null else q.episode
        if (!resolvedMovie && season == null && !q.desc.isNullOrBlank()) {
            val seasons = TmdbService.fetchSeasonEpisodeCounts(best.id).orEmpty().take(MAX_SEASONS).mapNotNull { count ->
                TmdbService.fetchSeasonEpisodeNames(best.id, count.season)?.let { count.season to it }
            }
            IptvOnDemandRules.episodeByName(q.desc, seasons)?.let { (s, e) ->
                season = s
                episode = e
            }
        }
        return IptvOnDemandTarget(
            type = if (resolvedMovie) "movie" else "series",
            imdbId = imdb,
            name = (if (resolvedMovie) best.title else best.name) ?: q.title,
            season = season,
            episode = episode,
            poster = best.posterPath?.takeIf { it.isNotBlank() }?.let { "https://image.tmdb.org/t/p/w342$it" },
            backdrop = best.backdropPath?.takeIf { it.isNotBlank() }?.let { "https://image.tmdb.org/t/p/w780$it" },
        )
    }

    /** Plays it from the start through the add-ons, or opens the series' page to pick the episode. */
    fun play(target: IptvOnDemandTarget) {
        // The viewer chose a programme, not a release: the add-ons' source is picked without asking.
        com.nuvio.app.features.streams.StreamAutoPlayOverride.arm(target.videoId)
        if (!target.playable) {
            handleAppUrl(buildMetaDeepLinkUrl(target.type, target.imdbId))
            return
        }
        RemotePlayerHub.playEpisode(
            RemoteEpisodePlay(
                type = target.type,
                videoId = target.videoId,
                parentMetaId = target.imdbId,
                parentMetaType = target.type,
                title = target.name,
                logo = null,
                poster = target.poster,
                background = target.backdrop,
                seasonNumber = target.season,
                episodeNumber = target.episode,
                episodeTitle = null,
                episodeThumbnail = null,
                pauseDescription = null,
                resumePositionMs = null,
                mode = RemotePlayMode.FromStart,
            ),
        )
    }
}
