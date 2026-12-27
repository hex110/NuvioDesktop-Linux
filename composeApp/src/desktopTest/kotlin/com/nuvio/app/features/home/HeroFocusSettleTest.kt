package com.nuvio.app.features.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class HeroFocusSettleTest {
    @Test
    fun `an isolated change shows at once, a fast run holds until focus stops`() = runComposeUiTest {
        mainClock.autoAdvance = false
        var target by mutableIntStateOf(0)
        var shown = -1
        val observed = mutableListOf<Int>()
        setContent {
            shown = rememberSettledHeroFocus(target, nowMs = { mainClock.currentTime })
            if (observed.lastOrNull() != shown) observed += shown
        }
        mainClock.advanceTimeBy(1_000)
        assertEquals(0, shown)

        // A single press after a pause: on the same frame.
        target = 1
        mainClock.advanceTimeByFrame()
        assertEquals(1, shown)

        // Key held: the first step (2) is an ordinary press and shows at once; the repeats 3..6,
        // ~32 ms apart, are held and never shown.
        mainClock.advanceTimeBy(500)
        repeat(5) {
            target += 1
            mainClock.advanceTimeBy(32)
        }
        assertEquals(2, shown)
        // Shown once focus has stayed put for the settle window, and nothing in between was.
        mainClock.advanceTimeBy(HERO_FOCUS_SETTLE_MS + 50)
        assertEquals(6, shown)
        assertEquals(listOf(0, 1, 2, 6), observed)
    }

    @Test
    fun `a held provisional target is never shown, and the one ending the hold shows at once`() = runComposeUiTest {
        mainClock.autoAdvance = false
        var target by mutableIntStateOf(0)
        var hold by mutableStateOf(false)
        var shown = -1
        val observed = mutableListOf<Int>()
        setContent {
            shown = rememberSettledHeroFocus(target, nowMs = { mainClock.currentTime }, hold = hold)
            if (observed.lastOrNull() != shown) observed += shown
        }
        mainClock.advanceTimeBy(1_000)

        // Wheel row change: the carried column (1) is provisional.
        target = 1
        hold = true
        mainClock.advanceTimeBy(100)
        assertEquals(0, shown)

        // The cursor's poster lands well inside the settle window, and still shows on that frame.
        target = 2
        hold = false
        mainClock.advanceTimeByFrame()
        assertEquals(2, shown)
        assertEquals(listOf(0, 2), observed)
    }

    @Test
    fun `regular double-taps stay instant while sustained mouse-wheel scrolling holds the whole hero`() = runComposeUiTest {
        mainClock.autoAdvance = false
        var target by mutableIntStateOf(0)
        var shown = -1
        val observed = mutableListOf<Int>()
        setContent {
            shown = rememberSettledHeroFocus(target, nowMs = { mainClock.currentTime })
            if (observed.lastOrNull() != shown) observed += shown
        }
        mainClock.advanceTimeBy(1_000)
        assertEquals(0, shown)

        // Regular browsing: a quick two-step move (300 ms apart) shows both immediately.
        target = 1
        mainClock.advanceTimeByFrame()
        assertEquals(1, shown)
        mainClock.advanceTimeBy(300)
        target = 2
        mainClock.advanceTimeByFrame()
        assertEquals(2, shown)

        // Sustained scrolling (notches every ~300 ms): steps 3..7 are held together until pause.
        for (next in 3..7) {
            mainClock.advanceTimeBy(300)
            target = next
            mainClock.advanceTimeByFrame()
        }
        assertEquals(2, shown)

        // Once scrolling pauses for the sustained settle window, the final target shows cleanly.
        mainClock.advanceTimeBy(HERO_SUSTAINED_SCROLL_SETTLE_MS + 50)
        assertEquals(7, shown)
        assertEquals(listOf(0, 1, 2, 7), observed)

        // After pausing, the next regular single move is instant again.
        mainClock.advanceTimeBy(HERO_SUSTAINED_SCROLL_WINDOW_MS + 100)
        target = 8
        mainClock.advanceTimeByFrame()
        assertEquals(8, shown)
    }

    @Test
    fun `pointer sweep across multiple cards skips all intermediate backdrops and settles once`() = runComposeUiTest {
        mainClock.autoAdvance = false
        var target by mutableIntStateOf(0)
        var shown = -1
        val observed = mutableListOf<Int>()
        setContent {
            shown = rememberSettledHeroFocus(
                target = target,
                nowMs = { mainClock.currentTime },
                pointerDriven = true,
            )
            if (observed.lastOrNull() != shown) observed += shown
        }
        mainClock.advanceTimeBy(1_000)
        assertEquals(0, shown)

        // Sweep across cards 1 -> 2 -> 3 -> 4 (80 ms per card): none of 1..3 should ever show.
        for (next in 1..4) {
            target = next
            mainClock.advanceTimeBy(80)
            assertEquals(0, shown, "intermediate card $next must not fire during mouse sweep")
        }

        // Once the mouse stops on 4, it settles cleanly after the dwell window.
        mainClock.advanceTimeBy(HERO_FOCUS_SETTLE_MS + 50)
        assertEquals(4, shown)
        assertEquals(listOf(0, 4), observed)
    }

    @Test
    fun `pointer wheel scroll with hold never fires passed rows and settles on final row`() = runComposeUiTest {
        mainClock.autoAdvance = false
        var target by mutableIntStateOf(0)
        var hold by mutableStateOf(false)
        var shown = -1
        val observed = mutableListOf<Int>()
        setContent {
            shown = rememberSettledHeroFocus(
                target = target,
                nowMs = { mainClock.currentTime },
                hold = hold,
                pointerDriven = true,
            )
            if (observed.lastOrNull() != shown) observed += shown
        }
        mainClock.advanceTimeBy(1_000)
        assertEquals(0, shown)

        // Simulate 4 wheel notches (220 ms hold + 80 ms gap between notches = 300 ms per row).
        for (row in 1..4) {
            hold = true
            target = row
            mainClock.advanceTimeBy(220)
            hold = false
            mainClock.advanceTimeBy(80)
            assertEquals(0, shown, "scrolled-past row $row must not flash")
        }

        // Stop scrolling on row 4: settles cleanly once pointerSettleMs passes.
        mainClock.advanceTimeBy(HERO_POINTER_SETTLE_MS + 50)
        assertEquals(4, shown)
        assertEquals(listOf(0, 4), observed)
    }

    @Test
    fun `switching tabs resets settled focus immediately instead of flashing previous tab or null`() = runComposeUiTest {
        mainClock.autoAdvance = false
        var tab by mutableStateOf("home")
        var target by mutableStateOf<String?>("breaking_bad")
        var shown: String? = "unset"
        val observed = mutableListOf<String?>()
        setContent {
            shown = rememberSettledHeroFocus(
                target = target,
                nowMs = { mainClock.currentTime },
                pointerDriven = true,
                resetKey = tab,
            )
            if (observed.isEmpty() || observed.last() != shown) observed += shown
        }
        mainClock.advanceTimeBy(1_000)
        assertEquals("breaking_bad", shown)

        // Click Library without hovering a poster (target = null).
        tab = "library"
        target = null
        mainClock.advanceTimeByFrame()
        assertEquals(null, shown)

        // Click Home without hovering a poster: Home's focused item must show on frame 0 (never null).
        tab = "home"
        target = "breaking_bad"
        mainClock.advanceTimeByFrame()
        assertEquals("breaking_bad", shown)
        assertEquals(listOf("breaking_bad", null, "breaking_bad"), observed)
    }

    @Test
    fun `ahead enrichment slices Discover rows around focus while keeping Home whole`() {
        val items = List(100) { i ->
            MetaPreview(
                id = "tmdb:$i",
                type = "series",
                name = "Show $i",
            )
        }
        assertEquals(100, selectAheadEnrichmentItems(items, centerIndex = 0, wholeRow = true).size)

        val atStart = selectAheadEnrichmentItems(items, centerIndex = 0, wholeRow = false)
        assertEquals((0..10).map { "tmdb:$it" }, atStart.map { it.id })

        val inMiddle = selectAheadEnrichmentItems(items, centerIndex = 20, wholeRow = false)
        assertEquals((16..30).map { "tmdb:$it" }, inMiddle.map { it.id })

        val atEnd = selectAheadEnrichmentItems(items, centerIndex = 99, wholeRow = false)
        assertEquals((95..99).map { "tmdb:$it" }, atEnd.map { it.id })

        val homeBounded = selectAheadEnrichmentItems(items, centerIndex = 0, wholeRow = false, lookahead = 14)
        assertEquals((0..14).map { "tmdb:$it" }, homeBounded.map { it.id })
    }

    @Test
    fun `PerfTelemetry stops cleanly when toggled off and can restart`() {
        val wasEnabled = com.nuvio.app.core.perf.PerfTelemetry.enabled
        try {
            com.nuvio.app.core.perf.PerfTelemetry.start("test")
            assertEquals(true, com.nuvio.app.core.perf.PerfTelemetry.enabled)
            com.nuvio.app.core.perf.PerfTelemetry.stop()
            assertEquals(false, com.nuvio.app.core.perf.PerfTelemetry.enabled)
            com.nuvio.app.core.perf.PerfTelemetry.start("test-restart")
            assertEquals(true, com.nuvio.app.core.perf.PerfTelemetry.enabled)
        } finally {
            if (!wasEnabled) com.nuvio.app.core.perf.PerfTelemetry.stop()
        }
    }
}
