package com.nuvio.app.features.debrid

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Taking a key away to replace it must not cost the user their other debrid choices: link
 * resolving was saved as off the moment the last key went, and stayed off after the new one
 * (2026-12-07, a Torbox key reset on the provider's site).
 */
class DebridSettingsKeyResetTest {
    @BeforeTest
    fun start() = reset()

    @AfterTest
    fun finish() = reset()

    private fun reset() {
        DebridSettingsRepository.setProviderApiKey(DebridProviders.TORBOX_ID, "")
        DebridSettingsRepository.setProviderApiKey(DebridProviders.PREMIUMIZE_ID, "")
        DebridSettingsRepository.setEnabled(false)
    }

    @Test
    fun linkResolvingComesBackWithANewKey() {
        DebridSettingsRepository.setProviderApiKey(DebridProviders.TORBOX_ID, "old-key")
        DebridSettingsRepository.setLinkResolvingEnabled(true)
        assertTrue(DebridSettingsRepository.snapshot().canResolvePlayableLinks)

        DebridSettingsRepository.setProviderApiKey(DebridProviders.TORBOX_ID, "")
        assertFalse(DebridSettingsRepository.snapshot().canResolvePlayableLinks)

        DebridSettingsRepository.setProviderApiKey(DebridProviders.TORBOX_ID, "new-key")
        assertTrue(DebridSettingsRepository.snapshot().canResolvePlayableLinks)
    }

    @Test
    fun linkResolvingChoiceSurvivesARestartWithoutAKey() {
        DebridSettingsRepository.setProviderApiKey(DebridProviders.TORBOX_ID, "old-key")
        DebridSettingsRepository.setLinkResolvingEnabled(true)
        DebridSettingsRepository.setProviderApiKey(DebridProviders.TORBOX_ID, "")

        DebridSettingsRepository.onProfileChanged()
        assertFalse(DebridSettingsRepository.snapshot().linkResolvingEnabled)

        DebridSettingsRepository.setProviderApiKey(DebridProviders.TORBOX_ID, "new-key")
        assertTrue(DebridSettingsRepository.snapshot().linkResolvingEnabled)
    }

    @Test
    fun turningLinkResolvingOffStillSticks() {
        DebridSettingsRepository.setProviderApiKey(DebridProviders.TORBOX_ID, "old-key")
        DebridSettingsRepository.setLinkResolvingEnabled(true)
        DebridSettingsRepository.setLinkResolvingEnabled(false)
        DebridSettingsRepository.setProviderApiKey(DebridProviders.TORBOX_ID, "")
        DebridSettingsRepository.setProviderApiKey(DebridProviders.TORBOX_ID, "new-key")
        assertFalse(DebridSettingsRepository.snapshot().linkResolvingEnabled)
    }

    @Test
    fun chosenResolverComesBackWithItsKey() {
        DebridSettingsRepository.setProviderApiKey(DebridProviders.TORBOX_ID, "tb-key")
        DebridSettingsRepository.setProviderApiKey(DebridProviders.PREMIUMIZE_ID, "pm-key")
        DebridSettingsRepository.setPreferredResolverProviderId(DebridProviders.PREMIUMIZE_ID)

        DebridSettingsRepository.setProviderApiKey(DebridProviders.PREMIUMIZE_ID, "")
        assertEquals(DebridProviders.TORBOX_ID, DebridSettingsRepository.snapshot().activeResolverProviderId)

        DebridSettingsRepository.setProviderApiKey(DebridProviders.PREMIUMIZE_ID, "pm-new")
        assertEquals(DebridProviders.PREMIUMIZE_ID, DebridSettingsRepository.snapshot().activeResolverProviderId)
    }

    @Test
    fun aKeyNobodyHasCheckedIsUnchecked() {
        assertEquals(DebridKeyState.Unchecked, DebridKeyHealth.stateFor(DebridProviders.TORBOX_ID, "never-asked"))
        assertEquals(DebridKeyState.Unchecked, DebridKeyHealth.stateFor(DebridProviders.TORBOX_ID, ""))
    }
}
