package com.nuvio.app.features.iptv

import com.nuvio.app.features.livescores.LiveMatch
import com.nuvio.app.features.livescores.MatchPhase
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.exp

/*
 * fork:live-tv-on-now - the Live TV tab led by what is on rather than by a channel list (Settings > Live TV >
 * On Now, off by default): live sport with its score, films with how far in they are, and the channels usually
 * watched at this hour. This file is the rules, pure Kotlin (tested by IptvOnNowTest); IptvOnNowScreen.kt draws them.
 */

/** What a guide's `<category>` says a programme is. Stored on [IptvEpgEntry.kind]. */
object IptvProgrammeKind {
    const val FILM = "film"
    const val SPORT = "sport"
    const val NEWS = "news"
    const val KIDS = "kids"

    private val ACCENTS = Regex("""\p{Mn}+""")

    private val film = listOf("movie", "film", "cinema", "pelicula")
    // Whole words: "cine" is also in "medicine", "luta" in "absolutamente".
    private val filmWord = Regex("""\bcine\b""")
    private val sportWord = Regex("""\b(lutas?|volei(bol)?|tenis|corridas?|jogos)\b""")
    private val sport = listOf(
        "sport", "football", "soccer", "rugby", "cricket", "tennis", "golf", "boxing", "motorsport", "formula",
        "basketball", "baseball", "darts", "snooker", "cycling", "athletics", "hockey", "racing", "wrestling", "martial",
        "esporte", "deporte", "futebol", "futbol", "basquete",
    )
    private val news = listOf("news", "current affairs", "noticia", "jornalismo", "jornal")
    private val kids = listOf("children", "kids", "infantil", "desenho", "ninos")

    /** The kind [category] names, or null. "Sports documentary" style categories count as what they are about. */
    fun of(category: String): String? {
        val text = ACCENTS.replace(Normalizer.normalize(category, Normalizer.Form.NFKD), "").lowercase()
        return when {
            sport.any { it in text } || sportWord.containsMatchIn(text) -> SPORT
            film.any { it in text } || filmWord.containsMatchIn(text) -> FILM
            news.any { it in text } -> NEWS
            kids.any { it in text } -> KIDS
            else -> null
        }
    }
}

/** A merged channel with the guide's programmes for it from about now onwards, in start order. */
class IptvChannelNow(
    val channel: IptvMergedChannel,
    val entries: List<IptvEpgEntry>,
    /** The provider category it sits in ("UK | Movies"); what a programme is can hang on it. */
    val categoryName: String = "",
) {
    fun current(now: Long): IptvEpgEntry? = entries.firstOrNull { it.startMs <= now && it.endMs > now }
    fun next(now: Long): IptvEpgEntry? = entries.firstOrNull { it.startMs > now }
}

/** A programme on a channel: on now, or about to start. */
data class IptvWallProgramme(val channel: IptvMergedChannel, val entry: IptvEpgEntry) {
    fun onNow(now: Long): Boolean = entry.startMs <= now && entry.endMs > now
}

object IptvOnNow {
    /** A film or match starting within this long is listed with what is already on. */
    const val SOON_MS = 30 * 60_000L

    private const val MINUTE = 60_000L
    private val ACCENTS = Regex("""\p{Mn}+""")
    private val filmPlace = Regex("""\b(movies?|films?|filmes?|peliculas?|cinema|cine|kino|telecine|hbo|megapix|cinemax|tcm|amc)\b""")
    private val sportPlace = Regex("""\b(sports?|esportes?|deportes?|espn|dazn|eurosport|bein|racing|golf|cricket|nba|wnba|nfl|nhl|mlb|ufc|wwe|f1|tennis|tenis|football|futebol|futbol|rugby|sportv|combate|bandsports|band sports|caze ?tv|xsports|nsports|sportynet|lutas|jogos)\b""")
    /** Brazil's football channels ("Premiere 2", "BR: Premiere Clubes"); "Sky Cinema Premiere" is a film channel. */
    private val premiereChannel = Regex("""^(?:\W*[a-z]{2}\W+)?premiere\b""")
    private val filmLead = Regex("""^\s*(film|movie|filme|pel[ií]cula)\s*[:\-]\s*""", RegexOption.IGNORE_CASE)
    private val titleLead = Regex("""^\s*(new|live|ao vivo|en vivo|film|movie|filme|pel[ií]cula|premiere|estreia)\s*[:\-]\s*""", RegexOption.IGNORE_CASE)
    private val titleYear = Regex("""\s*[(\[]\s*((?:19|20)\d{2})\s*[)\]]\s*$""")
    // "Flamengo x Palmeiras", but not "The X Factor" or "American History X".
    private val versus = Regex("""\b(v|vs|versus)\b|(?<!\bthe)\sx\s+\S""")

