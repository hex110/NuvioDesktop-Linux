package com.nuvio.app.features.usenet

import com.nuvio.app.features.player.nextFailoverStream
import com.nuvio.app.features.player.playerSourceIdentityKey
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking

/** The next few Usenet releases a failover would try are checked at once. */
class UsenetFailoverChecksTest {
    @AfterTest
    fun reset() = UsenetFailedReleases.clear()

    private fun release(name: String) = StreamItem(
        name = "📀 2160p",
        addonName = BuiltInUsenet.GROUP_NAME,
        addonId = BuiltInUsenet.GROUP_ID,
        streamType = "usenet",
        behaviorHints = StreamBehaviorHints(filename = "$name.mkv", videoSize = 4_000_000_000L),
        nzbUrl = "https://indexer.example/api?t=get&id=$name",
    )

    private val direct = StreamItem(name = "direct", url = "https://cdn.example/film.mkv", addonName = "Addon", addonId = "addon")

    private fun pick(streams: List<StreamItem>) = { tried: Set<String> ->
        nextFailoverStream(streams = streams, activeIdentityKey = null, triedIdentityKeys = tried)
    }

    @Test
    fun `the releases ahead of the first other source are listed in failover order`() {
        val (a, b, c, d, e) = listOf("a", "b", "c", "d", "e").map(::release)
        val tried = setOfNotNull(a.playerSourceIdentityKey())
        assertEquals(listOf(b, c), upcomingUsenetReleases(tried, next = pick(listOf(a, b, c, direct, d))))
        assertEquals(listOf(b, c, d, e).take(USENET_FAILOVER_CHECKS), upcomingUsenetReleases(tried, next = pick(listOf(a, b, c, d, e))))
        assertEquals(emptyList(), upcomingUsenetReleases(tried, next = pick(listOf(a, direct, b))))
    }

    @Test
    fun `checks run together and stop once the best release that may open is known`() = runBlocking {
        val (b, c, d) = listOf("b", "c", "d").map(::release)
        val started = Collections.synchronizedList(mutableListOf<String>())
        val allStarted = CompletableDeferred<Unit>()
        var dCancelled = false
        val allFailed = checkUsenetReleases(listOf(b, c, d)) { stream ->
            started += stream.nzbUrl!!
            if (started.size == 3) allStarted.complete(Unit)
            allStarted.await()
            when (stream) {
                b -> { UsenetFailedReleases.record(stream, "missing-article"); UsenetCheck.FAILS }
                c -> UsenetCheck.OPENS
                else -> try { awaitCancellation() } finally { dCancelled = true }
            }
        }
        assertEquals(3, started.size)
        assertTrue(!allFailed)
        assertTrue(dCancelled, "the check below the release that opens is cancelled")
        assertEquals(c, pick(listOf(b, c, d))(emptySet()))
    }

    @Test
    fun `when a whole batch fails the next batch is checked before anything opens`() = runBlocking {
        val releases = ('a'..'j').map { release(it.toString()) }
        val checked = Collections.synchronizedList(mutableListOf<StreamItem>())
        checkUpcomingUsenetReleases(emptySet(), pick(releases + direct)) { stream ->
            checked += stream
            if (stream == releases[6]) UsenetCheck.OPENS
            else { UsenetFailedReleases.record(stream, "missing-article"); UsenetCheck.FAILS }
        }
        // Two batches: a-d all failed, then e-h, where g opens; h's answer is not waited for.
        assertEquals(releases.subList(0, 8).toSet(), checked.toSet())
        assertEquals(releases[6], pick(releases + direct)(emptySet()))
    }

    @Test
    fun `a single release is not checked`() = runBlocking {
        var asked = false
        checkUsenetReleases(listOf(release("b"))) { asked = true; UsenetCheck.OPENS }
        assertTrue(!asked)
    }
}
