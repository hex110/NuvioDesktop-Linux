package com.nuvio.app.features.streams

import com.nuvio.app.features.debrid.DebridSettings
import com.nuvio.app.features.usenet.UsenetStreamFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Tamtaro's AIOStreams formatter, checked line by line against what AIOStreams' own preview prints. */
class AioStreamsTemplateTest {
    private val settings = DebridSettings(streamNameTemplate = NAME, streamDescriptionTemplate = DESCRIPTION)

    private val profile = StreamScoreProfile(
        enabled = true,
        points = mapOf("quality_2160p_remux" to 900, "quality_2160p_bluray" to 800, "quality_1080p_web_dl" to 400, "hdr_dolby_vision" to 100),
    )

    private fun show(stream: StreamItem, series: Boolean = false, runtime: Int? = 152) = StreamDisplayFormat.apply(
        stream = stream,
        mode = StreamFormatterMode.CUSTOM,
        usenetSubject = UsenetStreamFormat.Subject("Movie Title", 2023, series, runtime),
        showReleaseName = false,
        debridSettings = settings,
        scoring = StreamScoring(profile, if (series) StreamScoreContext.EPISODE else StreamScoreContext.MOVIE),
    )

    /** The lines without the template's invisible padding. */
    private fun String?.lines() = orEmpty().split('\n')
        .map { line -> line.filterNot { it in "\u200B\u200D\u200F" }.replace('\u00A0', ' ').trim().replace(Regex(" +"), " ") }

    private val debridio = StreamItem(
        name = "[TB ⚡]\nDebridio 4K",
        description = "Movie Title 2023 UHD BluRay 2160p TrueHD Atmos 7 1 DV HDR10+ HEVC HYBRID REMUX-FraMeSToR\n💾 72.6 GB",
        url = "https://addon.debridio.test/play/movie/torbox/abc",
        addonName = "Debridio - Scraper TB",
        addonId = "debridio",
        sourceTotalSizeBytes = 78_000_000_000,
        badges = listOf(StreamBadge(name = "4K", imageURL = "https://example.test/4k.png")),
        behaviorHints = StreamBehaviorHints(
            filename = "Movie Title 2023 UHD BluRay 2160p TrueHD Atmos 7 1 DV HDR10+ HEVC HYBRID REMUX-FraMeSToR",
        ),
    )

    @Test
    fun `an addon's debrid link reads as it does in AIOStreams`() {
        val shown = show(debridio)
        assertEquals(listOf("4K ⚡", "\u2329Remux\u232A", "★★★★★"), shown.name.lines())
        assertTrue(shown.name.orEmpty().startsWith("\u00A0\u00A0\u00A04K"), "the first line keeps its indent")
        assertEquals(
            listOf(
                "✎ Movie Title (2023)",
                "▣ HEVC ✦ DV · HDR10+",
                "♬ Atmos · TrueHD ♯ 7.1",
                "◈ 78 GB · 68.4 ᴹᵇᵖˢ",
                "⛉ [TB] Debridio - Scraper TB · FraMeSToR",
                "» ₁₀₀₀",
            ),
            shown.description.lines(),
        )
    }

    @Test
    fun `a built-in Usenet release uses the templates too`() {
        val release = "Movie.Title.2023.1080p.WEB-DL.DDP5.1.H.264-NTb"
        val stream = StreamItem(
            name = "🌐 1080p",
            description = "⚡Movie Title | 2023",
            addonName = "Built-in Usenet",
            addonId = com.nuvio.app.features.usenet.BuiltInUsenet.GROUP_ID,
            streamType = "usenet",
            nzbUrl = "https://indexer.test/get",
            usenetIndexer = "AltHub",
            usenetPublishedAt = System.currentTimeMillis() - 10 * 86_400_000L - 60_000L,
            behaviorHints = StreamBehaviorHints(filename = release, videoSize = 8_000_000_000),
        )
        val shown = show(stream)
        assertEquals(listOf("1080P⁽ⁿᶻᵇ⁾⚡", "\u2329Web-dl\u232A", "★★"), shown.name.lines())
        val lines = shown.description.lines()
        assertTrue("◈ 8 GB · 7.02 ᴹᵇᵖˢ · 10d" in lines, lines.toString())
        assertTrue("⛉ Built-in Usenet · NTb · AltHub" in lines, lines.toString())

        val kept = show(stream.copy(description = "📖Movie Title | 2023"))
        assertTrue(kept.description.orEmpty().startsWith("☁"), kept.description)
        // Addon mode, and Custom with no templates set, keep the HTPC layout.
        for ((mode, templates) in listOf(StreamFormatterMode.ADDON to settings, StreamFormatterMode.CUSTOM to DebridSettings())) {
            assertEquals(
                stream.name,
                StreamDisplayFormat.apply(stream, mode, UsenetStreamFormat.Subject(), false, templates).name,
            )
        }
    }

