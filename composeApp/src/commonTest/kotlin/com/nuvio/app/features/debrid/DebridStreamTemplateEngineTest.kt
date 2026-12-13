package com.nuvio.app.features.debrid

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The template language against AIOStreams' custom formatter behaviour (read 2026-12-08). */
class DebridStreamTemplateEngineTest {
    private val engine = DebridStreamTemplateEngine()

    private val values = mapOf<String, Any?>(
        "stream.resolution" to "2160p",
        "stream.quality" to "BluRay REMUX",
        "stream.encode" to "HEVC",
        "stream.visualTags" to listOf("DV", "HDR10"),
        "stream.audioTags" to listOf("TrueHD", "Atmos"),
        "stream.audioChannels" to listOf("7.1"),
        "stream.languages" to listOf("English", "Japanese"),
        "stream.languageEmojis" to listOf("🇬🇧", "🇯🇵"),
        "stream.size" to 62_400_000_000L,
        "stream.duration" to 7_265_000L,
        "stream.seeders" to 42L,
        "stream.releaseGroup" to "FraMeSToR",
        "stream.proxied" to false,
        "stream.type" to "debrid",
        "service.cached" to true,
        "service.shortName" to "RD",
        "addon.name" to "Torrentio",
        "stream.message" to null,
    )

    private fun render(template: String) = engine.render(template, values)

    @Test
    fun `plain fields and case-insensitive names`() {
        assertEquals("2160p HEVC", render("{stream.resolution} {Stream.Encode}"))
    }

    @Test
    fun `lists render comma joined and join takes a separator`() {
        assertEquals("DV,HDR10", render("{stream.visualTags}"))
        assertEquals("DV | HDR10", render("{stream.visualTags::join(' | ')}"))
        assertEquals("DV, HDR10", render("{stream.visualTags::join}"))
    }

    @Test
    fun `conditions with two and three branches`() {
        assertEquals("⚡", render("{service.cached::istrue[\"⚡\"||\"⏳\"]}"))
        assertEquals("Cached", render("{service.cached[\"Cached\"||\"Uncached\"||\"Unknown\"]}"))
        assertEquals("Unknown", render("{stream.message[\"yes\"||\"no\"||\"Unknown\"]}"))
        // A modifier check on a missing field is false, not absent.
        assertEquals("no", render("{stream.message::exists[\"yes\"||\"no\"||\"Unknown\"]}"))
        assertEquals("", render("{stream.message::istrue[\"yes\"||\"\"]}"))
    }

    @Test
    fun `comparators read left to right`() {
        assertEquals(
            "Seeders: 42",
            render("{service.cached::isfalse::or::stream.type::=debrid::and::stream.seeders::>0[\"Seeders: {stream.seeders}\"||\"\"]}"),
        )
        assertEquals("x", render("{stream.proxied::istrue::xor::service.cached::istrue[\"x\"||\"y\"]}"))
    }

    @Test
    fun `comparison operators`() {
        assertEquals("yes", render("{stream.resolution::\$2160[\"yes\"||\"no\"]}"))
        assertEquals("yes", render("{stream.resolution::^p[\"yes\"||\"no\"]}"))
        assertEquals("yes", render("{stream.quality::~remux[\"yes\"||\"no\"]}"))
        assertEquals("yes", render("{stream.visualTags::~DV[\"yes\"||\"no\"]}"))
        assertEquals("yes", render("{stream.seeders::>=42[\"yes\"||\"no\"]}"))
        assertEquals("no", render("{stream.seeders::<10[\"yes\"||\"no\"]}"))
        assertEquals("yes", render("{stream.languages::in('french','japanese')[\"yes\"||\"no\"]}"))
    }

    @Test
    fun `nested branches with and without escaped quotes`() {
        assertEquals(
            "2160p BluRay REMUX",
            render("{stream.resolution::exists[\"{stream.quality::exists[\"{stream.resolution} {stream.quality}\"||\"{stream.resolution}\"]}\"||\"Unknown\"]}"),
        )
        assertEquals(
            "HEVC",
            render("{stream.resolution::exists[\"{stream.encode::exists[\\\"{stream.encode}\\\"||\\\"\\\"]}\"||\"\"]}"),
        )
    }

    @Test
    fun `groups vanish when a plain field in them is missing`() {
        assertEquals("", render("{?📅 {stream.age} ?}"))
        assertEquals("👥 42 ", render("{?👥 {stream.seeders} ?}"))
        assertEquals("[2160p · BluRay REMUX]", render("{?[{stream.resolution}{? · {stream.quality}?}]?}"))
        assertEquals("[2160p]", render("{?[{stream.resolution}{? · {stream.age}?}]?}"))
    }

