package com.example.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import javax.inject.Inject
import javax.inject.Singleton

private val Context.softCamDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "softcam_preferences"
)

enum class SmoothPreset(val label: String, val subtitle: String) {
  NATURAL("Natural", "Respons alami seimbang"),
  CINEMATIC_SMOOTH("Cinematic Smooth", "Transisi lambat, rack focus halus, 24 fps"),
  SPORT_STABILIZED("Sport Stabilized", "Zoom cepat, EIS penuh & gyro filter, 60 fps"),
  LOW_POWER("Low Power", "Hemat daya, kurangi shader & blur kaca"),
}

enum class SmoothZoomSpeed(val label: String, val durationMs: Int) {
  SLOW("Lambat", 580),
  NORMAL("Normal", 320),
  FAST("Cepat", 150),
}

enum class SmoothUiQuality(val label: String) {
  FULL("Penuh"),
  REDUCED("Hemat"),
  OFF("Mati"),
}

enum class EisMode(val label: String) {
  AUTO("Otomatis"),
  OFF("Off"),
  STANDARD("Standard"),
  CINEMATIC("Cinematic"),
}

enum class AspectRatioOption(val label: String, val ratioValue: Float?) {
  RATIO_4_3("4:3", 4f / 3f),
  RATIO_16_9("16:9", 16f / 9f),
  RATIO_1_1("1:1", 1f),
}

enum class FlashModeOption(val label: String) {
  AUTO("Auto"),
  ON("Nyala"),
  OFF("Mati"),
}

@Serializable
data class LutPersistedIndex(
  val importedLuts: List<com.example.lut.LutItem> = emptyList(),
  val favoriteIds: Set<String> = emptySet(),
  val customOrders: Map<String, Int> = emptyMap(),
  val recentIds: List<String> = emptyList(),
)

enum class PhotoFormat(val label: String) {
  JPEG("JPEG"),
  HEIF("HEIF"),
  JPEG_ULTRA_HDR("Ultra HDR"),
}

enum class PhotoQualityPreset(val label: String, val jpegQuality: Int) {
  STANDARD("Standar", 96),
  HIGH("Tinggi", 98),
  MAXIMUM("Maksimum", 100),
}

enum class VideoResolutionOption(val label: String) {
  AUTO("Otomatis"),
  FHD_1080P("1080p"),
  UHD_4K("4K"),
}

enum class SharpnessLevel(val label: String) {
  NATURAL("Alami"),
  SHARP("Tajam"),
}

enum class VideoPriority(val label: String) {
  STABILIZATION("Prioritas Stabil"),
  RESOLUTION("Prioritas Resolusi"),
}

enum class CameraMode(val label: String) {
  CINEMATIC("CINEMATIC"),
  VIDEO("VIDEO"),
  FOTO("FOTO"),
  POTRET("POTRET"),
  PANO("PANO"),
}

enum class UltraWideMode(val label: String) {
  ZOOM_0_5("0.5x"),
  ZOOM_0_6("0.6x"),
  BOTH("0.5x / 0.6x"),
}

enum class WatermarkStyle(val label: String) {
  FLUID_GLASS("Fluid Glass"),
  MINIMAL_TEXT("Teks Tipis"),
}

enum class WatermarkPosition(val label: String) {
  BOTTOM_LEFT("Kiri Bawah"),
  BOTTOM_CENTER("Tengah Bawah"),
  BOTTOM_RIGHT("Kanan Bawah"),
  TOP_LEFT("Kiri Atas"),
  TOP_RIGHT("Kanan Atas"),
}

