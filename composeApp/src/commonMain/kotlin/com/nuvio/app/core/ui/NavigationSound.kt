/*
 * Navigation sound effects: official bundled sounds (ported from NuvioDeck,
 * https://github.com/kllakm/NuvioDeck, GPLv3) plus optional custom local audio files.
 */
package com.nuvio.app.core.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.ln

enum class NavigationSoundMode(val storageValue: String) {
    Off("off"),
    Official("official"),
    Custom("custom"),
    ;

    companion object {
        fun fromStorage(value: String?): NavigationSoundMode =
            entries.firstOrNull { it.storageValue.equals(value?.trim(), ignoreCase = true) } ?: Off
    }
}

enum class NavigationSoundEvent(val storageKey: String) {
    Navigate("navigate"),
    Select("select"),
    Back("back"),
}

data class NavigationSoundUiState(
    val mode: NavigationSoundMode = NavigationSoundMode.Off,
    val volumePercent: Int = NAVIGATION_SOUND_DEFAULT_VOLUME_PERCENT,
    val keyboardAndGamepadOnly: Boolean = true,
    val customNavigatePath: String = "",
    val customSelectPath: String = "",
    val customBackPath: String = "",
    val lastErrorMessage: String? = null,
) {
    fun customPathFor(event: NavigationSoundEvent): String = when (event) {
        NavigationSoundEvent.Navigate -> customNavigatePath
        NavigationSoundEvent.Select -> customSelectPath
        NavigationSoundEvent.Back -> customBackPath
    }

    fun withCustomPath(event: NavigationSoundEvent, path: String): NavigationSoundUiState = when (event) {
        NavigationSoundEvent.Navigate -> copy(customNavigatePath = path)
        NavigationSoundEvent.Select -> copy(customSelectPath = path)
        NavigationSoundEvent.Back -> copy(customBackPath = path)
    }
}

sealed interface NavigationSoundPickResult {
    data object Cancelled : NavigationSoundPickResult
    data class Selected(val path: String) : NavigationSoundPickResult
    data class Invalid(val message: String) : NavigationSoundPickResult
}

const val NAVIGATION_SOUND_MIN_VOLUME_PERCENT = 10
const val NAVIGATION_SOUND_MAX_VOLUME_PERCENT = 100
const val NAVIGATION_SOUND_DEFAULT_VOLUME_PERCENT = 70

/**
 * Maps a 10..100% UI volume to a gentle decibel gain (-26 dB .. -6 dB) so UI feedback clicks sit
 * comfortably beneath media audio without clipping.
 */
internal fun navigationSoundVolumeToGainDb(volumePercent: Int): Float {
    val clamped = volumePercent.coerceIn(NAVIGATION_SOUND_MIN_VOLUME_PERCENT, NAVIGATION_SOUND_MAX_VOLUME_PERCENT)
    val linear = clamped / 100.0
    val db = -6.0 + (20.0 * ln(linear) / ln(10.0))
    return db.toFloat().coerceIn(-36f, -6f)
}

/** Extracts a friendly display filename from a stored local path, or null when blank. */
internal fun navigationSoundDisplayFileName(path: String): String? {
    val trimmed = path.trim()
    if (trimmed.isEmpty()) return null
    return trimmed.substringAfterLast('/').substringAfterLast('\\').ifBlank { trimmed }
}

internal expect object NavigationSoundPlatform {
    val supported: Boolean
    fun loadState(): NavigationSoundUiState
    fun saveState(state: NavigationSoundUiState)
    fun syncAudioBackend(state: NavigationSoundUiState)
    fun play(event: NavigationSoundEvent, state: NavigationSoundUiState, fromMouse: Boolean, bypassPlaybackMute: Boolean)
    suspend fun pickAndValidateCustomSound(initialPath: String?): NavigationSoundPickResult
}

object NavigationSoundRepository {
    val supported: Boolean
        get() = NavigationSoundPlatform.supported

