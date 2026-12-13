package com.nuvio.app.features.home.components

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeHeroTrailerGateTest {
    @AfterTest
    fun reset() {
        HomeHeroTrailerGate.setHomeActive(true)
        HomeHeroTrailerGate.setAppForeground(true)
    }

    @Test
    fun seeMorePagePlaysHoverCardTrailersButNotTheHeroUnderIt() {
        HomeHeroTrailerGate.setHomeActive(active = false, catalogActive = true)
        assertTrue(HomeHeroTrailerGate.hoverCardActive.value)
        assertFalse(HomeHeroTrailerGate.homeActive.value)

        HomeHeroTrailerGate.setAppForeground(false)
        assertFalse(HomeHeroTrailerGate.hoverCardActive.value)
    }

    @Test
    fun otherPagesPlayNeither() {
        HomeHeroTrailerGate.setHomeActive(active = false)
        assertFalse(HomeHeroTrailerGate.hoverCardActive.value)
        assertFalse(HomeHeroTrailerGate.homeActive.value)
    }
}
