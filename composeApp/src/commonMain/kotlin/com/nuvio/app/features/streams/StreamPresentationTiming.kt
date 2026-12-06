package com.nuvio.app.features.streams

import co.touchlab.kermit.Logger
import kotlin.time.TimeSource

/**
 * Times the work between an addon's answer arriving and its rows being published: badge matching
 * (the user's badge pack, one regex per filter against every candidate string of every stream),
 * the debrid/scoring presentation, and the debrid cache check a group may wait on.
 *
 * Added 2026-12-05 to settle where 4.4 s went on a failover re-fetch of 118 streams (Provider
 * completed 03:50:32.098, Fetch completed 03:50:36.511, nothing logged between). One line per
 * presented group; the cost is two clock reads.
 */
internal object StreamPresentationTiming {
    private val log = Logger.withTag("StreamPresentTiming")

    inline fun <T> measure(block: () -> T): Pair<T, Long> {
        val started = TimeSource.Monotonic.markNow()
        val result = block()
        return result to started.elapsedNow().inWholeMilliseconds
    }

    fun report(
        path: String,
        group: AddonStreamGroup,
        rules: StreamBadgeRules,
        badgeMs: Long,
        presentationMs: Long,
    ) {
        if (group.streams.isEmpty()) return
        val (filters, markerFilters) = StreamBadgePresentation.filterCounts(rules)
        log.i {
            "$path addon=${group.addonName} streams=${group.streams.size} " +
                "badgeFilters=$filters (markers $markerFilters) badges=${badgeMs}ms " +
                "debridPresentation=${presentationMs}ms"
        }
    }

    fun reportCacheCheck(path: String, group: AddonStreamGroup, elapsedMs: Long) {
        log.i { "$path addon=${group.addonName} streams=${group.streams.size} debridCacheCheck=${elapsedMs}ms" }
    }
}