    private val _uiState = MutableStateFlow(NavigationSoundUiState())
    val uiState: StateFlow<NavigationSoundUiState> = _uiState.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val restored = NavigationSoundPlatform.loadState()
            _uiState.value = restored
            loaded = true
            NavigationSoundPlatform.syncAudioBackend(restored)
        }
    }

    fun setMode(mode: NavigationSoundMode) {
        ensureLoaded()
        val current = _uiState.value
        if (current.mode == mode && current.lastErrorMessage == null) return
        val updated = current.copy(mode = mode, lastErrorMessage = null)
        commit(updated)
    }

    fun setVolumePercent(volumePercent: Int) {
        ensureLoaded()
        val clamped = volumePercent.coerceIn(NAVIGATION_SOUND_MIN_VOLUME_PERCENT, NAVIGATION_SOUND_MAX_VOLUME_PERCENT)
        val current = _uiState.value
        if (current.volumePercent == clamped) return
        commit(current.copy(volumePercent = clamped))
    }

    fun setKeyboardAndGamepadOnly(enabled: Boolean) {
        ensureLoaded()
        val current = _uiState.value
        if (current.keyboardAndGamepadOnly == enabled) return
        commit(current.copy(keyboardAndGamepadOnly = enabled))
    }

    fun setCustomPath(event: NavigationSoundEvent, path: String) {
        ensureLoaded()
        val current = _uiState.value
        val trimmed = path.trim()
        val updated = current.withCustomPath(event, trimmed).copy(lastErrorMessage = null)
        if (updated == current) return
        commit(updated)
    }

    fun clearCustomPath(event: NavigationSoundEvent) {
        setCustomPath(event, "")
    }

    suspend fun pickCustomSound(event: NavigationSoundEvent): NavigationSoundPickResult {
        ensureLoaded()
        val currentPath = _uiState.value.customPathFor(event).takeIf { it.isNotBlank() }
        val result = NavigationSoundPlatform.pickAndValidateCustomSound(currentPath)
        when (result) {
            is NavigationSoundPickResult.Selected -> {
                val updated = _uiState.value
                    .withCustomPath(event, result.path)
                    .copy(mode = NavigationSoundMode.Custom, lastErrorMessage = null)
                commit(updated)
                NavigationSoundPlatform.play(event, updated, fromMouse = false, bypassPlaybackMute = true)
            }
            is NavigationSoundPickResult.Invalid -> {
                _uiState.value = _uiState.value.copy(lastErrorMessage = result.message)
            }
            NavigationSoundPickResult.Cancelled -> Unit
        }
        return result
    }

    fun preview(event: NavigationSoundEvent) {
        ensureLoaded()
        val state = _uiState.value
        val previewState = if (state.mode == NavigationSoundMode.Off) {
            state.copy(mode = NavigationSoundMode.Official)
        } else {
            state
        }
        NavigationSoundPlatform.play(event, previewState, fromMouse = false, bypassPlaybackMute = true)
    }

    fun playNavigate(fromMouse: Boolean = false) {
        playIfEnabled(NavigationSoundEvent.Navigate, fromMouse)
    }

    fun playSelect(fromMouse: Boolean = false) {
        playIfEnabled(NavigationSoundEvent.Select, fromMouse)
    }

    fun playBack(fromMouse: Boolean = false) {
        playIfEnabled(NavigationSoundEvent.Back, fromMouse)
    }

    fun resetToDefaults() {
        ensureLoaded()
        commit(NavigationSoundUiState())
    }

    private fun playIfEnabled(event: NavigationSoundEvent, fromMouse: Boolean) {
        if (!loaded) ensureLoaded()
        val state = _uiState.value
        if (state.mode == NavigationSoundMode.Off) return
        if (fromMouse && state.keyboardAndGamepadOnly) return
        NavigationSoundPlatform.play(event, state, fromMouse = fromMouse, bypassPlaybackMute = false)
    }

    private fun commit(state: NavigationSoundUiState) {
        _uiState.value = state
        NavigationSoundPlatform.saveState(state)
        NavigationSoundPlatform.syncAudioBackend(state)
    }
}
