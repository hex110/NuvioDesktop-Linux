package com.nuvio.app.core.ui

import coil3.Uri
import coil3.filePath
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.toUri
import com.nuvio.app.features.player.PlaybackSourcePolicy
import java.io.File

/**
 * Refuses artwork that points at a network share. Posters, logos and backdrops come from addons,
 * and Coil reads a `file:` address as a local path: `file:///%5C%5Chost%5Cshare%5Cp.jpg` decodes
 * to `\\host\share\p.jpg`, and opening that makes Windows sign in to the host and hand it the
 * user's NetNTLMv2 hash, on every screen that shows the poster. A share under a local-library
 * folder is still allowed (a NAS library's own artwork). Everything else passes untouched.
 */
internal class NetworkShareImageGuard : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val address = addressOf(chain.request.data) ?: return chain.proceed()
        if (isNetworkShareAddress(address)) {
            return ErrorResult(
                image = null,
                request = chain.request,
                throwable = IllegalArgumentException("artwork on a network share is not opened"),
            )
        }
        return chain.proceed()
    }

    private fun addressOf(data: Any): String? = when (data) {
        is String -> data
        is Uri -> data.toString()
        is File -> data.path
        is okio.Path -> data.toString()
        is java.nio.file.Path -> data.toString()
        is java.net.URI -> data.toString()
        else -> null
    }
}

/** Whether [address] (artwork as an addon gives it) is a network share outside the library folders. */
internal fun isNetworkShareAddress(address: String): Boolean {
    val trimmed = address.trim()
    // Web links are by far the most common; they cannot name a share. Nor can inline data.
    if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) return false
    if (trimmed.startsWith("data:", ignoreCase = true)) return false
    // `jar:file://host/share/x.jar!/p.png` opens the jar over SMB first; `jar:jar:` nests it.
    var inner = trimmed
    while (inner.startsWith("jar:", ignoreCase = true)) inner = inner.substring("jar:".length)
    if (PlaybackSourcePolicy.isUntrustedNetworkShare(inner)) return true
    // What Coil itself opens: an address with no scheme is a file path to its file fetcher, each %XX
    // decoded, so `/%5C%5Chost%5Cshare%5Cx.jpg` names the share `host` to it.
    val coilPath = runCatching {
        inner.toUri().takeIf { it.scheme == null || it.scheme.equals("file", ignoreCase = true) }?.filePath
    }.getOrNull()
    return coilPath != null && coilPath != inner && PlaybackSourcePolicy.isUntrustedNetworkShare(coilPath)
}
