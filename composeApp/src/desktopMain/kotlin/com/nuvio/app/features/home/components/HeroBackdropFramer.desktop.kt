package com.nuvio.app.features.home.components

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import co.touchlab.kermit.Logger
import coil3.BitmapImage
import coil3.Image
import com.nuvio.app.core.build.PackagedResources
import com.nuvio.app.core.storage.DesktopStorage
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.FloatBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.inputStream
import kotlin.io.path.outputStream
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

private val framingLog = Logger.withTag("HeroBackdropFraming")

internal actual object HeroBackdropFramer {
    /** One analysis at a time: it is a background nicety and should never compete for cores. */
    private val analysisDispatcher = Dispatchers.Default.limitedParallelism(1)

    private val memory = object : LinkedHashMap<String, HeroBackdropFramingProfile>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, HeroBackdropFramingProfile>?) =
            size > MemoryEntries
    }
    private val inFlight = HashMap<String, CompletableDeferred<HeroBackdropFramingProfile?>>()

    // On-screen analyses go first. The artwork prewarmer analyses hundreds of hero backdrops in the
    // background on the same single thread, and the hero's own request queued behind them, missed
    // its 700 ms wait, faded in at the fallback crop and then slid into place in view (user, Nov 23).
    // A background analysis now waits while any on-screen one is waiting, so at most one (~250 ms)
    // is ever ahead of it.
    private val analysisLock = Mutex()
    private val foregroundWaiting = java.util.concurrent.atomic.AtomicInteger(0)

    actual fun peek(key: String): HeroBackdropFramingProfile? = synchronized(memory) { memory[key] }

    /** Loads onnxruntime and both models (once; the result is cached). For the native self-test. */
    fun modelsAvailable(): Boolean = FramingModels.modelsAvailable()

    /**
     * Closes the native ONNX sessions when they have sat unused for at least [idleMs]. Safe to call
     * from any thread; returns `false` without blocking if an analysis is currently running.
     */
    fun releaseIdleModels(
        nowMs: Long = FramingModels.clockMs(),
        idleMs: Long = DefaultModelIdleMs,
    ): Boolean = FramingModels.releaseIfIdle(nowMs = nowMs, idleMs = idleMs)

    internal fun areModelsLoaded(): Boolean = FramingModels.isLoaded()

    internal const val DefaultModelIdleMs = 10_000L

    actual suspend fun profile(key: String, image: Image?): HeroBackdropFramingProfile? =
        profile(key, image, background = false)

    /** [profile] for work nobody is looking at yet (the artwork prewarmer): yields to on-screen analyses. */
    suspend fun profileInBackground(key: String, image: Image?): HeroBackdropFramingProfile? =
        profile(key, image, background = true)

    private suspend fun <T> analysisTurn(background: Boolean, block: suspend () -> T): T {
        if (!background) {
            foregroundWaiting.incrementAndGet()
            try {
                return analysisLock.withLock { block() }
            } finally {
                foregroundWaiting.decrementAndGet()
            }
        }
        while (true) {
            while (foregroundWaiting.get() > 0) delay(BackgroundYieldPollMs)
            analysisLock.lock()
            // An on-screen request may have arrived while this one waited for the lock.
            if (foregroundWaiting.get() == 0) {
                try {
                    return block()
                } finally {
                    analysisLock.unlock()
                }
            }
            analysisLock.unlock()
        }
    }

    private suspend fun profile(key: String, image: Image?, background: Boolean): HeroBackdropFramingProfile? {
        peek(key)?.let { return it }
        withContext(Dispatchers.IO) { FramingDiskCache.read(key) }?.let { stored ->
            synchronized(memory) { memory[key] = stored }
            return stored
        }
        val bitmap = (image as? BitmapImage)?.bitmap ?: return null
        if (com.nuvio.app.core.ui.ManagedBitmapPool.isClosed(bitmap)) return null

        // Two layers showing the same backdrop (a fade back to it) share one analysis.
        val (deferred, owner) = synchronized(inFlight) {
            inFlight[key]?.let { it to false }
                ?: CompletableDeferred<HeroBackdropFramingProfile?>().also { inFlight[key] = it }.let { it to true }
        }
        if (!owner) return deferred.await()
        var result: HeroBackdropFramingProfile? = null
        try {
            result = analysisTurn(background) { withContext(analysisDispatcher) {
                readRgbaForFraming(bitmap)?.let { sample ->
                    val started = System.nanoTime()
                    analyzeHeroBackdropPixels(
                        rgba = sample.rgba,
                        width = sample.width,
                        height = sample.height,
                        imageAspect = sample.sourceWidth.toFloat() / sample.sourceHeight,
                    )?.also {
                        framingLog.d {
                            "Analysed ${sample.sourceWidth}x${sample.sourceHeight} (sampled ${sample.width}x${sample.height}) in " +
                                "${(System.nanoTime() - started) / 1_000_000}ms, ${it.faces.size} faces"
                        }
                    }
                }
            } }
        } catch (cancelled: CancellationException) {
            // The layer that asked went away (the user scrolled on). Queued analyses for it are
            // dropped before they run, which is what keeps a held arrow key from piling up work.
            throw cancelled
        } catch (error: Throwable) {
            framingLog.w(error) { "Backdrop framing analysis failed" }
        } finally {
            synchronized(inFlight) { inFlight.remove(key) }
            // Always, even when cancelled: another layer may be waiting on this analysis.
            deferred.complete(result)
        }
        if (result != null) {
            synchronized(memory) { memory[key] = result }
            withContext(Dispatchers.IO) { FramingDiskCache.write(key, result) }
        }
        return result
    }

    internal class FramingSample(
        val rgba: ByteArray,
        val width: Int,
        val height: Int,
        val sourceWidth: Int,
        val sourceHeight: Int,
    )

    /**
     * Reads [bitmap] into a `<= 640px` RGBA buffer using exact box-area averaging over small
     * (`<= 64 KB`) scanline strips. Copying a full 3360x1890 / 4K backdrop into a single Kotlin
     * `ByteArray` allocated 25-33 MB straight into GraalVM Old Gen per framing run; streaming in
     * small strips keeps every temporary buffer in Eden and outputs ~0.9 MB instead.
     */
    internal fun readRgbaForFraming(bitmap: org.jetbrains.skia.Bitmap): FramingSample? =
        com.nuvio.app.core.ui.ManagedBitmapPool.withPin(bitmap) { pinned ->
            val srcW = pinned.width
            val srcH = pinned.height
            if (srcW <= 0 || srcH <= 0) return@withPin null
            if (srcW <= FaceInputSize && srcH <= FaceInputSize) {
                val info = ImageInfo(srcW, srcH, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
                val full = pinned.readPixels(info, srcW * 4, 0, 0) ?: return@withPin null
                return@withPin FramingSample(full, srcW, srcH, srcW, srcH)
            }
            val scale = FaceInputSize.toFloat() / max(srcW, srcH)
            val dstW = (srcW * scale).roundToInt().coerceIn(1, FaceInputSize)
            val dstH = (srcH * scale).roundToInt().coerceIn(1, FaceInputSize)
            val horizontal = AreaWeights(srcW, dstW)
            val vertical = AreaWeights(srcH, dstH)
            val rowBytes = srcW * 4
            // Keep each strip read under ~64 KB (below GraalVM's 128 KB unaligned-chunk threshold).
            val stripCapacityRows = (65_536 / rowBytes).coerceIn(1, 32)
            var stripStartY = -1
            var stripHeight = 0
            var stripPixels: ByteArray? = null
            val cachedRow = FloatArray(dstW * 3)
            var cachedSrcY = -1
            val out = ByteArray(dstW * dstH * 4)
            val acc = FloatArray(dstW * 3)

            for (y in 0 until dstH) {
                acc.fill(0f)
                for (tap in vertical.start[y] until vertical.start[y + 1]) {
                    val srcY = vertical.index[tap]
                    if (srcY != cachedSrcY) {
                        if (stripPixels == null || srcY < stripStartY || srcY >= stripStartY + stripHeight) {
                            stripStartY = srcY
                            stripHeight = min(stripCapacityRows, srcH - srcY)
                            val stripInfo = ImageInfo(srcW, stripHeight, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
                            stripPixels = pinned.readPixels(stripInfo, rowBytes, 0, stripStartY) ?: return@withPin null
                        }
                        val pixels = stripPixels
                        val sourceRow = (srcY - stripStartY) * rowBytes
                        for (x in 0 until dstW) {
                            var red = 0f
                            var green = 0f
                            var blue = 0f
                            for (hTap in horizontal.start[x] until horizontal.start[x + 1]) {
                                val src = sourceRow + horizontal.index[hTap] * 4
                                val w = horizontal.weight[hTap]
                                red += (pixels[src].toInt() and 0xFF) * w
                                green += (pixels[src + 1].toInt() and 0xFF) * w
                                blue += (pixels[src + 2].toInt() and 0xFF) * w
                            }
                            cachedRow[x * 3] = red
                            cachedRow[x * 3 + 1] = green
                            cachedRow[x * 3 + 2] = blue
                        }
                        cachedSrcY = srcY
                    }
                    val vWeight = vertical.weight[tap]
                    for (i in acc.indices) acc[i] += cachedRow[i] * vWeight
                }
                val dstRow = y * dstW * 4
                for (x in 0 until dstW) {
                    val dst = dstRow + x * 4
                    out[dst] = acc[x * 3].roundToInt().coerceIn(0, 255).toByte()
                    out[dst + 1] = acc[x * 3 + 1].roundToInt().coerceIn(0, 255).toByte()
                    out[dst + 2] = acc[x * 3 + 2].roundToInt().coerceIn(0, 255).toByte()
                    out[dst + 3] = 0xFF.toByte()
                }
            }
            FramingSample(out, dstW, dstH, srcW, srcH)
        }

    private const val MemoryEntries = 512
    private const val BackgroundYieldPollMs = 20L
}

/**
 * Analyses unpremultiplied RGBA pixels, touching no cache. Null when the models cannot load.
 */
internal fun analyzeHeroBackdropPixels(
    rgba: ByteArray,
    width: Int,
    height: Int,
    imageAspect: Float = width.toFloat() / height,
): HeroBackdropFramingProfile? = FramingModels.analyze(rgba, width, height, imageAspect)

/**
 * The two ONNX sessions, loaded once on first use.
 *
 * A load failure (missing natives, a blocked DLL) is remembered and logged once; framing then
 * quietly falls back to the manual bias for the rest of the session.
 */
private class FramingModels private constructor(
    private val environment: OrtEnvironment,
    private val saliency: OrtSession,
    private val faces: OrtSession,
) {
    fun analyze(
        rgba: ByteArray,
        width: Int,
        height: Int,
        imageAspect: Float = width.toFloat() / height,
    ): HeroBackdropFramingProfile {
        val saliencyMap = runSaliency(rgba, width, height)
        val (subjectMass, edgeCut) = rowProfiles(saliencyMap)
        return HeroBackdropFramingProfile(
            imageAspect = imageAspect,
            subjectMass = subjectMass,
            edgeCut = edgeCut,
            faces = runFaces(rgba, width, height),
        )
    }

    /** U2-Netp: 320x320 RGB, ImageNet-normalised; first output, min-max normalised to 0..1. */
    private fun runSaliency(rgba: ByteArray, width: Int, height: Int): FloatArray {
        val size = SaliencySize
        val rgb = areaResample(rgba, width, height, size, size)
        val plane = size * size
        val input = FloatArray(3 * plane)
        for (index in 0 until plane) {
            for (channel in 0 until 3) {
                input[channel * plane + index] =
                    (rgb[index * 3 + channel] / 255f - ImageNetMean[channel]) / ImageNetStd[channel]
            }
        }
        val output = OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), longArrayOf(1, 3, size.toLong(), size.toLong())).use { tensor ->
            saliency.run(mapOf(saliency.inputNames.first() to tensor)).use { result ->
                val buffer = (result.get(0) as OnnxTensor).floatBuffer
                FloatArray(buffer.remaining()).also { buffer.get(it) }
            }
        }
        var low = Float.POSITIVE_INFINITY
        var high = Float.NEGATIVE_INFINITY
        for (value in output) {
            low = min(low, value)
            high = max(high, value)
        }
        val range = max(high - low, 1e-6f)
        for (index in output.indices) output[index] = (output[index] - low) / range
        return output
    }

    /** Column-weighted subject mass per row, and how much subject an edge at each row slices. */
    private fun rowProfiles(map: FloatArray): Pair<FloatArray, FloatArray> {
        val size = SaliencySize
        val columnWeight = FloatArray(size) { column ->
            val x = (column + 0.5f) / size
            (0.25f + 0.75f * x / 0.45f).coerceIn(0.25f, 1f)
        }
        val weightSum = columnWeight.sum()
        val mass = FloatArray(size)
        val hot = Array(size) { BooleanArray(size) }
        for (row in 0 until size) {
            var rowMass = 0f
            for (column in 0 until size) {
                val value = map[row * size + column]
                rowMass += value * columnWeight[column]
                hot[row][column] = value > 0.5f
            }
            mass[row] = rowMass
        }
        // An edge "cuts" a column when the subject is present within two rows of it, so a thin
        // gap in the mask doesn't read as a clean place to crop.
        val cut = FloatArray(size) { row ->
            var sliced = 0f
            for (column in 0 until size) {
                var present = false
                for (near in max(0, row - 2)..min(size - 1, row + 2)) {
                    if (hot[near][column]) {
                        present = true
                        break
                    }
                }
                if (present) sliced += columnWeight[column]
            }
            sliced / weightSum
        }
        val group = size / ProfileRows
        val totalMass = max(mass.sum(), 1e-6f)
        val profileMass = FloatArray(ProfileRows) { bin ->
            var sum = 0f
            for (row in bin * group until (bin + 1) * group) sum += mass[row]
            sum / totalMass
        }
        val profileCut = FloatArray(ProfileRows) { bin ->
            var worst = 0f
            for (row in bin * group until (bin + 1) * group) worst = max(worst, cut[row])
            worst
        }
        return profileMass to profileCut
    }

    /**
     * YuNet (2023mar): a fixed 640x640 BGR 0..255 input, the image scaled to fit and padded at the
     * bottom/right. Decoded the way OpenCV's FaceDetectorYN does: per-stride anchor-free boxes,
     * score = sqrt(cls * obj), then greedy NMS.
     */
    private fun runFaces(rgba: ByteArray, width: Int, height: Int): List<HeroBackdropFace> {
        val side = FaceInputSize
        val scale = side.toFloat() / max(width, height)
        val scaledWidth = (width * scale).roundToInt().coerceIn(1, side)
        val scaledHeight = (height * scale).roundToInt().coerceIn(1, side)
        val rgb = areaResample(rgba, width, height, scaledWidth, scaledHeight)
        val plane = side * side
        val input = FloatArray(3 * plane)
        for (y in 0 until scaledHeight) {
            for (x in 0 until scaledWidth) {
                val source = (y * scaledWidth + x) * 3
                val target = y * side + x
                input[target] = rgb[source + 2]
                input[plane + target] = rgb[source + 1]
                input[2 * plane + target] = rgb[source]
            }
        }
        val candidates = ArrayList<FaceCandidate>()
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), longArrayOf(1, 3, side.toLong(), side.toLong())).use { tensor ->
            faces.run(mapOf(faces.inputNames.first() to tensor)).use { result ->
                fun output(name: String): FloatBuffer = (result.get(name).get() as OnnxTensor).floatBuffer
                for (stride in FaceStrides) {
                    val columns = side / stride
                    val cls = output("cls_$stride")
                    val obj = output("obj_$stride")
                    val box = output("bbox_$stride")
                    val anchors = cls.remaining()
                    for (index in 0 until anchors) {
                        val score = sqrt(cls.get(index).coerceIn(0f, 1f) * obj.get(index).coerceIn(0f, 1f))
                        if (score < FaceScoreThreshold) continue
                        val row = index / columns
                        val column = index % columns
                        val centerX = (column + box.get(index * 4)) * stride
                        val centerY = (row + box.get(index * 4 + 1)) * stride
                        val boxWidth = exp(box.get(index * 4 + 2)) * stride
                        val boxHeight = exp(box.get(index * 4 + 3)) * stride
                        candidates += FaceCandidate(
                            score,
                            centerX - boxWidth / 2f,
                            centerY - boxHeight / 2f,
                            boxWidth,
                            boxHeight,
                        )
                    }
                }
            }
        }
        candidates.sortByDescending { it.score }
        val kept = ArrayList<FaceCandidate>()
        for (candidate in candidates) {
            if (kept.all { it.iou(candidate) <= FaceNmsThreshold }) kept += candidate
            if (kept.size == FaceTopK) break
        }
        return kept.map {
            HeroBackdropFace(
                left = it.x / scaledWidth,
                top = it.y / scaledHeight,
                right = (it.x + it.width) / scaledWidth,
                bottom = (it.y + it.height) / scaledHeight,
            )
        }
    }

    fun close() {
        runCatching { saliency.close() }
        runCatching { faces.close() }
    }

    companion object {
        private val sessionLock = ReentrantLock()
        @Volatile private var loaded: FramingModels? = null
        @Volatile private var failed = false
        @Volatile private var lastUsedAtMs = 0L
        @Volatile internal var clockMs: () -> Long = System::currentTimeMillis

        fun isLoaded(): Boolean = loaded != null

        fun modelsAvailable(): Boolean {
            sessionLock.lock()
            try {
                getLocked() ?: return false
                lastUsedAtMs = clockMs()
                return true
            } finally {
                sessionLock.unlock()
            }
        }

        fun analyze(
            rgba: ByteArray,
            width: Int,
            height: Int,
            imageAspect: Float = width.toFloat() / height,
        ): HeroBackdropFramingProfile? {
            sessionLock.lock()
            try {
                val models = getLocked() ?: return null
                return try {
                    models.analyze(rgba, width, height, imageAspect)
                } finally {
                    lastUsedAtMs = clockMs()
                }
            } finally {
                sessionLock.unlock()
            }
        }

        fun releaseIfIdle(nowMs: Long, idleMs: Long): Boolean {
            if (loaded == null) return false
            if (idleMs > 0L && nowMs - lastUsedAtMs < idleMs) return false
            if (!sessionLock.tryLock()) return false
            val toClose = try {
                val current = loaded ?: return false
                if (idleMs > 0L && nowMs - lastUsedAtMs < idleMs) return false
                loaded = null
                current
            } finally {
                sessionLock.unlock()
            }
            toClose.close()
            framingLog.i { "Released idle backdrop framing ONNX sessions" }
            return true
        }

        private fun getLocked(): FramingModels? {
            loaded?.let { return it }
            if (failed) return null
            return runCatching { load() }
                .onFailure {
                    failed = true
                    framingLog.w(it) { "Backdrop framing models unavailable; using the manual position" }
                }
                .getOrNull()
                ?.also {
                    loaded = it
                    lastUsedAtMs = clockMs()
                }
        }

        private fun load(): FramingModels {
            OnnxRuntimeNatives.install()
            val environment = OrtEnvironment.getEnvironment()
            fun session(name: String): OrtSession {
                val bytes = checkNotNull(PackagedResources.open("backdrop-framing/$name")) {
                    "Missing model resource $name"
                }.use { it.readBytes() }
                return OrtSession.SessionOptions().use { options ->
                    options.setIntraOpNumThreads(2)
                    options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    // ONNX Runtime's default CPU BFCArena + memory pattern cache retains ~550-600 MB
                    // of power-of-2 workspace chunks for u2netp + yunet forever after first use
                    // (2026-12-21: unattributedNative jumped 351 -> 982 MB after 4 runs and stayed
                    // at 914 MB after 2 Full GCs). Disabling the arena lets intermediate tensors
                    // return to the OS allocator immediately after each inference.
                    options.setCPUArenaAllocator(false)
                    options.setMemoryPatternOptimization(false)
                    environment.createSession(bytes, options)
                }
            }
            val saliency = session("u2netp.onnx")
            val faces = try {
                session("yunet.onnx")
            } catch (error: Throwable) {
                runCatching { saliency.close() }
                throw error
            }
            return FramingModels(environment, saliency, faces)
        }
    }
}

