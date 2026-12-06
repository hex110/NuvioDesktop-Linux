package com.nuvio.app.features.trailer

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import com.nuvio.app.features.music.MusicRateLimit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * fork:ytmusic-login
 *
 * A video YouTube refuses to serve anonymously (LOGIN_REQUIRED) is retried once as the signed-in
 * account. Every other request stays anonymous, so the account's cookies are only sent when a video
 * needs them.
 */
class InAppYouTubeExtractorAccountTest {
    // MusicRateLimit is process-wide: a refusal recorded by any test would pause the extractor for the ones after it.
    @BeforeTest
    @AfterTest
    fun liftTheRateLimitPause() {
        MusicRateLimit.resetForTests()
    }

    private class GatedYouTube {
        val playerHeaders = mutableListOf<Map<String, String>>()

        suspend fun request(
            url: String,
            method: String,
            headers: Map<String, String>,
            body: String?,
            timeoutMillis: Long,
        ): TrailerRequestResponse = when {
            url.startsWith("https://www.youtube.com/watch") -> response(url, WATCH_PAGE)
            url.startsWith("https://www.youtube.com/youtubei/v1/player") -> {
                playerHeaders += headers
                // Only a request carrying the account's cookie is allowed to play this video.
                response(url, if (headers["cookie"] != null) PLAYABLE else LOGIN_REQUIRED)
            }
            else -> TrailerRequestResponse(ok = false, status = 404, statusText = "HTTP 404", url = url, body = "")
        }

        private fun response(url: String, body: String) = TrailerRequestResponse(
            ok = true,
            status = 200,
            statusText = "HTTP 200",
            url = url,
            body = body,
        )
    }

    @Test
    fun loginGatedVideoStaysUnavailableWithoutAnAccount(): Unit = runBlocking {
        val youtube = GatedYouTube()
        val extractor = InAppYouTubeExtractor(performRequest = youtube::request, nowMs = { 1_000_000L })

        val result = extractor.extractPlaybackSource(TRAILER_URL)

        val unavailable = assertIs<TrailerResolution.Unavailable>(result)
        assertEquals(TrailerUnavailableReason.AGE_RESTRICTED, unavailable.reason)
        assertEquals(false, unavailable.accountTried)
        assertTrue(youtube.playerHeaders.none { "cookie" in it }, "no account, so no cookie: ${youtube.playerHeaders}")
    }

    @Test
    fun aRefusalThatSurvivesTheAccountSaysTheAccountWasTried(): Unit = runBlocking {
        // A session Google no longer accepts: the account's requests are refused like anonymous ones.
        val refusing = object {
            suspend fun request(
                url: String,
                method: String,
                headers: Map<String, String>,
                body: String?,
                timeoutMillis: Long,
            ): TrailerRequestResponse {
                val text = when {
                    url.startsWith("https://www.youtube.com/watch") -> WATCH_PAGE
                    url.startsWith("https://www.youtube.com/youtubei/v1/player") ->
                        """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}"""
                    else -> return TrailerRequestResponse(ok = false, status = 404, statusText = "HTTP 404", url = url, body = "")
                }
                return TrailerRequestResponse(ok = true, status = 200, statusText = "HTTP 200", url = url, body = text)
            }
        }
        val extractor = InAppYouTubeExtractor(performRequest = refusing::request, nowMs = { 1_000_000L }).apply {
            accountHeaders = { mapOf("cookie" to "SAPISID=abc") }
        }

        val unavailable = assertIs<TrailerResolution.Unavailable>(extractor.extractPlaybackSource(TRAILER_URL))

        assertTrue(unavailable.accountTried)
    }

    @Test
    fun aPageReloadAnswerAsTheAccountDoesNotBlameTheSession(): Unit = runBlocking {
        // A reporter's log: the session loaded every feed, yet the TV clients answered the bot-checked video with
        // "The page needs to be reloaded". That is no verdict on the sign-in.
        val extractor = InAppYouTubeExtractor(
            performRequest = { url, _, headers, _, _ ->
                val text = when {
                    url.startsWith("https://www.youtube.com/watch") -> WATCH_PAGE
                    "youtubei/v1/player" in url && "cookie" in headers ->
                        """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"The page needs to be reloaded."}}"""
                    "youtubei/v1/player" in url ->
                        """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}"""
                    else -> ""
                }
                TrailerRequestResponse(ok = true, status = 200, statusText = "HTTP 200", url = url, body = text)
            },
            nowMs = { 1_000_000L },
        ).apply { accountHeaders = { mapOf("cookie" to "SAPISID=abc") } }

        val unavailable = assertIs<TrailerResolution.Unavailable>(extractor.extractPlaybackSource(TRAILER_URL))

        assertEquals(TrailerUnavailableReason.AGE_RESTRICTED, unavailable.reason)
        assertEquals(false, unavailable.accountTried)
    }

