package com.example.lut

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.floor

/**
 * Pure CPU trilinear LUT interpolation & linear intensity mixer.
 * Used for thumbnail generation, still bitmap fallback, Panorama per-frame grading,
 * Live Photo YUV clip encoding, and unit tests.
 */
object LutProcessor {

  fun mixChannel(original: Float, graded: Float, intensity: Float): Float {
    val t = intensity.coerceIn(0f, 1f)
    return original + (graded - original) * t
  }

  /**
   * Samples [rgbData] (gridSize^3 * 3) at normalized [r, g, b] in [0..1] using trilinear interpolation
   * and writes the 3 output channels into [out] at [outOffset] with zero heap allocation.
   */
  fun sampleTrilinearInto(
    rgbData: FloatArray,
    gridSize: Int,
    r: Float,
    g: Float,
    b: Float,
    out: FloatArray,
    outOffset: Int,
  ) {
    val maxIdx = (gridSize - 1).toFloat()
    val rx = r.coerceIn(0f, 1f) * maxIdx
    val gy = g.coerceIn(0f, 1f) * maxIdx
    val bz = b.coerceIn(0f, 1f) * maxIdx

    val r0 = floor(rx).toInt().coerceIn(0, gridSize - 1)
    val g0 = floor(gy).toInt().coerceIn(0, gridSize - 1)
    val b0 = floor(bz).toInt().coerceIn(0, gridSize - 1)
    val r1 = (r0 + 1).coerceAtMost(gridSize - 1)
    val g1 = (g0 + 1).coerceAtMost(gridSize - 1)
    val b1 = (b0 + 1).coerceAtMost(gridSize - 1)

    val fr = rx - r0
    val fg = gy - g0
    val fb = bz - b0

    val n = gridSize
    val n2 = n * n

    val i000 = (b0 * n2 + g0 * n + r0) * 3
    val i100 = (b0 * n2 + g0 * n + r1) * 3
    val i010 = (b0 * n2 + g1 * n + r0) * 3
    val i110 = (b0 * n2 + g1 * n + r1) * 3
    val i001 = (b1 * n2 + g0 * n + r0) * 3
    val i101 = (b1 * n2 + g0 * n + r1) * 3
    val i011 = (b1 * n2 + g1 * n + r0) * 3
    val i111 = (b1 * n2 + g1 * n + r1) * 3

    for (c in 0..2) {
      val c00 = rgbData[i000 + c] + (rgbData[i100 + c] - rgbData[i000 + c]) * fr
      val c10 = rgbData[i010 + c] + (rgbData[i110 + c] - rgbData[i010 + c]) * fr
      val c01 = rgbData[i001 + c] + (rgbData[i101 + c] - rgbData[i001 + c]) * fr
      val c11 = rgbData[i011 + c] + (rgbData[i111 + c] - rgbData[i011 + c]) * fr
      val c0 = c00 + (c10 - c00) * fg
      val c1 = c01 + (c11 - c01) * fg
      out[outOffset + c] = (c0 + (c1 - c0) * fb).coerceIn(0f, 1f)
    }
  }

  fun sampleTrilinear(lut: LutData, r: Float, g: Float, b: Float): FloatArray {
    val out = FloatArray(3)
    sampleTrilinearInto(lut.rgbData, lut.gridSize, r, g, b, out, 0)
    return out
  }

  fun sampleWithIntensity(lut: LutData, r: Float, g: Float, b: Float, intensity: Float): FloatArray {
    val graded = sampleTrilinear(lut, r, g, b)
    val t = intensity.coerceIn(0f, 1f)
    return floatArrayOf(
      mixChannel(r.coerceIn(0f, 1f), graded[0], t),
      mixChannel(g.coerceIn(0f, 1f), graded[1], t),
      mixChannel(b.coerceIn(0f, 1f), graded[2], t),
    )
  }

