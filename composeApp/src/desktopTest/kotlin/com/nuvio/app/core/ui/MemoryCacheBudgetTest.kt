package com.nuvio.app.core.ui

import com.nuvio.app.features.home.components.HeroBackdropPrefetcher
import kotlin.test.Test
import kotlin.test.assertEquals

class MemoryCacheBudgetTest {
    private val mb = 1024L * 1024
    private val gb = 1024L * mb
    private val uhd = 3840L * 2160L
    private val qhd = 2560L * 1440L
    private val fhd = 1920L * 1080L

    @Test
    fun heroEntriesGetRoomOnTopOfThePosterShare() {
        // 32 GB, Adaptive/TV: poster share follows MemoryUse (32 / 48 / 96 MB), plus full hero slots.
        assertEquals(
            48 * mb + 3 * uhd * 4,
            memoryCacheBudgetBytes(32 * gb, MemoryUse.Balanced, displayPixels = uhd, focusFollowingHero = true),
        )
        assertEquals(
            32 * mb + 2 * uhd * 4,
            memoryCacheBudgetBytes(32 * gb, MemoryUse.Lean, displayPixels = uhd, focusFollowingHero = true),
        )
        assertEquals(
            96 * mb + 6 * uhd * 4,
            memoryCacheBudgetBytes(32 * gb, MemoryUse.Generous, displayPixels = uhd, focusFollowingHero = true),
        )
        // Low-RAM PC (4 GB): 0.4% is ~16 MB, floored at 24 MB.
        assertEquals(
            24 * mb + 2 * fhd * 4,
            memoryCacheBudgetBytes(4 * gb, MemoryUse.Lean, displayPixels = fhd, focusFollowingHero = true),
        )
    }

    @Test
    fun basicModeCapsHeroSlotsToActiveBackdrop() {
        // Basic mode does not follow focus, so Lean and Balanced reserve 1 hero slot (Generous: 2).
        assertEquals(
            32 * mb + 1 * uhd * 4,
            memoryCacheBudgetBytes(32 * gb, MemoryUse.Lean, displayPixels = uhd, focusFollowingHero = false),
        )
        assertEquals(
            48 * mb + 1 * uhd * 4,
            memoryCacheBudgetBytes(32 * gb, MemoryUse.Balanced, displayPixels = uhd, focusFollowingHero = false),
        )
        assertEquals(
            96 * mb + 2 * uhd * 4,
            memoryCacheBudgetBytes(32 * gb, MemoryUse.Generous, displayPixels = uhd, focusFollowingHero = false),
        )
    }

    @Test
    fun backdropResolutionCapsHeroBudgetTerm() {
        assertEquals(
            48 * mb + 1 * qhd * 4,
            memoryCacheBudgetBytes(
                physicalRamBytes = 32 * gb,
                memoryUse = MemoryUse.Balanced,
                displayPixels = uhd,
                backdropMaxWidthPx = BackdropResolution.Qhd1440.maxWidthPx,
                focusFollowingHero = false,
            ),
        )
        assertEquals(
            32 * mb + 1 * fhd * 4,
            memoryCacheBudgetBytes(
                physicalRamBytes = 32 * gb,
                memoryUse = MemoryUse.Lean,
                displayPixels = uhd,
                backdropMaxWidthPx = BackdropResolution.Hd1080.maxWidthPx,
                focusFollowingHero = false,
            ),
        )
    }

    @Test
    fun prefetchKeepsTheFocusedBackdropAndASpare() {
        assertEquals(0, HeroBackdropPrefetcher.neighbourBudget(MemoryUse.Lean.largeArtworkEntries))
        assertEquals(1, HeroBackdropPrefetcher.neighbourBudget(MemoryUse.Balanced.largeArtworkEntries))
        assertEquals(4, HeroBackdropPrefetcher.neighbourBudget(MemoryUse.Generous.largeArtworkEntries))
        assertEquals(4, HeroBackdropPrefetcher.neighbourBudget(10))
    }
}
