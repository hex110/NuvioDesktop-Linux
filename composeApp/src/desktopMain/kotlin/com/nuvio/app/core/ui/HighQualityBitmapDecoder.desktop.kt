package com.nuvio.app.core.ui

import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.maxBitmapSize
import coil3.size.Dimension
import coil3.size.Precision
import kotlinx.coroutines.ensureActive
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.EncodedOrigin
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Image as SkiaImage
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt
import okio.FileSystem
import java.nio.file.Files

/**
 * Decodes still images, reducing them properly on the way rather than leaving that to the draw path.
 *
 * Coil's own non-Android decoder decodes at full resolution and then reduces to the requested size
 * with `SamplingMode.DEFAULT`, which is `FilterMipmap(NEAREST, NONE)` — nearest-neighbour. Past
 * about 2x minification a single-pass filter discards most of the source, which is why
 * [ScaledBitmapPainter] used to re-reduce every image from a deliberately oversized 1536 px request,
 * with repeated box-halving and a cubic, inside `onDraw`.
 *
 * This moves that reduction to where it belongs — the decode dispatcher — and removes the
 * nearest-neighbour step entirely, so a large source is no longer aliased before the careful pass
 * ever sees it. Requests are now sized from the destination, so what lands in Coil's memory cache is
 * already card-sized; the small headroom left on top covers focus enlargement. [ScaledBitmapPainter]
 * survives only as a fallback for fetchers that return their own oversized `BitmapImage`.
 */
