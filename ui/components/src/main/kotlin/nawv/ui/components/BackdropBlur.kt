package nawv.ui.components

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Holds a blurred, downsampled snapshot of the live backdrop behind the floating bar.
 */
internal data class BlurredBackdropFrame(
    val bitmap: ImageBitmap,
    val padPx: Float
)

/**
 * Cross-version (API 24+) real-time backdrop blur engine.
 *
 * Renders the live background [GraphicsLayer] region behind the bar into a small
 * downsampled strip and runs a fast separable 3-pass sliding-window box blur
 * (Gaussian approximation) off the main thread. Works identically on every Android
 * version with no API-level blur gating and zero third-party dependencies.
 */
internal class CrossVersionBackdropBlurEngine(
    private val downsampleFactor: Int = 6
) {
    private var srcPixels = IntArray(0)
    private var tmpPixels = IntArray(0)
    private var outPixels = IntArray(0)
    private var buffer0: Bitmap? = null
    private var buffer1: Bitmap? = null
    private var writeToFirst = true
    private var lastChecksum = Long.MIN_VALUE

    suspend fun captureAndBlur(
        sampleLayer: GraphicsLayer,
        backdropLayer: GraphicsLayer,
        barOffset: Offset,
        pillWidthPx: Float,
        pillHeightPx: Float,
        blurRadiusPx: Float,
        density: Density,
        layoutDirection: LayoutDirection
    ): BlurredBackdropFrame? {
        if (pillWidthPx <= 1f || pillHeightPx <= 1f) return null
        if (backdropLayer.size.width <= 0 || backdropLayer.size.height <= 0) return null

        val padPx = blurRadiusPx.coerceAtLeast(8f)
        val regionW = pillWidthPx + padPx * 2f
        val regionH = pillHeightPx + padPx * 2f
        val sampleW = (regionW / downsampleFactor).roundToInt().coerceIn(4, 384)
        val sampleH = (regionH / downsampleFactor).roundToInt().coerceIn(4, 192)
        val scaleX = sampleW / regionW
        val scaleY = sampleH / regionH

        val captured = runCatching {
            sampleLayer.record(
                density = density,
                layoutDirection = layoutDirection,
                size = IntSize(sampleW, sampleH)
            ) {
                scale(scaleX = scaleX, scaleY = scaleY, pivot = Offset.Zero) {
                    translate(
                        left = -(barOffset.x - padPx),
                        top = -(barOffset.y - padPx)
                    ) {
                        drawLayer(backdropLayer)
                    }
                }
            }
            sampleLayer.toImageBitmap()
        }.getOrNull() ?: return null

        val boxRadius = (blurRadiusPx * scaleX * 0.58f).roundToInt().coerceIn(2, 10)

        return withContext(Dispatchers.Default) {
            val rawBmp = captured.asAndroidBitmap()
            val needsCopy = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                rawBmp.config == Bitmap.Config.HARDWARE
            val readableBmp = if (needsCopy) {
                rawBmp.copy(Bitmap.Config.ARGB_8888, false) ?: return@withContext null
            } else {
                rawBmp
            }

            try {
                val w = readableBmp.width
                val h = readableBmp.height
                val pixelCount = w * h
                if (w < 2 || h < 2 || pixelCount <= 0) return@withContext null

                ensureBuffers(pixelCount)
                readableBmp.getPixels(srcPixels, 0, w, 0, 0, w, h)

                val checksum = computeSampleChecksum(srcPixels, w, h, padPx, boxRadius)
                if (checksum == lastChecksum) {
                    return@withContext null
                }
                lastChecksum = checksum

                // Three separable box blur passes closely approximate a true Gaussian blur.
                boxBlurHorizontal(srcPixels, tmpPixels, w, h, boxRadius)
                boxBlurVertical(tmpPixels, outPixels, w, h, boxRadius)
                boxBlurHorizontal(outPixels, tmpPixels, w, h, boxRadius)
                boxBlurVertical(tmpPixels, outPixels, w, h, boxRadius)
                boxBlurHorizontal(outPixels, tmpPixels, w, h, boxRadius)
                boxBlurVertical(tmpPixels, outPixels, w, h, boxRadius)

                val target = acquireBackBuffer(w, h)
                target.setPixels(outPixels, 0, w, 0, 0, w, h)
                BlurredBackdropFrame(
                    bitmap = target.asImageBitmap(),
                    padPx = padPx
                )
            } finally {
                if (needsCopy && readableBmp !== rawBmp) {
                    readableBmp.recycle()
                }
            }
        }
    }

    private fun ensureBuffers(pixelCount: Int) {
        if (srcPixels.size < pixelCount) {
            srcPixels = IntArray(pixelCount)
            tmpPixels = IntArray(pixelCount)
            outPixels = IntArray(pixelCount)
        }
    }

    private fun acquireBackBuffer(width: Int, height: Int): Bitmap {
        val current = if (writeToFirst) buffer0 else buffer1
        val reusable = if (current != null && !current.isRecycled &&
            current.width == width && current.height == height
        ) {
            current
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }
        if (writeToFirst) {
            buffer0 = reusable
        } else {
            buffer1 = reusable
        }
        writeToFirst = !writeToFirst
        return reusable
    }

    private fun computeSampleChecksum(
        pixels: IntArray,
        width: Int,
        height: Int,
        padPx: Float,
        radius: Int
    ): Long {
        var hash = -3750763034362895579L // FNV-1a offset basis
        hash = (hash xor width.toLong()) * 1099511628211L
        hash = (hash xor height.toLong()) * 1099511628211L
        hash = (hash xor padPx.toRawBits().toLong()) * 1099511628211L
        hash = (hash xor radius.toLong()) * 1099511628211L
        val count = width * height
        val stride = (count / 640).coerceAtLeast(1)
        var i = 0
        while (i < count) {
            hash = (hash xor pixels[i].toLong()) * 1099511628211L
            i += stride
        }
        return hash
    }
}

