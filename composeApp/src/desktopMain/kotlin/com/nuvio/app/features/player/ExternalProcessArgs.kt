package com.nuvio.app.features.player

/**
 * Keeps text the app did not write from turning into extra command-line switches.
 *
 * On Windows, `ProcessBuilder` wraps an argument that has a space in quotes but does not escape a
 * `"` inside it, so that quote ends the argument early and whatever follows reaches the program as
 * its next argument. Tested on JDK 21: `--force-media-title=My " --script=evil.lua " x` arrives at
 * the child as three arguments, the middle one a real `--script` switch, and mpv runs Lua. Titles
 * and episode titles come from addon metadata, headers from addon `proxyHeaders`, subtitle paths
 * from subtitle addons: every argument built from those goes through here first.
 *
 * A quote is dropped rather than escaped: how the child unescapes `\"` is the program's own
 * business (the C runtime, mpv, VLC and PotPlayer all parse their command lines differently).
 */
internal object ExternalProcessArgs {
    /** True when [value] can sit inside one argument without ending it or carrying a line break. */
    fun isSafe(value: String): Boolean = value.none { it == '"' || it.isControl() }

    /** [value] for display (a title): `"` becomes `'`, control characters become spaces. */
    fun displayText(value: String): String =
        if (isSafe(value)) {
            value
        } else {
            buildString(value.length) {
                value.forEach { character ->
                    append(
                        when {
                            character == '"' -> '\''
                            character.isControl() -> ' '
                            else -> character
                        },
                    )
                }
            }
        }

    /** The headers whose name and value are both [isSafe]; the others are left out. */
    fun safeHeaders(headers: Map<String, String>): Map<String, String> =
        if (headers.all { (name, value) -> isSafe(name) && isSafe(value) }) {
            headers
        } else {
            headers.filter { (name, value) -> isSafe(name) && isSafe(value) }
        }

    private fun Char.isControl(): Boolean = code < 0x20 || code == 0x7f
}

/** This request with every field that becomes a player argument made [ExternalProcessArgs]-safe. */
internal fun ExternalPlayerPlaybackRequest.withSafeProcessArgs(): ExternalPlayerPlaybackRequest =
    copy(
        title = ExternalProcessArgs.displayText(title),
        streamTitle = streamTitle?.let(ExternalProcessArgs::displayText),
        episodeTitle = episodeTitle?.let(ExternalProcessArgs::displayText),
        sourceHeaders = ExternalProcessArgs.safeHeaders(sourceHeaders),
        subtitles = subtitles?.filter { subtitle ->
            ExternalProcessArgs.isSafe(subtitle.url) &&
                subtitle.sourceUrl?.let(ExternalProcessArgs::isSafe) != false
        },
    )
