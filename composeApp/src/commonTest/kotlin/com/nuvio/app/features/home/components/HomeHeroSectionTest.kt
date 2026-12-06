package com.nuvio.app.features.home.components

import com.nuvio.app.features.home.HeroCastMember
import com.nuvio.app.features.home.MetaPreview
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeHeroSectionTest {

    @Test
    fun `mobile hero height follows viewport height when provided`() {
        val layout = homeHeroLayout(
            maxWidthDp = 390f,
            viewportHeightDp = 844f,
        )

        assertEquals(false, layout.isTablet)
        assertEquals(692.08f, layout.heroHeight.value, 0.001f)
    }

    @Test
    fun `tablet hero height remains width driven even with viewport height`() {
        val layout = homeHeroLayout(
            maxWidthDp = 840f,
            viewportHeightDp = 1200f,
        )

        assertEquals(true, layout.isTablet)
        assertEquals(386.4f, layout.heroHeight.value, 0.001f)
    }

    @Test
    fun `immersive backdrop reaches a shorter landscape shelf`() {
        assertEquals(
            expected = 832.dp,
            actual = immersiveHeroBackdropHeight(
                heroHeight = 1080.dp,
                immersiveContentBottomPadding = 320.dp,
            ),
        )
    }

    @Test
    fun `immersive backdrop preserves portrait minimum height`() {
        assertEquals(
            expected = 691.2.dp,
            actual = immersiveHeroBackdropHeight(
                heroHeight = 1080.dp,
                immersiveContentBottomPadding = 420.dp,
            ),
        )
    }

    @Test
    fun `hero cast keeps actors with mixed production credits`() {
        val item = MetaPreview(
            id = "tt0386676",
            type = "series",
            name = "The Office",
            cast = listOf(
                HeroCastMember(name = "Producer Only", role = "Executive Producer"),
                HeroCastMember(name = "Steve Carell", role = "Executive Producer, Michael Scott"),
                HeroCastMember(name = "Ricky Gervais", role = "Creator / David Brent"),
            ),
        )

        val cast = heroDisplayCast(item, maxCount = 4)

        assertEquals(listOf("Steve Carell", "Ricky Gervais"), cast.map { it.name })
    }

    @Test
    fun `hero crew role detector distinguishes pure crew from mixed acting roles`() {
        assertTrue("Executive Producer".isHeroCrewRole())
        assertTrue("Creator / Writer".isHeroCrewRole())
        assertFalse("Executive Producer, Michael Scott".isHeroCrewRole())
        assertFalse("Creator / David Brent".isHeroCrewRole())
    }

    @Test
    fun `synopsis scroll takes twice as long for twice the overflow`() {
        val oneLine = heroSynopsisScrollDurationMs(24f)
        val twoLines = heroSynopsisScrollDurationMs(48f)

        assertEquals(2000, oneLine)
        assertEquals(oneLine * 2, twoLines)
    }

    @Test
    fun `a sliver of overflow still animates instead of jumping`() {
        assertTrue(heroSynopsisScrollDurationMs(0.001f) >= 1)
    }

    @Test
    fun `adaptive hero metrics scale smoothly across the full hero height range`() {
        val tiny = adaptiveHeroMetrics(220.dp)
        val compact = adaptiveHeroMetrics(330.dp)
        val standard = adaptiveHeroMetrics(550.dp)
        val cinema = adaptiveHeroMetrics(770.dp)

        // Very compact heroes hide the cast row to protect synopsis + shelf clearance; 0.75x+ keeps it.
        assertFalse(tiny.showCast)
        assertTrue(compact.showCast)
        assertTrue(standard.showCast)

        // Top inset claims upper headroom and grows gently with hero height.
        assertTrue(compact.topInset < standard.topInset)
        assertTrue(standard.topInset < cinema.topInset)
        assertTrue(standard.topInset <= 40.dp)

        // Typography, column width, portraits and gaps scale monotonically across the whole range.
        assertTrue(compact.textScale < standard.textScale)
        assertTrue(standard.textScale < cinema.textScale)
        assertTrue(compact.contentMaxWidth < standard.contentMaxWidth)
        assertTrue(standard.contentMaxWidth < cinema.contentMaxWidth)
        assertTrue(compact.portraitSize < standard.portraitSize)
        assertTrue(standard.portraitSize < cinema.portraitSize)
        assertTrue(compact.logoMaxHeight < standard.logoMaxHeight)
        assertTrue(standard.logoMaxHeight <= cinema.logoMaxHeight)

        // Visual grouping: ratings sit tighter to the metadata line than cast does.
        for (m in listOf(compact, standard, cinema)) {
            assertTrue(m.gapMetaToRatings < m.gapCastToMeta)
            assertTrue(m.gapMetaToRatings < m.gapLogoToNext)
        }
    }

    @Test
    fun `adaptive hero logos all share one centre point`() {
        val maxW = 600f
        val slotH = 160f
        val boxes = listOf(1.2f, 2.3f, 3.8f, 12f).map { adaptiveHeroLogoBox(it, maxW, slotH) }
        for (box in boxes) {
            assertEquals(maxW / 2f, box.x + box.width / 2f, 0.01f)
            assertEquals(slotH / 2f, box.y + box.height / 2f, 0.01f)
            assertTrue(box.width <= maxW + 0.01f && box.height <= slotH + 0.01f)
        }
        // A tall logo fills the slot's height; a very wide one fills its width.
        assertEquals(slotH, boxes.first().height, 0.01f)
        assertEquals(maxW, boxes.last().width, 0.01f)
    }

    @Test
    fun `adaptive hero synopsis budget prevents compact overflow and expands on tall heroes`() {
        val compact = adaptiveHeroMetrics(330.dp)
        val cinema = adaptiveHeroMetrics(770.dp)

        val compactLines = adaptiveHeroSynopsisMaxLines(
            metrics = compact,
            logoHeight = compact.logoMaxHeight,
            hasCast = true,
            hasGenreLine = true,
            hasRatings = true,
            hasFooter = false,
        )
        val cinemaLines = adaptiveHeroSynopsisMaxLines(
            metrics = cinema,
            logoHeight = cinema.logoMaxHeight,
            hasCast = true,
            hasGenreLine = true,
            hasRatings = true,
            hasFooter = false,
        )

        assertTrue(compactLines in 2..3, "Expected compact hero to cap synopsis at 2-3 lines, got $compactLines")
        assertTrue(cinemaLines >= 5, "Expected tall hero to allow at least 5 lines, got $cinemaLines")
    }
}
