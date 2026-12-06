package com.nuvio.app.features.iptv

/*
 * fork:live-tv-lineup - "Your 40": the whole of Live TV as a numbered lineup of about forty channels, like a
 * television. The numbers are positions in a stored list, so they never move by themselves; the viewer moves,
 * adds and removes. "Never again" takes a channel out of the lineup, the On Now wall and the lists for good
 * (search still finds it, and Settings brings it back). Pure Kotlin, tested by IptvLineupTest.
 */
object IptvLineupRules {
    /** The most channels in the lineup. */
    const val LIMIT = 40

    /** The sidebar section id of the lineup. */
    const val SECTION = "__lineup__"

    /** Whether [channel] is one of the channels thrown out ([never] holds the key of every copy). */
    fun isNever(channel: IptvMergedChannel, never: Set<String>): Boolean = channel.sources.any { it.key in never }

    /** [merged] without the channels thrown out. */
    fun visible(merged: List<IptvMergedChannel>, never: Set<String>): List<IptvMergedChannel> =
        if (never.isEmpty()) merged else merged.filterNot { isNever(it, never) }

    /** Banner/separator dummy entries providers insert inside categories ("##### AT&T RAW 60fps #####"). */
    private val SEPARATOR_NAME = Regex("""^[\s#*=\-~•|<>]{3,}|[\s#*=\-~•|<>]{3,}$""")

    /** FAST / ad-supported aggregator prefixes that flood playlists with hundreds of obscure channels. */
    private val FAST_PREFIX = Regex("""^\s*(?:at&t|pluto|samsung\s*tv|xumo|plex|tubi|roku|stirr|freevee|distrotv|rakuten|prime)\s*[:|\-]""", RegexOption.IGNORE_CASE)

    /** Timeshift channels (+1, +2) should lose to their main channel during auto-fill. */
    private val TIMESHIFT = Regex("""\+\s*[12]\b""")

    private val REGION_LEAD = Regex("""^\s*[|\[(]?\s*(?:uk|gb|us|usa|ca|can|au|aus|ie|irl|de|ger|fr|fra|es|esp|it|ita|nl|ned|pl|pol|pt|br|nz|4k|uhd|fhd|hd|sd|now|sky|vip)\s*[|\])\]:\-–•/]+\s*""", RegexOption.IGNORE_CASE)
    private val QUALITY_TAIL = Regex("""\b(?:4k|uhd|fhd|hd|sd|hevc|h\.?265|raw|60\s*fps|50\s*fps|vip|hq|lq|bk|backup|east|west|uk|us|usa|gb)\b""", RegexOption.IGNORE_CASE)
    private val NON_ALNUM = Regex("""[^a-z0-9&+]+""")

