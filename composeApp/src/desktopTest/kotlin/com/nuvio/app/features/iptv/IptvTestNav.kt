package com.nuvio.app.features.iptv

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo

/**
 * fork:live-tv-consolidate - Live TV opens on the stages (and, the first time per playlist, on the triage's questions).
 * The channel-list tests call [skipFirstRun] before showing the tab, then [openChannelList] to leave the stages.
 */
internal fun skipFirstRun(playlistId: String) {
    IptvFirstRun.shouldAsk(playlistId)
}

@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.openChannelList() {
    waitUntil(timeoutMillis = 15_000) { onAllNodesWithText("All channels").fetchSemanticsNodes().isNotEmpty() }
    onAllNodesWithText("All channels")[0].performScrollTo().performClick()
    waitForIdle()
}