internal class HighQualityBitmapDecoder(
    private val source: ImageSource,
    private val options: Options,
) : Decoder {

    override suspend fun decode(): DecodeResult {
        // Abort early if the row scrolled off-screen while queued for a decode slot.
        coroutineContext.ensureActive()
        val bytes = source.readAllBytes()
        coroutineContext.ensureActive()

        // Fast path for non-rotated JPEGs that need reduction: decode directly via libjpeg-turbo
        // DCT k/8 scaling without duplicating `bytes` through `SkiaImage.makeFromEncoded` or
        // materializing a full-resolution RGBA bitmap first (e.g. a 2000x3000 24 MB poster decodes
        // straight to 750x1125 = 3.3 MB before Lanczos).
        val jpegFast = tryDecodeJpegEighthsFast(bytes, options)
        if (jpegFast != null) {
            return finishDecode(
                bitmap = jpegFast.bitmap,
                sourceWidth = jpegFast.sourceWidth,
                sourceHeight = jpegFast.sourceHeight,
            )
        }

        coroutineContext.ensureActive()
        val encoded = SkiaImage.makeFromEncoded(bytes)
        try {
            val multiplier = reductionMultiplier(encoded.width, encoded.height, options)
            // Rounded, not truncated: 500 * (414 / 500.0) can come out a hair under 414, and one
            // pixel short of the slot turns the draw's 1:1 blit back into a resample.
            val targetWidth = (encoded.width * multiplier).roundToInt().coerceAtLeast(1)
            val targetHeight = (encoded.height * multiplier).roundToInt().coerceAtLeast(1)

            val nothingToReduce = targetWidth >= encoded.width && targetHeight >= encoded.height
            val maxHeroWidth = ImageCacheSettingsRepository.settings.value.backdropResolution.maxWidthPx
            // Backdrop Resolution governs hero backdrops only; truly unsized (Size.ORIGINAL) decodes
            // above UnsizedMaxDecodePx must also honor their cap instead of staying at source size.
            val unsizedCapped = !options.hasDesktopArtworkDestinationSize() &&
                maxOf(encoded.width, encoded.height) > UnsizedMaxDecodePx &&
                (targetWidth < encoded.width || targetHeight < encoded.height)
            val cappedBelowSource = unsizedCapped ||
                (maxHeroWidth != null && options.size.isHeroArtworkSize() &&
                    encoded.width > maxHeroWidth && targetWidth < encoded.width)
            val keepSourceSize = nothingToReduce ||
                (!cappedBelowSource && keepsSourceSizeForGpu(encoded.width, encoded.height, targetWidth, targetHeight))
            coroutineContext.ensureActive()
            val bitmap = if (keepSourceSize) {
                // Nothing to reduce, or a hero the GPU scales at draw. Rasterise exactly as Coil
                // would, so the common case (a source already smaller than the request) stays
                // identical to what shipped before.
                encoded.rasterize(encoded.width, encoded.height, SamplingMode.DEFAULT)
            } else {
                encoded.reduceHighQuality(targetWidth, targetHeight)
            }
            return finishDecode(
                bitmap = bitmap,
                sourceWidth = encoded.width,
                sourceHeight = encoded.height,
            )
        } finally {
            encoded.close()
        }
    }

    private fun finishDecode(bitmap: Bitmap, sourceWidth: Int, sourceHeight: Int): DecodeResult {
        bitmap.setImmutable()
        if (options.extras[ManagedBitmapExtra] == true) {
            ManagedBitmapPool.register(bitmap)
        }
        DesktopArtworkTelemetry.recordDecode(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            outWidth = bitmap.width,
            outHeight = bitmap.height,
            destinationSized = options.hasDesktopArtworkDestinationSize(),
            sourceKey = options.diskCacheKey,
            requested = "${options.size.width}x${options.size.height}",
        )
        DesktopArtworkTelemetry.maybeLogSummary()
        // Unsampled lets Coil serve a full-size bitmap to a request of any size. Anything smaller
        // than its source is sampled, and Coil serves it only to requests it still covers.
        val sampled = bitmap.width < sourceWidth || bitmap.height < sourceHeight
        return DecodeResult(image = bitmap.asImage(), isSampled = sampled)
    }

    private class JpegFastResult(val bitmap: Bitmap, val sourceWidth: Int, val sourceHeight: Int)

    private suspend fun tryDecodeJpegEighthsFast(bytes: ByteArray, options: Options): JpegFastResult? {
        if (!looksLikeJpeg(bytes)) return null
        var srcWidth = 0
        var srcHeight = 0
        var targetWidth = 0
        var targetHeight = 0
        val scaled: Bitmap = runCatching {
            Data.makeFromBytes(bytes).use { data ->
                Codec.makeFromData(data).use { codec ->
                    if (codec.encodedImageFormat != EncodedImageFormat.JPEG) return null
                    if (codec.encodedOrigin != EncodedOrigin.TOP_LEFT) return null
                    srcWidth = codec.width
                    srcHeight = codec.height
                    val multiplier = reductionMultiplier(srcWidth, srcHeight, options)
                    targetWidth = (srcWidth * multiplier).roundToInt().coerceAtLeast(1)
                    targetHeight = (srcHeight * multiplier).roundToInt().coerceAtLeast(1)
                    if (targetWidth >= srcWidth && targetHeight >= srcHeight) return null
                    val k = jpegDecodeScaleForTarget(srcWidth, srcHeight, targetWidth, targetHeight)
                    if (k == 8) return null
                    val bitmap = Bitmap()
                    bitmap.allocN32Pixels((srcWidth * k + 7) / 8, (srcHeight * k + 7) / 8)
                    try {
                        codec.readPixels(bitmap)
                    } catch (error: Throwable) {
                        bitmap.close()
                        throw error
                    }
                    bitmap
                }
            }
        }.getOrNull() ?: return null

        val maxHeroWidth = ImageCacheSettingsRepository.settings.value.backdropResolution.maxWidthPx
        val unsizedCapped = !options.hasDesktopArtworkDestinationSize() &&
            maxOf(scaled.width, scaled.height) > UnsizedMaxDecodePx &&
            (targetWidth < scaled.width || targetHeight < scaled.height)
        val cappedBelowScaled = unsizedCapped ||
            (maxHeroWidth != null && options.size.isHeroArtworkSize() &&
                scaled.width > maxHeroWidth && targetWidth < scaled.width)
        val finalBitmap = try {
            coroutineContext.ensureActive()
            when {
                scaled.width == targetWidth && scaled.height == targetHeight -> scaled
                !cappedBelowScaled && keepsSourceSizeForGpu(scaled.width, scaled.height, targetWidth, targetHeight) -> scaled
                scaled.width < targetWidth * HalveWhileRatioAtLeast * 2 &&
                    scaled.height < targetHeight * HalveWhileRatioAtLeast * 2 -> {
                    // DCT k/8 already reduced into the 1.5x-4x Lanczos sweet spot: resample
                    // directly from the native pixels without wrapping in an extra SkiaImage copy.
                    scaled.use { it.lanczosResampleTo(targetWidth, targetHeight) }
                }
                else -> {
                    // Only a huge source (e.g. 9504 px -> small card) where 1/8 is still >= 4x
                    // target needs box-halving before Lanczos.
                    scaled.use {
                        SkiaImage.makeFromBitmap(it).use { image ->
                            image.reduceHighQuality(targetWidth, targetHeight)
                        }
                    }
                }
            }
        } catch (error: Throwable) {
            if (!scaled.isClosed) scaled.close()
            throw error
        }
        return JpegFastResult(bitmap = finalBitmap, sourceWidth = srcWidth, sourceHeight = srcHeight)
    }

    /**
     * How far to reduce, following Coil's own rules so this cannot disagree with the rest of the
     * pipeline about what a request asked for.
     *
     * An [Dimension.Undefined] axis means "whatever the source is", which is what
     * `DecodeUtils.computeDstSize` does with it; its own return type is internal, so the two
     * dimensions are unpacked here instead. [Precision.INEXACT] is what
     * `AsyncImagePainter` sets whenever a caller has not chosen, and it is the clamp that stops a
     * small source being blown up to fill a large request.
     */
    private fun reductionMultiplier(srcWidth: Int, srcHeight: Int, options: Options): Double {
        val rawWidth = (options.size.width as? Dimension.Pixels)?.px
        val rawHeight = (options.size.height as? Dimension.Pixels)?.px
        // Cap truly unsized (Size.ORIGINAL) decodes to 1920 px on the longest side so a stray
        // unsized 4K backdrop never lands as a 31 MB RGBA bitmap in RAM.
        val (dstWidth, dstHeight) = if (rawWidth == null && rawHeight == null && maxOf(srcWidth, srcHeight) > UnsizedMaxDecodePx) {
            val scale = UnsizedMaxDecodePx.toDouble() / maxOf(srcWidth, srcHeight)
            (srcWidth * scale).roundToInt().coerceAtLeast(1) to (srcHeight * scale).roundToInt().coerceAtLeast(1)
        } else {
            (rawWidth ?: srcWidth) to (rawHeight ?: srcHeight)
        }
        val multiplier = DecodeUtils.computeSizeMultiplier(
            srcWidth = srcWidth,
            srcHeight = srcHeight,
            dstWidth = dstWidth,
            dstHeight = dstHeight,
            scale = options.scale,
            maxSize = options.maxBitmapSize,
        )
        return if (options.precision == Precision.INEXACT) multiplier.coerceAtMost(1.0) else multiplier
    }

    class Factory : Decoder.Factory {
        /**
         * Accepts anything that reaches it, which is everything the SVG and animated factories
         * declined — so exactly the set Coil's own still-image decoder would have taken. A source it
         * cannot decode fails here the same way it would have failed there, since both go through
         * `Image.makeFromEncoded`.
         */
        override fun create(
            result: SourceFetchResult,
            options: Options,
            imageLoader: ImageLoader,
        ): Decoder = HighQualityBitmapDecoder(result.source, options)
    }
}

