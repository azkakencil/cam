package com.example.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Build
import com.example.settings.SharpnessLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * High-precision still image processor for SoftCam:
 * - Gradual 2x area-average step-down scaling (prevents Moire and high-frequency softening)
 * - Exact orthogonal pixel rotation/mirroring (zero bilinear interpolation blur)
 * - Optional adaptive luminance-only 3x3 Gaussian unsharp mask (NEVER applied to raw passthrough)
 * - Subtle NV12 Y-plane sharpening for Live Photo clips matching SharpnessLevel.SHARP
 */
object StillImageProcessor {

  fun computeStepwiseHalvingCount(srcSize: Int, targetSize: Int): Int {
    if (srcSize <= targetSize || targetSize <= 0) return 0
    var steps = 0
    var cur = srcSize
    while (cur / 2 > targetSize) {
      cur /= 2
      steps++
    }
    return steps
  }

  /**
   * Downscales a bitmap smoothly in 2x area-average increments until reaching <= 2x target size,
   * followed by a single exact draw onto the final dimensions, preserving ARGB_8888 and ColorSpace.
   */
  fun downscaleStepwise(
    source: Bitmap,
    targetWidth: Int,
    targetHeight: Int,
  ): Bitmap {
    val safeW = targetWidth.coerceAtLeast(1)
    val safeH = targetHeight.coerceAtLeast(1)
    if (source.width == safeW && source.height == safeH) return source

    if (source.width < safeW || source.height < safeH) {
      return scaleSinglePassPreserveSpace(source, safeW, safeH)
    }

    var current = source
    while (current.width / 2 > safeW && current.height / 2 > safeH) {
      val nextW = (current.width / 2).coerceAtLeast(safeW)
      val nextH = (current.height / 2).coerceAtLeast(safeH)
      val step = halveAreaAverage(current, nextW, nextH)
      if (current !== source) current.recycle()
      current = step
    }

    if (current.width == safeW && current.height == safeH) {
      return current
    }
    val finalBmp = scaleSinglePassPreserveSpace(current, safeW, safeH)
    if (current !== source) current.recycle()
    return finalBmp
  }

  private fun halveAreaAverage(src: Bitmap, dstW: Int, dstH: Int): Bitmap {
    val sw = src.width
    val sh = src.height
    val srcPixels = IntArray(sw * sh)
    src.getPixels(srcPixels, 0, sw, 0, 0, sw, sh)
    val dstPixels = IntArray(dstW * dstH)

    for (dy in 0 until dstH) {
      val sy0 = (dy * 2).coerceAtMost(sh - 1)
      val sy1 = (sy0 + 1).coerceAtMost(sh - 1)
      val row0 = sy0 * sw
      val row1 = sy1 * sw
      val dstRow = dy * dstW
      for (dx in 0 until dstW) {
        val sx0 = (dx * 2).coerceAtMost(sw - 1)
        val sx1 = (sx0 + 1).coerceAtMost(sw - 1)
        val p00 = srcPixels[row0 + sx0]
        val p10 = srcPixels[row0 + sx1]
        val p01 = srcPixels[row1 + sx0]
        val p11 = srcPixels[row1 + sx1]
        val a = (((p00 ushr 24) + (p10 ushr 24) + (p01 ushr 24) + (p11 ushr 24)) + 2) ushr 2
        val r = ((((p00 ushr 16) and 0xFF) + ((p10 ushr 16) and 0xFF) + ((p01 ushr 16) and 0xFF) + ((p11 ushr 16) and 0xFF)) + 2) ushr 2
        val g = ((((p00 ushr 8) and 0xFF) + ((p10 ushr 8) and 0xFF) + ((p01 ushr 8) and 0xFF) + ((p11 ushr 8) and 0xFF)) + 2) ushr 2
        val b = (((p00 and 0xFF) + (p10 and 0xFF) + (p01 and 0xFF) + (p11 and 0xFF)) + 2) ushr 2
        dstPixels[dstRow + dx] = (a shl 24) or (r shl 16) or (g shl 8) or b
      }
    }

    val out = createBitmapPreservingColorSpace(dstW, dstH, src)
    out.setPixels(dstPixels, 0, dstW, 0, 0, dstW, dstH)
    return out
  }

  private fun scaleSinglePassPreserveSpace(src: Bitmap, dstW: Int, dstH: Int): Bitmap {
    val out = createBitmapPreservingColorSpace(dstW, dstH, src)
    val canvas = Canvas(out)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    val matrix = Matrix().apply {
      setScale(dstW.toFloat() / src.width.toFloat(), dstH.toFloat() / src.height.toFloat())
    }
    canvas.drawBitmap(src, matrix, paint)
    return out
  }

  /**
   * Performs exact pixel-for-pixel orthogonal rotation (0/90/180/270) and optional horizontal
   * mirroring without bilinear filtering, preserving 100% micro-contrast and ColorSpace.
   */
  fun transformExactOrtho(
    source: Bitmap,
    rotationDegrees: Int,
    mirrorHorizontal: Boolean,
  ): Bitmap {
    val normRot = ((rotationDegrees % 360) + 360) % 360
    if (normRot == 0 && !mirrorHorizontal) return source

    if (normRot % 90 != 0) {
      val matrix = Matrix().apply {
        if (normRot != 0) postRotate(normRot.toFloat())
        if (mirrorHorizontal) postScale(-1f, 1f)
      }
      return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, false)
    }

    val sw = source.width
    val sh = source.height
    val dw = if (normRot == 90 || normRot == 270) sh else sw
    val dh = if (normRot == 90 || normRot == 270) sw else sh

    val srcPixels = IntArray(sw * sh)
    source.getPixels(srcPixels, 0, sw, 0, 0, sw, sh)
    val dstPixels = IntArray(dw * dh)