    @Test
    fun `the service and its cache state come from the addon's text`() {
        fun fields(name: String, addon: String = "Addon", url: String = "https://host.test/x") = StreamDisplayFormat.apply(
            stream = debridio.copy(name = name, addonName = addon, url = url),
            mode = StreamFormatterMode.CUSTOM,
            usenetSubject = UsenetStreamFormat.Subject(),
            showReleaseName = false,
            debridSettings = DebridSettings(
                streamNameTemplate = "{stream.type} {service.shortName} {service.cached[\"yes\"||\"no\"||\"unknown\"]}",
            ),
        ).name
        assertEquals("debrid TB yes", fields("[TB+] Torrentio\n4K"))
        assertEquals("debrid RD no", fields("[RD download] Torrentio\n4K"))
        assertEquals("debrid PM no", fields("[PM⬇️] Comet 2160p"))
        assertEquals("debrid RD no", fields("[RD]\nMediaFusion"))
        // The plus of a format is not the service's.
        assertEquals("debrid RD no", fields("[RD] Comet\n1080p DD+"))
        assertEquals("debrid RD no", fields("[RD] Comet\n2160p HDR+"))
        assertEquals("debrid RD yes", fields("RD+ Comet\n1080p DD+"))
        assertEquals("debrid AD yes", fields("4K AllDebrid ⚡"))
        assertEquals("debrid TB unknown", fields("4K", url = "https://host.test/play/torbox/1"))
        assertEquals("debrid TB unknown", fields("4K", addon = "Debridio - Scraper TB"))
        assertEquals("http  unknown", fields("4K WEB-DL HDR SDR"))
    }

    @Test
    fun `a site's tag is not part of the title`() {
        val shown = show(debridio.copy(behaviorHints = StreamBehaviorHints(filename = "【更多高清影视请访问 www.example.com】Movie.Title.2023.2160p.BluRay.x265-CtrlHD.mkv")))
        assertEquals("✎ Movie Title (2023)", shown.description.lines().first())
        assertFalse("example" in shown.description.orEmpty())
    }

