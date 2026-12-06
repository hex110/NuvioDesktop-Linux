package com.nuvio.app.features.settings

import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.lang_chinese
import nuvio.composeapp.generated.resources.lang_chinese_traditional
import nuvio.composeapp.generated.resources.lang_dutch
import nuvio.composeapp.generated.resources.lang_japanese
import nuvio.composeapp.generated.resources.lang_portuguese_brazil
import nuvio.composeapp.generated.resources.lang_russian
import nuvio.composeapp.generated.resources.lang_ukrainian
import nuvio.composeapp.generated.resources.lang_czech
import nuvio.composeapp.generated.resources.lang_english
import nuvio.composeapp.generated.resources.lang_french
import nuvio.composeapp.generated.resources.lang_german
import nuvio.composeapp.generated.resources.lang_greek
import nuvio.composeapp.generated.resources.lang_indonesian
import nuvio.composeapp.generated.resources.lang_italian
import nuvio.composeapp.generated.resources.lang_polish
import nuvio.composeapp.generated.resources.lang_portuguese_portugal
import nuvio.composeapp.generated.resources.lang_spanish
import nuvio.composeapp.generated.resources.lang_turkish
import nuvio.composeapp.generated.resources.lang_norwegian
import org.jetbrains.compose.resources.StringResource

enum class AppLanguage(
    val code: String,
    val labelRes: StringResource,
) {
    CHINESE("zh", Res.string.lang_chinese),
    CHINESE_TRADITIONAL("zh-Hant", Res.string.lang_chinese_traditional),
    CZECH("cs", Res.string.lang_czech),
    DUTCH("nl", Res.string.lang_dutch),
    ENGLISH("en", Res.string.lang_english),
    FRENCH("fr", Res.string.lang_french),
    GERMAN("de", Res.string.lang_german),
    GREEK("el", Res.string.lang_greek),
    INDONESIAN("id", Res.string.lang_indonesian),
    ITALIAN("it", Res.string.lang_italian),
    JAPANESE("ja", Res.string.lang_japanese),
    POLISH("pl", Res.string.lang_polish),
    PORTUGUESE_BRAZIL("pt-BR", Res.string.lang_portuguese_brazil),
    PORTUGUESE("pt", Res.string.lang_portuguese_portugal),
    RUSSIAN("ru", Res.string.lang_russian),
    SPANISH("es", Res.string.lang_spanish),
    TURKISH("tr", Res.string.lang_turkish),
    UKRAINIAN("uk", Res.string.lang_ukrainian),
    NORWEGIAN("nb", Res.string.lang_norwegian),
    ;

    companion object {
        fun fromCode(code: String?): AppLanguage {
            val normalized = code?.trim()?.replace('_', '-')?.takeIf { it.isNotEmpty() } ?: return ENGLISH
            entries.firstOrNull { it.code.equals(normalized, ignoreCase = true) }?.let { return it }
            val parts = normalized.split('-')
            val primary = parts.first().lowercase()
            if (primary == "zh") {
                val subtags = parts.drop(1).map { it.lowercase() }
                return if ("hant" in subtags || "tw" in subtags || "hk" in subtags || "mo" in subtags) {
                    CHINESE_TRADITIONAL
                } else {
                    CHINESE
                }
            }
            if (primary == "in") return INDONESIAN
            return entries.firstOrNull { it.code.equals(primary, ignoreCase = true) } ?: ENGLISH
        }
    }
}