private fun boxBlurHorizontal(
    src: IntArray,
    dst: IntArray,
    width: Int,
    height: Int,
    radius: Int
) {
    val div = radius * 2 + 1
    val maxX = width - 1
    for (y in 0 until height) {
        val rowOffset = y * width
        var aSum = 0
        var rSum = 0
        var gSum = 0
        var bSum = 0
        for (k in -radius..radius) {
            val px = src[rowOffset + k.coerceIn(0, maxX)]
            aSum += (px ushr 24) and 0xFF
            rSum += (px ushr 16) and 0xFF
            gSum += (px ushr 8) and 0xFF
            bSum += px and 0xFF
        }
        for (x in 0 until width) {
            dst[rowOffset + x] =
                ((aSum / div) shl 24) or
                    ((rSum / div) shl 16) or
                    ((gSum / div) shl 8) or
                    (bSum / div)

            val outPx = src[rowOffset + (x - radius).coerceIn(0, maxX)]
            val inPx = src[rowOffset + (x + radius + 1).coerceIn(0, maxX)]
            aSum += ((inPx ushr 24) and 0xFF) - ((outPx ushr 24) and 0xFF)
            rSum += ((inPx ushr 16) and 0xFF) - ((outPx ushr 16) and 0xFF)
            gSum += ((inPx ushr 8) and 0xFF) - ((outPx ushr 8) and 0xFF)
            bSum += (inPx and 0xFF) - (outPx and 0xFF)
        }
    }
}

private fun boxBlurVertical(
    src: IntArray,
    dst: IntArray,
    width: Int,
    height: Int,
    radius: Int
) {
    val div = radius * 2 + 1
    val maxY = height - 1
    for (x in 0 until width) {
        var aSum = 0
        var rSum = 0
        var gSum = 0
        var bSum = 0
        for (k in -radius..radius) {
            val px = src[k.coerceIn(0, maxY) * width + x]
            aSum += (px ushr 24) and 0xFF
            rSum += (px ushr 16) and 0xFF
            gSum += (px ushr 8) and 0xFF
            bSum += px and 0xFF
        }
        for (y in 0 until height) {
            dst[y * width + x] =
                ((aSum / div) shl 24) or
                    ((rSum / div) shl 16) or
                    ((gSum / div) shl 8) or
                    (bSum / div)

            val outPx = src[(y - radius).coerceIn(0, maxY) * width + x]
            val inPx = src[(y + radius + 1).coerceIn(0, maxY) * width + x]
            aSum += ((inPx ushr 24) and 0xFF) - ((outPx ushr 24) and 0xFF)
            rSum += ((inPx ushr 16) and 0xFF) - ((outPx ushr 16) and 0xFF)
            gSum += ((inPx ushr 8) and 0xFF) - ((outPx ushr 8) and 0xFF)
            bSum += (inPx and 0xFF) - (outPx and 0xFF)
        }
    }
}
