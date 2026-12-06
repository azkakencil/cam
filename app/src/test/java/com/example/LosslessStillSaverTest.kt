package com.example

import androidx.camera.core.ImageCapture
import androidx.camera.extensions.ExtensionMode
import com.example.camera.PhotoQualityConfig
import com.example.media.LosslessStillSaver
import com.example.settings.AspectRatioOption
import com.example.settings.CameraMode
import com.example.settings.FlashModeOption
import com.example.settings.PhotoFormat
import com.example.settings.PhotoQualityPreset
import com.example.settings.SmoothSettingsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LosslessStillSaverTest {

  @Test
  fun canUseRawJpegPassthrough_trueOnlyWhenNoPixelTransformNeeded() {
    assertTrue(
      LosslessStillSaver.canUseRawJpegPassthrough(
        format = PhotoFormat.JPEG,
        needsCpuLut = false,
        needsWatermark = false,
        needsSoftwareBokeh = false,
        needsAspectCrop1x1 = false,
        mirrorFrontPixels = false,
        needsHalCropRect = false,
      ),
    )
    assertTrue(
      LosslessStillSaver.canUseRawJpegPassthrough(
        format = PhotoFormat.JPEG_ULTRA_HDR,
        needsCpuLut = false,
        needsWatermark = false,
        needsSoftwareBokeh = false,
        needsAspectCrop1x1 = false,
        mirrorFrontPixels = false,
        needsHalCropRect = false,
      ),
    )
    assertFalse(
      LosslessStillSaver.canUseRawJpegPassthrough(
        format = PhotoFormat.HEIF,
        needsCpuLut = false,
        needsWatermark = false,
        needsSoftwareBokeh = false,
        needsAspectCrop1x1 = false,
        mirrorFrontPixels = false,
        needsHalCropRect = false,
      ),
    )
    assertFalse(
      LosslessStillSaver.canUseRawJpegPassthrough(
        format = PhotoFormat.JPEG,
        needsCpuLut = true,
        needsWatermark = false,
        needsSoftwareBokeh = false,
        needsAspectCrop1x1 = false,
        mirrorFrontPixels = false,
        needsHalCropRect = false,
      ),
    )
    assertFalse(
      LosslessStillSaver.canUseRawJpegPassthrough(
        format = PhotoFormat.JPEG,
        needsCpuLut = false,
        needsWatermark = true,
        needsSoftwareBokeh = false,
        needsAspectCrop1x1 = false,
        mirrorFrontPixels = false,
        needsHalCropRect = false,
      ),
    )
  }

  @Test
  fun resolveEffectiveJpegQuality_respectsPresetAndUltraHdr() {
    assertEquals(100, LosslessStillSaver.resolveEffectiveJpegQuality(PhotoQualityPreset.STANDARD, PhotoFormat.JPEG_ULTRA_HDR))
    assertEquals(96, LosslessStillSaver.resolveEffectiveJpegQuality(PhotoQualityPreset.STANDARD, PhotoFormat.JPEG))
    assertEquals(98, LosslessStillSaver.resolveEffectiveJpegQuality(PhotoQualityPreset.HIGH, PhotoFormat.JPEG))
    assertEquals(100, LosslessStillSaver.resolveEffectiveJpegQuality(PhotoQualityPreset.MAXIMUM, PhotoFormat.JPEG))
    assertEquals(95, LosslessStillSaver.resolveEffectiveJpegQuality(PhotoQualityPreset.MAXIMUM, PhotoFormat.HEIF))
  }

  @Test
  fun needsAspectCrop1x1_onlyTriggersForNonSquareIn1x1Mode() {
    assertTrue(LosslessStillSaver.needsAspectCrop1x1(4000, 3000, AspectRatioOption.RATIO_1_1))
    assertFalse(LosslessStillSaver.needsAspectCrop1x1(3000, 3000, AspectRatioOption.RATIO_1_1))
    assertFalse(LosslessStillSaver.needsAspectCrop1x1(4000, 3000, AspectRatioOption.RATIO_4_3))
  }

  @Test
  fun photoQualityConfig_selectsZslForLivePhotoWhenSupportedOtherwiseMaximizeQuality() {
    assertEquals(
      ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG,
      PhotoQualityConfig.resolveCaptureMode(CameraMode.FOTO, livePhotoEnabled = true, supportsZsl = true),
    )
    assertEquals(
      ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY,
      PhotoQualityConfig.resolveCaptureMode(CameraMode.FOTO, livePhotoEnabled = true, supportsZsl = false),
    )
    assertEquals(
      ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY,
      PhotoQualityConfig.resolveCaptureMode(CameraMode.FOTO, livePhotoEnabled = false, supportsZsl = true),
    )
  }

  @Test
  fun photoQualityConfig_resolvesExtensionsForNightPortraitHdrAndPro() {
    val settings = SmoothSettingsState(
      hdrEnabled = true,
      autoNightModeEnabled = true,
    )
    val nightDecision = PhotoQualityConfig.resolveExtensionMode(
      mode = CameraMode.FOTO,
      settings = settings,
      flashMode = FlashModeOption.AUTO,
      proEnabled = false,
      forcePhysicalUltraWide = false,
      isLowLight = true,
      isHighContrastHdr = false,
      supportsBokeh = true,
      supportsNight = true,
      supportsHdr = true,
      supportsAuto = true,
    )
    assertEquals(ExtensionMode.NIGHT, nightDecision.extensionMode)
    assertEquals("Malam", nightDecision.badgeLabel)

    val proDecision = PhotoQualityConfig.resolveExtensionMode(
      mode = CameraMode.FOTO,
      settings = settings,
      flashMode = FlashModeOption.AUTO,
      proEnabled = true,
      forcePhysicalUltraWide = false,
      isLowLight = true,
      isHighContrastHdr = true,
      supportsBokeh = true,
      supportsNight = true,
      supportsHdr = true,
      supportsAuto = true,
    )
    assertEquals(ExtensionMode.NONE, proDecision.extensionMode)

    val portraitDecision = PhotoQualityConfig.resolveExtensionMode(
      mode = CameraMode.POTRET,
      settings = settings,
      flashMode = FlashModeOption.OFF,
      proEnabled = false,
      forcePhysicalUltraWide = false,
      isLowLight = false,
      isHighContrastHdr = false,
      supportsBokeh = true,
      supportsNight = true,
      supportsHdr = true,
      supportsAuto = true,
    )
    assertEquals(ExtensionMode.BOKEH, portraitDecision.extensionMode)
  }
}
