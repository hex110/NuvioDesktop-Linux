package com.nuvio.app.features.music.potoken

import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BotGuardLeftoverTest {
    private val temp: Path = Files.createTempDirectory("botguard-leftover-test")

    @AfterTest
    fun cleanUp() {
        Files.walk(temp).use { stream -> stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
    }

    private fun profile(name: String, port: String? = null): Path =
        temp.resolve(name).createDirectory().also { dir ->
            if (port != null) dir.resolve("DevToolsActivePort").writeText(port)
        }

    @Test
    fun closesTheLeftBrowserThroughItsOwnPortAndDeletesEveryLeftProfile() = runBlocking {
        val open = profile("nuvio-potoken123", port = "51234\n/devtools/browser/abc-def\n")
        val dead = profile("nuvio-potoken456")
        val unrelated = profile("something-else")
        val closed = mutableListOf<String>()

        val found = BotGuardBrowser.closeLeftovers(temp, Instant.now().plusSeconds(5)) { closed += it }

        assertEquals(2, found)
        assertEquals(listOf("ws://127.0.0.1:51234/devtools/browser/abc-def"), closed)
        assertFalse(open.exists())
        assertFalse(dead.exists())
        assertTrue(unrelated.exists())
    }

    @Test
    fun leavesAProfileMadeSinceThisSessionStarted() = runBlocking {
        val starting = profile("nuvio-potoken789", port = "51234\n/devtools/browser/abc\n")
        val closed = mutableListOf<String>()

        val found = BotGuardBrowser.closeLeftovers(temp, Instant.now().minusSeconds(60)) { closed += it }

        assertEquals(0, found)
        assertTrue(closed.isEmpty())
        assertTrue(starting.exists())
    }

    @Test
    fun aFailedCloseStillDeletesTheProfile() = runBlocking {
        val open = profile("nuvio-potokenX", port = "51234\n/devtools/browser/abc\n")

        BotGuardBrowser.closeLeftovers(temp, Instant.now().plusSeconds(5)) { throw PoTokenException("refused") }

        assertFalse(open.exists())
    }

    @Test
    fun readsNoEndpointFromAHalfWrittenPortFile() {
        assertNull(BotGuardBrowser.devToolsEndpoint(profile("a", port = "51234")))
        assertNull(BotGuardBrowser.devToolsEndpoint(profile("b", port = "notaport\n/devtools/browser/x\n")))
        assertNull(BotGuardBrowser.devToolsEndpoint(profile("c")))
    }
}