    @Test
    fun `removeLine drops its line, newLine survives the blank-line pass, blank lines go`() {
        assertEquals(
            "a\nc",
            render("a\n{stream.message::exists[\"x\"||\"{tools.removeLine}\"]} b\n\n   \nc"),
        )
        assertEquals("a\n\nb", render("a{tools.newLine}{tools.newLine}b"))
        assertEquals("a\nb", render("a\\nb"))
    }

    @Test
    fun `byte, bitrate, time and star formats`() {
        assertEquals("62.4 GB", render("{stream.size::bytes}"))
        assertEquals("58.11 GiB", render("{stream.size::bytes2}"))
        assertEquals("62 GB", render("{stream.size::rbytes}"))
        assertEquals("62.4 GB", render("{stream.size::sbytes}"))
        assertEquals("2h:1m:5s", render("{stream.duration::time}"))
        assertEquals("2h 01m", render("{stream.duration::time('%-Hh %Mm')}"))
        // With no hours token the minutes carry the total.
        assertEquals("121m", render("{stream.duration::time('%-Mm')}"))
        assertEquals("68.71 Mbps", engine.render("{stream.bitrate::bitrate}", mapOf("stream.bitrate" to 68_712_000L)))
        assertEquals("★★★⯪", engine.render("{x.score::star}", mapOf("x.score" to 75L)))
        assertEquals("★★★⯪☆", engine.render("{x.score::pstar}", mapOf("x.score" to 75L)))
        assertEquals("1,234,567", engine.render("{x.n::comma}", mapOf("x.n" to 1_234_567L)))
    }

    @Test
    fun `string modifiers`() {
        assertEquals("2160ᴘ", render("{stream.resolution::smallcaps}"))
        assertEquals("₂₁₆₀ᴘ", render("{stream.resolution::subscript::smallcaps}"))
        assertEquals("ЯⅼuRay REMUX", render("{stream.quality::translate('Bl','Яⅼ')}"))
        assertEquals("Bluray Remux", render("{stream.quality::title}"))
        assertEquals("Fra…", render("{stream.releaseGroup::truncate(3)}"))
        assertEquals("N/A", render("{'n/a'::upper}"))
        assertEquals("Unknown", render("{stream.age::default('Unknown')}"))
        assertEquals("BluRay", render("{stream.quality::remove(' REMUX')}"))
        assertEquals("HDR | DV", render("{stream.visualTags::reverse::replace('HDR10','HDR')::unique::join(' | ')}"))
        assertEquals("ᴅᴠ,ʜᴅʀ10", render("{stream.visualTags::smallcaps}"))
    }

    @Test
    fun `list modifiers`() {
        assertEquals("2", render("{stream.visualTags::length}"))
        assertEquals("DV", render("{stream.visualTags::first}"))
        assertEquals("HDR10", render("{stream.visualTags::last}"))
        assertEquals("Atmos", render("{stream.audioTags::keep('atmos')::join(' ')}"))
        assertEquals("TrueHD", render("{stream.audioTags::slice(0,1)::join(' ')}"))
        assertEquals("E2 E10", engine.render("{x.e::sort::join(' ')}", mapOf("x.e" to listOf("E10", "E2"))))
        assertEquals("🇬🇧🇯🇵", render("{stream.languages::languageEmoji::join('')}"))
        assertEquals("EN JA", render("{stream.languages::languageCode::join(' ')}"))
    }

    @Test
    fun `dates`() {
        assertEquals(
            "Tuesday 8th December 2026",
            engine.render("{x.d::date('%A %o %B %Y')}", mapOf("x.d" to "2026-12-08")),
        )
    }

    @Test
    fun `unknown fields are absent and unknown modifiers say so`() {
        assertEquals("", render("{stream.seadexBest}"))
        assertEquals("no", render("{stream.seadexBest::istrue[\"yes\"||\"no\"]}"))
        assertEquals("{unknown_string_modifier(sparkle)}", render("{stream.resolution::sparkle}"))
    }

    @Test
    fun `broken braces are left as text`() {
        assertEquals("{ not a field } 2160p", render("{ not a field } {stream.resolution}"))
        assertEquals("open { 2160p", render("open { {stream.resolution}"))
    }

    @Test
    fun `older templates keep working`() {
        assertEquals(
            DebridStreamFormatterDefaults.LEGACY_NAME_TEMPLATE.let { engine.render(it, values) },
            "4K RD Ready",
        )
        assertEquals("2160p RD Instant", render(DebridStreamFormatterDefaults.NAME_TEMPLATE))
    }

