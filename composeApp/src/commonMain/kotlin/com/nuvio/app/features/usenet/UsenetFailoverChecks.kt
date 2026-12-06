package com.nuvio.app.features.usenet

import com.nuvio.app.features.player.playerSourceIdentityKey
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** How many Usenet releases a failover checks at once (the engine takes four checks at a time). */
internal const val USENET_FAILOVER_CHECKS = 4

/** How many batches of checks one failover runs before it opens a release unchecked. */
internal const val USENET_FAILOVER_CHECK_ROUNDS = 3

/**
 * Checks the Usenet releases a failover would try next ([upcomingUsenetReleases], [checkUsenetReleases]),
 * batch after batch while every release of a batch fails, so the release it then opens is one that
 * passed or the last one left. The ranking runs off the UI thread: with a few hundred rows it takes
 * a few hundred milliseconds.
 */
internal suspend fun checkUpcomingUsenetReleases(
    tried: Set<String>,
    next: (Set<String>) -> StreamItem?,
    check: suspend (StreamItem) -> UsenetCheck,
) {
    repeat(USENET_FAILOVER_CHECK_ROUNDS) {
        val batch = withContext(Dispatchers.Default) { upcomingUsenetReleases(tried, next = next) }
        if (!checkUsenetReleases(batch, check)) return
    }
}

/**
 * The Usenet releases a failover would try next, in its order: [next] picks the best source not in
 * the keys it is given, as the failover would. Stops at the first source that is not Usenet, since
 * that one plays first whatever the releases after it do, and at [limit].
 */
internal fun upcomingUsenetReleases(
    tried: Set<String>,
    limit: Int = USENET_FAILOVER_CHECKS,
    next: (Set<String>) -> StreamItem?,
): List<StreamItem> {
    val skipped = tried.toMutableSet()
    val releases = mutableListOf<StreamItem>()
    while (releases.size < limit) {
        val stream = next(skipped) ?: break
        if (!stream.needsUsenetPreparation) break
        val key = stream.playerSourceIdentityKey() ?: break
        releases += stream
        skipped += key
    }
    return releases
}

/**
 * Checks [releases] at once instead of opening each in turn after the one before failed (about
 * 0.75 s each: its NZB, then its first articles). Returns once the best release that may open is
 * known: every one ranked above it was found to fail, and is recorded so ([UsenetEngine.check]),
 * so the failover's next pick skips them. The checks still running are cancelled. One release is
 * not checked: opening it finds the same thing. True when every release was checked and failed.
 */
internal suspend fun checkUsenetReleases(
    releases: List<StreamItem>,
    check: suspend (StreamItem) -> UsenetCheck,
): Boolean {
    if (releases.size < 2) return false
    return coroutineScope {
        val checks = releases.map { release -> async { check(release) } }
        var allFailed = true
        for (pending in checks) {
            if (pending.await() != UsenetCheck.FAILS) {
                allFailed = false
                break
            }
        }
        checks.forEach { it.cancel() }
        allFailed
    }
}
