package com.example.camera

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.util.Log
import android.util.Range
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.ImageCapture
import androidx.camera.extensions.ExtensionMode
import com.example.settings.CameraMode
import com.example.settings.FlashModeOption
import com.example.settings.PhotoFormat
import com.example.settings.SmoothSettingsState

/**
 * Mengonfigurasi parameter Camera2 ISP, capture mode (ZSL / Maximize Quality), format Ultra HDR,
 * verifikasi TotalCaptureResult ISP, dan pemilihan CameraX Extensions dengan aman.
 */
object PhotoQualityConfig {
  private const val ISP_TAG = "SoftCamIspVerify"

  data class ExtensionResolutionDecision(
    val extensionMode: Int,
    val notice: String? = null,
    val badgeLabel: String? = null,
  )

  data class IspRequestSpec(
    val noiseReductionMode: Int,
    val edgeMode: Int,
    val aberrationMode: Int,
    val shadingMode: Int,
    val hotPixelMode: Int,
    val oisMode: Int,
    val distortionMode: Int,
  )

  data class IspVerificationResult(
    val allMatched: Boolean,
    val activeIso: Int? = null,
    val activeExposureNs: Long? = null,
    val edgeMatched: Boolean = true,
    val noiseReductionMatched: Boolean = true,
    val oisMatched: Boolean = true,
    val summaryText: String = "",
  )

  fun resolveCaptureMode(
    mode: CameraMode,
    livePhotoEnabled: Boolean,
    capabilities: CameraHardwareCapabilities,
  ): Int = resolveCaptureMode(
    mode = mode,
    livePhotoEnabled = livePhotoEnabled,
    supportsZsl = capabilities.supportsZsl,
  )

  fun resolveCaptureMode(
    mode: CameraMode,
    livePhotoEnabled: Boolean,
    supportsZsl: Boolean,
  ): Int {
    if (mode == CameraMode.FOTO && livePhotoEnabled) {
      if (supportsZsl) {
        return ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG
      }
      return ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
    }
    return ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
  }

