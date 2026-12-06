package com.nuvio.app.features.player

import com.nuvio.app.features.player.PlaybackSourcePolicy.Verdict
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** NUVIO-LINUX: local files on Linux are POSIX paths, which the Windows rules would refuse. */
class PlaybackSourcePolicyPosixTest {
    private val noRoots = emptyList<String>()
    private var savedPosix = false

    @BeforeTest
    fun pinPosixRules() {
        savedPosix = PlaybackSourcePolicy.posixLocalPaths
        PlaybackSourcePolicy.posixLocalPaths = true
    }

    @AfterTest
    fun restoreRules() {
        PlaybackSourcePolicy.posixLocalPaths = savedPosix
    }

    @Test
    fun `absolute paths and file URLs play in process and in external players`() {
        for (source in listOf(
            "/home/me/Videos/film.mkv",
            "file:///home/me/Videos/film.mkv",
            "file://localhost/home/me/Videos/film.mkv",
            "/tmp/nuvio-autosync/retimed.srt",
        )) {
            assertEquals(Verdict.Allowed, PlaybackSourcePolicy.checkInProcess(source, noRoots), source)
            assertEquals(Verdict.Allowed, PlaybackSourcePolicy.check(source, noRoots), source)
        }
        assertTrue(PlaybackSourcePolicy.isLocalDrivePath("/home/me/film.mkv"))
    }

    @Test
    fun `local artwork is not treated as a network share`() {
        assertFalse(PlaybackSourcePolicy.isUntrustedNetworkShare("file:///home/me/.config/nuviohtpc/cache/a.jpg", noRoots))
    }

    @Test
    fun `shares, relative paths, options and player protocols are still refused`() {
        for (source in listOf("//nas/share/a.mkv", "file://nas/share/a.mkv", "film.mkv", "edl://x", "smb://nas/a.mkv")) {
            assertIs<Verdict.Rejected>(PlaybackSourcePolicy.checkInProcess(source, noRoots), source)
        }
        assertIs<Verdict.Rejected>(PlaybackSourcePolicy.check("--script=/tmp/x.lua", noRoots))
        assertTrue(PlaybackSourcePolicy.isUntrustedNetworkShare("file://nas/share/a.jpg", noRoots))
        assertTrue(PlaybackSourcePolicy.isUntrustedNetworkShare("file:/\\\\nas\\share\\a.jpg", noRoots))
        assertFalse(PlaybackSourcePolicy.isLocalDrivePath("/\\\\nas\\share\\a.mkv"))
        assertFalse(PlaybackSourcePolicy.allowsSystemHandler("/home/me/run.sh", noRoots))
        assertTrue(PlaybackSourcePolicy.allowsSystemHandler("/home/me/film.mkv", noRoots))
    }
}
