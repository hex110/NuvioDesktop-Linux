package com.nuvio.app.features.trailer

import co.touchlab.kermit.Logger
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.rankHeroTrailers
import com.nuvio.app.features.details.youtubePlaybackUrl
import com.nuvio.app.features.library.LibraryClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Resolves the focused item's hero trailer into a playable [TrailerPlaybackSource] for the
 * TV-mode home hero. Mirrors [com.nuvio.app.features.mdblist.HeroCastMetadataService]: it
 * reuses the already-warmed meta details cache to pick a YouTube trailer, then resolves it
 * to direct stream URLs. Results are cached in memory with a short TTL because resolved
 * YouTube media URLs expire.
 */
object HeroTrailerMetadataService {
    private const val FOUND_TTL_MS = 2L * 60L * 60L * 1000L
    private const val MISSING_TTL_MS = 10L * 60L * 1000L

    private val log = Logger.withTag("HeroTrailerMetadata")
    private val cacheMutex = Mutex()
    private val inFlightRequests = mutableMapOf<String, CompletableDeferred<TrailerPlaybackSource?>>()
    private val cache = mutableMapOf<String, CachedTrailer>()

    /**
     * Drops the cached resolution for [type]/[id] so the next [resolve] re-extracts from YouTube.
     *
     * Needed because what is cached here is not "this item has a trailer" but a pair of resolved
     * googlevideo media URLs, and those can be rejected (403) by the time — or from the moment —
     * mpv asks for them. Without this the [FOUND_TTL_MS] entry would hand the same dead URLs to
     * every later attempt, so an item that failed once stayed silent on the home hero for two hours
     * while the details screen (which always re-extracts) played it fine.
     */
    suspend fun invalidate(type: String, id: String) {
        cacheMutex.withLock {
            cache.remove(cacheKey(type, id, sharpest = false))
            cache.remove(cacheKey(type, id, sharpest = true))
            cache.remove(cacheKey(type, id, sharpest = false, maxShortSide = HOVER_CARD_TRAILER_MAX_SHORT_SIDE))
        }
    }

    private val sessionGate = TrailerSessionGate()
    private val replaceMutex = Mutex()

    /**
     * The same trailer from a fresh YouTube session, for a player whose direct streams ([refused]) would not open; null
     * when a new session would not help, and the player should go on to [TrailerPlaybackSource.fallback].
     *
     * YouTube now and then hands the app a session whose direct streams are all refused, while other sessions from the
     * same address play (2026-12-10: every trailer of one launch, with eight fresh sessions fine minutes later). The
     * session is kept for three hours, so each trailer fell back to the HLS master, which takes 5 to 14 s to start
     * because FFmpeg opens every quality in it. What else was resolved with that session is dropped with it.
     */
    suspend fun replaceRefused(
        type: String,
        id: String,
        refused: TrailerPlaybackSource,
        maxShortSide: Int? = null,
    ): TrailerPlaybackSource? {
        val usable = replaceMutex.withLock {
            val key = cacheKey(type, id, sharpest = false, maxShortSide)
            val resolvedAtMs = cacheMutex.withLock { cache[key]?.takeIf { it.source == refused }?.resolvedAtMs }
            when (sessionGate.next(resolvedAtMs, LibraryClock.nowEpochMs())) {
                TrailerSessionGate.Step.GiveUp -> false
                TrailerSessionGate.Step.ResolveAgain -> {
                    cacheMutex.withLock { if (cache[key]?.source == refused) cache.remove(key) }
                    true
                }
                // Offline or timed out says nothing about the session: only a definite refusal replaces it.
                TrailerSessionGate.Step.NewSession -> if (!TrailerPlaybackResolver.streamRefused(refused)) {
                    log.i { "direct streams for $type/$id would not open, but YouTube did not refuse them; keeping the session" }
                    false
                } else {
                    log.w { "direct streams for $type/$id were refused; starting a fresh YouTube session" }
                    TrailerPlaybackResolver.forgetSession()
                    cacheMutex.withLock { cache.clear() }
                    sessionGate.replacedAt(LibraryClock.nowEpochMs())
                    true
                }
            }
        }
        if (!usable) return null
        return resolve(type, id, maxShortSide = maxShortSide)?.takeIf { it != refused }
    }

