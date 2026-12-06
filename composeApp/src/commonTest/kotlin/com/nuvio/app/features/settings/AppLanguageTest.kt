package com.nuvio.app.features.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class AppLanguageTest {
    @Test
    fun fromCodeMatchesExactAndRegionTaggedLocales() {
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromCode(null))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromCode(""))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromCode("en-US"))
        assertEquals(AppLanguage.GERMAN, AppLanguage.fromCode("de-DE"))
        assertEquals(AppLanguage.FRENCH, AppLanguage.fromCode("fr_FR"))
        assertEquals(AppLanguage.JAPANESE, AppLanguage.fromCode("ja-JP"))
        assertEquals(AppLanguage.DUTCH, AppLanguage.fromCode("nl-NL"))
        assertEquals(AppLanguage.RUSSIAN, AppLanguage.fromCode("ru-RU"))
        assertEquals(AppLanguage.UKRAINIAN, AppLanguage.fromCode("uk-UA"))
        assertEquals(AppLanguage.PORTUGUESE_BRAZIL, AppLanguage.fromCode("pt-BR"))
        assertEquals(AppLanguage.PORTUGUESE, AppLanguage.fromCode("pt-PT"))
        assertEquals(AppLanguage.PORTUGUESE, AppLanguage.fromCode("pt"))
        assertEquals(AppLanguage.CHINESE, AppLanguage.fromCode("zh"))
        assertEquals(AppLanguage.CHINESE, AppLanguage.fromCode("zh-CN"))
        assertEquals(AppLanguage.CHINESE, AppLanguage.fromCode("zh-Hans-CN"))
        assertEquals(AppLanguage.CHINESE_TRADITIONAL, AppLanguage.fromCode("zh-Hant"))
        assertEquals(AppLanguage.CHINESE_TRADITIONAL, AppLanguage.fromCode("zh-Hant-TW"))
        assertEquals(AppLanguage.CHINESE_TRADITIONAL, AppLanguage.fromCode("zh-TW"))
        assertEquals(AppLanguage.CHINESE_TRADITIONAL, AppLanguage.fromCode("zh-HK"))
        assertEquals(AppLanguage.INDONESIAN, AppLanguage.fromCode("id-ID"))
        assertEquals(AppLanguage.INDONESIAN, AppLanguage.fromCode("in-ID"))
    }
}
