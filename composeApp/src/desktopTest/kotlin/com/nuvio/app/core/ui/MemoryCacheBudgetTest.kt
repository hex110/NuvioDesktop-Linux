package com.nuvio.app.core.ui

import com.nuvio.app.features.home.components.HeroBackdropPrefetcher
import kotlin.test.Test
import kotlin.test.assertEquals

class MemoryCacheBudgetTest {
    private val mb = 1024L * 1024
    private val gb = 1024L * mb
    private val uhd = 3840L * 2160L

    @Test
    fun heroEntriesGetRoomOnTopOfThePosterShare() {
        // 32 GB: poster share capped at 128 MB, plus three 4K backdrops.
        assertEquals(128 * mb + 3 * uhd * 4, memoryCacheBudgetBytes(32 * gb, largeArtworkEntries = 3, displayPixels = uhd))
        // 16 GB: 0.4% is ~66 MB, still above the 64 MB floor.
        assertEquals((16 * gb * 0.004).toLong() + 2 * uhd * 4, memoryCacheBudgetBytes(16 * gb, largeArtworkEntries = 2, displayPixels = uhd))
        // 8 GB: the 64 MB floor.
        assertEquals(64 * mb, memoryCacheBudgetBytes(8 * gb, largeArtworkEntries = 0, displayPixels = uhd))
    }

    @Test
    fun prefetchKeepsTheFocusedBackdropAndASpare() {
        assertEquals(0, HeroBackdropPrefetcher.neighbourBudget(MemoryUse.Lean.largeArtworkEntries))
        assertEquals(1, HeroBackdropPrefetcher.neighbourBudget(MemoryUse.Balanced.largeArtworkEntries))
        assertEquals(4, HeroBackdropPrefetcher.neighbourBudget(MemoryUse.Generous.largeArtworkEntries))
        assertEquals(4, HeroBackdropPrefetcher.neighbourBudget(10))
    }
}
