package com.nuvio.app.features.youtube

import com.nuvio.app.features.trailer.TrailerUnavailableReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class YouTubeUnplayableTest {
    private fun refusal(reason: TrailerUnavailableReason, text: String?) = YouTubeUnplayable.Refusal(reason, text, atMs = 0L)

    @Test
    fun anAgeGateIsDefinitiveAndSaysSo() {
        val gate = refusal(TrailerUnavailableReason.AGE_RESTRICTED, "This video may be inappropriate for some users.")
        assertTrue(gate.ageGated)
        assertTrue(gate.definitive)
        assertEquals(
            "\"Cat\" is age-restricted, and this build of Nuvio can't play age-restricted videos. It opens on youtube.com.",
            YouTubeUnplayable.openErrorMessage("Cat", gate, paused = false),
        )
    }

    @Test
    fun aBotCheckIsNotAnAgeGateAndIsAskedAgain() {
        val botCheck = refusal(TrailerUnavailableReason.AGE_RESTRICTED, "Sign in to confirm you're not a bot")
        assertFalse(botCheck.ageGated)
        assertFalse(botCheck.definitive)
        // Signed in, but the account gave no verdict (retry skipped, or the TV clients' "page needs to be reloaded").
        val message = YouTubeUnplayable.openErrorMessage("Cat", botCheck, paused = false, signedIn = true)
        assertTrue("not a bot" in message && "connection, not an account" in message, message)
        assertFalse("expired" in message, message)
    }

    @Test
    fun aBotCheckSignedOutSuggestsSigningIn() {
        val botCheck = refusal(TrailerUnavailableReason.AGE_RESTRICTED, "Sign in to confirm you’re not a bot")
        assertEquals(
            "\"Cat\" couldn't be opened: YouTube asked to confirm you're not a bot. " +
                "Signing in under Settings > YouTube account usually gets past this.",
            YouTubeUnplayable.openErrorMessage("Cat", botCheck, paused = false, signedIn = false),
        )
    }

    @Test
    fun aBotCheckThatSurvivedTheAccountBlamesTheSession() {
        val botCheck = YouTubeUnplayable.Refusal(
            TrailerUnavailableReason.AGE_RESTRICTED,
            "Sign in to confirm you're not a bot",
            atMs = 0L,
            accountTried = true,
        )
        val message = YouTubeUnplayable.openErrorMessage("Cat", botCheck, paused = false, signedIn = true)
        assertTrue("even with your account" in message, message)
        assertTrue("sign out and back in under Settings > YouTube account" in message, message)
        assertTrue("clock" in message && "VPN" in message, message)
    }

    @Test
    fun anotherSignInWallKeepsYouTubesWording() {
        val private = YouTubeUnplayable.Refusal(
            TrailerUnavailableReason.AGE_RESTRICTED,
            "Sign in if you've been granted access to this video",
            atMs = 0L,
            accountTried = true,
        )
        assertEquals(
            "\"Cat\" couldn't be opened. YouTube says: Sign in if you've been granted access to this video",
            YouTubeUnplayable.openErrorMessage("Cat", private, paused = false, signedIn = true),
        )
    }

    @Test
    fun throttlingIsOnlyBlamedWhileRequestsArePaused() {
        assertEquals("\"Cat\" couldn't be opened. Try again shortly.", YouTubeUnplayable.openErrorMessage("Cat", null, paused = false))
        assertEquals(
            "\"Cat\" couldn't be opened: YouTube is limiting requests. Try again shortly.",
            YouTubeUnplayable.openErrorMessage("Cat", null, paused = true),
        )
    }

    @Test
    fun noteAndClear() {
        YouTubeUnplayable.note("abc", TrailerUnavailableReason.REMOVED_OR_PRIVATE, "This video has been removed")
        assertTrue(YouTubeUnplayable.refusal("abc")?.definitive == true)
        YouTubeUnplayable.clear("abc")
        assertEquals(null, YouTubeUnplayable.refusal("abc"))
    }
}
