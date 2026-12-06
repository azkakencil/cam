package com.example.lut

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.floor

class CubeParseException(message: String) : IllegalArgumentException(message)

data class ParsedCubeResult(
  val title: String?,
  val lutData: LutData,
  val originalGridSize: Int,
  val contentHash: String,
  val byteCount: Long,
)

/**
 * Streaming line-by-line parser for Adobe/DaVinci .cube 3D and 1D LUT files.
 *
 * - Supports comments (#), TITLE, LUT_3D_SIZE, LUT_1D_SIZE, DOMAIN_MIN, DOMAIN_MAX.
 * - Normalizes non-standard DOMAIN_MIN / DOMAIN_MAX into canonical [0f..1f] sRGB/Rec.709 space.
 * - Converts 1D LUTs into canonical 33^3 3D LUTs and downsamples 65^3 to 64^3 for GPU memory safety.
 * - Note: Expects sRGB/Rec.709 video/photo footage; Log-to-Rec.709 LUTs will over-contrast Rec.709 input.
 */
object CubeParser {

  fun parse(
    inputStream: InputStream,
    lutId: String,
    maxBytes: Long = LutConstants.MAX_IMPORT_BYTES,
  ): ParsedCubeResult {
    val digest = MessageDigest.getInstance("SHA-256")
    var bytesRead = 0L

    val countingStream = object : InputStream() {
      override fun read(): Int {
        val b = inputStream.read()
        if (b >= 0) {
          bytesRead++
          if (bytesRead > maxBytes) {
            throw CubeParseException("Ukuran file LUT melebihi batas 25 MB")
          }
          digest.update(b.toByte())
        }
        return b
      }

      override fun read(b: ByteArray, off: Int, len: Int): Int {
        val count = inputStream.read(b, off, len)
        if (count > 0) {
          bytesRead += count
          if (bytesRead > maxBytes) {
            throw CubeParseException("Ukuran file LUT melebihi batas 25 MB")
          }
          digest.update(b, off, count)
        }
        return count
      }
    }

    var title: String? = null
    var size3d: Int? = null
    var size1d: Int? = null
    var domainMin = floatArrayOf(0f, 0f, 0f)
    var domainMax = floatArrayOf(1f, 1f, 1f)
    var expectedFloats = -1
    var floatBuffer: FloatArray? = null
    var floatCount = 0
    var lineNumber = 0

    BufferedReader(InputStreamReader(countingStream, Charsets.UTF_8), 16 * 1024).use { reader ->
      while (true) {
        val rawLine = reader.readLine() ?: break
        lineNumber++
        val commentIdx = rawLine.indexOf('#')
        val line = (if (commentIdx >= 0) rawLine.substring(0, commentIdx) else rawLine).trim()
        if (line.isEmpty()) continue

        if (line.startsWith("TITLE", ignoreCase = true)) {
          val after = line.substring(5).trim()
          title = after.removeSurrounding("\"").trim().ifEmpty { null }
          continue
        }

        if (line.startsWith("DOMAIN_MIN", ignoreCase = true)) {
          domainMin = parseTriplet(line.substring(10).trim(), lineNumber, "DOMAIN_MIN")
          continue
        }

        if (line.startsWith("DOMAIN_MAX", ignoreCase = true)) {
          domainMax = parseTriplet(line.substring(10).trim(), lineNumber, "DOMAIN_MAX")
          continue
        }

        if (line.startsWith("LUT_3D_SIZE", ignoreCase = true)) {
          if (size3d != null || size1d != null) {
            throw CubeParseException("Deklarasi ukuran LUT ganda pada baris $lineNumber")
          }
          val n = line.substring(11).trim().toIntOrNull()
            ?: throw CubeParseException("LUT_3D_SIZE tidak valid pada baris $lineNumber")
          if (n !in LutConstants.MIN_GRID_SIZE..LutConstants.MAX_PARSE_GRID_SIZE) {
            throw CubeParseException("Ukuran grid 3D ($n) harus antara 2..65")
          }
          size3d = n
          expectedFloats = n * n * n * 3
          floatBuffer = FloatArray(expectedFloats)
          continue
        }

        if (line.startsWith("LUT_1D_SIZE", ignoreCase = true)) {
          if (size3d != null || size1d != null) {
            throw CubeParseException("Deklarasi ukuran LUT ganda pada baris $lineNumber")
          }
          val n = line.substring(11).trim().toIntOrNull()
            ?: throw CubeParseException("LUT_1D_SIZE tidak valid pada baris $lineNumber")
          if (n !in 2..4096) {
            throw CubeParseException("Ukuran LUT 1D ($n) harus antara 2..4096")
          }
          size1d = n
          expectedFloats = n * 3
          floatBuffer = FloatArray(expectedFloats)
          continue
        }

        // Ignore optional metadata keywords like LUT_1D_INPUT_RANGE / LUT_3D_INPUT_RANGE
        if (line.startsWith("LUT_1D_INPUT_RANGE", ignoreCase = true) ||
          line.startsWith("LUT_3D_INPUT_RANGE", ignoreCase = true)
        ) {
          continue
        }

        val buf = floatBuffer
          ?: throw CubeParseException("Data RGB ditemukan sebelum LUT_3D_SIZE/LUT_1D_SIZE (baris $lineNumber)")

        val rgb = parseDataTriplet(line, lineNumber)
        if (floatCount + 3 > expectedFloats) {
          throw CubeParseException("Jumlah baris melebihi ukuran LUT yang dideklarasikan (baris $lineNumber)")
        }
        buf[floatCount++] = rgb[0]
        buf[floatCount++] = rgb[1]
        buf[floatCount++] = rgb[2]
      }
    }

    for (c in 0..2) {
      if (domainMax[c] <= domainMin[c]) {
        throw CubeParseException("DOMAIN_MAX harus lebih besar dari DOMAIN_MIN")
      }
    }

    val rawBuf = floatBuffer ?: throw CubeParseException("File .cube tidak memiliki deklarasi ukuran LUT")
    if (floatCount != expectedFloats) {
      val actualRows = floatCount / 3
      val expectedRows = expectedFloats / 3
      throw CubeParseException("Jumlah baris LUT tidak lengkap: $actualRows dari $expectedRows baris")
    }

    val normalized1dOr3d = if (size1d != null) {
      convert1dTo3d(
        table1d = rawBuf,
        size1d = size1d,
        domainMin = domainMin,
        domainMax = domainMax,
        targetGrid = LutConstants.DEFAULT_BUILTIN_GRID_SIZE,
      )
    } else {
      val n3 = size3d!!
      normalize3dDomainAndResize(
        raw = rawBuf,
        srcGrid = n3,
        domainMin = domainMin,
        domainMax = domainMax,
      )
    }

    val hashHex = digest.digest().joinToString("") { "%02x".format(it) }
    val origGrid = size3d ?: LutConstants.DEFAULT_BUILTIN_GRID_SIZE

    return ParsedCubeResult(
      title = title,
      lutData = LutData(
        id = lutId,
        gridSize = normalized1dOr3d.first,
        rgbData = normalized1dOr3d.second,
      ),
      originalGridSize = origGrid,
      contentHash = hashHex,
      byteCount = bytesRead,
    )
  }