  /**
   * Applies [lut] at [intensityPercent] (25/50/75/100) to [source] using a single flat IntArray
   * and parallel row chunks without per-pixel allocations.
   */
  suspend fun applyToBitmapParallel(
    source: Bitmap,
    lut: LutData?,
    intensityPercent: Int,
  ): Bitmap {
    if (lut == null || intensityPercent <= 0) return source
    val intensity = (intensityPercent.coerceIn(0, 100)) / 100f
    val width = source.width
    val height = source.height
    if (width <= 0 || height <= 0) return source

    val pixels = IntArray(width * height)
    source.getPixels(pixels, 0, width, 0, 0, width, height)

    val workers = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
    val rowsPerWorker = (height + workers - 1) / workers

    coroutineScope {
      (0 until workers).map { workerIdx ->
        val startY = workerIdx * rowsPerWorker
        val endY = ((workerIdx + 1) * rowsPerWorker).coerceAtMost(height)
        async(Dispatchers.Default) {
          if (startY < endY) {
            processPixelRows(
              pixels = pixels,
              width = width,
              startY = startY,
              endY = endY,
              rgbData = lut.rgbData,
              gridSize = lut.gridSize,
              intensity = intensity,
            )
          }
        }
      }.awaitAll()
    }

    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
  }

  /**
   * Synchronous bitmap LUT application for small images/thumbnails or non-suspend callers.
   */
  fun applyToBitmapSync(
    source: Bitmap,
    lut: LutData?,
    intensityPercent: Int,
  ): Bitmap {
    if (lut == null || intensityPercent <= 0) return source
    val intensity = (intensityPercent.coerceIn(0, 100)) / 100f
    val width = source.width
    val height = source.height
    if (width <= 0 || height <= 0) return source

    val pixels = IntArray(width * height)
    source.getPixels(pixels, 0, width, 0, 0, width, height)
    processPixelRows(
      pixels = pixels,
      width = width,
      startY = 0,
      endY = height,
      rgbData = lut.rgbData,
      gridSize = lut.gridSize,
      intensity = intensity,
    )
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
  }

  private fun processPixelRows(
    pixels: IntArray,
    width: Int,
    startY: Int,
    endY: Int,
    rgbData: FloatArray,
    gridSize: Int,
    intensity: Float,
  ) {
    val n = gridSize
    val n2 = n * n
    val maxIdx = (n - 1).toFloat()
    val inv255 = 1f / 255f
    val startIdx = startY * width
    val endIdx = endY * width

    for (idx in startIdx until endIdx) {
      val c = pixels[idx]
      val a = c and 0xFF000000.toInt()
      val rf = ((c ushr 16) and 0xFF) * inv255
      val gf = ((c ushr 8) and 0xFF) * inv255
      val bf = (c and 0xFF) * inv255

      val rx = rf * maxIdx
      val gy = gf * maxIdx
      val bz = bf * maxIdx

      val r0 = rx.toInt().coerceIn(0, n - 1)
      val g0 = gy.toInt().coerceIn(0, n - 1)
      val b0 = bz.toInt().coerceIn(0, n - 1)
      val r1 = if (r0 + 1 < n) r0 + 1 else r0
      val g1 = if (g0 + 1 < n) g0 + 1 else g0
      val b1 = if (b0 + 1 < n) b0 + 1 else b0

      val fr = rx - r0
      val fg = gy - g0
      val fb = bz - b0

      val i000 = (b0 * n2 + g0 * n + r0) * 3
      val i100 = (b0 * n2 + g0 * n + r1) * 3
      val i010 = (b0 * n2 + g1 * n + r0) * 3
      val i110 = (b0 * n2 + g1 * n + r1) * 3
      val i001 = (b1 * n2 + g0 * n + r0) * 3
      val i101 = (b1 * n2 + g0 * n + r1) * 3
      val i011 = (b1 * n2 + g1 * n + r0) * 3
      val i111 = (b1 * n2 + g1 * n + r1) * 3

      // R
      val r00 = rgbData[i000] + (rgbData[i100] - rgbData[i000]) * fr
      val r10 = rgbData[i010] + (rgbData[i110] - rgbData[i010]) * fr
      val r01 = rgbData[i001] + (rgbData[i101] - rgbData[i001]) * fr
      val r11 = rgbData[i011] + (rgbData[i111] - rgbData[i011]) * fr
      val lr = (r00 + (r10 - r00) * fg) + ((r01 + (r11 - r01) * fg) - (r00 + (r10 - r00) * fg)) * fb

      // G
      val g00 = rgbData[i000 + 1] + (rgbData[i100 + 1] - rgbData[i000 + 1]) * fr
      val g10 = rgbData[i010 + 1] + (rgbData[i110 + 1] - rgbData[i010 + 1]) * fr
      val g01 = rgbData[i001 + 1] + (rgbData[i101 + 1] - rgbData[i001 + 1]) * fr
      val g11 = rgbData[i011 + 1] + (rgbData[i111 + 1] - rgbData[i011 + 1]) * fr
      val lg = (g00 + (g10 - g00) * fg) + ((g01 + (g11 - g01) * fg) - (g00 + (g10 - g00) * fg)) * fb

      // B
      val b00 = rgbData[i000 + 2] + (rgbData[i100 + 2] - rgbData[i000 + 2]) * fr
      val b10 = rgbData[i010 + 2] + (rgbData[i110 + 2] - rgbData[i010 + 2]) * fr
      val b01 = rgbData[i001 + 2] + (rgbData[i101 + 2] - rgbData[i001 + 2]) * fr
      val b11 = rgbData[i011 + 2] + (rgbData[i111 + 2] - rgbData[i011 + 2]) * fr
      val lb = (b00 + (b10 - b00) * fg) + ((b01 + (b11 - b01) * fg) - (b00 + (b10 - b00) * fg)) * fb

      val outR = ((rf + (lr - rf) * intensity) * 255f + 0.5f).toInt().coerceIn(0, 255)
      val outG = ((gf + (lg - gf) * intensity) * 255f + 0.5f).toInt().coerceIn(0, 255)
      val outB = ((bf + (lb - bf) * intensity) * 255f + 0.5f).toInt().coerceIn(0, 255)
      pixels[idx] = a or (outR shl 16) or (outG shl 8) or outB
    }
  }

