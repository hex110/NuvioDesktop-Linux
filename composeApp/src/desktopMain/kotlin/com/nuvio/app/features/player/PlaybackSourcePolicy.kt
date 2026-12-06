package com.nuvio.app.features.player

import com.nuvio.app.features.locallibrary.LocalLibraryRepository
import java.net.URI
import java.util.Locale

/**
 * The one gate every player path runs a source through before handing it to anything that can
 * interpret it. Stream URLs come from installed addons and from plugin scrapers — arbitrary
 * third-party JavaScript — and the only earlier filter was "not blank, not a magnet".
 *
 * What it stops:
 * - **Option injection.** An external player's argv ends with the URL, so `--script=…` (mpv runs
 *   Lua), `--extraintf=…` (VLC) or `/dub …` (MPC, PotPlayer) would be parsed as a switch.
 * - **Launching files.** The system-handler fallback uses ShellExecute, which *runs* an
 *   `.exe`/`.lnk`/`.bat`, and `rundll32 url.dll,FileProtocolHandler` does the same for any path.
 * - **Credential leaks.** Opening `\\host\share\x.mkv` or `file://host/share/x.mkv` makes Windows
 *   authenticate to that host over SMB (or WebDAV), handing it the user's NetNTLMv2 hash.
 *
 * Local drive paths stay allowed: downloads, the local library and dropped files are played that
 * way, and a local path given to a media player is only ever opened as media. Network shares are
 * allowed only under a folder the user added to the local library (a NAS library).
 */
internal object PlaybackSourcePolicy {
    sealed interface Verdict {
        data object Allowed : Verdict
        data class Rejected(val reason: String) : Verdict
    }

    /** Network streaming schemes a media player may be handed. Everything else is refused. */
    private val streamingSchemes = setOf(
        "http", "https",
        "rtmp", "rtmps", "rtmpe", "rtmpt",
        "rtsp", "rtsps", "rtp", "srt", "udp",
        "mms", "mmsh", "mmst",
    )

    private val localMediaExtensions = setOf(
        "mkv", "mp4", "m4v", "avi", "mov", "wmv", "webm", "ts", "m2ts", "mts", "mpg", "mpeg",
        "flv", "ogv", "3gp", "mp3", "flac", "m4a", "aac", "ogg", "opus", "wav",
    )

    private val driveLetterPath = Regex("""^[A-Za-z]:[\\/]""")
    private val schemePrefix = Regex("""^([A-Za-z][A-Za-z0-9+.-]*):""")

    /**
     * NUVIO-LINUX: off Windows a local file is an absolute POSIX path (`/home/me/x.mkv`,
     * `file:///home/me/x.mkv`). Those have no drive letter, so the Windows-only rules below would
     * refuse every local file, local subtitle and cached artwork. Nothing on Linux/macOS signs in to
     * a host because a path was opened, and a leading `/` is not a switch to mpv or VLC there, so
     * such paths count as local drive paths. `//host/…` (and `file://host/…`) stay network shares.
     * A var so the tests can pin either platform's rules.
     */
    @Volatile
    internal var posixLocalPaths: Boolean =
        com.nuvio.app.features.player.desktop.DesktopHostOs.current != com.nuvio.app.features.player.desktop.DesktopHostOs.WINDOWS

    // `/home/…`, but not `//host/…` or `/\\host\…` (a share on Windows; refused here too, for parity).
    private fun isPosixAbsolutePath(source: String): Boolean =
        posixLocalPaths && source.length > 1 && source[0] == '/' && source[1] != '/' && source[1] != '\\'

    fun isLocalDrivePath(source: String): Boolean =
        driveLetterPath.containsMatchIn(source.trim()) || isPosixAbsolutePath(source.trim())

