package com.nuvio.app.core.ui

import androidx.compose.ui.platform.UriHandler
import co.touchlab.kermit.Logger
import java.awt.Desktop
import java.net.URI
import java.util.Locale

private val uriHandlerLog = Logger.withTag("UriHandler")

/**
 * Opens links in the default browser the way Windows itself does.
 *
 * Compose's own handler calls `Desktop.browse`, which on Windows does not ask the shell: it reads the
 * default browser's command line from the registry and starts that exe itself. A browser installed
 * as a packaged app (Arc, which ships as MSIX) cannot be started that way, so links (TorBox's device
 * sign-in page, addon configuration pages) did not reach it. `url.dll,FileProtocolHandler` hands the
 * link to ShellExecute, which activates any registered browser, packaged or not.
 *
 * Only http(s) is opened at all. ShellExecute runs executables and hands other schemes to whatever
 * claims them, and `Desktop.browse` is ShellExecute too on Windows: a `file://host/share/x.mkv` from
 * an addon ("Open in browser") made Windows sign in to that host over SMB, and `search-ms:` or
 * `ms-*:` links reach their protocol handlers. No caller in the app opens any other scheme.
 * A failed shell launch falls back to the Desktop API.
 */
internal object DesktopUriHandler : UriHandler {
    private val isWindows = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT).contains("win")

    override fun openUri(uri: String) {
        val parsed = runCatching { URI(uri) }.getOrNull()
        val scheme = parsed?.scheme?.lowercase(Locale.ROOT)
        if (parsed == null || !isWebLink(scheme, parsed)) {
            uriHandlerLog.w { "refused to open a non-web link (scheme ${scheme ?: "none"})" }
            return
        }
        if (isWindows && openWithShell(uri)) return
        runCatching { Desktop.getDesktop().browse(parsed) }
            .onFailure { error -> uriHandlerLog.w(error) { "could not open link ${uri.substringBefore('?')}" } }
    }

    internal fun isWebLink(uri: String): Boolean {
        val parsed = runCatching { URI(uri) }.getOrNull()
        return isWebLink(parsed?.scheme?.lowercase(Locale.ROOT), parsed)
    }

    private fun isWebLink(scheme: String?, parsed: URI?): Boolean =
        (scheme == "http" || scheme == "https") && !parsed?.rawAuthority.isNullOrBlank()

    private fun openWithShell(uri: String): Boolean =
        runCatching {
            ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", uri)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        }.onFailure { error ->
            uriHandlerLog.w(error) { "shell open failed for ${uri.substringBefore('?')}; trying Desktop.browse" }
        }.isSuccess
}