    /** Well-known flagship national broadcast networks per country (normalised base names). */
    private val FLAGSHIP_BY_REGION: Map<String, Set<String>> = mapOf(
        "GB" to setOf(
            "bbc one", "bbc 1", "bbc two", "bbc 2", "bbc three", "bbc 3", "bbc four", "bbc 4", "bbc news",
            "itv", "itv 1", "itv1", "itv 2", "itv2", "itv 3", "itv3", "itv 4", "itv4", "itvbe",
            "channel 4", "e4", "more4", "more 4", "film4", "film 4", "4seven",
            "channel 5", "5usa", "5star", "5action", "5select",
            "sky showcase", "sky max", "sky atlantic", "sky witness", "sky comedy", "sky crime",
            "sky documentaries", "sky nature", "sky arts", "sky sci fi", "sky history", "sky news",
            "sky sports main event", "sky sports premier league", "sky sports football", "sky sports f1",
            "sky sports action", "sky sports arena", "sky sports cricket", "sky sports golf",
            "sky sports tennis", "sky sports news", "sky sports mix", "sky sports +", "sky sports plus",
            "sky cinema premiere", "sky cinema hits", "sky cinema action", "sky cinema thriller",
            "sky cinema sci fi", "sky cinema comedy", "sky cinema drama", "sky cinema family", "sky cinema greats",
            "tnt sports 1", "tnt sports 2", "tnt sports 3", "tnt sports 4", "tnt sports ultimate",
            "eurosport 1", "eurosport 2", "dave", "u&dave", "gold", "u&gold", "alibi", "u&alibi",
            "drama", "u&drama", "w", "u&w", "yesterday", "u&yesterday", "quest",
            "discovery", "discovery channel", "national geographic", "nat geo", "history",
            "comedy central", "syfy", "mtv", "tlc", "crime investigation", "cbbc", "cbeebies",
        ),
        "US" to setOf(
            "abc", "cbs", "nbc", "fox", "pbs", "the cw", "cw",
            "hbo", "hbo 2", "hbo2", "hbo signature", "hbo family", "hbo zone",
            "showtime", "starz", "cinemax", "mgm+", "epix",
            "fx", "fxx", "fxm", "amc", "tnt", "tbs", "usa", "usa network",
            "espn", "espn 2", "espn2", "espn u", "espnu", "fs1", "fox sports 1", "fs2", "fox sports 2",
            "nfl network", "nba tv", "mlb network", "nhl network", "cbs sports network", "nbc sports",
            "cnn", "msnbc", "fox news", "cnbc", "bloomberg",
            "discovery", "discovery channel", "national geographic", "nat geo", "history", "history channel",
            "comedy central", "bravo", "syfy", "a&e", "hgtv", "food network", "tlc",
            "paramount network", "tcm", "turner classic movies", "lifetime", "hallmark", "hallmark channel",
            "cartoon network", "nickelodeon", "disney channel", "freeform", "mtv", "bet", "trutv", "ifc", "sundance",
        ),
        "CA" to setOf(
            "cbc", "ctv", "global", "citytv", "tsn 1", "tsn 2", "tsn 3", "tsn 4", "tsn 5",
            "sportsnet", "sportsnet one", "sportsnet 360", "cp24", "showcase", "crave", "hbo canada", "cbc news",
        ),
        "AU" to setOf(
            "abc", "seven", "7", "nine", "9", "ten", "10", "sbs",
            "fox sports", "fox cricket", "fox league", "fox footy", "sky news", "foxtel",
        ),
        "IE" to setOf(
            "rte one", "rte 1", "rte two", "rte 2", "virgin media one", "virgin media two", "virgin media three", "tg4",
        ),
        "DE" to setOf(
            "das erste", "ard", "zdf", "rtl", "prosieben", "pro 7", "sat 1", "sat1", "vox", "kabel eins", "rtl zwei",
            "sky one", "sky atlantic", "sky sport", "sky sport news", "sky cinema", "dazn 1", "dazn 2", "eurosport 1", "ntv", "welt",
        ),
        "FR" to setOf(
            "tf1", "france 2", "france 3", "france 5", "canal+", "canal plus", "m6", "arte", "w9", "tmc",
            "bfm tv", "rmc sport 1", "bein sports 1", "bein sports 2",
        ),
        "ES" to setOf(
            "la 1", "la 2", "antena 3", "cuatro", "telecinco", "la sexta", "lasexta", "movistar", "dazn 1", "dazn 2",
        ),
        "IT" to setOf(
            "rai 1", "rai 2", "rai 3", "canale 5", "italia 1", "rete 4", "la7", "sky uno", "sky sport", "sky cinema", "dazn",
        ),
        "NL" to setOf(
            "npo 1", "npo 2", "npo 3", "rtl 4", "rtl 5", "rtl 7", "sbs 6", "sbs6", "veronica", "ziggo sport", "espn 1",
        ),
    )

    private val ALL_FLAGSHIPS: Set<String> = FLAGSHIP_BY_REGION.values.flatten().toHashSet()

    fun isSeparatorChannel(name: String): Boolean {
        val trimmed = name.trim()
        return trimmed.isEmpty() || SEPARATOR_NAME.containsMatchIn(trimmed)
    }

    fun isFastAggregatorChannel(name: String): Boolean = FAST_PREFIX.containsMatchIn(name)

    fun isTimeshift(name: String): Boolean = TIMESHIFT.containsMatchIn(name)

