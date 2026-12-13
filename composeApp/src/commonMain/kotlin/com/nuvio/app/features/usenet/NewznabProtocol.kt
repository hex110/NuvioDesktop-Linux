// Ported from NuvioTV PR 4679 (built-in Usenet, haaihond/NuvioTV usenet @ e0255815).
// Changes: OkHttp UsenetUrl is UsenetUrl; the TV ranking-engine branch of arrange() is left out
// (this app orders the source list with its own stream scoring).
package com.nuvio.app.features.usenet

import java.io.StringReader
import java.text.Normalizer
import java.time.ZonedDateTime
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.Serializable
import org.w3c.dom.Element
import org.xml.sax.InputSource

data class UsenetSearchRequest(
    val imdbId: String? = null,
    val tmdbId: String? = null,
    val tvdbId: String? = null,
    val title: String? = null,
    /** Set when it differs from [title]: releases of foreign titles are often posted under it. */
    val originalTitle: String? = null,
    /** A title's alternative names, which title searches may ask under; null when unknown. */
    val otherTitles: List<String>? = null,
    /** A movie's translated titles: they only tell which ID results are named after it, and are never asked. */
    val translatedTitles: List<String> = emptyList(),
    val year: Int? = null,
    /** A series' searched season's first air year, optional end year (for multi-year seasons), and the year it last aired. */
    val seasonYear: Int? = null,
    val seasonEndYear: Int? = null,
    val lastYear: Int? = null,
    /** A series' origin countries (US, GB), which some release names give, as in The.Office.US. */
    val countries: Set<String> = emptySet(),
    /** Other series of its name; null when unknown. */
    val namesakes: List<UsenetNamesake>? = null,
    /** A series' vote count, which a namesake's is weighed against. */
    val votes: Int? = null,
    /** The searched episode's air day and name; looked up only when a namesake has that episode too. */
    val episodeFacts: UsenetEpisodeFacts? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val series: Boolean = false,
    /** The name a title search asks with, when it is not [title]: one of the other names. */
    val queryTitle: String? = null,
    /** Asks a series title search for "Title 05", the way anime releases number episodes, not by S/E. */
    val absoluteQuery: Int? = null,
    /** Set for anime: the other ways its releases number the episode. */
    val anime: UsenetAnimeNumbering? = null,
)

/**
 * Another series of a series' name: its first air year, origin countries and vote count, and its
 * episode of the searched number when it has one.
 */
data class UsenetNamesake(val year: Int?, val countries: Set<String> = emptySet(), val votes: Int = 0,
    val episode: UsenetEpisodeFacts? = null)

/** An episode's air day, as the millisecond it starts at (UTC), and its name; each null when unknown. */
data class UsenetEpisodeFacts(val aired: Long? = null, val name: String? = null)

/**
 * [this] without what only judges the names of the releases a search found: a season's and last
 * air year, origin countries, namesakes and votes. Each comes from a TMDB lookup that can time out
 * (and is not cached when it does), so the same search could carry them one time and not the next.
 * What an indexer is asked, and what its answer is cached and shared under, is this; the full
 * request's judgement runs on the answer afterwards ([NewznabProtocol.seriesResultsOf] and
 * [NewznabProtocol.withoutNamesakeReleases] in BuiltInUsenet's formatting).
 */
internal fun UsenetSearchRequest.searchIdentity(): UsenetSearchRequest =
    copy(seasonYear = null, seasonEndYear = null, lastYear = null, countries = emptySet(), namesakes = null, votes = null)

/**
 * How anime releases may number one episode. Fansub groups name the entry the user opened
 * ("Jujutsu Kaisen 2nd Season - 05", counted from that entry's first episode) or the whole show
 * ("Jujutsu Kaisen - 29", counted from the show's first episode), and scene groups use the
 * TVDB season and episode the request already carries ([UsenetSearchRequest.season]).
 */
data class UsenetAnimeNumbering(
    /** The episode within the anime entry (a Kitsu or MyAnimeList entry is one season or cour). */
    val entryEpisode: Int? = null,
    /** The episode counted from the show's first one. */
    val absoluteEpisode: Int? = null,
    /** The entry's own names (Kitsu's English, romaji and short titles), which number by [entryEpisode]. */
    val entryTitles: List<String> = emptyList(),
    /** Other season and episode pairs naming the same episode (TMDB's numbering where TVDB's differs). */
    val otherCoordinates: List<Pair<Int, Int>> = emptyList(),
) {
    /** The entry is the show's start, so its episode numbers count from the show's first episode. */
    val countsFromStart: Boolean get() = entryEpisode != null && entryEpisode == absoluteEpisode
}

@Serializable
data class NewznabCapabilities(
    val movieParams: Set<String> = setOf("imdbid"),
    val tvParams: Set<String> = setOf("imdbid", "season", "ep"),
    val searchAvailable: Boolean = true,
    val limit: Int = 100
)

data class UsenetRelease(
    val title: String,
    val nzbUrl: String,
    val size: Long = 0,
    val publishedAt: Long = 0,
    val indexerId: String = "",
    val indexerName: String = "",
    val passworded: Boolean = false,
    /**
     * Other uploads of this release that "Show each release once" hid (their NZB links, best
     * first): the engine opens the next one when this upload turns out incomplete.
     */
    val alternates: List<String> = emptyList(),
    /** The archive password the release's name carried ("Name{{password}}"), taken out of [title]. */
    val password: String? = null,
    /** The audio languages the indexer reports, as language codes; empty when it reports none. */
    val audioLanguages: Set<String> = emptySet(),
    /** The catalog ids the indexer files the release under; null when it gives none, or several. */
    val imdbId: Long? = null,
    val tmdbId: Long? = null,
    val tvdbId: Long? = null,
) {
    // Read from the title once: filtering and sorting read these thousands of times per search.
    val resolution: Int = RESOLUTION.find(title)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] }.toInt() }
        ?: if (FOUR_K.containsMatchIn(title)) 2160 else 0
    val lowQuality: Boolean = LOW_QUALITY.containsMatchIn(title)
    /** The seasons of a whole-season release (S01, Season 2, S01-S03); empty for an episode or a movie. */
    val packSeasons: List<Int> = NewznabProtocol.packSeasons(title)

    /**
     * The size of one episode of a season pack, given each season's episode count; the release size
     * otherwise, and when a season of the pack has no count. Only filters and sorting use it: the
     * real size is known after the NZB is read.
     */
    fun episodeSize(seasonEpisodes: Map<Int, Int>?): Long {
        if (packSeasons.isEmpty() || seasonEpisodes == null || size <= 0) return size
        val episodes = packSeasons.sumOf { seasonEpisodes[it]?.takeIf { count -> count > 0 } ?: return size }
        return size / episodes
    }
    /** A whole Blu-ray or DVD (disc folder or ISO): the feature is one clip among many, not one video. */
    val fullDisc: Boolean = FULL_DISC.containsMatchIn(title) && !NOT_DISC.containsMatchIn(title)
    /** A whole Blu-ray's label on its result; null for anything else, DVDs among them. */
    val blurayLabel: String? = if (!fullDisc || DVD.containsMatchIn(title)) null else {
        val uhd = resolution >= 2160 || UHD.containsMatchIn(title)
        (if (uhd) "UHD BLU-RAY" else "BLU-RAY") + if (ISO.containsMatchIn(title)) " ISO" else ""
    }

    private companion object {
        // The rarer ones need their p or i: a bare 240 is more often an episode number.
        val RESOLUTION = Regex("(?i)(?<!\\d)(?:(2160|1080|720|480|360)p?|(1440|576|240|144)[pi])(?!\\d)")
        val FOUR_K = Regex("(?i)\\b4k\\b")
        val LOW_QUALITY = Regex("(?i)(?:^|[ ._-])(?:cam|hdcam|telesync|telecine|hdts|ts|tc|scr|dvdscr)(?:$|[ ._-])")
        val FULL_DISC = Regex("(?i)(?:^|[ ._(\\[-])(?:complete[ ._-]+(?:uhd[ ._-]+)?(?:blu-?ray|bd|dvd|mpeg)|bd(?:25|50|66|100)|bdmv|dvd[59]|iso)(?:$|[ ._)\\]-])")
        // Remuxes, encodes and rips of a disc are single videos, even when named after it.
        val DVD = Regex("(?i)(?:^|[ ._(\\[-])(?:dvd[59r]?|complete[ ._-]+dvd)(?:$|[ ._)\\]-])")
        val ISO = Regex("(?i)(?:^|[ ._(\\[-])iso(?:$|[ ._)\\]-])")
        val UHD = Regex("(?i)(?:^|[ ._(\\[-])uhd(?:$|[ ._)\\]-])")
        val NOT_DISC = Regex("(?i)(?:^|[ ._-])(?:remux|[xh][ .]?26[45]|av1|re-?encode|[a-z]*rip|web-?dl)(?:$|[ ._-])")
    }
}

