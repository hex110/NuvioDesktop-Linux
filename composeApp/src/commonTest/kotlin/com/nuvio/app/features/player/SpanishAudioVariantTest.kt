package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A release carrying both Castilian and Latin American Spanish dubs, with Castilian listed first.
 * Asking for "es-419" must land on the Latin American track however the release tags them.
 */
class SpanishAudioVariantTest {
    private fun tracks(european: String?, latin: String?, europeanLabel: String, latinLabel: String) = listOf(
        AudioTrack(index = 0, id = "1", label = "Japanese (unknown6, E-AC-3)", language = "ja-JP"),
        AudioTrack(index = 1, id = "2", label = europeanLabel, language = european),
        AudioTrack(index = 2, id = "3", label = latinLabel, language = latin),
    )

    private fun pick(tracks: List<AudioTrack>, target: String = "es-419") =
        findPreferredAudioTrackIndex(tracks, listOf(target))

    @Test
    fun `region tags pick the Latin American track`() {
        val list = tracks("es-ES", "es-419", "European Spanish (unknown6, E-AC-3)", "Latinoamerican Spanish (unknown6, E-AC-3)")
        assertEquals(2, pick(list))
        assertEquals(1, pick(list, "es"))
    }

    @Test
    fun `plain spa tags fall back to the track name`() {
        val list = tracks("spa", "spa", "European Spanish (unknown6, E-AC-3)", "Latinoamerican Spanish (unknown6, E-AC-3)")
        assertEquals(2, pick(list))
        assertEquals(1, pick(list, "es"))
    }

    @Test
    fun `Castilian named tracks answer to es and Latino named ones to es-419`() {
        val list = tracks("spa", "spa", "Castellano", "Español Latino")
        assertEquals(2, pick(list))
        assertEquals(1, pick(list, "es"))
    }

    @Test
    fun `a lone Spanish track still serves a Latin American preference`() {
        val list = listOf(
            AudioTrack(index = 0, id = "1", label = "Japanese", language = "jpn"),
            AudioTrack(index = 1, id = "2", label = "Spanish", language = "spa"),
        )
        assertEquals(1, pick(list))
    }

    @Test
    fun `a saved Latin American choice is restored rather than the first Spanish track`() {
        val list = tracks("spa", "spa", "European Spanish (unknown6, E-AC-3)", "Latinoamerican Spanish (unknown6, E-AC-3)")
        val saved = PersistedPlayerTrackPreference(audioLanguage = "spa", audioName = "Latinoamerican Spanish (2.0, AAC)", audioTrackId = "9")
        assertEquals(2, findPersistedAudioTrackIndex(list, saved))

        val tagged = tracks("es-ES", "es-419", "Spanish", "Spanish")
        val savedTagged = PersistedPlayerTrackPreference(audioLanguage = "es-419", audioName = "Spanish", audioTrackId = "9")
        assertEquals(2, findPersistedAudioTrackIndex(tagged, savedTagged))
    }
}
