package com.nuvio.app.features.usenet

import com.nuvio.app.features.player.SupportedAudioLanguageCodes
import com.nuvio.app.features.player.normalizeLanguageCode
import java.util.Locale

/** Reads the audio languages indexers report (from NuvioTV PR #5073, over this app's own language names). */
internal object NewznabLanguages {
    /**
     * The language codes of [attributes], each one language or a list: "Japanese, ENG", "Portuguese (BR)".
     * Labels that name no language ("Unknown", "Dual Audio") are left out; "Multi Audio" is multi.
     */
    fun parse(attributes: List<String>): Set<String> = attributes.flatMap { it.split(',', ';', '/', '|') }
        .mapNotNull { label ->
            val name = label.trim().lowercase(Locale.ROOT)
            if (name.startsWith("multi")) "multi" else normalizeLanguageCode(name)?.lowercase(Locale.ROOT)
        }
        .filter { it.substringBefore('-') in SupportedAudioLanguageCodes }
        .toSet()
}