private class FaceCandidate(val score: Float, val x: Float, val y: Float, val width: Float, val height: Float) {
    fun iou(other: FaceCandidate): Float {
        val overlapWidth = (min(x + width, other.x + other.width) - max(x, other.x)).coerceAtLeast(0f)
        val overlapHeight = (min(y + height, other.y + other.height) - max(y, other.y)).coerceAtLeast(0f)
        val overlap = overlapWidth * overlapHeight
        return overlap / (width * height + other.width * other.height - overlap)
    }
}

/**
 * Area-averaging resample of RGBA bytes to packed RGB floats (0..255), alpha dropped.
 *
 * Exact box coverage, fractional at the edges — the same filter the framing was tuned with.
 * Bilinear sampling moved some crops by half the range on the bench, so this is not cosmetic.
 */
internal fun areaResample(rgba: ByteArray, width: Int, height: Int, targetWidth: Int, targetHeight: Int): FloatArray {
    val out = FloatArray(targetWidth * targetHeight * 3)
    if (width == targetWidth && height == targetHeight) {
        for (pixel in 0 until width * height) {
            val src = pixel * 4
            val dst = pixel * 3
            out[dst] = (rgba[src].toInt() and 0xFF).toFloat()
            out[dst + 1] = (rgba[src + 1].toInt() and 0xFF).toFloat()
            out[dst + 2] = (rgba[src + 2].toInt() and 0xFF).toFloat()
        }
        return out
    }
    val horizontal = AreaWeights(width, targetWidth)
    val vertical = AreaWeights(height, targetHeight)
    // Fused horizontal + vertical pass using one reusable row buffer (targetWidth * 3 floats, ~7 KB)
    // instead of a full targetWidth * height * 3 intermediate array (up to ~14.5 MB in Old Gen).
    val rowBuf = FloatArray(targetWidth * 3)
    var cachedSrcY = -1
    for (y in 0 until targetHeight) {
        val targetRow = y * targetWidth * 3
        for (tap in vertical.start[y] until vertical.start[y + 1]) {
            val srcY = vertical.index[tap]
            if (srcY != cachedSrcY) {
                val sourceRow = srcY * width * 4
                for (x in 0 until targetWidth) {
                    var red = 0f
                    var green = 0f
                    var blue = 0f
                    for (hTap in horizontal.start[x] until horizontal.start[x + 1]) {
                        val source = sourceRow + horizontal.index[hTap] * 4
                        val weight = horizontal.weight[hTap]
                        red += (rgba[source].toInt() and 0xFF) * weight
                        green += (rgba[source + 1].toInt() and 0xFF) * weight
                        blue += (rgba[source + 2].toInt() and 0xFF) * weight
                    }
                    rowBuf[x * 3] = red
                    rowBuf[x * 3 + 1] = green
                    rowBuf[x * 3 + 2] = blue
                }
                cachedSrcY = srcY
            }
            val weight = vertical.weight[tap]
            for (i in 0 until targetWidth * 3) out[targetRow + i] += rowBuf[i] * weight
        }
    }
    return out
}

