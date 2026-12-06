package com.nuvio.app.features.tmdb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PreferWideLogoTest {
    private data class Logo(val name: String, val aspect: Double, val votes: Double)

    private fun pick(vararg logos: Logo) = preferWideLogo(logos.toList(), aspect = { it.aspect }, score = { it.votes })?.name

    @Test
    fun aWideLogoBeatsABetterVotedStackedOne() {
        // Night of the Living Dead: the four-line logo is voted higher than the one-line one.
        assertEquals("one line", pick(Logo("stacked", 1.05, 5.6), Logo("one line", 4.3, 5.2)))
    }

    @Test
    fun votesStillDecideAmongWideLogos() {
        assertEquals("better", pick(Logo("worse", 3.0, 5.0), Logo("better", 6.0, 5.5), Logo("stacked", 1.0, 9.0)))
    }

    @Test
    fun withOnlyStackedLogosTheBestVotedIsKept() {
        assertEquals("b", pick(Logo("a", 1.1, 5.0), Logo("b", 1.5, 5.3)))
    }

    @Test
    fun noLogosNoPick() {
        assertNull(pick())
    }
}
