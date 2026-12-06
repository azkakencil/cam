package com.example.util

import android.graphics.Bitmap
import android.util.Log
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class ImageComparisonMetrics(
  val laplacianSource: Double,
  val laplacianProcessed: Double,
  val mtf50Source: Double,
  val mtf50Processed: Double,
  val psnrDb: Double,
  val ssim: Double,
)

/**
 * Debug sharpness & image fidelity measurement module:
 * - Laplacian variance (overall edge crispness)
 * - Slanted-edge MTF50 (ISO 12233 edge spread -> line spread -> DFT @ 0.50 contrast)
 * - PSNR & SSIM fidelity comparison between raw passthrough and processed bitmaps
 */
object SharpnessBenchmark {
  private const val TAG = "SoftCamSharpness"

  fun extractLumaArray(bitmap: Bitmap): Pair<DoubleArray, Pair<Int, Int>> {
    val w = bitmap.width
    val h = bitmap.height
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val luma = DoubleArray(w * h)
    for (i in pixels.indices) {
      val c = pixels[i]
      val r = (c shr 16) and 0xFF
      val g = (c shr 8) and 0xFF
      val b = c and 0xFF
      luma[i] = 0.2126 * r + 0.7152 * g + 0.0722 * b
    }
    return luma to (w to h)
  }

  /**
   * Computes variance of discrete 3x3 4-neighbor Laplacian over normalized luminance [0..255].
   * Higher values indicate sharper high-frequency edge detail.
   */
  fun computeLaplacianVariance(luma: DoubleArray, width: Int, height: Int): Double {
    if (width < 3 || height < 3 || luma.size < width * height) return 0.0
    var sum = 0.0
    var sumSq = 0.0
    var count = 0
    for (y in 1 until height - 1) {
      val rowOffset = y * width
      for (x in 1 until width - 1) {
        val idx = rowOffset + x
        val lap = luma[idx - width] + luma[idx + width] +
          luma[idx - 1] + luma[idx + 1] - 4.0 * luma[idx]
        sum += lap
        sumSq += lap * lap
        count++
      }
    }
    if (count == 0) return 0.0
    val mean = sum / count
    return (sumSq / count - mean * mean).coerceAtLeast(0.0)
  }

  fun computeLaplacianVariance(bitmap: Bitmap): Double {
    val (luma, dims) = extractLumaArray(bitmap)
    return computeLaplacianVariance(luma, dims.first, dims.second)
  }

