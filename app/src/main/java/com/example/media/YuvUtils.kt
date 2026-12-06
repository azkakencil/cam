package com.example.media

import android.media.Image
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Target YUV_420_888 tightly-packed memory layouts for ring buffering and MediaCodec feeding.
 */
enum class YuvTargetLayout {
  /** Y plane followed by interleaved U, V plane (CbCr). */
  NV12,
  /** Y plane followed by planar U plane, then planar V plane (YU12). */
  I420,
}

data class TimestampedFrameMeta(
  val timestampNs: Long,
  val width: Int,
  val height: Int,
  val rotationDegrees: Int,
  val isMirrored: Boolean,
)

/**
 * Pure, allocation-conscious YUV_420_888 conversion & stride-safe copy utilities.
 * Respects rowStride and pixelStride on Y, U, and V planes so frames never slant or turn green.
 */
object YuvUtils {

  fun yuv420SizeBytes(width: Int, height: Int): Int {
    require(width > 0 && height > 0 && width % 2 == 0 && height % 2 == 0) {
      "YUV420 dimensions must be positive and even: ${width}x${height}"
    }
    return width * height * 3 / 2
  }

  /**
   * Computes even-aligned crop bounds inside [srcWidth] x [srcHeight] from an optional [cropRect].
   * Returns (left, top, width, height) all aligned to multiples of 2 so 4:2:0 chroma remains exact.
   */
  fun computeAlignedCropRect(
    srcWidth: Int,
    srcHeight: Int,
    cropLeftRaw: Int = 0,
    cropTopRaw: Int = 0,
    cropRightRaw: Int = srcWidth,
    cropBottomRaw: Int = srcHeight,
  ): IntArray {
    val maxW = (srcWidth / 2) * 2
    val maxH = (srcHeight / 2) * 2
    if (maxW < 2 || maxH < 2) return intArrayOf(0, 0, 2, 2)

    val valid = cropRightRaw > cropLeftRaw + 1 &&
      cropBottomRaw > cropTopRaw + 1 &&
      cropLeftRaw >= 0 && cropTopRaw >= 0 &&
      cropRightRaw <= srcWidth && cropBottomRaw <= srcHeight

    if (!valid) return intArrayOf(0, 0, maxW, maxH)

    val left = ((cropLeftRaw / 2) * 2).coerceIn(0, maxW - 2)
    val top = ((cropTopRaw / 2) * 2).coerceIn(0, maxH - 2)
    val right = ((cropRightRaw / 2) * 2).coerceIn(left + 2, maxW)
    val bottom = ((cropBottomRaw / 2) * 2).coerceIn(top + 2, maxH)
    return intArrayOf(left, top, right - left, bottom - top)
  }

  /**
   * Computes optimal even target dimensions bounded by [maxLongEdge] using a single uniform scale factor,
   * picking the nearest even integer pair that minimizes aspect-ratio distortion.
   */
  fun computeTargetDimensions(srcWidth: Int, srcHeight: Int, maxLongEdge: Int): Pair<Int, Int> {
    val safeW = (srcWidth / 2) * 2
    val safeH = (srcHeight / 2) * 2
    if (safeW < 16 || safeH < 16) return 16 to 16
    val longEdge = maxOf(safeW, safeH)
    if (longEdge <= maxLongEdge) return safeW to safeH

    val scale = maxLongEdge.toDouble() / longEdge.toDouble()
    val idealW = safeW * scale
    val idealH = safeH * scale
    val targetRatio = safeW.toDouble() / safeH.toDouble()

    val wCandidates = listOf(
      ((idealW.toInt() / 2) * 2).coerceIn(16, maxLongEdge),
      (((idealW.toInt() + 1) / 2) * 2).coerceIn(16, maxLongEdge),
    ).distinct()
    val hCandidates = listOf(
      ((idealH.toInt() / 2) * 2).coerceIn(16, maxLongEdge),
      (((idealH.toInt() + 1) / 2) * 2).coerceIn(16, maxLongEdge),
    ).distinct()

    var bestW = wCandidates.first()
    var bestH = hCandidates.first()
    var bestRatioErr = Double.MAX_VALUE
    for (wc in wCandidates) {
      for (hc in hCandidates) {
        if (maxOf(wc, hc) > maxLongEdge) continue
        val err = abs((wc.toDouble() / hc.toDouble()) - targetRatio)
        if (err < bestRatioErr) {
          bestRatioErr = err
          bestW = wc
          bestH = hc
        }
      }
    }
    return bestW to bestH
  }