  fun writeCanonicalCube(
    lutData: LutData,
    title: String,
    outputStream: OutputStream,
  ) {
    outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
      writer.append("# SoftCam Canonical 3D LUT (sRGB/Rec.709)\n")
      writer.append("TITLE \"${title.replace("\"", "")}\"\n")
      writer.append("LUT_3D_SIZE ${lutData.gridSize}\n")
      writer.append("DOMAIN_MIN 0.0 0.0 0.0\n")
      writer.append("DOMAIN_MAX 1.0 1.0 1.0\n")
      val data = lutData.rgbData
      var i = 0
      while (i < data.size) {
        writer.append(
          String.format(
            Locale.US,
            "%.6f %.6f %.6f\n",
            data[i].coerceIn(0f, 1f),
            data[i + 1].coerceIn(0f, 1f),
            data[i + 2].coerceIn(0f, 1f),
          ),
        )
        i += 3
      }
    }
  }

  private fun parseTriplet(text: String, lineNumber: Int, keyword: String): FloatArray {
    val parts = text.splitWhitespace()
    if (parts.size != 3) {
      throw CubeParseException("$keyword tidak valid pada baris $lineNumber")
    }
    return FloatArray(3) { idx ->
      val v = parts[idx].toFloatOrNull()
      if (v == null || !v.isFinite()) {
        throw CubeParseException("Nilai float $keyword tidak valid pada baris $lineNumber")
      }
      v
    }
  }

  private fun parseDataTriplet(line: String, lineNumber: Int): FloatArray {
    val parts = line.splitWhitespace()
    if (parts.size != 3) {
      throw CubeParseException("Baris data harus berisi 3 angka RGB (baris $lineNumber)")
    }
    val out = FloatArray(3)
    for (i in 0..2) {
      val v = parts[i].toFloatOrNull()
      if (v == null || !v.isFinite()) {
        throw CubeParseException("Nilai float RGB tidak valid pada baris $lineNumber")
      }
      out[i] = v
    }
    return out
  }

  private fun String.splitWhitespace(): List<String> {
    val result = ArrayList<String>(3)
    var start = -1
    for (i in indices) {
      val ch = this[i]
      if (ch == ' ' || ch == '\t') {
        if (start >= 0) {
          result.add(substring(start, i))
          start = -1
        }
      } else if (start < 0) {
        start = i
      }
    }
    if (start >= 0) result.add(substring(start))
    return result
  }

  private fun convert1dTo3d(
    table1d: FloatArray,
    size1d: Int,
    domainMin: FloatArray,
    domainMax: FloatArray,
    targetGrid: Int,
  ): Pair<Int, FloatArray> {
    val out = FloatArray(targetGrid * targetGrid * targetGrid * 3)
    val maxIdx = (size1d - 1).toFloat()
    val denomR = domainMax[0] - domainMin[0]
    val denomG = domainMax[1] - domainMin[1]
    val denomB = domainMax[2] - domainMin[2]

    fun sample1d(channel: Int, x: Float): Float {
      val norm = ((x - domainMin[channel]) / when (channel) {
        0 -> denomR
        1 -> denomG
        else -> denomB
      }).coerceIn(0f, 1f)
      val pos = norm * maxIdx
      val i0 = floor(pos).toInt().coerceIn(0, size1d - 1)
      val i1 = (i0 + 1).coerceAtMost(size1d - 1)
      val t = pos - i0
      val v0 = table1d[i0 * 3 + channel]
      val v1 = table1d[i1 * 3 + channel]
      return (v0 + (v1 - v0) * t).coerceIn(0f, 1f)
    }

    var outIdx = 0
    val scale = 1f / (targetGrid - 1)
    for (b in 0 until targetGrid) {
      val fb = b * scale
      val lb = sample1d(2, fb)
      for (g in 0 until targetGrid) {
        val fg = g * scale
        val lg = sample1d(1, fg)
        for (r in 0 until targetGrid) {
          val fr = r * scale
          out[outIdx++] = sample1d(0, fr)
          out[outIdx++] = lg
          out[outIdx++] = lb
        }
      }
    }
    return targetGrid to out
  }

  private fun normalize3dDomainAndResize(
    raw: FloatArray,
    srcGrid: Int,
    domainMin: FloatArray,
    domainMax: FloatArray,
  ): Pair<Int, FloatArray> {
    val isDefaultDomain = domainMin[0] == 0f && domainMin[1] == 0f && domainMin[2] == 0f &&
      domainMax[0] == 1f && domainMax[1] == 1f && domainMax[2] == 1f
    val dstGrid = srcGrid.coerceAtMost(LutConstants.MAX_GPU_GRID_SIZE)

    if (isDefaultDomain && dstGrid == srcGrid) {
      for (i in raw.indices) {
        raw[i] = raw[i].coerceIn(0f, 1f)
      }
      return dstGrid to raw
    }

    val out = FloatArray(dstGrid * dstGrid * dstGrid * 3)
    val denomR = domainMax[0] - domainMin[0]
    val denomG = domainMax[1] - domainMin[1]
    val denomB = domainMax[2] - domainMin[2]
    val scale = 1f / (dstGrid - 1)

    var outIdx = 0
    for (b in 0 until dstGrid) {
      val nb = ((b * scale - domainMin[2]) / denomB).coerceIn(0f, 1f)
      for (g in 0 until dstGrid) {
        val ng = ((g * scale - domainMin[1]) / denomG).coerceIn(0f, 1f)
        for (r in 0 until dstGrid) {
          val nr = ((r * scale - domainMin[0]) / denomR).coerceIn(0f, 1f)
          LutProcessor.sampleTrilinearInto(raw, srcGrid, nr, ng, nb, out, outIdx)
          outIdx += 3
        }
      }
    }
    return dstGrid to out
  }
}
