package com.example.media

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.example.lut.LutAgslPreviewEffect
import com.example.lut.LutData
import com.example.lut.LutProcessor
import com.example.settings.PhotoFormat
import com.example.settings.SharpnessLevel
import com.example.settings.SmoothPreferencesRepository
import com.example.settings.SmoothSettingsState
import com.example.settings.WatermarkPosition
import com.example.settings.WatermarkStyle
import com.example.util.SharpnessBenchmark
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

data class SoftCamMediaItem(
  val uri: Uri,
  val displayName: String,
  val isVideo: Boolean,
  val isMotionPhoto: Boolean,
  val companionVideoUri: Uri? = null,
  val dateAddedSec: Long = 0L,
  val isFavorite: Boolean = false,
  val durationMs: Long = 0L,
  val width: Int = 0,
  val height: Int = 0,
  val sizeBytes: Long = 0L,
)

sealed class DeleteMediaResult {
  data class Success(val deletedUris: List<Uri>) : DeleteMediaResult()
  data class NeedsConfirmation(val intentSender: IntentSender, val pendingUris: List<Uri>) : DeleteMediaResult()
  data class Failed(val message: String) : DeleteMediaResult()
}

data class MediaExifDetails(
  val displayName: String,
  val dateAddedSec: Long,
  val width: Int,
  val height: Int,
  val sizeBytes: Long,
  val cameraName: String?,
  val lensInfo: String?,
  val iso: String?,
  val shutterSpeed: String?,
  val aperture: String?,
  val focalLength: String?,
  val locationLabel: String?,
  val isMotionPhoto: Boolean,
  val liveClipDurationMs: Long,
  val isVideo: Boolean,
  val videoDurationMs: Long,
)

object ExifInfoMapper {
  fun formatExposureTime(raw: String?): String? {
    val sec = parseRationalOrDouble(raw) ?: return null
    if (sec <= 0.0) return null
    return if (sec >= 1.0) {
      String.format(Locale.US, "%.1f s", sec)
    } else {
      val denom = (1.0 / sec).roundToInt().coerceAtLeast(1)
      "1/$denom s"
    }
  }

  fun formatAperture(raw: String?): String? {
    val f = parseRationalOrDouble(raw) ?: return null
    if (f <= 0.0) return null
    val formatted = if ((f * 10.0) % 10.0 == 0.0) {
      f.toInt().toString()
    } else {
      String.format(Locale.US, "%.1f", f)
    }
    return "f/$formatted"
  }

  fun formatFocalLength(raw: String?): String? {
    val mm = parseRationalOrDouble(raw) ?: return null
    if (mm <= 0.0) return null
    return "${mm.roundToInt()} mm"
  }

  fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "—"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
    val mb = kb / 1024.0
    return String.format(Locale.US, "%.1f MB", mb)
  }

  fun parseRationalOrDouble(raw: String?): Double? {
    if (raw.isNullOrBlank()) return null
    val trimmed = raw.trim()
    val slashIdx = trimmed.indexOf('/')
    if (slashIdx > 0) {
      val num = trimmed.substring(0, slashIdx).toDoubleOrNull() ?: return null
      val den = trimmed.substring(slashIdx + 1).toDoubleOrNull() ?: return null
      if (den == 0.0) return null
      return num / den
    }
    return trimmed.toDoubleOrNull()
  }

  fun buildCameraLabel(make: String?, model: String?): String? {
    val cleanMake = make?.trim().orEmpty()
    val cleanModel = model?.trim().orEmpty()
    if (cleanMake.isEmpty() && cleanModel.isEmpty()) return null
    if (cleanModel.startsWith(cleanMake, ignoreCase = true)) return cleanModel
    return listOf(cleanMake, cleanModel).filter { it.isNotEmpty() }.joinToString(" ")
  }
}

data class WatermarkRenderConfig(
  val enabled: Boolean,
  val style: WatermarkStyle,
  val text: String,
  val position: WatermarkPosition,
  val showLensBadge: Boolean,
  val showTimestamp: Boolean,
  val glassAlpha: Float,
  val zoomLabel: String,
) {
  companion object {
    fun fromSettings(settings: SmoothSettingsState, zoomLabel: String): WatermarkRenderConfig =
      WatermarkRenderConfig(
        enabled = settings.watermarkEnabled,
        style = settings.watermarkStyle,
        text = settings.watermarkText.ifBlank { "SoftCam" },
        position = settings.watermarkPosition,
        showLensBadge = settings.watermarkShowLensBadge,
        showTimestamp = settings.watermarkShowTimestamp,
        glassAlpha = settings.watermarkGlassAlpha,
        zoomLabel = zoomLabel,
      )
  }
}