    private fun fold(text: String): String = ACCENTS.replace(Normalizer.normalize(text, Normalizer.Form.NFKD), "").lowercase()

    private fun place(programme: IptvChannelNow): String = fold(programme.channel.primary.name + " " + programme.categoryName)

    /**
     * Whether [entry] is a film: the guide says so, its title says so ("Film: Heat"), or it is feature length on a
     * film channel or in a film category (a guide with no categories still has "UK | Movies").
     */
    fun isFilm(entry: IptvEpgEntry, on: IptvChannelNow): Boolean {
        val minutes = (entry.endMs - entry.startMs) / MINUTE
        if (entry.kind == IptvProgrammeKind.FILM) return minutes >= 45
        if (entry.kind != null) return false
        if (filmLead.containsMatchIn(Normalizer.normalize(entry.title, Normalizer.Form.NFC))) return true
        return minutes in 70..240 && filmPlace.containsMatchIn(place(on))
    }

    /** Whether [entry] is sport: the guide says so, or it is on a sports channel or in a sports category. */
    fun isSport(entry: IptvEpgEntry, on: IptvChannelNow): Boolean {
        if (entry.kind == IptvProgrammeKind.SPORT) return true
        if (entry.kind != null) return false
        val place = place(on)
        return sportPlace.containsMatchIn(place) || (premiereChannel.containsMatchIn(place) && !filmPlace.containsMatchIn(place))
    }

    /** Sport that is an event rather than a studio show: "Live: ...", or one side against another. */
    fun looksLikeEvent(title: String): Boolean {
        val text = fold(title)
        // fork:live-tv-us-sports - US guides write "Away at Home" / "AWY @ HOM" instead of a versus.
        return text.startsWith("live") ||
            text.startsWith("ao vivo") ||
            text.startsWith("en vivo") ||
            versus.containsMatchIn(text) ||
            IptvTeamRules.teamsIn(title, null).isNotEmpty()
    }

    /** A guide title as something to look up: "New: Heat (1995)" is "Heat", 1995. */
    fun filmQuery(title: String): Pair<String, Int?> {
        var text = Normalizer.normalize(title.trim(), Normalizer.Form.NFC)
        while (true) {
            val stripped = titleLead.replace(text, "")
            if (stripped == text) break
            text = stripped
        }
        val year = titleYear.find(text)?.groupValues?.get(1)?.toIntOrNull()
        return titleYear.replace(text, "").trim() to year
    }

    /**
     * Every copy of each programme, the best first: on now beats about to start, then the copy marked live
     * (fork:live-tv-sport-art: "ᴸⁱᵛᵉ" and "(Live)" do not make another programme), then the better copy of the channel.
     */
    private fun copies(found: List<IptvWallProgramme>, now: Long): List<List<IptvWallProgramme>> =
        found.groupBy { IptvSportTitle.sameKey(filmQuery(it.entry.title).first) }.values.map { same ->
            same.sortedWith(
                compareByDescending<IptvWallProgramme> { it.onNow(now) }
                    .thenByDescending { IptvSportTitle.markedLive(it.entry.title) }
                    .thenByDescending { IptvChannelMerge.rank(it.channel.primary.name) },
            )
        }

    /** One programme per title (see [copies]). */
    private fun dedupe(found: List<IptvWallProgramme>, now: Long): List<IptvWallProgramme> = copies(found, now).map { it.first() }

    /** fork:live-tv-sport-art - for each sport programme [sport] lists, the other channels showing it, by name. */
    fun sportCopies(channels: List<IptvChannelNow>, now: Long): Map<IptvWallProgramme, List<String>> =
        copies(gather(channels, now, ::isSport), now).associate { same ->
            val best = same.first()
            best to same.drop(1).map { it.channel.primary.name }.filter { it.isNotBlank() && it != best.channel.primary.name }.distinct()
        }

