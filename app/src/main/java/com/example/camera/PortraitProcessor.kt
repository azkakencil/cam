package com.example.camera

import android.content.Context
import android.graphics.Bitmap
import com.example.media.StillImageProcessor
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Applies optical-style background bokeh for Portrait mode using ML Kit Selfie Segmentation
 * with joint-bilateral luminance-guided mask refinement and smooth 2-pass bokeh blur.
 * The segmented foreground remains 100% unblurred at native resolution.
 */
@Singleton
class PortraitProcessor @Inject constructor(
  @ApplicationContext private val context: Context,
) {
  private val segmenter by lazy {
    val options = SelfieSegmenterOptions.Builder()
      .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
      .build()
    Segmentation.getClient(options)
  }

  private data class RawConfidenceMask(
    val width: Int,
    val height: Int,
    val confidences: FloatArray,
  )

  suspend fun applyPortraitBokeh(source: Bitmap): Bitmap = coroutineScope {
    val rawMask = extractSubjectMask(source) ?: return@coroutineScope source
    val w = source.width
    val h = source.height
    val total = w * h

    // 1. Gradual 2x step-down to 0.25x and smooth 2-pass separable bokeh blur for background
    val bgW = (w / 4).coerceAtLeast(16)
    val bgH = (h / 4).coerceAtLeast(16)
    val downscaled = StillImageProcessor.downscaleStepwise(source, bgW, bgH)
    val blurredSmall = boxGaussianBlur2Pass(downscaled, radius = 6)
    if (downscaled !== source) downscaled.recycle()

    val srcPixels = IntArray(total)
    source.getPixels(srcPixels, 0, w, 0, 0, w, h)

    val smallW = blurredSmall.width
    val smallH = blurredSmall.height
    val smallBgPixels = IntArray(smallW * smallH)
    blurredSmall.getPixels(smallBgPixels, 0, smallW, 0, 0, smallW, smallH)
    if (blurredSmall !== source) blurredSmall.recycle()

    val outPixels = IntArray(total)
    val workers = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
    val rowsPerWorker = max(1, (h + workers - 1) / workers)

    // 2. Joint-bilateral luminance-guided alpha refinement + direct composite:
    // keeps foreground unblurred pixels 100% sharp along hair & facial edges.
    (0 until workers).map { workerIdx ->
      val startY = workerIdx * rowsPerWorker
      val endY = min(h, startY + rowsPerWorker)
      async(Dispatchers.Default) {
        if (startY >= endY) return@async
        val scaleX = rawMask.width.toFloat() / w.toFloat()
        val scaleY = rawMask.height.toFloat() / h.toFloat()
        val bgScaleX = (smallW - 1).toFloat() / max(1, w - 1).toFloat()
        val bgScaleY = (smallH - 1).toFloat() / max(1, h - 1).toFloat()

        for (y in startY until endY) {
          val rowOffset = y * w
          val my = (y + 0.5f) * scaleY - 0.5f
          val fyBg = y * bgScaleY

          for (x in 0 until w) {
            val idx = rowOffset + x
            val fgColor = srcPixels[idx]
            val cLuma = quickLuma(fgColor)

            // 5-tap joint-bilateral mask sample guided by source luminance similarity
            val mx = (x + 0.5f) * scaleX - 0.5f
            val baseConf = sampleMaskBilinear(rawMask, mx, my)
            var weightSum = 1.0f
            var confSum = baseConf

            val stepPx = 3
            val offsets = intArrayOf(-stepPx, stepPx)
            for (dy in offsets) {
              val sy = (y + dy).coerceIn(0, h - 1)
              val nColor = srcPixels[sy * w + x]
              val dLuma = abs(quickLuma(nColor) - cLuma)
              val rangeW = exp((-dLuma * dLuma) / (2f * 26f * 26f))
              val nConf = sampleMaskBilinear(rawMask, mx, (sy + 0.5f) * scaleY - 0.5f)
              confSum += nConf * rangeW
              weightSum += rangeW
            }
            for (dx in offsets) {
              val sx = (x + dx).coerceIn(0, w - 1)
              val nColor = srcPixels[rowOffset + sx]
              val dLuma = abs(quickLuma(nColor) - cLuma)
              val rangeW = exp((-dLuma * dLuma) / (2f * 26f * 26f))
              val nConf = sampleMaskBilinear(rawMask, (sx + 0.5f) * scaleX - 0.5f, my)
              confSum += nConf * rangeW
              weightSum += rangeW
            }

            val refinedConf = confSum / weightSum
            val alpha = smoothStep((refinedConf - 0.34f) / 0.42f)

            if (alpha >= 0.996f) {
              outPixels[idx] = fgColor
            } else {
              val bgColor = sampleArgbBilinear(smallBgPixels, smallW, smallH, x * bgScaleX, fyBg)
              if (alpha <= 0.004f) {
                outPixels[idx] = bgColor
              } else {
                val inv = 1f - alpha
                val fr = (fgColor ushr 16) and 0xFF
                val fg = (fgColor ushr 8) and 0xFF
                val fb = fgColor and 0xFF
                val br = (bgColor ushr 16) and 0xFF
                val bg = (bgColor ushr 8) and 0xFF
                val bb = bgColor and 0xFF
                val r = (fr * alpha + br * inv).roundToInt().coerceIn(0, 255)
                val g = (fg * alpha + bg * inv).roundToInt().coerceIn(0, 255)
                val b = (fb * alpha + bb * inv).roundToInt().coerceIn(0, 255)
                outPixels[idx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
              }
            }
          }
        }
      }
    }.awaitAll()

    val result = StillImageProcessor.createBitmapPreservingColorSpace(w, h, source)
    result.setPixels(outPixels, 0, w, 0, 0, w, h)
    result
  }

  private fun quickLuma(argb: Int): Float {
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    return 0.299f * r + 0.587f * g + 0.114f * b
  }

  private fun smoothStep(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return c * c * (3f - 2f * c)
  }

  private fun sampleMaskBilinear(mask: RawConfidenceMask, fx: Float, fy: Float): Float {
    val x0 = fx.toInt().coerceIn(0, mask.width - 1)
    val y0 = fy.toInt().coerceIn(0, mask.height - 1)
    val x1 = (x0 + 1).coerceAtMost(mask.width - 1)
    val y1 = (y0 + 1).coerceAtMost(mask.height - 1)
    val tx = (fx - x0).coerceIn(0f, 1f)
    val ty = (fy - y0).coerceIn(0f, 1f)
    val c00 = mask.confidences[y0 * mask.width + x0]
    val c10 = mask.confidences[y0 * mask.width + x1]
    val c01 = mask.confidences[y1 * mask.width + x0]
    val c11 = mask.confidences[y1 * mask.width + x1]
    val top = c00 + (c10 - c00) * tx
    val bot = c01 + (c11 - c01) * tx
    return top + (bot - top) * ty
  }

  private fun sampleArgbBilinear(pixels: IntArray, w: Int, h: Int, fx: Float, fy: Float): Int {
    val x0 = fx.toInt().coerceIn(0, w - 1)
    val y0 = fy.toInt().coerceIn(0, h - 1)
    val x1 = (x0 + 1).coerceAtMost(w - 1)
    val y1 = (y0 + 1).coerceAtMost(h - 1)
    val tx = (fx - x0).coerceIn(0f, 1f)
    val ty = (fy - y0).coerceIn(0f, 1f)
    val p00 = pixels[y0 * w + x0]
    val p10 = pixels[y0 * w + x1]
    val p01 = pixels[y1 * w + x0]
    val p11 = pixels[y1 * w + x1]
    val w00 = (1f - tx) * (1f - ty)
    val w10 = tx * (1f - ty)
    val w01 = (1f - tx) * ty
    val w11 = tx * ty
    val r = (((p00 ushr 16) and 0xFF) * w00 + ((p10 ushr 16) and 0xFF) * w10 + ((p01 ushr 16) and 0xFF) * w01 + ((p11 ushr 16) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
    val g = (((p00 ushr 8) and 0xFF) * w00 + ((p10 ushr 8) and 0xFF) * w10 + ((p01 ushr 8) and 0xFF) * w01 + ((p11 ushr 8) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
    val b = ((p00 and 0xFF) * w00 + (p10 and 0xFF) * w10 + (p01 and 0xFF) * w01 + (p11 and 0xFF) * w11).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
  }

  /**
   * Two-pass separable box blur approximating smooth Gaussian optical bokeh without RenderScript.
   */
  private fun boxGaussianBlur2Pass(source: Bitmap, radius: Int): Bitmap {
    val w = source.width
    val h = source.height
    val r = radius.coerceIn(2, 18)
    val bufA = IntArray(w * h)
    source.getPixels(bufA, 0, w, 0, 0, w, h)
    val bufB = IntArray(w * h)

    repeat(2) {
      // Horizontal pass: bufA -> bufB
      val win = r * 2 + 1
      for (y in 0 until h) {
        val row = y * w
        var rSum = 0
        var gSum = 0
        var bSum = 0
        for (kx in -r..r) {
          val c = bufA[row + kx.coerceIn(0, w - 1)]
          rSum += (c ushr 16) and 0xFF
          gSum += (c ushr 8) and 0xFF
          bSum += c and 0xFF
        }
        for (x in 0 until w) {
          bufB[row + x] = (0xFF shl 24) or
            ((rSum / win).coerceIn(0, 255) shl 16) or
            ((gSum / win).coerceIn(0, 255) shl 8) or
            (bSum / win).coerceIn(0, 255)
          val rem = bufA[row + (x - r).coerceIn(0, w - 1)]
          val add = bufA[row + (x + r + 1).coerceIn(0, w - 1)]
          rSum += ((add ushr 16) and 0xFF) - ((rem ushr 16) and 0xFF)
          gSum += ((add ushr 8) and 0xFF) - ((rem ushr 8) and 0xFF)
          bSum += (add and 0xFF) - (rem and 0xFF)
        }
      }

      // Vertical pass: bufB -> bufA
      for (x in 0 until w) {
        var rSum = 0
        var gSum = 0
        var bSum = 0
        for (ky in -r..r) {
          val c = bufB[ky.coerceIn(0, h - 1) * w + x]
          rSum += (c ushr 16) and 0xFF
          gSum += (c ushr 8) and 0xFF
          bSum += c and 0xFF
        }
        for (y in 0 until h) {
          bufA[y * w + x] = (0xFF shl 24) or
            ((rSum / win).coerceIn(0, 255) shl 16) or
            ((gSum / win).coerceIn(0, 255) shl 8) or
            (bSum / win).coerceIn(0, 255)
          val rem = bufB[(y - r).coerceIn(0, h - 1) * w + x]
          val add = bufB[(y + r + 1).coerceIn(0, h - 1) * w + x]
          rSum += ((add ushr 16) and 0xFF) - ((rem ushr 16) and 0xFF)
          gSum += ((add ushr 8) and 0xFF) - ((rem ushr 8) and 0xFF)
          bSum += (add and 0xFF) - (rem and 0xFF)
        }
      }
    }

    val out = StillImageProcessor.createBitmapPreservingColorSpace(w, h, source)
    out.setPixels(bufA, 0, w, 0, 0, w, h)
    return out
  }

  private suspend fun extractSubjectMask(bitmap: Bitmap): RawConfidenceMask? =
    suspendCancellableCoroutine { cont ->
      val input = InputImage.fromBitmap(bitmap, 0)
      segmenter.process(input)
        .addOnSuccessListener { mask ->
          val w = mask.width
          val h = mask.height
          val buffer = mask.buffer
          buffer.rewind()
          val conf = FloatArray(w * h)
          for (i in 0 until w * h) {
            conf[i] = buffer.float
          }
          cont.resume(RawConfidenceMask(w, h, conf))
        }
        .addOnFailureListener {
          cont.resume(null)
        }
    }
}
