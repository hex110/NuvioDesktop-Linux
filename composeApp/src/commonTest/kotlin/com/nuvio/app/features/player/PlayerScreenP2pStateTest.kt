package com.nuvio.app.features.player

import com.nuvio.app.features.p2p.P2pStreamingState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class PlayerScreenP2pStateTest {
    private fun streaming(speed: Long, peers: Int, delivered: Long) = P2pStreamingState.Streaming(
        localUrl = "http://127.0.0.1:1/stream",
        downloadSpeed = speed,
        uploadSpeed = 0L,
        peers = peers,
        seeds = peers,
        bufferProgress = 0.5f,
        totalProgress = 0.1f,
        downloadedBytes = delivered,
        verifiedBytes = delivered,
        deliveredBytes = delivered,
    )

    @Test
    fun liveStatsPassThroughWhileShown() {
        val state = streaming(speed = 2_000_000L, peers = 12, delivered = 4_000L)
        assertSame(state, state.forPlayerScreen(showsLiveStats = true))
    }

    @Test
    fun steadyPlaybackHoldsTheCountersStill() {
        val first = streaming(speed = 2_000_000L, peers = 12, delivered = 4_000L).forPlayerScreen(false)
        val later = streaming(speed = 900_000L, peers = 9, delivered = 90_000L).forPlayerScreen(false)
        assertEquals(first, later)
        assertEquals("http://127.0.0.1:1/stream", (later as P2pStreamingState.Streaming).localUrl)
    }

    @Test
    fun otherStatesAlwaysPassThrough() {
        val connecting = P2pStreamingState.Connecting(phase = "add_magnet", peers = 3)
        val error = P2pStreamingState.Error("no peers")
        assertSame(connecting, connecting.forPlayerScreen(false))
        assertSame(error, error.forPlayerScreen(false))
        assertSame(P2pStreamingState.Idle, P2pStreamingState.Idle.forPlayerScreen(false))
    }

    @Test
    fun samplesDuringSteadyPlaybackEmitOnce() = runTest {
        val samples = (1..8).map { streaming(speed = it * 1_000L, peers = it, delivered = it * 10_000L) }
        val emitted = playerScreenP2pState(samples.asFlow(), flowOf(false)).toList()
        assertEquals(1, emitted.size)
    }

    @Test
    fun rebufferingBringsTheLiveNumbersBack() = runTest {
        val engine = MutableStateFlow<P2pStreamingState>(streaming(speed = 5_000L, peers = 4, delivered = 1L))
        val live = MutableStateFlow(true)
        val first = playerScreenP2pState(engine, live).take(1).toList().single()
        assertEquals(5_000L, (first as P2pStreamingState.Streaming).downloadSpeed)
    }
}
