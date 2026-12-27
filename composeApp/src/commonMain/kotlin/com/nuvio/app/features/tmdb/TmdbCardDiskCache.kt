package com.nuvio.app.features.tmdb

import co.touchlab.kermit.Logger
import com.nuvio.app.core.storage.CoalescingCachePersister
import com.nuvio.app.core.storage.decodeJsonMap
import com.nuvio.app.core.storage.encodeJsonMap
import com.nuvio.app.core.ui.ImageCacheSettingsRepository
import com.nuvio.app.features.details.MetaCompany
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate

/** Streamed in and out (see encodeJsonMap); a few hundred KB for a typical watch history. */
internal expect object TmdbCardCacheStorage {
    fun <T> read(decode: (InputStream) -> T): T?
    fun write(encode: (OutputStream) -> Unit)
    fun clear()
}

/**
 * TMDB's Card-depth title records and per-season episode lists, kept across launches.
 *
 * Continue Watching and Up Next resolve every watched series at launch: one TMDB details call and
 * one or two season calls each. In memory only, every launch paid for all of them again - 34 series,
 * ~140 TMDB calls in the first 10 s on 2026-11-29 - for answers that had not changed since the launch
 * before. Only Card records (artwork, text, genres, rating, runtime, countries, companies) and season
 * episode lists are kept; Full records (cast, trailers, recommendations) stay in memory.
 *
 * The lifetime is the Metadata Cache setting in Advanced (Off reads and writes nothing), but a season
 * that is still airing - an episode without a date or still, in the future, or out within the last three
 * weeks - is kept at most [AIRING_SEASON_LIMIT_MS], so a new episode's title and still arrive within the day.
 * An expired entry is a miss: TMDB is asked again and the answer replaces it.
 */
internal object TmdbCardDiskCache {
    private val log = Logger.withTag("TmdbCardDisk")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val mutex = Mutex()
    @kotlin.concurrent.Volatile
    private var entries: MutableMap<String, StoredTmdbCardEntry>? = null
    @kotlin.concurrent.Volatile
    private var lastAccessAtMs: Long = 0L

    private const val MAX_ENTRIES = 3_000
    internal const val IDLE_EVICT_MS = 60_000L
    private const val WRITE_DELAY_MS = 30_000L
    private const val HOUR_MS = 60L * 60L * 1000L
    private const val AIRING_SEASON_LIMIT_MS = 12L * HOUR_MS
    private const val RECENT_AIR_DAYS = 21L

    private val persister = CoalescingCachePersister(tag = "tmdbCard", writeDelayMs = WRITE_DELAY_MS) {
        if (lifetimeMs() <= 0L) return@CoalescingCachePersister
        val snapshot = mutex.withLock {
            if (lifetimeMs() <= 0L) null else entries?.toMap()
        } ?: return@CoalescingCachePersister
        TmdbCardCacheStorage.write { output ->
            json.encodeJsonMap(output, snapshot, StoredTmdbCardEntry.serializer()) { it }
        }
    }

    private fun lifetimeMs(): Long {
        ImageCacheSettingsRepository.ensureLoaded()
        return ImageCacheSettingsRepository.settings.value.metadataCacheHours * HOUR_MS
    }

    suspend fun card(cacheKey: String): TmdbEnrichment? =
        read("c|$cacheKey")?.card?.toEnrichment()

    suspend fun putCard(cacheKey: String, enrichment: TmdbEnrichment) =
        write("c|$cacheKey") { now -> StoredTmdbCardEntry(savedAtMs = now, card = enrichment.toStoredCard()) }

    suspend fun season(seasonKey: String): Map<Pair<Int, Int>, TmdbEpisodeEnrichment>? =
        read("s|$seasonKey")?.episodes?.associate { (it.season to it.episode) to it.toEnrichment() }

    suspend fun putSeason(seasonKey: String, episodes: Map<Pair<Int, Int>, TmdbEpisodeEnrichment>) =
        write("s|$seasonKey") { now ->
            StoredTmdbCardEntry(
                savedAtMs = now,
                airing = episodes.values.isStillAiring(),
                episodes = episodes.map { (key, value) -> value.toStored(season = key.first, episode = key.second) },
            )
        }