    /** Normalised base network name: "UK: BBC One FHD 50fps" -> "bbc one". */
    fun normalisedNetworkName(raw: String): String {
        var s = raw.trim()
        // Strip leading country/quality prefix up to twice ("UK | 4K: BBC One").
        repeat(2) { s = REGION_LEAD.replace(s, "") }
        s = QUALITY_TAIL.replace(s, " ")
        s = NON_ALNUM.replace(s.lowercase(), " ").trim()
        return s
    }

    /** Flagship boost for well-known major broadcast networks in the viewer's preferred regions. */
    fun flagshipBonus(channelName: String, channelRegion: String?, preferredRegions: Set<String>): Int {
        if (isFastAggregatorChannel(channelName)) return 0
        val base = normalisedNetworkName(channelName)
        if (base.isEmpty()) return 0
        val regionsToCheck = if (channelRegion != null && (preferredRegions.isEmpty() || channelRegion in preferredRegions)) {
            listOf(channelRegion)
        } else {
            preferredRegions.toList()
        }
        val regionHit = regionsToCheck.any { r -> FLAGSHIP_BY_REGION[r]?.contains(base) == true }
        if (regionHit) return 120
        if (preferredRegions.isEmpty() && base in ALL_FLAGSHIPS) return 80
        return 0
    }

    /**
     * The first lineup: what is watched most and what is starred (a channel with plays first, then the starred),
     * then filled from what the triage kept, ranked by [priority] with optional [exclude] filter,
     * [dedupeKey] (to avoid duplicate feeds of the same network), and [categoryCap]/[kindCap] diversity caps
     * so no single category (e.g. AT&T FAST streams) swamps Your 40.
     */
    fun seed(
        merged: List<IptvMergedChannel>,
        refOf: (IptvChannel) -> String,
        plays: List<String>,
        favourites: Collection<String>,
        never: Set<String>,
        keptCategories: Set<String>?,
        limit: Int = LIMIT,
        priority: (IptvMergedChannel) -> Int = { 0 },
        exclude: (IptvMergedChannel) -> Boolean = { isSeparatorChannel(it.primary.name) },
        kindOf: ((IptvMergedChannel) -> IptvChannelKind)? = null,
        categoryCap: Int = Int.MAX_VALUE,
        kindCap: Int = Int.MAX_VALUE,
    ): List<String> {
        val allowed = visible(merged, never).filter { keptCategories.keeps(it) }
        val watched = plays.groupingBy { it }.eachCount()
        val starred = favourites.toHashSet()
        fun playCount(channel: IptvMergedChannel) = channel.sources.sumOf { watched[refOf(it)] ?: 0 }
        fun isStarred(channel: IptvMergedChannel) = channel.sources.any { refOf(it) in starred }
        val earned = allowed.filter { playCount(it) > 0 || isStarred(it) }
            .sortedWith(compareByDescending<IptvMergedChannel> { playCount(it) }.thenByDescending { isStarred(it) })
            .take(limit)
        val chosen = earned.toHashSet()
        val remaining = (limit - earned.size).coerceAtLeast(0)
        if (remaining == 0) return earned.map { it.primary.key }

        val ranked = allowed.filter { it !in chosen && !exclude(it) }
            .sortedByDescending(priority)

        val picked = ArrayList<IptvMergedChannel>(remaining)
        val overflow = ArrayList<IptvMergedChannel>()
        val seenNames = earned.mapTo(HashSet()) { normalisedNetworkName(it.primary.name) }
        val catCounts = HashMap<String, Int>()
        val kindCounts = HashMap<IptvChannelKind, Int>()
        earned.forEach { ch ->
            catCounts.merge(ch.primary.categoryId, 1, Int::plus)
            kindOf?.invoke(ch)?.let { kindCounts.merge(it, 1, Int::plus) }
        }

        for (ch in ranked) {
            if (picked.size >= remaining) break
            val base = normalisedNetworkName(ch.primary.name)
            val catCount = catCounts[ch.primary.categoryId] ?: 0
            val kind = kindOf?.invoke(ch)
            val kindCount = kind?.let { kindCounts[it] ?: 0 } ?: 0
            val dupName = base.length >= 2 && base in seenNames
            if (dupName || catCount >= categoryCap || kindCount >= kindCap) {
                overflow.add(ch)
            } else {
                picked.add(ch)
                if (base.length >= 2) seenNames.add(base)
                catCounts.merge(ch.primary.categoryId, 1, Int::plus)
                if (kind != null) kindCounts.merge(kind, 1, Int::plus)
            }
        }
        if (picked.size < remaining) {
            for (ch in overflow) {
                if (picked.size >= remaining) break
                picked.add(ch)
            }
        }
        return (earned + picked).map { it.primary.key }
    }

