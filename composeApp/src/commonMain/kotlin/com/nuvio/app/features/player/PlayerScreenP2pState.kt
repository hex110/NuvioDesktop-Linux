package com.nuvio.app.features.player

import com.nuvio.app.features.p2p.P2pStreamingState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * fork:p2p-player-recompose - the P2P engine state as the player screen reads it.
 *
 * The engine republishes its speed, peer and byte counts every 250 ms for as long as it downloads,
 * and PlayerScreenContent reads the state at its root, so each sample recomposed the whole player
 * behind the video. On a 1080p HEVC torrent that pinned the UI thread at ~100% of a core (Arch, KDE,
 * 2026-12-06 report: AWT-EventQueue 99.7%, ~750 ms stalls every ~1.25 s, gone on pause).
 *
 * The screen only shows those numbers while it waits on the torrent: the opening overlay before
 * the first frame and the rebuffer line while mpv is loading. Outside those the live counters are
 * held at zero, so the state stops changing; the state's kind (connecting, streaming, error) and its
 * local URL always pass straight through. Code that needs the engine's own numbers at some instant
 * (the rebuffer log) reads [P2pStreamingEngine.state] directly. Ported from Slokker's Linux fork (PR 173); here the
 * no-peers failure message is built by the engine itself, so only the rebuffer log needed it.
 */
internal fun playerScreenP2pState(
    engine: Flow<P2pStreamingState>,
    showsLiveStats: Flow<Boolean>,
): Flow<P2pStreamingState> =
    combine(engine, showsLiveStats) { state, live -> state.forPlayerScreen(live) }
        .distinctUntilChanged()

internal fun P2pStreamingState.forPlayerScreen(showsLiveStats: Boolean): P2pStreamingState =
    if (showsLiveStats || this !is P2pStreamingState.Streaming) {
        this
    } else {
        P2pStreamingState.Streaming(
            localUrl = localUrl,
            downloadSpeed = 0L,
            uploadSpeed = 0L,
            peers = 0,
            seeds = 0,
            bufferProgress = 0f,
            totalProgress = 0f,
        )
    }

/** Whether a P2P stat is on screen: the same conditions PlayerScreenRuntimeUi shows them under. */
internal fun PlayerScreenRuntime.showsLiveP2pStats(): Boolean =
    activeTorrentInfoHash != null && (!initialLoadCompleted || playbackSnapshot.isLoading)