    for (sy in 0 until sh) {
      val srcRow = sy * sw
      for (sx in 0 until sw) {
        val (rx, ry) = when (normRot) {
          90 -> (sh - 1 - sy) to sx
          180 -> (sw - 1 - sx) to (sh - 1 - sy)
          270 -> sy to (sw - 1 - sx)
          else -> sx to sy
        }
        val dx = if (mirrorHorizontal) (dw - 1 - rx) else rx
        dstPixels[ry * dw + dx] = srcPixels[srcRow + sx]
      }
    }

    val out = createBitmapPreservingColorSpace(dw, dh, source)
    out.setPixels(dstPixels, 0, dw, 0, 0, dw, dh)
    return out
  }

  /**
   * Applies subtle adaptive luminance-only 3x3 Gaussian unsharp mask (NO color-fringe overshoot,
   * noise floor threshold prevents grain amplification). Should ONLY be run when bitmap pixels
   * already underwent processing/resampling — NEVER on raw passthrough stills.
   */
  suspend fun applyLuminanceUnsharpMask(
    source: Bitmap,
    level: SharpnessLevel,
  ): Bitmap = coroutineScope {
    val w = source.width
    val h = source.height
    if (w < 4 || h < 4) return@coroutineScope source

    val amount = when (level) {
      SharpnessLevel.NATURAL -> 0.22f
      SharpnessLevel.SHARP -> 0.42f
    }
    val threshold = when (level) {
      SharpnessLevel.NATURAL -> 6.0f
      SharpnessLevel.SHARP -> 4.5f
    }
    val maxDelta = when (level) {
      SharpnessLevel.NATURAL -> 18f
      SharpnessLevel.SHARP -> 28f
    }

    val total = w * h
    val srcPixels = IntArray(total)
    source.getPixels(srcPixels, 0, w, 0, 0, w, h)

    val luma = FloatArray(total)
    for (i in 0 until total) {
      val c = srcPixels[i]
      val r = (c ushr 16) and 0xFF
      val g = (c ushr 8) and 0xFF
      val b = c and 0xFF
      luma[i] = 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    val dstPixels = srcPixels.copyOf()
    val workers = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
    val innerHeight = h - 2
    val chunkRows = max(1, (innerHeight + workers - 1) / workers)

    (0 until workers).map { workerIdx ->
      val startY = 1 + workerIdx * chunkRows
      val endY = min(h - 1, startY + chunkRows)
      async(Dispatchers.Default) {
        if (startY >= endY) return@async
        for (y in startY until endY) {
          val rowPrev = (y - 1) * w
          val rowCurr = y * w
          val rowNext = (y + 1) * w
          for (x in 1 until w - 1) {
            val idx = rowCurr + x
            val yOrig = luma[idx]
            // Separable/3x3 Gaussian weights: [1 2 1; 2 4 2; 1 2 1] / 16
            val blurred = (
              luma[rowPrev + x - 1] + 2f * luma[rowPrev + x] + luma[rowPrev + x + 1] +
                2f * luma[rowCurr + x - 1] + 4f * yOrig + 2f * luma[rowCurr + x + 1] +
                luma[rowNext + x - 1] + 2f * luma[rowNext + x] + luma[rowNext + x + 1]
              ) * (1f / 16f)

            val highFreq = yOrig - blurred
            val absHf = abs(highFreq)
            if (absHf > threshold) {
              // Smooth ramp above noise threshold to avoid hard halo edges
              val scale = ((absHf - threshold) / absHf).coerceIn(0f, 1f)
              val delta = (highFreq * amount * scale).coerceIn(-maxDelta, maxDelta)
              val c = srcPixels[idx]
              val a = c ushr 24
              val r = (((c ushr 16) and 0xFF) + delta).roundToInt().coerceIn(0, 255)
              val g = (((c ushr 8) and 0xFF) + delta).roundToInt().coerceIn(0, 255)
              val b = ((c and 0xFF) + delta).roundToInt().coerceIn(0, 255)
              dstPixels[idx] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
          }
        }
      }
    }.awaitAll()

    val out = createBitmapPreservingColorSpace(w, h, source)
    out.setPixels(dstPixels, 0, w, 0, 0, w, h)
    out
  }

  /**
   * Subtle 5-tap Y-plane sharpening for Live Photo NV12 frames when SharpnessLevel.SHARP is active.
   */
  fun sharpenNv12LumaInPlace(
    nv12: ByteArray,
    width: Int,
    height: Int,
    level: SharpnessLevel,
  ) {
    if (level != SharpnessLevel.SHARP || width < 4 || height < 4) return
    val ySize = width * height
    if (nv12.size < ySize) return
    val yCopy = nv12.copyOfRange(0, ySize)
    for (y in 1 until height - 1) {
      val rowPrev = (y - 1) * width
      val rowCurr = y * width
      val rowNext = (y + 1) * width
      for (x in 1 until width - 1) {
        val idx = rowCurr + x
        val center = yCopy[idx].toInt() and 0xFF
        val avg4 = (
          (yCopy[rowPrev + x].toInt() and 0xFF) +
            (yCopy[rowNext + x].toInt() and 0xFF) +
            (yCopy[idx - 1].toInt() and 0xFF) +
            (yCopy[idx + 1].toInt() and 0xFF)
          ) shr 2
        val diff = center - avg4
        if (abs(diff) > 5) {
          val boost = ((diff * 3) / 10).coerceIn(-18, 18)
          nv12[idx] = (center + boost).coerceIn(0, 255).toByte()
        }
      }
    }
  }

  fun createBitmapPreservingColorSpace(
    width: Int,
    height: Int,
    source: Bitmap,
  ): Bitmap {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val cs = source.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
      return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, source.hasAlpha(), cs)
    }
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
  }
}