// Halving is an exact 2x2 box average but a slightly soft pre-filter, while the Lanczos pass costs
// taps in proportion to the ratio it reduces by. Halving while at least 2x of the target remains
// leaves Lanczos a 2-4x step: simulated at 97% of a straight Lanczos from source, and it keeps a
// 2000px poster into a 4K TV Mode card at ~30 ms (decode thread) instead of ~65 ms for the full kernel.
private const val UnsizedMaxDecodePx = 1920
private const val HalveWhileRatioAtLeast = 2

/**
 * Hero-size artwork that would shrink by under 2x (a 3840 px TMDB original into a 3264 px hero slot)
 * is kept at source size and scaled by the GPU at draw, where bilinear under 2x reads every texel.
 *
 * Measured per 4K backdrop (2026-10-16): JPEG decode ~140 ms, plus the Kotlin Lanczos pass 300–560
 * ms on the native build (with ~170 MB of arrays, which forced stop-the-world GCs while scrolling) or
 * Skia's CPU Catmull-Rom ~126 ms. Skipping the CPU resize leaves the decode alone. The cost is ~9 MB
 * more per cached hero (33 MB vs 24 MB). Posters keep the CPU reduction, since they shrink further and
 * are cheap. Hero-size means a target of ~2 MP, the same line as
 * [DesktopArtworkMemoryCache.LargeEntryBytes].
 */
internal fun keepsSourceSizeForGpu(srcWidth: Int, srcHeight: Int, targetWidth: Int, targetHeight: Int): Boolean =
    srcWidth < targetWidth * 2 && srcHeight < targetHeight * 2 &&
        targetWidth.toLong() * targetHeight >= GpuScaledMinTargetPixels

internal const val GpuScaledMinTargetPixels = 2_000_000L