  /**
   * Estimates slanted-edge MTF50 (cycles per pixel, normalized to Nyquist 0.5) using an ISO 12233
   * style oversampled Edge Spread Function (ESF) -> Line Spread Function (LSF) -> Hamming window -> DFT.
   * Returns a value in [0.0, 0.5], where ~0.35-0.48 indicates crisp detail and lower values indicate blur.
   */
  fun computeSlantedEdgeMtf50(luma: DoubleArray, width: Int, height: Int): Double {
    if (width < 8 || height < 8 || luma.size < width * height) return 0.0

    // Locate strongest edge orientation via Sobel gradients
    var gxSum = 0.0
    var gySum = 0.0
    var gradEnergy = 0.0
    for (y in 1 until height - 1) {
      val rPrev = (y - 1) * width
      val rCurr = y * width
      val rNext = (y + 1) * width
      for (x in 1 until width - 1) {
        val gx = -luma[rPrev + x - 1] + luma[rPrev + x + 1] -
          2.0 * luma[rCurr + x - 1] + 2.0 * luma[rCurr + x + 1] -
          luma[rNext + x - 1] + luma[rNext + x + 1]
        val gy = -luma[rPrev + x - 1] - 2.0 * luma[rPrev + x] - luma[rPrev + x + 1] +
          luma[rNext + x - 1] + 2.0 * luma[rNext + x] + luma[rNext + x + 1]
        val mag = sqrt(gx * gx + gy * gy)
        if (mag > 4.0) {
          // Align gradient directions modulo pi using doubled angle vector
          val weight = mag
          gxSum += weight * gx
          gySum += weight * gy
          gradEnergy += weight
        }
      }
    }
    if (gradEnergy <= 1e-3) return 0.0

    val angle = atan2(gySum, gxSum)
    val nx = cos(angle)
    val ny = sin(angle)

    // Find intensity-weighted centroid of gradient to center distance projection
    var cx = 0.0
    var cy = 0.0
    var wSum = 0.0
    for (y in 1 until height - 1) {
      val rCurr = y * width
      for (x in 1 until width - 1) {
        val gx = luma[rCurr + x + 1] - luma[rCurr + x - 1]
        val gy = luma[(y + 1) * width + x] - luma[(y - 1) * width + x]
        val mag = sqrt(gx * gx + gy * gy)
        if (mag > 4.0) {
          cx += x * mag
          cy += y * mag
          wSum += mag
        }
      }
    }
    if (wSum <= 1e-3) return 0.0
    cx /= wSum
    cy /= wSum

    // Project pixels along edge normal into 4x oversampled bins spanning [-12, +12] pixels
    val oversample = 4
    val halfSpanPx = 10
    val binCount = halfSpanPx * 2 * oversample + 1
    val binSums = DoubleArray(binCount)
    val binCounts = IntArray(binCount)
    for (y in 0 until height) {
      val rowOffset = y * width
      for (x in 0 until width) {
        val distPx = (x - cx) * nx + (y - cy) * ny
        val bin = ((distPx + halfSpanPx) * oversample).roundToInt()
        if (bin in 0 until binCount) {
          binSums[bin] += luma[rowOffset + x]
          binCounts[bin]++
        }
      }
    }

    val esf = DoubleArray(binCount)
    var lastValid = luma.first()
    for (i in 0 until binCount) {
      if (binCounts[i] > 0) {
        lastValid = binSums[i] / binCounts[i]
      }
      esf[i] = lastValid
    }
    // Backfill leading empty bins
    var firstValidIdx = 0
    while (firstValidIdx < binCount && binCounts[firstValidIdx] == 0) firstValidIdx++
    if (firstValidIdx in 1 until binCount) {
      for (i in 0 until firstValidIdx) esf[i] = esf[firstValidIdx]
    }

    // Discrete derivative -> Line Spread Function (LSF)
    val lsfLen = binCount - 1
    if (lsfLen < 8) return 0.0
    val lsf = DoubleArray(lsfLen)
    var lsfPeakIdx = 0
    var lsfPeakAbs = -1.0
    for (i in 0 until lsfLen) {
      lsf[i] = esf[i + 1] - esf[i]
      val mag = abs(lsf[i])
      if (mag > lsfPeakAbs) {
        lsfPeakAbs = mag
        lsfPeakIdx = i
      }
    }
    if (lsfPeakAbs <= 1e-6) return 0.0

    // Center Hamming window around LSF peak
    val winRadius = minOf(lsfPeakIdx, lsfLen - 1 - lsfPeakIdx, 20).coerceAtLeast(4)
    val winStart = (lsfPeakIdx - winRadius).coerceAtLeast(0)
    val winEnd = (lsfPeakIdx + winRadius).coerceAtMost(lsfLen - 1)
    val winN = winEnd - winStart + 1
    val windowed = DoubleArray(winN)
    var area = 0.0
    for (i in 0 until winN) {
      val w = if (winN > 1) {
        0.54 - 0.46 * cos(2.0 * PI * i / (winN - 1))
      } else 1.0
      val v = lsf[winStart + i] * w
      windowed[i] = v
      area += v
    }
    val dcMag = abs(area)
    if (dcMag <= 1e-6) return 0.0

    // Compute normalized MTF curve for frequencies 0 .. 0.5 cycles/pixel
    val steps = 100
    var prevFreq = 0.0
    var prevMtf = 1.0
    for (s in 1..steps) {
      val freqCpp = 0.5 * s / steps // cycles per original pixel
      val freqPerBin = freqCpp / oversample
      var re = 0.0
      var im = 0.0
      for (n in 0 until winN) {
        val phase = 2.0 * PI * freqPerBin * n
        re += windowed[n] * cos(phase)
        im -= windowed[n] * sin(phase)
      }
      val mtf = (sqrt(re * re + im * im) / dcMag).coerceIn(0.0, 1.5)
      if (mtf <= 0.5) {
        val frac = if (prevMtf > mtf) ((prevMtf - 0.5) / (prevMtf - mtf)).coerceIn(0.0, 1.0) else 0.0
        return (prevFreq + frac * (freqCpp - prevFreq)).coerceIn(0.0, 0.5)
      }
      prevFreq = freqCpp
      prevMtf = mtf
    }
    return 0.5
  }