    private fun gather(channels: List<IptvChannelNow>, now: Long, wanted: (IptvEpgEntry, IptvChannelNow) -> Boolean): List<IptvWallProgramme> =
        channels.flatMap { on ->
            on.entries.asSequence()
                .filter { it.endMs > now && it.startMs <= now + SOON_MS && wanted(it, on) }
                .map { IptvWallProgramme(on.channel, it) }
                .toList()
        }

    /** Films on now, the most recently started first (the easiest to join), then the ones about to start. */
    fun films(channels: List<IptvChannelNow>, now: Long): List<IptvWallProgramme> =
        dedupe(gather(channels, now, ::isFilm), now).sortedWith(
            compareByDescending<IptvWallProgramme> { it.onNow(now) }
                .thenBy { if (it.onNow(now)) now - it.entry.startMs else it.entry.startMs - now },
        )

    /** Sport on now or about to start: events before studio shows, then by channel order. */
    fun sport(channels: List<IptvChannelNow>, now: Long): List<IptvWallProgramme> =
        dedupe(gather(channels, now, ::isSport), now).sortedWith(
            compareByDescending<IptvWallProgramme> { looksLikeEvent(it.entry.title) }
                .thenByDescending { it.onNow(now) }
                .thenBy { it.channel.primary.num },
        )
}

/** One time a channel was put on, for [IptvUsuals]. [ref] is `playlistId:channelKey`. */
@kotlinx.serialization.Serializable
data class IptvPlay(val ref: String, val at: Long)

/** The channels usually watched around this time: what "Your channels" leads with. */
object IptvUsuals {
    const val MAX_PLAYS = 600
    private const val DAY_MS = 24 * 3_600_000L

    /**
     * Channel refs, the likeliest first. A play counts fully within an hour of this time of day, half within two,
     * a little otherwise; half as much again on the same weekday; and less the older it is (a month halves it,
     * roughly), so last winter's habits fade.
     */
    fun rank(plays: List<IptvPlay>, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<String> {
        if (plays.isEmpty()) return emptyList()
        val today = Instant.ofEpochMilli(now).atZone(zone)
        val minuteNow = today.hour * 60 + today.minute
        val scores = HashMap<String, Double>()
        for (play in plays) {
            val then = Instant.ofEpochMilli(play.at).atZone(zone)
            val apart = abs(then.hour * 60 + then.minute - minuteNow).let { minOf(it, 24 * 60 - it) }
            val hour = when {
                apart <= 60 -> 1.0
                apart <= 120 -> 0.5
                else -> 0.15
            }
            val weekday = if (then.dayOfWeek == today.dayOfWeek) 1.5 else 1.0
            val age = exp(-((now - play.at).coerceAtLeast(0L).toDouble() / DAY_MS) / 43.0)
            scores[play.ref] = (scores[play.ref] ?: 0.0) + hour * weekday * age
        }
        return scores.entries.sortedByDescending { it.value }.map { it.key }
    }
}

/** Finding the channel a match is on, from the guide's titles ("Live: Man Utd v Real Sociedad"). */
object IptvSportMatch {
    private val ACCENTS = Regex("""\p{Mn}+""")
    private val SPLIT = Regex("""[^a-z0-9]+""")

    /** Words in a club's name that a guide title leaves out. */
    private val filler = setOf("fc", "afc", "cf", "sc", "ac", "as", "fk", "bk", "sk", "cd", "ud", "rc", "club", "the", "de", "and")

    /** Short forms a guide uses, to the word the feed uses. */
    private val alias = mapOf(
        "utd" to "united", "man" to "manchester", "spurs" to "tottenham", "hotspur" to "tottenham",
        "wolves" to "wolverhampton", "st" to "saint", "nottm" to "nottingham", "sheff" to "sheffield",
        "psg" to "paris", "inter" to "internazionale", "boro" to "middlesbrough",
    )

    fun words(text: String): List<String> {
        val plain = ACCENTS.replace(Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD), "")
        return plain.split(SPLIT).filter { it.isNotEmpty() }.map { alias[it] ?: it }
    }

    private fun same(a: String, b: String): Boolean {
        if (a == b) return true
        val (short, long) = if (a.length <= b.length) a to b else b to a
        // "man" for "manchester", "wed" for "wednesday": a guide's cut-down word.
        return short.length >= 3 && long.startsWith(short)
    }

