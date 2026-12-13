package com.nuvio.app.features.debrid

/**
 * Language names, flags and codes as AIOStreams' formatter prints them (utils/languages.ts and the
 * `languageEmojiMap`, read 2026-12-08): English is 🇬🇧 / EN, Latino 💃🏻 / ES-MX, Multi 🌎 / MULTI.
 */
internal object TemplateLanguages {
    private data class Entry(val name: String, val emoji: String?, val code: String?, val aliases: List<String>)

    private val ENTRIES = listOf(
        Entry("English", "🇬🇧", "EN", listOf("en", "eng")),
        Entry("Japanese", "🇯🇵", "JA", listOf("ja", "jpn", "jp")),
        Entry("Chinese", "🇨🇳", "ZH", listOf("zh", "chi", "zho")),
        Entry("Russian", "🇷🇺", "RU", listOf("ru", "rus")),
        Entry("Arabic", "🇸🇦", "AR", listOf("ar", "ara")),
        Entry("Portuguese", "🇵🇹", "PT", listOf("pt", "por")),
        Entry("Portuguese (Brazil)", "🇧🇷", "PT-BR", listOf("pt-br", "ptbr", "brazilian")),
        Entry("Spanish", "🇪🇸", "ES", listOf("es", "spa")),
        Entry("French", "🇫🇷", "FR", listOf("fr", "fre", "fra")),
        Entry("German", "🇩🇪", "DE", listOf("de", "ger", "deu")),
        Entry("Italian", "🇮🇹", "IT", listOf("it", "ita")),
        Entry("Korean", "🇰🇷", "KO", listOf("ko", "kor")),
        Entry("Hindi", "🇮🇳", "HI", listOf("hi", "hin")),
        Entry("Bengali", "🇧🇩", "BN", listOf("bn", "ben")),
        Entry("Punjabi", "🇵🇰", "PA", listOf("pa", "pan")),
        Entry("Marathi", "🇮🇳", "MR", listOf("mr", "mar")),
        Entry("Gujarati", "🇮🇳", "GU", listOf("gu", "guj")),
        Entry("Tamil", "🇮🇳", "TA", listOf("ta", "tam")),
        Entry("Telugu", "🇮🇳", "TE", listOf("te", "tel")),
        Entry("Kannada", "🇮🇳", "KN", listOf("kn", "kan")),
        Entry("Malayalam", "🇮🇳", "ML", listOf("ml", "mal")),
        Entry("Thai", "🇹🇭", "TH", listOf("th", "tha")),
        Entry("Vietnamese", "🇻🇳", "VI", listOf("vi", "vie")),
        Entry("Indonesian", "🇮🇩", "ID", listOf("id", "ind")),
        Entry("Turkish", "🇹🇷", "TR", listOf("tr", "tur")),
        Entry("Hebrew", "🇮🇱", "HE", listOf("he", "heb")),
        Entry("Persian", "🇮🇷", "FA", listOf("fa", "per", "fas")),
        Entry("Ukrainian", "🇺🇦", "UK", listOf("uk", "ukr")),
        Entry("Greek", "🇬🇷", "EL", listOf("el", "gre", "ell")),
        Entry("Lithuanian", "🇱🇹", "LT", listOf("lt", "lit")),
        Entry("Latvian", "🇱🇻", "LV", listOf("lv", "lav")),
        Entry("Estonian", "🇪🇪", "ET", listOf("et", "est")),
        Entry("Polish", "🇵🇱", "PL", listOf("pl", "pol")),
        Entry("Czech", "🇨🇿", "CS", listOf("cs", "cze", "ces")),
        Entry("Slovak", "🇸🇰", "SK", listOf("sk", "slo", "slk")),
        Entry("Hungarian", "🇭🇺", "HU", listOf("hu", "hun")),
        Entry("Romanian", "🇷🇴", "RO", listOf("ro", "rum", "ron")),
        Entry("Bulgarian", "🇧🇬", "BG", listOf("bg", "bul")),
        Entry("Serbian", "🇷🇸", "SR", listOf("sr", "srp")),
        Entry("Croatian", "🇭🇷", "HR", listOf("hr", "hrv")),
        Entry("Slovenian", "🇸🇮", "SL", listOf("sl", "slv")),
        Entry("Dutch", "🇳🇱", "NL", listOf("nl", "dut", "nld")),
        Entry("Danish", "🇩🇰", "DA", listOf("da", "dan")),
        Entry("Finnish", "🇫🇮", "FI", listOf("fi", "fin")),
        Entry("Swedish", "🇸🇪", "SV", listOf("sv", "swe")),
        Entry("Norwegian", "🇳🇴", "NO", listOf("no", "nor", "nb")),
        Entry("Malay", "🇲🇾", "MS", listOf("ms", "may", "msa")),
        // This app's language list uses "la" for Latino (Latin American Spanish), not Latin.
        Entry("Latino", "💃🏻", "ES-MX", listOf("la", "es-mx", "es-419")),
        Entry("Multi", "🌎", null, listOf("multi", "multi audio")),
        Entry("Dual Audio", null, null, listOf("dual", "dual-audio")),
    )

    private val byKey: Map<String, Entry> = buildMap {
        ENTRIES.forEach { entry ->
            put(entry.name.lowercase(), entry)
            entry.aliases.forEach { alias -> putIfAbsent(alias, entry) }
        }
    }

    private fun find(value: String): Entry? {
        val key = value.trim().lowercase()
        return byKey[key] ?: byKey[key.substringBefore('(').trim()]
    }

    /** The display name ("en" and "eng" give "English"), or the value as it came when unknown. */
    fun name(value: String): String = find(value)?.name ?: value.trim()

    fun emoji(value: String): String? = find(value)?.emoji

    /** "EN", "ES-MX"; an unknown value uppercased, as AIOStreams does. */
    fun code(value: String): String = find(value)?.code ?: value.trim().uppercase()
}