    /** Drops everything, in memory and on disk. Called when the Metadata Cache setting is turned off. */
    suspend fun clear() {
        mutex.withLock { entries = null }
        withContext(Dispatchers.Default) { TmdbCardCacheStorage.clear() }
    }

    /**
     * Releases the in-memory copy of the disk-backed map after [idleMs] of inactivity when no
     * unwritten changes are pending. The next lookup reloads transparently from disk.
     */
    internal fun evictIfIdle(
        nowMs: Long = System.currentTimeMillis(),
        idleMs: Long = IDLE_EVICT_MS,
    ): Int {
        if (entries == null) return 0
        if (idleMs > 0L && nowMs - lastAccessAtMs < idleMs) return 0
        if (persister.hasPendingWrite) {
            if (idleMs > 0L) persister.flushAsync()
            return 0
        }
        if (!mutex.tryLock()) return 0
        return try {
            val current = entries ?: return 0
            if (persister.hasPendingWrite) {
                if (idleMs > 0L) persister.flushAsync()
                return 0
            }
            if (idleMs > 0L && nowMs - lastAccessAtMs < idleMs) return 0
            val count = current.size
            entries = null
            count
        } finally {
            mutex.unlock()
        }
    }

    internal suspend fun flushPendingWrites() {
        persister.flush()
    }

    internal fun isLoadedInMemory(): Boolean = entries != null

    private suspend fun read(key: String): StoredTmdbCardEntry? {
        val lifetime = lifetimeMs()
        if (lifetime <= 0L) return null
        val now = System.currentTimeMillis()
        return withContext(Dispatchers.Default) {
            mutex.withLock {
                lastAccessAtMs = now
                val stored = ensureLoaded()[key] ?: return@withLock null
                val limit = if (stored.airing) minOf(lifetime, AIRING_SEASON_LIMIT_MS) else lifetime
                stored.takeIf { now - it.savedAtMs <= limit }
            }
        }
    }

    private suspend fun write(key: String, build: (Long) -> StoredTmdbCardEntry) {
        if (lifetimeMs() <= 0L) return
        val now = System.currentTimeMillis()
        val stored = build(now)
        withContext(Dispatchers.Default) {
            mutex.withLock {
                if (lifetimeMs() <= 0L) return@withLock
                lastAccessAtMs = now
                val map = ensureLoaded()
                map.remove(key)
                map[key] = stored
                if (map.size > MAX_ENTRIES) {
                    map.entries.sortedBy { it.value.savedAtMs }
                        .take(map.size - MAX_ENTRIES)
                        .forEach { map.remove(it.key) }
                }
                persister.schedule()
            }
        }
    }

    private fun ensureLoaded(): MutableMap<String, StoredTmdbCardEntry> {
        entries?.let { return it }
        val lifetime = lifetimeMs()
        val now = System.currentTimeMillis()
        lastAccessAtMs = now
        val loaded = runCatching {
            TmdbCardCacheStorage.read { input -> json.decodeJsonMap(input, StoredTmdbCardEntry.serializer()) }.orEmpty()
        }.onFailure { error ->
            log.w { "Discarding unreadable TMDB card cache: ${error.message}" }
        }.getOrDefault(emptyMap())
        // Expired entries are left out now and dropped from the file by the next write.
        val kept = LinkedHashMap<String, StoredTmdbCardEntry>(loaded.size * 4 / 3 + 1)
        for ((key, stored) in loaded) {
            if (now - stored.savedAtMs <= lifetime) kept[key] = stored
        }
        log.i { "Loaded ${kept.size} of ${loaded.size} cached TMDB card/season entries" }
        return kept.also { entries = it }
    }

    private fun Collection<TmdbEpisodeEnrichment>.isStillAiring(): Boolean {
        if (isEmpty()) return true
        val recent = LocalDate.now().minusDays(RECENT_AIR_DAYS).toString()
        // ISO dates compare as strings; a missing or unparseable date counts as not aired yet. A missing still
        // counts too: TMDB fills them in after airing, and Up Next's resync for one must not wait days for it.
        return any { episode ->
            val date = episode.airDate?.take(10)
            date == null || date.length != 10 || date >= recent || episode.thumbnail == null
        }
    }
}