/** Per target pixel, the source pixels it covers and by how much (weights sum to 1). */
private class AreaWeights(sourceSize: Int, targetSize: Int) {
    val start = IntArray(targetSize + 1)
    val index: IntArray
    val weight: FloatArray

    init {
        val ratio = sourceSize.toDouble() / targetSize
        val indices = ArrayList<Int>()
        val weights = ArrayList<Float>()
        for (target in 0 until targetSize) {
            start[target] = indices.size
            val from = target * ratio
            val to = (target + 1) * ratio
            var source = floor(from).toInt()
            while (source < to && source < sourceSize) {
                val covered = min(to, source + 1.0) - max(from, source.toDouble())
                if (covered > 0) {
                    indices += source
                    weights += (covered / ratio).toFloat()
                }
                source++
            }
        }
        start[targetSize] = indices.size
        index = indices.toIntArray()
        weight = weights.toFloatArray()
    }
}

/**
 * ONNX Runtime's own loader extracts its DLLs to a fresh temp directory every launch and, on
 * Windows, cannot delete them while loaded — so each session would strand ~17MB in %TEMP%.
 * Extract them once into the app data directory instead and point the loader there.
 */
internal object OnnxRuntimeNatives {
    // Keep in step with the onnxruntime dependency in composeApp/build.gradle.kts.
    private const val Version = "1.31.0"
    private const val NativePathProperty = "onnxruntime.native.path"
    private val libraries = listOf("onnxruntime.dll", "onnxruntime4j_jni.dll", "onnxruntime_providers_shared.dll")

