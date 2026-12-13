package com.nuvio.app.features.settings

import com.nuvio.app.core.ui.BrowsePageBackgroundMode
import com.nuvio.app.features.home.HomeCatalogSettingsUiState
import com.nuvio.app.features.home.HomeDisplayMode
import kotlin.test.Test
import kotlin.test.assertEquals

class BrowsePageBackgroundHomeStylesTest {

    private val basic = HomeCatalogSettingsUiState()
    private val adaptive = HomeCatalogSettingsUiState(adaptiveHeroEnabled = true)
    private val tv = HomeCatalogSettingsUiState(tvModeEnabled = true)
    private val wash = BrowsePageBackgroundMode.SettingsSky
    private val plain = BrowsePageBackgroundMode.MatchBackground

    @Test
    fun nothingStoredMeansBasicOnlyAndEmptyMeansNone() {
        assertEquals(setOf(HomeDisplayMode.Basic), parseBrowsePageBackgroundHomeStyles(null))
        assertEquals(emptySet(), parseBrowsePageBackgroundHomeStyles(""))
        assertEquals(
            setOf(HomeDisplayMode.Basic, HomeDisplayMode.TvMode),
            parseBrowsePageBackgroundHomeStyles("tvmode, Basic,unknown"),
        )
    }

    @Test
    fun formatRoundTrips() {
        HomeDisplayMode.entries.forEach { one ->
            val styles = setOf(one, HomeDisplayMode.Basic)
            assertEquals(styles, parseBrowsePageBackgroundHomeStyles(formatBrowsePageBackgroundHomeStyles(styles)))
        }
        assertEquals(emptySet(), parseBrowsePageBackgroundHomeStyles(formatBrowsePageBackgroundHomeStyles(emptySet())))
    }

    @Test
    fun defaultStylesDrawOnlyInBasic() {
        val styles = DefaultBrowsePageBackgroundHomeStyles
        assertEquals(wash, effectiveBrowsePageBackgroundMode(wash, styles, basic))
        assertEquals(plain, effectiveBrowsePageBackgroundMode(wash, styles, adaptive))
        assertEquals(plain, effectiveBrowsePageBackgroundMode(wash, styles, tv))
    }

    @Test
    fun tickedStylesDrawUnlessAmbientIsActive() {
        val all = HomeDisplayMode.entries.toSet()
        assertEquals(wash, effectiveBrowsePageBackgroundMode(wash, all, adaptive))
        assertEquals(wash, effectiveBrowsePageBackgroundMode(wash, all, tv))
        assertEquals(plain, effectiveBrowsePageBackgroundMode(wash, all, adaptive.copy(heroAmbientBackgroundEnabled = true)))
        assertEquals(plain, effectiveBrowsePageBackgroundMode(wash, all, tv.copy(tvAmbientBackgroundEnabled = true)))
        // Adaptive's ambient switch is kept while Basic is the mode, and does nothing there.
        assertEquals(wash, effectiveBrowsePageBackgroundMode(wash, all, basic.copy(heroAmbientBackgroundEnabled = true)))
        assertEquals(plain, effectiveBrowsePageBackgroundMode(wash, emptySet(), basic))
    }

    @Test
    fun tvModeWithTheHeroOffFollowsBasic() {
        val tvNoHero = tv.copy(heroEnabled = false, tvAmbientBackgroundEnabled = true)
        // Drawn as Basic: Basic's tick applies, and TV's ambient wash (not drawn without the hero) does not count.
        assertEquals(wash, effectiveBrowsePageBackgroundMode(wash, DefaultBrowsePageBackgroundHomeStyles, tvNoHero))
        assertEquals(plain, effectiveBrowsePageBackgroundMode(wash, setOf(HomeDisplayMode.TvMode), tvNoHero))
    }
}