/** [items] counts the page's items, usable or not; [total] is null when the indexer reports none. */
data class NewznabPage(val releases: List<UsenetRelease>, val total: Int? = null, val items: Int = releases.size)

/** Protocol functions are independent of Android and never include credentials in errors. */
object NewznabProtocol {
    fun apiUrl(indexer: UsenetIndexer, action: String): UsenetUrl.Builder = indexer.endpoint.toUsenetUrl()
        .newBuilder().setQueryParameter("apikey", indexer.apiKey)
        .setQueryParameter("t", action).setQueryParameter("o", "xml")

    /** [wholeSeason] drops the episode from an ID search so one request covers a season. */
    fun searchUrl(indexer: UsenetIndexer, request: UsenetSearchRequest,
        caps: NewznabCapabilities, offset: Int = 0, wholeSeason: Boolean = false,
        /** Ask by title even where the indexer takes an ID (Title and Both search modes). */
        byTitle: Boolean = false): UsenetUrl? {
        val params = if (request.series) caps.tvParams else caps.movieParams
        val builder = apiUrl(indexer, if (request.series) "tvsearch" else "movie")
        val absolute = request.absoluteQuery?.takeIf { request.series && it > 0 }
        // "Title 05" is a text search for one episode: there is no season pack of it, nor an ID form.
        if (absolute != null && (wholeSeason || !byTitle)) return null
        val idParam = when {
            byTitle -> null
            request.series && !("season" in params && "ep" in params) -> null
            request.imdbId != null && "imdbid" in params -> "imdbid" to request.imdbId.removePrefix("tt")
            // TVDB is the TV identifier Newznab indexers support most widely.
            request.series && request.tvdbId != null && "tvdbid" in params -> "tvdbid" to request.tvdbId
            request.tmdbId != null && "tmdbid" in params -> "tmdbid" to request.tmdbId
            else -> null
        }
        // A season search is for packs: series only. By title it asks for "Title S07", which every
        // episode of the season shares, as AIOStreams does alongside "Title S07E05".
        if (wholeSeason && !request.series) return null
        if (idParam != null) {
            builder.setQueryParameter(idParam.first, idParam.second)
        } else {
            // Query the way release names are spelled: "Amélie" and "Marvel's" are posted as Amelie and Marvels.
            val title = (request.queryTitle ?: request.title)?.let { releaseSpelling(it).replace(NON_WORD, " ").trim() }
                ?.takeIf { it.isNotBlank() } ?: return null
            if ("q" !in params) {
                if (!caps.searchAvailable) return null
                builder.setQueryParameter("t", "search")
            }
            val query = if (request.series) {
                title + when {
                    absolute != null -> " %02d".format(Locale.ROOT, absolute)
                    request.season == null || request.episode == null -> ""
                    wholeSeason -> " S%02d".format(Locale.ROOT, request.season)
                    else -> " S%02dE%02d".format(Locale.ROOT, request.season, request.episode)
                }
            } else title
            builder.setQueryParameter("q", query)
            if (!request.series && request.year != null && "year" in params) {
                builder.setQueryParameter("year", request.year.toString())
            }
        }
        if (request.series && absolute == null) {
            // Never turn an episode lookup into an unbounded whole-series ID lookup.
            if (request.season == null || request.episode == null) return null
            if (idParam != null && !("season" in params && "ep" in params)) return null
            if ("season" in params) builder.setQueryParameter("season", request.season.toString())
            if ("ep" in params && !wholeSeason) builder.setQueryParameter("ep", request.episode.toString())
        }
        // Extended answers carry the languages and catalog ids some indexers leave out of plain ones.
        return builder.setQueryParameter("extended", "1")
            .setQueryParameter("cat", if (request.series) "5000" else "2000")
            .setQueryParameter("limit", caps.limit.coerceIn(1, 100).toString())
            .setQueryParameter("offset", offset.toString()).build()
    }

    /** Whether [url] names the content by id rather than by title. */
    fun isIdSearch(url: UsenetUrl) = ID_PARAMS.any { url.queryParameter(it) != null }

    private val ID_PARAMS = listOf("imdbid", "tvdbid", "tmdbid")

    fun capabilities(xml: String): NewznabCapabilities {
        val root = document(xml)
        require(root.localName == "caps") { "Invalid indexer capabilities response" }
        fun params(tag: String): Set<String> {
            val element = root.getElementsByTagName(tag).item(0) as? Element ?: return emptySet()
            if (element.getAttribute("available") != "yes") return emptySet()
            return element.getAttribute("supportedParams").split(',').map { it.trim().lowercase() }.toSet()
        }
        val limits = root.getElementsByTagName("limits").item(0) as? Element
        val search = root.getElementsByTagName("search").item(0) as? Element
        return NewznabCapabilities(params("movie-search"), params("tv-search"),
            search?.getAttribute("available") == "yes",
            limits?.getAttribute("max")?.toIntOrNull()?.coerceIn(1, 100) ?: 100)
    }

