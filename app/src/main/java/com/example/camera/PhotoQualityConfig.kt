package com.example.camera

import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CameraMetadata
import android.os.Build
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
 * dan pemilihan CameraX Extensions (AUTO / NIGHT / HDR / BOKEH) dengan pengecekan kapabilitas aman.
 */
object PhotoQualityConfig {

  data class ExtensionResolutionDecision(
    val extensionMode: Int,
    val notice: String? = null,
    val badgeLabel: String? = null,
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

  fun applyStillIspOptions(
    builder: ImageCapture.Builder,
    capabilities: CameraHardwareCapabilities,
    mode: CameraMode,
    isUltraWideZoom: Boolean,
  ) {
    val isStillPhotoMode = mode == CameraMode.FOTO || mode == CameraMode.POTRET || mode == CameraMode.PANO
    if (!isStillPhotoMode) return

    val ext = Camera2Interop.Extender(builder)

    if (capabilities.supportsNoiseReductionHq) {
      ext.setCaptureRequestOption(
        CaptureRequest.NOISE_REDUCTION_MODE,
        CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY,
      )
    }
    if (capabilities.supportsEdgeHq) {
      ext.setCaptureRequestOption(
        CaptureRequest.EDGE_MODE,
        CameraMetadata.EDGE_MODE_HIGH_QUALITY,
      )
    }
    if (capabilities.supportsAberrationHq) {
      ext.setCaptureRequestOption(
        CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
        CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY,
      )
    }
    if (capabilities.supportsShadingHq) {
      ext.setCaptureRequestOption(
        CaptureRequest.SHADING_MODE,
        CameraMetadata.SHADING_MODE_HIGH_QUALITY,
      )
    }
    if (capabilities.supportsHotPixelHq) {
      ext.setCaptureRequestOption(
        CaptureRequest.HOT_PIXEL_MODE,
        CameraMetadata.HOT_PIXEL_MODE_HIGH_QUALITY,
      )
    }
    if (capabilities.supportsOis) {
      ext.setCaptureRequestOption(
        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
        CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON,
      )
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && capabilities.supportsDistortionCorrection) {
      ext.setCaptureRequestOption(
        CaptureRequest.DISTORTION_CORRECTION_MODE,
        if (isUltraWideZoom) CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY
        else CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY,
      )
    }
    ext.setCaptureRequestOption(
      CaptureRequest.CONTROL_AF_MODE,
      CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
    )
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
