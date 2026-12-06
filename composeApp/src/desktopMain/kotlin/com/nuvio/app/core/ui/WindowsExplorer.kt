package com.nuvio.app.core.ui

import java.io.File

/**
 * `explorer.exe` command lines. Explorer parses its own command line: it splits on commas, and it
 * does not understand a quoted token that starts with a switch. Java's `ProcessBuilder` quotes an
 * argument that contains a space but leaves one that is already quoted alone, so every path here
 * is passed pre-quoted, and `/select,` stays a separate argument:
 *
 *  - `"/select,C:\Users\John Doe\x.zip"` (one argument): Explorer opens Documents instead.
 *  - `C:\Users\Doe,John\logs` (no space, so no quotes): Explorer cuts the path at the comma.
 */
internal fun explorerSelectCommand(file: File): List<String> =
    listOf("explorer.exe", "/select,", "\"${file.absolutePath}\"")

/** Opens [dir] in Explorer; see [explorerSelectCommand] for why the path is pre-quoted. */
internal fun explorerOpenFolderCommand(dir: File): List<String> =
    listOf("explorer.exe", "\"${dir.absolutePath}\"")