  /**
   * Copies an [ImageProxy] (YUV_420_888) respecting its [ImageProxy.getCropRect], rowStride, and pixelStride
   * into a tightly packed [layout] byte buffer, scaling uniformly if [dstWidth]/[dstHeight] differ and
   * applying horizontal upright mirror when [mirrorForUprightFront] is true.
   */
  fun copyImageProxyToTightYuv(
    image: ImageProxy,
    dstWidth: Int,
    dstHeight: Int,
    layout: YuvTargetLayout,
    mirrorForUprightFront: Boolean,
    reuseBuffer: ByteArray? = null,
  ): ByteArray? {
    if (image.planes.size < 3) return null
    val srcW = image.width
    val srcH = image.height
    if (srcW < 2 || srcH < 2) return null

    val crop = image.cropRect
    val aligned = computeAlignedCropRect(
      srcWidth = srcW,
      srcHeight = srcH,
      cropLeftRaw = crop.left,
      cropTopRaw = crop.top,
      cropRightRaw = crop.right,
      cropBottomRaw = crop.bottom,
    )

    val yPlane = image.planes[0]
    val uPlane = image.planes[1]
    val vPlane = image.planes[2]

    val rot = ((image.imageInfo.rotationDegrees % 360) + 360) % 360
    val flipSensorX = mirrorForUprightFront && (rot == 0 || rot == 180)
    val flipSensorY = mirrorForUprightFront && (rot == 90 || rot == 270)

    return copyRawYuvPlanesToTightBuffer(
      srcWidth = srcW,
      srcHeight = srcH,
      dstWidth = dstWidth,
      dstHeight = dstHeight,
      yBuffer = yPlane.buffer.duplicate().apply { rewind() },
      yRowStride = yPlane.rowStride,
      yPixelStride = yPlane.pixelStride,
      uBuffer = uPlane.buffer.duplicate().apply { rewind() },
      uRowStride = uPlane.rowStride,
      uPixelStride = uPlane.pixelStride,
      vBuffer = vPlane.buffer.duplicate().apply { rewind() },
      vRowStride = vPlane.rowStride,
      vPixelStride = vPlane.pixelStride,
      layout = layout,
      flipX = flipSensorX,
      flipY = flipSensorY,
      reuseBuffer = reuseBuffer,
      srcCropLeft = aligned[0],
      srcCropTop = aligned[1],
      srcCropWidth = aligned[2],
      srcCropHeight = aligned[3],
    )
  }