    /** The channels the stored keys stand for, in order; a key whose channel is gone is skipped. */
    fun resolve(lineup: List<String>, byKey: Map<String, IptvMergedChannel>): List<IptvMergedChannel> =
        lineup.mapNotNull { byKey[it] }.distinct()

    /** Every copy's key to its merged channel (the first one wins a key that two channels share). */
    fun keyIndex(merged: List<IptvMergedChannel>): Map<String, IptvMergedChannel> =
        buildMap { merged.forEach { channel -> channel.sources.forEach { putIfAbsent(it.key, channel) } } }

    /** [channel]'s place in the stored list, or -1. */
    fun position(lineup: List<String>, channel: IptvMergedChannel): Int {
        val keys = channel.sources.mapTo(HashSet()) { it.key }
        return lineup.indexOfFirst { it in keys }
    }

    /** The lineup with [channel] at the end; null when it is already full. */
    fun add(lineup: List<String>, channel: IptvMergedChannel, limit: Int = LIMIT): List<String>? {
        if (position(lineup, channel) >= 0) return lineup
        if (lineup.size >= limit) return null
        return lineup + channel.primary.key
    }

    fun remove(lineup: List<String>, channel: IptvMergedChannel): List<String> {
        val at = position(lineup, channel)
        return if (at < 0) lineup else lineup.filterIndexed { index, _ -> index != at }
    }

    /** [channel] [delta] places up (negative) or down; it stops at either end. */
    fun move(lineup: List<String>, channel: IptvMergedChannel, delta: Int): List<String> {
        val at = position(lineup, channel)
        if (at < 0) return lineup
        val to = (at + delta).coerceIn(0, lineup.lastIndex)
        if (to == at) return lineup
        val moved = lineup.toMutableList()
        moved.add(to, moved.removeAt(at))
        return moved
    }

    /** The keys of every copy of [channel], for the thrown-out set. */
    fun neverKeys(channel: IptvMergedChannel): Set<String> = channel.sources.mapTo(HashSet()) { it.key }

    /** The channel typed as [number] on the remote: the lineup's place [number], counted from 1. */
    fun byNumber(lineup: List<IptvChannel>, number: Int): IptvChannel? = lineup.getOrNull(number - 1)
}

/** What the channel menu can do. */
enum class IptvLineupAction(val label: String) {
    MoveUp("Move up"),
    MoveDown("Move down"),
    Add("Add to Your 40"),
    Remove("Take out of Your 40"),
    Never("Never again"),
    /** fork:live-tv-hide - out of every list, search and the guide too, until Settings > Live TV shows it again. */
    HideChannel("Hide this channel"),
    /** fork:live-tv-hide - the channel's whole group out of every list, search and the guide too. */
    HideGroup("Hide its group"),
    ;

    companion object {
        /** fork:live-tv-hide - offered under the lineup actions in every channel menu. */
        val HIDING: List<IptvLineupAction> = listOf(HideChannel, HideGroup)

        /**
         * The actions for a channel: [position] is its place in the lineup (-1 when out), [size] the lineup's length.
         * A full lineup offers no Add.
         */
        fun forChannel(position: Int, size: Int, limit: Int = IptvLineupRules.LIMIT): List<IptvLineupAction> = buildList {
            if (position >= 0) {
                if (position > 0) add(MoveUp)
                if (position < size - 1) add(MoveDown)
                add(Remove)
            } else if (size < limit) {
                add(Add)
            }
            add(Never)
        }
    }
}
