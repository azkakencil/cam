package com.example.media.gallery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import coil.ImageLoader
import coil.decode.DataSource
import coil.disk.DiskCache
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.memory.MemoryCache
import coil.request.Options
import coil.size.pxOrElse
import com.example.media.StillImageProcessor
import kotlin.math.max
import kotlin.math.roundToInt

data class GalleryThumbRequest(
  val uri: Uri,
  val isVideo: Boolean,
  val targetPx: Int = 420,
)

/**
 * Pure math helpers for crisp Gallery thumbnail sizing, cache keying, and zoomed tile regions.
 */
object GalleryThumbMath {
  fun computeCacheKey(uri: String, isVideo: Boolean, targetPx: Int): String {
    return "$uri|$isVideo|$targetPx"
  }

  /**
   * Preserves original aspect ratio while sizing slightly above requested grid cell edge (oversample)
   * without ever upscaling beyond native source dimensions.
   */
  fun computeAspectPreservingTargetSize(
    srcW: Int,
    srcH: Int,
    reqW: Int,
    reqH: Int,
    oversample: Float = 1.15f,
  ): Pair<Int, Int> {
    if (srcW <= 0 || srcH <= 0) return reqW.coerceAtLeast(32) to reqH.coerceAtLeast(32)
    val scaleX = (reqW * oversample) / srcW.toFloat()
    val scaleY = (reqH * oversample) / srcH.toFloat()
    // For CenterCrop grid cells, ensure short edge covers req box while keeping aspect ratio intact
    val scale = max(scaleX, scaleY).coerceAtMost(1.0f)
    val dstW = (srcW * scale).roundToInt().coerceIn(32, srcW)
    val dstH = (srcH * scale).roundToInt().coerceIn(32, srcH)
    return dstW to dstH
  }
}

object GalleryViewerTileMath {
  fun computeRegionSampleSize(
    regionW: Int,
    regionH: Int,
    maxTileEdgePx: Int = 1920,
  ): Int {
    if (regionW <= 0 || regionH <= 0) return 1
    var sample = 1
    while (max(regionW / sample, regionH / sample) > maxTileEdgePx) {
      sample *= 2
    }
    return sample
  }

  /**
   * Maps a normalized viewport rectangle [left, top, right, bottom] in displayed (EXIF-upright) space
   * back to raw pixel coordinates [left, top, right, bottom] in the unrotated JPEG/HEIC stream
   * for BitmapRegionDecoder.
   */
  fun mapNormalizedViewportToSensorRect(
    normLeft: Float,
    normTop: Float,
    normRight: Float,
    normBottom: Float,
    rawW: Int,
    rawH: Int,
    exifOrientation: Int,
  ): IntArray {
    if (rawW <= 0 || rawH <= 0) return intArrayOf(0, 0, 1, 1)
    val l = normLeft.coerceIn(0f, 1f)
    val t = normTop.coerceIn(0f, 1f)
    val r = normRight.coerceIn(l, 1f)
    val b = normBottom.coerceIn(t, 1f)

    // Transform displayed normalized coordinates -> unrotated sensor normalized coordinates
    val (sl, st, sr, sb) = when (exifOrientation) {
      android.media.ExifInterface.ORIENTATION_ROTATE_90 -> {
        // Displayed = 90 CW -> raw x = disp y, raw y = 1 - disp x
        listOf(t, 1f - r, b, 1f - l)
      }
      android.media.ExifInterface.ORIENTATION_ROTATE_180 -> {
        listOf(1f - r, 1f - b, 1f - l, 1f - t)
      }
      android.media.ExifInterface.ORIENTATION_ROTATE_270 -> {
        // Displayed = 270 CW (90 CCW) -> raw x = 1 - disp y, raw y = disp x
        listOf(1f - b, l, 1f - t, r)
      }
      android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> {
        listOf(1f - r, t, 1f - l, b)
      }
      android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
        listOf(l, 1f - b, r, 1f - t)
      }
      android.media.ExifInterface.ORIENTATION_TRANSPOSE -> {
        listOf(t, l, b, r)
      }
      android.media.ExifInterface.ORIENTATION_TRANSVERSE -> {
        listOf(1f - b, 1f - r, 1f - t, 1f - l)
      }
      else -> listOf(l, t, r, b)
    }