    /**
     * Counterpart of [replaceRefused] for callers that resolve a trailer directly from a YouTube URL
     * (such as the details screen's clicked trailers) rather than through [resolve]. Shares the same
     * [sessionGate] cooldown so Details and Home never race to reset the YouTube session repeatedly.
     */
    suspend fun replaceRefusedUrl(
        youtubeUrl: String,
        refused: TrailerPlaybackSource,
        resolvedAtMs: Long = LibraryClock.nowEpochMs(),
    ): TrailerPlaybackSource? {
        val usable = replaceMutex.withLock {
            when (sessionGate.next(resolvedAtMs, LibraryClock.nowEpochMs())) {
                TrailerSessionGate.Step.GiveUp -> false
                TrailerSessionGate.Step.ResolveAgain -> true
                TrailerSessionGate.Step.NewSession -> if (!TrailerPlaybackResolver.streamRefused(refused)) {
                    log.i { "direct trailer streams would not open, but YouTube did not refuse them; keeping the session" }
                    false
                } else {
                    log.w { "direct trailer streams were refused; starting a fresh YouTube session" }
                    TrailerPlaybackResolver.forgetSession()
                    cacheMutex.withLock { cache.clear() }
                    sessionGate.replacedAt(LibraryClock.nowEpochMs())
                    true
                }
            }
        }
        if (!usable) return null
        return runCatching {
            kotlinx.coroutines.withContext(com.nuvio.app.features.music.YouTubeCaller("hero trailer", urgent = true)) {
                TrailerPlaybackResolver.resolveTrailerFromYouTubeUrl(youtubeUrl)
            }
        }.getOrNull()?.sourceOrNull()?.takeIf { it != refused }
    }

    /**
     * Walks past refused direct googlevideo URLs into the fallback chain (narrowed HLS -> master HLS -> progressive)
     * for callers like full-screen `PlayerLaunch` that hand off a single source without an inline error fallback loop.
     */
    suspend fun verifyOrFallback(source: TrailerPlaybackSource): TrailerPlaybackSource {
        var current = source
        while (!current.isHlsManifestStream()) {
            val next = current.fallback ?: return current
            val refused = runCatching { TrailerPlaybackResolver.streamRefused(current) }.getOrDefault(false)
            if (!refused) return current
            log.i { "direct trailer stream refused before handoff; stepping to fallback" }
            current = next
        }
        return current
    }

    /** Returns a cached, still-valid resolved trailer source if present, else null. */
    fun peek(type: String, id: String): TrailerPlaybackSource? {
        val entry = cache[cacheKey(type, id, sharpest = false)] ?: return null
        return entry.source.takeIf { entry.expiresAtMs > LibraryClock.nowEpochMs() }
    }

    /**
     * Resolves a playable trailer source for [type]/[id], or null when the item has no
     * usable YouTube trailer or resolution fails. Concurrent callers for the same item
     * share a single resolution.
     *
     * [sharpest] (the pre-show) also resolves other uploads of the trailer and plays the sharpest
     * one; that is up to ten lookups, so the Home and details heroes, which start on focus, keep
     * to the listed trailer. The two are cached apart.
     *
     * [maxShortSide] (the hover preview card) picks the sharpest encode no taller than that instead of the hero's
     * 1440p/4K: the card is a few hundred pixels wide and draws through software rendering, where a 4K stream is
     * decoded, copied back from the GPU and scaled down on the CPU every frame, and buffers six times the data
     * (slow starts and mid-trailer stalls, Dec 7). Cached apart too.
     */
    suspend fun resolve(
        type: String,
        id: String,
        sharpest: Boolean = false,
        maxShortSide: Int? = null,
    ): TrailerPlaybackSource? {
        val cacheKey = cacheKey(type, id, sharpest, maxShortSide)
        val now = LibraryClock.nowEpochMs()
        var ownsRequest = false
        val pending = cacheMutex.withLock {
            cache[cacheKey]?.let { entry ->
                if (entry.expiresAtMs > now) return entry.source
            }
            inFlightRequests[cacheKey] ?: CompletableDeferred<TrailerPlaybackSource?>().also {
                inFlightRequests[cacheKey] = it
                ownsRequest = true
            }
        }
        if (!ownsRequest) return pending.await()

        // The work runs in the service's own scope, not the caller's: moving off a hero used to cancel its extraction
        // part way, the extractor reported that as "unavailable", and the next visit started again from nothing (the
        // same trailer ids "failed" two to four times a day, all with "The coroutine scope left the composition").
        // Finishing it means the next visit to that hero plays at once. The caller only stops waiting.
        resolveScope.launch { pending.complete(computeAndCache(type, id, sharpest, maxShortSide, cacheKey, now)) }
        return pending.await()
    }