    private fun namedBy(title: List<String>, name: String): Boolean {
        val wanted = words(name).filter { it !in filler }.distinct()
        return wanted.isNotEmpty() && wanted.all { word -> title.any { same(it, word) } }
    }

    /** Whether [title] names the team, by its full name or its short one. */
    fun mentions(title: String, name: String, shortName: String = name): Boolean {
        // "Live" is never part of a side's name, and as a cut-down word it would stand for "Liverpool".
        val titleWords = words(title).filter { it != "live" }
        return namedBy(titleWords, name) || (shortName != name && namedBy(titleWords, shortName))
    }

    /** Words that make a programme about a match rather than the match itself. */
    private val notTheGame = setOf("highlights", "review", "reaction", "rewind", "classic", "classics", "replay", "repeat", "goals")

    /** How sure a channel is to be showing a match. Declared best first. */
    enum class Level(val label: String?) {
        /** The viewer picked it (Fix Channel): for this game, or for one of the teams. */
        Pinned(null),

        /** Both sides in the title. */
        Showing(null),

        /** One side and "live" (guides shorten "Live Football: Man Utd"). */
        Maybe("Maybe"),
    }

    /** fork:live-tv-sports-hub - a channel showing a match, and how sure that is. */
    data class Candidate(val programme: IptvWallProgramme, val level: Level)

    /** Words that put two sides against each other in a channel's name ("Arsenal v Chelsea", "LAL @ BOS"). */
    private val versusWords = setOf("v", "vs", "versus")

    /**
     * fork:live-tv-sport-names - channel names in the form [candidatesFor] compares, worked out once per build.
     *
     * Add-on and event playlists often name a channel for the game it carries ("EPL 03: Arsenal vs Chelsea 15:00")
     * and give it no guide, so a match is looked for in the names as well as in the guide's titles. Names that cannot
     * be a game are left out here: one word ("Arsenal"), or a word such as "highlights".
     */
    class ChannelNames(channels: List<IptvMergedChannel>) {
        internal class Named(val channel: IptvMergedChannel, val names: List<List<String>>, val versus: Boolean)

        internal val named: List<Named> = channels.mapNotNull { channel ->
            val raw = channel.sources.asSequence().map { it.name }.filter(String::isNotBlank).distinct().toList()
            var versus = false
            val names = raw.mapNotNull { name ->
                val all = words(name)
                if (all.any { it in notTheGame }) return@mapNotNull null
                val kept = all.filter { it != "live" }
                if (kept.size < 2) return@mapNotNull null
                if ('@' in name || kept.any { it in versusWords }) versus = true
                kept
            }
            if (names.isEmpty()) null else Named(channel, names, versus)
        }

        companion object {
            @Volatile private var last: Pair<List<IptvMergedChannel>, ChannelNames>? = null

            /** The names of [channels], worked out once per list: the pages rebuild every 30 s, the list rarely changes. */
            fun of(channels: List<IptvMergedChannel>): ChannelNames {
                last?.let { (list, names) -> if (list === channels) return names }
                return ChannelNames(channels).also { last = channels to it }
            }
        }
    }

    /**
     * Channels whose name names [match]: both sides, or one side and a "v", "vs" or "@" (the other spelt in a way the
     * feed does not recognise). A club's own channel ("Arsenal TV") names one side and no opponent, so it is not one.
     */
    private fun namedChannels(match: LiveMatch, names: ChannelNames, skipUids: Set<Int>, now: Long): List<Candidate> {
        val start = match.startEpochMs ?: now
        val live = match.phase == MatchPhase.Live || match.phase == MatchPhase.HalfTime
        val begins = if (live) minOf(start, now) else start
        return names.named.mapNotNull { named ->
            if (named.channel.primary.uid in skipUids) return@mapNotNull null
            val level = named.names.mapNotNull { title ->
                val home = namedBy(title, match.home.name) || (match.home.shortName != match.home.name && namedBy(title, match.home.shortName))
                val away = namedBy(title, match.away.name) || (match.away.shortName != match.away.name && namedBy(title, match.away.shortName))
                when {
                    home && away -> Level.Showing
                    (home || away) && named.versus -> Level.Maybe
                    else -> null
                }
            }.minByOrNull { it.ordinal } ?: return@mapNotNull null
            val programme = IptvWallProgramme(
                named.channel,
                IptvEpgEntry(IptvSportLinks.matchLabel(match), begins, begins + 2 * 3_600_000L, IptvProgrammeKind.SPORT),
            )
            Candidate(programme, level)
        }
    }