    fun install() {
        // An explicit location (a developer's, or a test's) wins.
        if (System.getProperty(NativePathProperty) != null) return
        // Packaged native builds unpack onnxruntime's win-x64 DLLs to <install>/app/onnxruntime
        // so the 16.5 MB native library doesn't sit uncompressed inside Nuvio.exe's image heap.
        val packagedDir = System.getProperty("java.home")
            ?.takeIf { it.isNotBlank() }
            ?.let { Path.of(it).parent?.resolve("app")?.resolve("onnxruntime") }
            ?.takeIf { dir -> libraries.all { lib -> dir.resolve(lib).exists() } }
        if (packagedDir != null) {
            System.setProperty(NativePathProperty, packagedDir.toAbsolutePath().toString())
            preloadBundledCppRuntime()
            return
        }
        val directory = DesktopStorage.rootDir.resolve("native").resolve("onnxruntime-$Version")
        Files.createDirectories(directory)
        for (library in libraries) {
            val target = directory.resolve(library)
            val resource = "/ai/onnxruntime/native/win-x64/$library"
            if (target.exists() && target.fileSize() > 0) continue
            val stream = OnnxRuntimeNatives::class.java.getResourceAsStream(resource) ?: continue
            val partial = directory.resolve("$library.part")
            stream.use { input -> partial.outputStream().use { input.copyTo(it) } }
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
        System.setProperty(NativePathProperty, directory.toAbsolutePath().toString())
        preloadBundledCppRuntime()
    }

    /**
     * onnxruntime.dll imports the MSVC C++ runtime, and Windows doesn't look beside the bundled
     * Java runtime for it. Loading the copies that runtime ships by full path makes them resolve
     * by name. MSVCP140_1.dll isn't among them and comes from the system's VC++ redistributable;
     * without it the models fail to load and framing falls back to the manual position.
     */
    private fun preloadBundledCppRuntime() {
        val runtimeBin = Path.of(System.getProperty("java.home")).resolve("bin")
        for (library in listOf("vcruntime140.dll", "vcruntime140_1.dll", "msvcp140.dll", "msvcp140_1.dll")) {
            val file = runtimeBin.resolve(library)
            if (file.exists()) runCatching { System.load(file.toAbsolutePath().toString()) }
        }
    }
}

/**
 * Profiles on disk, one small file per artwork url, so a backdrop is analysed once rather than
 * once per launch. The format is versioned; a file from another version is a miss.
 */
private object FramingDiskCache {
    private const val Magic = 0x4E424652 // "NBFR"
    private const val FormatVersion = 1
    private const val MaxFiles = 4000