    private val resolveScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private suspend fun computeAndCache(
        type: String,
        id: String,
        sharpest: Boolean,
        maxShortSide: Int?,
        cacheKey: String,
        now: Long,
    ): TrailerPlaybackSource? {
        val source = try {
            // Summary rather than the details-screen record. It scopes TMDB trailers to season 1,
            // which is exactly what the spoiler filter below keeps - the full fetch was pulling a
            // trailer list per season so this could throw all but one of them away.
            val meta = MetaDetailsRepository.peek(type = type, id = id)
                ?: MetaDetailsRepository.fetchHeroSummary(type = type, id = id)
            // Only consider series-agnostic or season 1 trailers. Later-season trailers are
            // a major spoiler risk to surface unprompted on the hero.
            val spoilerSafeTrailers = meta?.trailers
                ?.filter { it.seasonNumber == null || it.seasonNumber == 1 }
            val ranked = spoilerSafeTrailers?.let(::rankHeroTrailers).orEmpty() // fork:trailer-quality
            val candidate = ranked.firstOrNull()
            log.i {
                "resolve $type/$id metaFound=${meta != null} trailers=${meta?.trailers?.size ?: 0} " +
                    "candidate=${candidate?.key} (${candidate?.site})"
            }
            // fork:trailer-quality - the pre-show plays the sharpest upload, not just the listed one.
            if (sharpest) {
                SharpestTrailerResolver.resolve(meta?.name, meta?.releaseInfo, ranked.map { it.key })
            } else {
                candidate?.let {
                    val caller = if (maxShortSide != null) {
                        com.nuvio.app.features.music.YouTubeCaller("hover trailer", maxShortSide = maxShortSide)
                    } else {
                        com.nuvio.app.features.music.YouTubeCaller("hero trailer")
                    }
                    kotlinx.coroutines.withContext(caller) {
                        TrailerPlaybackResolver.resolveTrailerFromYouTubeUrl(it.youtubePlaybackUrl()).sourceOrNull() // fork:trailer-signed-in
                    }
                }
            }
                .also { log.i { "resolve $type/$id playbackSource=${it != null} height=${it?.heightPx}" } }
        } catch (error: CancellationException) {
            cacheMutex.withLock { inFlightRequests.remove(cacheKey)?.completeExceptionally(error) }
            throw error
        } catch (error: Throwable) {
            log.w { "Hero trailer resolve failed for $type/$id: ${error.message}" }
            null
        }

        val ttl = if (source == null) MISSING_TTL_MS else FOUND_TTL_MS
        // fork:preshow-caller — a miss decided while YouTube was paused says nothing about the title, so it is not kept
        // (on Nov 1 a pause made the pre-show's whole lineup "no trailer" for the next ten minutes).
        val keep = source != null || !com.nuvio.app.features.music.MusicRateLimit.isBlocked()
        cacheMutex.withLock {
            if (keep) cache[cacheKey] = CachedTrailer(source = source, expiresAtMs = now + ttl, resolvedAtMs = now)
            inFlightRequests.remove(cacheKey)
        }
        return source
    }

    private fun cacheKey(type: String, id: String, sharpest: Boolean, maxShortSide: Int? = null): String = when {
        sharpest -> "$type:$id:sharpest"
        maxShortSide != null -> "$type:$id:max$maxShortSide"
        else -> "$type:$id"
    }

    /** The hover preview card's trailer: 720p fills a card several times over. */
    const val HOVER_CARD_TRAILER_MAX_SHORT_SIDE = 720

    private data class CachedTrailer(
        val source: TrailerPlaybackSource?,
        val expiresAtMs: Long,
        /** When its lookup started, so one begun on a session since replaced is recognised. */
        val resolvedAtMs: Long,
    )
}

/**
 * Decides what a refused trailer does about the YouTube session. At most one new session per [cooldownMs]: if YouTube
 * refuses that one too, the cause is something else and every trailer would otherwise ask for another.
 */
internal class TrailerSessionGate(private val cooldownMs: Long = 10L * 60L * 1000L) {
    enum class Step { NewSession, ResolveAgain, GiveUp }

    private var replacedAtMs: Long? = null

    /** [resolvedAtMs] is null when the refused source is no longer the cached one. */
    fun next(resolvedAtMs: Long?, nowMs: Long): Step {
        val replaced = replacedAtMs
        return when {
            // Already dropped, or looked up before the session was replaced: the current session has not been tried.
            resolvedAtMs == null || (replaced != null && resolvedAtMs < replaced) -> Step.ResolveAgain
            replaced == null || nowMs - replaced >= cooldownMs -> Step.NewSession
            else -> Step.GiveUp
        }
    }

    fun replacedAt(nowMs: Long) {
        replacedAtMs = nowMs
    }
}

internal data class TrailerErrorRecovery(
    val nextSource: TrailerPlaybackSource,
    val triedFreshSession: Boolean,
    val usedFreshSession: Boolean,
)

/**
 * Picks the next playable source after [failedSource] could not open:
 * 1. For a direct media URL that has not yet tried a fresh YouTube session, asks [replaceRefused]
 *    (which is gated by [TrailerSessionGate] to at most one session reset per cooldown).
 * 2. Otherwise walks [TrailerPlaybackSource.fallback] (narrowed single-variant HLS -> full HLS master -> progressive).
 * Returns null only once every option is spent.
 */
internal suspend fun resolveNextTrailerSourceAfterError(
    failedSource: TrailerPlaybackSource,
    triedFreshSession: Boolean,
    replaceRefused: suspend (TrailerPlaybackSource) -> TrailerPlaybackSource?,
): TrailerErrorRecovery? {
    var freshTried = triedFreshSession
    if (!freshTried && !failedSource.isHlsManifestStream()) {
        freshTried = true
        val fresh = runCatching { replaceRefused(failedSource) }.getOrNull()
        if (fresh != null) {
            return TrailerErrorRecovery(
                nextSource = fresh,
                triedFreshSession = true,
                usedFreshSession = true,
            )
        }
    }
    val fallback = failedSource.fallback ?: return null
    return TrailerErrorRecovery(
        nextSource = fallback,
        triedFreshSession = freshTried,
        usedFreshSession = false,
    )
}