    /**
     * fork:live-tv-sports-hub - every channel showing [match], the best first. Only programmes on at kick-off (or on
     * now, once the match has begun) count, so "Match of the Day" later that night and the classic repeat do not.
     * Order: [Level], on now before about to start, the viewer's usual channels ([usualUids], likeliest first), the
     * copy marked live, then the better copy of the channel. One entry per channel.
     *
     * Fix Channel ([IptvSportLinks]): [pinned] channels come first, in the order given, whatever their guide says (with
     * no programme of their own at that time they get one made up from the match); [excludedUids] are left out.
     *
     * [names]: channels whose own name names the match count too, with a programme made up from the match
     * ([ChannelNames]). A channel the guide already places comes from the guide.
     */
    fun candidatesFor(
        match: LiveMatch,
        programmes: List<IptvWallProgramme>,
        now: Long,
        usualUids: List<Int> = emptyList(),
        pinned: List<IptvMergedChannel> = emptyList(),
        excludedUids: Set<Int> = emptySet(),
        names: ChannelNames? = null,
    ): List<Candidate> {
        val start = match.startEpochMs ?: now
        val live = match.phase == MatchPhase.Live || match.phase == MatchPhase.HalfTime
        // Before kick-off: on at kick-off, allowing for a broadcast that starts a little after the listed time.
        val from = if (live) now - 5 * 60_000L else start
        val to = if (live) now + 5 * 60_000L else start + 20 * 60_000L
        val usual = usualUids.withIndex().associate { (i, uid) -> uid to i }
        val around = programmes.filter { it.entry.endMs > from && it.entry.startMs < to && it.channel.primary.uid !in excludedUids }
        val picked = pinned.asSequence()
            .filter { it.primary.uid !in excludedUids }
            .distinctBy { it.primary.uid }
            .map { channel ->
                val own = around.filter { it.channel.primary.uid == channel.primary.uid }
                    .maxByOrNull { if (mentions(it.entry.title, match.home.name, match.home.shortName) || mentions(it.entry.title, match.away.name, match.away.shortName)) 1 else 0 }
                val begins = if (live) minOf(start, now) else start
                Candidate(own ?: IptvWallProgramme(channel, IptvEpgEntry(IptvSportLinks.matchLabel(match), begins, begins + 2 * 3_600_000L, IptvProgrammeKind.SPORT)), Level.Pinned)
            }
            .toList()
        val pickedUids = picked.mapTo(HashSet()) { it.programme.channel.primary.uid }
        // After the guide's own candidates, so a sort tie keeps the channel's real programme.
        val byName = names?.let { namedChannels(match, it, excludedUids + pickedUids, now) }.orEmpty()
        return picked + (around.asSequence()
            .filter { it.channel.primary.uid !in pickedUids }
            .mapNotNull { programme ->
                val title = programme.entry.title
                val titleWords = words(title)
                if (titleWords.any { it in notTheGame }) return@mapNotNull null
                val home = mentions(title, match.home.name, match.home.shortName)
                val away = mentions(title, match.away.name, match.away.shortName)
                val level = when {
                    home && away -> Level.Showing
                    (home || away) && ("live" in titleWords || IptvSportTitle.markedLive(title)) -> Level.Maybe
                    else -> return@mapNotNull null
                }
                Candidate(programme, level)
            } + byName)
            .sortedWith(
                compareBy<Candidate> { it.level.ordinal }
                    .thenByDescending { it.programme.onNow(now) }
                    .thenBy { usual[it.programme.channel.primary.uid] ?: Int.MAX_VALUE }
                    .thenByDescending { IptvSportTitle.markedLive(it.programme.entry.title) }
                    .thenByDescending { IptvChannelMerge.rank(it.programme.channel.primary.name) },
            )
            .distinctBy { it.programme.channel.primary.uid }
            .distinctBy { it.programme.channel.primary.name.trim().lowercase().ifEmpty { "uid:${it.programme.channel.primary.uid}" } }
            .filter { rest -> picked.none { it.programme.channel.primary.name.isNotBlank() && it.programme.channel.primary.name.equals(rest.programme.channel.primary.name, ignoreCase = true) } }
            .toList()
    }

