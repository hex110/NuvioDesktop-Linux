package com.nuvio.app.features.home.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StackedHeroLogoBoxTest {
    private fun box(aspect: Float, centre: Float = 900f, bottom: Boolean = false) =
        stackedHeroLogoBox(aspect, maxLogoWidth = 600f, slotHeight = 200f, centreWidth = centre, bottomAligned = bottom)

    @Test
    fun aSquareLogoStaysInsideTheSlot() {
        // Growing past the slot ran into TV Mode's cast panel and off the top of the screen in Adaptive.
        for (bottom in listOf(false, true)) {
            val square = box(1.05f, bottom = bottom) // Night of the Living Dead
            assertTrue(square.y >= 0f && square.y + square.height <= 200f + 0.01f, "$square")
            assertEquals(200f, square.height, 0.01f)
        }
    }

    @Test
    fun itIsCentredOverTheGenreLine() {
        val square = box(1.05f, centre = 900f)
        assertEquals((900f - square.width) / 2f, square.x, 0.01f)
        assertEquals(0f, box(1.05f, centre = 0f).x) // the line's width not known yet: at the start
        assertEquals(0f, box(1.05f, centre = 100f).x) // a line narrower than the logo: at the start
    }

    @Test
    fun theWidthCapStillHolds() {
        val capped = stackedHeroLogoBox(1.9f, maxLogoWidth = 250f, slotHeight = 200f, centreWidth = 0f, bottomAligned = true)
        assertEquals(250f, capped.width, 0.01f)
        assertEquals(200f, capped.y + capped.height, 0.01f) // TV Mode: on the slot's bottom
        val centred = stackedHeroLogoBox(1.9f, maxLogoWidth = 250f, slotHeight = 200f, centreWidth = 0f, bottomAligned = false)
        assertEquals((200f - centred.height) / 2f, centred.y, 0.01f) // Basic: centred in the slot
        val top = stackedHeroLogoBox(1.9f, maxLogoWidth = 250f, slotHeight = 200f, centreWidth = 0f, bottomAligned = false, topAligned = true)
        assertEquals(0f, top.y, 0.01f) // Adaptive: anchored to the top of the slot
    }
}