    private val directory: Path by lazy {
        DesktopStorage.rootDir.resolve("cache").resolve("backdrop-framing").also { Files.createDirectories(it) }
    }

    fun read(key: String): HeroBackdropFramingProfile? = runCatching {
        val file = directory.resolve(fileName(key))
        if (!file.exists()) return null
        DataInputStream(file.inputStream().buffered()).use { input ->
            if (input.readInt() != Magic || input.readInt() != FormatVersion) return null
            val aspect = input.readFloat()
            val rows = input.readInt()
            if (rows !in 1..4096) return null
            val mass = FloatArray(rows) { input.readFloat() }
            val cut = FloatArray(rows) { input.readFloat() }
            val faceCount = input.readInt()
            if (faceCount !in 0..FaceTopK) return null
            val faces = List(faceCount) {
                HeroBackdropFace(input.readFloat(), input.readFloat(), input.readFloat(), input.readFloat())
            }
            HeroBackdropFramingProfile(aspect, mass, cut, faces)
        }
    }.onFailure { framingLog.d { "Unreadable framing cache entry: ${it.message}" } }.getOrNull()

    fun write(key: String, profile: HeroBackdropFramingProfile) {
        runCatching {
            val file = directory.resolve(fileName(key))
            val partial = directory.resolve("${fileName(key)}.part")
            DataOutputStream(partial.outputStream().buffered()).use { output ->
                output.writeInt(Magic)
                output.writeInt(FormatVersion)
                output.writeFloat(profile.imageAspect)
                output.writeInt(profile.subjectMass.size)
                profile.subjectMass.forEach(output::writeFloat)
                profile.edgeCut.forEach(output::writeFloat)
                output.writeInt(profile.faces.size)
                profile.faces.forEach {
                    output.writeFloat(it.left)
                    output.writeFloat(it.top)
                    output.writeFloat(it.right)
                    output.writeFloat(it.bottom)
                }
            }
            Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            pruneOccasionally()
        }.onFailure { framingLog.d { "Could not store framing profile: ${it.message}" } }
    }

    private var writesSincePrune = 0

    /** ~1.3KB a file; past [MaxFiles] the least recently written quarter goes. */
    private fun pruneOccasionally() {
        if (++writesSincePrune < 200) return
        writesSincePrune = 0
        val files = directory.toFile().listFiles { file -> file.name.endsWith(".bin") } ?: return
        if (files.size <= MaxFiles) return
        files.sortedBy { it.lastModified() }.take(files.size - MaxFiles * 3 / 4).forEach { it.delete() }
    }

    private fun fileName(key: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        return digest.joinToString("") { "%02x".format(it) } + ".bin"
    }
}

private const val SaliencySize = 320
private const val ProfileRows = 160
private const val FaceInputSize = 640
private val FaceStrides = intArrayOf(8, 16, 32)
private const val FaceScoreThreshold = 0.7f
private const val FaceNmsThreshold = 0.3f
private const val FaceTopK = 50
private val ImageNetMean = floatArrayOf(0.485f, 0.456f, 0.406f)
private val ImageNetStd = floatArrayOf(0.229f, 0.224f, 0.225f)