  /**
   * Stride-safe copy from arbitrary Y/U/V ByteBuffers into a tightly packed NV12 or I420 [ByteArray].
   * Supports sub-rectangle cropping ([srcCropLeft], [srcCropTop], [srcCropWidth], [srcCropHeight]),
   * scaling, and mirroring while respecting rowStride and pixelStride across all planes.
   */
  fun copyRawYuvPlanesToTightBuffer(
    srcWidth: Int,
    srcHeight: Int,
    dstWidth: Int = (srcWidth / 2) * 2,
    dstHeight: Int = (srcHeight / 2) * 2,
    yBuffer: ByteBuffer,
    yRowStride: Int,
    yPixelStride: Int,
    uBuffer: ByteBuffer,
    uRowStride: Int,
    uPixelStride: Int,
    vBuffer: ByteBuffer,
    vRowStride: Int,
    vPixelStride: Int,
    layout: YuvTargetLayout = YuvTargetLayout.NV12,
    flipX: Boolean = false,
    flipY: Boolean = false,
    reuseBuffer: ByteArray? = null,
    srcCropLeft: Int = 0,
    srcCropTop: Int = 0,
    srcCropWidth: Int = (srcWidth / 2) * 2,
    srcCropHeight: Int = (srcHeight / 2) * 2,
  ): ByteArray? {
    val evenDstW = (dstWidth / 2) * 2
    val evenDstH = (dstHeight / 2) * 2
    val cropW = (srcCropWidth / 2) * 2
    val cropH = (srcCropHeight / 2) * 2
    val cropLeft = (srcCropLeft / 2) * 2
    val cropTop = (srcCropTop / 2) * 2
    if (evenDstW <= 0 || evenDstH <= 0 || cropW <= 0 || cropH <= 0 || srcWidth <= 0 || srcHeight <= 0) {
      return null
    }

    val requiredSize = evenDstW * evenDstH * 3 / 2
    val out = if (reuseBuffer != null && reuseBuffer.size == requiredSize) {
      reuseBuffer
    } else {
      ByteArray(requiredSize)
    }

    val yLimit = yBuffer.limit()
    val uLimit = uBuffer.limit()
    val vLimit = vBuffer.limit()
    val isFullFrameSameDims = (cropLeft == 0 && cropTop == 0 && cropW == evenDstW && cropH == evenDstH)

    // Fast path when uncropped, no scaling, no mirroring, and tight Y rowStride
    if (isFullFrameSameDims && !flipX && !flipY && yPixelStride == 1 && yRowStride == evenDstW) {
      val yBytes = evenDstW * evenDstH
      if (yLimit >= yBytes) {
        yBuffer.position(0)
        yBuffer.get(out, 0, yBytes)
      } else {
        copyLumaGeneral(
          yBuffer, yLimit, yRowStride, yPixelStride,
          cropLeft, cropTop, cropW, cropH,
          evenDstW, evenDstH, false, false, out,
        )
      }
    } else {
      copyLumaGeneral(
        yBuffer = yBuffer,
        yLimit = yLimit,
        yRowStride = yRowStride,
        yPixelStride = yPixelStride,
        cropLeft = cropLeft,
        cropTop = cropTop,
        cropWidth = cropW,
        cropHeight = cropH,
        dstWidth = evenDstW,
        dstHeight = evenDstH,
        flipX = flipX,
        flipY = flipY,
        out = out,
      )
    }

    val cropChromaLeft = cropLeft / 2
    val cropChromaTop = cropTop / 2
    val cropChromaW = cropW / 2
    val cropChromaH = cropH / 2
    val dstChromaW = evenDstW / 2
    val dstChromaH = evenDstH / 2
    val sameChromaDims = (cropChromaW == dstChromaW && cropChromaH == dstChromaH)
    val yPlaneSize = evenDstW * evenDstH
    val uPlaneSize = dstChromaW * dstChromaH

    for (dy in 0 until dstChromaH) {
      val mappedDy = if (flipY) (dstChromaH - 1 - dy) else dy
      val sy = cropChromaTop + if (sameChromaDims) mappedDy else (mappedDy * cropChromaH) / dstChromaH
      val uRowBase = sy * uRowStride
      val vRowBase = sy * vRowStride

      for (dx in 0 until dstChromaW) {
        val mappedDx = if (flipX) (dstChromaW - 1 - dx) else dx
        val sx = cropChromaLeft + if (sameChromaDims) mappedDx else (mappedDx * cropChromaW) / dstChromaW

        val uOffset = uRowBase + sx * uPixelStride
        val vOffset = vRowBase + sx * vPixelStride
        val uVal = if (uOffset in 0 until uLimit) uBuffer.get(uOffset) else 128.toByte()
        val vVal = if (vOffset in 0 until vLimit) vBuffer.get(vOffset) else 128.toByte()

        val dstIdx = dy * dstChromaW + dx
        when (layout) {
          YuvTargetLayout.NV12 -> {
            val pos = yPlaneSize + dstIdx * 2
            out[pos] = uVal
            out[pos + 1] = vVal
          }
          YuvTargetLayout.I420 -> {
            out[yPlaneSize + dstIdx] = uVal
            out[yPlaneSize + uPlaneSize + dstIdx] = vVal
          }
        }
      }
    }
    return out
  }

  private fun copyLumaGeneral(
    yBuffer: ByteBuffer,
    yLimit: Int,
    yRowStride: Int,
    yPixelStride: Int,
    cropLeft: Int,
    cropTop: Int,
    cropWidth: Int,
    cropHeight: Int,
    dstWidth: Int,
    dstHeight: Int,
    flipX: Boolean,
    flipY: Boolean,
    out: ByteArray,
  ) {
    val sameDims = (cropWidth == dstWidth && cropHeight == dstHeight)
    val canRowBlockCopy = sameDims && !flipX && yPixelStride == 1

    for (dy in 0 until dstHeight) {
      val mappedDy = if (flipY) (dstHeight - 1 - dy) else dy
      val sy = cropTop + if (sameDims) mappedDy else (mappedDy * cropHeight) / dstHeight
      val rowBase = sy * yRowStride
      val outRowOffset = dy * dstWidth

      if (canRowBlockCopy && rowBase + cropLeft + dstWidth <= yLimit) {
        yBuffer.position(rowBase + cropLeft)
        yBuffer.get(out, outRowOffset, dstWidth)
      } else {
        for (dx in 0 until dstWidth) {
          val mappedDx = if (flipX) (dstWidth - 1 - dx) else dx
          val sx = cropLeft + if (sameDims) mappedDx else (mappedDx * cropWidth) / dstWidth
          val offset = rowBase + sx * yPixelStride
          out[outRowOffset + dx] = if (offset in 0 until yLimit) yBuffer.get(offset) else 0
        }
      }
    }
  }

