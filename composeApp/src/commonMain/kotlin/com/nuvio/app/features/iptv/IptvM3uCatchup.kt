package com.nuvio.app.features.iptv

import java.time.Instant
import java.time.ZoneOffset

/**
 * Catch-up for M3U playlists: the `catchup`, `catchup-source` and `catchup-days` attributes (on a channel's
 * `#EXTINF`, or on `#EXTM3U` for every channel), in the forms Kodi's IPTV Simple client reads, which is what
 * providers write their playlists for.
 *
 * - `default`: `catchup-source` is the whole recording URL, with placeholders.
 * - `append`: `catchup-source` goes after the live URL.
 * - `shift`: `?utc=<start>&lutc=<now>` after the live URL.
 * - `flussonic` (`fs`, `flussonic-hls`, `flussonic-ts`): the live URL's path rewritten to Flussonic's archive form.
 * - `xc`: the live URL rewritten to an Xtream panel's `/timeshift/` form. Such a panel reads the start in its own
 *   time zone, which an M3U does not give, so UTC is used; adding the account as Xtream instead knows the zone.
 *
 * `catchup-correction` (hours, on the channel or the header; Kodi's) is added to every time in the URL, for a server
 * that reads them in its own time zone (an Xtream panel an hour ahead of UTC wants `catchup-correction="1"`).
 *
 * Placeholders: `{utc}`/`${start}` (start, epoch seconds), `{utcend}`/`${end}`, `{lutc}`/`${now}`/`${timestamp}`,
 * `{duration}` (seconds) and `{duration:N}` (divided by N), `{offset:N}` and `${offset}` (now minus start),
 * `{Y} {m} {d} {H} {M} {S}` (the start, UTC), and any time one with a format, `{utc:Y-m-d H:M:S}`.
 */
object IptvM3uCatchup {
    const val DEFAULT = "default"
    const val APPEND = "append"
    const val SHIFT = "shift"
    const val FLUSSONIC = "flussonic"
    const val XC = "xc"

    /** Days kept when a playlist names a catch-up mode but not how long (Kodi's default). */
    const val DEFAULT_DAYS = 5

    /** The mode a playlist's `catchup` value means; null for none (or `vod`, which is a different thing). */
    fun mode(raw: String?, source: String?): String? = when (raw?.trim()?.lowercase()) {
        null, "" -> null
        "default" -> DEFAULT
        "append" -> APPEND
        "shift", "timeshift" -> SHIFT
        "flussonic", "flussonic-hls", "flussonic-ts", "fs" -> FLUSSONIC
        "xc" -> XC
        "vod" -> null
        else -> if (!source.isNullOrBlank()) DEFAULT else null
    }

    /** Whether [channel] says enough to build a recording's URL. */
    fun supports(channel: IptvChannel): Boolean {
        val live = channel.url ?: return false
        val source = channel.catchupSource?.takeIf { it.isNotBlank() }
        return when (channel.catchup) {
            DEFAULT, APPEND -> source != null
            SHIFT -> true
            FLUSSONIC -> source != null || FLUSSONIC_LIVE.matches(live)
            XC -> source != null || XC_LIVE.matches(live)
            else -> false
        }
    }

    /** The recording of [channel] from [fromMs] to [endMs]; null when it cannot be built. */
    fun link(channel: IptvChannel, fromMs: Long, endMs: Long, nowMs: Long): IptvCatchupLink? {
        if (!supports(channel)) return null
        val live = channel.url ?: return null
        val source = channel.catchupSource?.takeIf { it.isNotBlank() }
        // The xc form names the start to the minute; the others to the second.
        val minutes = channel.catchup == XC && source == null
        val start = if (minutes) fromMs - Math.floorMod(fromMs, 60_000L) else fromMs - Math.floorMod(fromMs, 1_000L)
        val template = when (channel.catchup) {
            DEFAULT -> source
            APPEND -> live + source
            SHIFT -> live + (if ('?' in live) "&" else "?") + "utc={utc}&lutc={lutc}"
            FLUSSONIC -> source ?: flussonic(live)
            XC -> source ?: xc(live)
            else -> null
        } ?: return null
        val shiftS = channel.catchupCorrectionMinutes * 60L
        val url = format(template, start / 1000L + shiftS, endMs / 1000L + shiftS, nowMs / 1000L + shiftS)
        val path = url.substringBefore('?').substringBefore('#')
        val format = if (path.endsWith(".m3u8", ignoreCase = true)) IptvStreamFormat.HLS else IptvStreamFormat.TS
        return IptvCatchupLink(url, start, format)
    }

    private val FLUSSONIC_LIVE = Regex("""^(https?://[^/]+)/(.*)/([^/]*)(mpegts|\.m3u8)(\?.*)?$""", RegexOption.IGNORE_CASE)
    private val XC_LIVE = Regex("""^(https?://[^/]+)/(?:live/)?([^/]+)/([^/]+)/(\d+)(?:\.(m3u8|ts))?(\?.*)?$""", RegexOption.IGNORE_CASE)

    private fun flussonic(live: String): String? {
        val m = FLUSSONIC_LIVE.matchEntire(live) ?: return null
        val (host, channel, list, kind, query) = m.destructured
        return if (kind.equals("mpegts", ignoreCase = true)) {
            "$host/$channel/timeshift_abs-{utc}.ts$query"
        } else {
            "$host/$channel/${list.ifEmpty { "index" }}-{utc}-{duration}.m3u8$query"
        }
    }

    private fun xc(live: String): String? {
        val m = XC_LIVE.matchEntire(live) ?: return null
        val (host, user, pass, id, ext, query) = m.destructured
        return "$host/timeshift/$user/$pass/{duration:60}/{Y}-{m}-{d}:{H}-{M}/$id.${ext.ifEmpty { "ts" }.lowercase()}$query"
    }

    private val TOKEN = Regex("""\$?\{([A-Za-z]+)(?::([^}]*))?\}""")

    /** [template] with its placeholders filled in; times are epoch seconds. Unknown placeholders are left as they are. */
    fun format(template: String, startS: Long, endS: Long, nowS: Long): String = TOKEN.replace(template) { m ->
        val name = m.groupValues[1]
        val arg = m.groups[2]?.value
        fun divided(value: Long): String = (value / (arg?.toLongOrNull()?.takeIf { it > 0 } ?: 1L)).toString()
        fun time(seconds: Long): String = if (arg.isNullOrEmpty()) seconds.toString() else dateText(seconds, arg)
        when (name) {
            "utc", "start" -> time(startS)
            "utcend", "end" -> time(endS)
            "lutc", "now", "timestamp" -> time(nowS)
            "duration" -> divided(endS - startS)
            "offset" -> divided(nowS - startS)
            "Y", "m", "d", "H", "M", "S" -> dateText(startS, name)
            else -> m.value
        }
    }

    /** [pattern]'s `Y m d H M S` letters as [seconds]' UTC date and time; anything else is kept. */
    private fun dateText(seconds: Long, pattern: String): String {
        val t = Instant.ofEpochSecond(seconds).atOffset(ZoneOffset.UTC)
        fun two(n: Int) = n.toString().padStart(2, '0')
        return buildString {
            for (c in pattern) when (c) {
                'Y' -> append(t.year.toString().padStart(4, '0'))
                'm' -> append(two(t.monthValue))
                'd' -> append(two(t.dayOfMonth))
                'H' -> append(two(t.hour))
                'M' -> append(two(t.minute))
                'S' -> append(two(t.second))
                else -> append(c)
            }
        }
    }
}
