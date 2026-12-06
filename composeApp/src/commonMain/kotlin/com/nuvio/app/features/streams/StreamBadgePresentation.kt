package com.nuvio.app.features.streams

import java.util.concurrent.ConcurrentHashMap
import java.util.stream.Collectors
import kotlin.concurrent.Volatile

object StreamBadgePresentation {
    /**
     * [matches] remembers each stream's badges by the exact text they were matched against, for
     * these filters only (it goes with them when the rules change). The same streams are badged
     * again and again: the picker re-presents a group when a cache check or torrent names land,
     * and failover and the player's Sources panel fetch the list the picker already badged.
     */
    private class FilterCache(
        val rules: StreamBadgeRules,
        val filters: List<CompiledStreamBadgeFilter>,
        val matches: ConcurrentHashMap<List<String>, List<StreamBadge>> = ConcurrentHashMap(),
    )

    @Volatile
    private var filterCache: FilterCache? = null

    /** Bounds [FilterCache.matches]; a few picker lists' worth. Cleared whole when it fills. */
    private const val MAX_REMEMBERED_STREAMS = 4_000

    /**
     * Below this many streams the list is matched on the calling thread. A big badge pack is ~20 µs
     * per pattern per text field (327 patterns, mostly ~2,000-character language alternations), so
     * 180 streams took 4-8 s on one thread before 2026-12-05; across cores it is a fraction of that.
     */
    private const val PARALLEL_MIN_STREAMS = 8

    /** Compiled filter count and how many of them read V2 markers; for the presentation timing log. */
    fun filterCounts(rules: StreamBadgeRules): Pair<Int, Int> {
        val filters = compiledFilters(rules).filters
        return filters.size to filters.count { it.readsMarkers }
    }

    fun apply(groups: List<AddonStreamGroup>, rules: StreamBadgeRules): List<AddonStreamGroup> {
        val cache = compiledFilters(rules)
        val filters = cache.filters
        if (filters.isEmpty()) return groups
        val withMarkers = filters.any { it.readsMarkers }
        return groups.map { group ->
            val badged = if (group.streams.size >= PARALLEL_MIN_STREAMS) {
                // Order is kept: a parallel map collected to a list stays in encounter order.
                group.streams.parallelStream()
                    .map { stream -> badge(stream, cache, withMarkers) }
                    .collect(Collectors.toList())
            } else {
                group.streams.map { stream -> badge(stream, cache, withMarkers) }
            }
            group.copy(streams = badged)
        }
    }

    private fun badge(stream: StreamItem, cache: FilterCache, withMarkers: Boolean): StreamItem {
        val candidates = StreamBadgeMatcher.badgeMatchCandidates(stream, withMarkers)
        val matchedBadges = cache.matches[candidates]
            ?: StreamBadgeMatcher.matchedBadges(candidates, cache.filters).also { matched ->
                if (cache.matches.size >= MAX_REMEMBERED_STREAMS) cache.matches.clear()
                cache.matches[candidates] = matched
            }
        return if (matchedBadges.isEmpty()) {
            stream
        } else {
            stream.copy(badges = mergeBadges(stream.badges, matchedBadges))
        }
    }

    // Each addon group is presented on its own with the same rules, so their regexes are
    // compiled once and reused until the rules change. Rules and filters are swapped together, so a
    // racing caller at worst compiles the same rules twice.
    private fun compiledFilters(rules: StreamBadgeRules): FilterCache {
        filterCache?.takeIf { it.rules == rules }?.let { return it }
        return FilterCache(rules, StreamBadgeMatcher.compile(rules)).also { filterCache = it }
    }

    private fun mergeBadges(existing: List<StreamBadge>, matched: List<StreamBadge>): List<StreamBadge> {
        if (existing.isEmpty()) return matched
        val seenKeys = existing.mapTo(mutableSetOf()) { it.dedupeKey() }
        return existing + matched.filter { badge -> seenKeys.add(badge.dedupeKey()) }
    }

    private fun StreamBadge.dedupeKey(): String =
        (imageURL.takeIf { it.isNotBlank() } ?: name).lowercase()
}