  /**
   * Grades an NV12 YUV frame in-place (or into [outNv12]) using BT.601 studio-swing YUV <-> RGB
   * conversion + trilinear LUT + intensity mix, zero per-pixel allocations.
   * Used for Live Photo Motion Photo clips so color matches Preview & Still identically.
   */
  fun applyToNv12InPlace(
    nv12: ByteArray,
    width: Int,
    height: Int,
    lut: LutData,
    intensityPercent: Int,
  ) {
    if (intensityPercent <= 0) return
    val intensity = (intensityPercent.coerceIn(0, 100)) / 100f
    val rgbData = lut.rgbData
    val n = lut.gridSize
    val n2 = n * n
    val maxIdx = (n - 1).toFloat()
    val inv255 = 1f / 255f
    val ySize = width * height
    val chromaW = width / 2

    // Process 2x2 luma macroblocks together so chroma can be re-averaged cleanly without extra buffers
    for (rowPair in 0 until height step 2) {
      val yRow0 = rowPair * width
      val yRow1 = (rowPair + 1) * width
      val uvRow = ySize + (rowPair / 2) * chromaW * 2

      for (colPair in 0 until width step 2) {
        val uvIdx = uvRow + colPair
        val uIn = (nv12[uvIdx].toInt() and 0xFF) - 128
        val vIn = (nv12[uvIdx + 1].toInt() and 0xFF) - 128

        val crOff = (359 * vIn) shr 8
        val cgOff = (-88 * uIn - 183 * vIn) shr 8
        val cbOff = (454 * uIn) shr 8

        var uAcc = 0
        var vAcc = 0

        for (dy in 0..1) {
          val rowBase = if (dy == 0) yRow0 else yRow1
          for (dx in 0..1) {
            val pIdx = rowBase + colPair + dx
            val yVal = nv12[pIdx].toInt() and 0xFF

            val rIn = (yVal + crOff).coerceIn(0, 255)
            val gIn = (yVal + cgOff).coerceIn(0, 255)
            val bIn = (yVal + cbOff).coerceIn(0, 255)

            val rf = rIn * inv255
            val gf = gIn * inv255
            val bf = bIn * inv255

            val rx = rf * maxIdx
            val gy = gyVal(gf, maxIdx)
            val bz = bf * maxIdx

            val r0 = rx.toInt().coerceIn(0, n - 1)
            val g0 = gy.toInt().coerceIn(0, n - 1)
            val b0 = bz.toInt().coerceIn(0, n - 1)
            val r1 = if (r0 + 1 < n) r0 + 1 else r0
            val g1 = if (g0 + 1 < n) g0 + 1 else g0
            val b1 = if (b0 + 1 < n) b0 + 1 else b0

            val fr = rx - r0
            val fg = gy - g0
            val fb = bz - b0

            val i000 = (b0 * n2 + g0 * n + r0) * 3
            val i100 = (b0 * n2 + g0 * n + r1) * 3
            val i010 = (b0 * n2 + g1 * n + r0) * 3
            val i110 = (b0 * n2 + g1 * n + r1) * 3
            val i001 = (b1 * n2 + g0 * n + r0) * 3
            val i101 = (b1 * n2 + g0 * n + r1) * 3
            val i011 = (b1 * n2 + g1 * n + r0) * 3
            val i111 = (b1 * n2 + g1 * n + r1) * 3

            val r00 = rgbData[i000] + (rgbData[i100] - rgbData[i000]) * fr
            val r10 = rgbData[i010] + (rgbData[i110] - rgbData[i010]) * fr
            val r01 = rgbData[i001] + (rgbData[i101] - rgbData[i001]) * fr
            val r11 = rgbData[i011] + (rgbData[i111] - rgbData[i011]) * fr
            val lr = (r00 + (r10 - r00) * fg) + ((r01 + (r11 - r01) * fg) - (r00 + (r10 - r00) * fg)) * fb

            val g00 = rgbData[i000 + 1] + (rgbData[i100 + 1] - rgbData[i000 + 1]) * fr
            val g10 = rgbData[i010 + 1] + (rgbData[i110 + 1] - rgbData[i010 + 1]) * fr
            val g01 = rgbData[i001 + 1] + (rgbData[i101 + 1] - rgbData[i001 + 1]) * fr
            val g11 = rgbData[i011 + 1] + (rgbData[i111 + 1] - rgbData[i011 + 1]) * fr
            val lg = (g00 + (g10 - g00) * fg) + ((g01 + (g11 - g01) * fg) - (g00 + (g10 - g00) * fg)) * fb

            val b00 = rgbData[i000 + 2] + (rgbData[i100 + 2] - rgbData[i000 + 2]) * fr
            val b10 = rgbData[i010 + 2] + (rgbData[i110 + 2] - rgbData[i010 + 2]) * fr
            val b01 = rgbData[i001 + 2] + (rgbData[i101 + 2] - rgbData[i001 + 2]) * fr
            val b11 = rgbData[i011 + 2] + (rgbData[i111 + 2] - rgbData[i011 + 2]) * fr
            val lb = (b00 + (b10 - b00) * fg) + ((b01 + (b11 - b01) * fg) - (b00 + (b10 - b00) * fg)) * fb

            val outR = ((rf + (lr - rf) * intensity) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val outG = ((gf + (lg - gf) * intensity) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val outB = ((bf + (lb - bf) * intensity) * 255f + 0.5f).toInt().coerceIn(0, 255)

            val yOut = ((77 * outR + 150 * outG + 29 * outB + 128) shr 8).coerceIn(0, 255)
            nv12[pIdx] = yOut.toByte()

            uAcc += ((-43 * outR - 85 * outG + 128 * outB + 128) shr 8) + 128
            vAcc += ((128 * outR - 107 * outG - 21 * outB + 128) shr 8) + 128
          }
        }

        nv12[uvIdx] = (uAcc shr 2).coerceIn(0, 255).toByte()
        nv12[uvIdx + 1] = (vAcc shr 2).coerceIn(0, 255).toByte()
      }
    }
  }

  private inline fun gyVal(gf: Float, maxIdx: Float): Float = gf * maxIdx
}
