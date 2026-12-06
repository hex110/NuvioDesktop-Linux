package com.nuvio.app.features.plugins

import com.nuvio.app.features.player.isPrivateNetworkHost

/**
 * Where plugin manifests and code may be fetched from. A plugin is code that runs in the app, so a
 * plain-http repository on the internet lets anyone on the path (public Wi-Fi, a hostile ISP or
 * proxy) swap in their own. HTTPS anywhere; plain http only to the home network, where a
 * self-hosted repository usually has no certificate.
 */
internal object PluginRepositoryUrlPolicy {
    fun isAllowed(url: String): Boolean {
        val trimmed = url.trim()
        val scheme = trimmed.substringBefore("://", missingDelimiterValue = "").lowercase()
        if (scheme == "https") return true
        if (scheme != "http") return false
        // Parsers disagree on `\` and on user info, which is how a public host passes for a LAN one.
        val authority = trimmed.substringAfter("://").takeWhile { it != '/' && it != '?' && it != '#' }
        if ('\\' in trimmed || '@' in authority) return false
        val host = if (authority.startsWith("[")) {
            authority.substringAfter('[').substringBefore(']')
        } else {
            authority.substringBefore(':')
        }.lowercase()
        return host.isNotEmpty() && isLocalNetworkHost(host)
    }

    internal fun isLocalNetworkHost(host: String): Boolean {
        if (isPrivateNetworkHost(host)) return true
        // A bare machine name (`http://nas:8080`) only resolves on the local network. Not a bare
        // number or 0x…: Windows reads `3232235796` or `0x5db8d822` as an IPv4 address, public or not.
        if ('.' !in host && ':' !in host && host.any { it in 'a'..'z' } && !host.startsWith("0x")) return true
        if (host.endsWith(".localhost") || host.endsWith(".internal") || host.endsWith(".home")) return true
        // Tailscale: its 100.64.0.0/10 addresses and MagicDNS names travel inside the WireGuard tunnel.
        if (host.endsWith(".ts.net")) return true
        val octets = host.split('.').map { it.toIntOrNull() ?: return false }
        return octets.size == 4 && octets[0] == 100 && octets[1] in 64..127 && octets.all { it in 0..255 }
    }
}
