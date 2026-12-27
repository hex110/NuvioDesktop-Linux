package com.nuvio.app.features.iptv

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from GoatTV's XmltvTest.
class XmltvTest {

    private val xml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE tv SYSTEM "xmltv.dtd">
        <tv generator-info-name="test">
          <!-- comment with <tags> and "quotes -->
          <channel id="RTP1.pt">
            <display-name lang="pt">RTP 1</display-name>
            <icon src="https://example.com/rtp1.png"/>
          </channel>
          <channel id="sic.pt"><display-name>SIC HD</display-name></channel>
          <channel id="other.es"><display-name>Otro</display-name></channel>
          <programme start="20261019120000 +0100" stop="20261019130000 +0100" channel="RTP1.pt">
            <title lang="pt">Jornal da Tarde</title>
            <title lang="en">Afternoon News</title>
            <desc>Notícias &amp; mais</desc>
          </programme>
          <programme start="20261019130000 +0100" stop="20261019140000 +0100" channel="RTP1.pt">
            <title><![CDATA[Praça & Companhia]]></title>
          </programme>
          <programme start="20261019120000 +0000" stop="20261019123000 +0000" channel="sic.pt">
            <title>Primeiro Jornal &#8211; edição</title>
          </programme>
          <programme start="20261019120000 +0000" stop="20261019123000 +0000" channel="other.es">
            <title>Fuera</title>
          </programme>
          <programme start="20261001120000 +0000" stop="20261001123000 +0000" channel="sic.pt">
            <title>Antigo</title>
          </programme>
        </tv>
    """.trimIndent()

    private fun channel(uid: Int, name: String, epgId: String? = null) =
        IptvChannel(uid = uid, key = "k$uid", num = uid + 1, name = name, logo = null, categoryId = "g", epgId = epgId)

    @Test
    fun `parses times with and without zone`() {
        assertEquals(1792407600000L, XmltvParser.parseTime("20261019110000"))
        assertEquals(1792407600000L, XmltvParser.parseTime("20261019120000 +0100"))
        assertEquals(1792407600000L, XmltvParser.parseTime("20261019060000 -0500"))
        assertEquals(1792407600000L, XmltvParser.parseTime("202610191100"))
        assertNull(XmltvParser.parseTime("garbage"))
        assertNull(XmltvParser.parseTime("20261340110000"))
    }

    @Test
    fun `normalizes channel names`() {
        assertEquals("rtp1", XmltvGuide.normalizeName("PT: RTP 1 HD"))
        assertEquals("rtp1", XmltvGuide.normalizeName("RTP1"))
        assertEquals("sicnoticias", XmltvGuide.normalizeName("SIC Notícias FHD"))
        assertEquals("sporttv1", XmltvGuide.normalizeName("PT | Sport TV 1 4K"))
    }

    @Test
    fun `keeps only the playlist channels and the window, matching by id or name`() {
        val from = XmltvParser.parseTime("20261018000000")!!
        val to = XmltvParser.parseTime("20261021000000")!!
        val rtp = channel(0, "RTP 1", epgId = "rtp1.PT") // id in a different case
        val sic = channel(1, "PT: SIC") // no tvg-id: matched by name
        val none = channel(2, "Channel Without Guide")
        val guide = XmltvGuide.build("u", listOf(rtp, sic, none), from, to, fetchedAt = 1L) { it.parse(StringReader(xml)) }

        val rtpEpg = guide.entriesFor(rtp)
        assertEquals(listOf("Jornal da Tarde", "Praça & Companhia"), rtpEpg.map { it.title })
        assertEquals(XmltvParser.parseTime("20261019110000"), rtpEpg[0].startMs)

        val sicEpg = guide.entriesFor(sic)
        assertEquals(listOf("Primeiro Jornal – edição"), sicEpg.map { it.title }) // "Antigo" is outside the window
        assertTrue(guide.entriesFor(none).isEmpty())
        assertFalse(guide.programmes.containsKey("other.es"))
    }

    @Test
    fun `near-miss ids and names match, within one country`() {
        val sports = """
            <tv>
              <channel id="tntsports1.uk"><display-name>TNT Sports 1</display-name></channel>
              <channel id="skysportsplus.uk"><display-name>Sky Sports+</display-name></channel>
              <channel id="skysportsfootball.uk"><display-name>Sky Sports Football</display-name></channel>
              <programme start="20261019120000 +0000" stop="20261019140000 +0000" channel="tntsports1.uk"><title>Arsenal v Chelsea</title></programme>
              <programme start="20261019120000 +0000" stop="20261019140000 +0000" channel="skysportsplus.uk"><title>EFL Matchday</title></programme>
              <programme start="20261019120000 +0000" stop="20261019140000 +0000" channel="skysportsfootball.uk"><title>Super Sunday</title></programme>
            </tv>
        """.trimIndent()
        val from = XmltvParser.parseTime("20261018000000")!!
        val to = XmltvParser.parseTime("20261021000000")!!
        val tntById = channel(0, "VIP: TNT SPORT 1 SD", epgId = "TNTSport1.uk")
        val tntByName = channel(1, "UK: TNT SPORT 1 ᴿᴬᵂ")
        val plus = channel(2, "UK: SKY SPORTS + ᴿᴬᵂ", epgId = "SkySportsArena.uk")
        val italian = channel(3, "IT: SKY SPORT FOOTBALL 4K")
        val ugandan = channel(4, "UGA: SKY SPORT FOOTBALL")
        val unknown = channel(5, "SKY SPORT FOOTBALL")
        val guide = XmltvGuide.build("u", listOf(tntById, tntByName, plus, italian, ugandan, unknown), from, to, fetchedAt = 1L) { it.parse(StringReader(sports)) }
        assertEquals(listOf("Arsenal v Chelsea"), guide.entriesFor(tntById).map { it.title })
        assertEquals(listOf("Arsenal v Chelsea"), guide.entriesFor(tntByName).map { it.title })
        assertEquals(listOf("EFL Matchday"), guide.entriesFor(plus).map { it.title })
        assertTrue(guide.entriesFor(italian).isEmpty())
        assertTrue(guide.entriesFor(ugandan).isEmpty())
        assertEquals(listOf("Super Sunday"), guide.entriesFor(unknown).map { it.title })
        assertEquals("tntsport1uk", XmltvGuide.looseId(" TNTSports1.uk@HD "))
        assertEquals("skysportplus", XmltvGuide.looseName("VIP: Sky Sports + ᴴᴰ"))
    }

    @Test
    fun `name matches stay within the channel country even when another country appears first in the guide`() {
        val from = XmltvParser.parseTime("20261018000000")!!
        val to = XmltvParser.parseTime("20261021000000")!!
        val multiCountry = """
            <tv>
              <channel id="SkyCinemaAction.it"><display-name>Sky Cinema Action</display-name></channel>
              <channel id="SkyCinemaAction.uk"><display-name>Sky Cinema Action</display-name></channel>
              <channel id="BbcFood.es@HD"><display-name>BBC Food</display-name></channel>
              <programme start="20261019190000 +0000" stop="20261019210000 +0000" channel="SkyCinemaAction.it">
                <title>La mummia - Il ritorno</title>
              </programme>
              <programme start="20261019190000 +0000" stop="20261019210000 +0000" channel="SkyCinemaAction.uk">
                <title>The Mummy Returns</title>
              </programme>
              <programme start="20261019190000 +0000" stop="20261019200000 +0000" channel="BbcFood.es@HD">
                <title>La cocina de Rachel Khoo</title>
              </programme>
            </tv>
        """.trimIndent()
        val ukSky = channel(0, "UK: SKY CINEMA ACTION 4K")
        val itSky = channel(1, "IT: Sky Cinema Action HD")
        val ukFood = channel(2, "UK: BBC FOOD")
        val guide = XmltvGuide.build("u", listOf(ukSky, itSky, ukFood), from, to, fetchedAt = 1L) { it.parse(StringReader(multiCountry)) }
        assertEquals(listOf("The Mummy Returns"), guide.entriesFor(ukSky).map { it.title })
        assertEquals(listOf("La mummia - Il ritorno"), guide.entriesFor(itSky).map { it.title })
        assertTrue(guide.entriesFor(ukFood).isEmpty())
    }

    @Test
    fun `an iptv-org feed suffix still matches the guide's plain id`() {
        val from = XmltvParser.parseTime("20261018000000")!!
        val to = XmltvParser.parseTime("20261021000000")!!
        // iptv-org names the feed (`@SD`); guides built from its database do not.
        val rtp = channel(0, "Some Other Name", epgId = "RTP1.pt@SD")
        val guide = XmltvGuide.build("u", listOf(rtp), from, to, fetchedAt = 1L) { it.parse(StringReader(xml)) }
        assertEquals(listOf("Jornal da Tarde", "Praça & Companhia"), guide.entriesFor(rtp).map { it.title })
        assertEquals(listOf("bbcone.uk@hd", "bbcone.uk"), XmltvGuide.epgIdCandidates(" BBCOne.uk@HD "))
        assertEquals(listOf("bbcone.uk"), XmltvGuide.epgIdCandidates("BBCOne.uk"))
        assertEquals(emptyList(), XmltvGuide.epgIdCandidates(""))
    }

    @Test
    fun `free-service channels are matched to their guide by the id in the stream URL`() {
        val pluto = IptvProviderGuides.sources.single { it.key == "pluto" }
        val samsung = IptvProviderGuides.sources.single { it.key == "samsung" }
        assertEquals("569546031a619b8f07ce6e25", pluto.channelId("https://jmp2.uk/plu-569546031a619b8f07ce6e25.m3u8"))
        assertEquals("IN4000600Q", samsung.channelId("https://jmp2.uk/stvp-IN4000600Q"))
        assertNull(pluto.channelId("https://jmp2.uk/stvp-IN4000600Q"))
        assertNull(pluto.channelId("https://example.com/plu-569546031a619b8f07ce6e25.m3u8"))
        assertNull(pluto.channelId(null))

        val horror = channel(0, "Pluto TV Horror", epgId = "PlutoTVHorror.us@US")
            .copy(url = "https://jmp2.uk/plu-569546031a619b8f07ce6e25.m3u8")
        val elsewhere = channel(1, "Elsewhere").copy(url = "https://cdn.example/live.m3u8")
        val forGuide = IptvProviderGuides.channelsFor(pluto, listOf(horror, elsewhere))
        assertEquals(listOf("569546031a619b8f07ce6e25"), forGuide.map { it.epgId })

        val plutoXml = """
            <tv><channel id="569546031a619b8f07ce6e25"><display-name>Pluto TV Horror</display-name></channel>
            <programme start="20261025194500 +0000" stop="20261025220000 +0000" channel="569546031a619b8f07ce6e25">
            <title>Pet Sematary</title></programme></tv>
        """.trimIndent()
        val guide = XmltvGuide.build("u", forGuide, 0L, Long.MAX_VALUE, fetchedAt = 1L) { it.parse(StringReader(plutoXml)) }
        val asGuideChannel = IptvProviderGuides.asGuideChannel(pluto, horror)!!
        assertEquals(listOf("Pet Sematary"), guide.entriesFor(asGuideChannel).map { it.title })
    }

    @Test
    fun `gzipped guides are detected by their magic bytes`() {
        val bytes = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(xml.toByteArray()) } }.toByteArray()
        val plain = ByteArrayInputStream(bytes).gunzipIfNeeded().readBytes().decodeToString()
        assertEquals(xml, plain)
        assertEquals(xml, ByteArrayInputStream(xml.toByteArray()).gunzipIfNeeded().readBytes().decodeToString())
    }

    @Test
    fun `overlapping programmes from merged sources keep one per slot`() {
        val m = 60_000L
        val entries = listOf(
            IptvEpgEntry("F1 GP Highlights", 10 * m, 70 * m),
            IptvEpgEntry("Formula 1", 15 * m, 60 * m), // a second source's copy of the same slot
            IptvEpgEntry("Press Conference", 70 * m, 100 * m),
            IptvEpgEntry("Drivers' Press Conference", 70 * m + 20_000, 100 * m), // seconds apart
            IptvEpgEntry("Next Show", 100 * m - 30_000, 130 * m), // starts within the minute of slack
        )
        assertEquals(listOf("F1 GP Highlights", "Press Conference", "Next Show"), entries.shuffled().withoutOverlaps().map { it.title })
    }

    @Test
    fun `display names with trailing country suffixes and superscripts still match`() {
        assertEquals("hbo", XmltvGuide.normalizeName("HBO.br"))
        assertEquals("hbo2", XmltvGuide.normalizeName("HBO HD 2 ³.br"))
        assertEquals("hbofamily", XmltvGuide.normalizeName("HBO Family HD ³.br"))
        assertEquals("telecineaction", XmltvGuide.normalizeName("Telecine Action.br"))
        assertEquals("megapix", XmltvGuide.normalizeName("Megapix.br@HD"))

        val from = XmltvParser.parseTime("20261018000000")!!
        val to = XmltvParser.parseTime("20261021000000")!!
        val openEpgXml = """
            <tv>
              <channel id="HBO.br"><display-name>HBO.br</display-name></channel>
              <channel id="HBOFamily.br"><display-name>HBO Family HD ³.br</display-name></channel>
              <channel id="TelecineAction.br"><display-name>Telecine Action.br</display-name></channel>
              <programme start="20261019180000 +0000" stop="20261019200000 +0000" channel="HBO.br"><title>Dune</title></programme>
              <programme start="20261019180000 +0000" stop="20261019194000 +0000" channel="HBOFamily.br"><title>Paddington</title></programme>
              <programme start="20261019180000 +0000" stop="20261019201000 +0000" channel="TelecineAction.br"><title>Heat</title></programme>
            </tv>
        """.trimIndent()
        val hbo = channel(1, "HBO")
        val hboFamily = channel(2, "HBO Family")
        val tcAction = channel(3, "Telecine Action")
        val guide = XmltvGuide.build("u", listOf(hbo, hboFamily, tcAction), from, to, fetchedAt = 1L) {
            it.parse(StringReader(openEpgXml))
        }
        assertEquals(listOf("Dune"), guide.entriesFor(hbo).map { it.title })
        assertEquals(listOf("Paddington"), guide.entriesFor(hboFamily).map { it.title })
        assertEquals(listOf("Heat"), guide.entriesFor(tcAction).map { it.title })
    }

    @Test
    fun `refresh policy`() {
        val h = 3600_000L
        // Never downloaded: always.
        assertTrue(IptvRefreshPolicy.isDue(12, 0L, 10 * h, checkedSinceOpen = true))
        // "Every launch": once per launch.
        assertTrue(IptvRefreshPolicy.isDue(0, 9 * h, 10 * h, checkedSinceOpen = false))
        assertFalse(IptvRefreshPolicy.isDue(0, 9 * h, 10 * h, checkedSinceOpen = true))
        // By hours: only once the interval has passed.
        assertFalse(IptvRefreshPolicy.isDue(6, 5 * h, 10 * h, checkedSinceOpen = false))
        assertTrue(IptvRefreshPolicy.isDue(6, 4 * h, 10 * h, checkedSinceOpen = true))
    }
}