    /** The best channel showing [match], if the guide has one (see [candidatesFor]). */
    fun programmeFor(
        match: LiveMatch,
        programmes: List<IptvWallProgramme>,
        now: Long,
        usualUids: List<Int> = emptyList(),
        pinned: List<IptvMergedChannel> = emptyList(),
        excludedUids: Set<Int> = emptySet(),
        names: ChannelNames? = null,
    ): IptvWallProgramme? = candidatesFor(match, programmes, now, usualUids, pinned, excludedUids, names).firstOrNull()?.programme
}

/** A link into the provider's recordings: [url] plays from [startMs], the asked-for start as near as the link can name it. */
data class IptvCatchupLink(val url: String, val startMs: Long, val format: String)

/** Start over: playing a programme from its beginning out of the provider's recordings ("catch-up"). */
object IptvCatchup {
    private val START: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd:HH-mm")

    /** The copy of [channel] the provider records, if any: Xtream says per channel, an M3U with `catchup` attributes. */
    fun source(playlist: IptvPlaylist, channel: IptvMergedChannel): IptvChannel? = when (playlist.type) {
        IptvPlaylistType.Xtream -> channel.sources.firstOrNull { it.archiveDays > 0 && it.streamId != null }
        IptvPlaylistType.M3u -> channel.sources.firstOrNull { it.archiveDays > 0 && IptvM3uCatchup.supports(it) }
        IptvPlaylistType.Stalker, IptvPlaylistType.Addon -> null
    }

    /** Whether [entry] has begun and is still inside the days the provider keeps. */
    fun available(playlist: IptvPlaylist, channel: IptvMergedChannel, entry: IptvEpgEntry, now: Long): Boolean {
        val source = source(playlist, channel) ?: return false
        return entry.startMs < now - 60_000L && now - entry.startMs < source.archiveDays * 24 * 3_600_000L
    }

    /**
     * The link that plays [entry] from its start. [serverZone] is the account's time zone (the panel reads the
     * start in its own local time); null or unknown means UTC.
     */
    fun url(playlist: IptvPlaylist, source: IptvChannel, entry: IptvEpgEntry, serverZone: String?): String? =
        link(playlist, source, entry, serverZone)?.url

    /**
     * The link that plays [entry] from [fromMs] (a seek inside the recording) to its end. Xtream names the start to
     * the minute, so the link can start up to a minute early; [IptvCatchupLink.startMs] says where.
     */
    fun link(
        playlist: IptvPlaylist,
        source: IptvChannel,
        entry: IptvEpgEntry,
        serverZone: String?,
        fromMs: Long = entry.startMs,
        nowMs: Long = System.currentTimeMillis(),
    ): IptvCatchupLink? {
        val from = fromMs.coerceIn(entry.startMs, maxOf(entry.startMs, entry.endMs - 60_000L))
        return when (playlist.type) {
            IptvPlaylistType.Xtream -> {
                val id = source.streamId ?: return null
                val zone = serverZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.of("UTC")
                val start = from - Math.floorMod(from, 60_000L)
                val minutes = ((entry.endMs - start + 59_999L) / 60_000L).toInt().coerceIn(1, 12 * 60)
                val url = XtreamUrls.timeshiftUrl(playlist, id, START.format(Instant.ofEpochMilli(start).atZone(zone)), minutes)
                IptvCatchupLink(url, start, IptvStreamFormat.TS)
            }
            IptvPlaylistType.M3u -> IptvM3uCatchup.link(source, from, entry.endMs, nowMs)
            IptvPlaylistType.Stalker, IptvPlaylistType.Addon -> null
        }
    }
}

/** One tile of the wall. [key] is stable while the tile stands for the same thing. */
sealed interface IptvWallItem {
    val key: String

    /**
     * A followed match with its score, and the channels showing it, the best first (fork:live-tv-sports-hub; empty when
     * the guide has nothing). [programme] is the one OK plays.
     */
    data class Match(val match: LiveMatch, val channels: List<IptvSportMatch.Candidate> = emptyList()) : IptvWallItem {
        override val key: String get() = "match:${match.id}"
        val programme: IptvWallProgramme? get() = channels.firstOrNull()?.programme
        val level: IptvSportMatch.Level? get() = channels.firstOrNull()?.level
    }

