package com.nuvio.app.features.streams

import com.nuvio.app.features.debrid.DebridStreamAudioChannel
import com.nuvio.app.features.debrid.DebridStreamLanguage
import com.nuvio.app.features.debrid.DebridStreamResolution
import com.nuvio.app.features.debrid.DebridStreamVisualTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Language words in release names, without reading the title's own words as a language. */
class StreamLanguageTraitTest {

    private fun languagesOf(filename: String, title: String? = null): List<DebridStreamLanguage> =
        StreamTraitDetector.detect(
            StreamItem(
                name = "addon",
                addonName = "addon",
                addonId = "addon",
                url = "http://example.invalid/${filename.hashCode()}",
                behaviorHints = StreamBehaviorHints(filename = filename),
                clientResolve = title?.let { StreamClientResolve(title = it) },
            ),
        ).languages

    @Test
    fun languageWordsInReleaseNamesAreRecognised() {
        assertEquals(listOf(DebridStreamLanguage.IT), languagesOf("Movie.2024.1080p.WEB-DL.ITA.x264-GRP.mkv"))
        assertEquals(listOf(DebridStreamLanguage.FR), languagesOf("Movie.2024.TRUEFRENCH.1080p.WEB-DL.x264-GRP.mkv"))
        assertEquals(listOf(DebridStreamLanguage.DE), languagesOf("Movie.2024.German.DL.1080p.BluRay.x264-GRP.mkv"))
        assertEquals(listOf(DebridStreamLanguage.EN), languagesOf("Movie.2024.1080p.BluRay.ENG.x264-GRP.mkv"))
    }

    @Test
    fun titleWordsAreNotReadAsTheLanguage() {
        assertEquals(
            emptyList(),
            languagesOf("The.French.Dispatch.2021.1080p.BluRay.x264-GRP.mkv", title = "The French Dispatch"),
        )
        assertEquals(
            listOf(DebridStreamLanguage.EN),
            languagesOf("The.Italian.Job.2003.1080p.BluRay.ENG.x264-GRP.mkv", title = "The Italian Job"),
        )
        assertEquals(
            listOf(DebridStreamLanguage.IT),
            languagesOf("The Italian Job (2003) 1080p BluRay ITA AC3.mkv", title = "The Italian Job"),
        )
        // The title is taken out once; the second "French" is the language.
        assertEquals(
            listOf(DebridStreamLanguage.FR),
            languagesOf("French.2020.FRENCH.1080p.WEB-DL.x264-GRP.mkv", title = "French"),
        )
    }

    @Test
    fun `a usenet indexer's reported audio goes before the release name`() {
        fun languages(name: String, vararg reported: String, nzb: String? = "https://indexer.test/get") =
            StreamTraitDetector.detect(
                StreamItem(title = name, addonName = "Usenet", addonId = "usenet", nzbUrl = nzb, audioLanguages = reported.toList()),
            ).languages
        assertEquals(listOf(DebridStreamLanguage.JA, DebridStreamLanguage.PT), languages("Film.2024.1080p.GERMAN", "ja", "pt-br"))
        assertEquals(listOf(DebridStreamLanguage.LA), languages("Film.2024.1080p", "es-419"))
        assertEquals(listOf(DebridStreamLanguage.EN, DebridStreamLanguage.MULTI), languages("Film.2024.MULTi.1080p", "en"))
        assertEquals(listOf(DebridStreamLanguage.DE), languages("Film.2024.1080p.GERMAN"))
        // Other sources are read as before.
        assertEquals(listOf(DebridStreamLanguage.DE), languages("Film.2024.1080p.GERMAN", "ja", nzb = null))
    }

    @Test
    fun flagEmojisAccentedWordsAndRegionalTagsAreRecognised() {
        assertEquals(listOf(DebridStreamLanguage.PT), languagesOf("Sample.Show.1080p.🇧🇷.Dublado.mp4"))
        assertEquals(listOf(DebridStreamLanguage.PT), languagesOf("Movie.2024.1080p.PT-BR.WEB-DL.mkv"))
        assertEquals(listOf(DebridStreamLanguage.PT), languagesOf("Movie.2024.Português.1080p.mkv"))
        assertEquals(listOf(DebridStreamLanguage.EN), languagesOf("Movie.2024.🇺🇸.Legendado.mp4"))
        assertEquals(listOf(DebridStreamLanguage.ES), languagesOf("Pelicula.2024.Español.1080p.mkv"))
        assertEquals(listOf(DebridStreamLanguage.LA), languagesOf("Pelicula.2024.🇲🇽.1080p.mkv"))
        assertEquals(listOf(DebridStreamLanguage.FR), languagesOf("Film.2024.Français.1080p.mkv"))
        assertEquals(
            listOf(DebridStreamLanguage.PT, DebridStreamLanguage.MULTI),
            languagesOf("Movie.2024.Dual.Áudio.PTBR.1080p.mkv"),
        )
    }

