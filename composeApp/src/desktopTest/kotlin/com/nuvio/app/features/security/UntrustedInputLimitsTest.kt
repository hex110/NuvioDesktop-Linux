package com.nuvio.app.features.security

import com.nuvio.app.features.iptv.XmltvParser
import com.nuvio.app.features.iptv.readTextAtMost
import com.nuvio.app.features.player.decompressIfGzipped
import com.nuvio.app.features.player.readAtMost
import com.nuvio.app.features.plugins.PluginRepositoryUrlPolicy
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Size caps on what a subtitle host, IPTV provider or add-on sends, and the plugin repository rule. */
class UntrustedInputLimitsTest {

    @Test
    fun `a gzip bomb inflates only to the limit`() {
        val bomb = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { gz ->
                val zeros = ByteArray(1024 * 1024)
                repeat(64) { gz.write(zeros) } // 64 MB of zeros, ~64 KB compressed
            }
        }.toByteArray()
        assertTrue(bomb.size < 1024 * 1024)
        assertEquals(1000, bomb.decompressIfGzipped(limit = 1000).size)
    }

    @Test
    fun `readAtMost stops at the limit and reads short streams whole`() {
        assertEquals(10, ByteArrayInputStream(ByteArray(100)).readAtMost(10).size)
        assertEquals(5, ByteArrayInputStream(ByteArray(5)).readAtMost(10).size)
    }

    @Test
    fun `an add-on answer past the limit is refused`() {
        assertEquals("abc", StringReader("abc").readTextAtMost(3))
        assertNull(StringReader("abcd").readTextAtMost(3))
    }

    @Test
    fun `an oversized guide tag is skipped and long text is capped`() {
        val hugeAttribute = "x".repeat(200_000)
        val hugeDesc = "d".repeat(200_000)
        val xml = """
            <tv>
              <channel id="junk" bogus="$hugeAttribute"><display-name>Junk</display-name></channel>
              <channel id="a"><display-name>A</display-name></channel>
              <programme start="20261019120000 +0000" stop="20261019130000 +0000" channel="a">
                <title>News</title>
                <desc>$hugeDesc</desc>
              </programme>
            </tv>
        """.trimIndent()
        val channels = mutableListOf<String>()
        val titles = mutableListOf<String>()
        var descLength = -1
        XmltvParser(
            onChannel = { id, _ -> channels += id },
            wantsProgramme = { _, _, _ -> true },
            onProgramme = { _, _, _, title -> titles += title },
            onDetail = { name, _, text -> if (name == "desc") descLength = text?.length ?: 0 },
        ).parse(StringReader(xml))

        assertEquals(listOf("a"), channels)
        assertEquals(listOf("News"), titles)
        assertEquals(64 * 1024, descLength)
    }

    @Test
    fun `plugin repositories need https outside the home network`() {
        assertTrue(PluginRepositoryUrlPolicy.isAllowed("https://plugins.example.com/manifest.json"))
        assertTrue(PluginRepositoryUrlPolicy.isAllowed("http://192.168.1.20:8080/manifest.json"))
        assertTrue(PluginRepositoryUrlPolicy.isAllowed("http://127.0.0.1:3000/manifest.json"))
        assertTrue(PluginRepositoryUrlPolicy.isAllowed("http://nas:8080/manifest.json"))
        assertTrue(PluginRepositoryUrlPolicy.isAllowed("http://nas.local/manifest.json"))
        assertTrue(PluginRepositoryUrlPolicy.isAllowed("http://100.101.102.103/manifest.json"))
        assertTrue(PluginRepositoryUrlPolicy.isAllowed("http://box.tailnet-1234.ts.net/manifest.json"))
        assertTrue(PluginRepositoryUrlPolicy.isAllowed("http://[fd00::5]:8080/manifest.json"))

        assertFalse(PluginRepositoryUrlPolicy.isAllowed("http://plugins.example.com/manifest.json"))
        assertFalse(PluginRepositoryUrlPolicy.isAllowed("http://93.184.216.34/manifest.json"))
        assertFalse(PluginRepositoryUrlPolicy.isAllowed("http://192.168.1.20@evil.example.com/manifest.json"))
        assertFalse(PluginRepositoryUrlPolicy.isAllowed("http://evil.example.com\\@192.168.1.20/manifest.json"))
        assertFalse(PluginRepositoryUrlPolicy.isAllowed("http://1572395042/manifest.json"))
        assertFalse(PluginRepositoryUrlPolicy.isAllowed("http://0x5db8d822/manifest.json"))
        assertFalse(PluginRepositoryUrlPolicy.isAllowed("ftp://192.168.1.20/manifest.json"))
        assertFalse(PluginRepositoryUrlPolicy.isAllowed("file:///C:/plugins/manifest.json"))
    }
}