    /** A film or a sport programme from the guide. */
    data class Programme(
        val programme: IptvWallProgramme,
        val film: Boolean,
        /** fork:live-tv-decide - "SAFE", "STARTS SOON", "WILDCARD" on the Three things cards. */
        val tag: String? = null,
        /** fork:live-tv-decide - minutes the programme runs over what was dialled (shown dimmed); 0 = fits. */
        val over: Int = 0,
        /** fork:live-tv-sport-art - other channels showing the same programme, by name. */
        val alsoOn: List<String> = emptyList(),
    ) : IptvWallItem {
        override val key: String get() = "programme:${programme.channel.primary.uid}:${programme.entry.startMs}:${tag.orEmpty()}"
    }

    /** fork:live-tv-decide - a button tile: the minutes dial, Reshuffle. [id] says which. */
    data class Action(val id: String, val label: String, val note: String?, val selected: Boolean, val enabled: Boolean) : IptvWallItem {
        override val key: String get() = "action:$id"
    }

    /** fork:live-tv-decide - a tile with only words: an empty card, a follow the guide has nothing for. */
    data class Note(val id: String, val title: String, val text: String) : IptvWallItem {
        override val key: String get() = "note:$id"
    }

    /** A channel with what it is showing, for "Your channels". */
    data class Channel(val channel: IptvMergedChannel, val entry: IptvEpgEntry?) : IptvWallItem {
        override val key: String get() = "channel:${channel.primary.uid}"
    }
}

/** A titled row of the wall, [columns] tiles wide; a long list is several rows, only the first titled. */
data class IptvWallRow(val title: String?, val note: String?, val columns: Int, val items: List<IptvWallItem>)

class IptvWallModel(
    val sport: List<IptvWallItem>,
    val films: List<IptvWallItem.Programme>,
    val usuals: List<IptvWallItem.Channel>,
    /** How many of [sport] are matches with a score. */
    val matchCount: Int,
    /** fork:live-tv-departure - the departure board's buckets (empty with the switch off). */
    val soon: List<IptvDepartureBucket> = emptyList(),
    /** fork:live-tv-decide - the rows of the Decide for me sections, ready made (see [IptvDecide.sections]). */
    val sections: Map<String, List<IptvWallRow>> = emptyMap(),
) {
    private fun matches(item: IptvWallItem, needle: String): Boolean = when (item) {
        is IptvWallItem.Match -> item.match.home.name.contains(needle, true) || item.match.away.name.contains(needle, true) ||
            item.programme?.channel?.primary?.name?.contains(needle, true) == true
        is IptvWallItem.Programme -> item.programme.entry.title.contains(needle, true) || item.programme.channel.primary.name.contains(needle, true)
        is IptvWallItem.Channel -> item.channel.primary.name.contains(needle, true) || item.entry?.title?.contains(needle, true) == true
        is IptvWallItem.Action -> false
        is IptvWallItem.Note -> item.title.contains(needle, true)
    }

    private fun rowsOf(title: String, note: String?, columns: Int, items: List<IptvWallItem>): List<IptvWallRow> =
        items.chunked(columns).mapIndexed { index, chunk -> IptvWallRow(title.takeIf { index == 0 }, note.takeIf { index == 0 }, columns, chunk) }

    /** The rows of [section], narrowed to [query] (a title, a team or a channel name) when it is not blank. */
    fun rows(section: String, query: String = ""): List<IptvWallRow> {
        sections[section]?.let { return it }
        val needle = query.trim()
        fun <T : IptvWallItem> List<T>.narrowed(): List<T> = if (needle.isEmpty()) this else filter { matches(it, needle) }
        val sportNote = when {
            sport.isEmpty() -> null
            matchCount > 0 -> if (matchCount == 1) "1 match" else "$matchCount matches"
            else -> "from the guide"
        }
        val filmNote = if (films.isEmpty()) null else "${films.size} on now or starting soon"
        return when (section) {
            IptvWall.SOON -> soon.flatMap { bucket ->
                rowsOf(bucket.label, null, 3, bucket.programmes.map { IptvWallItem.Programme(it, film = false) }.narrowed())
            }
            IptvWall.SPORT -> rowsOf("Sport", sportNote, 4, sport.narrowed())
            IptvWall.FILMS -> rowsOf("Films", filmNote, 6, films.narrowed())
            else -> buildList {
                sport.narrowed().take(4).takeIf { it.isNotEmpty() }?.let { add(IptvWallRow("Live sport", sportNote, 4, it)) }
                films.narrowed().take(3).takeIf { it.isNotEmpty() }?.let { add(IptvWallRow("Films", filmNote, 3, it)) }
                usuals.narrowed().take(4).takeIf { it.isNotEmpty() }?.let { add(IptvWallRow("Your channels", "what you usually watch around now", 4, it)) }
            }
        }
    }
}

