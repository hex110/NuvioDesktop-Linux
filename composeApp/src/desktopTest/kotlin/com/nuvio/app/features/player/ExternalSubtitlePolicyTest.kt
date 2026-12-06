package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExternalSubtitlePolicyTest {
    private val noRoots = emptyList<String>()

    private fun allowed(url: String, sourceUrl: String? = null) =
        assertTrue(isAllowedExternalSubtitle(SubtitleInput(url, "Sub", "en", sourceUrl), noRoots), url)

    private fun refused(url: String, sourceUrl: String? = null) =
        assertFalse(isAllowedExternalSubtitle(SubtitleInput(url, "Sub", "en", sourceUrl), noRoots), url)

    @Test
    fun `web subtitles and local copies reach the player`() {
        allowed("https://subs.example.com/a.srt")
        allowed("C:\\Users\\me\\AppData\\Local\\NuvioHTPC\\external-subtitles\\01 en.srt", "https://subs.example.com/a.srt")
        allowed("D:/Media/film.en.srt")
    }

    @Test
    fun `shares and refused sources never reach the player`() {
        refused("\\\\attacker\\share\\x.srt")
        refused("file://attacker/share/x.srt")
        refused("file:///%5C%5Cattacker%5Cshare%5Cx.srt#%")
        refused("file://\\attacker\\share\\x.srt")
        refused("--script=evil.lua")
        refused("ytdl://abc")
        // A web subtitle that names an executable: the cache refuses to download it, and the
        // fallback to the original addresses must not send it on.
        refused("https://evil.example.com/sub.exe")
        // A cached copy is only as good as where it came from.
        refused("C:\\cache\\01 en.srt", "\\\\attacker\\share\\x.srt")
        // Some players are given the source address itself (`--subs-path=`).
        refused("C:\\cache\\01 en.srt", "https://evil.example.com/sub.exe")
    }
}