data class SmoothSettingsState(
  val preset: SmoothPreset = SmoothPreset.NATURAL,
  val zoomSpeed: SmoothZoomSpeed = SmoothZoomSpeed.NORMAL,
  val focusDurationMs: Int = 360,
  val smoothExposureRamp: Boolean = true,
  val smoothFrameGyro: Boolean = true,
  val smoothUiQuality: SmoothUiQuality = SmoothUiQuality.FULL,
  val targetFps: Int = 30,
  val eisMode: EisMode = EisMode.AUTO,
  val livePhotoEnabled: Boolean = true,
  val liveAudioEnabled: Boolean = false,
  val saveSeparateLiveVideo: Boolean = false,
  val liveHoldStillHintEnabled: Boolean = true,
  val liveClipStabilizationEnabled: Boolean = true,
  val aspectRatio: AspectRatioOption = AspectRatioOption.RATIO_4_3,
  val showGrid: Boolean = true,
  val showHorizonLevel: Boolean = true,
  val showHistogram: Boolean = false,
  val hdrEnabled: Boolean = true,
  val photoFormat: PhotoFormat = PhotoFormat.JPEG,
  val photoQualityPreset: PhotoQualityPreset = PhotoQualityPreset.MAXIMUM,
  val autoNightModeEnabled: Boolean = true,
  val smartHoldStillEnabled: Boolean = true,
  val maxResolutionEnabled: Boolean = false,
  val sharpnessLevel: SharpnessLevel = SharpnessLevel.NATURAL,
  val heic10BitEnabled: Boolean = false,
  val focusPeakingEnabled: Boolean = false,
  val showIspDebugBadge: Boolean = false,
  val videoResolution: VideoResolutionOption = VideoResolutionOption.AUTO,
  val videoPriority: VideoPriority = VideoPriority.STABILIZATION,
  val saveSpaceHevcEnabled: Boolean = false,
  val hdr10VideoEnabled: Boolean = false,
  val softwareStabEnabled: Boolean = true,
  val selectedLutId: String = com.example.lut.LutConstants.IDENTITY_LUT_ID,
  val lutIntensity: Int = com.example.lut.LutConstants.DEFAULT_INTENSITY,
  val timerSeconds: Int = 0,
  val ultraWideMode: UltraWideMode = UltraWideMode.BOTH,
  val watermarkEnabled: Boolean = true,
  val watermarkStyle: WatermarkStyle = WatermarkStyle.FLUID_GLASS,
  val watermarkText: String = "Shot on SoftCam",
  val watermarkPosition: WatermarkPosition = WatermarkPosition.BOTTOM_LEFT,
  val watermarkShowLensBadge: Boolean = true,
  val watermarkShowTimestamp: Boolean = false,
  val watermarkGlassAlpha: Float = 0.42f,
)

