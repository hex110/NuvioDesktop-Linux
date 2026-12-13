package com.nuvio.app.features.streams

import com.nuvio.app.features.debrid.DebridSettings
import com.nuvio.app.features.debrid.DebridStreamFormatterDefaults
import com.nuvio.app.features.usenet.UsenetStreamFormat
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertSame

class StreamDisplayFormatTest {
    private val addonStream = StreamItem(
        name = "Torrentio\n2160p",
        description = "Movie.2026.2160p.WEB-DL.DV.HDR.H265.DDP5.1-GRP.mkv\n8.0 GB",
        url = "https://example.invalid/stream.mkv",
        addonName = "Torrentio",
        addonId = "torrentio",
        behaviorHints = StreamBehaviorHints(filename = "Movie.2026.2160p.WEB-DL.DV.HDR.H265.DDP5.1-GRP.mkv"),
    )

    private fun format(mode: StreamFormatterMode, settings: DebridSettings = DebridSettings()) =
        StreamDisplayFormat.apply(
            stream = addonStream,
            mode = mode,
            usenetSubject = UsenetStreamFormat.Subject(),
            showReleaseName = false,
            debridSettings = settings,
        )

    @Test
    fun `addon mode leaves the addon's text alone`() {
        val shown = format(StreamFormatterMode.ADDON)
        assertEquals(addonStream.name, shown.name)
        assertEquals(addonStream.description, shown.description)
    }

    @Test
    fun `custom mode applies the templates to an ordinary addon result`() {
        val shown = format(
            StreamFormatterMode.CUSTOM,
            DebridSettings(
                streamNameTemplate = "{stream.resolution} {addon.name}",
                streamDescriptionTemplate = "{stream.encode} {stream.releaseGroup}",
            ),
        )
        assertEquals("2160p Torrentio", shown.name)
        // The trait parser keeps release groups lowercase, as it does for debrid links.
        assertContains(shown.description.orEmpty(), "HEVC GRP", ignoreCase = true)
    }

    @Test
    fun `custom mode keeps the addon's name while the name template is the debrid default`() {
        val shown = format(
            StreamFormatterMode.CUSTOM,
            DebridSettings(
                streamNameTemplate = DebridStreamFormatterDefaults.NAME_TEMPLATE,
                streamDescriptionTemplate = "{stream.resolution}",
            ),
        )
        assertEquals(addonStream.name, shown.name)
        assertEquals("2160p", shown.description)
    }

    @Test
    fun `an ordinary torrent result fills the AIOStreams fields`() {
        val torrent = StreamItem(
            name = "Torrentio\n1080p",
            title = "The.Bear.S03E02.1080p.WEB.H264.DDP5.1.MULTI-GRP.mkv\n👤 128 💾 2.1 GB ⚙️ ThePirateBay",
            infoHash = "abc123",
            addonName = "Torrentio",
            addonId = "torrentio",
            behaviorHints = StreamBehaviorHints(filename = "The.Bear.S03E02.1080p.WEB.H264.DDP5.1.MULTI-GRP.mkv"),
        )
        val shown = com.nuvio.app.features.debrid.DebridStreamFormatter().formatAnyResult(
            stream = torrent,
            settings = DebridSettings(
                streamNameTemplate = "{config.addonName} {stream.type::smallcaps}",
                streamDescriptionTemplate = "{stream.title} {stream.seasonEpisode::join('')}\n" +
                    "{stream.seeders::>0[\"👥 {stream.seeders}\"||\"\"]} {stream.container}\n" +
                    "{metadata.title} ({metadata.type})",
            ),
            context = com.nuvio.app.features.debrid.DebridTemplateContext(title = "The Bear", isSeries = true),
        )
        assertEquals("Torrentio ᴘ2ᴘ", shown.name)
        assertEquals("The Bear S03E02\n👥 128 mkv\nThe Bear (series)", shown.description)
    }

    @Test
    fun `custom mode with both templates at their defaults returns the stream as is`() {
        val formatted = com.nuvio.app.features.debrid.DebridStreamFormatter()
            .formatAnyResult(addonStream, DebridSettings())
        assertSame(addonStream, formatted)
    }
}