object IptvWall {
    /** Sidebar sections that show the wall instead of a channel list. Not in [IptvGroups]: the player's switcher has no use for them. */
    const val ON_NOW = "__onnow__"
    const val SPORT = "__sport__"
    const val FILMS = "__films__"
    const val SOON = "__soon__"
    val SECTIONS = setOf(ON_NOW, SPORT, FILMS, SOON) + IptvDecide.SECTIONS

    private const val MAX_FILMS = 30
    private const val MAX_SPORT = 24

    /**
     * [channels]: every merged channel the guide knows something about. [matches]: the live scores' followed matches
     * (empty with live scores off). [usuals]: the channels for "Your channels", likeliest first.
     */
    fun build(
        channels: List<IptvChannelNow>,
        matches: List<LiveMatch>,
        usuals: List<IptvMergedChannel>,
        now: Long,
        /** fork:live-tv-departure */
        soon: List<IptvDepartureBucket> = emptyList(),
        sections: Map<String, List<IptvWallRow>> = emptyMap(),
        /** fork:live-tv-sports-hub - Fix Channel for a match: the channels it is pinned to, and the uids it is not on. */
        fix: (LiveMatch) -> Pair<List<IptvMergedChannel>, Set<Int>> = { emptyList<IptvMergedChannel>() to emptySet() },
        /** fork:live-tv-sport-names - every channel's name, for matches on channels the guide says nothing about. */
        names: IptvSportMatch.ChannelNames? = null,
    ): IptvWallModel {
        val byUid = channels.associateBy { it.channel.primary.uid }
        val usualUids = usuals.map { it.primary.uid }
        val sportProgrammes = IptvOnNow.sport(channels, now)
        // Matches are looked for in everything about to be on, not only what was recognised as sport.
        val candidates = channels.flatMap { on ->
            on.entries.filter { it.endMs > now - 5 * 60_000L && it.startMs < now + 12 * 3_600_000L }.map { IptvWallProgramme(on.channel, it) }
        }
        val current = matches
            .filter { it.phase == MatchPhase.Live || it.phase == MatchPhase.HalfTime || (it.phase == MatchPhase.Before && (it.startEpochMs ?: 0L) in (now - 3_600_000L)..(now + 12 * 3_600_000L)) }
            .sortedWith(compareBy<LiveMatch> { if (it.phase == MatchPhase.Before) 1 else 0 }.thenBy { it.startEpochMs ?: Long.MAX_VALUE })
            .map { match ->
                val (pinned, excluded) = fix(match)
                IptvWallItem.Match(match, IptvSportMatch.candidatesFor(match, candidates, now, usualUids, pinned, excluded, names))
            }
        // fork:live-tv-sports-hub - every channel listed under a match, not only the one it plays.
        val taken = current.flatMapTo(HashSet()) { item -> item.channels.map { it.programme } }
        // fork:live-tv-sport-art - a match's other copies are not listed again under it.
        val takenKeys = taken.mapTo(HashSet()) { IptvSportTitle.sameKey(it.entry.title) }
        val alsoOn = IptvOnNow.sportCopies(channels, now)
        val sport = current + sportProgrammes.filter { it !in taken && IptvSportTitle.sameKey(it.entry.title) !in takenKeys }
            .take(MAX_SPORT).map { IptvWallItem.Programme(it, film = false, alsoOn = alsoOn[it].orEmpty()) }
        val films = IptvOnNow.films(channels, now).take(MAX_FILMS).map { IptvWallItem.Programme(it, film = true) }
        val usualItems = usuals.map { IptvWallItem.Channel(it, byUid[it.primary.uid]?.current(now)) }
        return IptvWallModel(sport, films, usualItems, matchCount = current.size, soon = soon, sections = sections)
    }
}
