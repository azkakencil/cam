package com.example.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.example.settings.AspectRatioOption
import com.example.settings.PhotoFormat
import com.example.settings.PhotoQualityPreset
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Menangani penyimpanan foto still tanpa degradasi (zero re-encode passthrough) jika tidak ada
 * transformasi piksel (LUT, watermark, bokeh perangkat lunak, atau crop 1:1), serta menjaga
 * keutuhan EXIF, ICC profile/ColorSpace, dan kompresi tinggi 97–100 saat re-encode diperlukan.
 */
object LosslessStillSaver {

  val PRESERVED_EXIF_TAGS: Array<String> = arrayOf(
    ExifInterface.TAG_DATETIME,
    ExifInterface.TAG_DATETIME_ORIGINAL,
    ExifInterface.TAG_DATETIME_DIGITIZED,
    ExifInterface.TAG_SUBSEC_TIME,
    ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
    ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
    ExifInterface.TAG_OFFSET_TIME,
    ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
    ExifInterface.TAG_MAKE,
    ExifInterface.TAG_MODEL,
    ExifInterface.TAG_LENS_MAKE,
    ExifInterface.TAG_LENS_MODEL,
    ExifInterface.TAG_EXPOSURE_TIME,
    ExifInterface.TAG_F_NUMBER,
    ExifInterface.TAG_APERTURE_VALUE,
    ExifInterface.TAG_SHUTTER_SPEED_VALUE,
    ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
    ExifInterface.TAG_FOCAL_LENGTH,
    ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
    ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
    ExifInterface.TAG_WHITE_BALANCE,
    ExifInterface.TAG_FLASH,
    ExifInterface.TAG_METERING_MODE,
    ExifInterface.TAG_LIGHT_SOURCE,
    ExifInterface.TAG_SCENE_TYPE,
    ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
    ExifInterface.TAG_COLOR_SPACE,
    ExifInterface.TAG_SOFTWARE,
    ExifInterface.TAG_GPS_LATITUDE,
    ExifInterface.TAG_GPS_LATITUDE_REF,
    ExifInterface.TAG_GPS_LONGITUDE,
    ExifInterface.TAG_GPS_LONGITUDE_REF,
    ExifInterface.TAG_GPS_ALTITUDE,
    ExifInterface.TAG_GPS_ALTITUDE_REF,
    ExifInterface.TAG_GPS_TIMESTAMP,
    ExifInterface.TAG_GPS_DATESTAMP,
  )

  fun canUseRawJpegPassthrough(
    format: PhotoFormat,
    needsCpuLut: Boolean,
    needsWatermark: Boolean,
    needsSoftwareBokeh: Boolean,
    needsAspectCrop1x1: Boolean,
    mirrorFrontPixels: Boolean,
    needsHalCropRect: Boolean,
  ): Boolean {
    if (format == PhotoFormat.HEIF) return false
    if (needsCpuLut || needsWatermark || needsSoftwareBokeh) return false
    if (needsAspectCrop1x1 || mirrorFrontPixels || needsHalCropRect) return false
    return true
  }

  fun resolveEffectiveJpegQuality(
    preset: PhotoQualityPreset,
    format: PhotoFormat,
  ): Int = when (format) {
    PhotoFormat.JPEG_ULTRA_HDR -> 100
    PhotoFormat.JPEG -> preset.jpegQuality.coerceIn(96, 100)
    PhotoFormat.HEIF -> 95
  }

