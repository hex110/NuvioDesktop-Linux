package com.nuvio.app.features.trailer

import com.nuvio.app.features.trailer.TrailerSessionGate.Step
import kotlin.test.Test
import kotlin.test.assertEquals

class TrailerSessionGateTest {
    @Test
    fun firstRefusalStartsANewSession() {
        assertEquals(Step.NewSession, TrailerSessionGate().next(resolvedAtMs = 50L, nowMs = 100L))
    }

    @Test
    fun sourcesFromTheOldSessionAreLookedUpAgainWithoutAnotherOne() {
        val gate = TrailerSessionGate(cooldownMs = 1_000L).apply { replacedAt(100L) }
        assertEquals(Step.ResolveAgain, gate.next(resolvedAtMs = 50L, nowMs = 200L))
        assertEquals(Step.ResolveAgain, gate.next(resolvedAtMs = null, nowMs = 200L))
    }

    @Test
    fun aNewSessionRefusedTooIsNotReplacedUntilTheCooldownEnds() {
        val gate = TrailerSessionGate(cooldownMs = 1_000L).apply { replacedAt(100L) }
        assertEquals(Step.GiveUp, gate.next(resolvedAtMs = 150L, nowMs = 200L))
        assertEquals(Step.NewSession, gate.next(resolvedAtMs = 150L, nowMs = 1_100L))
    }
}
