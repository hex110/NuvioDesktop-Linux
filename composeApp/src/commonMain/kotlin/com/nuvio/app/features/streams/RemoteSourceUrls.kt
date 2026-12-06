package com.nuvio.app.features.streams

/**
 * What a link from someone else (an addon, a plugin scraper, a subtitle addon, a watch-party host)
 * may be before the app keeps it.
 *
 * The player cannot tell where a source came from, and must keep taking local paths (downloads,
 * the local library, dropped files) and the links the app builds itself. So the check sits where
 * the outside link comes in: a stream may only be a network stream (or a magnet/torrent, which
 * the P2P engine turns into a loopback http link), and a subtitle only a web link. That keeps out
 * `\\host\share\…` and `file://host/…` (Windows signs in to the host and hands it the user's
 * NetNTLMv2 hash), local files (`file:///C:/…`, `C:\…`), and mpv's own protocols (`edl://`,
 * `lavfi://`, `ffmpeg://`, `ytdl://`), which can wrap either.
 */
internal object RemoteSourceUrls {
    private val streamingSchemes = setOf(
        "http", "https",
        "rtmp", "rtmps", "rtmpe", "rtmpt",
        "rtsp", "rtsps", "rtp", "srt", "udp",
        "mms", "mmsh", "mmst",
    )
    private val webSchemes = setOf("http", "https")

    // `scheme://` and a non-empty authority. `udp://@239.0.0.1:1234` (multicast) counts.
    private val withAuthority = Regex("""^([A-Za-z][A-Za-z0-9+.-]*)://[^/?#\\\s]+""")

    /** A network stream the player may open: a streaming scheme with a host. */
    fun isStreamUrl(url: String?): Boolean = schemeOf(url) in streamingSchemes

    /** A stream link as addons send it: a network stream, a magnet or a `torrent://` link. */
    fun isPlayableLink(url: String?): Boolean {
        val trimmed = url?.trim() ?: return false
        return isStreamUrl(trimmed) ||
            trimmed.startsWith("magnet:", ignoreCase = true) ||
            trimmed.startsWith("torrent://", ignoreCase = true)
    }

    /** A subtitle an addon may hand the player: http(s) only. */
    fun isWebUrl(url: String?): Boolean = schemeOf(url) in webSchemes

    private fun schemeOf(url: String?): String? {
        val trimmed = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.any { it.code < 0x20 || it.code == 0x7f }) return null
        return withAuthority.find(trimmed)?.groupValues?.get(1)?.lowercase()
    }
}
