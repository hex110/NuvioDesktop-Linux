package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A V2 badge pack (hidden markers, see [StreamBadgeMarkers]) against an addon that writes none. */
class StreamBadgeMarkersTest {
    private fun m(bits: String) = "⁣" + bits.map { if (it == '1') '‍' else '‌' }.joinToString("") + "⁤"

    private val dv = m("00000001")
    private val hdr10Plus = m("00000010")
    private val hdr10 = m("00000011")
    private val hdr = m("00000100")

    // Patterns in the shape of colored_outline_badges_v2.json's.
    private val rules = StreamBadgeRules(
        imports = listOf(
            StreamBadgeImport(
                sourceUrl = "https://example.test/badges_v2.json",
                filters = listOf(
                    filter("4K", "(?s)^(?=.*${m("00011001")})"),
                    filter("1080p", "(?s)^(?=.*${m("00011011")})"),
                    filter("Remux", "(?s)^(?=.*${m("00100010")})"),
                    filter("DV HDR10", "(?s)^(?=.*$dv)(?=.*$hdr10)(?!.*(?:$hdr10Plus))"),
                    filter("DV", "(?s)^(?=.*$dv)(?!.*(?:$hdr10Plus|$hdr10|$hdr))"),
                    filter("TrueHD Atmos", "(?s)^(?=.*${m("00001001")})(?=.*${m("00010001")})"),
                    filter("7.1", "(?s)^(?=.*${m("00010101")})"),
                    filter("HEVC", "(?s)^(?=.*${m("00101111")})"),
                    filter("HYBRID", "(?i)(?<![\\s\\S])(?=[\\s\\S]*?(?:(?<![A-Za-z0-9])hybrid(?![A-Za-z0-9])))"),
                ),
            ),
        ),
    )

    private fun filter(name: String, pattern: String) =
        StreamBadgeFilter(name = name, pattern = pattern, imageURL = "https://example.test/$name.png")

    private fun torrentio(description: String) = StreamItem(
        name = "Torrentio\n4k DV | HDR10",
        description = description,
        addonName = "Torrentio",
        addonId = "torrentio",
    )

    private fun badges(stream: StreamItem): List<String> =
        StreamBadgeMatcher.matchedNames(stream, StreamBadgeMatcher.compile(rules))

    @Test
    fun `a stream without markers is badged from what Nuvio parsed`() {
        val stream = torrentio("Movie.2023.2160p.UHD.BluRay.REMUX.HYBRID.DV.HDR10.HEVC.TrueHD.Atmos.7.1-FraMeSToR\n👤 12 💾 58 GB")
        val names = badges(stream)
        listOf("4K", "Remux", "DV HDR10", "TrueHD Atmos", "7.1", "HEVC", "HYBRID").forEach { expected ->
            assertTrue(expected in names, "$expected missing from $names")
        }
        assertFalse("DV" in names, "a DV + HDR10 release must not also read as DV only: $names")
        assertFalse("1080p" in names)
    }

    @Test
    fun `markers an addon wrote are left to it`() {
        // An AIOStreams formatter said 1080p; our parse of the text (2160p) must not add a second resolution.
        val stream = torrentio("Movie.2023.2160p.WEB-DL ${m("00011011")}")
        val names = badges(stream)
        assertEquals(listOf("1080p"), names.filter { it == "4K" || it == "1080p" })
    }

    @Test
    fun `a text-only pack costs no trait parse and matches as before`() {
        val textRules = StreamBadgeRules(
            imports = listOf(
                StreamBadgeImport(
                    sourceUrl = "https://example.test/badges.json",
                    filters = listOf(filter("REMUX", "(?i)\\bremux\\b")),
                ),
            ),
        )
        val filters = StreamBadgeMatcher.compile(textRules)
        assertFalse(filters.any { it.readsMarkers })
        val stream = torrentio("Movie.2023.2160p.BluRay.REMUX")
        assertEquals(listOf("REMUX"), StreamBadgeMatcher.matchedNames(stream, filters))
        assertTrue(StreamBadgeMarkers.hasMarkers(m("00011011")))
        assertFalse(StreamBadgeMarkers.hasMarkers("Movie.2023.2160p"))
    }
}
