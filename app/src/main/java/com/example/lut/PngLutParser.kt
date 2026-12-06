package com.example.lut

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Parses PNG-based 3D LUT formats:
 * - HALD CLUT 512x512 (level 8 => 64^3 grid)
 * - 2D Horizontal Strip LUTs (e.g. 1024x32 => 32^3, 4096x64 => 64^3, or general N*N x N for N in 2..64)
 */
object PngLutParser {

  fun parse(
    inputStream: InputStream,
    lutId: String,
    maxBytes: Long = LutConstants.MAX_IMPORT_BYTES,
  ): ParsedCubeResult {
    val rawBytes = readBoundedBytes(inputStream, maxBytes)
    val digest = MessageDigest.getInstance("SHA-256").digest(rawBytes)
    val hashHex = digest.joinToString("") { "%02x".format(it) }

    val options = BitmapFactory.Options().apply {
      inPreferredConfig = Bitmap.Config.ARGB_8888
      inScaled = false
    }
    val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, options)
      ?: throw CubeParseException("File gambar LUT PNG tidak dapat didekode")

    return try {
      val lutData = parseBitmap(bitmap, lutId)
      ParsedCubeResult(
        title = null,
        lutData = lutData,
        originalGridSize = lutData.gridSize,
        contentHash = hashHex,
        byteCount = rawBytes.size.toLong(),
      )
    } finally {
      bitmap.recycle()
    }
  }

  fun parseBitmap(bitmap: Bitmap, lutId: String): LutData {
    val w = bitmap.width
    val h = bitmap.height
    validateDimensions(w, h)
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    return parseArgbPixels(pixels, w, h, lutId)
  }

  /**
   * Validates PNG LUT dimensions and returns the resolved 3D grid size, or throws [CubeParseException].
   */
  fun validateDimensions(w: Int, h: Int): Int {
    if (w == h && w >= 4) {
      val totalPixels = w * h
      val n = Math.cbrt(totalPixels.toDouble()).roundToInt()
      if (n in LutConstants.MIN_GRID_SIZE..LutConstants.MAX_GPU_GRID_SIZE && n * n * n == totalPixels) {
        return n
      }
    }
    if (h in LutConstants.MIN_GRID_SIZE..LutConstants.MAX_GPU_GRID_SIZE && w == h * h) {
      return h
    }
    val approxTile = sqrt(w.toDouble()).roundToInt()
    throw CubeParseException(
      "Dimensi PNG LUT (${w}x$h) tidak didukung. Gunakan HALD 512x512 atau strip 2D (mis. 1024x32, 4096x64). [ref:$approxTile]",
    )
  }

  /**
   * Pure-JVM parser from ARGB_8888 pixel array into canonical [LutData].
   * Supports HALD CLUT square grids (e.g. 512x512 -> 64^3) and 2D horizontal strips (N*N x N).
   */
  fun parseArgbPixels(pixels: IntArray, w: Int, h: Int, lutId: String): LutData {
    require(pixels.size == w * h) { "Ukuran array piksel (${pixels.size}) tidak cocok dengan ${w}x$h" }
    val n = validateDimensions(w, h)

    if (w == h) {
      val totalPixels = w * h
      val rgb = FloatArray(totalPixels * 3)
      var dst = 0
      for (idx in 0 until totalPixels) {
        val c = pixels[idx]
        rgb[dst++] = ((c ushr 16) and 0xFF) / 255f
        rgb[dst++] = ((c ushr 8) and 0xFF) / 255f
        rgb[dst++] = (c and 0xFF) / 255f
      }
      return LutData(id = lutId, gridSize = n, rgbData = rgb)
    }

    val rgb = FloatArray(n * n * n * 3)
    var dst = 0
    for (b in 0 until n) {
      val xOffset = b * n
      for (g in 0 until n) {
        val rowOffset = g * w + xOffset
        for (r in 0 until n) {
          val c = pixels[rowOffset + r]
          rgb[dst++] = ((c ushr 16) and 0xFF) / 255f
          rgb[dst++] = ((c ushr 8) and 0xFF) / 255f
          rgb[dst++] = (c and 0xFF) / 255f
        }
      }
    }
    return LutData(id = lutId, gridSize = n, rgbData = rgb)
  }

  private fun readBoundedBytes(inputStream: InputStream, maxBytes: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
      val read = inputStream.read(buf)
      if (read <= 0) break
      total += read
      if (total > maxBytes) {
        throw CubeParseException("Ukuran file PNG LUT melebihi batas 25 MB")
      }
      out.write(buf, 0, read)
    }
    return out.toByteArray()
  }
}
