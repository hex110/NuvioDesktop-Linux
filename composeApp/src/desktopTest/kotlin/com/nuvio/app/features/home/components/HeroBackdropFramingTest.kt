package com.nuvio.app.features.home.components

import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

class HeroBackdropFramingTest {

    private fun profile(
        mass: FloatArray,
        cut: FloatArray = FloatArray(mass.size),
        faces: List<HeroBackdropFace> = emptyList(),
    ): HeroBackdropFramingProfile {
        val total = mass.sum()
        return HeroBackdropFramingProfile(16f / 9f, FloatArray(mass.size) { mass[it] / total }, cut, faces)
    }

    @Test
    fun subjectAtTheBottomMovesTheCropDown() {
        val mass = FloatArray(160) { row -> if (row in 110..155) 1f else 0f }
        assertTrue(heroBackdropFramingBias(profile(mass), heroAspect = 3.55f, priorBias = -0.58f) > 0.3f)
    }

    @Test
    fun faceNearTheTopKeepsItsHeadroom() {
        val mass = FloatArray(160) { row -> if (row in 20..159) 1f else 0f }
        val face = HeroBackdropFace(left = 0.5f, top = 0.12f, right = 0.58f, bottom = 0.26f)
        val bias = heroBackdropFramingBias(profile(mass, faces = listOf(face)), heroAspect = 3.55f, priorBias = 0f)
        val visible = (16f / 9f) / 3.55f
        val windowTop = (1f + bias) / 2f * (1f - visible)
        assertTrue(windowTop <= face.top - 0.35f * (face.bottom - face.top), "window top $windowTop cuts the head")
    }

    @Test
    fun uncroppedBackdropKeepsThePrior() {
        val mass = FloatArray(160) { 1f }
        assertEquals(-0.58f, heroBackdropFramingBias(profile(mass), heroAspect = 1.5f, priorBias = -0.58f))
    }

    @Test
    fun evenlySpreadSubjectLeansToTheTop() {
        // Losing the top of a subject costs twice what losing the bottom does, so with nothing
        // else to go on the crop keeps the top.
        val mass = FloatArray(160) { 1f }
        val bias = heroBackdropFramingBias(profile(mass), heroAspect = 3.55f, priorBias = -0.58f)
        assertTrue(bias < -0.58f, "expected above the prior, got $bias")
    }

    @Test
    fun onnxSessionsRunWithoutCpuArenaReleaseWhenIdleAndReloadOnDemand() {
        // NUVIO-LINUX: OnnxRuntimeNatives unpacks and loads the win-x64 DLLs only; elsewhere the
        // framing falls back to the manual position.
        assumeTrue("Windows-only: the ONNX Runtime natives", File.separatorChar == '\\')
        useTempOnnxNatives()
        val width = 320
        val height = 180
        val rgba = ByteArray(width * height * 4) { index ->
            when (index % 4) {
                3 -> 0xFF.toByte()
                else -> (((index / 4) * 37) and 0xFF).toByte()
            }
        }

        val first = assertNotNull(
            analyzeHeroBackdropPixels(rgba, width, height),
            "ONNX framing models failed to load",
        )
        assertTrue(HeroBackdropFramer.areModelsLoaded(), "Models should stay loaded immediately after analysis")
        assertEquals(width.toFloat() / height, first.imageAspect)
        assertEquals(160, first.subjectMass.size)
        assertTrue(abs(first.subjectMass.sum() - 1f) < 0.01f, "Expected normalized subject mass")

        val now = System.currentTimeMillis()
        assertFalse(
            HeroBackdropFramer.releaseIdleModels(nowMs = now, idleMs = 30_000L),
            "Active sessions must not unload before idleMs elapses",
        )
        assertTrue(HeroBackdropFramer.areModelsLoaded())

        assertTrue(
            HeroBackdropFramer.releaseIdleModels(nowMs = now + 60_000L, idleMs = 30_000L),
            "Idle sessions should unload once idleMs elapses",
        )
        assertFalse(HeroBackdropFramer.areModelsLoaded())
        assertFalse(
            HeroBackdropFramer.releaseIdleModels(nowMs = now + 60_000L, idleMs = 0L),
            "Releasing again while unloaded should be a no-op",
        )

        val second = assertNotNull(
            analyzeHeroBackdropPixels(rgba, width, height),
            "ONNX framing models should reload transparently after idle unload",
        )
        assertTrue(HeroBackdropFramer.areModelsLoaded())
        assertEquals(first.subjectMass.toList(), second.subjectMass.toList())
        assertTrue(HeroBackdropFramer.releaseIdleModels(idleMs = 0L))
        assertFalse(HeroBackdropFramer.areModelsLoaded())
    }