    private companion object {
        const val NAME =
        "{stream.resolution::exists[\"{stream.resolution::replace('2160p','\u00A0\u00A0\u00A04K\u00A0')::replace('1440p','\u00A0\u00A0\u00A0\u00A02K\u00A0')::replace" +
        "('p','P')}\u200D\"||\"\u200D\u00A0\u00A0\u00A0\u00A0\u00A0\"]}{?\u200D{stream.type::replace('debrid','\u00A0\u00A0\u00A0\u00A0')::replace('p2p','⁽ᵖ²ᵖ⁾')::replace('live','⁽ˡᶦ" +
        "ᵛᵉ⁾')::replace('http','⁽ʷᵉᵇ⁾')::replace('usenet','\u200D⁽ⁿᶻᵇ⁾\u200D')::replace('stremio-usenet','\u200F⁽ⁿᶻᵇ⁾')::replace('info" +
        "','⁽ᶦⁿᶠᵒ⁾')::replace('statistic','⁽ˢᵗᵃᵗˢ⁾')::replace('external','⁽ᵉˣᵗ⁾')::replace('error','⁽ᵉʳʳᵒʳ⁾')::replace(" +
        "'youtube','⁽ʸᵗ⁾')}\u200D\u200D\u200D?}{service.cached[\"⚡\"||\"\u200D⏳\u200D\u200B\"||\"\"]}{?\u200D\u200D\n\u00A0\u00A0〈{stream.quality::title::replace('Bluray Remux'" +
        ",'Remux')::replace('Web-dl','Web\u200D-\u200Ddl')::replace('Hc Hd-rip','HC\u00A0HDRip')::replace('Hdrip','HDRip')}〉\u200D\u00A0\u00A0\u00A0\u00A0\u00A0?}{s" +
        "tream.message::~Download[\"{tools.removeLine}\n\u200B\"||\"\"]}{?\u200D\n\u00A0\u00A0{stream.nSeScore::star::replace('⯪','☆')}\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0" +
        "\u00A0\u00A0?}{stream.message::~Download[\"{tools.removeLine}\n\u200B\"||\"\"]}"
        const val DESCRIPTION =
        "{stream.title::exists[\"{stream.library::istrue[\"☁︎\"||\"{stream.preloading::istrue[\"➤\"||\"✎\"]}\"]}  {stream.date::" +
        "exists[\"{stream.title::title::truncate(25)}\"||\"{stream.title::title::truncate(20)}\"]}\"||\"\"]}{? · {stream.count" +
        "ry} ?}{metadata.queryType::~series[\"{stream.date::exists[\"\n▦  {stream.date::date('%-d %b %Y')}\"||\"\"]}\"||\"{stre" +
        "am.date::exists[\"▦  {stream.date::date('%-d %b %Y')} \"||\"{? ({stream.year::replace('-20', '-')::replace('-19'," +
        " '-')}) ?}\"]}\"]}{?  {stream.seasonEpisode::join('·')::replace('E','ᴇ')::replace('S','s')::translate('012345678" +
        "9','₀₁₂₃₄₅₆₇₈₉')}?}\n{?▣  {stream.encode} ?}{stream.visualTags::exists[\"{stream.visualTags::in('DV','HLG','HDR'" +
        ",'HDR10','HDR10+')[\"✦ \"||\"✧ \"]}{stream.visualTags::sort::join(' · ')::replace('HDR · HDR','HDR')::replace('HDR" +
        "10 · HDR10','HDR10')}  \"||\"\"]}{stream.visualTags::sort::join(' · ')::replace('HDR · HDR','HDR')::replace('HDR1" +
        "0 · HDR10','HDR10')::length::<=6::and::stream.audioTags::lsort::join(' · ')::replace('DD · DD','DD')::replace(" +
        "'DTS · DTS','DTS')::length::<=10::and::stream.audioChannels::length::<=2[\"{?♬ {stream.audioTags::lsort::join('" +
        " · ')::replace('DD · DD','DD')::replace('DTS · DTS','DTS')}?}{?  ♯ {stream.audioChannels::rsort::join(' · ')}?" +
        "}\"||\"\"]}\n{stream.visualTags::sort::join(' · ')::replace('HDR · HDR','HDR')::replace('HDR10 · HDR10','HDR10')::" +
        "length::>6::or::stream.audioTags::lsort::join(' · ')::replace('DD · DD','DD')::replace('DTS · DTS','DTS')::len" +
        "gth::>10::or::stream.audioTags::lsort::join(' · ')::replace('DD · DD','DD')::replace('DTS · DTS','DTS')::lengt" +
        "h::>10::or::stream.audioChannels::length::>2[\"{?♬  {stream.audioTags::lsort::join(' · ')::replace('DD · DD','D" +
        "D')::replace('DTS · DTS','DTS')}?}{?  ♯ {stream.audioChannels::rsort::join(' · ')}?}\"||\"\"]}\n{stream.size::>0[\"" +
        "{stream.seasonPack[\"❖ \"||\"◈ \"||\"\"]}{stream.size::>0::and::stream.folderSize::>0::and::stream.size::sbytes::~GB" +
        "::and::stream.folderSize::sbytes::~GB[\"{stream.size::sbytes::replace(' GB','')}\"||\"{stream.size::sbytes}\"]}\"||" +
        "\"\"]}{stream.folderSize::>0[\" / {stream.folderSize::sbytes}\"||\"\"]}{? · {stream.bitrate::sbitrate::replace('Mbps" +
        "','ᴹᵇᵖˢ')::replace('Kbps','ᴷᵇᵖˢ')}?}{stream.message::~Download[\"{tools.removeLine}\"||\"\"]}{service.cached::isfa" +
        "lse::or::stream.type::=p2p::and::stream.seeders::>0[\"⇄ {stream.seeders}❦\"||\"\"]}{? · {stream.age}?}\n{stream.pro" +
        "xied[\"⛊ \"||\"⛉ \"]}{?[{service.shortName}] ?}{addon.name}{stream.private[\" ⚿ ᴘʀɪᴠᴀᴛᴇ \"||\"\"]}{? · {stream.release" +
        "Group::truncate(13)}?}{stream.indexer::exists[\" · {stream.indexer::truncate(13)}\"||\"\"]}{stream.message::~Downl" +
        "oad[\"{tools.removeLine}\n\"||\"\"]}\n{?{stream.audioTracks::where('lang={user.languages}')::exists::or::stream.uSma" +
        "llLanguageCodes::exists::or::stream.subbed::or::stream.subtitleTracks::where('lang={user.subtitles}')::exists:" +
        ":or::stream.uSmallSubtitleCodes::exists[\"{stream.mediaInfoQuality::exists[\"✓\"||\"⛿\"]}\"||\"\"]}{stream.audioTracks" +
        "::where('lang={user.languages}')::exists[\" {stream.audioTracks::where('lang={user.languages}')::each(\"{track.l" +
        "ang::languageCode::smallcaps::replace('ꜱ','s')}{track.title::~descriptive::or::track.visualImpaired[\"ᵈᵉˢᶜʳⁱᵇᵉᵈ" +
        "\"||\"\"]}{track.commentary[\"ᶜᵒᵐᵐ\"||\"\"]}\")::unique::join(' · ')}\"||\"{stream.uSmallLanguageCodes::exists[\" {stream" +
        ".uSmallLanguageCodes::join(' · ')::replace('ꜱ','s')::replace('ᴅᴜᴀʟ ᴀᴜᴅɪᴏ','ᴅᴜᴏ')::replace('ᴅᴜʙʙᴇᴅ','ᴅᴜʙ')}\"||\"" +
        "\"]}\"]}{stream.subbed[\"{stream.uLanguages::exists[\" · sᴜʙ \"||\" sᴜʙ \"]}\"||\"\"]}{stream.subtitleTracks::where('lan" +
        "g={user.subtitles}')::exists[\"({stream.subtitleTracks::where('lang={user.subtitles}')::each(\"{track.lang::lang" +
        "uageCode::smallcaps::replace('ꜱ','s')}{track.title::~dubtitle::or::track.title::~cc[\"{metadata.queryType::~ani" +
        "me[\"ᵈᵘᵇ\"||\"\"]}\"||\"\"]}{track.title::~sign::or::track.forced::or::track.title::~forced[\"ᶠᵒʳᶜᵉᵈ\"||\"\"]}{track.titl" +
        "e::~cc::or::track.hearingImpaired::or::track.title::~sdh[\"{metadata.queryType::~anime::isfalse[\"ᶜᶜ\"||\"\"]}\"||\"\"" +
        "]}\")::unique::join(' · ')})\"||\"{stream.uSmallSubtitleCodes::exists[\"({stream.uSmallSubtitleCodes::join(' · '):" +
        ":replace('ꜱ','s')})\"||\"\"]}\"]} ?}\n{stream.message::length::>0::or::stream.rseMatched::length::>0::or::stream.ed" +
        "itions::exists::or::stream.network::exists::or::stream.seScore::>0::or::stream.seScore::<0[\" » \"||\"\"]}{stream." +
        "seadex[\"{stream.seadexBest[\" ʙᴇsᴛ ʀᴇʟᴇᴀsᴇ \"||\" ᴀʟᴛ ʙᴇsᴛ ʀᴇʟᴇᴀsᴇ \"]}\"||\"\"]}{stream.rseMatched::length::>0[\"{str" +
        "eam.rseMatched::remove('TrueHD ATMOS','DD+ ATMOS','ATMOS','TrueHD','DTS-HD MA','FLAC','DTS-HD HRA','DD+','DD'," +
        "'DTS-ES','DTS X','DTS','AAC','Opus','DV (Disk)','DV','HDR10+ Boost','HDR','IMAX Enhanced','IMAX','INTERNAL','N" +
        "o-RlsGroup','FHD','HD','4K','126811','Season Pack')::join(' ')::replace('UHD ','')::replace('HD ','')::replace" +
        "('Movies Anywhere','MA')::replace('Streaming Boost','')::translate('0123456789','₀₁₂₃₄₅₆₇₈₉')::smallcaps::repl" +
        "ace('ꜱ','s')} \"||\"\"]}{stream.rseMatched::length::>0::isfalse::and::stream.network::exists[\"{stream.network::sm" +
        "allcaps::replace('ꜱ','s')} \"||\"\"]}{stream.rseMatched::length::>0::isfalse::and::stream.network::exists::isfals" +
        "e::and::stream.editions::exists[\"{stream.editions::join('  ')::remove('Edition')::smallcaps::replace('ꜱ','s')}" +
        " \"||\"\"]}{stream.message::length::>0[\"{stream.message::replace('NZB Health: ✅','✅ ɴᴢʙ')::replace('NZB Health: 🧝" +
        "','🧝 ɴᴢʙ')::replace('AvailNZB 💚','💚 ɴᴢʙ')::replace('NZB Health: ⚠️','ᴜɴᴠᴇʀɪғɪᴇᴅ ɴᴢʙ')::replace('NZB Health: 🚫'" +
        ",'✘ɴᴢʙ')::smallcaps::replace('ꜱ','s')} \"||\"\"]}{stream.seScore::>0::or::stream.seScore::<0[\"{stream.seScore::st" +
        "ring::translate('0123456789','₀₁₂₃₄₅₆₇₈₉')}\"||\"\"]}{stream.message::~Download[\"{tools.removeLine}\"||\"\"]}{servic" +
        "e.cached::istrue::and::stream.message::~Download::istrue[\"\n➥ DL Stream\"||\"\"]}"
    }
}
