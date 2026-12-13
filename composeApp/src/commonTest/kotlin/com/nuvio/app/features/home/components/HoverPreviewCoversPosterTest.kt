package com.nuvio.app.features.home.components

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HoverPreviewCoversPosterTest {
    private val window = DpSize(2133.dp, 1200.dp)

    @Test
    fun smallPostersKeepTheUsualWidth() {
        assertEquals(420.dp, hoverPreviewCardSize(DpSize(126.dp, 189.dp), window).width)
    }

    @Test
    fun cardReachesPastLargeAndLandscapePosters() {
        // 290x435 is the Dec 10 report: a 413 dp tall card 24 dp above the poster left its foot showing.
        listOf(DpSize(290.dp, 435.dp), DpSize(400.dp, 660.dp), DpSize(520.dp, 293.dp)).forEach { poster ->
            val card = hoverPreviewCardSize(poster, window)
            assertTrue(card.width >= poster.width + 48.dp, "$poster -> $card")
            assertTrue(card.height >= poster.height + 48.dp, "$poster -> $card")
        }
    }

    @Test
    fun cardStaysInsideASmallWindow() {
        val card = hoverPreviewCardSize(DpSize(400.dp, 600.dp), DpSize(1000.dp, 560.dp))
        assertTrue(card.height <= 528.dp)
        assertTrue(card.width * 9f / 16f + 200.dp <= 529.dp, "$card")
    }

    @Test
    fun cardFollowsAPosterToTheWindowEdgeAndOtherwiseKeepsItsMargin() {
        fun y(top: Int, bottom: Int) = hoverPreviewOffset(
            preferred = top - 24, cardLength = 480, anchorStart = top, anchorEnd = bottom, windowLength = 1000, margin = 16,
        )
        assertEquals(176, y(200, 632))
        assertEquals(504, y(550, 982))
        assertEquals(520, y(700, 1132))
        assertEquals(0, y(-100, 332))
    }
}