/**
 * The encoded bytes in one exact-size array. A disk-cache hit is read straight from its file:
 * through okio it was read into a chain of 8 KB segments and then copied out, so every decode
 * allocated its file size twice (11% of all allocation while scrolling Home, JFR 2026-10-16).
 */
private fun ImageSource.readAllBytes(): ByteArray {
    val path = if (fileSystem == FileSystem.SYSTEM) fileOrNull() else null
    if (path != null) {
        runCatching { return Files.readAllBytes(path.toNioPath()) }
    }
    return source().readByteArray()
}

/**
 * The smallest k/8 JPEG decode scale whose output still covers the target on both axes, or 8 when
 * nothing smaller does. libjpeg-turbo sizes a k/8 decode as ceil(size * k / 8).
 */
internal fun jpegEighthsScale(srcWidth: Int, srcHeight: Int, targetWidth: Int, targetHeight: Int): Int =
    (1..8).first { k ->
        (srcWidth * k + 7) / 8 >= targetWidth && (srcHeight * k + 7) / 8 >= targetHeight
    }

/**
 * Picks the libjpeg-turbo DCT k/8 decode scale for any JPEG being reduced:
 * - Hero-size targets (>= 2 MP, GPU-scaled): smallest k/8 covering the target slot directly.
 * - Poster/card targets (< 2 MP, CPU Lanczos-resampled): smallest k/8 leaving at least 1.5x
 *   oversampling on both axes so Lanczos keeps full Nyquist sharpness while avoiding full-res
 *   2000x3000 (24 MB) intermediate RGBA allocations during fast scrolling.
 */
internal fun jpegDecodeScaleForTarget(srcWidth: Int, srcHeight: Int, targetWidth: Int, targetHeight: Int): Int {
    if (targetWidth.toLong() * targetHeight >= GpuScaledMinTargetPixels) {
        return jpegEighthsScale(srcWidth, srcHeight, targetWidth, targetHeight)
    }
    val minPreWidth = ((targetWidth * 3L + 1L) / 2L).coerceAtMost(srcWidth.toLong()).toInt()
    val minPreHeight = ((targetHeight * 3L + 1L) / 2L).coerceAtMost(srcHeight.toLong()).toInt()
    return jpegEighthsScale(srcWidth, srcHeight, minPreWidth, minPreHeight)
}

private fun looksLikeJpeg(bytes: ByteArray): Boolean =
    bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()

/**
 * Box-halves while the source is still several times the target, then one area-correct Lanczos pass.
 *
 * This used to halve until under 2x and finish with a Mitchell cubic. Skia's cubic reads a fixed 4x4
 * neighbourhood, so it only works under 2x, and Mitchell's blur (b = 1/3) is how it avoids aliasing
 * there: simulated on posters it reached ~80% of ideal sharpness. [lanczosResampleTo] widens its
 * kernel with the ratio and reaches ~98%.
 */
internal fun SkiaImage.reduceHighQuality(targetWidth: Int, targetHeight: Int): Bitmap {
    var intermediate: Bitmap? = null
    try {
        var currentWidth = width
        var currentHeight = height
        while (true) {
            val halfWidth = currentWidth / 2
            val halfHeight = currentHeight / 2
            if (halfWidth < targetWidth * HalveWhileRatioAtLeast ||
                halfHeight < targetHeight * HalveWhileRatioAtLeast
            ) break
            val halved = intermediate
                ?.resampleTo(halfWidth, halfHeight, BoxHalvingSampling)
                ?: rasterize(halfWidth, halfHeight, BoxHalvingSampling)
            intermediate?.close()
            intermediate = halved
            currentWidth = halfWidth
            currentHeight = halfHeight
        }

        val source = intermediate ?: rasterize(width, height, SamplingMode.DEFAULT)
        intermediate = source
        if (currentWidth == targetWidth && currentHeight == targetHeight) {
            // Already there; ownership of the bitmap transfers to the caller.
            intermediate = null
            return source
        }
        return source.lanczosResampleTo(targetWidth, targetHeight)
    } finally {
        intermediate?.close()
    }
}

private fun SkiaImage.rasterize(width: Int, height: Int, sampling: SamplingMode): Bitmap {
    val target = Bitmap()
    target.allocN32Pixels(width, height)
    scalePixels(target.peekPixels()!!, sampling, false)
    return target
}

private fun Bitmap.resampleTo(width: Int, height: Int, sampling: SamplingMode): Bitmap {
    val image = SkiaImage.makeFromBitmap(this)
    return try {
        image.rasterize(width, height, sampling)
    } finally {
        image.close()
    }
}
