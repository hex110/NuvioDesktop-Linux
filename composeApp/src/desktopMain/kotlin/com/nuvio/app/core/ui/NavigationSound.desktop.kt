/*
 * Desktop (javax.sound) navigation sound effects.
 * Official bundled WAVs and PCM fallback synthesizers ported from NuvioDeck
 * (https://github.com/kllakm/NuvioDeck), GPLv3.
 */
package com.nuvio.app.core.ui

import co.touchlab.kermit.Logger
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.input.GamepadContext
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.Executors
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.FloatControl
import javax.sound.sampled.LineEvent
import java.awt.Dialog
import java.awt.FileDialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Window
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal actual object NavigationSoundPlatform {
    actual val supported: Boolean = true

    private val log = Logger.withTag("NavigationSound")
    private val store by lazy { DesktopStorage.store("nuvio_navigation_sounds") }
    // Single-threaded audio worker: serializes clip loading, triggering, and closing off the EDT so
    // mode transitions (Off/Official/Custom) never race in-flight loads or close a playing Clip.
    private val audioDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nuvio-nav-sound").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + audioDispatcher)

    private const val MODE_KEY = "mode"
    private const val VOLUME_KEY = "volume_percent"
    private const val KEYBOARD_GAMEPAD_ONLY_KEY = "keyboard_gamepad_only"
    private const val CUSTOM_NAVIGATE_KEY = "custom_navigate_path"
    private const val CUSTOM_SELECT_KEY = "custom_select_path"
    private const val CUSTOM_BACK_KEY = "custom_back_path"

    private const val NAVIGATE_DEBOUNCE_MS = 60L
    private const val MAX_CUSTOM_SOUND_BYTES = 5L * 1024L * 1024L

    private val clips = mutableMapOf<NavigationSoundEvent, LoadedClip>()
    private var backendMode: NavigationSoundMode = NavigationSoundMode.Off

    @Volatile
    private var lastNavigateAtMs: Long = 0L

    private data class LoadedClip(
        val sourceKey: String,
        val clip: Clip,
    )

    actual fun loadState(): NavigationSoundUiState = NavigationSoundUiState(
        mode = NavigationSoundMode.fromStorage(store.getString(MODE_KEY)),
        volumePercent = (store.getInt(VOLUME_KEY) ?: NAVIGATION_SOUND_DEFAULT_VOLUME_PERCENT)
            .coerceIn(NAVIGATION_SOUND_MIN_VOLUME_PERCENT, NAVIGATION_SOUND_MAX_VOLUME_PERCENT),
        keyboardAndGamepadOnly = store.getBoolean(KEYBOARD_GAMEPAD_ONLY_KEY) ?: true,
        customNavigatePath = store.getString(CUSTOM_NAVIGATE_KEY).orEmpty().trim(),
        customSelectPath = store.getString(CUSTOM_SELECT_KEY).orEmpty().trim(),
        customBackPath = store.getString(CUSTOM_BACK_KEY).orEmpty().trim(),
    )

    actual fun saveState(state: NavigationSoundUiState) {
        store.putString(MODE_KEY, state.mode.storageValue)
        store.putInt(VOLUME_KEY, state.volumePercent)
        store.putBoolean(KEYBOARD_GAMEPAD_ONLY_KEY, state.keyboardAndGamepadOnly)
        store.putString(CUSTOM_NAVIGATE_KEY, state.customNavigatePath)
        store.putString(CUSTOM_SELECT_KEY, state.customSelectPath)
        store.putString(CUSTOM_BACK_KEY, state.customBackPath)
        store.flush()
    }

    actual fun syncAudioBackend(state: NavigationSoundUiState) {
        scope.launch {
            backendMode = state.mode
            if (state.mode == NavigationSoundMode.Off) {
                releaseAllClips()
                return@launch
            }
            val gainDb = navigationSoundVolumeToGainDb(state.volumePercent)
            for (event in NavigationSoundEvent.entries) {
                ensureClipLoaded(event, state, gainDb)
            }
        }
    }

    actual fun play(
        event: NavigationSoundEvent,
        state: NavigationSoundUiState,
        fromMouse: Boolean,
        bypassPlaybackMute: Boolean,
    ) {
        if (state.mode == NavigationSoundMode.Off) return
        if (!bypassPlaybackMute && GamepadContext.playerActive) return
        if (fromMouse && state.keyboardAndGamepadOnly) return
        if (event == NavigationSoundEvent.Navigate && !bypassPlaybackMute) {
            val now = System.currentTimeMillis()
            if (now - lastNavigateAtMs < NAVIGATE_DEBOUNCE_MS) return
            lastNavigateAtMs = now
        }
        val gainDb = navigationSoundVolumeToGainDb(state.volumePercent)
        scope.launch {
            if (!bypassPlaybackMute && backendMode == NavigationSoundMode.Off) return@launch
            if (bypassPlaybackMute && backendMode == NavigationSoundMode.Off) {
                // One-shot preview while sounds are Off: don't hold a Clip open in the cache.
                val transientClip = loadClipForState(event, state, gainDb) ?: return@launch
                transientClip.addLineListener { lineEvent ->
                    if (lineEvent.type == LineEvent.Type.STOP) {
                        runCatching { transientClip.close() }
                    }
                }
                triggerClip(transientClip, gainDb)
                return@launch
            }
            val loaded = ensureClipLoaded(event, state, gainDb) ?: return@launch
            triggerClip(loaded, gainDb)
        }
    }

    actual suspend fun pickAndValidateCustomSound(initialPath: String?): NavigationSoundPickResult =
        withContext(Dispatchers.IO) {
            val selectedFile = pickFileOnEdt(initialPath) ?: return@withContext NavigationSoundPickResult.Cancelled
            val validationError = validateCustomSoundFile(selectedFile)
            if (validationError != null) {
                NavigationSoundPickResult.Invalid(validationError)
            } else {
                NavigationSoundPickResult.Selected(selectedFile.absolutePath)
            }
        }

    internal fun validateCustomSoundFile(file: File): String? {
        if (!file.isFile || !file.canRead()) {
            return "File cannot be read."
        }
        if (file.length() <= 0L) {
            return "Selected audio file is empty."
        }
        if (file.length() > MAX_CUSTOM_SOUND_BYTES) {
            return "Audio file is too large (max 5 MB)."
        }
        return runCatching {
            file.inputStream().use { raw ->
                BufferedInputStream(raw).use { buffered ->
                    AudioSystem.getAudioInputStream(buffered).use { stream ->
                        toPlayablePcm16(stream).use { pcm ->
                            val format = pcm.format
                            if (format.sampleRate <= 0f || format.channels <= 0) {
                                return@runCatching "Unsupported audio format."
                            }
                            null
                        }
                    }
                }
            }
        }.getOrElse { error ->
            log.w(error) { "Rejected custom sound file ${file.name}" }
            "Unsupported audio format. Choose a WAV, AIFF, or AU file."
        }
    }

    private fun pickFileOnEdt(initialPath: String?): File? {
        var chosen: File? = null
        val runChooser = Runnable {
            val initialDir = initialPath
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)
                ?.let { if (it.isDirectory) it else it.parentFile }
                ?.takeIf { it.isDirectory }
                ?: File(System.getProperty("user.home", "."))
            // The native Windows open dialog, not JFileChooser: the native image has no Swing
            // look-and-feel classes, so JFileChooser threw "no ComponentUI class" there and the
            // Choose button did nothing. Owned by the app window so it cannot open behind it.
            val title = "Select navigation sound"
            val dialog = when (val owner = soundDialogOwner()) {
                is Frame -> FileDialog(owner, title, FileDialog.LOAD)
                is Dialog -> FileDialog(owner, title, FileDialog.LOAD)
                else -> FileDialog(null as Frame?, title, FileDialog.LOAD)
            }.apply {
                directory = initialDir.absolutePath
                // The Windows dialog filters by this pattern; the filter below is for other platforms.
                file = "*.wav;*.aiff;*.aif;*.au"
                setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in CUSTOM_SOUND_EXTENSIONS }
            }
            dialog.isVisible = true
            val name = dialog.file
            val directory = dialog.directory
            dialog.dispose()
            if (!name.isNullOrBlank() && directory != null) chosen = File(directory, name)
        }
        runCatching {
            if (SwingUtilities.isEventDispatchThread()) {
                runChooser.run()
            } else {
                SwingUtilities.invokeAndWait(runChooser)
            }
        }.onFailure { error ->
            log.w(error) { "Sound file chooser failed" }
        }
        return chosen
    }

    private val CUSTOM_SOUND_EXTENSIONS = setOf("wav", "aiff", "aif", "au")

    private fun soundDialogOwner(): Window? {
        val active = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
        if (active?.isShowing == true && (active is Frame || active is Dialog)) return active
        return Window.getWindows()
            .filter { it.isShowing && it is Frame }
            .maxByOrNull { it.width.toLong() * it.height }
    }

    private fun sourceKeyFor(event: NavigationSoundEvent, state: NavigationSoundUiState): String {
        val customPath = if (state.mode == NavigationSoundMode.Custom) {
            state.customPathFor(event).trim()
        } else {
            ""
        }
        return if (customPath.isNotEmpty()) {
            val file = File(customPath)
            "file:${file.absolutePath}:${file.lastModified()}:${file.length()}"
        } else {
            "official:${event.storageKey}"
        }
    }

    private fun loadClipForState(
        event: NavigationSoundEvent,
        state: NavigationSoundUiState,
        gainDb: Float,
    ): Clip? {
        val customPath = if (state.mode == NavigationSoundMode.Custom) {
            state.customPathFor(event).trim()
        } else {
            ""
        }
        return customPath.takeIf { it.isNotEmpty() }?.let { loadFileClip(File(it), gainDb) }
            ?: loadOfficialClip(event, gainDb)
            ?: synthesizeFallbackClip(event, gainDb)
    }

    private fun ensureClipLoaded(
        event: NavigationSoundEvent,
        state: NavigationSoundUiState,
        gainDb: Float,
    ): Clip? {
        val desiredKey = sourceKeyFor(event, state)
        val current = clips[event]
        if (current != null && current.sourceKey == desiredKey) {
            tuneVolume(current.clip, gainDb)
            return current.clip
        }
        val newClip = loadClipForState(event, state, gainDb) ?: return null
        val previous = clips.put(event, LoadedClip(desiredKey, newClip))
        if (previous != null && previous.clip !== newClip) {
            runCatching {
                previous.clip.stop()
                previous.clip.close()
            }
        }
        return newClip
    }

    private fun releaseAllClips() {
        val old = clips.values.toList()
        clips.clear()
        old.forEach { loaded ->
            runCatching {
                loaded.clip.stop()
                loaded.clip.close()
            }
        }
    }

    private fun loadFileClip(file: File, gainDb: Float): Clip? {
        if (!file.isFile || !file.canRead() || file.length() <= 0L || file.length() > MAX_CUSTOM_SOUND_BYTES) {
            return null
        }
        return runCatching {
            file.inputStream().use { raw ->
                BufferedInputStream(raw).use { buffered ->
                    openClipFromStream(AudioSystem.getAudioInputStream(buffered), gainDb)
                }
            }
        }.onFailure { error ->
            log.w(error) { "Could not load custom sound ${file.absolutePath}; falling back to official sound" }
        }.getOrNull()
    }

    private fun loadOfficialClip(event: NavigationSoundEvent, gainDb: Float): Clip? {
        val resourcePath = "/navigation/audio/${event.storageKey}.wav"
        return runCatching {
            val stream = javaClass.getResourceAsStream(resourcePath) ?: return@runCatching null
            stream.use { raw ->
                BufferedInputStream(raw).use { buffered ->
                    openClipFromStream(AudioSystem.getAudioInputStream(buffered), gainDb)
                }
            }
        }.onFailure { error ->
            log.w(error) { "Could not load bundled sound $resourcePath; falling back to synthesized clip" }
        }.getOrNull()
    }

    private fun openClipFromStream(source: AudioInputStream, gainDb: Float): Clip = source.use { raw ->
        toPlayablePcm16(raw).use { pcm ->
            val clip = AudioSystem.getClip()
            try {
                clip.open(pcm)
                tuneVolume(clip, gainDb)
                clip
            } catch (t: Throwable) {
                runCatching { clip.close() }
                throw t
            }
        }
    }

    private fun toPlayablePcm16(source: AudioInputStream): AudioInputStream {
        val format = source.format
        if (format.encoding == AudioFormat.Encoding.PCM_SIGNED &&
            format.sampleSizeInBits == 16 &&
            !format.isBigEndian
        ) {
            return source
        }
        val target = AudioFormat(
            AudioFormat.Encoding.PCM_SIGNED,
            format.sampleRate,
            16,
            format.channels,
            format.channels * 2,
            format.sampleRate,
            false,
        )
        return AudioSystem.getAudioInputStream(target, source)
    }

    private fun tuneVolume(clip: Clip, targetGainDb: Float) {
        runCatching {
            if (clip.isControlSupported(FloatControl.Type.MASTER_GAIN)) {
                val gain = clip.getControl(FloatControl.Type.MASTER_GAIN) as FloatControl
                gain.value = targetGainDb.coerceIn(gain.minimum, gain.maximum)
            }
        }
    }

    private fun triggerClip(clip: Clip, gainDb: Float) {
        runCatching {
            tuneVolume(clip, gainDb)
            if (clip.isRunning) clip.stop()
            clip.framePosition = 0
            clip.start()
        }
    }

    // Fallback PCM synthesizers (16-bit 44.1 kHz mono), ported from NuvioDeck (GPLv3).
    private fun synthesizeFallbackClip(event: NavigationSoundEvent, gainDb: Float): Clip? = when (event) {
        NavigationSoundEvent.Navigate -> synthesizeNavigateClip(gainDb)
        NavigationSoundEvent.Select -> synthesizeSelectClip(gainDb)
        NavigationSoundEvent.Back -> synthesizeBackClip(gainDb)
    }

    private fun synthesizeNavigateClip(gainDb: Float): Clip? = runCatching {
        val sampleRate = 44100f
        val numSamples = (0.032 * sampleRate).toInt()
        val buffer = ByteArray(numSamples * 2)
        for (i in 0 until numSamples) {
            val t = i / sampleRate.toDouble()
            val click = sin(2.0 * PI * 1800.0 * t) * exp(-t / 0.005) * 0.12
            val thud = sin(2.0 * PI * 130.0 * t) * exp(-t / 0.012) * 0.14
            writeSample(buffer, i, (click + thud) * 32767.0)
        }
        createClipFromPcm(buffer, sampleRate, gainDb)
    }.getOrNull()

    private fun synthesizeSelectClip(gainDb: Float): Clip? = runCatching {
        val sampleRate = 44100f
        val numSamples = (0.090 * sampleRate).toInt()
        val buffer = ByteArray(numSamples * 2)
        var phase1 = 0.0
        var phase2 = 0.0
        for (i in 0 until numSamples) {
            val t = i / sampleRate.toDouble()
            val env = min(1.0, t / 0.006) * exp(-t / 0.035)
            val freq1 = 440.0 + (520.0 * min(1.0, t / 0.050))
            val freq2 = freq1 * 1.5
            phase1 += 2.0 * PI * freq1 / sampleRate
            phase2 += 2.0 * PI * freq2 / sampleRate
            writeSample(buffer, i, (sin(phase1) * 0.18 + sin(phase2) * 0.06) * env * 32767.0)
        }
        createClipFromPcm(buffer, sampleRate, gainDb)
    }.getOrNull()

    private fun synthesizeBackClip(gainDb: Float): Clip? = runCatching {
        val sampleRate = 44100f
        val numSamples = (0.080 * sampleRate).toInt()
        val buffer = ByteArray(numSamples * 2)
        var phase = 0.0
        for (i in 0 until numSamples) {
            val t = i / sampleRate.toDouble()
            val env = min(1.0, t / 0.005) * exp(-t / 0.028)
            val freq = 580.0 - (290.0 * min(1.0, t / 0.060))
            phase += 2.0 * PI * freq / sampleRate
            writeSample(buffer, i, sin(phase) * 0.17 * env * 32767.0)
        }
        createClipFromPcm(buffer, sampleRate, gainDb)
    }.getOrNull()

    private fun writeSample(buffer: ByteArray, index: Int, value: Double) {
        val sample = value.roundToInt().coerceIn(-32767, 32767)
        buffer[index * 2] = (sample and 0xFF).toByte()
        buffer[index * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
    }

    private fun createClipFromPcm(pcmData: ByteArray, sampleRate: Float, gainDb: Float): Clip {
        val format = AudioFormat(sampleRate, 16, 1, true, false)
        return AudioInputStream(ByteArrayInputStream(pcmData), format, pcmData.size.toLong() / 2).use { audioStream ->
            val clip = AudioSystem.getClip()
            try {
                clip.open(audioStream)
                tuneVolume(clip, gainDb)
                clip
            } catch (t: Throwable) {
                runCatching { clip.close() }
                throw t
            }
        }
    }
}
