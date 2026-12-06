package com.nuvio.app.features.addons

import com.nuvio.app.core.auth.AuthState
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddonSyncEligibilityTest {
    @Test
    fun registeredAuthenticatedSessionsCanPushAddonsToServer() {
        assertTrue(
            shouldPushAddonsToServer(
                AuthState.Authenticated(
                    userId = "user-1",
                    email = "user@example.com",
                    isAnonymous = false,
                ),
            ),
        )
    }

    @Test
    fun guestAndSignedOutSessionsSkipAddonCloudSync() {
        assertFalse(
            shouldPushAddonsToServer(
                AuthState.Authenticated(
                    userId = "guest",
                    email = null,
                    isAnonymous = true,
                ),
            ),
        )
        assertFalse(shouldPushAddonsToServer(AuthState.Unauthenticated))
    }
}
