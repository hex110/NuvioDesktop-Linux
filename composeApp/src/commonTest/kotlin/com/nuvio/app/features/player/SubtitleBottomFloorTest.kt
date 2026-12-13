package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Bottom offsets below 0 lower subtitles by shrinking mpv's bottom margin, down to the bottom edge
 * at the floor. Offsets 0 and up must not touch the margin, so nobody's subtitles move.
 */
class SubtitleBottomFloorTest {
    private fun margin(offset: Int) = SubtitleStyleState(bottomOffset = offset).subtitleMarginY()

    @Test
    fun offsetsFromZeroUpKeepMpvsMargin() {
        assertNull(margin(0))
        assertNull(margin(SubtitleStyleState.DEFAULT.bottomOffset))
        assertNull(margin(SUBTITLE_BOTTOM_OFFSET_MAX))
    }

    @Test
    fun negativeOffsetsShrinkTheMarginToTheBottomEdge() {
        assertEquals(11, margin(-5))
        assertEquals(0, margin(SUBTITLE_BOTTOM_OFFSET_MIN))
        assertEquals(0, margin(SUBTITLE_BOTTOM_OFFSET_MIN - 5)) // a value from before a range change
    }
}