@Singleton
class MediaRepository @Inject constructor(
  @ApplicationContext private val context: Context,
  private val preferences: SmoothPreferencesRepository,
) {
  companion object {
    private const val PLAYBACK_CACHE_DIR = "live_playback"
    private const val MAX_PLAYBACK_CACHE_BYTES = 32L * 1024L * 1024L
    private const val MIN_FREE_STORAGE_BYTES = 20L * 1024L * 1024L
  }

  private val refreshTriggerFlow = MutableStateFlow(0L)

  val galleryItemsFlow: Flow<List<SoftCamMediaItem>> =
    combine(
      preferences.savedMediaUrisFlow,
      preferences.favoriteMediaUrisFlow,
      refreshTriggerFlow,
    ) { uris, favUris, _ ->
      withContext(Dispatchers.IO) {
        val loaded = uris.mapNotNull { resolveMediaItem(Uri.parse(it), favUris) }
        if (loaded.isNotEmpty()) loaded else queryOwnedMediaStoreFallback(favUris)
      }
    }

  fun refreshGallery() {
    refreshTriggerFlow.value += 1L
  }

  fun hasEnoughStorageSpace(): Boolean {
    return runCatching {
      val stat = StatFs(context.cacheDir.absolutePath)
      stat.availableBytes >= MIN_FREE_STORAGE_BYTES
    }.getOrDefault(true)
  }

  suspend fun saveRawStillPhoto(
    rawJpegBytes: ByteArray,
    rotationDegrees: Int = 0,
    mirrorFront: Boolean = false,
    displayNamePrefix: String = "IMG",
  ): Uri? = withContext(Dispatchers.IO) {
    if (!hasEnoughStorageSpace() || rawJpegBytes.isEmpty()) return@withContext null
    val dateStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val filename = "${displayNamePrefix}_$dateStamp.jpg"
    val preparedFile = LosslessStillSaver.writeRawJpegWithOrientationFallback(
      cacheDir = context.cacheDir,
      rawJpegBytes = rawJpegBytes,
      rotationDegrees = rotationDegrees,
      mirrorFront = mirrorFront,
    ) ?: return@withContext null

    val savedUri = try {
      insertFileIntoMediaStore(preparedFile, filename, "image/jpeg", isVideo = false)
    } finally {
      preparedFile.delete()
    }
    savedUri?.let { preferences.prependMediaUri(it.toString()) }
    savedUri
  }

  suspend fun saveStillPhoto(
    bitmap: Bitmap,
    format: PhotoFormat,
    lutData: LutData? = null,
    lutIntensity: Int = 100,
    displayNamePrefix: String = "IMG",
    watermark: WatermarkRenderConfig? = null,
    originalExifBytes: ByteArray? = null,
    jpegQuality: Int = 98,
    sharpnessLevel: SharpnessLevel = SharpnessLevel.NATURAL,
    heic10BitEnabled: Boolean = false,
  ): Uri? = withContext(Dispatchers.IO) {
    if (!hasEnoughStorageSpace()) return@withContext null

    val hasLut = lutData != null && lutIntensity > 0
    val filtered = if (hasLut) {
      applyStillLutFastOrCpu(bitmap, lutData!!, lutIntensity)
    } else {
      bitmap
    }
    val watermarkApplied = watermark?.enabled == true
    val watermarked = applyWatermarkIfEnabled(filtered, watermark)
    if (filtered !== bitmap && watermarked !== filtered) filtered.recycle()

    val prepared = if (hasLut || watermarkApplied || sharpnessLevel == SharpnessLevel.SHARP) {
      val sharpened = StillImageProcessor.applyLuminanceUnsharpMask(watermarked, sharpnessLevel)
      if (watermarked !== bitmap && sharpened !== watermarked) watermarked.recycle()
      sharpened
    } else {
      watermarked
    }
    if (com.example.BuildConfig.DEBUG && prepared !== bitmap) {
      runCatching { SharpnessBenchmark.logComparison("SaveStill", bitmap, prepared) }
    }

    val now = Date()
    val dateStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)
    val useHeif = format == PhotoFormat.HEIF && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    val ext = if (useHeif) "heic" else "jpg"
    val mime = if (useHeif) "image/heic" else "image/jpeg"
    val filename = "${displayNamePrefix}_$dateStamp.$ext"
    val effectiveQuality = jpegQuality.coerceIn(96, 100)

    val savedUri = if (useHeif) {
      val heicFile = encodeBitmapToHeicFile(prepared, System.currentTimeMillis(), heic10BitEnabled)
      if (heicFile != null) {
        insertFileIntoMediaStore(heicFile, filename, mime, isVideo = false).also { heicFile.delete() }
      } else {
        saveJpegBitmap(prepared, "${displayNamePrefix}_$dateStamp.jpg", originalExifBytes, effectiveQuality)
      }
    } else {
      saveJpegBitmap(prepared, filename, originalExifBytes, effectiveQuality)
    }

    if (prepared !== bitmap) prepared.recycle()
    savedUri?.let { preferences.prependMediaUri(it.toString()) }
    savedUri
  }

  private suspend fun applyStillLutFastOrCpu(source: Bitmap, lutData: LutData, intensityPercent: Int): Bitmap {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val hwResult = LutAgslPreviewEffect.applyToBitmapHardware(source, lutData, intensityPercent)
      if (hwResult != null) return hwResult
    }
    return LutProcessor.applyToBitmapParallel(source, lutData, intensityPercent)
  }

  /**
   * Saves a single Google Motion Photo 1.0 JPEG (with APP1 XMP container + appended MP4 directly after EOI)
   * using IS_PENDING during write. Companion LIVE_*.mp4 is only saved if [saveSeparateClip] is true.
   * Jika [rawPassthroughJpegBytes] tersedia (tanpa LUT/watermark/crop piksel), byte asli ISP dipakai langsung
   * agar ketajaman, EXIF, dan Ultra HDR gain map terjaga 100%.
   */
  suspend fun saveMotionPhoto(
    stillBitmap: Bitmap?,
    mp4ClipFile: File,
    presentationTimestampUs: Long,
    lutData: LutData? = null,
    lutIntensity: Int = 100,
    watermark: WatermarkRenderConfig? = null,
    originalExifBytes: ByteArray? = null,
    saveSeparateClip: Boolean = false,
    rawPassthroughJpegBytes: ByteArray? = null,
    rotationDegrees: Int = 0,
    mirrorFront: Boolean = false,
    jpegQuality: Int = 98,
    sharpnessLevel: SharpnessLevel = SharpnessLevel.NATURAL,
  ): Uri? = withContext(Dispatchers.IO) {
    if (!hasEnoughStorageSpace()) {
      mp4ClipFile.delete()
      return@withContext null
    }
    if (!mp4ClipFile.exists() || mp4ClipFile.length() <= 1024L) {
      mp4ClipFile.delete()
      if (rawPassthroughJpegBytes != null) {
        return@withContext saveRawStillPhoto(
          rawJpegBytes = rawPassthroughJpegBytes,
          rotationDegrees = rotationDegrees,
          mirrorFront = mirrorFront,
        )
      }
      val bmp = stillBitmap ?: return@withContext null
      return@withContext saveStillPhoto(
        bitmap = bmp,
        format = PhotoFormat.JPEG,
        lutData = lutData,
        lutIntensity = lutIntensity,
        watermark = watermark,
        originalExifBytes = originalExifBytes,
        jpegQuality = jpegQuality,
        sharpnessLevel = sharpnessLevel,
      )
    }

    val jpegWithExif: ByteArray = if (rawPassthroughJpegBytes != null) {
      val orientedFile = LosslessStillSaver.writeRawJpegWithOrientationFallback(
        cacheDir = context.cacheDir,
        rawJpegBytes = rawPassthroughJpegBytes,
        rotationDegrees = rotationDegrees,
        mirrorFront = mirrorFront,
      )
      if (orientedFile != null) {
        try {
          orientedFile.readBytes()
        } finally {
          orientedFile.delete()
        }
      } else {
        rawPassthroughJpegBytes
      }
    } else {
      val baseBmp = stillBitmap ?: run {
        mp4ClipFile.delete()
        return@withContext null
      }
      val hasLut = lutData != null && lutIntensity > 0
      val filtered = if (hasLut) {
        applyStillLutFastOrCpu(baseBmp, lutData!!, lutIntensity)
      } else {
        baseBmp
      }
      val watermarkApplied = watermark?.enabled == true
      val watermarked = applyWatermarkIfEnabled(filtered, watermark)
      if (filtered !== baseBmp && watermarked !== filtered) filtered.recycle()

      val prepared = if (hasLut || watermarkApplied || sharpnessLevel == SharpnessLevel.SHARP) {
        val sharpened = StillImageProcessor.applyLuminanceUnsharpMask(watermarked, sharpnessLevel)
        if (watermarked !== baseBmp && sharpened !== watermarked) watermarked.recycle()
        sharpened
      } else {
        watermarked
      }

      val encoded = LosslessStillSaver.encodeBitmapWithPreservedMetadata(
        cacheDir = context.cacheDir,
        bitmap = prepared,
        originalJpegBytes = originalExifBytes,
        jpegQuality = jpegQuality,
      )
      if (prepared !== baseBmp) prepared.recycle()
      encoded
    }

    val mp4Length = mp4ClipFile.length()
    val xmpXml = MotionPhotoXmp.buildMotionPhotoXmp(
      mp4Length = mp4Length,
      presentationTimestampUs = presentationTimestampUs,
    )
    val jpegWithXmp = MotionPhotoXmp.injectXmpIntoJpeg(jpegWithExif, xmpXml)

    val dateStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val tempMotionFile = File(context.cacheDir, "mvimg_${System.currentTimeMillis()}.jpg")

    try {
      FileOutputStream(tempMotionFile).use { out ->
        out.write(jpegWithXmp)
        FileInputStream(mp4ClipFile).use { mp4In ->
          val buf = ByteArray(64 * 1024)
          while (true) {
            val read = mp4In.read(buf)
            if (read <= 0) break
            out.write(buf, 0, read)
          }
        }
        out.flush()
      }

      val motionUri = insertFileIntoMediaStore(
        sourceFile = tempMotionFile,
        displayName = "MVIMG_$dateStamp.jpg",
        mimeType = "image/jpeg",
        isVideo = false,
      )

      if (saveSeparateClip) {
        insertFileIntoMediaStore(
          sourceFile = mp4ClipFile,
          displayName = "LIVE_$dateStamp.mp4",
          mimeType = "video/mp4",
          isVideo = true,
        )
      }

      motionUri?.let { preferences.prependMediaUri(it.toString()) }
      motionUri
    } finally {
      tempMotionFile.delete()
      mp4ClipFile.delete()
    }
  }

  suspend fun saveRawDngBytes(dngBytes: ByteArray): Uri? = withContext(Dispatchers.IO) {
    if (!hasEnoughStorageSpace()) return@withContext null
    val ts = System.currentTimeMillis()
    val tmp = File(context.cacheDir, "RAW_$ts.dng")
    FileOutputStream(tmp).use { it.write(dngBytes) }
    val uri = insertFileIntoMediaStore(tmp, "RAW_$ts.dng", "image/x-adobe-dng", isVideo = false)
    tmp.delete()
    uri?.let { preferences.prependMediaUri(it.toString()) }
    uri
  }

  suspend fun registerVideoUri(uri: Uri) {
    preferences.prependMediaUri(uri.toString())
  }

  suspend fun toggleFavorite(item: SoftCamMediaItem, targetFavorite: Boolean): Boolean =
    withContext(Dispatchers.IO) {
      preferences.setMediaFavoriteFallback(item.uri.toString(), targetFavorite)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && item.uri.scheme == "content") {
        runCatching {
          val values = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_FAVORITE, if (targetFavorite) 1 else 0)
          }
          context.contentResolver.update(item.uri, values, null, null)
        }
      }
      refreshGallery()
      true
    }

  suspend fun requestDeleteMedia(uris: List<Uri>): DeleteMediaResult = withContext(Dispatchers.IO) {
    if (uris.isEmpty()) return@withContext DeleteMediaResult.Success(emptyList())
    val deleted = mutableListOf<Uri>()
    val remainingContent = mutableListOf<Uri>()

    for (uri in uris) {
      if (uri.scheme != "content") {
        val removed = runCatching { File(uri.path ?: "").delete() }.getOrDefault(false)
        if (removed) deleted += uri
        continue
      }
      try {
        val count = context.contentResolver.delete(uri, null, null)
        if (count > 0) {
          deleted += uri
        } else {
          remainingContent += uri
        }
      } catch (rse: RecoverableSecurityException) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
          confirmDeletedUris(deleted)
          return@withContext DeleteMediaResult.NeedsConfirmation(
            intentSender = rse.userAction.actionIntent.intentSender,
            pendingUris = listOf(uri) + remainingContent,
          )
        }
        remainingContent += uri
      } catch (_: SecurityException) {
        remainingContent += uri
      } catch (_: Throwable) {
        remainingContent += uri
      }
    }

    if (deleted.isNotEmpty()) {
      confirmDeletedUris(deleted)
    }

    if (remainingContent.isEmpty()) {
      return@withContext DeleteMediaResult.Success(deleted)
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val sender = runCatching {
        MediaStore.createDeleteRequest(context.contentResolver, remainingContent).intentSender
      }.getOrNull()
      if (sender != null) {
        return@withContext DeleteMediaResult.NeedsConfirmation(sender, remainingContent)
      }
    }

    DeleteMediaResult.Failed("Tidak dapat menghapus sebagian media dari penyimpanan")
  }

  suspend fun confirmDeletedUris(uris: List<Uri>) {
    uris.forEach { preferences.removeMediaUri(it.toString()) }
    refreshGallery()
  }

  suspend fun deleteMedia(uri: Uri): Boolean = withContext(Dispatchers.IO) {
    when (requestDeleteMedia(listOf(uri))) {
      is DeleteMediaResult.Success -> true
      else -> false
    }
  }

  fun shareMedia(uri: Uri, isVideo: Boolean) {
    val intent = Intent(Intent.ACTION_SEND).apply {
      type = if (isVideo) "video/mp4" else "image/*"
      putExtra(Intent.EXTRA_STREAM, uri)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(Intent.createChooser(intent, "Bagikan dari SoftCam").apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    })
  }

  fun shareMediaMultiple(items: List<SoftCamMediaItem>) {
    if (items.isEmpty()) return
    if (items.size == 1) {
      shareMedia(items.first().uri, items.first().isVideo)
      return
    }
    val allVideos = items.all { it.isVideo }
    val allImages = items.all { !it.isVideo }
    val mime = when {
      allVideos -> "video/*"
      allImages -> "image/*"
      else -> "*/*"
    }
    val uris = ArrayList<Uri>(items.map { it.uri })
    val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
      type = mime
      putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(Intent.createChooser(intent, "Bagikan ${items.size} item dari SoftCam").apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    })
  }

  suspend fun saveCopy(item: SoftCamMediaItem): Uri? = withContext(Dispatchers.IO) {
    if (!hasEnoughStorageSpace()) return@withContext null
    val ext = item.displayName.substringAfterLast('.', if (item.isVideo) "mp4" else "jpg")
    val base = item.displayName.substringBeforeLast('.')
    val copyName = "${base}_copy_${System.currentTimeMillis() % 10000}.$ext"
    val mime = context.contentResolver.getType(item.uri)
      ?: if (item.isVideo) "video/mp4" else "image/jpeg"
    val tmp = File(context.cacheDir, "copy_${System.nanoTime()}.$ext")
    try {
      val copied = context.contentResolver.openInputStream(item.uri)?.use { input ->
        FileOutputStream(tmp).use { out ->
          val buf = ByteArray(64 * 1024)
          while (true) {
            val r = input.read(buf)
            if (r <= 0) break
            out.write(buf, 0, r)
          }
        }
        true
      } ?: false
      if (!copied || tmp.length() == 0L) return@withContext null
      val newUri = insertFileIntoMediaStore(tmp, copyName, mime, item.isVideo)
      newUri?.let {
        preferences.prependMediaUri(it.toString())
        refreshGallery()
      }
      newUri
    } finally {
      tmp.delete()
    }
  }

  /**
   * Extracts embedded MP4 using streaming XMP APP1 header parsing and 64 KB buffered copy
   * without reading the whole Motion Photo file into RAM.
   */
  suspend fun extractEmbeddedMotionMp4(uri: Uri): File? = withContext(Dispatchers.IO) {
    runCatching {
      val cacheDir = File(context.cacheDir, PLAYBACK_CACHE_DIR).apply { mkdirs() }
      val outFile = File(cacheDir, "play_live_${uri.hashCode()}.mp4")
      if (outFile.exists() && outFile.length() > 1024L) {
        outFile.setLastModified(System.currentTimeMillis())
        return@runCatching outFile
      }

      val fileLength = queryContentLength(uri) ?: return@runCatching null
      val xmpMeta = context.contentResolver.openInputStream(uri)?.use { stream ->
        MotionPhotoXmp.parseXmpFromJpegStream(stream)
      }
      val startOffset = MotionPhotoXmp.computeMp4Offset(
        fileLength = fileLength,
        metadata = xmpMeta,
        fallbackStreamProvider = { context.contentResolver.openInputStream(uri) },
      ) ?: return@runCatching null

      val copied = context.contentResolver.openInputStream(uri)?.use { stream ->
        MotionPhotoXmp.copyMp4FromOffset(stream, startOffset, outFile)
      } ?: false

      if (copied) {
        enforcePlaybackCacheBudget(cacheDir)
        outFile
      } else {
        outFile.delete()
        null
      }
    }.getOrNull()
  }

  suspend fun clearPlaybackCache() = withContext(Dispatchers.IO) {
    val cacheDir = File(context.cacheDir, PLAYBACK_CACHE_DIR)
    if (cacheDir.exists()) {
      cacheDir.listFiles()?.forEach { runCatching { it.delete() } }
    }
  }

  private fun enforcePlaybackCacheBudget(cacheDir: File) {
    val files = cacheDir.listFiles()?.sortedBy { it.lastModified() } ?: return
    var total = files.sumOf { it.length() }
    for (file in files) {
      if (total <= MAX_PLAYBACK_CACHE_BYTES) break
      val len = file.length()
      if (file.delete()) total -= len
    }
  }

  /**
   * Builds (and caches) a seamless forward + reverse CFR 30fps MP4 for smooth hardware-accelerated
   * Bounce playback via ExoPlayer REPEAT_MODE_ONE. Returns null if the device codec cannot decode
   * or re-encode cleanly, allowing dense bitmap playback fallback.
   */
  suspend fun buildBounceMp4(mp4File: File): File? = withContext(Dispatchers.IO) {
    if (!mp4File.exists() || mp4File.length() <= 1024L) return@withContext null
    val cacheDir = File(context.cacheDir, PLAYBACK_CACHE_DIR).apply { mkdirs() }
    val keyHash = "${mp4File.absolutePath}:${mp4File.length()}:${mp4File.lastModified()}".hashCode()
    val outFile = File(cacheDir, "play_bounce_$keyHash.mp4")
    if (outFile.exists() && outFile.length() > 1024L) {
      outFile.setLastModified(System.currentTimeMillis())
      return@withContext outFile
    }

    val tempOut = File(cacheDir, "tmp_bounce_${System.nanoTime()}.mp4")
    var extractor: MediaExtractor? = null
    var decoder: MediaCodec? = null
    var encoder: MediaCodec? = null
    var muxer: MediaMuxer? = null
    var muxerStarted = false

    val decodedFrames = mutableListOf<ByteArray>()
    try {
      extractor = MediaExtractor().apply { setDataSource(mp4File.absolutePath) }
      var videoTrack = -1
      var trackFormat: MediaFormat? = null
      for (i in 0 until extractor.trackCount) {
        val fmt = extractor.getTrackFormat(i)
        val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
        if (mime.startsWith("video/")) {
          videoTrack = i
          trackFormat = fmt
          break
        }
      }
      if (videoTrack < 0 || trackFormat == null) return@withContext null
      extractor.selectTrack(videoTrack)

      val retriever = MediaMetadataRetriever()
      val rotationHint = runCatching {
        retriever.setDataSource(mp4File.absolutePath)
        ((retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0) % 360 + 360) % 360
      }.also { runCatching { retriever.release() } }.getOrDefault(0)

      val srcW = trackFormat.getInteger(MediaFormat.KEY_WIDTH)
      val srcH = trackFormat.getInteger(MediaFormat.KEY_HEIGHT)
      val (dstW, dstH) = YuvUtils.computeTargetDimensions(srcW, srcH, maxLongEdge = 720)
      val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: MediaFormat.MIMETYPE_VIDEO_AVC

      trackFormat.setInteger(
        MediaFormat.KEY_COLOR_FORMAT,
        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
      )
      decoder = MediaCodec.createDecoderByType(mime)
      decoder.configure(trackFormat, null, null, 0)
      decoder.start()

      val decInfo = MediaCodec.BufferInfo()
      var inputDone = false
      var outputDone = false
      var rawCount = 0
      val maxDecodedFrames = 110
      val decodeDeadline = System.currentTimeMillis() + 6000L

      while (!outputDone && System.currentTimeMillis() < decodeDeadline) {
        if (!inputDone) {
          val inIdx = decoder.dequeueInputBuffer(8_000L)
          if (inIdx >= 0) {
            val inBuf = decoder.getInputBuffer(inIdx)
            val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
            if (sampleSize < 0) {
              decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              inputDone = true
            } else {
              decoder.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
              extractor.advance()
            }
          }
        }

        val outIdx = decoder.dequeueOutputBuffer(decInfo, 8_000L)
        when {
          outIdx >= 0 -> {
            val eos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
            if (decInfo.size > 0 && decodedFrames.size < maxDecodedFrames) {
              val img = runCatching { decoder.getOutputImage(outIdx) }.getOrNull()
              if (img != null && img.planes.size >= 3) {
                // Keep all frames from <= 1.5s clips, or uniform every-other if > 90
                val crop = img.cropRect
                val aligned = YuvUtils.computeAlignedCropRect(
                  srcWidth = img.width,
                  srcHeight = img.height,
                  cropLeftRaw = crop.left,
                  cropTopRaw = crop.top,
                  cropRightRaw = crop.right,
                  cropBottomRaw = crop.bottom,
                )
                val yP = img.planes[0]
                val uP = img.planes[1]
                val vP = img.planes[2]
                val nv12 = YuvUtils.copyRawYuvPlanesToTightBuffer(
                  srcWidth = img.width,
                  srcHeight = img.height,
                  dstWidth = dstW,
                  dstHeight = dstH,
                  yBuffer = yP.buffer.duplicate().apply { rewind() },
                  yRowStride = yP.rowStride,
                  yPixelStride = yP.pixelStride,
                  uBuffer = uP.buffer.duplicate().apply { rewind() },
                  uRowStride = uP.rowStride,
                  uPixelStride = uP.pixelStride,
                  vBuffer = vP.buffer.duplicate().apply { rewind() },
                  vRowStride = vP.rowStride,
                  vPixelStride = vP.pixelStride,
                  layout = YuvTargetLayout.NV12,
                  srcCropLeft = aligned[0],
                  srcCropTop = aligned[1],
                  srcCropWidth = aligned[2],
                  srcCropHeight = aligned[3],
                )
                if (nv12 != null) decodedFrames += nv12
                img.close()
                rawCount++
              }
            }
            decoder.releaseOutputBuffer(outIdx, false)
            if (eos || decodedFrames.size >= maxDecodedFrames) outputDone = true
          }
        }
      }

      runCatching { decoder.stop() }
      runCatching { decoder.release() }
      decoder = null
      runCatching { extractor.release() }
      extractor = null

      if (decodedFrames.size < 4) return@withContext null

      // Build forward (0..N-1) + reverse (N-2 downTo 1) timeline
      val timeline = buildList {
        addAll(decodedFrames)
        for (i in (decodedFrames.size - 2) downTo 1) {
          add(decodedFrames[i])
        }
      }

      // Find AVC encoder supporting YUV420Flexible or SemiPlanar/Planar
      val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
      var chosenCodecName: String? = null
      var chosenColorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
      var useInputImage = false
      for (info in list.codecInfos) {
        if (!info.isEncoder) continue
        if (!info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }) continue
        val caps = runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull() ?: continue
        val fmts = caps.colorFormats
        chosenCodecName = info.name
        when {
          fmts.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) -> {
            chosenColorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            useInputImage = true
          }
          fmts.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) -> {
            chosenColorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
            useInputImage = false
          }
          fmts.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) -> {
            chosenColorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
            useInputImage = false
          }
          else -> chosenCodecName = null
        }
        if (chosenCodecName != null) break
      }
      if (chosenCodecName == null) return@withContext null

      val encFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, dstW, dstH).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, chosenColorFormat)
        setInteger(MediaFormat.KEY_BIT_RATE, 4_500_000)
        setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
      }
      encoder = MediaCodec.createByCodecName(chosenCodecName)
      encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
      encoder.start()

      muxer = MediaMuxer(tempOut.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
      muxer.setOrientationHint(rotationHint)

      val encInfo = MediaCodec.BufferInfo()
      var encTrack = -1
      var encSamples = 0
      var encEos = false
      var scratchI420: ByteArray? = null

      fun drainBounceEncoder(waitEos: Boolean) {
        val dl = System.currentTimeMillis() + if (waitEos) 2500L else 6L
        while (!encEos) {
          val oIdx = encoder!!.dequeueOutputBuffer(encInfo, if (waitEos) 8_000L else 0L)
          when {
            oIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
              if (!muxerStarted) {
                encTrack = muxer!!.addTrack(encoder!!.outputFormat)
                muxer!!.start()
                muxerStarted = true
              }
            }
            oIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
              if (!waitEos || System.currentTimeMillis() > dl) break
            }
            oIdx >= 0 -> {
              val oBuf = encoder!!.getOutputBuffer(oIdx)
              val isCfg = (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
              if (oBuf != null && encInfo.size > 0 && !isCfg && muxerStarted && encTrack >= 0) {
                oBuf.position(encInfo.offset)
                oBuf.limit(encInfo.offset + encInfo.size)
                muxer!!.writeSampleData(encTrack, oBuf, encInfo)
                encSamples++
              }
              val eos = (encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
              encoder!!.releaseOutputBuffer(oIdx, false)
              if (eos) {
                encEos = true
                break
              }
            }
          }
        }
      }

      var ptsUs = 0L
      for (nv12 in timeline) {
        var queued = false
        val waitEnd = System.currentTimeMillis() + 500L
        while (!queued && System.currentTimeMillis() < waitEnd) {
          val iIdx = encoder.dequeueInputBuffer(8_000L)
          if (iIdx >= 0) {
            val wroteImg = if (useInputImage) {
              val cImg = runCatching { encoder.getInputImage(iIdx) }.getOrNull()
              cImg != null && YuvUtils.writeTightNv12ToCodecImage(nv12, dstW, dstH, cImg)
            } else false
            var size = nv12.size
            if (!wroteImg) {
              val buf = encoder.getInputBuffer(iIdx)
              buf?.clear()
              val payload = if (chosenColorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
                YuvUtils.convertNv12ToI420(nv12, dstW, dstH, scratchI420).also { scratchI420 = it }
              } else nv12
              size = minOf(payload.size, buf?.remaining() ?: payload.size)
              buf?.put(payload, 0, size)
            }
            encoder.queueInputBuffer(iIdx, 0, size, ptsUs, 0)
            ptsUs += 33_333L
            queued = true
          }
          drainBounceEncoder(waitEos = false)
        }
      }

      val eosDeadline = System.currentTimeMillis() + 500L
      while (System.currentTimeMillis() < eosDeadline) {
        val iIdx = encoder.dequeueInputBuffer(8_000L)
        if (iIdx >= 0) {
          encoder.queueInputBuffer(iIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
          break
        }
        drainBounceEncoder(waitEos = false)
      }
      drainBounceEncoder(waitEos = true)

      if (muxerStarted && encSamples > 0) {
        muxer.stop()
        muxerStarted = false
        if (tempOut.exists() && tempOut.length() > 1024L) {
          tempOut.renameTo(outFile)
          enforcePlaybackCacheBudget(cacheDir)
          return@withContext outFile
        }
      }
      null
    } catch (_: Throwable) {
      null
    } finally {
      decodedFrames.clear()
      runCatching { decoder?.stop() }
      runCatching { decoder?.release() }
      runCatching { extractor?.release() }
      runCatching { encoder?.stop() }
      runCatching { encoder?.release() }
      runCatching { if (muxerStarted) muxer?.stop() }
      runCatching { muxer?.release() }
      if (tempOut.exists()) runCatching { tempOut.delete() }
    }
  }

  /**
   * Decodes frames from a Motion Photo's MP4 clip for fallback Bounce playback when codec transcode isn't used.
   */
  suspend fun extractBounceFrames(mp4File: File, targetFrames: Int = 72): List<Bitmap> =
    withContext(Dispatchers.IO) {
      val retriever = MediaMetadataRetriever()
      val frames = mutableListOf<Bitmap>()
      try {
        retriever.setDataSource(mp4File.absolutePath)
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
          ?.toLongOrNull()?.coerceAtLeast(300L) ?: 2500L
        val stepCount = targetFrames.coerceIn(12, 96)
        for (i in 0 until stepCount) {
          val timeUs = (durationMs * 1000L * i) / (stepCount - 1).coerceAtLeast(1)
          val raw = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
          val scaled = downscaleForPreview(raw, maxLongEdge = 720)
          if (scaled !== raw) raw.recycle()
          frames.add(scaled)
        }
        frames
      } catch (_: Throwable) {
        frames.forEach { it.recycle() }
        emptyList()
      } finally {
        runCatching { retriever.release() }
      }
    }

  /**
   * Generates a true weighted-average Long Exposure blended frame from a Motion Photo's MP4 clip.
   */
  suspend fun buildLongExposurePreview(mp4File: File): Bitmap? = withContext(Dispatchers.IO) {
    val retriever = MediaMetadataRetriever()
    runCatching {
      retriever.setDataSource(mp4File.absolutePath)
      val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
        ?.toLongOrNull()?.coerceAtLeast(300L) ?: 2500L
      val sampleCount = 12
      var width = 0
      var height = 0
      var rSum: IntArray? = null
      var gSum: IntArray? = null
      var bSum: IntArray? = null
      var pixels: IntArray? = null
      var validCount = 0

      for (i in 0 until sampleCount) {
        val timeUs = (durationMs * 1000L * i) / (sampleCount - 1).coerceAtLeast(1)
        val raw = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
        val frame = downscaleForPreview(raw, maxLongEdge = 1440)
        if (frame !== raw) raw.recycle()

        if (width == 0) {
          width = frame.width
          height = frame.height
          val len = width * height
          rSum = IntArray(len)
          gSum = IntArray(len)
          bSum = IntArray(len)
          pixels = IntArray(len)
        }

        if (frame.width == width && frame.height == height && pixels != null) {
          frame.getPixels(pixels, 0, width, 0, 0, width, height)
          val rs = rSum!!
          val gs = gSum!!
          val bs = bSum!!
          for (idx in pixels.indices) {
            val c = pixels[idx]
            rs[idx] += (c ushr 16) and 0xFF
            gs[idx] += (c ushr 8) and 0xFF
            bs[idx] += c and 0xFF
          }
          validCount++
        }
        frame.recycle()
      }

      if (validCount == 0 || pixels == null || rSum == null || gSum == null || bSum == null) {
        return@runCatching null
      }
      for (idx in pixels.indices) {
        val r = (rSum[idx] / validCount).coerceIn(0, 255)
        val g = (gSum[idx] / validCount).coerceIn(0, 255)
        val b = (bSum[idx] / validCount).coerceIn(0, 255)
        pixels[idx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
      }
      Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }.also {
      runCatching { retriever.release() }
    }.getOrNull()
  }

  private fun downscaleForPreview(src: Bitmap, maxLongEdge: Int): Bitmap {
    val maxSide = maxOf(src.width, src.height)
    if (maxSide <= maxLongEdge) return src
    val scale = maxLongEdge.toFloat() / maxSide.toFloat()
    val w = (src.width * scale).toInt().coerceAtLeast(16)
    val h = (src.height * scale).toInt().coerceAtLeast(16)
    return StillImageProcessor.downscaleStepwise(src, w, h)
  }

  private fun saveJpegBitmap(
    bitmap: Bitmap,
    filename: String,
    originalExifBytes: ByteArray?,
    jpegQuality: Int = 98,
  ): Uri? {
    val bytes = LosslessStillSaver.encodeBitmapWithPreservedMetadata(
      cacheDir = context.cacheDir,
      bitmap = bitmap,
      originalJpegBytes = originalExifBytes,
      jpegQuality = jpegQuality,
    )
    val tmp = File(context.cacheDir, filename)
    return try {
      FileOutputStream(tmp).use { it.write(bytes) }
      insertFileIntoMediaStore(tmp, filename, "image/jpeg", isVideo = false)
    } finally {
      tmp.delete()
    }
  }

  private fun insertFileIntoMediaStore(
    sourceFile: File,
    displayName: String,
    mimeType: String,
    isVideo: Boolean,
  ): Uri? {
    val collection = if (isVideo) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
      } else {
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
      }
    } else {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
      } else {
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
      }
    }

    val values = ContentValues().apply {
      put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
      put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/SoftCam")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
      }
    }

    val resolver = context.contentResolver
    val inserted = runCatching { resolver.insert(collection, values) }.getOrNull()
    if (inserted != null) {
      val copySuccess = runCatching {
        resolver.openOutputStream(inserted)?.use { out ->
          FileInputStream(sourceFile).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
              val read = input.read(buf)
              if (read <= 0) break
              out.write(buf, 0, read)
            }
          }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
          resolver.update(inserted, done, null, null)
        }
        true
      }.getOrDefault(false)

      if (copySuccess) {
        return inserted
      } else {
        runCatching { resolver.delete(inserted, null, null) }
      }
    }

    // Fallback for API 26-28 without WRITE_EXTERNAL_STORAGE permission
    return runCatching {
      val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DCIM), "SoftCam").apply { mkdirs() }
      val dest = File(dir, displayName)
      sourceFile.copyTo(dest, overwrite = true)
      FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
    }.getOrNull()
  }

  suspend fun hasAudioTrack(uri: Uri): Boolean = withContext(Dispatchers.IO) {
    val retriever = MediaMetadataRetriever()
    runCatching {
      if (uri.scheme == "file" && uri.path != null) {
        retriever.setDataSource(uri.path)
      } else {
        retriever.setDataSource(context, uri)
      }
      retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
        ?.equals("yes", ignoreCase = true) == true
    }.also {
      runCatching { retriever.release() }
    }.getOrDefault(false)
  }

  suspend fun extractMediaDurationMs(file: File): Long = withContext(Dispatchers.IO) {
    val retriever = MediaMetadataRetriever()
    runCatching {
      retriever.setDataSource(file.absolutePath)
      retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    }.also {
      runCatching { retriever.release() }
    }.getOrDefault(0L)
  }

  suspend fun extractExifDetails(item: SoftCamMediaItem): MediaExifDetails = withContext(Dispatchers.IO) {
    var width = item.width
    var height = item.height
    var cameraName: String? = null
    var lensInfo: String? = null
    var iso: String? = null
    var shutter: String? = null
    var aperture: String? = null
    var focal: String? = null
    var locationLabel: String? = null
    var liveDurationMs = 0L

    if (!item.isVideo) {
      runCatching {
        context.contentResolver.openInputStream(item.uri)?.use { stream ->
          val exif = ExifInterface(stream)
          if (width <= 0) width = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
          if (height <= 0) height = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
          cameraName = ExifInfoMapper.buildCameraLabel(
            exif.getAttribute(ExifInterface.TAG_MAKE),
            exif.getAttribute(ExifInterface.TAG_MODEL),
          )
          lensInfo = exif.getAttribute(ExifInterface.TAG_LENS_MODEL)
          iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { "ISO $it" }
          shutter = ExifInfoMapper.formatExposureTime(exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME))
          aperture = ExifInfoMapper.formatAperture(exif.getAttribute(ExifInterface.TAG_F_NUMBER))
          focal = ExifInfoMapper.formatFocalLength(exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH))
          exif.latLong?.let { latLng ->
            locationLabel = String.format(Locale.US, "%.4f, %.4f", latLng[0], latLng[1])
          }
        }
      }
      if (item.isMotionPhoto) {
        val mp4 = extractEmbeddedMotionMp4(item.uri)
        if (mp4 != null) {
          liveDurationMs = extractMediaDurationMs(mp4)
        }
      }
    } else if (width <= 0 || height <= 0) {
      val retriever = MediaMetadataRetriever()
      runCatching {
        retriever.setDataSource(context, item.uri)
        width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: width
        height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: height
      }.also {
        runCatching { retriever.release() }
      }
    }

    val sizeBytes = if (item.sizeBytes > 0L) item.sizeBytes else (queryContentLength(item.uri) ?: 0L)
    MediaExifDetails(
      displayName = item.displayName,
      dateAddedSec = item.dateAddedSec,
      width = width,
      height = height,
      sizeBytes = sizeBytes,
      cameraName = cameraName,
      lensInfo = lensInfo,
      iso = iso,
      shutterSpeed = shutter,
      aperture = aperture,
      focalLength = focal,
      locationLabel = locationLabel,
      isMotionPhoto = item.isMotionPhoto,
      liveClipDurationMs = liveDurationMs,
      isVideo = item.isVideo,
      videoDurationMs = item.durationMs,
    )
  }

  private fun queryContentLength(uri: Uri): Long? {
    runCatching {
      context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
        if (afd.length > 0L) return afd.length
      }
    }
    return runCatching {
      context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
          val idx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
          if (idx >= 0) return c.getLong(idx).takeIf { it > 0L }
        }
      }
      null
    }.getOrNull()
  }

  private fun resolveMediaItem(uri: Uri, fallbackFavorites: Set<String>): SoftCamMediaItem? {
    return runCatching {
      val resolver = context.contentResolver
      val mime = resolver.getType(uri) ?: ""
      val isVideo = mime.startsWith("video/") || uri.toString().endsWith(".mp4")
      var displayName = uri.lastPathSegment ?: "SoftCam"
      var dateSec = 0L
      var isFavMediaStore = false
      var durationMs = 0L
      var width = 0
      var height = 0
      var sizeBytes = 0L

      val cols = buildList {
        add(MediaStore.MediaColumns.DISPLAY_NAME)
        add(MediaStore.MediaColumns.DATE_ADDED)
        add(MediaStore.MediaColumns.WIDTH)
        add(MediaStore.MediaColumns.HEIGHT)
        add(MediaStore.MediaColumns.SIZE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          add(MediaStore.MediaColumns.IS_FAVORITE)
        }
        if (isVideo) {
          add(MediaStore.Video.VideoColumns.DURATION)
        }
      }.toTypedArray()

      resolver.query(uri, cols, null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return null
        cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let {
          displayName = cursor.getString(it) ?: displayName
        }
        cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED).takeIf { it >= 0 }?.let {
          dateSec = cursor.getLong(it)
        }
        cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH).takeIf { it >= 0 }?.let {
          width = cursor.getInt(it)
        }
        cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT).takeIf { it >= 0 }?.let {
          height = cursor.getInt(it)
        }
        cursor.getColumnIndex(MediaStore.MediaColumns.SIZE).takeIf { it >= 0 }?.let {
          sizeBytes = cursor.getLong(it)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          cursor.getColumnIndex(MediaStore.MediaColumns.IS_FAVORITE).takeIf { it >= 0 }?.let {
            isFavMediaStore = cursor.getInt(it) == 1
          }
        }
        if (isVideo) {
          cursor.getColumnIndex(MediaStore.Video.VideoColumns.DURATION).takeIf { it >= 0 }?.let {
            durationMs = cursor.getLong(it)
          }
        }
      }
      val isMotion = !isVideo && hasEmbeddedMotionMp4(uri)
      SoftCamMediaItem(
        uri = uri,
        displayName = displayName,
        isVideo = isVideo,
        isMotionPhoto = isMotion,
        dateAddedSec = dateSec,
        isFavorite = isFavMediaStore || (uri.toString() in fallbackFavorites),
        durationMs = durationMs,
        width = width,
        height = height,
        sizeBytes = sizeBytes,
      )
    }.getOrNull()
  }

  private fun queryOwnedMediaStoreFallback(fallbackFavorites: Set<String>): List<SoftCamMediaItem> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
    val results = mutableListOf<SoftCamMediaItem>()
    val imgProjection = buildList {
      add(MediaStore.MediaColumns._ID)
      add(MediaStore.MediaColumns.DISPLAY_NAME)
      add(MediaStore.MediaColumns.DATE_ADDED)
      add(MediaStore.MediaColumns.WIDTH)
      add(MediaStore.MediaColumns.HEIGHT)
      add(MediaStore.MediaColumns.SIZE)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        add(MediaStore.MediaColumns.IS_FAVORITE)
      }
    }.toTypedArray()
    val selection = "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?"
    val args = arrayOf(context.packageName)

    runCatching {
      context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        imgProjection,
        selection,
        args,
        "${MediaStore.MediaColumns.DATE_ADDED} DESC",
      )?.use { c ->
        val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
        val dateCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
        val wCol = c.getColumnIndex(MediaStore.MediaColumns.WIDTH)
        val hCol = c.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
        val sizeCol = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
        val favCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          c.getColumnIndex(MediaStore.MediaColumns.IS_FAVORITE)
        } else -1

        while (c.moveToNext()) {
          val id = c.getLong(idCol)
          val name = c.getString(nameCol) ?: "IMG"
          val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
          val isFavStore = favCol >= 0 && c.getInt(favCol) == 1
          results += SoftCamMediaItem(
            uri = uri,
            displayName = name,
            isVideo = false,
            isMotionPhoto = hasEmbeddedMotionMp4(uri),
            dateAddedSec = c.getLong(dateCol),
            isFavorite = isFavStore || (uri.toString() in fallbackFavorites),
            width = if (wCol >= 0) c.getInt(wCol) else 0,
            height = if (hCol >= 0) c.getInt(hCol) else 0,
            sizeBytes = if (sizeCol >= 0) c.getLong(sizeCol) else 0L,
          )
        }
      }
    }

    val vidProjection = imgProjection + MediaStore.Video.VideoColumns.DURATION
    runCatching {
      context.contentResolver.query(
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        vidProjection,
        selection,
        args,
        "${MediaStore.MediaColumns.DATE_ADDED} DESC",
      )?.use { c ->
        val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
        val dateCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
        val durCol = c.getColumnIndex(MediaStore.Video.VideoColumns.DURATION)
        val wCol = c.getColumnIndex(MediaStore.MediaColumns.WIDTH)
        val hCol = c.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
        val sizeCol = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
        val favCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          c.getColumnIndex(MediaStore.MediaColumns.IS_FAVORITE)
        } else -1

        while (c.moveToNext()) {
          val id = c.getLong(idCol)
          val name = c.getString(nameCol) ?: "VID"
          val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
          val isFavStore = favCol >= 0 && c.getInt(favCol) == 1
          results += SoftCamMediaItem(
            uri = uri,
            displayName = name,
            isVideo = true,
            isMotionPhoto = false,
            dateAddedSec = c.getLong(dateCol),
            isFavorite = isFavStore || (uri.toString() in fallbackFavorites),
            durationMs = if (durCol >= 0) c.getLong(durCol) else 0L,
            width = if (wCol >= 0) c.getInt(wCol) else 0,
            height = if (hCol >= 0) c.getInt(hCol) else 0,
            sizeBytes = if (sizeCol >= 0) c.getLong(sizeCol) else 0L,
          )
        }
      }
    }

    return results.sortedByDescending { it.dateAddedSec }
  }

  private fun hasEmbeddedMotionMp4(uri: Uri): Boolean {
    return runCatching {
      context.contentResolver.openInputStream(uri)?.use { input ->
        MotionPhotoXmp.parseXmpFromJpegStream(input)?.isMotionPhoto == true
      } ?: false
    }.getOrDefault(false)
  }

  private fun encodeBitmapToHeicFile(
    bitmap: Bitmap,
    ts: Long,
    prefer10Bit: Boolean = false,
  ): File? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
    val outFile = File(context.cacheDir, "heif_$ts.heic")
    val width = (bitmap.width / 2) * 2
    val height = (bitmap.height / 2) * 2
    if (width < 64 || height < 64) return null

    return runCatching {
      val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC)
      val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC, width, height).apply {
        setInteger(
          MediaFormat.KEY_COLOR_FORMAT,
          MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
        )
        setInteger(MediaFormat.KEY_QUALITY, 96)
        if (prefer10Bit && supportsHeicMain10Profile()) {
          setInteger(
            MediaFormat.KEY_PROFILE,
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10,
          )
        }
      }
      runCatching {
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
      }.getOrElse {
        // Fallback to default 8-bit HEIC if 10-bit profile configuration rejected by HAL
        format.removeKey(MediaFormat.KEY_PROFILE)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
      }
      codec.start()

      val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_HEIF)
      // Exact 1px trim instead of resampling blur if bitmap dimension is odd
      val trimmed = if (bitmap.width != width || bitmap.height != height) {
        Bitmap.createBitmap(bitmap, 0, 0, width, height)
      } else {
        bitmap
      }
      val nv12 = bitmapToNv12(trimmed, width, height)
      if (trimmed !== bitmap) trimmed.recycle()

      val inIdx = codec.dequeueInputBuffer(20_000)
      if (inIdx >= 0) {
        val codecImage = runCatching { codec.getInputImage(inIdx) }.getOrNull()
        val wrote = if (codecImage != null) {
          YuvUtils.writeTightNv12ToCodecImage(nv12, width, height, codecImage)
        } else {
          false
        }
        if (!wrote) {
          val inBuf = codec.getInputBuffer(inIdx)
          inBuf?.clear()
          inBuf?.put(nv12)
        }
        codec.queueInputBuffer(inIdx, 0, nv12.size, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
      }

      val info = MediaCodec.BufferInfo()
      var track = -1
      var started = false
      var samplesWritten = 0
      val deadline = System.currentTimeMillis() + 2000L
      while (System.currentTimeMillis() < deadline) {
        val outIdx = codec.dequeueOutputBuffer(info, 20_000)
        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          track = muxer.addTrack(codec.outputFormat)
          muxer.start()
          started = true
        } else if (outIdx >= 0) {
          val outBuf: ByteBuffer? = codec.getOutputBuffer(outIdx)
          if (outBuf != null && info.size > 0 && started && track >= 0) {
            outBuf.position(info.offset)
            outBuf.limit(info.offset + info.size)
            muxer.writeSampleData(track, outBuf, info)
            samplesWritten++
          }
          val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
          codec.releaseOutputBuffer(outIdx, false)
          if (eos) break
        }
      }
      runCatching { codec.stop() }
      runCatching { codec.release() }
      if (started && samplesWritten > 0) runCatching { muxer.stop() }
      runCatching { muxer.release() }
      outFile.takeIf { samplesWritten > 0 && it.exists() && it.length() > 512 }
    }.getOrNull()
  }

  private fun supportsHeicMain10Profile(): Boolean {
    return runCatching {
      val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
      codecs.any { info ->
        info.isEncoder && info.supportedTypes.any {
          it.equals(MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC, ignoreCase = true)
        } && runCatching {
          info.getCapabilitiesForType(MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC)
            .profileLevels.any {
              it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
            }
        }.getOrDefault(false)
      }
    }.getOrDefault(false)
  }

  private fun bitmapToNv12(bitmap: Bitmap, width: Int, height: Int): ByteArray {
    val argb = IntArray(width * height)
    bitmap.getPixels(argb, 0, width, 0, 0, width, height)
    val yuv = ByteArray(width * height * 3 / 2)
    var yIdx = 0
    var uvIdx = width * height
    for (j in 0 until height) {
      for (i in 0 until width) {
        val c = argb[j * width + i]
        val r = (c shr 16) and 0xff
        val g = (c shr 8) and 0xff
        val b = c and 0xff
        yuv[yIdx++] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255).toByte()
        if (j % 2 == 0 && i % 2 == 0 && uvIdx + 1 < yuv.size) {
          yuv[uvIdx++] = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
          yuv[uvIdx++] = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
        }
      }
    }
    return yuv
  }



  private fun applyWatermarkIfEnabled(source: Bitmap, config: WatermarkRenderConfig?): Bitmap {
    if (config == null || !config.enabled) return source
    val out = source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
    val canvas = Canvas(out)
    val minDim = minOf(out.width, out.height).toFloat()
    val margin = (minDim * 0.036f).coerceAtLeast(24f)
    val textSize = (minDim * 0.025f).coerceIn(24f, 64f)
    val subTextSize = textSize * 0.80f

    val primaryText = config.text.ifBlank { "SoftCam" }
    val parts = buildList {
      add(primaryText)
      if (config.showLensBadge) add(config.zoomLabel)
      if (config.showTimestamp) {
        val fmt = SimpleDateFormat("dd MMM • HH:mm", Locale.getDefault())
        add(fmt.format(Date()))
      }
    }
    val labelText = parts.joinToString("  •  ")

    val textPaint = Paint(
      Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG,
    ).apply {
      color = 0xFFFFFFFF.toInt()
      this.textSize = textSize
      typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
      if (config.style == WatermarkStyle.MINIMAL_TEXT) {
        setShadowLayer(textSize * 0.25f, 0f, textSize * 0.08f, 0xBB000000.toInt())
      }
    }

    val textWidth = textPaint.measureText(labelText)
    val fm = textPaint.fontMetrics
    val textHeight = fm.descent - fm.ascent

    if (config.style == WatermarkStyle.MINIMAL_TEXT) {
      val drawX = when (config.position) {
        WatermarkPosition.BOTTOM_LEFT, WatermarkPosition.TOP_LEFT -> margin
        WatermarkPosition.BOTTOM_CENTER -> (out.width - textWidth) / 2f
        WatermarkPosition.BOTTOM_RIGHT, WatermarkPosition.TOP_RIGHT -> out.width - margin - textWidth
      }
      val drawY = when (config.position) {
        WatermarkPosition.TOP_LEFT, WatermarkPosition.TOP_RIGHT -> margin - fm.ascent
        else -> out.height - margin - fm.descent
      }
      canvas.drawText(labelText, drawX, drawY, textPaint)
      return out
    }

    // Fluid Glass floating capsule watermark
    val iconSize = textSize * 1.15f
    val hPad = textSize * 0.95f
    val vPad = textSize * 0.55f
    val iconGap = textSize * 0.50f
    val pillW = hPad * 2f + iconSize + iconGap + textWidth
    val pillH = textHeight + vPad * 2f
    val radius = pillH / 2f

    val left = when (config.position) {
      WatermarkPosition.BOTTOM_LEFT, WatermarkPosition.TOP_LEFT -> margin
      WatermarkPosition.BOTTOM_CENTER -> (out.width - pillW) / 2f
      WatermarkPosition.BOTTOM_RIGHT, WatermarkPosition.TOP_RIGHT -> out.width - margin - pillW
    }
    val top = when (config.position) {
      WatermarkPosition.TOP_LEFT, WatermarkPosition.TOP_RIGHT -> margin
      else -> out.height - margin - pillH
    }
    val rect = RectF(left, top, left + pillW, top + pillH)

    // Soft ambient shadow + glass body
    val bgAlphaInt = (config.glassAlpha.coerceIn(0.2f, 0.85f) * 255).toInt()
    val glassBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = (bgAlphaInt shl 24) or 0x1C1C1E
      setShadowLayer(pillH * 0.28f, 0f, pillH * 0.12f, 0x66000000)
    }
    canvas.drawRoundRect(rect, radius, radius, glassBgPaint)

    // Top specular glass highlight
    val specularPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      shader = LinearGradient(
        rect.left,
        rect.top,
        rect.left,
        rect.bottom,
        0x36FFFFFF,
        0x00FFFFFF,
        Shader.TileMode.CLAMP,
      )
    }
    canvas.drawRoundRect(rect, radius, radius, specularPaint)

    // Specular gradient border (0.35 -> 0.08 alpha)
    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      strokeWidth = (minDim * 0.0022f).coerceIn(1.5f, 4f)
      shader = LinearGradient(
        rect.left,
        rect.top,
        rect.right,
        rect.bottom,
        0x59FFFFFF,
        0x14FFFFFF,
        Shader.TileMode.CLAMP,
      )
    }
    canvas.drawRoundRect(rect, radius, radius, borderPaint)

    // Mini yellow concentric SoftCam Live/Aperture emblem
    val cx = left + hPad + iconSize / 2f
    val cy = top + pillH / 2f
    val emblemStroke = (iconSize * 0.11f).coerceAtLeast(2f)
    val emblemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = 0xFFFFD60A.toInt()
      style = Paint.Style.STROKE
      strokeWidth = emblemStroke
    }
    canvas.drawCircle(cx, cy, iconSize * 0.44f, emblemPaint)
    canvas.drawCircle(cx, cy, iconSize * 0.24f, emblemPaint)
    canvas.drawCircle(cx, cy, iconSize * 0.09f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = 0xFFFFD60A.toInt()
    })

    // Custom text + optional lens/timestamp
    val textX = left + hPad + iconSize + iconGap
    val baseline = cy - (fm.ascent + fm.descent) / 2f
    canvas.drawText(primaryText, textX, baseline, textPaint)

    val suffixParts = buildList {
      if (config.showLensBadge) add(config.zoomLabel)
      if (config.showTimestamp) {
        val fmt = SimpleDateFormat("dd MMM • HH:mm", Locale.getDefault())
        add(fmt.format(Date()))
      }
    }
    if (suffixParts.isNotEmpty()) {
      val primaryW = textPaint.measureText(primaryText)
      val subPaint = Paint(
        Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG,
      ).apply {
        color = 0xCCFFD60A.toInt()
        this.textSize = subTextSize
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
      }
      val suffix = "  •  " + suffixParts.joinToString("  •  ")
      canvas.drawText(suffix, textX + primaryW, baseline, subPaint)
    }
    return out
  }
}