  fun computeSlantedEdgeMtf50(bitmap: Bitmap): Double {
    val (luma, dims) = extractLumaArray(bitmap)
    return computeSlantedEdgeMtf50(luma, dims.first, dims.second)
  }

  /**
   * Computes global PSNR (dB) and structural similarity index (SSIM) between two equal-dimension luma buffers.
   */
  fun computePsnrAndSsim(
    refLuma: DoubleArray,
    testLuma: DoubleArray,
    width: Int,
    height: Int,
  ): Pair<Double, Double> {
    val n = width * height
    if (n <= 0 || refLuma.size < n || testLuma.size < n) return 0.0 to 0.0

    var mseSum = 0.0
    var meanRef = 0.0
    var meanTest = 0.0
    for (i in 0 until n) {
      val a = refLuma[i]
      val b = testLuma[i]
      val diff = a - b
      mseSum += diff * diff
      meanRef += a
      meanTest += b
    }
    meanRef /= n
    meanTest /= n
    val mse = mseSum / n
    val psnr = if (mse <= 1e-9) 99.0 else 10.0 * kotlin.math.log10((255.0 * 255.0) / mse)

    var varRef = 0.0
    var varTest = 0.0
    var cov = 0.0
    for (i in 0 until n) {
      val da = refLuma[i] - meanRef
      val db = testLuma[i] - meanTest
      varRef += da * da
      varTest += db * db
      cov += da * db
    }
    varRef /= n
    varTest /= n
    cov /= n

    val c1 = (0.01 * 255.0) * (0.01 * 255.0)
    val c2 = (0.03 * 255.0) * (0.03 * 255.0)
    val ssimNum = (2.0 * meanRef * meanTest + c1) * (2.0 * cov + c2)
    val ssimDen = (meanRef * meanRef + meanTest * meanTest + c1) * (varRef + varTest + c2)
    val ssim = if (ssimDen > 1e-9) (ssimNum / ssimDen).coerceIn(-1.0, 1.0) else 1.0

    return psnr to ssim
  }

  fun compareBitmaps(
    rawPassthrough: Bitmap,
    processed: Bitmap,
  ): ImageComparisonMetrics {
    val (lumaA, dimsA) = extractLumaArray(rawPassthrough)
    val (lumaB, dimsB) = extractLumaArray(processed)
    val lapA = computeLaplacianVariance(lumaA, dimsA.first, dimsA.second)
    val lapB = computeLaplacianVariance(lumaB, dimsB.first, dimsB.second)
    val mtfA = computeSlantedEdgeMtf50(lumaA, dimsA.first, dimsA.second)
    val mtfB = computeSlantedEdgeMtf50(lumaB, dimsB.first, dimsB.second)
    val (psnr, ssim) = if (dimsA == dimsB) {
      computePsnrAndSsim(lumaA, lumaB, dimsA.first, dimsA.second)
    } else {
      0.0 to 0.0
    }
    return ImageComparisonMetrics(
      laplacianSource = lapA,
      laplacianProcessed = lapB,
      mtf50Source = mtfA,
      mtf50Processed = mtfB,
      psnrDb = psnr,
      ssim = ssim,
    )
  }

  fun logComparison(
    label: String,
    rawPassthrough: Bitmap,
    processed: Bitmap,
  ): ImageComparisonMetrics {
    val metrics = compareBitmaps(rawPassthrough, processed)
    Log.d(
      TAG,
      "[$label] lapRaw=${"%.1f".format(metrics.laplacianSource)} lapProc=${"%.1f".format(metrics.laplacianProcessed)} " +
        "mtf50Raw=${"%.3f".format(metrics.mtf50Source)} mtf50Proc=${"%.3f".format(metrics.mtf50Processed)} " +
        "psnr=${"%.2f".format(metrics.psnrDb)}dB ssim=${"%.4f".format(metrics.ssim)}",
    )
    return metrics
  }
}