  /**
   * Converts tightly packed NV12 bytes into tightly packed I420 bytes (or returns same array if target is NV12).
   */
  fun convertNv12ToI420(nv12: ByteArray, width: Int, height: Int, reuseOut: ByteArray? = null): ByteArray {
    val ySize = width * height
    val chromaCount = (width / 2) * (height / 2)
    val expected = ySize + chromaCount * 2
    val out = if (reuseOut != null && reuseOut.size == expected) reuseOut else ByteArray(expected)
    System.arraycopy(nv12, 0, out, 0, ySize)
    var uvPos = ySize
    for (i in 0 until chromaCount) {
      out[ySize + i] = nv12[uvPos]
      out[ySize + chromaCount + i] = nv12[uvPos + 1]
      uvPos += 2
    }
    return out
  }

  /**
   * Writes a tightly packed NV12 buffer directly into a MediaCodec input [Image] respecting
   * the encoder's actual [Image.Plane] rowStride and pixelStride.
   */
  fun writeTightNv12ToCodecImage(nv12: ByteArray, width: Int, height: Int, targetImage: Image): Boolean {
    val planes = targetImage.planes
    if (planes.size < 3) return false

    val yPlane = planes[0]
    val uPlane = planes[1]
    val vPlane = planes[2]

    // Copy Y row-by-row
    val yBuf = yPlane.buffer
    val yRowStride = yPlane.rowStride
    val yPixelStride = yPlane.pixelStride
    yBuf.clear()
    if (yPixelStride == 1 && yRowStride == width) {
      yBuf.put(nv12, 0, width * height)
    } else {
      for (row in 0 until height) {
        val srcRow = row * width
        val dstRow = row * yRowStride
        if (yPixelStride == 1) {
          yBuf.position(dstRow)
          yBuf.put(nv12, srcRow, width)
        } else {
          for (col in 0 until width) {
            yBuf.put(dstRow + col * yPixelStride, nv12[srcRow + col])
          }
        }
      }
    }

    // Copy U and V row-by-row from tightly interleaved NV12 UV plane
    val chromaW = width / 2
    val chromaH = height / 2
    val uvSrcBase = width * height
    val uBuf = uPlane.buffer
    val vBuf = vPlane.buffer
    val uRowStride = uPlane.rowStride
    val uPixelStride = uPlane.pixelStride
    val vRowStride = vPlane.rowStride
    val vPixelStride = vPlane.pixelStride
    uBuf.clear()
    vBuf.clear()

    for (row in 0 until chromaH) {
      val srcRow = uvSrcBase + row * chromaW * 2
      val uDstRow = row * uRowStride
      val vDstRow = row * vRowStride
      for (col in 0 until chromaW) {
        val uVal = nv12[srcRow + col * 2]
        val vVal = nv12[srcRow + col * 2 + 1]
        val uPos = uDstRow + col * uPixelStride
        val vPos = vDstRow + col * vPixelStride
        if (uPos < uBuf.limit()) uBuf.put(uPos, uVal)
        if (vPos < vBuf.limit()) vBuf.put(vPos, vVal)
      }
    }
    return true
  }

  /**
   * Trims a timestamped ring buffer in-place so all retained items fall within [retentionNs]
   * of [latestTimestampNs] and count stays within [maxFrames], returning evicted buffers to [onEvict].
   */
  fun <T> trimRingBufferByTimestamp(
    buffer: ArrayDeque<T>,
    latestTimestampNs: Long,
    retentionNs: Long,
    maxFrames: Int,
    timestampSelector: (T) -> Long,
    onEvict: (T) -> Unit = {},
  ) {
    val cutoffNs = latestTimestampNs - retentionNs
    while (buffer.isNotEmpty()) {
      val first = buffer.first()
      val expired = timestampSelector(first) < cutoffNs
      val overCap = buffer.size > maxFrames
      val nonMonotonicJump = abs(latestTimestampNs - timestampSelector(first)) > retentionNs * 4L
      if (expired || overCap || nonMonotonicJump) {
        buffer.removeFirst()
        onEvict(first)
      } else {
        break
      }
    }
  }
}