    @Test
    fun theAccountRetryCarriesTheSignedInPagesVisitorId(): Unit = runBlocking {
        val sent = mutableListOf<Map<String, String>>()
        var pageReads = 0
        val extractor = InAppYouTubeExtractor(
            performRequest = { url, _, headers, _, _ ->
                val text = when {
                    url == "https://www.youtube.com/" -> {
                        pageReads++
                        assertEquals("SAPISID=abc", headers["cookie"])
                        """"LOGGED_IN":true,"VISITOR_DATA":"ACCOUNTVD""""
                    }
                    url.startsWith("https://www.youtube.com/watch") -> WATCH_PAGE
                    "youtubei/v1/player" in url -> {
                        sent += headers
                        if ("cookie" in headers) PLAYABLE else LOGIN_REQUIRED
                    }
                    else -> ""
                }
                TrailerRequestResponse(ok = true, status = 200, statusText = "HTTP 200", url = url, body = text)
            },
            nowMs = { 1_000_000L },
        ).apply { accountHeaders = { mapOf("cookie" to "SAPISID=abc") } }

        assertIs<TrailerResolution.Available>(extractor.extractPlaybackSource(TRAILER_URL))
        assertIs<TrailerResolution.Available>(extractor.extractPlaybackSource("https://www.youtube.com/watch?v=AAAAAAAAAAA"))

        val (signed, anonymous) = sent.partition { "cookie" in it }
        assertTrue(signed.isNotEmpty())
        signed.forEach { assertEquals("ACCOUNTVD", it["x-goog-visitor-id"]) }
        anonymous.forEach { assertTrue(it["x-goog-visitor-id"] != "ACCOUNTVD", "account id sent without the account") }
        assertEquals(1, pageReads, "the signed-in page is read once per session, not per video")
    }

    @Test
    fun loginGatedVideoIsRetriedAsTheSignedInAccount(): Unit = runBlocking {
        val youtube = GatedYouTube()
        val extractor = InAppYouTubeExtractor(performRequest = youtube::request, nowMs = { 1_000_000L }).apply {
            accountHeaders = { origin ->
                assertEquals("https://www.youtube.com", origin)
                mapOf("cookie" to "SAPISID=abc", "authorization" to "SAPISIDHASH 1_deadbeef")
            }
        }

        val result = extractor.extractPlaybackSource(TRAILER_URL)

        val available = assertIs<TrailerResolution.Available>(result)
        assertEquals("https://media/video", available.source.videoUrl)

        // The anonymous pass goes first and never carries the account; only the retry does.
        val withCookie = youtube.playerHeaders.indexOfFirst { "cookie" in it }
        assertTrue(withCookie > 0, "anonymous requests must come first: ${youtube.playerHeaders}")
        assertTrue(youtube.playerHeaders.take(withCookie).none { "cookie" in it })
        assertEquals("SAPISIDHASH 1_deadbeef", youtube.playerHeaders[withCookie]["authorization"])
    }

    @Test
    fun playableVideoNeverSendsTheAccount(): Unit = runBlocking {
        val sent = mutableListOf<Map<String, String>>()
        val extractor = InAppYouTubeExtractor(
            performRequest = { url, _, headers, _, _ ->
                if ("youtubei/v1/player" in url) sent += headers
                TrailerRequestResponse(
                    ok = true,
                    status = 200,
                    statusText = "HTTP 200",
                    url = url,
                    body = if ("youtubei/v1/player" in url) PLAYABLE else WATCH_PAGE,
                )
            },
            nowMs = { 1_000_000L },
        ).apply { accountHeaders = { mapOf("cookie" to "SAPISID=abc") } }

        assertIs<TrailerResolution.Available>(extractor.extractPlaybackSource(TRAILER_URL))
        assertTrue(sent.isNotEmpty())
        sent.forEach { assertNull(it["cookie"], "account sent for a video that did not need it") }
    }

    @Test
    fun otherAgeGateWordingsAreAlsoRetriedAsTheAccount(): Unit = runBlocking {
        val gates = listOf(
            """{"playabilityStatus":{"status":"AGE_CHECK_REQUIRED"}}""",
            """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"This video may be inappropriate for some users."}}""",
        )
        for (gate in gates) {
            var accountRequests = 0
            val extractor = InAppYouTubeExtractor(
                performRequest = { url, _, headers, _, _ ->
                    val isPlayer = "youtubei/v1/player" in url
                    if (isPlayer && "cookie" in headers) accountRequests++
                    TrailerRequestResponse(
                        ok = true,
                        status = 200,
                        statusText = "HTTP 200",
                        url = url,
                        body = when {
                            !isPlayer -> WATCH_PAGE
                            "cookie" in headers -> PLAYABLE
                            else -> gate
                        },
                    )
                },
                nowMs = { 1_000_000L },
            ).apply { accountHeaders = { mapOf("cookie" to "SAPISID=abc") } }

            assertIs<TrailerResolution.Available>(extractor.extractPlaybackSource(TRAILER_URL), gate)
            assertTrue(accountRequests > 0, "no account retry for: $gate")
        }
    }

    private companion object {
        const val TRAILER_URL = "https://www.youtube.com/watch?v=GXEocd6WZog"

        const val WATCH_PAGE = """"INNERTUBE_API_KEY":"PAGEKEY","VISITOR_DATA":"VD2""""

        const val LOGIN_REQUIRED =
            """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm your age"}}"""

        val PLAYABLE = """
            {"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[
              {"url":"https://media/video","mimeType":"video/mp4; codecs=\"avc1\"","height":1080,"fps":24,"bitrate":4000000},
              {"url":"https://media/audio","mimeType":"audio/mp4; codecs=\"mp4a\"","bitrate":128000,"audioSampleRate":48000}
            ]}}
        """.trimIndent()
    }
}
