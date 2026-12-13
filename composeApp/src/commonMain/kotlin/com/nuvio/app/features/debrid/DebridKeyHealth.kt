package com.nuvio.app.features.debrid

import co.touchlab.kermit.Logger
import com.nuvio.app.core.i18n.localizedString
import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.debrid_key_rejected_toast

/** A provider's answer to "is this key still yours?". */
enum class DebridKeyVerdict {
    Accepted,
    Rejected,

    /** Offline, rate limited, a server error: says nothing about the key. */
    Unknown,
}

enum class DebridKeyState {
    /** Not asked yet this session, or every answer so far was [DebridKeyVerdict.Unknown]. */
    Unchecked,
    Valid,
    Rejected,
}

/**
 * Whether each saved debrid key still works.
 *
 * A key that worked when it was connected can stop working later: resetting the API key on the
 * provider's site (the usual fix for a leaked or shared key) or a device-code token being revoked
 * both kill it, and nothing here used to notice. Settings went on saying "Connected", and every
 * debrid feature failed quietly into its fallback: a season download fell back to the slow
 * per-episode search, pack badges disappeared (2026-12-07). So a key is asked about
 *
 * - at launch, once Home is up ([checkConfiguredKeys]);
 * - whenever the Debrid settings page is shown or a key changes there;
 * - whenever a provider request comes back 401/403 ([onAuthFailure]), which is how a key that dies
 *   mid-session is caught.
 *
 * Held in memory only, keyed by the key itself, so a new key starts unchecked. A rejection is
 * announced once per key per session; nothing is switched off, because the fix is a new key and
 * turning settings off on the way is exactly what lost the user's choices before.
 */
object DebridKeyHealth {
    private val log = Logger.withTag("DebridKeyHealth")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val recheckInterval = 1.minutes

    private data class Entry(val apiKey: String, val state: DebridKeyState)

    private val _states = MutableStateFlow<Map<String, Entry>>(emptyMap())

    /** Bumps on every change, for composables that want to recompose on [stateFor]. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    private val lock = Mutex()
    private val lastAskedAt = mutableMapOf<String, Pair<String, TimeMark>>()
    private val announced = mutableSetOf<String>()

    /** The state of [apiKey] for [providerId]; a key other than the one last checked is unchecked. */
    fun stateFor(providerId: String, apiKey: String): DebridKeyState {
        val key = apiKey.trim()
        if (key.isBlank()) return DebridKeyState.Unchecked
        return _states.value[providerId]?.takeIf { it.apiKey == key }?.state ?: DebridKeyState.Unchecked
    }

    /** Asks about every saved key of a provider that can be asked, at most once a minute each. */
    fun checkConfiguredKeys(announce: Boolean = true) {
        val settings = DebridSettingsRepository.snapshot()
        DebridProviders.configuredServices(settings)
            .filter { it.provider.id in CHECKABLE }
            .forEach { credential ->
                scope.launch { check(credential.provider.id, credential.apiKey, announce = announce) }
            }
    }

    /**
     * A provider request was refused. Only a refusal of the key that is saved now counts (a request
     * still in flight with an old key says nothing), and it is confirmed with the account endpoint
     * before anything is shown, since a 403 can also mean a feature the plan does not include.
     */
    fun onAuthFailure(providerId: String, apiKey: String) {
        val key = apiKey.trim()
        if (providerId !in CHECKABLE || key.isBlank()) return
        if (DebridSettingsRepository.snapshot().apiKeyFor(providerId).trim() != key) return
        scope.launch { check(providerId, key, announce = true) }
    }

    /**
     * The active resolver's key, checked now (or the answer from the last minute). Returns the
     * provider when its key is refused, so a caller about to fall back to a slower route can stop
     * and say why instead.
     */
    suspend fun rejectedActiveResolver(): DebridProvider? {
        val credential = DebridSettingsRepository.snapshot().activeResolverCredential ?: return null
        if (credential.provider.id !in CHECKABLE) return null
        val state = check(credential.provider.id, credential.apiKey, announce = false)
        return credential.provider.takeIf { state == DebridKeyState.Rejected }
    }

    private suspend fun check(providerId: String, apiKey: String, announce: Boolean): DebridKeyState {
        val key = apiKey.trim()
        if (key.isBlank()) return DebridKeyState.Unchecked
        val shouldAsk = lock.withLock {
            val last = lastAskedAt[providerId]
            val recent = last != null && last.first == key && last.second.elapsedNow() < recheckInterval
            if (!recent) lastAskedAt[providerId] = key to TimeSource.Monotonic.markNow()
            !recent
        }
        if (!shouldAsk) return stateFor(providerId, key)

        val verdict = try {
            when (providerId) {
                DebridProviders.TORBOX_ID -> TorboxApiClient.checkApiKey(key)
                DebridProviders.PREMIUMIZE_ID -> PremiumizeApiClient.checkApiKey(key)
                else -> DebridKeyVerdict.Unknown
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.w { "could not check the $providerId key: ${error.message}" }
            DebridKeyVerdict.Unknown
        }
        val next = when (verdict) {
            DebridKeyVerdict.Accepted -> DebridKeyState.Valid
            DebridKeyVerdict.Rejected -> DebridKeyState.Rejected
            DebridKeyVerdict.Unknown -> return stateFor(providerId, key)
        }
        record(providerId, key, next)
        if (next == DebridKeyState.Rejected) {
            log.i { "$providerId refused the saved key" }
            if (announce) announceOnce(providerId, key)
        }
        return next
    }

    private fun record(providerId: String, apiKey: String, state: DebridKeyState) {
        var changed = false
        _states.update { current ->
            val previous = current[providerId]
            if (previous?.apiKey == apiKey && previous.state == state) {
                current
            } else {
                changed = true
                current + (providerId to Entry(apiKey, state))
            }
        }
        if (changed) _version.update { it + 1 }
    }

    private suspend fun announceOnce(providerId: String, apiKey: String) {
        val first = lock.withLock { announced.add("$providerId:$apiKey") }
        if (!first) return
        val name = DebridProviders.displayName(providerId)
        NuvioToastController.show(
            localizedString(Res.string.debrid_key_rejected_toast, name),
            durationMillis = 8_000L,
            title = name,
        )
    }

    /** Providers with an account endpoint to ask; Real-Debrid is hidden and never resolves here. */
    private val CHECKABLE = setOf(DebridProviders.TORBOX_ID, DebridProviders.PREMIUMIZE_ID)
}
