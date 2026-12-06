package com.example.media.gallery

import android.content.Context
import android.graphics.Bitmap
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
import coil.memory.MemoryCache
import coil.request.Options
import coil.size.pxOrElse

data class GalleryThumbRequest(
  val uri: Uri,
  val isVideo: Boolean,
  val targetPx: Int = 360,
)

/**
 * Dedicated thumbnail ImageLoader for the gallery grid:
 * - On API 29+, queries ContentResolver.loadThumbnail (hardware-cached mini/micro thumbnail)
 *   for both images and videos so full-resolution bitmaps are never decoded for grid cells.
 * - Falls back to MediaMetadataRetriever key frame for videos, or BitmapFactory subsample/Coil cache.
 * - Enables bounded MemoryCache (18% heap) + DiskCache (64 MB) for silky 60/120fps scrolling.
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
            .maxSizePercent(0.18)
            .build()
        }
        .diskCache {
          DiskCache.Builder()
            .directory(appCtx.cacheDir.resolve("gallery_thumb_cache"))
            .maxSizeBytes(64L * 1024L * 1024L)
            .build()
        }
        .components {
          add(GalleryThumbFetcher.Factory(appCtx))
        }
        .crossfade(false)
        .build()
      cachedLoader = loader
      return loader
    }
  }
}

private class GalleryThumbFetcher(
  private val context: Context,
  private val data: GalleryThumbRequest,
  private val options: Options,
) : Fetcher {

  override suspend fun fetch(): FetchResult? {
    val reqW = options.size.width.pxOrElse { data.targetPx }.coerceIn(128, 720)
    val reqH = options.size.height.pxOrElse { data.targetPx }.coerceIn(128, 720)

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

    if (data.isVideo) {
      val frame = extractVideoFrame(data.uri, reqW)
      if (frame != null) {
        return DrawableResult(
          drawable = BitmapDrawable(context.resources, frame),
          isSampled = true,
          dataSource = DataSource.DISK,
        )
      }
    }

    // Fallback to subsampled stream decoding if loadThumbnail unavailable
    val fallback = decodeSampledBitmap(data.uri, reqW, reqH) ?: return null
    return DrawableResult(
      drawable = BitmapDrawable(context.resources, fallback),
      isSampled = true,
      dataSource = DataSource.DISK,
    )
  }

  private fun extractVideoFrame(uri: Uri, targetMax: Int): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return runCatching {
      retriever.setDataSource(context, uri)
      val raw = retriever.getFrameAtTime(200_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        ?: retriever.getFrameAtTime(0L)
        ?: return@runCatching null
      downscaleSquareAware(raw, targetMax)
    }.also {
      runCatching { retriever.release() }
    }.getOrNull()
  }

  private fun decodeSampledBitmap(uri: Uri, reqW: Int, reqH: Int): Bitmap? {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching {
      context.contentResolver.openInputStream(uri)?.use {
        android.graphics.BitmapFactory.decodeStream(it, null, bounds)
      }
    }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while ((bounds.outWidth / sample) > reqW * 2 && (bounds.outHeight / sample) > reqH * 2) {
      sample *= 2
    }
    val decodeOpts = android.graphics.BitmapFactory.Options().apply {
      inSampleSize = sample
      inPreferredConfig = Bitmap.Config.RGB_565
    }
    return runCatching {
      context.contentResolver.openInputStream(uri)?.use {
        android.graphics.BitmapFactory.decodeStream(it, null, decodeOpts)
      }
    }.getOrNull()
  }

  private fun downscaleSquareAware(src: Bitmap, maxEdge: Int): Bitmap {
    val longSide = maxOf(src.width, src.height)
    if (longSide <= maxEdge) return src
    val scale = maxEdge.toFloat() / longSide.toFloat()
    val w = (src.width * scale).toInt().coerceAtLeast(32)
    val h = (src.height * scale).toInt().coerceAtLeast(32)
    val scaled = Bitmap.createScaledBitmap(src, w, h, true)
    if (scaled !== src) src.recycle()
    return scaled
  }

  class Factory(private val context: Context) : Fetcher.Factory<GalleryThumbRequest> {
    override fun create(data: GalleryThumbRequest, options: Options, imageLoader: ImageLoader): Fetcher {
      return GalleryThumbFetcher(context, data, options)
    }
  }
}