    @Test
    fun fullHdTenBitAudioChannelsAndMultilingualEpisodeTraitsAreDetected() {
        val fullHdTraits = StreamTraitDetector.detect(
            StreamItem(
                name = "Addon Full HD",
                title = "Sample Movie Versão Estendida 10-bit 8ch",
                url = "http://example.invalid/fullhd.mkv",
                addonName = "Addon",
                addonId = "addon",
            ),
        )
        assertEquals(DebridStreamResolution.P1080, fullHdTraits.resolution)
        assertTrue(DebridStreamVisualTag.TEN_BIT in fullHdTraits.visualTags)
        assertTrue(DebridStreamAudioChannel.CH_7_1 in fullHdTraits.audioChannels)
        assertTrue(fullHdTraits.isSpecialEdition)

        val animeStereoTraits = StreamTraitDetector.detect(
            StreamItem(
                name = "Addon 1080p",
                title = "Sample Show\nT01-E04\nHi10P Stereo 2ch",
                url = "http://example.invalid/anime-ep.mkv",
                addonName = "Addon",
                addonId = "addon",
            ),
        )
        assertTrue(DebridStreamVisualTag.TEN_BIT in animeStereoTraits.visualTags)
        assertTrue(DebridStreamAudioChannel.CH_2_0 in animeStereoTraits.audioChannels)
        assertFalse(animeStereoTraits.isSeasonPack)
    }

    @Test
    fun subtitleFlagsAreNotTheAudio() {
        fun languages(title: String) = StreamTraitDetector.detect(
            StreamItem(name = "a", title = title, url = "http://example.invalid/${title.hashCode()}", addonName = "a", addonId = "a"),
        ).languages
        assertEquals(listOf(DebridStreamLanguage.EN), languages("Movie 1080p\nAudio: English\nSubs: 🇫🇷 🇩🇪"))
        assertEquals(listOf(DebridStreamLanguage.IT), languages("Movie 1080p\nSubs: 🇫🇷 | Audio: 🇮🇹"))
        assertEquals(listOf(DebridStreamLanguage.EN, DebridStreamLanguage.IT), languages("Movie.1080p.Multi-Subs.mkv\n🇬🇧 / 🇮🇹").filter { it != DebridStreamLanguage.MULTI })
    }

    @Test
    fun tenBitRunIntoItsNeighboursAndCrossEpisodeRanges() {
        fun traits(title: String) = StreamTraitDetector.detect(
            StreamItem(name = "a", title = title, url = "http://example.invalid/${title.hashCode()}", addonName = "a", addonId = "a"),
        )
        for (name in listOf("Movie 2024 1080p x265 10bits", "Movie.2024.1080p.HEVC10bit", "Movie 1080p 10-bit")) {
            assertTrue(DebridStreamVisualTag.TEN_BIT in traits(name).visualTags, name)
        }
        assertTrue(traits("Show S01 1x01-1x10 1080p").isSeasonPack)
        assertFalse(traits("Show 1x04 - 720p").isSeasonPack)
    }

    @Test
    fun `an indexer reporting only Multi keeps the languages the name gives`() {
        fun languages(name: String, vararg reported: String) = StreamTraitDetector.detect(
            StreamItem(title = name, addonName = "Usenet", addonId = "usenet", nzbUrl = "https://indexer.test/get", audioLanguages = reported.toList()),
        ).languages
        assertEquals(listOf(DebridStreamLanguage.DE, DebridStreamLanguage.MULTI), languages("Film.2024.GERMAN.1080p", "multi"))
        assertEquals(listOf(DebridStreamLanguage.MULTI), languages("Film.2024.1080p", "multi"))
        assertEquals(listOf(DebridStreamLanguage.MULTI, DebridStreamLanguage.JA), languages("Film.2024.GERMAN.1080p", "multi", "ja"))
    }
}