@Singleton
class SmoothPreferencesRepository @Inject constructor(
  @ApplicationContext private val context: Context,
) {
  private object Keys {
    val PRESET = stringPreferencesKey("smooth_preset")
    val ZOOM_SPEED = stringPreferencesKey("smooth_zoom_speed")
    val FOCUS_DURATION_MS = intPreferencesKey("smooth_focus_duration_ms")
    val EXPOSURE_RAMP = booleanPreferencesKey("smooth_exposure_ramp")
    val FRAME_GYRO = booleanPreferencesKey("smooth_frame_gyro")
    val UI_QUALITY = stringPreferencesKey("smooth_ui_quality")
    val TARGET_FPS = intPreferencesKey("target_fps")
    val EIS_MODE = stringPreferencesKey("eis_mode")
    val LIVE_PHOTO = booleanPreferencesKey("live_photo_enabled")
    val LIVE_AUDIO = booleanPreferencesKey("live_audio_enabled")
    val LIVE_SEPARATE_VIDEO = booleanPreferencesKey("live_separate_video")
    val LIVE_HOLD_HINT = booleanPreferencesKey("live_hold_still_hint")
    val LIVE_CLIP_STAB = booleanPreferencesKey("live_clip_stabilization_enabled")
    val ASPECT_RATIO = stringPreferencesKey("aspect_ratio")
    val SHOW_GRID = booleanPreferencesKey("show_grid")
    val SHOW_HORIZON = booleanPreferencesKey("show_horizon")
    val SHOW_HISTOGRAM = booleanPreferencesKey("show_histogram")
    val HDR_ENABLED = booleanPreferencesKey("hdr_enabled")
    val PHOTO_FORMAT = stringPreferencesKey("photo_format")
    val PHOTO_QUALITY_PRESET = stringPreferencesKey("photo_quality_preset")
    val AUTO_NIGHT_MODE = booleanPreferencesKey("auto_night_mode_enabled")
    val SMART_HOLD_STILL = booleanPreferencesKey("smart_hold_still_enabled")
    val MAX_RESOLUTION = booleanPreferencesKey("max_resolution_enabled")
    val SHARPNESS_LEVEL = stringPreferencesKey("sharpness_level")
    val HEIC_10_BIT = booleanPreferencesKey("heic_10_bit_enabled")
    val FOCUS_PEAKING = booleanPreferencesKey("focus_peaking_enabled")
    val SHOW_ISP_DEBUG = booleanPreferencesKey("show_isp_debug_badge")
    val VIDEO_RESOLUTION = stringPreferencesKey("video_resolution")
    val VIDEO_PRIORITY = stringPreferencesKey("video_priority")
    val SAVE_SPACE_HEVC = booleanPreferencesKey("save_space_hevc")
    val HDR10_VIDEO = booleanPreferencesKey("hdr10_video_enabled")
    val SOFTWARE_STAB = booleanPreferencesKey("software_stab_enabled")
    val FILTER_PRESET = stringPreferencesKey("filter_preset")
    val SELECTED_LUT_ID = stringPreferencesKey("selected_lut_id")
    val LUT_INTENSITY = intPreferencesKey("lut_intensity")
    val LUT_INDEX_JSON = stringPreferencesKey("lut_index_json")
    val TIMER_SECONDS = intPreferencesKey("timer_seconds")
    val GALLERY_URIS = stringPreferencesKey("gallery_uris_csv")
    val ULTRA_WIDE_MODE = stringPreferencesKey("ultra_wide_mode")
    val WATERMARK_ENABLED = booleanPreferencesKey("watermark_enabled")
    val WATERMARK_STYLE = stringPreferencesKey("watermark_style")
    val WATERMARK_TEXT = stringPreferencesKey("watermark_text")
    val WATERMARK_POSITION = stringPreferencesKey("watermark_position")
    val WATERMARK_SHOW_LENS = booleanPreferencesKey("watermark_show_lens")
    val WATERMARK_SHOW_TIMESTAMP = booleanPreferencesKey("watermark_show_timestamp")
    val WATERMARK_GLASS_ALPHA = floatPreferencesKey("watermark_glass_alpha")
    val FAVORITE_MEDIA_URIS = stringPreferencesKey("favorite_media_uris_csv")
    val DEFAULT_LIVE_EFFECT = stringPreferencesKey("default_live_effect")
    val HAS_SHOWN_LIVE_HINT = booleanPreferencesKey("has_shown_live_hint")
  }

  private val json = kotlinx.serialization.json.Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  val settingsFlow: Flow<SmoothSettingsState> = context.softCamDataStore.data.map { prefs ->
    val resolvedLutId = prefs[Keys.SELECTED_LUT_ID]
      ?: com.example.lut.LutMigration.migrateFilterPresetName(prefs[Keys.FILTER_PRESET])
    val rawIntensity = prefs[Keys.LUT_INTENSITY] ?: com.example.lut.LutConstants.DEFAULT_INTENSITY
    val validIntensity = if (rawIntensity in com.example.lut.LutConstants.ALLOWED_INTENSITIES) {
      rawIntensity
    } else {
      com.example.lut.LutConstants.ALLOWED_INTENSITIES.minByOrNull { kotlin.math.abs(it - rawIntensity) }
        ?: com.example.lut.LutConstants.DEFAULT_INTENSITY
    }
    SmoothSettingsState(
      preset = prefs[Keys.PRESET]?.let { runCatching { SmoothPreset.valueOf(it) }.getOrNull() }
        ?: SmoothPreset.NATURAL,
      zoomSpeed = prefs[Keys.ZOOM_SPEED]?.let { runCatching { SmoothZoomSpeed.valueOf(it) }.getOrNull() }
        ?: SmoothZoomSpeed.NORMAL,
      focusDurationMs = prefs[Keys.FOCUS_DURATION_MS] ?: 360,
      smoothExposureRamp = prefs[Keys.EXPOSURE_RAMP] ?: true,
      smoothFrameGyro = prefs[Keys.FRAME_GYRO] ?: true,
      smoothUiQuality = prefs[Keys.UI_QUALITY]?.let { runCatching { SmoothUiQuality.valueOf(it) }.getOrNull() }
        ?: SmoothUiQuality.FULL,
      targetFps = prefs[Keys.TARGET_FPS] ?: 30,
      eisMode = prefs[Keys.EIS_MODE]?.let { runCatching { EisMode.valueOf(it) }.getOrNull() }
        ?: EisMode.AUTO,
      livePhotoEnabled = prefs[Keys.LIVE_PHOTO] ?: true,
      liveAudioEnabled = prefs[Keys.LIVE_AUDIO] ?: false,
      saveSeparateLiveVideo = prefs[Keys.LIVE_SEPARATE_VIDEO] ?: false,
      liveHoldStillHintEnabled = prefs[Keys.LIVE_HOLD_HINT] ?: true,
      liveClipStabilizationEnabled = prefs[Keys.LIVE_CLIP_STAB] ?: true,
      aspectRatio = prefs[Keys.ASPECT_RATIO]?.let { runCatching { AspectRatioOption.valueOf(it) }.getOrNull() }
        ?: AspectRatioOption.RATIO_4_3,
      showGrid = prefs[Keys.SHOW_GRID] ?: true,
      showHorizonLevel = prefs[Keys.SHOW_HORIZON] ?: true,
      showHistogram = prefs[Keys.SHOW_HISTOGRAM] ?: false,
      hdrEnabled = prefs[Keys.HDR_ENABLED] ?: true,
      photoFormat = prefs[Keys.PHOTO_FORMAT]?.let { runCatching { PhotoFormat.valueOf(it) }.getOrNull() }
        ?: PhotoFormat.JPEG,
      photoQualityPreset = prefs[Keys.PHOTO_QUALITY_PRESET]?.let { runCatching { PhotoQualityPreset.valueOf(it) }.getOrNull() }
        ?: PhotoQualityPreset.MAXIMUM,
      autoNightModeEnabled = prefs[Keys.AUTO_NIGHT_MODE] ?: true,
      smartHoldStillEnabled = prefs[Keys.SMART_HOLD_STILL] ?: true,
      maxResolutionEnabled = prefs[Keys.MAX_RESOLUTION] ?: false,
      sharpnessLevel = prefs[Keys.SHARPNESS_LEVEL]?.let { runCatching { SharpnessLevel.valueOf(it) }.getOrNull() }
        ?: SharpnessLevel.NATURAL,
      heic10BitEnabled = prefs[Keys.HEIC_10_BIT] ?: false,
      focusPeakingEnabled = prefs[Keys.FOCUS_PEAKING] ?: false,
      showIspDebugBadge = prefs[Keys.SHOW_ISP_DEBUG] ?: false,
      videoResolution = prefs[Keys.VIDEO_RESOLUTION]?.let { runCatching { VideoResolutionOption.valueOf(it) }.getOrNull() }
        ?: VideoResolutionOption.AUTO,
      videoPriority = prefs[Keys.VIDEO_PRIORITY]?.let { runCatching { VideoPriority.valueOf(it) }.getOrNull() }
        ?: VideoPriority.STABILIZATION,
      saveSpaceHevcEnabled = prefs[Keys.SAVE_SPACE_HEVC] ?: false,
      hdr10VideoEnabled = prefs[Keys.HDR10_VIDEO] ?: false,
      softwareStabEnabled = prefs[Keys.SOFTWARE_STAB] ?: true,
      selectedLutId = resolvedLutId,
      lutIntensity = validIntensity,
      timerSeconds = prefs[Keys.TIMER_SECONDS] ?: 0,
      ultraWideMode = prefs[Keys.ULTRA_WIDE_MODE]?.let { runCatching { UltraWideMode.valueOf(it) }.getOrNull() }
        ?: UltraWideMode.BOTH,
      watermarkEnabled = prefs[Keys.WATERMARK_ENABLED] ?: true,
      watermarkStyle = prefs[Keys.WATERMARK_STYLE]?.let { runCatching { WatermarkStyle.valueOf(it) }.getOrNull() }
        ?: WatermarkStyle.FLUID_GLASS,
      watermarkText = prefs[Keys.WATERMARK_TEXT] ?: "Shot on SoftCam",
      watermarkPosition = prefs[Keys.WATERMARK_POSITION]?.let { runCatching { WatermarkPosition.valueOf(it) }.getOrNull() }
        ?: WatermarkPosition.BOTTOM_LEFT,
      watermarkShowLensBadge = prefs[Keys.WATERMARK_SHOW_LENS] ?: true,
      watermarkShowTimestamp = prefs[Keys.WATERMARK_SHOW_TIMESTAMP] ?: false,
      watermarkGlassAlpha = prefs[Keys.WATERMARK_GLASS_ALPHA] ?: 0.42f,
    )
  }

  val lutIndexFlow: Flow<LutPersistedIndex> = context.softCamDataStore.data.map { prefs ->
    prefs[Keys.LUT_INDEX_JSON]?.let { raw ->
      runCatching { json.decodeFromString<LutPersistedIndex>(raw) }.getOrNull()
    } ?: LutPersistedIndex()
  }

  val savedMediaUrisFlow: Flow<List<String>> = context.softCamDataStore.data.map { prefs ->
    prefs[Keys.GALLERY_URIS]
      ?.split("|")
      ?.filter { it.isNotBlank() }
      ?: emptyList()
  }

  val favoriteMediaUrisFlow: Flow<Set<String>> = context.softCamDataStore.data.map { prefs ->
    prefs[Keys.FAVORITE_MEDIA_URIS]
      ?.split("|")
      ?.filter { it.isNotBlank() }
      ?.toSet()
      ?: emptySet()
  }

  val defaultLiveEffectFlow: Flow<String> = context.softCamDataStore.data.map { prefs ->
    prefs[Keys.DEFAULT_LIVE_EFFECT] ?: "LIVE"
  }

  val hasShownLiveHintFlow: Flow<Boolean> = context.softCamDataStore.data.map { prefs ->
    prefs[Keys.HAS_SHOWN_LIVE_HINT] ?: false
  }

  suspend fun applyPreset(preset: SmoothPreset) {
    context.softCamDataStore.edit { prefs ->
      prefs[Keys.PRESET] = preset.name
      when (preset) {
        SmoothPreset.NATURAL -> {
          prefs[Keys.ZOOM_SPEED] = SmoothZoomSpeed.NORMAL.name
          prefs[Keys.FOCUS_DURATION_MS] = 360
          prefs[Keys.EXPOSURE_RAMP] = true
          prefs[Keys.FRAME_GYRO] = true
          prefs[Keys.UI_QUALITY] = SmoothUiQuality.FULL.name
          prefs[Keys.TARGET_FPS] = 30
          prefs[Keys.EIS_MODE] = EisMode.AUTO.name
        }
        SmoothPreset.CINEMATIC_SMOOTH -> {
          prefs[Keys.ZOOM_SPEED] = SmoothZoomSpeed.SLOW.name
          prefs[Keys.FOCUS_DURATION_MS] = 620
          prefs[Keys.EXPOSURE_RAMP] = true
          prefs[Keys.FRAME_GYRO] = true
          prefs[Keys.UI_QUALITY] = SmoothUiQuality.FULL.name
          prefs[Keys.TARGET_FPS] = 24
          prefs[Keys.EIS_MODE] = EisMode.CINEMATIC.name
        }
        SmoothPreset.SPORT_STABILIZED -> {
          prefs[Keys.ZOOM_SPEED] = SmoothZoomSpeed.FAST.name
          prefs[Keys.FOCUS_DURATION_MS] = 200
          prefs[Keys.EXPOSURE_RAMP] = true
          prefs[Keys.FRAME_GYRO] = true
          prefs[Keys.UI_QUALITY] = SmoothUiQuality.FULL.name
          prefs[Keys.TARGET_FPS] = 60
          prefs[Keys.EIS_MODE] = EisMode.CINEMATIC.name
        }
        SmoothPreset.LOW_POWER -> {
          prefs[Keys.ZOOM_SPEED] = SmoothZoomSpeed.FAST.name
          prefs[Keys.FOCUS_DURATION_MS] = 180
          prefs[Keys.EXPOSURE_RAMP] = false
          prefs[Keys.FRAME_GYRO] = false
          prefs[Keys.UI_QUALITY] = SmoothUiQuality.REDUCED.name
          prefs[Keys.TARGET_FPS] = 30
          prefs[Keys.EIS_MODE] = EisMode.OFF.name
        }
      }
    }
  }

  suspend fun updateZoomSpeed(speed: SmoothZoomSpeed) {
    context.softCamDataStore.edit { it[Keys.ZOOM_SPEED] = speed.name }
  }

  suspend fun updateFocusDurationMs(durationMs: Int) {
    context.softCamDataStore.edit { it[Keys.FOCUS_DURATION_MS] = durationMs.coerceIn(120, 800) }
  }

  suspend fun updateSmoothExposureRamp(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.EXPOSURE_RAMP] = enabled }
  }

  suspend fun updateSmoothFrameGyro(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.FRAME_GYRO] = enabled }
  }

  suspend fun updateSmoothUiQuality(quality: SmoothUiQuality) {
    context.softCamDataStore.edit { it[Keys.UI_QUALITY] = quality.name }
  }

  suspend fun updateTargetFps(fps: Int) {
    context.softCamDataStore.edit { it[Keys.TARGET_FPS] = fps }
  }

  suspend fun updateEisMode(mode: EisMode) {
    context.softCamDataStore.edit { it[Keys.EIS_MODE] = mode.name }
  }

  suspend fun updateLivePhotoEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.LIVE_PHOTO] = enabled }
  }

  suspend fun updateLiveAudioEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.LIVE_AUDIO] = enabled }
  }

  suspend fun updateSaveSeparateLiveVideo(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.LIVE_SEPARATE_VIDEO] = enabled }
  }

  suspend fun updateLiveHoldStillHintEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.LIVE_HOLD_HINT] = enabled }
  }

  suspend fun updateLiveClipStabilizationEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.LIVE_CLIP_STAB] = enabled }
  }

  suspend fun updateAspectRatio(option: AspectRatioOption) {
    context.softCamDataStore.edit { it[Keys.ASPECT_RATIO] = option.name }
  }

  suspend fun updateShowGrid(show: Boolean) {
    context.softCamDataStore.edit { it[Keys.SHOW_GRID] = show }
  }

  suspend fun updateShowHorizon(show: Boolean) {
    context.softCamDataStore.edit { it[Keys.SHOW_HORIZON] = show }
  }

  suspend fun updateShowHistogram(show: Boolean) {
    context.softCamDataStore.edit { it[Keys.SHOW_HISTOGRAM] = show }
  }

  suspend fun updateHdrEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.HDR_ENABLED] = enabled }
  }

  suspend fun updatePhotoFormat(format: PhotoFormat) {
    context.softCamDataStore.edit { it[Keys.PHOTO_FORMAT] = format.name }
  }

  suspend fun updatePhotoQualityPreset(preset: PhotoQualityPreset) {
    context.softCamDataStore.edit { it[Keys.PHOTO_QUALITY_PRESET] = preset.name }
  }

  suspend fun updateAutoNightModeEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.AUTO_NIGHT_MODE] = enabled }
  }

  suspend fun updateSmartHoldStillEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.SMART_HOLD_STILL] = enabled }
  }

  suspend fun updateMaxResolutionEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.MAX_RESOLUTION] = enabled }
  }

  suspend fun updateSharpnessLevel(level: SharpnessLevel) {
    context.softCamDataStore.edit { it[Keys.SHARPNESS_LEVEL] = level.name }
  }

  suspend fun updateHeic10BitEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.HEIC_10_BIT] = enabled }
  }

  suspend fun updateFocusPeakingEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.FOCUS_PEAKING] = enabled }
  }

  suspend fun updateShowIspDebugBadge(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.SHOW_ISP_DEBUG] = enabled }
  }

  suspend fun updateVideoResolution(resolution: VideoResolutionOption) {
    context.softCamDataStore.edit { it[Keys.VIDEO_RESOLUTION] = resolution.name }
  }

  suspend fun updateVideoPriority(priority: VideoPriority) {
    context.softCamDataStore.edit { it[Keys.VIDEO_PRIORITY] = priority.name }
  }

  suspend fun updateSaveSpaceHevcEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.SAVE_SPACE_HEVC] = enabled }
  }

  suspend fun updateHdr10VideoEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.HDR10_VIDEO] = enabled }
  }

  suspend fun updateSoftwareStabEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.SOFTWARE_STAB] = enabled }
  }

  suspend fun migrateLegacyFilterPresetIfNeeded() {
    context.softCamDataStore.edit { prefs ->
      val legacy = prefs[Keys.FILTER_PRESET]
      if (legacy != null) {
        if (prefs[Keys.SELECTED_LUT_ID] == null) {
          prefs[Keys.SELECTED_LUT_ID] = com.example.lut.LutMigration.migrateFilterPresetName(legacy)
        }
        prefs.remove(Keys.FILTER_PRESET)
      }
    }
  }

  suspend fun updateSelectedLutId(lutId: String) {
    context.softCamDataStore.edit { prefs ->
      prefs[Keys.SELECTED_LUT_ID] = lutId
      prefs.remove(Keys.FILTER_PRESET)
      if (lutId != com.example.lut.LutConstants.IDENTITY_LUT_ID) {
        val currentIdx = prefs[Keys.LUT_INDEX_JSON]?.let {
          runCatching { json.decodeFromString<LutPersistedIndex>(it) }.getOrNull()
        } ?: LutPersistedIndex()
        val updatedRecent = (listOf(lutId) + currentIdx.recentIds).distinct().take(6)
        prefs[Keys.LUT_INDEX_JSON] = json.encodeToString(currentIdx.copy(recentIds = updatedRecent))
      }
    }
  }

  suspend fun updateLutIntensity(intensityPercent: Int) {
    val valid = if (intensityPercent in com.example.lut.LutConstants.ALLOWED_INTENSITIES) {
      intensityPercent
    } else {
      com.example.lut.LutConstants.ALLOWED_INTENSITIES.minByOrNull { kotlin.math.abs(it - intensityPercent) }
        ?: com.example.lut.LutConstants.DEFAULT_INTENSITY
    }
    context.softCamDataStore.edit { it[Keys.LUT_INTENSITY] = valid }
  }

  suspend fun updateLutIndex(transform: (LutPersistedIndex) -> LutPersistedIndex) {
    context.softCamDataStore.edit { prefs ->
      val current = prefs[Keys.LUT_INDEX_JSON]?.let {
        runCatching { json.decodeFromString<LutPersistedIndex>(it) }.getOrNull()
      } ?: LutPersistedIndex()
      val updated = transform(current)
      prefs[Keys.LUT_INDEX_JSON] = json.encodeToString(updated)
    }
  }

  suspend fun updateTimerSeconds(seconds: Int) {
    context.softCamDataStore.edit { it[Keys.TIMER_SECONDS] = seconds }
  }

  suspend fun updateUltraWideMode(mode: UltraWideMode) {
    context.softCamDataStore.edit { it[Keys.ULTRA_WIDE_MODE] = mode.name }
  }

  suspend fun updateWatermarkEnabled(enabled: Boolean) {
    context.softCamDataStore.edit { it[Keys.WATERMARK_ENABLED] = enabled }
  }

  suspend fun updateWatermarkStyle(style: WatermarkStyle) {
    context.softCamDataStore.edit { it[Keys.WATERMARK_STYLE] = style.name }
  }

  suspend fun updateWatermarkText(text: String) {
    context.softCamDataStore.edit { it[Keys.WATERMARK_TEXT] = text.take(48) }
  }

  suspend fun updateWatermarkPosition(position: WatermarkPosition) {
    context.softCamDataStore.edit { it[Keys.WATERMARK_POSITION] = position.name }
  }

  suspend fun updateWatermarkShowLensBadge(show: Boolean) {
    context.softCamDataStore.edit { it[Keys.WATERMARK_SHOW_LENS] = show }
  }

  suspend fun updateWatermarkShowTimestamp(show: Boolean) {
    context.softCamDataStore.edit { it[Keys.WATERMARK_SHOW_TIMESTAMP] = show }
  }

  suspend fun updateWatermarkGlassAlpha(alpha: Float) {
    context.softCamDataStore.edit { it[Keys.WATERMARK_GLASS_ALPHA] = alpha.coerceIn(0.2f, 0.85f) }
  }

  suspend fun prependMediaUri(uriString: String) {
    context.softCamDataStore.edit { prefs ->
      val current = prefs[Keys.GALLERY_URIS]?.split("|")?.filter { it.isNotBlank() } ?: emptyList()
      val updated = (listOf(uriString) + current).distinct().take(100)
      prefs[Keys.GALLERY_URIS] = updated.joinToString("|")
    }
  }

  suspend fun removeMediaUri(uriString: String) {
    context.softCamDataStore.edit { prefs ->
      val current = prefs[Keys.GALLERY_URIS]?.split("|")?.filter { it.isNotBlank() } ?: emptyList()
      prefs[Keys.GALLERY_URIS] = current.filterNot { it == uriString }.joinToString("|")
      val favs = prefs[Keys.FAVORITE_MEDIA_URIS]?.split("|")?.filter { it.isNotBlank() } ?: emptyList()
      prefs[Keys.FAVORITE_MEDIA_URIS] = favs.filterNot { it == uriString }.joinToString("|")
    }
  }

  suspend fun setMediaFavoriteFallback(uriString: String, favorite: Boolean) {
    context.softCamDataStore.edit { prefs ->
      val current = prefs[Keys.FAVORITE_MEDIA_URIS]?.split("|")?.filter { it.isNotBlank() }?.toMutableSet()
        ?: mutableSetOf()
      if (favorite) current.add(uriString) else current.remove(uriString)
      prefs[Keys.FAVORITE_MEDIA_URIS] = current.joinToString("|")
    }
  }

  suspend fun updateDefaultLiveEffect(effectName: String) {
    context.softCamDataStore.edit { it[Keys.DEFAULT_LIVE_EFFECT] = effectName }
  }

  suspend fun markLiveHintShown() {
    context.softCamDataStore.edit { it[Keys.HAS_SHOWN_LIVE_HINT] = true }
  }
}
