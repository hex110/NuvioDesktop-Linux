package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FailoverPluginGraceTest {
    @Test
    fun `plugin scraper groups are recognised by id`() {
        assertTrue("plugin:hindmoviez".isPluginScraperGroupId())
        assertTrue("plugin-repo:https://raw.githubusercontent.com/x/manifest.json".isPluginScraperGroupId())
        assertTrue("plugin-scraper:vidsrc".isPluginScraperGroupId())
        assertFalse("addon:com.aiostreams".isPluginScraperGroupId())
        assertFalse("builtin-usenet".isPluginScraperGroupId())
        assertFalse("locallibrary".isPluginScraperGroupId())
    }

    @Test
    fun `after a playback error only plugin scrapers get a short grace`() {
        // Everything answered: pick.
        assertTrue(failoverMayPickWithAllProviders(isAnyLoading = false, pollsSinceOthersDone = null, afterPlaybackError = true))
        // An add-on or Usenet still loading: wait.
        assertFalse(failoverMayPickWithAllProviders(isAnyLoading = true, pollsSinceOthersDone = null, afterPlaybackError = true))
        // Only plugins left: wait out the grace, then pick.
        assertFalse(failoverMayPickWithAllProviders(isAnyLoading = true, pollsSinceOthersDone = 0, afterPlaybackError = true))
        assertTrue(
            failoverMayPickWithAllProviders(
                isAnyLoading = true,
                pollsSinceOthersDone = STREAM_FAILOVER_PLUGIN_GRACE_POLLS,
                afterPlaybackError = true,
            ),
        )
        // A startup timeout keeps waiting for everyone: that source may still open.
        assertFalse(failoverMayPickWithAllProviders(isAnyLoading = true, pollsSinceOthersDone = 20, afterPlaybackError = false))
    }
}
