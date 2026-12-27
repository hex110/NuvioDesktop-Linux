package com.nuvio.app.core.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IdleHeapCollectorTest {
    private val mb = 1024L * 1024

    private fun collect(
        memoryUse: MemoryUse = MemoryUse.Balanced,
        sinceLastRunMs: Long = 60_000,
        sinceInputMs: Long = 5_000,
        motionQuietMs: Long = 5_000,
        playbackActive: Boolean = false,
        grownBytes: Long = 200 * mb,
        sinceLastFullMs: Long = 30_000,
        decodedArtworkBytes: Long = 0L,
        hasEvictedIdleCaches: Boolean = false,
    ) = IdleHeapCollector.shouldCollect(
        memoryUse.idleGrowthMb * mb, memoryUse.idleSlowGrowthMb * mb,
        sinceLastRunMs, sinceInputMs, motionQuietMs, playbackActive, grownBytes, sinceLastFullMs,
        decodedArtworkBytes = decodedArtworkBytes,
        hasEvictedIdleCaches = hasEvictedIdleCaches,
    )

    @Test
    fun `collects once the user has paused and the heap has grown`() {
        assertTrue(collect())
    }

    @Test
    fun `waits out input, animation, playback, small growth and recent runs`() {
        assertFalse(collect(sinceInputMs = 1_000))
        // Not even the fast artwork rule runs within 2.5 s of a key press.
        assertFalse(collect(sinceInputMs = 2_000, sinceLastRunMs = 11_000, sinceLastFullMs = 11_000, decodedArtworkBytes = 140 * mb))
        assertFalse(collect(motionQuietMs = 0))
        assertFalse(collect(playbackActive = true))
        assertFalse(collect(grownBytes = 32 * mb))
        assertFalse(collect(sinceLastRunMs = 10_000))
        assertFalse(collect(sinceLastFullMs = 5_000))
    }

    @Test
    fun `slow growth is collected once a minute has passed since the last full collection`() {
        assertFalse(collect(grownBytes = 20 * mb, sinceLastFullMs = 30_000))
        assertTrue(collect(grownBytes = 20 * mb, sinceLastFullMs = 61_000))
        // Nothing worth collecting, however long it has been.
        assertFalse(collect(grownBytes = 8 * mb, sinceLastFullMs = 600_000))
    }

    @Test
    fun `slow rule runs after heavy artwork decoding even with zero old-gen growth`() {
        assertFalse(collect(grownBytes = 0, sinceLastFullMs = 61_000, decodedArtworkBytes = 32 * mb))
        assertTrue(collect(grownBytes = 0, sinceLastFullMs = 61_000, decodedArtworkBytes = 70 * mb))
        assertFalse(collect(grownBytes = 0, sinceLastFullMs = 30_000, decodedArtworkBytes = 80 * mb))
        // Heavy native artwork backlog (128 MB+ decoded) triggers on the fast 10 s idle rule.
        assertFalse(collect(grownBytes = 0, sinceLastRunMs = 5_000, sinceLastFullMs = 5_000, decodedArtworkBytes = 140 * mb))
        assertTrue(collect(grownBytes = 0, sinceLastRunMs = 11_000, sinceLastFullMs = 11_000, decodedArtworkBytes = 140 * mb))
    }

    @Test
    fun `lean collects sooner than balanced`() {
        assertTrue(collect(memoryUse = MemoryUse.Lean, grownBytes = 30 * mb))
        assertFalse(collect(memoryUse = MemoryUse.Balanced, grownBytes = 30 * mb))
    }

    @Test
    fun `evicted idle caches trigger one idle collection even with zero old-gen growth`() {
        assertFalse(collect(grownBytes = 0, hasEvictedIdleCaches = false))
        assertTrue(collect(grownBytes = 0, hasEvictedIdleCaches = true))
        // Still waits out user input, playback, and minimum interval.
        assertFalse(collect(grownBytes = 0, sinceInputMs = 1_000, hasEvictedIdleCaches = true))
        assertFalse(collect(grownBytes = 0, playbackActive = true, hasEvictedIdleCaches = true))
        assertFalse(collect(grownBytes = 0, sinceLastFullMs = 5_000, hasEvictedIdleCaches = true))
    }
}
