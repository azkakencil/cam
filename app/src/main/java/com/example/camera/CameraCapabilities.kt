package com.example.camera

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.media.CamcorderProfile
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.hardware.camera2.params.DynamicRangeProfiles
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.CameraInfo
import androidx.camera.core.DynamicRange
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.video.ExperimentalHighSpeedVideo
import androidx.camera.video.Recorder
import com.example.settings.UltraWideMode
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class CameraHardwareCapabilities(
  val hasFrontCamera: Boolean = true,
  val hasBackCamera: Boolean = true,
  val hasUltraWide: Boolean = false,
  val ultraWidePhysicalId: String? = null,
  val ultraWideMinZoom: Float = 1.0f,
  val maxZoomRatio: Float = 8.0f,
  val availableZoomStops: List<Float> = listOf(0.5f, 0.6f, 1.0f, 2.0f),
  val supportsEis: Boolean = false,
  val supportsPreviewStabilization: Boolean = false,
  val supportsVideoStabilizationApi: Boolean = false,
  val supportsOis: Boolean = false,
  val supportsDistortionCorrection: Boolean = false,
  val supports4k30: Boolean = false,
  val supports4k60: Boolean = false,
  val supports1080p60: Boolean = false,
  val supportedHighSpeedFps: List<Int> = emptyList(),
  val supportedAeFpsRanges: List<Range<Int>> = emptyList(),
  val supportsRaw: Boolean = false,
  val supportsZsl: Boolean = false,
  val supportsUltraHdr: Boolean = false,
  val supportsNoiseReductionHq: Boolean = false,
  val supportsEdgeHq: Boolean = false,
  val supportsAberrationHq: Boolean = false,
  val supportsShadingHq: Boolean = false,
  val supportsHotPixelHq: Boolean = false,
  val isoRange: Range<Int> = Range(50, 3200),
  val exposureTimeRangeNs: Range<Long> = Range(100_000L, 250_000_000L),
  val minFocusDistanceDiopters: Float = 0f,
  val exposureCompRange: Range<Int> = Range(-12, 12),
  val exposureStep: Float = 0.33f,
  val supportsBokehExtension: Boolean = false,
  val supportsHdrExtension: Boolean = false,
  val supportsNightExtension: Boolean = false,
  val supportsAutoExtension: Boolean = false,
  val hasCamcorderProfiles: Boolean = true,
  val supportsVideoRecording: Boolean = true,
  val supportsHevcVideo: Boolean = false,
  val supportsHdr10Video: Boolean = false,
  val hasFlashUnit: Boolean = true,
  val opticalZoomThreshold: Float = 2.0f,
)

