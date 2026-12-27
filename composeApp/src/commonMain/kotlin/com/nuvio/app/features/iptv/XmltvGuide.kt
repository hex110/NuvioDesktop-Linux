package com.nuvio.app.features.iptv

import java.text.Normalizer
import kotlinx.serialization.Serializable

/**
 * A playlist's XMLTV guide, already cut down to that playlist's channels and a window around now.
 * [programmes]: XMLTV channel id (lower case) → programmes in start order.
 * [names]: normalised display name → id, for channels with no `tvg-id` (or one the guide lacks).
 * [loose]: fork:live-tv-guide-loose - the last try, for ids and names spelt almost alike: `i:` + [looseId] and
 * `n:` + [looseName] → id. A playlist's `TNTSport1.uk` is the guide's `tntsports1.uk`; "VIP: SKY SPORTS +" is "Sky Sports+".
 *
 * Ported from GoatTV's `XmltvGuide`.
 */
@Serializable
class XmltvGuide(
    val url: String,
    val fetchedAt: Long,
    val programmes: Map<String, List<IptvEpgEntry>>,
    val names: Map<String, String>,
    val loose: Map<String, String> = emptyMap(),
) {
    fun entriesFor(channel: IptvChannel): List<IptvEpgEntry> {
        val chCountry = channelCountry(channel)
        val norm = normalizeName(channel.name)
        val near = looseName(channel.name)
        val id = epgIdCandidates(channel.epgId).firstOrNull { it in programmes }
            ?: chCountry?.let { names["$it:$norm"] }
            ?: names[norm]?.takeIf { sameCountry(channel, it) }
            ?: channel.epgId?.let { loose["i:" + looseId(it)] }
            ?: chCountry?.let { loose["n:$it:$near"] }
            ?: loose["n:$near"]?.takeIf { sameCountry(channel, it) }
            ?: return emptyList()
        // Also cleans guides cached before build() did (see withoutOverlaps); cheap per channel.
        return programmes[id].orEmpty().withoutOverlaps()
    }

    /**
     * The same guide with one String per distinct title, description, kind and episode label, as
     * [build] makes it. A guide read back from the disk cache gets a fresh String for every one:
     * 183,000 titles for 52,000 distinct ones and 99,000 descriptions for 51,000 on one playlist
     * (2026-11-23), about 20 MB of extra live heap held for as long as Live TV's guide is.
     */
    fun sharingStrings(): XmltvGuide {
        val strings = HashMap<String, String>()
        fun share(value: String?): String? = value?.let { strings.getOrPut(it) { it } }
        val shared = HashMap<String, List<IptvEpgEntry>>(programmes.size * 2)
        for ((id, list) in programmes) {
            shared[id] = list.map { entry ->
                entry.copy(
                    title = share(entry.title)!!,
                    kind = share(entry.kind),
                    desc = share(entry.desc),
                    episode = share(entry.episode),
                )
            }
        }
        return XmltvGuide(url, fetchedAt, shared, names, loose)
    }

    companion object {
        /** Past programmes kept, for the guide grid (and catch-up later). */
        const val WINDOW_BEFORE_MS = 24 * 3600_000L
        const val WINDOW_AFTER_MS = 36 * 3600_000L

        private val PREFIX = Regex("""^[a-z]{2,3}\s*[:|]\s*""")
        private val COUNTRY_SUFFIX = Regex("""\.([a-z]{2,3})(?:@[^\s]+)?$""")
        private val SUPERSCRIPTS = Regex("""[⁰¹²³⁴⁵⁶⁷⁸⁹]+""")
        private val QUALITY = Regex("""\b(uhd|fhd|hd|sd|4k|hevc|h265|1080p?|720p?)\b""")
        private val NON_ALNUM = Regex("""[^a-z0-9]""")
        private val ACCENTS = Regex("""\p{Mn}+""")

        /**
         * The guide ids a channel's `tvg-id` may appear under, lower case, best first: as given,
         * then without an iptv-org feed suffix (`BBCOne.uk@SD` → `bbcone.uk`). iptv-org playlists
         * name the feed; the guides built from the same database (iptv-epg.org and others) do not.
         */
        fun epgIdCandidates(epgId: String?): List<String> {
            val id = epgId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return emptyList()
            val base = id.substringBefore('@')
            return if ('@' in id && base.isNotEmpty()) listOf(id, base) else listOf(id)
        }

        private val SPORTS = Regex("""sports""")
        private val NAME_PREFIX = Regex("""^\s*([A-Za-z]{2,3})\s*[:|]""")
        private val ALPHA3: Map<String, String> = java.util.Locale.getISOCountries().associateBy { java.util.Locale("", it).isO3Country.lowercase() }
        private val ALPHA2: Set<String> = java.util.Locale.getISOCountries().mapTo(HashSet()) { it.lowercase() }

        /** A two-letter country, "uk" for Britain (guides write `.uk`), from an id's suffix or a name's "IT:" / "UGA |". */
        private fun country(code: String?): String? {
            val c = code?.lowercase() ?: return null
            val two = when {
                c.length == 2 && c in ALPHA2 -> c
                c.length == 2 && c == "uk" -> "uk"
                c.length == 3 -> ALPHA3[c]?.lowercase()
                else -> null
            } ?: return null
            return if (two == "gb") "uk" else two
        }

        /** The channel's country: its `tvg-id`'s suffix (`Dave.uk`), else its name's prefix ("IT: Sky Sport"). */
        fun channelCountry(channel: IptvChannel): String? =
            channel.epgId?.substringBefore('@')?.substringAfterLast('.', "")?.let(::country)
                ?: NAME_PREFIX.find(channel.name)?.groupValues?.get(1)?.let(::country)

        /** The guide id's country suffix (`SkyCinemaAction.it@HD` -> `"it"`), or null. */
        private fun guideCountry(guideId: String): String? =
            country(guideId.substringBefore('@').substringAfterLast('.', "").takeIf { it.length in 2..3 })

        /**
         * fork:live-tv-guide-loose - a near-miss name only counts within one country: "IT: Sky Sport Football" is not
         * `skysportsfootball.uk`. Either side with no country it can tell passes.
         */
        fun sameCountry(channel: IptvChannel, guideId: String): Boolean {
            val mine = channelCountry(channel) ?: return true
            val theirs = guideCountry(guideId) ?: return true
            return mine == theirs
        }

        /**
         * fork:live-tv-guide-loose - an id with the small differences providers make between their playlist and their
         * own guide taken out: case, punctuation, a feed suffix, "Sports" for "Sport", "+" for "plus".
         */
        fun looseId(epgId: String): String =
            SPORTS.replace(NON_ALNUM.replace(epgId.trim().lowercase().substringBefore('@').replace("+", "plus"), ""), "sport")

        /** fork:live-tv-guide-loose - [normalizeName] with "Sports" for "Sport" and "+" read as "plus": "Sky Sports +" is "skysportplus". */
        fun looseName(name: String): String = SPORTS.replace(normalizeName(name.replace("+", " plus ")), "sport")

        /** "PT: RTP 1 HD" → "rtp1", "HBO Family HD ³.br" → "hbofamily": the same channel spelt differently in the playlist and the guide. */
        fun normalizeName(name: String): String {
            val plain = ACCENTS.replace(Normalizer.normalize(name.lowercase(), Normalizer.Form.NFD), "").trim()
            val noCountry = COUNTRY_SUFFIX.replace(plain) { m -> if (country(m.groupValues[1]) != null) "" else m.value }
            val noSup = SUPERSCRIPTS.replace(noCountry, "")
            return NON_ALNUM.replace(QUALITY.replace(PREFIX.replace(noSup.trim(), ""), ""), "")
        }

        /**
         * Reads the XMLTV keeping only the programmes of [channels] between [fromMs] and [toMs].
         * Ids compare lower-cased (playlists don't always keep the guide's case).
         */
        fun build(
            url: String,
            channels: List<IptvChannel>,
            fromMs: Long,
            toMs: Long,
            fetchedAt: Long,
            parse: (XmltvParser) -> Unit,
        ): XmltvGuide {
            val wantedIds = channels.flatMapTo(HashSet()) { epgIdCandidates(it.epgId) }
            // Only channels with no programmes by id need a name match; that is settled at the end.
            val channelNames = channels.mapTo(HashSet()) { normalizeName(it.name) }.apply { remove("") }
            val names = HashMap<String, String>()
            val nameIds = HashSet<String>()
            // fork:live-tv-guide-loose - what the near misses are looked up by (see [looseId], [looseName]).
            val looseIds = channels.mapNotNullTo(HashSet()) { c -> c.epgId?.takeIf { it.isNotBlank() }?.let(::looseId) }.apply { remove("") }
            val looseNames = channels.mapTo(HashSet()) { looseName(it.name) }.apply { remove("") }
            val loose = HashMap<String, String>()
            val programmes = HashMap<String, ArrayList<IptvEpgEntry>>()
            val titles = HashMap<String, String>() // titles repeat a lot: one String per title
            var kind: String? = null // of the programme being read, from its categories
            // fork:live-tv-stage - its details, kept only near now so a 16,000-channel guide stays small in memory.
            val detailFrom = fetchedAt - 12 * 3600_000L
            val detailTo = fetchedAt + 18 * 3600_000L
            val texts = HashMap<String, String>() // descriptions repeat (loops, repeats): one String per text
            var desc: String? = null
            var episode: String? = null
            var image: String? = null
            var year: Int? = null
            var flags = 0

            val parser = XmltvParser(
                onChannel = { id, displayNames ->
                    val lower = id.lowercase()
                    val gc = guideCountry(lower)
                    for (n in displayNames) {
                        val key = normalizeName(n)
                        if (key in channelNames) {
                            if (gc != null && "$gc:$key" !in names) {
                                names["$gc:$key"] = lower
                                nameIds += lower
                            }
                            if (key !in names) {
                                names[key] = lower
                                nameIds += lower
                            }
                        }
                        val near = looseName(n)
                        if (near in looseNames) {
                            if (gc != null && "n:$gc:$near" !in loose) {
                                loose["n:$gc:$near"] = lower
                                nameIds += lower
                            }
                            if ("n:$near" !in loose) {
                                loose["n:$near"] = lower
                                nameIds += lower
                            }
                        }
                    }
                    val nearId = looseId(id)
                    if (nearId in looseIds && "i:$nearId" !in loose) {
                        loose["i:$nearId"] = lower
                        nameIds += lower
                    }
                },
                wantsProgramme = { ch, start, end ->
                    kind = null
                    desc = null
                    episode = null
                    image = null
                    year = null
                    flags = 0
                    end > fromMs && start < toMs && ch.lowercase().let { it in wantedIds || it in nameIds }
                },
                onProgramme = { ch, start, end, title ->
                    val clean = IptvGuideText.clean(title)
                    val near = start in detailFrom..detailTo
                    if (clean.isNew) flags = flags or IptvGuideText.FLAG_NEW
                    if (clean.isLive) flags = flags or IptvGuideText.FLAG_LIVE
                    programmes.getOrPut(ch.lowercase()) { ArrayList() } += IptvEpgEntry(
                        title = titles.getOrPut(clean.name) { clean.name },
                        startMs = start,
                        endMs = end,
                        kind = kind,
                        desc = if (near) desc?.let { d -> texts.getOrPut(d) { d } } else null,
                        episode = episode ?: clean.episode,
                        image = if (near) image else null,
                        year = year,
                        flags = flags,
                    )
                    kind = null
                },
                onCategory = { category -> if (kind == null) kind = IptvProgrammeKind.of(category) },
                onDetail = { name, attrs, text ->
                    when (name) {
                        "desc" -> if (desc == null && text != null) desc = IptvGuideText.shortDesc(text)
                        "episode-num" -> if (text != null) IptvGuideText.episode(attrs["system"], text)?.let { if (episode == null || attrs["system"] == "xmltv_ns") episode = it }
                        "date" -> if (text != null) year = IptvGuideText.year(text)
                        "icon" -> attrs["src"]?.trim()?.takeIf { it.startsWith("http") }?.let { image = it }
                        "new", "premiere" -> flags = flags or IptvGuideText.FLAG_NEW
                        "live" -> flags = flags or IptvGuideText.FLAG_LIVE
                    }
                },
            )
            parse(parser)
            val cleaned = programmes.mapValues { (_, list) -> list.withoutOverlaps() }
            return XmltvGuide(url, fetchedAt, cleaned, names.filterValues { it in programmes }, loose.filterValues { it in programmes })
        }
    }
}
