package com.nuvio.app.features.usenet

import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Releases that failed for good are remembered across episodes and restarts, per upload and provider set. */
class UsenetKeptFailuresTest {
    private lateinit var dir: File
    private val defaultDirectory = UsenetFailedReleases.directory
    private val defaultProviders = UsenetFailedReleases.providerHosts
    private val defaultNow = UsenetFailedReleases.now
    private var providers = listOf("news.example.com")
    private var clock = 1_800_000_000_000L

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("usenet-kept-failures").toFile()
        UsenetFailedReleases.directory = { dir }
        UsenetFailedReleases.providerHosts = { providers }
        UsenetFailedReleases.now = { clock }
        UsenetFailedReleases.clear()
    }

    @AfterTest
    fun tearDown() {
        UsenetFailedReleases.clear()
        UsenetFailedReleases.directory = defaultDirectory
        UsenetFailedReleases.providerHosts = defaultProviders
        UsenetFailedReleases.now = defaultNow
        UsenetFailedReleases.forgetRun()
        dir.deleteRecursively()
    }

    private fun release(name: String, alternates: List<String> = emptyList()) = StreamItem(
        name = "📀 2160p",
        addonName = BuiltInUsenet.GROUP_NAME,
        addonId = BuiltInUsenet.GROUP_ID,
        streamType = "usenet",
        behaviorHints = StreamBehaviorHints(filename = "$name.mkv"),
        nzbUrl = "https://indexer.example/api?t=get&id=$name&apikey=SECRET",
        usenetAlternates = alternates,
    )

    @Test
    fun `missing articles are remembered after a restart, a password only this run`() {
        val pack = release("Show.S01.2160p")
        val locked = release("Locked.2160p")
        UsenetFailedReleases.record(pack, "missing-article")
        UsenetFailedReleases.record(locked, "unplayable")
        UsenetFailedReleases.forgetRun() // a restart
        assertTrue(UsenetFailedReleases.hasFailed(pack), "the pack is skipped for the next episode too")
        assertFalse(UsenetFailedReleases.hasFailed(locked))
        // The record holds hashes, never the link with its indexer key.
        val stored = File(dir, "usenet-failed-releases.json").readText()
        assertFalse("indexer.example" in stored || "SECRET" in stored)
    }

    @Test
    fun `other providers give a release another try`() {
        val pack = release("Show.S01.2160p")
        UsenetFailedReleases.record(pack, "blank-content")
        UsenetFailedReleases.forgetRun()
        providers = listOf("news.example.com", "backup.example.net")
        assertFalse(UsenetFailedReleases.hasFailed(pack))
        providers = listOf("NEWS.example.com")
        assertTrue(UsenetFailedReleases.hasFailed(pack))
    }

    @Test
    fun `kept failures expire`() {
        val pack = release("Show.S01.2160p")
        UsenetFailedReleases.record(pack, "invalid-article")
        UsenetFailedReleases.forgetRun()
        clock += 31L * 24 * 60 * 60 * 1000
        assertNull(UsenetFailedReleases.failure(pack))
    }

    @Test
    fun `a dead upload does not hide the other uploads of a release`() {
        val reUp = "https://indexer.example/api?t=get&id=reup&apikey=SECRET"
        val row = release("Film.2160p", alternates = listOf(reUp))
        UsenetFailedReleases.record(row, "missing-article")
        assertFalse(UsenetFailedReleases.hasFailed(row), "the re-up has not been tried")
        // A re-up listed as a row of its own is its own release.
        assertFalse(UsenetFailedReleases.hasFailed(row.copy(nzbUrl = reUp, usenetAlternates = emptyList())))
        UsenetFailedReleases.record(UsenetFailedReleases.uploads(row)[1], "missing-article")
        assertTrue(UsenetFailedReleases.hasFailed(row))
        // A release that fails as such (a password) fails in every upload.
        val locked = release("Locked.2160p", alternates = listOf(reUp))
        UsenetFailedReleases.record(locked, "unplayable")
        assertTrue(UsenetFailedReleases.hasFailed(locked))
    }

    @Test
    fun `a release that opens is forgotten on disk too`() {
        val pack = release("Show.S01.2160p")
        UsenetFailedReleases.record(pack, "missing-article")
        UsenetFailedReleases.forget(pack)
        UsenetFailedReleases.forgetRun()
        assertFalse(UsenetFailedReleases.hasFailed(pack))
        assertEquals(null, UsenetFailedReleases.failure(pack))
    }

    @Test
    fun `a remembered dead release shows an X in the source list`() {
        val dead = release("Dead.2160p")
        val alive = release("Alive.2160p")
        val before = UsenetFailedReleases.version.value
        UsenetFailedReleases.record(dead, "missing-article")
        assertTrue(UsenetFailedReleases.version.value > before, "the lists are told to mark it")
        assertEquals("❌ 2160p", UsenetStreamFormat.markDead(dead).name)
        assertEquals("📀 2160p", UsenetStreamFormat.markDead(alive).name)
        assertEquals("❌ 1080p", UsenetStreamFormat.deadName("🕸️ 1080p"))
        assertEquals("❌ Some addon row", UsenetStreamFormat.deadName("Some addon row"))
        assertEquals("❌ 2160p", UsenetStreamFormat.deadName("❌ 2160p"))
        UsenetFailedReleases.forget(dead)
        assertEquals("📀 2160p", UsenetStreamFormat.markDead(dead).name, "a release that opens loses its X")
    }

    @Test
    fun `an alternate that failed as the release fails the whole release`() {
        val alt1 = "https://indexer.example/api?t=get&id=alt1&apikey=SECRET"
        val alt2 = "https://indexer.example/api?t=get&id=alt2&apikey=SECRET"
        val pack = release("Show.S01.2160p", listOf(alt1, alt2))
        UsenetFailedReleases.record(pack, "missing-article")
        assertFalse(UsenetFailedReleases.hasFailed(pack), "other uploads may still have the articles")
        // The first re-upload is password-locked: every upload is the same release, so alt2 is never tried.
        UsenetFailedReleases.record(UsenetFailedReleases.uploads(pack)[1], "password")
        assertTrue(UsenetFailedReleases.hasFailed(pack))
    }

    @Test
    fun `this run's failures also get another try on other providers`() {
        val locked = release("Locked.2160p")
        UsenetFailedReleases.record(locked, "hole-limit")
        assertTrue(UsenetFailedReleases.hasFailed(locked))
        providers = listOf("news.example.com", "backup.example.net")
        assertFalse(UsenetFailedReleases.hasFailed(locked))
    }
}