    /** Full check, for anything that leaves the process: external players and the OS handler. */
    fun check(rawSource: String, trustedShareRoots: List<String> = localLibraryRoots()): Verdict {
        val source = rawSource.trim()
        if (source.isEmpty()) return Verdict.Rejected("blank")
        if (source.first() == '-') return Verdict.Rejected("looks like a command-line option")
        // A drive path is allowed without URI parsing, and Windows paths never hold a `"`: one here
        // would end the player's argument early (see ExternalProcessArgs).
        if (!ExternalProcessArgs.isSafe(source)) return Verdict.Rejected("quote or control character")
        if (isNetworkShare(source)) {
            return if (isUnderTrustedRoot(source, trustedShareRoots)) {
                Verdict.Allowed
            } else {
                Verdict.Rejected("network share path")
            }
        }
        if (isLocalDrivePath(source)) return Verdict.Allowed
        if (source.first() == '/') return Verdict.Rejected("looks like a command-line switch")
        val uri = runCatching { URI(source) }.getOrNull() ?: return Verdict.Rejected("unparseable")
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return Verdict.Rejected("no scheme")
        return when {
            scheme in streamingSchemes -> Verdict.Allowed
            scheme == "file" -> fileUrlVerdict(source)
            else -> Verdict.Rejected("scheme $scheme")
        }
    }

    /**
     * The in-process mpv takes the source through `loadfile`, not argv, so option syntax is inert
     * there. What is refused is anything that reaches a host other than as a stream: a network
     * share (the NTLM leak), a rooted path with no drive (`\??\UNC\host\…`), and mpv's own
     * protocols (`edl://`, `lavfi://`, `ffmpeg://`, `ytdl://`…), which can wrap a share or a local
     * file. Nothing in the app hands the player one of those; the native bridge builds its own
     * `edl://` after this check.
     */
    fun checkInProcess(rawSource: String, trustedShareRoots: List<String> = localLibraryRoots()): Verdict {
        val source = rawSource.trim()
        if (source.isEmpty()) return Verdict.Rejected("blank")
        if (isNetworkShare(source)) {
            return if (isUnderTrustedRoot(source, trustedShareRoots)) Verdict.Allowed else Verdict.Rejected("network share path")
        }
        if (isLocalDrivePath(source)) return Verdict.Allowed
        if (source.first() == '\\' || source.first() == '/') return Verdict.Rejected("rooted path without a drive")
        val scheme = schemePrefix.find(source)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
            ?: return Verdict.Rejected("no scheme")
        return when {
            scheme in streamingSchemes -> Verdict.Allowed
            scheme == "file" -> fileUrlVerdict(source)
            else -> Verdict.Rejected("player protocol $scheme")
        }
    }

    /**
     * Whether the OS handler (ShellExecute, rundll32) may be given this source: a web stream, or a
     * local file whose extension makes Windows open it in a media app rather than run it.
     */
    fun allowsSystemHandler(rawSource: String, trustedShareRoots: List<String> = localLibraryRoots()): Boolean {
        if (check(rawSource, trustedShareRoots) != Verdict.Allowed) return false
        val source = rawSource.trim()
        val isFile = isLocalDrivePath(source) || isNetworkShare(source) ||
            source.startsWith("file:", ignoreCase = true)
        if (isFile) {
            // `file:///C:/x/app.exe#.mp4`: the shell drops the fragment and runs the exe.
            if (source.startsWith("file:", ignoreCase = true) && ('?' in source || '#' in source)) return false
            val extension = source.replace('\\', '/')
                .substringAfterLast('/')
                .substringAfterLast('.', missingDelimiterValue = "")
                .lowercase(Locale.ROOT)
            return extension in localMediaExtensions
        }
        val scheme = runCatching { URI(source).scheme }.getOrNull()?.lowercase(Locale.ROOT)
        return scheme == "http" || scheme == "https"
    }

    /**
     * True for a network-share path (`\\host\…`, `file://host/…`, `file:///%5C%5Chost…`) outside
     * every local-library folder: opening it makes Windows sign in to that host.
     */
    fun isUntrustedNetworkShare(rawSource: String, trustedShareRoots: List<String>? = null): Boolean {
        val source = rawSource.trim()
        // The library folders are only read for a share: this runs for every image request.
        if (!isNetworkShare(source)) {
            // A file: URL that names no drive (`file:/\\host\…`, `file://\host\…`) is read differently
            // by each consumer, and some of them read a share: none of it is a local file.
            return source.startsWith("file:", ignoreCase = true) && !isLocalFileUrl(source)
        }
        return !isUnderTrustedRoot(source, trustedShareRoots ?: localLibraryRoots())
    }

    /** A file: URL that is not a share (those were handled already): only one that names a local drive. */
    private fun fileUrlVerdict(source: String): Verdict =
        if (isLocalFileUrl(source)) Verdict.Allowed else Verdict.Rejected("file URL without a drive")

