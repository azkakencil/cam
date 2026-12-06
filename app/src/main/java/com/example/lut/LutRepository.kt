package com.example.lut

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.LruCache
import com.example.R
import com.example.settings.SmoothPreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed class LutImportResult {
  data class Success(val item: LutItem) : LutImportResult()
  data class Duplicate(val existingName: String) : LutImportResult()
  data class Error(val message: String) : LutImportResult()
}

/**
 * Single source of truth for built-in and imported 3D LUTs, thumbnails, disk files, and DataStore metadata.
 */
@Singleton
class LutRepository @Inject constructor(
  @ApplicationContext private val context: Context,
  private val preferences: SmoothPreferencesRepository,
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private val lutsDir: File by lazy {
    File(context.filesDir, "luts").apply { mkdirs() }
  }
  private val thumbsDir: File by lazy {
    File(context.filesDir, "lut_thumbs").apply { mkdirs() }
  }

  // Memory cache of parsed LutData (bounded to 8 active LUTs)
  private val lutDataCache = object : LruCache<String, LutData>(8) {}

  // Memory cache of rendered sample thumbnails
  private val thumbBitmapCache = object : LruCache<String, Bitmap>(24) {}

  @Volatile
  private var cachedSampleBitmap: Bitmap? = null

  val lutsFlow: StateFlow<List<LutItem>> = preferences.lutIndexFlow.map { index ->
    val builtIns = BuiltInLuts.catalog.map { base ->
      val thumbFile = File(thumbsDir, "${base.id}.jpg")
      base.copy(
        isFavorite = !base.isIdentity && base.id in index.favoriteIds,
        sortOrder = index.customOrders[base.id] ?: base.sortOrder,
        thumbnailPath = thumbFile.takeIf { it.exists() }?.absolutePath,
      )
    }
    val imported = index.importedLuts.mapNotNull { item ->
      val cubeFile = File(lutsDir, "${item.id}.cube")
      if (!cubeFile.exists()) return@mapNotNull null
      val thumbFile = File(thumbsDir, "${item.id}.jpg")
      item.copy(
        isFavorite = item.id in index.favoriteIds || item.isFavorite,
        sortOrder = index.customOrders[item.id] ?: item.sortOrder,
        thumbnailPath = thumbFile.takeIf { it.exists() }?.absolutePath ?: item.thumbnailPath,
      )
    }

    val all = builtIns + imported
    // "Asli (tanpa LUT)" always first; then built-ins & imported ordered cleanly
    val identity = all.first { it.isIdentity }
    val others = all.filterNot { it.isIdentity }
      .sortedWith(compareBy<LutItem> { it.source != LutSource.BUILTIN }.thenBy { it.sortOrder }.thenBy { it.name })
    listOf(identity) + others
  }.stateIn(scope, SharingStarted.Eagerly, BuiltInLuts.catalog)

  val recentLutIdsFlow: Flow<List<String>> = preferences.lutIndexFlow.map { it.recentIds }

  val activeLutIdFlow: Flow<String> = preferences.settingsFlow
    .map { it.selectedLutId }
    .distinctUntilChanged()

  val activeLutIntensityFlow: Flow<Int> = preferences.settingsFlow
    .map { it.lutIntensity }
    .distinctUntilChanged()

  /**
   * Emits the active [LutData] whenever [selectedLutId] or imported index changes.
   * Null means "Asli (tanpa LUT)".
   */
  val activeLutDataFlow: StateFlow<LutData?> = combine(
    activeLutIdFlow,
    preferences.lutIndexFlow,
  ) { id, _ ->
    withContext(Dispatchers.IO) {
      loadLutData(id)
    }
  }.stateIn(scope, SharingStarted.Eagerly, null)

  init {
    scope.launch {
      preferences.migrateLegacyFilterPresetIfNeeded()
    }
  }

  suspend fun selectLut(id: String) {
    preferences.updateSelectedLutId(id)
  }

  suspend fun setIntensity(percent: Int) {
    preferences.updateLutIntensity(percent)
  }

  suspend fun toggleFavorite(id: String) {
    if (id == LutConstants.IDENTITY_LUT_ID) return
    preferences.updateLutIndex { index ->
      val nextFavs = if (id in index.favoriteIds) {
        index.favoriteIds - id
      } else {
        index.favoriteIds + id
      }
      val updatedImported = index.importedLuts.map {
        if (it.id == id) it.copy(isFavorite = id in nextFavs) else it
      }
      index.copy(favoriteIds = nextFavs, importedLuts = updatedImported)
    }
  }

  suspend fun renameLut(id: String, newName: String): Boolean {
    val trimmed = newName.trim().take(48)
    if (trimmed.isEmpty() || id == LutConstants.IDENTITY_LUT_ID) return false
    var changed = false
    preferences.updateLutIndex { index ->
      val updated = index.importedLuts.map { item ->
        if (item.id == id && item.source == LutSource.IMPORTED) {
          changed = true
          item.copy(name = trimmed)
        } else {
          item
        }
      }
      index.copy(importedLuts = updated)
    }
    return changed
  }

  suspend fun deleteLut(id: String): Boolean = withContext(Dispatchers.IO) {
    if (id == LutConstants.IDENTITY_LUT_ID) return@withContext false
    val target = lutsFlow.value.firstOrNull { it.id == id && it.source == LutSource.IMPORTED }
      ?: return@withContext false

    lutDataCache.remove(target.id)
    thumbBitmapCache.remove(target.id)
    runCatching { File(lutsDir, "${target.id}.cube").delete() }
    runCatching { File(thumbsDir, "${target.id}.jpg").delete() }

    val currentlySelected = preferences.settingsFlow
    var wasActive = false
    preferences.updateLutIndex { index ->
      index.copy(
        importedLuts = index.importedLuts.filterNot { it.id == id },
        favoriteIds = index.favoriteIds - id,
        recentIds = index.recentIds.filterNot { it == id },
        customOrders = index.customOrders - id,
      )
    }
    // Check current selection and reset to "none" if active LUT was deleted
    currentlySelected.collectOnce { state ->
      if (state.selectedLutId == id) {
        wasActive = true
        preferences.updateSelectedLutId(LutConstants.IDENTITY_LUT_ID)
      }
    }
    wasActive || true
  }

  private suspend inline fun <T> Flow<T>.collectOnce(crossinline block: suspend (T) -> Unit) {
    firstOrNull()?.let { block(it) }
  }

  suspend fun loadLutData(id: String): LutData? {
    if (id == LutConstants.IDENTITY_LUT_ID) return null
    lutDataCache.get(id)?.let { return it }

    val builtIn = BuiltInLuts.buildLutData(id)
    if (builtIn != null) {
      lutDataCache.put(id, builtIn)
      return builtIn
    }

    return withContext(Dispatchers.IO) {
      val cubeFile = File(lutsDir, "$id.cube")
      if (!cubeFile.exists()) return@withContext null
      runCatching {
        FileInputStream(cubeFile).use { stream ->
          CubeParser.parse(stream, lutId = id).lutData
        }
      }.getOrNull()?.also { parsed ->
        lutDataCache.put(id, parsed)
      }
    }
  }

  suspend fun importLutFromUri(uri: Uri): LutImportResult = withContext(Dispatchers.IO) {
    try {
      val displayName = queryDisplayName(uri) ?: "LUT_Impor"
      val mime = context.contentResolver.getType(uri)?.lowercase() ?: ""
      val lowerName = displayName.lowercase()

      // Check size if known before opening stream
      val knownSize = querySizeBytes(uri)
      if (knownSize != null && knownSize > LutConstants.MAX_IMPORT_BYTES) {
        return@withContext LutImportResult.Error("$displayName terlalu besar (> 25 MB)")
      }

      val id = "imp_${UUID.randomUUID().toString().replace("-", "").take(12)}"
      val isPng = mime.contains("png") || lowerName.endsWith(".png")

      val parsed = context.contentResolver.openInputStream(uri)?.use { stream ->
        if (isPng) {
          PngLutParser.parse(stream, lutId = id)
        } else {
          CubeParser.parse(stream, lutId = id)
        }
      } ?: return@withContext LutImportResult.Error("Tidak dapat membaca $displayName")

      // Duplicate check via SHA-256 content hash
      val existingDuplicate = lutsFlow.value.firstOrNull {
        it.source == LutSource.IMPORTED && it.contentHash.isNotEmpty() && it.contentHash == parsed.contentHash
      }
      if (existingDuplicate != null) {
        return@withContext LutImportResult.Duplicate(existingDuplicate.name)
      }

      val cleanName = (parsed.title?.takeIf { it.isNotBlank() }
        ?: displayName.substringBeforeLast('.').ifBlank { "LUT Impor" }).take(42)

      // Persist canonical .cube file into filesDir/luts/<id>.cube
      val destFile = File(lutsDir, "$id.cube")
      FileOutputStream(destFile).use { out ->
        CubeParser.writeCanonicalCube(parsed.lutData, cleanName, out)
      }

      lutDataCache.put(id, parsed.lutData)
      val thumbPath = renderAndCacheThumbnail(id, parsed.lutData)?.absolutePath

      val item = LutItem(
        id = id,
        name = cleanName,
        description = "LUT Impor ${parsed.lutData.gridSize}³ (sRGB/Rec.709)",
        source = LutSource.IMPORTED,
        gridSize = parsed.lutData.gridSize,
        fileName = displayName,
        sizeBytes = parsed.byteCount,
        createdAt = System.currentTimeMillis(),
        isFavorite = false,
        thumbnailPath = thumbPath,
        contentHash = parsed.contentHash,
        sortOrder = (lutsFlow.value.maxOfOrNull { it.sortOrder } ?: 10) + 1,
      )

      preferences.updateLutIndex { index ->
        index.copy(importedLuts = index.importedLuts + item)
      }
      LutImportResult.Success(item)
    } catch (e: CubeParseException) {
      LutImportResult.Error(e.message ?: "Format file LUT tidak valid")
    } catch (e: Throwable) {
      LutImportResult.Error("Gagal mengimpor LUT: ${e.localizedMessage ?: "File rusak"}")
    }
  }

  /**
   * Loads or generates the preview thumbnail for [item] from the bundled sample photo
   * using the exact same trilinear LUT processor as the camera pipeline.
   */
  suspend fun getOrGenerateThumbnailBitmap(item: LutItem): Bitmap? {
    thumbBitmapCache.get(item.id)?.let { if (!it.isRecycled) return it }

    return withContext(Dispatchers.IO) {
      val thumbFile = File(thumbsDir, "${item.id}.jpg")
      if (thumbFile.exists() && thumbFile.length() > 128L) {
        val decoded = BitmapFactory.decodeFile(thumbFile.absolutePath)
        if (decoded != null) {
          thumbBitmapCache.put(item.id, decoded)
          return@withContext decoded
        }
      }
      val lutData = loadLutData(item.id)
      val rendered = renderSampleWithLut(lutData) ?: return@withContext null
      runCatching {
        FileOutputStream(thumbFile).use { out ->
          rendered.compress(Bitmap.CompressFormat.JPEG, 88, out)
        }
      }
      thumbBitmapCache.put(item.id, rendered)
      rendered
    }
  }

  private fun renderAndCacheThumbnail(id: String, lutData: LutData): File? {
    val rendered = renderSampleWithLut(lutData) ?: return null
    val thumbFile = File(thumbsDir, "$id.jpg")
    runCatching {
      FileOutputStream(thumbFile).use { out ->
        rendered.compress(Bitmap.CompressFormat.JPEG, 88, out)
      }
      thumbBitmapCache.put(id, rendered)
    }.onFailure {
      return null
    }
    return thumbFile
  }

  private fun renderSampleWithLut(lutData: LutData?): Bitmap? {
    val sample = getOrLoadSampleBitmap() ?: return null
    return if (lutData == null) {
      sample.copy(Bitmap.Config.ARGB_8888, false)
    } else {
      LutProcessor.applyToBitmapSync(sample, lutData, 100)
    }
  }

  private fun getOrLoadSampleBitmap(): Bitmap? {
    cachedSampleBitmap?.let { if (!it.isRecycled) return it }
    val raw = runCatching {
      context.assets.open("lut_sample.jpg").use { BitmapFactory.decodeStream(it) }
    }.getOrNull()
      ?: BitmapFactory.decodeResource(context.resources, R.drawable.img_lut_sample_1796527736708)
      ?: return null

    val maxSide = maxOf(raw.width, raw.height).coerceAtLeast(1)
    val scaled = if (maxSide > 260) {
      val scale = 260f / maxSide
      val w = (raw.width * scale).toInt().coerceAtLeast(32)
      val h = (raw.height * scale).toInt().coerceAtLeast(32)
      Bitmap.createScaledBitmap(raw, w, h, true).also {
        if (it !== raw) raw.recycle()
      }
    } else {
      raw
    }
    cachedSampleBitmap = scaled
    return scaled
  }

  fun internalLutFilePath(id: String): String {
    return if (id == LutConstants.IDENTITY_LUT_ID || id.startsWith("builtin_")) {
      "asset://builtin/$id.cube (prosedural 33³)"
    } else {
      File(lutsDir, "$id.cube").absolutePath
    }
  }

  private fun queryDisplayName(uri: Uri): String? {
    return runCatching {
      context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
          val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (idx >= 0) c.getString(idx) else null
        } else null
      }
    }.getOrNull() ?: uri.lastPathSegment
  }

  private fun querySizeBytes(uri: Uri): Long? {
    return runCatching {
      context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
          val idx = c.getColumnIndex(OpenableColumns.SIZE)
          if (idx >= 0 && !c.isNull(idx)) c.getLong(idx) else null
        } else null
      }
    }.getOrNull()
  }
}
