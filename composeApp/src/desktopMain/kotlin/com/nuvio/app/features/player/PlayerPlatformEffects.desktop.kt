package com.nuvio.app.features.player

import com.nuvio.app.core.ui.DesktopArtworkCaches
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.IntSize
import com.nuvio.app.features.player.desktop.DesktopIdleHeapTrim
import com.nuvio.app.features.player.desktop.DesktopScreenAwake
import com.nuvio.app.features.player.desktop.setDesktopPictureInPicture
import com.nuvio.app.features.player.desktop.desktopPictureInPictureState

@Composable
actual fun LockPlayerToLandscape() = Unit

@Composable
actual fun EnterImmersivePlayerMode(keepScreenAwake: Boolean) {
    // Main-player lifecycle only: hero trailers must keep the browsing cache warm. A brief open
    // and back cancels the delay; pause/resume and screen-awake changes do not restart it.
    LaunchedEffect(Unit) {
        delay(5_000)
        val session = DesktopArtworkCaches.beginPlayback()
        try {
            // Defer the ~150 ms STW full GC until after the first frame renders (capped at 15 s)
            // so opening/seeking a high-bitrate stream never eats a stop-the-world pause mid-open.
            withTimeoutOrNull(15_000L) {
                DesktopIdleHeapTrim.playbackFirstFrameRendered.first { it }
            }
            delay(1_500L)
            DesktopIdleHeapTrim.onPlaybackStarted()
            awaitCancellation()
        } finally {
            DesktopArtworkCaches.endPlayback(session)
        }
    }
    // NUVIO-LINUX: the fork stubs this out, so nothing stops the compositor
    // blanking and locking the screen mid-film. See DesktopScreenAwake.
    DisposableEffect(keepScreenAwake) {
        DesktopScreenAwake.setEnabled(keepScreenAwake)
        onDispose { DesktopScreenAwake.setEnabled(false) }
    }
}

@Composable
actual fun ManagePlayerPictureInPicture(
    isActive: Boolean,
    onActiveChange: (Boolean) -> Unit,
    isPlaying: Boolean,
    playerSize: IntSize,
) {
    DisposableEffect(isActive) {
        setDesktopPictureInPicture(isActive)
        onDispose {
            if (isActive) setDesktopPictureInPicture(false)
        }
    }
    val platformActive = desktopPictureInPictureState.value
    LaunchedEffect(platformActive) {
        if (platformActive != isActive) onActiveChange(platformActive)
    }
}

@Composable
actual fun rememberPlayerGestureController(): PlayerGestureController? = null
