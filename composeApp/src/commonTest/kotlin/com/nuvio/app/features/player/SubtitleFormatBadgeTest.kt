package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SubtitleFormatBadgeTest {
    @Test
    fun mapsStyledAndImageSubtitleCodecs() {
        assertEquals(SubtitleFormatBadge.ASS, subtitleFormatBadgeForCodec("ass"))
        assertEquals(SubtitleFormatBadge.ASS, subtitleFormatBadgeForCodec(" SSA "))
        assertEquals(SubtitleFormatBadge.PGS, subtitleFormatBadgeForCodec("hdmv_pgs_subtitle"))
        assertEquals(SubtitleFormatBadge.PGS, subtitleFormatBadgeForCodec("pgssub"))
        assertEquals(SubtitleFormatBadge.VOBSUB, subtitleFormatBadgeForCodec("dvd_subtitle"))
        assertEquals(SubtitleFormatBadge.VOBSUB, subtitleFormatBadgeForCodec("dvdsub"))
        assertEquals(SubtitleFormatBadge.DVB, subtitleFormatBadgeForCodec("dvb_subtitle"))
        assertEquals(SubtitleFormatBadge.DVB, subtitleFormatBadgeForCodec("dvbsub"))
        assertNull(subtitleFormatBadgeForCodec("subrip"))
        assertNull(subtitleFormatBadgeForCodec("webvtt"))
        assertNull(subtitleFormatBadgeForCodec(null))
    }

    @Test
    fun addonSubtitleDetectsAssAndSsaPathsIgnoringQueryAndFragment() {
        val ass = AddonSubtitle(
            id = "1",
            url = "https://subs.example.com/track/episode.ASS?token=abc#top",
            language = "en",
            display = "English",
        )
        val ssa = ass.copy(url = "https://subs.example.com/track/episode.ssa")
        val srt = ass.copy(url = "https://subs.example.com/track/episode.srt?ext=.ass")

        assertEquals(SubtitleFormatBadge.ASS, ass.formatBadge)
        assertEquals(SubtitleFormatBadge.ASS, ssa.formatBadge)
        assertNull(srt.formatBadge)
    }
}