    val pxL = (sl * rawW).toInt().coerceIn(0, rawW - 1)
    val pxT = (st * rawH).toInt().coerceIn(0, rawH - 1)
    val pxR = (sr * rawW).roundToInt().coerceIn(pxL + 1, rawW)
    val pxB = (sb * rawH).roundToInt().coerceIn(pxT + 1, rawH)
    return intArrayOf(pxL, pxT, pxR, pxB)
  }
}

/**
 * Dedicated high-clarity thumbnail ImageLoader for the gallery grid:
 * - Registers an explicit Keyer<GalleryThumbRequest> so column switches never read wrong-sized cache entries.
 * - Uses full ARGB_8888 (zero RGB_565 banding) and oversampled target decode (1.15x) so grid cells remain razor-sharp.
 * - Decodes API 28+ still images with ImageDecoder instead of low-res MediaStore micro-thumbnails.
 * - Uses MediaMetadataRetriever.getScaledFrameAtTime on API 27+ or gradual 2x area-average step-down fallback.
 */
object GalleryThumbnailLoaderFactory {
  @Volatile
  private var cachedLoader: ImageLoader? = null

  fun get(context: Context): ImageLoader {
    cachedLoader?.let { return it }
    synchronized(this) {
      cachedLoader?.let { return it }
      val appCtx = context.applicationContext
      val loader = ImageLoader.Builder(appCtx)
        .memoryCache {
          MemoryCache.Builder(appCtx)
            .maxSizePercent(0.20)
            .build()
        }
        .diskCache {
          DiskCache.Builder()
            .directory(appCtx.cacheDir.resolve("gallery_thumb_cache"))
            .maxSizeBytes(96L * 1024L * 1024L)
            .build()
        }
        .components {
          add(GalleryThumbKeyer)
          add(GalleryThumbFetcher.Factory(appCtx))
        }
        .crossfade(false)
        .build()
      cachedLoader = loader
      return loader
    }
  }
}

private object GalleryThumbKeyer : Keyer<GalleryThumbRequest> {
  override fun key(data: GalleryThumbRequest, options: Options): String {
    return GalleryThumbMath.computeCacheKey(data.uri.toString(), data.isVideo, data.targetPx)
  }
}