@Serializable
internal data class StoredTmdbCardEntry(
    val savedAtMs: Long,
    val airing: Boolean = false,
    val card: StoredTmdbCard? = null,
    val episodes: List<StoredTmdbEpisode>? = null,
)

@Serializable
internal data class StoredTmdbCard(
    val tmdbId: Int? = null,
    val localizedTitle: String? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    val backdrop: String? = null,
    val logo: String? = null,
    val poster: String? = null,
    val releaseInfo: String? = null,
    val lastAirDate: String? = null,
    val rating: Double? = null,
    val runtimeMinutes: Int? = null,
    val ageRating: String? = null,
    val status: String? = null,
    val seriesType: String? = null,
    val countries: List<String> = emptyList(),
    val language: String? = null,
    val productionCompanies: List<StoredTmdbCompany> = emptyList(),
    val networks: List<StoredTmdbCompany> = emptyList(),
    val collectionName: String? = null,
    val keywords: List<String> = emptyList(),
)

@Serializable
internal data class StoredTmdbCompany(val name: String, val logo: String? = null, val tmdbId: Int? = null)

@Serializable
internal data class StoredTmdbEpisode(
    val season: Int,
    val episode: Int,
    val title: String? = null,
    val overview: String? = null,
    val thumbnail: String? = null,
    val seasonPoster: String? = null,
    val airDate: String? = null,
    val runtimeMinutes: Int? = null,
)

private fun MetaCompany.toStored() = StoredTmdbCompany(name = name, logo = logo, tmdbId = tmdbId)

private fun StoredTmdbCompany.toCompany() = MetaCompany(name = name, logo = logo, tmdbId = tmdbId)

/** A Card record has no cast, trailers, recommendations or collection items (see EnrichmentDepth.Card). */
private fun TmdbEnrichment.toStoredCard() = StoredTmdbCard(
    tmdbId = tmdbId,
    localizedTitle = localizedTitle,
    description = description,
    genres = genres,
    backdrop = backdrop,
    logo = logo,
    poster = poster,
    releaseInfo = releaseInfo,
    lastAirDate = lastAirDate,
    rating = rating,
    runtimeMinutes = runtimeMinutes,
    ageRating = ageRating,
    status = status,
    seriesType = seriesType,
    countries = countries,
    language = language,
    productionCompanies = productionCompanies.map { it.toStored() },
    networks = networks.map { it.toStored() },
    collectionName = collectionName,
    keywords = keywords,
)

private fun StoredTmdbCard.toEnrichment() = TmdbEnrichment(
    tmdbId = tmdbId,
    localizedTitle = localizedTitle,
    description = description,
    genres = genres,
    backdrop = backdrop,
    logo = logo,
    poster = poster,
    people = emptyList(),
    director = emptyList(),
    producer = emptyList(),
    writer = emptyList(),
    releaseInfo = releaseInfo,
    lastAirDate = lastAirDate,
    rating = rating,
    runtimeMinutes = runtimeMinutes,
    ageRating = ageRating,
    status = status,
    seriesType = seriesType,
    countries = countries,
    language = language,
    productionCompanies = productionCompanies.map { it.toCompany() },
    networks = networks.map { it.toCompany() },
    collectionName = collectionName,
    keywords = keywords,
)

private fun TmdbEpisodeEnrichment.toStored(season: Int, episode: Int) = StoredTmdbEpisode(
    season = season,
    episode = episode,
    title = title,
    overview = overview,
    thumbnail = thumbnail,
    seasonPoster = seasonPoster,
    airDate = airDate,
    runtimeMinutes = runtimeMinutes,
)

private fun StoredTmdbEpisode.toEnrichment() = TmdbEpisodeEnrichment(
    title = title,
    overview = overview,
    thumbnail = thumbnail,
    seasonPoster = seasonPoster,
    airDate = airDate,
    runtimeMinutes = runtimeMinutes,
)