    @Test
    fun `a full AIOStreams-style template renders cleanly`() {
        val name = "{stream.proxied::istrue[\"🕵️ \"||\"\"]}{stream.type::=p2p[\"[P2P] \"||\"\"]}" +
            "{service.shortName::exists[\"[{service.shortName}\"||\"\"]}{service.cached::istrue[\"⚡] \"||\"\"]}" +
            "{service.cached::isfalse[\"⏳] \"||\"\"]}{addon.name}{tools.newLine}{stream.resolution::exists[\"{stream.resolution}\"||\"Unknown\"]}"
        val description = """
            {stream.quality::exists["🎥 {stream.quality} "||""]}{stream.encode::exists["🎞️ {stream.encode} "||""]}{stream.releaseGroup::exists["🏷️ {stream.releaseGroup}"||""]}
            {stream.visualTags::exists["📺 {stream.visualTags::join(' | ')} "||""]}{stream.audioTags::exists["🎧 {stream.audioTags::join(' | ')} "||""]}{stream.audioChannels::exists["🔊 {stream.audioChannels::join(' | ')}"||""]}
            {stream.size::>0["📦 {stream.size::sbytes} "||""]}{stream.duration::>0["⏱️ {stream.duration::time} "||""]}{stream.seeders::>0["👥 {stream.seeders} "||""]}{?📅 {stream.age} ?}
            {stream.languageEmojis::exists["🌎 {stream.languageEmojis::join(' ')}"||""]}
            {stream.message::exists["ℹ️ {stream.message}"||"{tools.removeLine}"]}
        """.trimIndent()

        assertEquals("[RD⚡] Torrentio\n2160p", render(name))
        val rendered = render(description)
        assertEquals(
            "🎥 BluRay REMUX 🎞️ HEVC 🏷️ FraMeSToR\n" +
                "📺 DV | HDR10 🎧 TrueHD | Atmos 🔊 7.1\n" +
                "📦 62.4 GB ⏱️ 2h:1m:5s 👥 42 \n" +
                "🌎 🇬🇧 🇯🇵",
            rendered,
        )
        assertFalse('{' in rendered || '}' in rendered || '"' in rendered)
        assertTrue(TEMPLATE_REMOVE_LINE !in rendered)
    }

    @Test
    fun `slice and truncate take any index`() {
        fun list(modifier: String) = engine.render("{a.b::$modifier::join('')}", mapOf("a.b" to listOf("a", "b", "c", "d")))
        assertEquals("d", list("slice(-1)"))
        assertEquals("bc", list("slice(-3,-1)"))
        assertEquals("abc", list("slice(0,-1)"))
        assertEquals("bc", list("slice(1,3)"))
        assertEquals("abcd", list("slice(-9,9)"))
        assertEquals("", list("slice(9)"))
        assertEquals("", list("slice(3,1)"))
        assertEquals("{invalid_expression(truncate)}", render("{addon.name::truncate(-1)}"))
        assertEquals("Torr…", render("{addon.name::truncate(4)}"))
    }

    @Test
    fun `numbers with decimals print as JavaScript does`() {
        fun comma(value: Any) = engine.render("{a.b::comma}", mapOf("a.b" to value))
        assertEquals("1,234.56", comma(1234.56))
        assertEquals("1,234.1", comma(1234.1))
        assertEquals("1,234.001", comma(1234.001))
        assertEquals("1,235", comma(1234.9996))
        assertEquals("-1,234.5", comma(-1234.5))
        assertEquals("1,234,567", comma(1_234_567L))
        assertEquals("NaN", comma(Double.NaN))
        listOf("bytes", "rbytes2", "sbytes").forEach {
            assertEquals("0 B", engine.render("{a.b::$it}", mapOf("a.b" to Double.NaN)))
        }
    }

    @Test
    fun `removing a field the stream lacks changes nothing`() {
        assertEquals("Torrentio", render("{addon.name::remove({stream.message})}"))
        assertEquals("DV,HDR10", render("{stream.visualTags::remove({stream.message})}"))
        assertEquals("{unknown_string_modifier(remove)}", render("{addon.name::remove()}"))
    }

    @Test
    fun `an apostrophe inside a compared word is not a quote`() {
        fun edition(template: String) = engine.render(template, mapOf("stream.edition" to "Director's Cut"))
        assertEquals("DC", edition("{stream.edition::=Director's Cut[\"DC\"||\"\"]}"))
        assertEquals("[DC]", edition("{stream.edition::exists[\"[{stream.edition::=Director's Cut['DC'||'']}]\"||\"\"]}"))
        assertEquals("It's a Director's Cut", edition("It's a {stream.edition}"))
    }
}