private class GalleryThumbFetcher(
  private val context: Context,
  private val data: GalleryThumbRequest,
  private val options: Options,
) : Fetcher {

  override suspend fun fetch(): FetchResult? {
    val reqW = options.size.width.pxOrElse { data.targetPx }.coerceIn(160, 1280)
    val reqH = options.size.height.pxOrElse { data.targetPx }.coerceIn(160, 1280)

    if (data.isVideo) {
      val frame = extractVideoFrame(data.uri, reqW, reqH)
      if (frame != null) {
        return DrawableResult(
          drawable = BitmapDrawable(context.resources, frame),
          isSampled = true,
          dataSource = DataSource.DISK,
        )
      }
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      val decoded = decodeWithImageDecoder(data.uri, reqW, reqH)
      if (decoded != null) {
        return DrawableResult(
          drawable = BitmapDrawable(context.resources, decoded),
          isSampled = true,
          dataSource = DataSource.DISK,
        )
      }
    }

    // Fallback to oversampled ARGB_8888 decode + gradual 2x step-down area resample
    val fallback = decodeSampledArgb8888(data.uri, reqW, reqH)
    if (fallback != null) {
      return DrawableResult(
        drawable = BitmapDrawable(context.resources, fallback),
        isSampled = true,
        dataSource = DataSource.DISK,
      )
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && data.uri.scheme == "content") {
      val thumbBitmap = runCatching {
        context.contentResolver.loadThumbnail(data.uri, Size(reqW, reqH), null)
      }.getOrNull()
      if (thumbBitmap != null) {
        return DrawableResult(
          drawable = BitmapDrawable(context.resources, thumbBitmap),
          isSampled = true,
          dataSource = DataSource.DISK,
        )
      }
    }

    return null
  }

  private fun decodeWithImageDecoder(uri: Uri, reqW: Int, reqH: Int): Bitmap? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
    return runCatching {
      val source = ImageDecoder.createSource(context.contentResolver, uri)
      ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val (dstW, dstH) = GalleryThumbMath.computeAspectPreservingTargetSize(
          srcW = info.size.width,
          srcH = info.size.height,
          reqW = reqW,
          reqH = reqH,
          oversample = 1.15f,
        )
        decoder.setTargetSize(dstW, dstH)
      }
    }.getOrNull()
  }

  private fun extractVideoFrame(uri: Uri, reqW: Int, reqH: Int): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return runCatching {
      retriever.setDataSource(context, uri)
      val vw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
      val vh = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
      val rot = ((retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0) % 360 + 360) % 360
      val dispW = if (rot == 90 || rot == 270) vh else vw
      val dispH = if (rot == 90 || rot == 270) vw else vh
      val (targetW, targetH) = GalleryThumbMath.computeAspectPreservingTargetSize(
        srcW = dispW,
        srcH = dispH,
        reqW = reqW,
        reqH = reqH,
        oversample = 1.15f,
      )
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && dispW > 0 && dispH > 0) {
        val scaled = retriever.getScaledFrameAtTime(
          200_000L,
          MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
          targetW,
          targetH,
        ) ?: retriever.getScaledFrameAtTime(
          0L,
          MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
          targetW,
          targetH,
        )
        if (scaled != null) return@runCatching scaled
      }

      val raw = retriever.getFrameAtTime(200_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        ?: retriever.getFrameAtTime(0L)
        ?: return@runCatching null
      val (stepW, stepH) = GalleryThumbMath.computeAspectPreservingTargetSize(
        srcW = raw.width,
        srcH = raw.height,
        reqW = reqW,
        reqH = reqH,
        oversample = 1.15f,
      )
      val refined = StillImageProcessor.downscaleStepwise(raw, stepW, stepH)
      if (refined !== raw) raw.recycle()
      refined
    }.also {
      runCatching { retriever.release() }
    }.getOrNull()
  }

  private fun decodeSampledArgb8888(uri: Uri, reqW: Int, reqH: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching {
      context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, bounds)
      }
    }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val (targetW, targetH) = GalleryThumbMath.computeAspectPreservingTargetSize(
      srcW = bounds.outWidth,
      srcH = bounds.outHeight,
      reqW = reqW,
      reqH = reqH,
      oversample = 1.15f,
    )
    var sample = 1
    while ((bounds.outWidth / (sample * 2)) >= targetW && (bounds.outHeight / (sample * 2)) >= targetH) {
      sample *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply {
      inSampleSize = sample
      inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decoded = runCatching {
      context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, decodeOpts)
      }
    }.getOrNull() ?: return null

    val (finalW, finalH) = GalleryThumbMath.computeAspectPreservingTargetSize(
      srcW = decoded.width,
      srcH = decoded.height,
      reqW = reqW,
      reqH = reqH,
      oversample = 1.15f,
    )
    if (decoded.width <= finalW && decoded.height <= finalH) return decoded
    val refined = StillImageProcessor.downscaleStepwise(decoded, finalW, finalH)
    if (refined !== decoded) decoded.recycle()
    return refined
  }

  class Factory(private val context: Context) : Fetcher.Factory<GalleryThumbRequest> {
    override fun create(data: GalleryThumbRequest, options: Options, imageLoader: ImageLoader): Fetcher {
      return GalleryThumbFetcher(context, data, options)
    }
  }
}
