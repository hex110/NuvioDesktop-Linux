package com.nuvio.app.features.player.desktop

import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Some hosts refuse a browser User-Agent with HTTP 403 or 428 and serve any other one. A source
 * refused that way before its first frame is opened once more as [USER_AGENT], and its host is
 * opened so from then on, for the session (upstream a25ef045a, NuvioTV #4928).
 */
internal object PlaybackUserAgentFallback {
    const val USER_AGENT = "NuvioPlayer/1.0"
    private val REJECTION = Regex("""http error (403|428)\b""", RegexOption.IGNORE_CASE)
    private const val MAX_HOSTS = 64
    private val hosts: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun isRejection(message: String?): Boolean = message != null && REJECTION.containsMatchIn(message)

    /** [headers] as they are first sent to [url]: with [USER_AGENT] where its host is known to need it. */
    fun headersFor(url: String, headers: Map<String, String>): Map<String, String> {
        val host = hostOf(url) ?: return headers
        return if (host in hosts && sendsBrowserAgent(headers)) withFallback(headers) else headers
    }

    /**
     * The headers to open [url] with again after it refused [sent], or null when another User-Agent
     * is no answer: the addon chose one that is not a browser's, or the host is this PC. A host
     * remembered wrongly goes back to [requested].
     */
    fun retryHeaders(url: String, sent: Map<String, String>, requested: Map<String, String>): Map<String, String>? {
        val host = hostOf(url) ?: return null
        if (host in LOOPBACK) return null
        if (sent != requested) {
            hosts -= host
            return requested
        }
        if (!sendsBrowserAgent(sent)) return null
        if (hosts.size >= MAX_HOSTS) hosts.clear()
        hosts += host
        return withFallback(requested)
    }

    /** The retry failed too, so the User-Agent was not what [url]'s host refused. */
    fun forget(url: String) {
        hostOf(url)?.let { hosts -= it }
    }

    /** No User-Agent of its own means the app's default one, a browser's. */
    private fun sendsBrowserAgent(headers: Map<String, String>): Boolean =
        headers.entries.firstOrNull { it.key.isUserAgent() }?.value?.trim()?.startsWith("Mozilla/", ignoreCase = true) ?: true

    private fun withFallback(headers: Map<String, String>): Map<String, String> =
        headers.filterKeys { !it.isUserAgent() } + ("User-Agent" to USER_AGENT)

    private fun String.isUserAgent() = trim().equals("User-Agent", ignoreCase = true)

    private fun hostOf(url: String): String? =
        runCatching { URI(url.trim()).host }.getOrNull()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }

    private val LOOPBACK = setOf("localhost", "127.0.0.1", "::1", "[::1]")
}