    /**
     * `file:///C:/…`, `file:/C:/…`, `file://localhost/C:/…`: the decoded path starts with a drive.
     * Anything else (`file:/\\host\…`, `file://\host\…`, `file:///host/…`) is not a local file, and
     * the players and image loaders each read it differently.
     */
    private fun isLocalFileUrl(source: String): Boolean {
        if (!source.startsWith("file:", ignoreCase = true)) return false
        // NUVIO-LINUX: `file:/home/…`, `file:///home/…` and `file://localhost/home/…` name local files.
        if (posixLocalPaths) {
            var raw = decodedFileUrlPath(source)
            if (raw.startsWith("//localhost/", ignoreCase = true)) raw = raw.substring("//localhost".length)
            if (raw.startsWith("///")) raw = raw.substring(2)
            if (isPosixAbsolutePath(raw)) return true
        }
        var path = decodedFileUrlPath(source).replace('\\', '/')
        if (path.startsWith("//localhost/", ignoreCase = true)) path = path.substring("//localhost".length)
        return isLocalDrivePath(path.trimStart('/'))
    }

    /**
     * The part of a file: URL after `file:`, without its query or fragment, with each valid `%XX` decoded.
     * A malformed escape stays as it is instead of abandoning the decoding: `file:///%5C%5Chost…#%`
     * must still read as `\\host…`, which is what Coil and mpv make of it.
     */
    private fun decodedFileUrlPath(source: String): String {
        val raw = source.substring("file:".length).substringBefore('#').substringBefore('?')
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '%' && i + 2 < raw.length && raw[i + 1].isHexDigitChar() && raw[i + 2].isHexDigitChar()) {
                bytes.write(raw.substring(i + 1, i + 3).toInt(16))
                i += 3
            } else {
                // Up to the next `%` as one piece, so a surrogate pair is never split.
                val end = raw.indexOf('%', i + 1).takeIf { it >= 0 } ?: raw.length
                bytes.write(raw.substring(i, end).toByteArray(Charsets.UTF_8))
                i = end
            }
        }
        return bytes.toString(Charsets.UTF_8)
    }

    private fun Char.isHexDigitChar(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'


    private fun localLibraryRoots(): List<String> =
        runCatching { LocalLibraryRepository.uiState.value.folders.map { it.path } }
            .getOrDefault(emptyList())

    /** `\\host\…`, `//host/…`, `file://host/…` and `file:////host/…`; not `file:///C:/…`. */
    private fun isNetworkShare(source: String): Boolean = uncPathOf(source) != null

    private fun isUnderTrustedRoot(source: String, roots: List<String>): Boolean {
        // `..` resolved first: trusting \\nas\Media must not trust \\nas\Media\..\Private.
        val path = uncPathOf(source)?.let(::resolveDotSegments)?.lowercase(Locale.ROOT) ?: return false
        return roots.any { root ->
            val normalizedRoot = uncPathOf(root.trim())?.let(::resolveDotSegments)?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() }
                ?: return@any false
            path == normalizedRoot || path.startsWith("$normalizedRoot/")
        }
    }

    /** [path] with `.` and `..` segments resolved and no trailing slash, or null when `..` climbs above its start. */
    private fun resolveDotSegments(path: String): String? {
        val kept = ArrayDeque<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> kept.removeLastOrNull() ?: return null
                else -> kept.addLast(segment)
            }
        }
        return kept.joinToString("/")
    }

    /** The `host/share/…` part of a network-share source with forward slashes, or null. */
    private fun uncPathOf(source: String): String? {
        // A file: URL is decoded first: `file:///%5C%5Chost%5Cshare` is `\\host\share` to whatever opens it.
        val text = if (source.startsWith("file:", ignoreCase = true)) {
            "file:" + decodedFileUrlPath(source)
        } else {
            source
        }
        val slashed = text.replace('\\', '/')
        val tail = when {
            slashed.startsWith("file:////", ignoreCase = true) -> slashed.substring("file:////".length)
            slashed.startsWith("file:///", ignoreCase = true) -> return null
            slashed.startsWith("file://", ignoreCase = true) -> slashed.substring("file://".length)
                .takeUnless { it.substringBefore('/').equals("localhost", ignoreCase = true) }
                ?: return null
            slashed.startsWith("//") -> slashed.substring(2)
            else -> return null
        }
        return tail.trimStart('/')
    }
}