@Singleton
class CameraCapabilitiesInspector @Inject constructor(
  @ApplicationContext private val context: Context,
) {
  private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

  fun inspectBasicHardware(lensFacing: Int): CameraHardwareCapabilities {
    var hasFront = false
    var hasBack = false
    var ultraWideId: String? = null
    var smallestFocalLength = Float.MAX_VALUE
    var mainFocalLength = 4.5f

    var supportsEis = false
    var supportsPreviewStab = false
    var supportsOis = false
    var supportsDistortion = false
    var supportsRaw = false
    var supportsNrHq = false
    var supportsEdgeHq = false
    var supportsAberrationHq = false
    var supportsShadingHq = false
    var supportsHotPixelHq = false
    var supports10BitSensor = false
    var aeFpsRanges: List<Range<Int>> = emptyList()
    var isoRange = Range(50, 3200)
    var exposureRange = Range(100_000L, 250_000_000L)
    var minFocusDiopters = 10f
    var compRange = Range(-12, 12)
    var compStep = 0.33f

    var hasNativeUltraZoom = false
    var nativeMinZoom = 1.0f

    runCatching {
      for (id in cameraManager.cameraIdList) {
        val chars = cameraManager.getCameraCharacteristics(id)
        val facing = chars.get(CameraCharacteristics.LENS_FACING)
        if (facing == CameraCharacteristics.LENS_FACING_FRONT) hasFront = true
        if (facing == CameraCharacteristics.LENS_FACING_BACK) hasBack = true

        val targetFacing = if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
          CameraCharacteristics.LENS_FACING_FRONT
        } else {
          CameraCharacteristics.LENS_FACING_BACK
        }

        if (facing == targetFacing) {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val zoomRange = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (zoomRange != null && zoomRange.lower <= 0.7f) {
              hasNativeUltraZoom = true
              nativeMinZoom = minOf(nativeMinZoom, zoomRange.lower)
            }
          }

          val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
          val minFocal = focals?.minOrNull() ?: 4.5f
          if (minFocal < smallestFocalLength) {
            smallestFocalLength = minFocal
          }
          if (minFocal >= 3.6f && minFocal <= 7.5f) {
            mainFocalLength = minFocal
          }
          // Primary back camera usually has focal length ~4.0-6.5mm; ultra-wide is noticeably shorter (< 3.2mm)
          val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
          val isLogicalMulti = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)

          if (isLogicalMulti && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            var logicalBestUltraId: String? = null
            var logicalMinFocal = Float.MAX_VALUE
            var logicalMainFocal = 0f
            for (physId in chars.physicalCameraIds) {
              val physChars = runCatching { cameraManager.getCameraCharacteristics(physId) }.getOrNull() ?: continue
              val pFocal = physChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull() ?: continue
              if (pFocal < logicalMinFocal) {
                logicalMinFocal = pFocal
                logicalBestUltraId = physId
              }
              if (pFocal in 3.6f..7.5f && logicalMainFocal == 0f) {
                logicalMainFocal = pFocal
              }
            }
            if (logicalMainFocal > 0f) mainFocalLength = logicalMainFocal
            if (logicalBestUltraId != null && logicalMinFocal < mainFocalLength * 0.78f) {
              ultraWideId = logicalBestUltraId
            }
          } else if (minFocal < mainFocalLength * 0.78f && ultraWideId == null) {
            ultraWideId = id
          }

          val stabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: intArrayOf()
          if (stabModes.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON)) {
            supportsEis = true
          }
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            stabModes.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION)
          ) {
            supportsPreviewStab = true
            supportsEis = true
          }

          val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf()
          if (oisModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
            supportsOis = true
          }

          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val distModes = chars.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES) ?: intArrayOf()
            if (distModes.contains(CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY)) {
              supportsDistortion = true
            }
          }

          val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: intArrayOf()
          if (nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)) {
            supportsNrHq = true
          }

          val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: intArrayOf()
          if (edgeModes.contains(CameraMetadata.EDGE_MODE_HIGH_QUALITY)) {
            supportsEdgeHq = true
          }

          val aberrationModes = chars.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES) ?: intArrayOf()
          if (aberrationModes.contains(CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)) {
            supportsAberrationHq = true
          }

          val shadingModes = chars.get(CameraCharacteristics.SHADING_AVAILABLE_MODES) ?: intArrayOf()
          if (shadingModes.contains(CameraMetadata.SHADING_MODE_HIGH_QUALITY)) {
            supportsShadingHq = true
          }

          val hotPixelModes = chars.get(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES) ?: intArrayOf()
          if (hotPixelModes.contains(CameraMetadata.HOT_PIXEL_MODE_HIGH_QUALITY)) {
            supportsHotPixelHq = true
          }

          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT)) {
              val drProfiles = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
              val supported = drProfiles?.supportedProfiles.orEmpty()
              if (supported.contains(DynamicRangeProfiles.HLG10)) {
                supports10BitSensor = true
              }
            }
          }

          if (aeFpsRanges.isEmpty()) {
            aeFpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList().orEmpty()
          }

          if (caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)) {
            supportsRaw = true
          }

          chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { isoRange = it }
          chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { exposureRange = it }
          chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)?.let {
            if (it > 0f) minFocusDiopters = it
          }
          chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let { compRange = it }
          chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.let {
            compStep = it.toFloat()
          }
        }
      }
    }

    val hasUltraHardware = ultraWideId != null || hasNativeUltraZoom
    return CameraHardwareCapabilities(
      hasFrontCamera = hasFront,
      hasBackCamera = hasBack,
      hasUltraWide = hasUltraHardware,
      ultraWidePhysicalId = ultraWideId,
      ultraWideMinZoom = if (hasUltraHardware) minOf(nativeMinZoom, 0.5f) else 0.5f,
      supportsEis = supportsEis,
      supportsPreviewStabilization = supportsPreviewStab,
      supportsOis = supportsOis,
      supportsDistortionCorrection = supportsDistortion,
      supportsRaw = supportsRaw,
      supportsNoiseReductionHq = supportsNrHq,
      supportsEdgeHq = supportsEdgeHq,
      supportsAberrationHq = supportsAberrationHq,
      supportsShadingHq = supportsShadingHq,
      supportsHotPixelHq = supportsHotPixelHq,
      supportsHdr10Video = supports10BitSensor,
      supportsHevcVideo = hasHevcEncoderSupport(),
      supportedAeFpsRanges = aeFpsRanges,
      isoRange = isoRange,
      exposureTimeRangeNs = exposureRange,
      minFocusDistanceDiopters = minFocusDiopters,
      exposureCompRange = compRange,
      exposureStep = compStep,
    )
  }

  fun hasAnyCamcorderProfile(cameraId: String?): Boolean {
    val standardQualities = intArrayOf(
      CamcorderProfile.QUALITY_2160P,
      CamcorderProfile.QUALITY_1080P,
      CamcorderProfile.QUALITY_720P,
      CamcorderProfile.QUALITY_480P,
    )
    return hasValidProfileInList(cameraId, standardQualities)
  }

  fun hasHighResCamcorderProfile(cameraId: String?): Boolean {
    val highResQualities = intArrayOf(
      CamcorderProfile.QUALITY_1080P,
      CamcorderProfile.QUALITY_2160P,
    )
    return hasValidProfileInList(cameraId, highResQualities)
  }

  fun hasAnyHighSpeedProfile(cameraId: String?, chars: CameraCharacteristics? = null): Boolean {
    val resolvedChars = chars ?: cameraId?.let {
      runCatching { cameraManager.getCameraCharacteristics(it) }.getOrNull()
    }
    val caps = resolvedChars?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
    if (!caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO)) {
      return false
    }
    val hsQualities = intArrayOf(
      CamcorderProfile.QUALITY_HIGH_SPEED_1080P,
      CamcorderProfile.QUALITY_HIGH_SPEED_720P,
      CamcorderProfile.QUALITY_HIGH_SPEED_480P,
      CamcorderProfile.QUALITY_HIGH_SPEED_2160P,
    )
    return hasValidProfileInList(cameraId, hsQualities)
  }

  fun hasVideoCodecSupport(): Boolean {
    return runCatching {
      val codecs = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
      codecs.any { info ->
        info.isEncoder && info.supportedTypes.any { type ->
          type.equals("video/avc", ignoreCase = true) ||
            type.equals("video/hevc", ignoreCase = true)
        }
      }
    }.getOrDefault(false)
  }

  fun hasHevcEncoderSupport(): Boolean {
    return runCatching {
      val codecs = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
      codecs.any { info ->
        info.isEncoder && info.supportedTypes.any { it.equals("video/hevc", ignoreCase = true) }
      }
    }.getOrDefault(false)
  }

  private fun hasValidProfileInList(cameraId: String?, qualities: IntArray): Boolean {
    val camStr = cameraId ?: return false
    val idInt = camStr.toIntOrNull() ?: return false
    return runCatching {
      qualities.any { q ->
        @Suppress("DEPRECATION")
        if (!CamcorderProfile.hasProfile(idInt, q)) {
          false
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
          val all = CamcorderProfile.getAll(camStr, q)
          val profiles = all?.videoProfiles
          !profiles.isNullOrEmpty() && profiles.any {
            it.width >= 640 && it.height >= 480 && it.bitrate > 0 && it.frameRate > 0
          }
        } else {
          true
        }
      }
    }.getOrDefault(false)
  }

  @OptIn(ExperimentalHighSpeedVideo::class)
  fun enrichWithCameraXInfo(
    base: CameraHardwareCapabilities,
    cameraInfo: CameraInfo,
    supportsBokehExt: Boolean,
    supportsHdrExt: Boolean,
    supportsNightExt: Boolean = false,
    supportsAutoExt: Boolean = false,
    ultraWideMode: UltraWideMode = UltraWideMode.BOTH,
  ): CameraHardwareCapabilities {
    val zoomState = cameraInfo.zoomState.value
    val minZoom = zoomState?.minZoomRatio ?: 1.0f
    val maxZoom = (zoomState?.maxZoomRatio ?: 8.0f).coerceAtLeast(2.0f)
    val hasUltra = minZoom <= 0.7f || base.hasUltraWide

    val stops = resolveZoomStops(maxZoom = maxZoom, ultraWideMode = ultraWideMode)
    val effectiveMinZoom = resolveEffectiveMinZoom(hardwareMinZoom = minZoom, stops = stops)

    val cameraId = runCatching { Camera2CameraInfo.from(cameraInfo).cameraId }.getOrNull()
    val chars = cameraId?.let { runCatching { cameraManager.getCameraCharacteristics(it) }.getOrNull() }
    val hasProfiles = hasAnyCamcorderProfile(cameraId)
    val hasHighSpeed = hasAnyHighSpeedProfile(cameraId, chars)

    // Inspect StreamConfigurationMap directly instead of Recorder.getVideoCapabilities()
    // to prevent spurious E/CapabilitiesByQuality: No supported EncoderProfiles logs on devices/emulators.
    val streamMap = chars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    val videoSizes = runCatching {
      streamMap?.getOutputSizes(MediaRecorder::class.java)
        ?: streamMap?.getOutputSizes(SurfaceTexture::class.java)
    }.getOrNull()
    val supportsVideo = !videoSizes.isNullOrEmpty()
    val uhdSupported = videoSizes?.any { it.width >= 3840 && it.height >= 2160 } == true ||
      hasValidProfileInList(cameraId, intArrayOf(CamcorderProfile.QUALITY_2160P))
    val fhdSupported = videoSizes?.any { it.width >= 1920 && it.height >= 1080 } == true ||
      hasValidProfileInList(cameraId, intArrayOf(CamcorderProfile.QUALITY_1080P))

    val highSpeedFps = buildList {
      if (hasHighSpeed) {
        val ranges = runCatching { streamMap?.highSpeedVideoFpsRanges }.getOrNull().orEmpty()
        if (ranges.any { it.upper >= 120 }) add(120)
        if (ranges.any { it.upper >= 240 }) add(240)
      }
    }

    val supportedFps60 = cameraInfo.supportedFrameRateRanges.any { it.upper >= 60 }

    val zslSupported = runCatching { cameraInfo.isZslSupported }.getOrDefault(false)
    val ultraHdrSupported = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      runCatching {
        ImageCapture.getImageCaptureCapabilities(cameraInfo)
          .supportedOutputFormats
          .contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
      }.getOrDefault(false)
    } else {
      false
    }

    val previewCapStab = runCatching {
      Preview.getPreviewCapabilities(cameraInfo).isStabilizationSupported
    }.getOrDefault(false)

    // Derive video stabilization and HLG10 directly from Camera2/CameraInfo without calling
    // Recorder.getVideoCapabilities(cameraInfo), which logs E/CapabilitiesByQuality errors when
    // EncoderProfiles are absent or unsupported on emulators/some devices.
    val videoCapStab = base.supportsEis
    val hlgSupported = base.supportsHdr10Video && runCatching {
      cameraInfo.querySupportedDynamicRanges(setOf(DynamicRange.HLG_10_BIT))
        .contains(DynamicRange.HLG_10_BIT)
    }.getOrDefault(false)

    val aeRanges = chars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
      ?.toList()
      ?: base.supportedAeFpsRanges

    val opticalThreshold = if (maxZoom >= 4.5f) 3.0f else if (maxZoom >= 2.0f) 2.0f else 1.5f

    return base.copy(
      hasUltraWide = hasUltra,
      ultraWideMinZoom = effectiveMinZoom,
      maxZoomRatio = maxZoom,
      availableZoomStops = stops,
      supportsPreviewStabilization = base.supportsPreviewStabilization || previewCapStab,
      supportsVideoStabilizationApi = videoCapStab || base.supportsEis,
      supports4k30 = uhdSupported,
      supports4k60 = uhdSupported && supportedFps60,
      supports1080p60 = fhdSupported && supportedFps60,
      supportedHighSpeedFps = highSpeedFps,
      supportedAeFpsRanges = aeRanges,
      supportsZsl = zslSupported,
      supportsUltraHdr = ultraHdrSupported,
      supportsBokehExtension = supportsBokehExt,
      supportsHdrExtension = supportsHdrExt,
      supportsNightExtension = supportsNightExt,
      supportsAutoExtension = supportsAutoExt,
      hasCamcorderProfiles = hasProfiles,
      supportsVideoRecording = supportsVideo,
      supportsHdr10Video = hlgSupported,
      hasFlashUnit = cameraInfo.hasFlashUnit(),
      opticalZoomThreshold = opticalThreshold,
    )
  }

  companion object {
    internal fun resolveZoomStops(
      maxZoom: Float,
      ultraWideMode: UltraWideMode,
    ): List<Float> = buildList {
      when (ultraWideMode) {
        UltraWideMode.ZOOM_0_5 -> add(0.5f)
        UltraWideMode.ZOOM_0_6 -> add(0.6f)
        UltraWideMode.BOTH -> {
          add(0.5f)
          add(0.6f)
        }
      }
      add(1.0f)
      if (maxZoom >= 2.0f) add(2.0f)
      if (maxZoom >= 5.0f) add(5.0f)
    }

    internal fun resolveEffectiveMinZoom(
      hardwareMinZoom: Float,
      stops: List<Float>,
    ): Float = minOf(hardwareMinZoom, stops.minOrNull() ?: 1.0f)
  }
}
