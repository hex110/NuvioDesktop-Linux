package com.nuvio.app.features.trailer

import com.nuvio.app.features.trailer.TrailerSessionGate.Step
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrailerSessionGateTest {
    @Test
    fun firstRefusalStartsANewSession() {
        assertEquals(Step.NewSession, TrailerSessionGate().next(resolvedAtMs = 50L, nowMs = 100L))
    }

    @Test
    fun sourcesFromTheOldSessionAreLookedUpAgainWithoutAnotherOne() {
        val gate = TrailerSessionGate(cooldownMs = 1_000L).apply { replacedAt(100L) }
        assertEquals(Step.ResolveAgain, gate.next(resolvedAtMs = 50L, nowMs = 200L))
        assertEquals(Step.ResolveAgain, gate.next(resolvedAtMs = null, nowMs = 200L))
    }

    @Test
    fun aNewSessionRefusedTooIsNotReplacedUntilTheCooldownEnds() {
        val gate = TrailerSessionGate(cooldownMs = 1_000L).apply { replacedAt(100L) }
        assertEquals(Step.GiveUp, gate.next(resolvedAtMs = 150L, nowMs = 200L))
        assertEquals(Step.NewSession, gate.next(resolvedAtMs = 150L, nowMs = 1_100L))
    }

    @Test
    fun classifiesHlsManifestAndLowQualityProgressiveFallbacks() {
        val progressive = TrailerPlaybackSource(
            videoUrl = "https://rr1---sn-a.googlevideo.com/videoplayback?itag=18",
        )
        val masterHlsWithoutProgressive = TrailerPlaybackSource(
            videoUrl = "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/file/index.m3u8",
        )
        val narrowedHls = TrailerPlaybackSource(
            videoUrl = "https://rr1---sn-a.googlevideo.com/api/manifest/hls_playlist/expire/1/file/index.m3u8",
            audioUrl = "https://rr1---sn-a.googlevideo.com/api/manifest/hls_playlist/expire/1/audio/index.m3u8",
            fallback = masterHlsWithoutProgressive,
        )
        val adaptive = TrailerPlaybackSource(
            videoUrl = "https://rr1---sn-a.googlevideo.com/videoplayback?itag=137",
            audioUrl = "https://rr1---sn-a.googlevideo.com/videoplayback?itag=140",
            fallback = narrowedHls,
        )

        assertFalse(adaptive.isHlsManifestStream())
        assertFalse(adaptive.isLowQualityProgressiveFallback())

        assertTrue(narrowedHls.isHlsManifestStream())
        assertFalse(narrowedHls.isLowQualityProgressiveFallback())

        // Even with progressive=0p (fallback == null), an HLS master carries the full ladder.
        assertTrue(masterHlsWithoutProgressive.isHlsManifestStream())
        assertFalse(masterHlsWithoutProgressive.isLowQualityProgressiveFallback())

        assertFalse(progressive.isHlsManifestStream())
        assertTrue(progressive.isLowQualityProgressiveFallback())
    }

    @Test
    fun recoveryTriesFreshSessionOnceThenWalksFullFallbackChain() = runTest {
        val masterHls = TrailerPlaybackSource(
            videoUrl = "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/file/index.m3u8",
        )
        val narrowedHls = TrailerPlaybackSource(
            videoUrl = "https://rr1---sn-a.googlevideo.com/api/manifest/hls_playlist/expire/1/file/index.m3u8",
            audioUrl = "https://rr1---sn-a.googlevideo.com/api/manifest/hls_playlist/expire/1/audio/index.m3u8",
            fallback = masterHls,
        )
        val initialAdaptive = TrailerPlaybackSource(
            videoUrl = "https://rr1---sn-a.googlevideo.com/videoplayback?session=old&itag=137",
            audioUrl = "https://rr1---sn-a.googlevideo.com/videoplayback?session=old&itag=140",
            fallback = narrowedHls,
        )
        val freshMasterHls = TrailerPlaybackSource(
            videoUrl = "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/2/file/index.m3u8",
        )
        val freshNarrowedHls = TrailerPlaybackSource(
            videoUrl = "https://rr2---sn-a.googlevideo.com/api/manifest/hls_playlist/expire/2/file/index.m3u8",
            audioUrl = "https://rr2---sn-a.googlevideo.com/api/manifest/hls_playlist/expire/2/audio/index.m3u8",
            fallback = freshMasterHls,
        )
        val freshAdaptive = TrailerPlaybackSource(
            videoUrl = "https://rr2---sn-a.googlevideo.com/videoplayback?session=new&itag=137",
            audioUrl = "https://rr2---sn-a.googlevideo.com/videoplayback?session=new&itag=140",
            fallback = freshNarrowedHls,
        )

        var replaceCalls = 0
        val step1 = resolveNextTrailerSourceAfterError(
            failedSource = initialAdaptive,
            triedFreshSession = false,
        ) {
            replaceCalls++
            freshAdaptive
        }
        assertNotNull(step1)
        assertEquals(freshAdaptive, step1.nextSource)
        assertTrue(step1.usedFreshSession)
        assertTrue(step1.triedFreshSession)
        assertEquals(1, replaceCalls)

        // Fresh adaptive fails too -> must NOT ask for another session; steps to narrowed HLS.
        val step2 = resolveNextTrailerSourceAfterError(
            failedSource = step1.nextSource,
            triedFreshSession = step1.triedFreshSession,
        ) {
            replaceCalls++
            error("must not call replaceRefused a second time")
        }
        assertNotNull(step2)
        assertEquals(freshNarrowedHls, step2.nextSource)
        assertFalse(step2.usedFreshSession)
        assertEquals(1, replaceCalls)

        // Narrowed HLS fails -> steps to full HLS master.
        val step3 = resolveNextTrailerSourceAfterError(
            failedSource = step2.nextSource,
            triedFreshSession = step2.triedFreshSession,
        ) {
            replaceCalls++
            null
        }
        assertNotNull(step3)
        assertEquals(freshMasterHls, step3.nextSource)
        assertEquals(1, replaceCalls)

        // Master HLS fails -> exhausted.
        val step4 = resolveNextTrailerSourceAfterError(
            failedSource = step3.nextSource,
            triedFreshSession = step3.triedFreshSession,
        ) {
            replaceCalls++
            null
        }
        assertNull(step4)
        assertEquals(1, replaceCalls)
    }

    @Test
    fun recoveryStepsDirectlyToNarrowedHlsWhenSessionCooldownActiveOrSourceIsAlreadyHls() = runTest {
        val masterHls = TrailerPlaybackSource(
            videoUrl = "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/file/index.m3u8",
        )
        val narrowedHls = TrailerPlaybackSource(
            videoUrl = "https://rr1---sn-a.googlevideo.com/api/manifest/hls_playlist/expire/1/file/index.m3u8",
            audioUrl = "https://rr1---sn-a.googlevideo.com/api/manifest/hls_playlist/expire/1/audio/index.m3u8",
            fallback = masterHls,
        )
        val adaptive = TrailerPlaybackSource(
            videoUrl = "https://rr1---sn-a.googlevideo.com/videoplayback?itag=137",
            audioUrl = "https://rr1---sn-a.googlevideo.com/videoplayback?itag=140",
            fallback = narrowedHls,
        )

        // Cooldown active (replaceRefused returns null) -> immediately falls back to narrowed HLS.
        val onCooldown = resolveNextTrailerSourceAfterError(
            failedSource = adaptive,
            triedFreshSession = false,
        ) { null }
        assertNotNull(onCooldown)
        assertEquals(narrowedHls, onCooldown.nextSource)
        assertFalse(onCooldown.usedFreshSession)
        assertTrue(onCooldown.triedFreshSession)

        // Starting from an HLS source never invokes replaceRefused.
        var replaceCalled = false
        val fromHls = resolveNextTrailerSourceAfterError(
            failedSource = narrowedHls,
            triedFreshSession = false,
        ) {
            replaceCalled = true
            null
        }
        assertNotNull(fromHls)
        assertEquals(masterHls, fromHls.nextSource)
        assertFalse(replaceCalled)
    }
}
