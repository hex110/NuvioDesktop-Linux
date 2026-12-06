package com.nuvio.app.features.streams

import com.nuvio.app.features.debrid.DebridStreamAudioChannel
import com.nuvio.app.features.debrid.DebridStreamAudioTag
import com.nuvio.app.features.debrid.DebridStreamEncode
import com.nuvio.app.features.debrid.DebridStreamLanguage
import com.nuvio.app.features.debrid.DebridStreamQuality
import com.nuvio.app.features.debrid.DebridStreamResolution
import com.nuvio.app.features.debrid.DebridStreamVisualTag

/**
 * The hidden markers Kingsize's "V2" badge packs read (github.com/kingsizew/badges), written from Nuvio's own parse
 * of a stream.
 *
 * A V2 pack matches almost nothing in plain text: its resolution, quality, HDR, audio, channel, codec and language
 * badges (171 of the 196 in colored_outline_badges_v2.json) look for invisible codes that only the pack author's
 * AIOStreams formatters put into a stream's name. With Torrentio, Comet or any other addon, those badges never
 * showed, in the stream list or the player. When a stream carries no markers of its own, [forTraits] supplies the
 * ones its parsed traits imply, so the same pack works with every addon. A stream that already has markers (an
 * AIOStreams formatter wrote them) is left to them.
 *
 * Codes copied from the pack's markers_for_custom_formatters.json (2026-12-01). Not reproduced: the "REMUX 1",
 * "BLU-RAY 3" tiers (AIOStreams' ranked expressions), SeaDex and subtitle languages, which Nuvio does not know.
 */
internal object StreamBadgeMarkers {
    private const val START = '⁣'
    private const val END = '⁤'

    /** Whether [text] holds a marker already; a formatter that writes them knows the stream better than our parse. */
    fun hasMarkers(text: String): Boolean {
        val start = text.indexOf(START)
        return start >= 0 && text.indexOf(END, start + 1) > start
    }

    /** Whether [pattern] reads markers, i.e. comes from a V2 pack. */
    fun readsMarkers(pattern: String): Boolean = pattern.indexOf(START) >= 0

    fun forTraits(traits: StreamTraits): String = buildString {
        resolution[traits.resolution]?.let(::append)
        quality[traits.quality]?.let(::append)
        traits.visualTags.forEach { tag -> visual(tag).forEach(::append) }
        traits.audioTags.forEach { tag -> audio[tag]?.let(::append) }
        traits.audioChannels.forEach { channels -> this@StreamBadgeMarkers.channels[channels]?.let(::append) }
        encode[traits.encode]?.let(::append)
        traits.languages.forEach { language -> this@StreamBadgeMarkers.language[language]?.let(::append) }
    }

    /** A marker from its eight bits, as the formatter writes it: 0 is U+200C, 1 is U+200D. */
    private fun code(bits: String): String = buildString {
        append(START)
        bits.forEach { append(if (it == '1') '‍' else '‌') }
        append(END)
    }

    private val resolution = mapOf(
        DebridStreamResolution.P2160 to code("00011001"),
        DebridStreamResolution.P1440 to code("00011010"),
        DebridStreamResolution.P1080 to code("00011011"),
        DebridStreamResolution.P720 to code("00011100"),
        DebridStreamResolution.P576 to code("00011101"),
        DebridStreamResolution.P480 to code("00011110"),
        DebridStreamResolution.P360 to code("00011111"),
    )

    private val quality = mapOf(
        DebridStreamQuality.BLURAY_REMUX to code("00100010"),
        DebridStreamQuality.BLURAY to code("00100011"),
        DebridStreamQuality.WEB_DL to code("00100100"),
        DebridStreamQuality.WEBRIP to code("00100101"),
        DebridStreamQuality.HDRIP to code("00100110"),
        DebridStreamQuality.HD_RIP to code("00100111"),
        DebridStreamQuality.DVDRIP to code("00101000"),
        DebridStreamQuality.HDTV to code("00101001"),
        DebridStreamQuality.SCR to code("00101010"),
        DebridStreamQuality.TC to code("00101011"),
        DebridStreamQuality.TS to code("00101100"),
        DebridStreamQuality.CAM to code("00101101"),
    )