    fun releases(xml: String, indexer: UsenetIndexer): NewznabPage {
        val root = document(xml)
        require(root.localName == "rss") { "Invalid indexer search response" }
        val items = root.getElementsByTagName("item")
        val results = (0 until items.length).mapNotNull { i ->
            val item = items.item(i) as Element
            fun text(tag: String) = item.getElementsByTagName(tag).item(0)?.textContent?.trim().orEmpty()
            val attrs = item.getElementsByTagNameNS("*", "attr")
            // An attribute can repeat, once per language or category.
            val repeated = (0 until attrs.length).map { attrs.item(it) as Element }
                .groupBy({ it.getAttribute("name").lowercase(Locale.ROOT) }, { it.getAttribute("value") })
            val attributes = repeated.mapValues { it.value.last() }
            fun catalogId(key: String): Long? =
                (repeated[key].orEmpty() + repeated["${key}id"].orEmpty())
                    .mapNotNull { value -> value.trim().removePrefix("tt").toLongOrNull()?.takeIf { it > 0 } }
                    .distinct().singleOrNull()
            val enclosures = item.getElementsByTagName("enclosure")
            val enclosure = (0 until enclosures.length).map { enclosures.item(it) as Element }
                .firstOrNull { it.getAttribute("type").contains("nzb", ignoreCase = true) }
            val download = enclosure?.getAttribute("url")?.takeIf { it.isNotBlank() }
                ?: text("link").takeIf { it.isNotBlank() && enclosures.length == 0 } ?: return@mapNotNull null
            val url = indexer.endpoint.toUsenetUrl().resolve(download) ?: return@mapNotNull null
            val (title, namePassword) = usenetNamePassword(text("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null)
            if (title.isBlank()) return@mapNotNull null
            val published = listOfNotNull(attributes["usenetdate"], text("pubDate")).firstNotNullOfOrNull { date ->
                runCatching { ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
                    ?: runCatching { Instant.parse(date).toEpochMilli() }.getOrNull()
                    ?: date.toLongOrNull()?.takeIf { it > 0 && it < Long.MAX_VALUE / 1000 }?.let {
                        if (it < 100000000000L) it * 1000 else it
                    }
            } ?: 0
            UsenetRelease(title, url.toString(),
                (attributes["size"]?.toLongOrNull() ?: enclosure?.getAttribute("length")?.toLongOrNull() ?: 0).coerceAtLeast(0),
                published, indexer.id, indexer.name, attributes["password"]?.lowercase() in setOf("1", "2", "true", "yes"),
                password = namePassword, audioLanguages = NewznabLanguages.parse(repeated["language"].orEmpty()),
                imdbId = catalogId("imdb"), tmdbId = catalogId("tmdb"), tvdbId = catalogId("tvdb"))
        }
        val response = root.getElementsByTagNameNS("*", "response").item(0) as? Element
        return NewznabPage(results, response?.getAttribute("total")?.toIntOrNull(), items.length)
    }

    /**
     * Whether [release] names only years more than one from [year]. Festival and release years
     * often differ by one, and so do the years releases carry. Year-like [titleWords]
     * (Blade Runner 2049, 1917) are not release years.
     */
    private fun contradictsYear(release: String, year: Int, titleWords: Collection<String>): Boolean {
        val years = RELEASE_YEAR.findAll(release).map { it.groupValues[1] }.toList()
        return years.none { it.toInt() in year - 1..year + 1 } && years.any { it !in titleWords }
    }

    /**
     * Aggregators may fall back to text search. Reject contradictory filename metadata.
     * [requireNumbering] rejects unnumbered series releases, which only an episode search vouches for.
     */
    fun matches(release: UsenetRelease, request: UsenetSearchRequest, idSearch: Boolean,
        requireNumbering: Boolean = false): Boolean {
        request.anime?.takeIf { request.series }?.let { return matchesAnime(release, request, it, idSearch, requireNumbering) }
        // Umlauts are posted both ways: König as Koenig or Konig.
        val titles = listOfNotNull(request.title, request.originalTitle, request.queryTitle)
            .flatMap { listOf(words(it), words(it, umlauts = false)) }
            .filter { it.isNotEmpty() }.distinct().map { it.split(' ') }
        if (!idSearch) {
            val name = words(release.title).split(' ')
            val title = titles.firstOrNull { isNamedAs(name, it, request.series) } ?: return false
            if (!request.series && request.year != null && contradictsYear(release.title, request.year, title)) return false
        } else if (!request.series && request.year != null &&
            // Indexers mis-tag IDs too: a 2011 sequel filed under the 2001 film. The name's year decides.
            contradictsYear(release.title, request.year, titles.flatten())) return false
        if (request.series) {
            val episodes = EPISODES.flatMap { it.findAll(release.title).toList() }
            if (episodes.isNotEmpty()) return episodes.any {
                it.groupValues[1].toInt() == request.season && request.episode != null &&
                    names(request.episode, it, release.title)
            }
            // A pack's seasons, ranges spanned (S01-S10 holds S05), as its size per episode counts them.
            val seasons = release.packSeasons
            if (seasons.isNotEmpty()) return request.season in seasons
            // Obfuscated ID-matched releases rely on the engine's file selection.
            return idSearch && !requireNumbering
        }
        return true
    }

    /**
     * The title searches for [request], its own first. Anime is also asked the ways fansub groups
     * name releases: "Title 05" by the show's count under the show's names (the romaji one among
     * them), by the entry's count under the entry's names, and S/E under the show's first other name.
     * Other titles are asked under one name; [fallbackTitleRequests] are their other names.
     */
    fun titleRequests(request: UsenetSearchRequest): List<UsenetSearchRequest> {
        val anime = request.anime?.takeIf { request.series } ?: return listOf(request)
        val own = request.title?.let(::searchName)?.lowercase(Locale.ROOT)
        val show = searchNames(listOfNotNull(request.title, request.originalTitle) + request.otherTitles.orEmpty())
            .take(MAX_ANIME_SHOW_NAMES)
        val entry = searchNames(anime.entryTitles).filter { name -> show.none { it.equals(name, ignoreCase = true) } }
            .take(MAX_ANIME_ENTRY_NAMES)
        val asked = mutableListOf(request)
        fun ask(name: String, absolute: Int?) {
            asked += request.copy(queryTitle = name.takeIf { it.lowercase(Locale.ROOT) != own }, absoluteQuery = absolute)
        }
        anime.absoluteEpisode?.let { number -> show.forEach { ask(it, number) } }
        show.firstOrNull { it.lowercase(Locale.ROOT) != own }?.let { ask(it, null) }
        anime.entryEpisode?.let { number -> entry.forEach { ask(it, number) } }
        return asked.distinctBy { (it.queryTitle ?: it.title)?.let(::searchName)?.lowercase(Locale.ROOT) to it.absoluteQuery }
    }

    /** A title search under each of the other names of [request], for when its own title found nothing. */
    fun fallbackTitleRequests(request: UsenetSearchRequest): List<UsenetSearchRequest> {
        if (request.anime != null && request.series) return emptyList()
        val own = request.title?.let(::searchName)?.lowercase(Locale.ROOT)
        return searchNames(listOfNotNull(request.originalTitle) + request.otherTitles.orEmpty())
            .filter { it.lowercase(Locale.ROOT) != own }.take(MAX_FALLBACK_NAMES)
            .map { request.copy(queryTitle = it) }
    }

    /** A name as it is asked: spelled the way releases are, one space between words. */
    private fun searchName(name: String) = releaseSpelling(name).replace(NON_WORD, " ").trim()

    /** [names] that releases can carry (Latin letters), each once. */
    private fun searchNames(names: List<String>): List<String> =
        names.filter { hasLatinLetter(it) }.map(::searchName).filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }

    /**
     * [matches] for anime. A release passes when a name of the show or of the entry is followed by
     * the episode's number in one of the forms its groups use:
     * - S02E05 (scene): the request's season and episode, or one of its other pairs;
     * - "S2 - 05" or "Season 2 - 05": the same, as fansub groups write it;
     * - "- 05" right after a name: the entry's count after the entry's names, the show's count
     *   after the show's names (and the entry's too where the entry starts the show);
     * - "(01-12)" or "Batch" after a name: a batch holding the episode;
     * - a season pack of the request's season.
     * An ID search vouches for the title, so there a "- 05" counts wherever it stands.
     */
    private fun matchesAnime(release: UsenetRelease, request: UsenetSearchRequest, anime: UsenetAnimeNumbering,
        idSearch: Boolean, requireNumbering: Boolean): Boolean {
        val name = words(release.title).split(' ')
        val pairs = listOfNotNull(request.season?.let { season -> request.episode?.let { season to it } }) +
            anime.otherCoordinates
        val showNumbers = setOfNotNull(anime.absoluteEpisode, anime.entryEpisode?.takeIf { anime.countsFromStart })
        val entryNumbers = setOfNotNull(anime.entryEpisode)
        val showNames = listOfNotNull(request.title, request.originalTitle, request.queryTitle) + request.otherTitles.orEmpty()
        val afterEntry = after(name, anime.entryTitles)
        val afterShow = after(name, showNames)
        if (!idSearch && afterEntry == null && afterShow == null) return false
        val episodes = EPISODES.flatMap { it.findAll(release.title).toList() }
        if (episodes.isNotEmpty()) return episodes.any { match ->
            pairs.any { (season, episode) -> match.groupValues[1].toInt() == season && names(episode, match, release.title) }
        }
        val batch = BATCH.containsMatchIn(release.title)
        val numbered = listOfNotNull(
            afterEntry?.let { numberedAfter(it, batch) }?.let { it to entryNumbers },
            afterShow?.let { numberedAfter(it, batch) }?.let { it to showNumbers },
        )
        if (numbered.isNotEmpty()) return numbered.any { (numbering, numbers) ->
            val (season, episodes) = numbering
            if (season != null) pairs.any { (s, e) -> s == season && e in episodes }
            else numbers.any { it in episodes }
        }
        val seasons = release.packSeasons
        if (seasons.isNotEmpty()) return request.season in seasons
        if (idSearch) DASH_NUMBER.find(release.title)?.let { dash ->
            return dash.groupValues[1].toInt() in showNumbers + entryNumbers
        }
        return idSearch && !requireNumbering
    }

    /**
     * The words of release [name] after the longest of [titles] it is named by, or null when it is
     * named by none. Before the name only a group tag or an article may come, as for any series;
     * right after it, the number, the year or a release tag.
     */
    private fun after(name: List<String>, titles: List<String>): List<String>? {
        val wordLists = titles.flatMap { listOf(words(it), words(it, umlauts = false)) }
            .filter { it.isNotEmpty() }.distinct().map { it.split(' ') }.sortedByDescending { it.size }
        for (title in wordLists) {
            for (i in 0..name.size - title.size) {
                if (name.subList(i, i + title.size) != title) continue
                val before = name.subList(0, i)
                if (!(title.size > 1 || before.isEmpty() || before.any { it !in ARTICLES })) continue
                val rest = name.subList(i + title.size, name.size)
                val next = rest.firstOrNull()
                if (next == null || next in RELEASE_TAGS || RELEASE_MARKER.matches(next) || EPISODE_NUMBER.matches(next)) {
                    return rest
                }
            }
        }
        return null
    }

    /**
     * The season (null when none is given) and the episodes the words after a name number:
     * "05", "05v2", "2023 05", "s2 05", "season 2 05", or in a [batch] "01 12".
     */
    private fun numberedAfter(rest: List<String>, batch: Boolean): Pair<Int?, IntRange>? {
        var i = 0
        if (rest.getOrNull(0)?.let(YEAR::matches) == true && rest.getOrNull(1)?.let(EPISODE_NUMBER::matches) == true) i = 1
        var season: Int? = null
        val word = rest.getOrNull(i) ?: return null
        SEASON_WORD.matchEntire(word)?.let { season = it.groupValues[1].toInt(); i += 1 }
        if (season == null && word == "season") {
            season = rest.getOrNull(i + 1)?.toIntOrNull() ?: return null
            i += 2
        }
        val first = rest.getOrNull(i)?.let(EPISODE_NUMBER::matchEntire)?.groupValues?.get(1)?.toInt() ?: return null
        val last = rest.getOrNull(i + 1)?.takeIf { batch }?.let(EPISODE_NUMBER::matchEntire)?.groupValues?.get(1)?.toInt()
            ?.takeIf { it > first }
        return season to (first..(last ?: first))
    }

    private const val MAX_ANIME_SHOW_NAMES = 2
    private const val MAX_ANIME_ENTRY_NAMES = 2
    private const val MAX_FALLBACK_NAMES = 2
    /** An episode number as anime releases write it: 05, 1089, or 05v2 for a corrected release. */
    private val EPISODE_NUMBER = Regex("(\\d{1,4})(?:v\\d)?")
    private val SEASON_WORD = Regex("s(\\d{1,2})")
    /** A batch: "(01-12)", "[01 ~ 24]" or the word. */
    private val BATCH = Regex("(?i)[\\[(]\\s*\\d{1,4}\\s*[-~]\\s*\\d{1,4}\\s*[])]|(?:^|[ ._\\[(])batch(?:$|[ ._\\])])")
    /** The fansub episode number: "Title - 05". */
    private val DASH_NUMBER = Regex("(?:^|[ ._])-[ ._]*(\\d{1,4})(?:v\\d)?(?=$|[ ._\\[(])")

    /**
     * The [releases] of a movie's ID search that are of [movie], by the year and the title their
     * names give. Indexers mis-tag IDs, sometimes with a film of the same year: The Ring (2002)
     * came back for The Two Towers (2002). Releases are named in many languages and shortened
     * (LOTR The Two Towers), so a release passes when most of its title's words are in the
     * movie's title or original title, or when its title holds most of the words of any of the
     * movie's names, translations among them (Der Herr der Ringe Die zwei Tuerme). Only the
     * movie's own titles count the first way: a short title would otherwise pass on one word of
     * a long translation (The Ring, In de ban van de ring). A name with no year (obfuscated) or
     * no title before it (1917) passes, and every name passes when the movie's names are unknown.
     */
    fun idResultsOf(movie: UsenetSearchRequest, releases: List<UsenetRelease>): List<UsenetRelease> {
        val ofYear = releases.filter { matches(it, movie, idSearch = true) }
        val others = movie.otherTitles ?: return ofYear
        val own = nameWords(listOfNotNull(movie.title, movie.originalTitle)).ifEmpty { return ofYear }
        val names = (own + nameWords(others + movie.translatedTitles)).distinct()
        return ofYear.filter { release ->
            val title = titleWords(release.title)
            title.isEmpty() || names.any { name -> title.count { it in name } * 2 > name.size } ||
                own.any { name -> title.count { it in name } * 2 > title.size }
        }
    }

    /**
     * The [releases] of a title search without those the indexer files under another title's IMDb,
     * TMDB or TVDB id (NuvioTV PR #5073): two films of one name and year, say. An id either side does
     * not know says nothing. An anime's later seasons often have IMDb and TMDB entries of their own,
     * so only its TVDB id, which covers the whole show, is compared.
     */
    fun withoutConflictingIds(request: UsenetSearchRequest, releases: List<UsenetRelease>): List<UsenetRelease> {
        val anime = request.anime != null
        val imdb = request.imdbId?.takeUnless { anime }?.removePrefix("tt")?.toLongOrNull()
        val tmdb = request.tmdbId?.takeUnless { anime }?.toLongOrNull()
        val tvdb = request.tvdbId?.toLongOrNull()
        fun conflicts(expected: Long?, reported: Long?) = expected != null && reported != null && expected != reported
        return releases.filterNot {
            conflicts(imdb, it.imdbId) || conflicts(tmdb, it.tmdbId) || conflicts(tvdb, it.tvdbId)
        }
    }

    /**
     * The [releases] of a series' episode that its name does not give to another series of its
     * name: by years none of which is within one of its first air year or its season's (any year
     * of its run when the season's is unknown), or, when another series of its name is known, by
     * another country's tag (The.Office.US). Indexers file both under either show, and searching
     * by title finds both. Every name passes when its year is unknown, and a pack of several
     * seasons keeps its years, which may be any of theirs.
     */
    fun seriesResultsOf(show: UsenetSearchRequest, releases: List<UsenetRelease>): List<UsenetRelease> {
        if (show.year == null) return releases
        val titles = seriesTitles(show)
        return releases.filter { seriesName(it, show, titles) != SeriesName.ANOTHER }
    }

    /**
     * Release groups name a newer series after an older one of its name with its year or country
     * next to its title, and leave the older one's names bare: Suits.2018.S01E02, The.Office.US.
     * So when [show] is the newer one, the [releases] named after it without its year or country
     * are the older one's. That holds only when the older series is by far the better known one:
     * groups post the names of a known reboot bare too (Battlestar.Galactica.S01E01.33,
     * Magnum.P.I.S01E01.I.Saw.the.Sun.Rise), so the older one needs [NAMESAKE_VOTE_RATIO] times
     * the votes of [show], and [MIN_NAMESAKE_VOTES] at least. The bare names are dropped only when
     * another of [releases] is named with its year or country, so this never empties the list,
     * and names not after its title (obfuscated ones) pass.
     */
    fun withoutNamesakeReleases(show: UsenetSearchRequest, releases: List<UsenetRelease>): List<UsenetRelease> {
        val year = show.year ?: return releases
        val votes = show.votes ?: return releases
        val newer = show.namesakes.orEmpty().any {
            it.year != null && it.year < year && it.votes >= MIN_NAMESAKE_VOTES && it.votes >= votes.toLong() * NAMESAKE_VOTE_RATIO
        }
        if (!newer) return releases
        val titles = seriesTitles(show)
        val names = releases.associate { it.nzbUrl to seriesName(it, show, titles) }
        if (names.values.none { it == SeriesName.OWN }) return releases
        return releases.filter { names[it.nzbUrl] != SeriesName.BARE }
    }

    /** Whether [name] is [title] as release names spell both: Marvel's Daredevil is Marvels Daredevil. */
    fun sameName(name: String?, title: String): Boolean =
        name != null && words(name).let { it.isNotEmpty() && it == words(title) }

    /** What a release name says of the series it is of. */
    private enum class SeriesName {
        /** Named after the series with its year or country next to its title. */
        OWN,
        /** Named after the series, with only a year after its episode number that fits it: kept, but no proof. */
        DATED,
        /** Named after the series, with no year or country. */
        BARE,
        /** Named with another series' year or country. */
        ANOTHER,
        /** Not named after the series (obfuscated, or another name), with no year or country against it. */
        UNKNOWN
    }

    /** A series' title and original title, as release names spell them. */
    private fun seriesTitles(show: UsenetSearchRequest): List<List<String>> =
        listOfNotNull(show.title, show.originalTitle)
            .flatMap { listOf(words(it), words(it, umlauts = false)) }
            .filter { it.isNotEmpty() }.distinct().map { it.split(' ') }

    /**
     * Reads the years and country tags a release name gives for its show: before its episode
     * number (Suits.2018.S01E02, Suits (2011) - S01E02, The.Office.US.S01E01), or right after it
     * (Suits.S01E02.2011.1080p); without one, before its first tag. A year right after the number
     * is often the year the episode aired, so it can tell another series but never names this
     * one. Words of the show's title (1923, This Is Us) are not years or countries, nor are a
     * date's year (Show.2024.05.12), which the episode aired, or a span of years
     * (S01-S09.2011-2019), which is no one year.
     */
    private fun seriesName(release: UsenetRelease, show: UsenetSearchRequest, titles: List<List<String>>): SeriesName {
        val name = words(release.title).split(' ').filter { it.isNotEmpty() }
        val own = titles.flatten().toSet()
        val marker = name.indexOfFirst { SERIES_EPISODE_MARKER.matches(it) || it == "season" }
        val head = if (marker >= 0) name.subList(0, marker)
            else name.takeWhile { it !in RELEASE_TAGS && !RESOLUTION_WORD.matches(it) }
        fun yearAt(i: Int): Int? {
            val word = name.getOrNull(i)?.takeIf { YEAR.matches(it) && it !in own } ?: return null
            val next = name.getOrNull(i + 1)
            if (next != null && YEAR.matches(next)) return null
            if (i > 0 && YEAR.matches(name[i - 1]) && name[i - 1] !in own) return null
            val date = next?.let { DAY_OR_MONTH.matches(it) } == true && name.getOrNull(i + 2)?.let { DAY_OR_MONTH.matches(it) } == true
            return if (date) null else word.toInt()
        }
        val titleYears = head.indices.mapNotNull(::yearAt)
        val years = titleYears.toMutableList()
        if (marker >= 0) {
            var next = marker
            while (next < name.size && SERIES_EPISODE_MARKER.matches(name[next])) next++
            yearAt(next)?.let { years += it }
        }
        val countries = head.filter { it !in own }.mapNotNull { COUNTRY_TAGS[it] }
        val first = show.year
        val fits = { year: Int ->
            when {
                first == null -> true
                show.seasonYear != null -> {
                    val end = maxOf(show.seasonYear, show.seasonEndYear ?: show.seasonYear)
                    kotlin.math.abs(year - first) <= 1 || year in (show.seasonYear - 1)..(end + 1)
                }
                else -> year >= first - 1 && show.lastYear.let { last -> last == null || year <= maxOf(last, first) + 1 }
            }
        }
        val countryOwn = countries.any { it in show.countries }
        val anotherYear = years.isNotEmpty() && years.none(fits) && release.packSeasons.size <= 1
        val anotherCountry = countries.isNotEmpty() && !countryOwn && show.countries.isNotEmpty() && !show.namesakes.isNullOrEmpty()
        return when {
            anotherYear || anotherCountry -> SeriesName.ANOTHER
            titles.none { isNamedAs(name, it, series = true) } -> SeriesName.UNKNOWN
            titleYears.any(fits) || countryOwn -> SeriesName.OWN
            years.isNotEmpty() -> SeriesName.DATED
            else -> bareName(release, show, name, marker)
        }
    }

    /**
     * Whose a bare name is when a series of its name has the searched episode too (NuvioTV PR #4991):
     * groups leave the names of both bare when neither is far better known (Dark.Matter.S02E01 is
     * posted for the 2015 series and for the 2024 one). The episode's name after its number tells,
     * when it gives only one of theirs. Without it, the day it was posted does, once the two episodes
     * aired days apart: a release posted before an episode aired is not of it, and one posted in the
     * [NEW_RELEASES_MS] after the later episode aired, while its new releases come out, is taken for
     * that one, so a re-post of the earlier episode then is lost. That holds only when the later one
     * is about as well known as [show], with at least 1/[LATER_NAMESAKE_VOTE_RATIO] of its votes:
     * groups name a less known series with its year (Gossip.Girl.2021.S01E01), and the bare names
     * posted since are re-posts of the better known one. Bare names posted later still are re-posts
     * of either (a Blu-ray remux of the earlier episode, a year on), and are the later one's only
     * when it has [BETTER_KNOWN_LATER_RATIO] times the votes of [show]. Packs of several seasons stay bare.
     */
    private fun bareName(release: UsenetRelease, show: UsenetSearchRequest, name: List<String>, marker: Int): SeriesName {
        val own = show.episodeFacts ?: return SeriesName.BARE
        val namesakes = show.namesakes.orEmpty().filter { it.episode != null }
        val others = namesakes.mapNotNull { it.episode }
        if (others.isEmpty()) return SeriesName.BARE
        // Release names give the episode's name right after its number.
        val after = if (marker < 0 || release.packSeasons.isNotEmpty()) emptyList()
            else name.drop(marker).dropWhile { SERIES_EPISODE_MARKER.matches(it) }
        fun named(episode: UsenetEpisodeFacts): Boolean {
            val title = episode.name?.let { words(it) }?.takeIf { it.isNotBlank() && !PLACEHOLDER_EPISODE.matches(it) }
                ?.split(' ')?.filter { it.isNotEmpty() } ?: return false
            return after.size >= title.size && after.subList(0, title.size) == title
        }
        val ownName = named(own)
        if (ownName != others.any(::named)) return if (ownName) SeriesName.OWN else SeriesName.ANOTHER
        val aired = own.aired ?: return SeriesName.BARE
        val posted = release.publishedAt.takeIf { it > 0 } ?: return SeriesName.BARE
        if (release.packSeasons.size > 1) return SeriesName.BARE
        val votes = show.votes
        val another = namesakes.any { other ->
            val otherAired = other.episode?.aired ?: return@any false
            when {
                otherAired - aired > AIR_DAY_MARGIN_MS -> posted >= otherAired - AIR_DAY_MARGIN_MS && votes != null &&
                    (other.votes.toLong() >= votes.toLong() * BETTER_KNOWN_LATER_RATIO || posted < otherAired + NEW_RELEASES_MS &&
                        other.votes.toLong() * LATER_NAMESAKE_VOTE_RATIO >= votes)
                aired - otherAired > AIR_DAY_MARGIN_MS -> posted < aired - AIR_DAY_MARGIN_MS
                else -> false
            }
        }
        return if (another) SeriesName.ANOTHER else SeriesName.BARE
    }

    /**
     * The words of each of [names] as releases spell them, articles left out: umlauts both ways,
     * and without the letters some posts lose (Amélie posted as Amlie).
     */
    private fun nameWords(names: List<String>): List<Set<String>> = names.flatMap { name ->
        listOf(words(name), words(name, umlauts = false), words(name.filter { it.code < 128 || !it.isLetter() }))
    }.map { name -> name.split(' ').filter { it.isNotEmpty() && it !in ARTICLES }.toSet() }
        .filter { name -> name.any { word -> word.any(Char::isLetter) } }.distinct()

    /**
     * The words of the title a release name gives before its year or first tag, articles left out.
     * None when the name gives no year, as obfuscated names do: their ID is trusted.
     */
    private fun titleWords(release: String): Set<String> =
        if (!RELEASE_YEAR.containsMatchIn(release)) emptySet() else words(release).split(' ')
            .takeWhile { it.isNotEmpty() && it !in RELEASE_TAGS && !RELEASE_MARKER.matches(it) }
            .filter { it !in ARTICLES }.toSet()

    /**
     * Whether release [name] is named after [title] rather than after another title that contains it:
     * The Science of Interstellar is not Interstellar, and The Rookie Feds is not The Rookie. Before
     * the title only articles may come; after it, the year, the episode or release tags.
     *
     * Series names often keep a prefix the metadata title drops (Marvels Daredevil); the episode
     * number vouches for those, and the title must come before that number: after it comes the
     * episode's own name (Supernoobs.S01E02.Super.Noob.Suits is not Suits). A one-word title takes
     * one such word at most, and never an article: a longer name is another show's that ends with
     * it (The Batman is not Batman, Chief of War is not War). Numbers before it, such as an
     * upload's part count ([1/2] "War.S01E02.mkv"), are not words of a name (NuvioTV PR #4957).
     * A movie may carry a subtitle before its year (Star Wars Episode IV A New Hope 1977), which the
     * year check then judges, so a sequel only passes if it came out within a year.
     */
    private fun isNamedAs(name: List<String>, title: List<String>, series: Boolean): Boolean =
        (0..name.size - title.size).any { i ->
            if (name.subList(i, i + title.size) != title) return@any false
            if (series && title.size == 1 && name.subList(0, i).filterNot { word -> word.all(Char::isDigit) }
                    .let { prefix -> prefix.size > 1 || prefix.size == 1 && prefix[0] in ARTICLES }) return@any false
            val before = name.subList(0, i)
            val leading = if (series) before.none { SERIES_EPISODE_MARKER.matches(it) } &&
                (title.size > 1 || before.isEmpty() || before.any { it !in ARTICLES })
                else before.all { it in ARTICLES }
            val after = name.subList(i + title.size, name.size)
            val marker = after.indexOfFirst { it in RELEASE_TAGS || RELEASE_MARKER.matches(it) }
            val trailing = marker == 0 || after.isEmpty() || (!series && marker > 0 && YEAR.matches(after[marker]))
            leading && trailing
        }

    // Compiled once: matching reads every title of every result page.
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val APOSTROPHES = Regex("['’‘`´ʼ]")
    private val RELEASE_YEAR = Regex("(?<![\\p{L}\\p{N}])((?:19|20)\\d{2})(?![\\p{L}\\p{N}])")
    private const val EPISODE_LABEL = "(?:Episodes?|Eps?|E)[ ._-]*"
    private const val EPISODE_SEPARATOR = "[ ._]*(?:(?:-|to|,|&|and|[+])[ ._]*(?:$EPISODE_LABEL)?|$EPISODE_LABEL)"
    /** The episodes after the first: E02E03 or "2 and 3" lists them; -E03, -03 or "to 3" spans a range. */
    private const val MORE_EPISODES = "((?:$EPISODE_SEPARATOR\\d{1,3})+(?=$|[ ._-]))?"
    private val EPISODES = listOf(
        Regex("(?i)(?:S|(?<![\\p{L}\\p{N}])Season[ ._-]*)(\\d{1,3})[ ._-]*$EPISODE_LABEL(\\d{1,3})(?!\\d)$MORE_EPISODES"),
        Regex("(?i)(?<!\\d)(\\d{1,2})x(\\d{1,3})(?!\\d)$MORE_EPISODES")
    )
    private val RELEASE_TAG = Regex("(?i)(?:^|[ ._-])(?:(?:2160|1080|720|576|480)[pi]|4k|uhd|web-?dl|web-?rip|blu-?ray|bdrip|hdtv|remux|" +
        "[xh][ .]?26[45]|hevc|proper|repack)(?=$|[ ._-])")
    private val NEXT_EPISODE = Regex("(?i)($EPISODE_SEPARATOR)(\\d{1,3})")
    /** An episode named by the time it shows, as in S01E04-10-00.A.M. */
    private val CLOCK_NAME = Regex("(?i)^[ ._-]*\\d{1,2}[ ._:-]\\d{2}[ ._-]*[AP]\\.?M(?![A-Z])")
    // The separator after the number is not consumed, so S01-S03 names both seasons.
    private val SEASON = Regex("(?i)(?:^|[ ._-])(?:S|Season[ ._-]*)(\\d{1,3})(?=$|[ ._-])")
    /** A hyphen between two seasons spans the ones between, as in S01-S03, S01-03 or Season 1-3. */
    private val SEASON_RANGE = Regex("(?i)(?:^|[ ._-])(?:S|Season[ ._-]*)(\\d{1,3})[ ._]*-[ ._]*(?:S|Season[ ._-]*)?(\\d{1,3})(?=$|[ ._-])")
    private const val MAX_SEASON_SPAN = 50

    /**
     * A one-episode title with its episode left out, and that episode: an upload's other episodes
     * share the first. Titles naming several episodes, or none, have none.
     */
    fun episodeTemplate(title: String): Pair<String, Int>? {
        val matches = EPISODES.flatMap { it.findAll(title).toList() }
        val match = matches.singleOrNull()?.takeIf { moreEpisodes(it, title).isEmpty() } ?: return null
        // The episode's own name, between its number and the first technical tag, differs per episode.
        val rest = title.substring(match.range.last + 1)
        val tags = RELEASE_TAG.find(rest)?.let { rest.substring(it.range.first) } ?: rest
        return title.substring(0, match.range.first) + "S${match.groupValues[1].toInt()}E?" + tags to match.groupValues[2].toInt()
    }

    /** The seasons a release title names without naming an episode: a season pack. */
    fun packSeasons(title: String): List<Int> {
        if (EPISODES.any { it.containsMatchIn(title) }) return emptyList()
        val spanned = SEASON_RANGE.findAll(title).flatMap {
            val first = it.groupValues[1].toInt()
            val last = it.groupValues[2].toInt()
            if (last > first && last - first < MAX_SEASON_SPAN) (first..last).asSequence() else sequenceOf(first, last)
        }
        return (spanned + SEASON.findAll(title).map { it.groupValues[1].toInt() }).distinct().toList()
    }

    /**
     * Whether a release numbered by [match] in [title] holds [episode]. E01E02E03 lists three
     * episodes; only a hyphen or "to" spans the ones between, as in E01-E03, so E01E03 is not E02.
     */
    private fun names(episode: Int, match: MatchResult, title: String): Boolean {
        var previous = match.groupValues[2].toInt()
        if (episode == previous) return true
        for ((number, ranged) in moreEpisodes(match, title)) {
            if (episode == number || ranged && episode in previous..number) return true
            previous = number
        }
        return false
    }

    /**
     * The episodes [match] numbers after its first, and whether a hyphen or "to" spans to each. Each must
     * follow the one before, and one without an E has at least the first's digits. Names that tell
     * the time, as in S01E02-8-00.A.M, S01E08-2-00.P.M or S01E04-10-00.A.M, number no other episode.
     */
    private fun moreEpisodes(match: MatchResult, title: String): List<Pair<Int, Boolean>> {
        val first = match.groupValues[2]
        val more = match.groupValues[3]
        if (CLOCK_NAME.containsMatchIn(title.substring(match.groups[2]!!.range.last + 1))) return emptyList()
        var previous = first.toInt()
        val episodes = mutableListOf<Pair<Int, Boolean>>()
        for (next in NEXT_EPISODE.findAll(more)) {
            val separator = next.groupValues[1]
            val number = next.groupValues[2].toInt()
            val marked = separator.contains('E', ignoreCase = true)
            if (number <= previous || !marked && next.groupValues[2].length < first.length) break
            val delimiter = separator.trimStart(' ', '.', '_')
            episodes += number to (delimiter.startsWith('-') || delimiter.startsWith("to", ignoreCase = true))
            previous = number
        }
        return episodes
    }

    private val ARTICLES = setOf("the", "a", "an")
    private val YEAR = Regex("(?:19|20)\\d{2}")
    /** A word of a release name that numbers its episode or season: S01E02, S01, E02, Ep02 or 1x02. */
    private val SERIES_EPISODE_MARKER = Regex("s\\d{1,3}(?:e\\d{1,4})*|e\\d{1,4}|ep\\d{1,4}|\\d{1,2}x\\d{1,3}")
    private val RESOLUTION_WORD = Regex("\\d{3,4}[pi]|[48]k")
    private val DAY_OR_MONTH = Regex("\\d{1,2}")
    /** The country tags release names give a series, by its TMDB origin country. */
    private val COUNTRY_TAGS = mapOf("us" to "US", "uk" to "GB", "au" to "AU", "ca" to "CA", "nz" to "NZ")
    /** How many votes an older series of a name needs for its releases to be thought posted. */
    const val MIN_NAMESAKE_VOTES = 10
    /** How many times the votes of a newer series of its name an older one needs for bare names to be its. */
    const val NAMESAKE_VOTE_RATIO = 10
    /** How many times a later namesake's votes a series may have for bare names posted since its episode to be the namesake's. */
    private const val LATER_NAMESAKE_VOTE_RATIO = 2
    /** How long after an episode aired its new releases come out; bare names posted later are re-posts. */
    private const val NEW_RELEASES_MS = 90 * 24 * 60 * 60 * 1000L
    /** How many times a series' votes a later namesake needs for re-posts since its episode to be its. */
    private const val BETTER_KNOWN_LATER_RATIO = 2
    /** How far a release may be posted from the day its episode aired: time zones, and evening releases. */
    private const val AIR_DAY_MARGIN_MS = 2 * 24 * 60 * 60 * 1000L
    /** The name TMDB gives an episode it has no name for. */
    private val PLACEHOLDER_EPISODE = Regex("episode \\d+")
    private val RELEASE_MARKER = Regex("(?:19|20)\\d{2}|s\\d{1,3}(?:e\\d{1,4})*|e\\d{1,4}|\\d{1,2}x\\d{1,3}|" +
        "\\d{3,4}[pi]|[48]k|\\d{1,2}bit|season|complete")
    /** Words that start the tags of a release name: language, edition, source, codec, country. */
    private val RELEASE_TAGS = setOf("german", "french", "truefrench", "vostfr", "ita", "italian", "spanish",
        "castellano", "latino", "multi", "dl", "dual", "dubbed", "subbed", "nordic", "dutch", "polish", "russian",
        "hindi", "korean", "japanese", "bluray", "bdrip", "brrip", "webrip", "web", "webdl", "hdtv", "hdrip",
        "dvdrip", "dvd", "remux", "uhd", "hdr", "hdr10", "dv", "dovi", "sdr", "x264", "x265", "h264", "h265",
        "hevc", "avc", "xvid", "av1", "imax", "extended", "unrated", "remastered", "proper", "repack", "internal",
        "limited", "directors", "uncut", "theatrical", "cam", "ts", "telesync", "hdcam", "dvdscr", "screener",
        "3d", "amzn", "nf", "dsnp", "hmax", "atvp", "us", "uk", "au", "ca", "nz")

    /**
     * Spells [value] the way release names do: Latin letters without accents and no apostrophes.
     * [umlauts] writes ä, ö, ü and ø as ae, oe, ue and oe; otherwise as a, o, u and o, the other common spelling.
     */
    fun releaseSpelling(value: String, umlauts: Boolean = true): String {
        val letters = buildString {
            for (c in value) {
                val lower = c.lowercaseChar()
                val spelled = (if (umlauts) UMLAUTS[lower] else null) ?: LETTERS[lower]
                if (spelled == null) append(c)
                else append(if (c.isUpperCase()) spelled.replaceFirstChar { it.uppercaseChar() } else spelled)
            }
        }
        // Only marks on Latin letters: in other scripts (kana voicing) they are part of the letter.
        val unaccented = withoutLatinMarks(Normalizer.normalize(letters, Normalizer.Form.NFD))
        return Normalizer.normalize(unaccented, Normalizer.Form.NFC).replace(APOSTROPHES, "")
    }

    /**
     * Drops the combining marks that follow a Latin letter. Done without a regex: Android's
     * regex engine does not support script names such as the IsLatin property.
     */
    private fun withoutLatinMarks(decomposed: String): String = buildString {
        var afterLatin = false
        for (c in decomposed) {
            if (c.isCombiningMark()) {
                if (!afterLatin) append(c)
            } else {
                afterLatin = c.isLatinLetter()
                append(c)
            }
        }
    }

    /** Lowercase words of a title or release name, for comparing one with the other. */
    private fun words(value: String, umlauts: Boolean = true) = releaseSpelling(value, umlauts).lowercase(Locale.ROOT)
        .replace("&", " and ").replace(NON_WORD, " ").trim()

    /** Whether [value] has a Latin letter, the script indexers search and name releases in. */
    fun hasLatinLetter(value: String) = value.any { it.isLatinLetter() }

    private fun Char.isLatinLetter() = isLetter() && Character.UnicodeScript.of(code) == Character.UnicodeScript.LATIN

    private fun Char.isCombiningMark() = category.let { it == CharCategory.NON_SPACING_MARK || it == CharCategory.COMBINING_SPACING_MARK || it == CharCategory.ENCLOSING_MARK }

    private val UMLAUTS = mapOf('ä' to "ae", 'ö' to "oe", 'ü' to "ue", 'ø' to "oe")
    private val LETTERS = mapOf('ß' to "ss", 'æ' to "ae", 'œ' to "oe", 'ø' to "o", 'đ' to "d", 'ð' to "d",
        'ł' to "l", 'þ' to "th", 'ı' to "i")

    /**
     * Keeps one copy of a release found more than once (several indexers, or reuploads on one): the
     * one from the highest indexer priority (then list order) that passes the filters. Copies are the
     * same name, compared ignoring case and punctuation since indexers write separators differently,
     * and about the same size ([SAME_SIZE_TOLERANCE]; an unknown size matches any), so a re-encode
     * that kept the name is not taken for a copy. The hidden copies stay with the kept one as its
     * [UsenetRelease.alternates]: uploads differ in which articles survive, and the engine opens the
     * next one when the first is incomplete.
     */
    fun withoutDuplicates(releases: List<UsenetRelease>, config: UsenetSourceConfiguration,
        now: Long = System.currentTimeMillis(), seasonEpisodes: Map<Int, Int>? = null,
        series: Boolean = false): List<UsenetRelease> {
        val order = config.indexers.mapIndexed { i, indexer -> indexer.id to i }.toMap()
        fun name(release: UsenetRelease) =
            release.title.lowercase(Locale.ROOT).replace(NON_WORD, " ").trim()
        return releases.groupBy(::name).values.flatMap(::sameSizeGroups).map { copies ->
            // A preferred copy hidden by a filter (no size, passworded) must not hide the others.
            val usable = copies.filter { arrange(listOf(it), config, now, seasonEpisodes, series).isNotEmpty() }
            val ranked = (usable.ifEmpty { copies }).sortedBy { order[it.indexerId] ?: Int.MAX_VALUE }
            val kept = ranked.first()
            val backups = (ranked.drop(1) + (copies - usable.toSet()).filterNot { config.hidePassworded && it.passworded })
                .map { it.nzbUrl }.filter { it != kept.nzbUrl }.distinct()
            if (backups.isEmpty()) kept else kept.copy(alternates = backups)
        }
    }

    /** Copies of one name split by size: within [SAME_SIZE_TOLERANCE] of each other they are one release. */
    private fun sameSizeGroups(copies: List<UsenetRelease>): List<List<UsenetRelease>> {
        if (copies.size < 2) return listOf(copies)
        val unknown = copies.filter { it.size <= 0 }
        val groups = mutableListOf<MutableList<UsenetRelease>>()
        for (release in copies.filter { it.size > 0 }.sortedBy { it.size }) {
            val group = groups.lastOrNull()
            if (group != null && release.size - group.first().size <= group.first().size * SAME_SIZE_TOLERANCE) {
                group += release
            } else {
                groups += mutableListOf(release)
            }
        }
        if (groups.isEmpty()) return listOf(unknown)
        // An unknown size could be any of them: it joins the largest group.
        groups.maxBy { it.size } += unknown
        // Keep the incoming order within each group (indexer order decides among equals).
        return groups.map { group -> copies.filter { it in group } }
    }

    /** Sizes within this fraction of each other are taken for the same upload's. */
    private const val SAME_SIZE_TOLERANCE = 0.02

    /**
     * [seasonEpisodes] lets a season pack be filtered and sorted by its size per episode.
     * [rank] orders before the sort and before the result limit, so releases known to play are never
     * the ones cut and unplayable ones are cut first.
     */
    /**
     * A size in hundredths of a GB, as results show it. Indexers report the same release a few bytes
     * apart, so sizes that look equal are ordered by the next key rather than by those bytes.
     */
    internal fun sizeAsShown(bytes: Long): Long = Math.round(bytes / (GIB_BYTES / 100))

    private const val GIB_BYTES = 1073741824.0

    fun arrange(releases: List<UsenetRelease>, config: UsenetSourceConfiguration,
        now: Long = System.currentTimeMillis(), seasonEpisodes: Map<Int, Int>? = null, series: Boolean = false,
        rank: (UsenetRelease) -> Int = { 0 }): List<UsenetRelease> {
        // Indexers of equal priority tie, so their results mix; list order only picks which copy of a
        // repeated release is kept (NuvioTV PR #4926).
        val priority = config.indexers.associate { it.id to it.priority }
        val filtered = releases.filter {
            (!config.hidePassworded || !it.passworded) && (!config.excludeLowQuality || !it.lowQuality) && (!config.excludeFullDisc || !it.fullDisc) &&
                (config.minResolution == 0 || it.resolution >= config.minResolution) &&
                (config.maxSizeGb == 0 || it.episodeSize(seasonEpisodes) in 1..config.maxSizeGb.toLong() * 1024 * 1024 * 1024) &&
                (config.maxAgeDays == 0 || it.publishedAt > 0 && now - it.publishedAt <= config.maxAgeDays.toLong() * 86400000)
        }
        fun shownSize(release: UsenetRelease) = sizeAsShown(release.episodeSize(seasonEpisodes))
        val primary = when (config.sort) {
            // Within a resolution the larger release first, as with Largest first; indexer priority only breaks ties.
            UsenetSort.QUALITY -> compareByDescending<UsenetRelease> { it.resolution }.thenByDescending(::shownSize)
            UsenetSort.LARGEST -> compareByDescending(::shownSize)
            UsenetSort.SMALLEST -> compareBy<UsenetRelease> {
                if (it.episodeSize(seasonEpisodes) > 0) shownSize(it) else Long.MAX_VALUE
            }
            UsenetSort.NEWEST -> compareByDescending<UsenetRelease> { it.publishedAt }
            UsenetSort.INDEXER -> compareBy<UsenetRelease> { priority[it.indexerId] ?: Int.MAX_VALUE }
        }
        return filtered.sortedWith(compareBy(rank).then(primary).thenBy { priority[it.indexerId] ?: Int.MAX_VALUE }
            .thenByDescending { it.resolution }.thenByDescending { it.episodeSize(seasonEpisodes) }.thenBy { it.title }.thenBy { it.nzbUrl })
            .distinctBy { it.nzbUrl }.take(config.resultLimit)
    }

    private fun document(xml: String): Element {
        require(!xml.contains("<!DOCTYPE", true) && !xml.contains("<!ENTITY", true)) { "Invalid indexer XML" }
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true; isExpandEntityReferences = false }
        val root = factory.newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement
        if (root.localName == "error") {
            val code = root.getAttribute("code")
            if (code in setOf("429", "500", "501")) throw NewznabQuotaException()
            if (code in setOf("100", "101", "102")) throw NewznabAuthException()
            if (code in setOf("200", "201", "202", "203")) throw NewznabUnsupportedSearchException()
            error("Indexer returned an API error")
        }
        return root
    }

    /**
     * Checks the answer to a key check's search. Results accept the key, and so does a search refused
     * only for its parameters (Newznab 200-203). Anything else, such as a login page, fails.
     */
    fun requireSearchAnswer(xml: String) {
        val root = try { document(xml) } catch (_: NewznabUnsupportedSearchException) { return }
        require(root.localName == "rss") { "Invalid indexer search response" }
    }

    /** Some indexers pair an HTTP error status with a Newznab quota or authentication error document. */
    fun throwIfKnownError(xml: String) {
        try { document(xml) }
        catch (e: NewznabQuotaException) { throw e }
        catch (e: NewznabAuthException) { throw e }
        catch (_: Exception) { }
    }
}

/** The indexer reported its request or download quota as spent (Newznab 429/500/501). */
class NewznabQuotaException : IllegalStateException("Indexer rate limit reached")

/** The indexer accepted the request but not its search parameters (Newznab 200-203). */
class NewznabUnsupportedSearchException : IllegalStateException("Indexer does not support this search")

/** The indexer rejected the API key or account (Newznab 100-102). */
class NewznabAuthException : IllegalStateException("Indexer authentication failed")
