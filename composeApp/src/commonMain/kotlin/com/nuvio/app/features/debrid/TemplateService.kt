package com.nuvio.app.features.debrid

import com.nuvio.app.features.streams.StreamItem

/**
 * The debrid service behind an addon's ready-made link, for the `service.*` and `stream.type` template
 * fields. Only AIOStreams and the app's own resolver say it in data; every other addon writes it in the
 * stream's name ("[TB+]", "[RD ⚡]"), as AIOStreams reads it too (parser/streams.ts), in the link's path
 * or in its own name.
 */
internal data class TemplateService(val id: String, val cached: Boolean?) {
    private class Known(val id: String, val name: String, val shortName: String, codes: String, names: String) {
        /** "[TB ⚡]" or "(RD)", or the code right before a cache mark: "TB+". */
        val marked = Regex(
            "[\\[(][^\\])A-Za-z0-9\\n]{0,4}(?:$codes)(?![A-Za-z0-9])[^\\])\\n]{0,16}[\\])]" +
                "|(?<![A-Za-z0-9-])(?:$codes)\\s?[+⚡⬇⏳]",
        )
        val named = Regex("(?<![a-z0-9])(?:$names)(?![a-z0-9])", RegexOption.IGNORE_CASE)
        /** "RD+": the service's own code, since "DD+" and "HDR+" describe the file. */
        val plus = Regex("(?<![A-Za-z0-9])(?:$codes)\\s?\\+")
        val closing = Regex("(?<![A-Za-z0-9])(?:$codes)$")
    }

    companion object {
        private val KNOWN = listOf(
            Known("realdebrid", "Real-Debrid", "RD", "RD", "real[ -]?debrid"),
            Known("alldebrid", "AllDebrid", "AD", "AD", "all[ -]?debrid"),
            Known("premiumize", "Premiumize", "PM", "PM", "premiumize"),
            Known("debridlink", "Debrid-Link", "DL", "DL", "debrid[ -]?link"),
            Known("torbox", "TorBox", "TB", "TB|TRB", "torbox"),
            Known("easydebrid", "EasyDebrid", "ED", "ED", "easy[ -]?debrid"),
            Known("offcloud", "Offcloud", "OC", "OC", "offcloud"),
            Known("debrider", "Debrider", "DR", "DBD|DR|DER", "debrider"),
            Known("pikpak", "PikPak", "PKP", "PKP|PP", "pikpak"),
        )
        private val WEB_DL = Regex("web[ ._-]?dl", RegexOption.IGNORE_CASE)
        private val UNCACHED = Regex("[⏳⬇☁]|download|uncached", RegexOption.IGNORE_CASE)
        private val CACHED = Regex("⚡|🚀|🌩|📫|cached")

        fun find(stream: StreamItem): TemplateService? {
            if (stream.nzbUrl != null || stream.serverTarget != null) return null
            val name = stream.name.orEmpty().replace(WEB_DL, "")
            val marked = KNOWN.firstOrNull { it.marked.containsMatchIn(name) }
            val known = marked
                ?: KNOWN.firstOrNull { it.named.containsMatchIn(name) }
                ?: stream.url?.let { url ->
                    val path = url.substringBefore('?').lowercase().split('/').drop(3)
                    KNOWN.firstOrNull { it.id in path }
                        ?: KNOWN.firstOrNull { it.named.containsMatchIn(stream.addonName) || it.closing.containsMatchIn(stream.addonName.trim()) }
                }
                ?: return null
            val cached = when {
                UNCACHED.containsMatchIn(name) -> false
                CACHED.containsMatchIn(name) || known.plus.containsMatchIn(name) -> true
                // "[RD]" with no mark is how these addons write a link still to be downloaded. AIOStreams'
                // names are the user's own template, where a missing mark says nothing.
                marked != null && !stream.addonName.contains("aiostreams", ignoreCase = true) -> false
                else -> null
            }
            return TemplateService(known.id, cached)
        }

        fun displayName(id: String?): String? = id?.takeIf { it.isNotBlank() }?.let { wanted ->
            DebridProviders.byId(wanted)?.displayName
                ?: KNOWN.firstOrNull { it.id.equals(wanted, ignoreCase = true) }?.name
                ?: DebridProviders.displayName(wanted)
        }

        fun shortName(id: String?): String? = id?.takeIf { it.isNotBlank() }?.let { wanted ->
            DebridProviders.byId(wanted)?.shortName
                ?: KNOWN.firstOrNull { it.id.equals(wanted, ignoreCase = true) }?.shortName
                ?: DebridProviders.shortName(wanted)
        }
    }
}