    private val dv = code("00000001")
    private val hdr10Plus = code("00000010")
    private val hdr10 = code("00000011")
    private val hdr = code("00000100")
    private val hlg = code("00000101")
    private val tenBit = code("00000110")
    private val sdr = code("00000111")
    private val ai = code("00001000")

    /** AIOStreams' "HDR+DV" and "... Only" tags reach the formatter as their parts, so they do here. */
    private fun visual(tag: DebridStreamVisualTag): List<String> = when (tag) {
        DebridStreamVisualTag.HDR_DV -> listOf(hdr, dv)
        DebridStreamVisualTag.DV_ONLY, DebridStreamVisualTag.DV -> listOf(dv)
        DebridStreamVisualTag.HDR_ONLY, DebridStreamVisualTag.HDR -> listOf(hdr)
        DebridStreamVisualTag.HDR10_PLUS -> listOf(hdr10Plus)
        DebridStreamVisualTag.HDR10 -> listOf(hdr10)
        DebridStreamVisualTag.HLG -> listOf(hlg)
        DebridStreamVisualTag.TEN_BIT -> listOf(tenBit)
        DebridStreamVisualTag.SDR -> listOf(sdr)
        DebridStreamVisualTag.AI -> listOf(ai)
        DebridStreamVisualTag.THREE_D, DebridStreamVisualTag.IMAX, DebridStreamVisualTag.H_OU,
        DebridStreamVisualTag.H_SBS, DebridStreamVisualTag.UNKNOWN -> emptyList()
    }

    private val audio = mapOf(
        DebridStreamAudioTag.ATMOS to code("00001001"),
        DebridStreamAudioTag.DD_PLUS to code("00001010"),
        DebridStreamAudioTag.DD to code("00001011"),
        DebridStreamAudioTag.DTS_X to code("00001100"),
        DebridStreamAudioTag.DTS_HD_MA to code("00001101"),
        DebridStreamAudioTag.DTS_HD to code("00001110"),
        DebridStreamAudioTag.DTS_ES to code("00001111"),
        DebridStreamAudioTag.DTS to code("00010000"),
        DebridStreamAudioTag.TRUEHD to code("00010001"),
        DebridStreamAudioTag.OPUS to code("00010010"),
        DebridStreamAudioTag.AAC to code("00010011"),
        DebridStreamAudioTag.FLAC to code("00010100"),
    )

    private val channels = mapOf(
        DebridStreamAudioChannel.CH_7_1 to code("00010101"),
        DebridStreamAudioChannel.CH_6_1 to code("00010110"),
        DebridStreamAudioChannel.CH_5_1 to code("00010111"),
        DebridStreamAudioChannel.CH_2_0 to code("00011000"),
    )

    private val encode = mapOf(
        DebridStreamEncode.AV1 to code("00101110"),
        DebridStreamEncode.HEVC to code("00101111"),
        DebridStreamEncode.AVC to code("00110000"),
        DebridStreamEncode.XVID to code("00110001"),
        DebridStreamEncode.DIVX to code("00110010"),
    )

    /**
     * Audio languages use their own alphabet: U+2062 after the start, then four of U+200C, U+200D and U+2060.
     * Latino is AIOStreams' ES-MX. "Multi" names no language, so it has no marker.
     */
    private val language = mapOf(
        DebridStreamLanguage.EN to "⁣⁢⁠‌‌‌⁤",
        DebridStreamLanguage.JA to "⁣⁢‌‍‌‌⁤",
        DebridStreamLanguage.ZH to "⁣⁢‍‍‌‌⁤",
        DebridStreamLanguage.PT to "⁣⁢‍⁠‌‌⁤",
        DebridStreamLanguage.ES to "⁣⁢⁠⁠‌‌⁤",
        DebridStreamLanguage.LA to "⁣⁢‍‌‌‌⁤",
        DebridStreamLanguage.FR to "⁣⁢‌‌‍‌⁤",
        DebridStreamLanguage.DE to "⁣⁢‍‌‍‌⁤",
        DebridStreamLanguage.IT to "⁣⁢⁠‌‍‌⁤",
        DebridStreamLanguage.KO to "⁣⁢‌‍‍‌⁤",
        DebridStreamLanguage.HI to "⁣⁢‍‍‍‌⁤",
        DebridStreamLanguage.PL to "⁣⁢‌⁠‌‍⁤",
        DebridStreamLanguage.CS to "⁣⁢‍⁠‌‍⁤",
    )
}