  fun decodeHighPrecisionBitmap(bytes: ByteArray): Bitmap? {
    val opts = BitmapFactory.Options().apply {
      inPreferredConfig = Bitmap.Config.ARGB_8888
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        // Biarkan decoder mempertahankan gamut lebar / Display P3 bila tertanam di ICC profile
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
      }
    }
    return runCatching {
      BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.recoverCatching {
      BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
  }

  fun encodeBitmapWithPreservedMetadata(
    cacheDir: File,
    bitmap: Bitmap,
    originalJpegBytes: ByteArray?,
    jpegQuality: Int,
    ensureNormalOrientation: Boolean = true,
  ): ByteArray {
    val tmp = File(cacheDir, "lossless_tmp_${System.nanoTime()}.jpg")
    val clampedQuality = jpegQuality.coerceIn(95, 100)
    return try {
      FileOutputStream(tmp).use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, clampedQuality, out)
      }
      if (originalJpegBytes != null && originalJpegBytes.isNotEmpty()) {
        copyExifAttributes(originalJpegBytes, tmp, ensureNormalOrientation)
      }
      tmp.readBytes()
    } finally {
      tmp.delete()
    }
  }

  fun writeRawJpegWithOrientationFallback(
    cacheDir: File,
    rawJpegBytes: ByteArray,
    rotationDegrees: Int,
    mirrorFront: Boolean,
  ): File? {
    val tmp = File(cacheDir, "raw_pass_${System.nanoTime()}.jpg")
    return try {
      FileOutputStream(tmp).use { it.write(rawJpegBytes) }
      // Jika kamera depan atau orientasi perlu diselaraskan tanpa re-encode piksel, cukup perbarui tag EXIF
      if (mirrorFront) {
        runCatching {
          val exif = ExifInterface(tmp)
          val current = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
          val flipped = flipExifHorizontally(current)
          exif.setAttribute(ExifInterface.TAG_ORIENTATION, flipped.toString())
          exif.saveAttributes()
        }
      } else if (rotationDegrees != 0) {
        runCatching {
          val exif = ExifInterface(tmp)
          val existing = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
          if (existing == ExifInterface.ORIENTATION_UNDEFINED || existing == ExifInterface.ORIENTATION_NORMAL) {
            val mapped = degreesToExifOrientation(rotationDegrees)
            if (mapped != ExifInterface.ORIENTATION_NORMAL) {
              exif.setAttribute(ExifInterface.TAG_ORIENTATION, mapped.toString())
              exif.saveAttributes()
            }
          }
        }
      }
      tmp
    } catch (_: Throwable) {
      tmp.delete()
      null
    }
  }

  fun copyExifAttributes(
    originalJpegBytes: ByteArray,
    destinationFile: File,
    ensureNormalOrientation: Boolean = true,
  ) {
    runCatching {
      val srcExif = ExifInterface(ByteArrayInputStream(originalJpegBytes))
      val dstExif = ExifInterface(destinationFile)
      for (tag in PRESERVED_EXIF_TAGS) {
        val value = srcExif.getAttribute(tag)
        if (value != null) {
          dstExif.setAttribute(tag, value)
        }
      }
      if (ensureNormalOrientation) {
        dstExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
      } else {
        srcExif.getAttribute(ExifInterface.TAG_ORIENTATION)?.let {
          dstExif.setAttribute(ExifInterface.TAG_ORIENTATION, it)
        }
      }
      dstExif.saveAttributes()
    }
  }

  fun needsAspectCrop1x1(width: Int, height: Int, targetAspect: AspectRatioOption): Boolean {
    if (targetAspect != AspectRatioOption.RATIO_1_1) return false
    return kotlin.math.abs(width - height) > 2
  }

  internal fun degreesToExifOrientation(rotationDegrees: Int): Int {
    val norm = ((rotationDegrees % 360) + 360) % 360
    return when (norm) {
      90 -> ExifInterface.ORIENTATION_ROTATE_90
      180 -> ExifInterface.ORIENTATION_ROTATE_180
      270 -> ExifInterface.ORIENTATION_ROTATE_270
      else -> ExifInterface.ORIENTATION_NORMAL
    }
  }

  internal fun flipExifHorizontally(orientation: Int): Int = when (orientation) {
    ExifInterface.ORIENTATION_NORMAL, ExifInterface.ORIENTATION_UNDEFINED -> ExifInterface.ORIENTATION_FLIP_HORIZONTAL
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> ExifInterface.ORIENTATION_NORMAL
    ExifInterface.ORIENTATION_ROTATE_90 -> ExifInterface.ORIENTATION_TRANSVERSE
    ExifInterface.ORIENTATION_TRANSVERSE -> ExifInterface.ORIENTATION_ROTATE_90
    ExifInterface.ORIENTATION_ROTATE_180 -> ExifInterface.ORIENTATION_FLIP_VERTICAL
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> ExifInterface.ORIENTATION_ROTATE_180
    ExifInterface.ORIENTATION_ROTATE_270 -> ExifInterface.ORIENTATION_TRANSPOSE
    ExifInterface.ORIENTATION_TRANSPOSE -> ExifInterface.ORIENTATION_ROTATE_270
    else -> ExifInterface.ORIENTATION_FLIP_HORIZONTAL
  }
}
