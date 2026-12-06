package com.nuvio.app.core.ui

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NavigationSoundTest {

    @AfterTest
    fun tearDown() {
        NavigationSoundRepository.resetToDefaults()
    }

    @Test
    fun modeRoundTripsAndDefaultsToOff() {
        assertEquals(NavigationSoundMode.Off, NavigationSoundMode.fromStorage(null))
        assertEquals(NavigationSoundMode.Off, NavigationSoundMode.fromStorage("unknown"))
        NavigationSoundMode.entries.forEach { mode ->
            assertEquals(mode, NavigationSoundMode.fromStorage(mode.storageValue))
            assertEquals(mode, NavigationSoundMode.fromStorage(mode.storageValue.uppercase()))
        }
    }

    @Test
    fun volumeGainIncreasesMonotonicallyWithinBounds() {
        val low = navigationSoundVolumeToGainDb(10)
        val mid = navigationSoundVolumeToGainDb(50)
        val high = navigationSoundVolumeToGainDb(100)
        assertTrue(low < mid && mid < high)
        assertEquals(low, navigationSoundVolumeToGainDb(0))
        assertEquals(high, navigationSoundVolumeToGainDb(200))
    }

    @Test
    fun displayFileNameHandlesWindowsAndUnixSeparators() {
        assertNull(navigationSoundDisplayFileName(""))
        assertNull(navigationSoundDisplayFileName("   "))
        assertEquals("click.wav", navigationSoundDisplayFileName("""C:\Users\jorda\Sounds\click.wav"""))
        assertEquals("back.aiff", navigationSoundDisplayFileName("/home/user/sfx/back.aiff"))
    }

    @Test
    fun bundledOfficialWavResourcesExistAndAreDecodable() {
        for (event in NavigationSoundEvent.entries) {
            val resourcePath = "/navigation/audio/${event.storageKey}.wav"
            val stream = NavigationSoundPlatform.javaClass.getResourceAsStream(resourcePath)
            assertNotNull(stream, "Missing bundled sound $resourcePath")
            stream.use { raw ->
                BufferedInputStream(raw).use { buffered ->
                    AudioSystem.getAudioInputStream(buffered).use { audio ->
                        assertTrue(audio.format.sampleRate > 0f)
                        assertTrue(audio.format.channels > 0)
                    }
                }
            }
        }
    }

    @Test
    fun validateCustomSoundFileAcceptsValidWavAndRejectsInvalidFiles() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "nuvio-nav-sound-test-${System.nanoTime()}").apply {
            mkdirs()
        }
        try {
            val validWav = File(tempDir, "valid.wav")
            val format = AudioFormat(44100f, 16, 1, true, false)
            val silence = ByteArray(4410 * 2)
            AudioInputStream(ByteArrayInputStream(silence), format, 4410L).use { ais ->
                AudioSystem.write(ais, AudioFileFormat.Type.WAVE, validWav)
            }
            assertNull(NavigationSoundPlatform.validateCustomSoundFile(validWav))

            val emptyFile = File(tempDir, "empty.wav").apply { writeBytes(ByteArray(0)) }
            assertNotNull(NavigationSoundPlatform.validateCustomSoundFile(emptyFile))

            val garbageFile = File(tempDir, "garbage.wav").apply { writeText("not a wav file") }
            assertNotNull(NavigationSoundPlatform.validateCustomSoundFile(garbageFile))

            val missingFile = File(tempDir, "missing.wav")
            assertNotNull(NavigationSoundPlatform.validateCustomSoundFile(missingFile))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun repositoryPersistsModeVolumeAndCustomPaths() {
        NavigationSoundRepository.ensureLoaded()
        NavigationSoundRepository.setMode(NavigationSoundMode.Custom)
        NavigationSoundRepository.setVolumePercent(85)
        NavigationSoundRepository.setKeyboardAndGamepadOnly(false)
        NavigationSoundRepository.setCustomPath(NavigationSoundEvent.Navigate, """C:\Sounds\nav.wav""")
        NavigationSoundRepository.setCustomPath(NavigationSoundEvent.Select, """C:\Sounds\sel.wav""")
        NavigationSoundRepository.setCustomPath(NavigationSoundEvent.Back, """C:\Sounds\back.wav""")

        val reloaded = NavigationSoundPlatform.loadState()
        assertEquals(NavigationSoundMode.Custom, reloaded.mode)
        assertEquals(85, reloaded.volumePercent)
        assertEquals(false, reloaded.keyboardAndGamepadOnly)
        assertEquals("""C:\Sounds\nav.wav""", reloaded.customNavigatePath)
        assertEquals("""C:\Sounds\sel.wav""", reloaded.customSelectPath)
        assertEquals("""C:\Sounds\back.wav""", reloaded.customBackPath)

        NavigationSoundRepository.clearCustomPath(NavigationSoundEvent.Select)
        assertEquals("", NavigationSoundPlatform.loadState().customSelectPath)
    }
}