    @Test
    fun streamingReadbackDownscalesLargeBitmapWithoutFullCopyAndMatchesAreaResample() {
        val srcW = 1280
        val srcH = 720
        val info = ImageInfo(srcW, srcH, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
        val fullRgba = ByteArray(srcW * srcH * 4)
        for (y in 0 until srcH) {
            for (x in 0 until srcW) {
                val i = (y * srcW + x) * 4
                fullRgba[i] = ((x * 255) / srcW).toByte()
                fullRgba[i + 1] = ((y * 255) / srcH).toByte()
                fullRgba[i + 2] = (((x + y) * 127) / (srcW + srcH)).toByte()
                fullRgba[i + 3] = 0xFF.toByte()
            }
        }
        val bitmap = Bitmap().apply {
            allocPixels(info)
            installPixels(info, fullRgba, srcW * 4)
        }
        try {
            val sample = assertNotNull(HeroBackdropFramer.readRgbaForFraming(bitmap))
            assertEquals(640, sample.width)
            assertEquals(360, sample.height)
            assertEquals(srcW, sample.sourceWidth)
            assertEquals(srcH, sample.sourceHeight)

            val ref = areaResample(fullRgba, srcW, srcH, 640, 360)
            var maxErr = 0f
            for (p in 0 until 640 * 360) {
                for (c in 0 until 3) {
                    val got = (sample.rgba[p * 4 + c].toInt() and 0xFF).toFloat()
                    val err = abs(got - ref[p * 3 + c])
                    if (err > maxErr) maxErr = err
                }
            }
            assertTrue(maxErr <= 1f, "Expected streaming downscale within 1 LSB of areaResample, maxErr=$maxErr")
        } finally {
            bitmap.close()
        }
    }

    /**
     * Parity with the Python bench the weights were tuned on. Opt-in: point
     * NUVIO_FRAMING_BENCH at a folder of `<name>.jpg` backdrops plus `expected.txt`
     * (`<name> <bias>` per line, hero aspect 3.55, prior -0.58).
     */
    @Test
    fun matchesTheReferenceBench() {
        val bench = System.getenv("NUVIO_FRAMING_BENCH")?.let(::File)?.takeIf(File::isDirectory) ?: return
        useTempOnnxNatives()
        val expected = bench.resolve("expected.txt").readLines()
            .filter(String::isNotBlank)
            .associate { line -> line.substringBefore(' ') to line.substringAfter(' ').trim().toFloat() }
        val misses = mutableListOf<String>()
        var worst = 0f
        for ((name, want) in expected) {
            val image = Image.makeFromEncoded(bench.resolve("$name.jpg").readBytes())
            val bitmap = Bitmap.makeFromImage(image)
            val rgba = assertNotNull(
                bitmap.readPixels(
                    ImageInfo(bitmap.width, bitmap.height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL),
                    bitmap.width * 4,
                    0,
                    0,
                ),
            )
            val profile = assertNotNull(analyzeHeroBackdropPixels(rgba, bitmap.width, bitmap.height), "models failed to load")
            val got = heroBackdropFramingBias(profile, heroAspect = 3.55f, priorBias = -0.58f)
            val diff = abs(got - want)
            worst = maxOf(worst, diff)
            println("$name kotlin=${"%+.2f".format(got)} ref=${"%+.2f".format(want)} faces=${profile.faces.size}")
            if (diff > 0.1f) misses += "$name: $got vs $want"
        }
        println("worst diff $worst")
        assertTrue(misses.isEmpty(), "Differs from the reference: $misses")
    }

    private fun useTempOnnxNatives() {
        if (System.getProperty("onnxruntime.native.path") != null) return
        val directory = Files.createTempDirectory("nuvio-ort-test")
        for (library in listOf("onnxruntime.dll", "onnxruntime4j_jni.dll", "onnxruntime_providers_shared.dll")) {
            javaClass.getResourceAsStream("/ai/onnxruntime/native/win-x64/$library")?.use { input ->
                directory.resolve(library).toFile().outputStream().use(input::copyTo)
            }
        }
        System.setProperty("onnxruntime.native.path", directory.toString())
    }
}
