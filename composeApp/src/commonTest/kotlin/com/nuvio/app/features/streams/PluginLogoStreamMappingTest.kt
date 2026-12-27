package com.nuvio.app.features.streams

import com.nuvio.app.features.plugins.PluginRuntimeResult
import com.nuvio.app.features.plugins.PluginScraper
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PluginLogoStreamMappingTest {
    @Test
    fun `plugin logo belongs to the provider even in a repository group`() {
        val scraper = PluginScraper(
            id = "one",
            repositoryUrl = "https://example.org/manifest.json",
            name = "First",
            description = "",
            version = "1",
            filename = "one.js",
            supportedTypes = listOf("movie"),
            enabled = true,
            manifestEnabled = true,
            logo = "https://example.org/one.png",
            code = "",
        )
        val result = PluginRuntimeResult(title = "Movie", url = "https://example.org/video.mp4")

        assertEquals(scraper.logo, result.toStreamItem(scraper).addonLogo)
        val grouped = result.toStreamItem(scraper, addonName = "Repository")
        assertEquals("Repository", grouped.addonName)
        assertEquals(scraper.logo, grouped.addonLogo)
        assertNull(result.toStreamItem(scraper.copy(logo = " "), addonName = "Repository").addonLogo)
    }
}