  fun resolveOutputFormat(
    format: PhotoFormat,
    capabilities: CameraHardwareCapabilities,
    usingCameraEffect: Boolean,
  ): Int {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
      format == PhotoFormat.JPEG_ULTRA_HDR &&
      capabilities.supportsUltraHdr &&
      !usingCameraEffect
    ) {
      return ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR
    }
    return ImageCapture.OUTPUT_FORMAT_JPEG
  }

  /**
   * Resolves scene-adaptive Camera2 ISP options:
   * - Bright scenes (ISO <= 250, non-low-light) prefer NOISE_REDUCTION_MODE_FAST to avoid smudging
   *   fine micro-textures, while keeping EDGE_MODE_HIGH_QUALITY & optical/aberration corrections active.
   * - Dim scenes retain NOISE_REDUCTION_MODE_HIGH_QUALITY for cleaner shadows.
   */
  fun resolveAdaptiveIspSpec(
    capabilities: CameraHardwareCapabilities,
    isUltraWideZoom: Boolean,
    isoHint: Int? = null,
    isLowLight: Boolean = false,
  ): IspRequestSpec {
    val brightScene = !isLowLight && isoHint != null && isoHint <= 250
    val nrMode = when {
      brightScene -> CameraMetadata.NOISE_REDUCTION_MODE_FAST
      capabilities.supportsNoiseReductionHq -> CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY
      else -> CameraMetadata.NOISE_REDUCTION_MODE_FAST
    }
    val edgeMode = if (capabilities.supportsEdgeHq) {
      CameraMetadata.EDGE_MODE_HIGH_QUALITY
    } else {
      CameraMetadata.EDGE_MODE_FAST
    }
    val aberrationMode = if (capabilities.supportsAberrationHq) {
      CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY
    } else {
      CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_FAST
    }
    val shadingMode = if (capabilities.supportsShadingHq) {
      CameraMetadata.SHADING_MODE_HIGH_QUALITY
    } else {
      CameraMetadata.SHADING_MODE_FAST
    }
    val hotPixelMode = if (capabilities.supportsHotPixelHq) {
      CameraMetadata.HOT_PIXEL_MODE_HIGH_QUALITY
    } else {
      CameraMetadata.HOT_PIXEL_MODE_FAST
    }
    val oisMode = if (capabilities.supportsOis) {
      CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
    } else {
      CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
    }
    val distortionMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && capabilities.supportsDistortionCorrection) {
      if (isUltraWideZoom) CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY
      else CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY
    } else {
      CameraMetadata.DISTORTION_CORRECTION_MODE_OFF
    }
    return IspRequestSpec(
      noiseReductionMode = nrMode,
      edgeMode = edgeMode,
      aberrationMode = aberrationMode,
      shadingMode = shadingMode,
      hotPixelMode = hotPixelMode,
      oisMode = oisMode,
      distortionMode = distortionMode,
    )
  }

  fun applyStillIspOptions(
    builder: ImageCapture.Builder,
    capabilities: CameraHardwareCapabilities,
    mode: CameraMode,
    isUltraWideZoom: Boolean,
    isoHint: Int? = null,
    isLowLight: Boolean = false,
  ): IspRequestSpec? {
    val isStillPhotoMode = mode == CameraMode.FOTO || mode == CameraMode.POTRET || mode == CameraMode.PANO
    if (!isStillPhotoMode) return null

    val spec = resolveAdaptiveIspSpec(
      capabilities = capabilities,
      isUltraWideZoom = isUltraWideZoom,
      isoHint = isoHint,
      isLowLight = isLowLight,
    )
    val ext = Camera2Interop.Extender(builder)

    ext.setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, spec.noiseReductionMode)
    ext.setCaptureRequestOption(CaptureRequest.EDGE_MODE, spec.edgeMode)
    if (capabilities.supportsAberrationHq) {
      ext.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, spec.aberrationMode)
    }
    if (capabilities.supportsShadingHq) {
      ext.setCaptureRequestOption(CaptureRequest.SHADING_MODE, spec.shadingMode)
    }
    if (capabilities.supportsHotPixelHq) {
      ext.setCaptureRequestOption(CaptureRequest.HOT_PIXEL_MODE, spec.hotPixelMode)
    }
    if (capabilities.supportsOis) {
      ext.setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, spec.oisMode)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && capabilities.supportsDistortionCorrection) {
      ext.setCaptureRequestOption(CaptureRequest.DISTORTION_CORRECTION_MODE, spec.distortionMode)
    }
    ext.setCaptureRequestOption(
      CaptureRequest.CONTROL_AF_MODE,
      CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
    )
    return spec
  }

  /**
   * Pure verification logic comparing requested ISP modes against HAL TotalCaptureResult modes.
   */
  fun verifyIspModes(
    requested: IspRequestSpec,
    observedEdge: Int?,
    observedNr: Int?,
    observedOis: Int?,
    activeIso: Int?,
    activeExposureNs: Long?,
  ): IspVerificationResult {
    val edgeOk = observedEdge == null || observedEdge == requested.edgeMode
    val nrOk = observedNr == null || observedNr == requested.noiseReductionMode
    val oisOk = observedOis == null || observedOis == requested.oisMode
    val allOk = edgeOk && nrOk && oisOk

    val isoLabel = activeIso?.let { "ISO $it" } ?: "ISO -"
    val shutterLabel = activeExposureNs?.takeIf { it > 0L }?.let { ns ->
      val denom = (1_000_000_000.0 / ns).toInt()
      if (denom >= 2) "1/${denom}s" else "${"%.1f".format(ns / 1_000_000_000.0)}s"
    } ?: "-"
    val edgeLabel = when (observedEdge) {
      CameraMetadata.EDGE_MODE_HIGH_QUALITY -> "Edge:HQ"
      CameraMetadata.EDGE_MODE_FAST -> "Edge:Fast"
      CameraMetadata.EDGE_MODE_OFF -> "Edge:Off"
      else -> "Edge:-"
    }
    val nrLabel = when (observedNr) {
      CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY -> "NR:HQ"
      CameraMetadata.NOISE_REDUCTION_MODE_FAST -> "NR:Fast"
      CameraMetadata.NOISE_REDUCTION_MODE_OFF -> "NR:Off"
      else -> "NR:-"
    }
    val status = if (allOk) "OK" else "OVR"
    return IspVerificationResult(
      allMatched = allOk,
      activeIso = activeIso,
      activeExposureNs = activeExposureNs,
      edgeMatched = edgeOk,
      noiseReductionMatched = nrOk,
      oisMatched = oisOk,
      summaryText = "$isoLabel • $shutterLabel • $edgeLabel $nrLabel [$status]",
    )
  }

  fun verifyIspCaptureResult(
    requested: IspRequestSpec,
    result: TotalCaptureResult,
    logMismatch: Boolean = false,
  ): IspVerificationResult {
    val obsEdge = result.get(CaptureResult.EDGE_MODE)
    val obsNr = result.get(CaptureResult.NOISE_REDUCTION_MODE)
    val obsOis = result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)
    val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
    val expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
    val verification = verifyIspModes(
      requested = requested,
      observedEdge = obsEdge,
      observedNr = obsNr,
      observedOis = obsOis,
      activeIso = iso,
      activeExposureNs = expNs,
    )
    if (logMismatch && !verification.allMatched) {
      Log.w(
        ISP_TAG,
        "HAL overrode requested ISP modes: req(edge=${requested.edgeMode}, nr=${requested.noiseReductionMode}, ois=${requested.oisMode}) " +
          "obs(edge=$obsEdge, nr=$obsNr, ois=$obsOis)",
      )
    }
    return verification
  }

  /**
   * Prevents slow handheld shutter blur (< 1/15s) in non-Night FOTO auto mode when supported.
   */
  fun selectNonNightFotoAeFpsRange(
    isLowLight: Boolean,
    autoNightEnabled: Boolean,
    availableRanges: List<Range<Int>>,
  ): Range<Int>? {
    if (availableRanges.isEmpty()) return null
    if (isLowLight && autoNightEnabled) return null
    // Prefer lower >= 15 and upper == 30 so AE caps exposure at ~1/15s instead of drifting slower
    return availableRanges
      .filter { it.lower in 15..30 && it.upper in 30..60 }
      .maxWithOrNull(compareBy<Range<Int>> { it.lower }.thenBy { -it.upper })
  }

  fun resolveExtensionMode(
    mode: CameraMode,
    settings: SmoothSettingsState,
    flashMode: FlashModeOption,
    proEnabled: Boolean,
    forcePhysicalUltraWide: Boolean,
    isLowLight: Boolean,
    isHighContrastHdr: Boolean,
    supportsBokeh: Boolean,
    supportsNight: Boolean,
    supportsHdr: Boolean,
    supportsAuto: Boolean,
  ): ExtensionResolutionDecision {
    if (proEnabled || forcePhysicalUltraWide) {
      return ExtensionResolutionDecision(ExtensionMode.NONE)
    }

    if (mode == CameraMode.POTRET && supportsBokeh) {
      return ExtensionResolutionDecision(
        extensionMode = ExtensionMode.BOKEH,
        badgeLabel = "Potret",
      )
    }

    if (mode != CameraMode.FOTO) {
      return ExtensionResolutionDecision(ExtensionMode.NONE)
    }

    if (flashMode == FlashModeOption.ON) {
      return ExtensionResolutionDecision(ExtensionMode.NONE)
    }

    if (isLowLight && settings.autoNightModeEnabled) {
      if (supportsNight) {
        return ExtensionResolutionDecision(
          extensionMode = ExtensionMode.NIGHT,
          badgeLabel = "Malam",
        )
      }
      if (supportsAuto) {
        return ExtensionResolutionDecision(
          extensionMode = ExtensionMode.AUTO,
          badgeLabel = "Malam",
        )
      }
    }

    if (settings.hdrEnabled && isHighContrastHdr && supportsHdr && flashMode == FlashModeOption.OFF) {
      return ExtensionResolutionDecision(
        extensionMode = ExtensionMode.HDR,
        badgeLabel = "HDR",
      )
    }

    if (settings.hdrEnabled && supportsAuto && flashMode != FlashModeOption.ON && !isLowLight) {
      return ExtensionResolutionDecision(ExtensionMode.AUTO)
    }

    return ExtensionResolutionDecision(ExtensionMode.NONE)
  }

  /**
   * Memilih rentang AE FPS adaptif untuk video agar adegan redup tetap terang dan minim noise
   * pada 24/30 fps, serta mempertahankan 60 fps terkunci saat pengguna meminta 60 fps.
   */
  fun selectAdaptiveVideoAeFpsRange(
    targetFps: Int,
    isLowLight: Boolean,
    availableRanges: List<Range<Int>>,
  ): Pair<Range<Int>?, Boolean> {
    if (availableRanges.isEmpty()) return null to false
    if (targetFps >= 60) {
      val exact60 = availableRanges.firstOrNull { it.lower >= 58 && it.upper >= 60 }
        ?: availableRanges.firstOrNull { it.upper >= 60 }
      return exact60 to isLowLight
    }
    if (isLowLight) {
      val preferredFloor = if (targetFps <= 24) 12 else 15
      val adaptive = availableRanges
        .filter { it.upper == targetFps && it.lower in preferredFloor until targetFps }
        .maxByOrNull { it.lower }
        ?: availableRanges
          .filter { it.upper in targetFps..30 && it.lower in 12..24 }
          .minByOrNull { it.upper }
      if (adaptive != null) return adaptive to false
    }
    val fixed = availableRanges.firstOrNull { it.lower == targetFps && it.upper == targetFps }
      ?: availableRanges.filter { it.upper == targetFps }.maxByOrNull { it.lower }
    return fixed to false
  }
}
