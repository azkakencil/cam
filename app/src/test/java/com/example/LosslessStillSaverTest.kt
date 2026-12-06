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

  @Test
  fun sharpnessBenchmark_laplacianAndSlantedEdgeMtf50_distinguishSharpFromBlurred() {
    val w = 48
    val h = 48
    val sharp = DoubleArray(w * h)
    val blurred = DoubleArray(w * h)
    // Sharp slanted edge (slope ~1/6 px/row)
    for (y in 0 until h) {
      val edgeX = w / 2.0 + (y - h / 2.0) / 6.0
      for (x in 0 until w) {
        sharp[y * w + x] = if (x >= edgeX) 220.0 else 30.0
      }
    }
    // 3-pass box blur to simulate optical/resampling softness
    var prev = sharp.copyOf()
    repeat(3) {
      val next = DoubleArray(w * h)
      for (y in 0 until h) {
        for (x in 0 until w) {
          var acc = 0.0
          var cnt = 0
          for (dy in -1..1) {
            for (dx in -1..1) {
              val ny = (y + dy).coerceIn(0, h - 1)
              val nx = (x + dx).coerceIn(0, w - 1)
              acc += prev[ny * w + nx]
              cnt++
            }
          }
          next[y * w + x] = acc / cnt
        }
      }
      prev = next
    }
    System.arraycopy(prev, 0, blurred, 0, w * h)

    val lapSharp = com.example.util.SharpnessBenchmark.computeLaplacianVariance(sharp, w, h)
    val lapBlur = com.example.util.SharpnessBenchmark.computeLaplacianVariance(blurred, w, h)
    assertTrue("Expected sharp Laplacian ($lapSharp) > blurred ($lapBlur)", lapSharp > lapBlur * 3.0)

    val mtfSharp = com.example.util.SharpnessBenchmark.computeSlantedEdgeMtf50(sharp, w, h)
    val mtfBlur = com.example.util.SharpnessBenchmark.computeSlantedEdgeMtf50(blurred, w, h)
    assertTrue("Expected sharp MTF50 ($mtfSharp) > blurred ($mtfBlur)", mtfSharp > mtfBlur)

    val (psnrSame, ssimSame) = com.example.util.SharpnessBenchmark.computePsnrAndSsim(sharp, sharp, w, h)
    assertEquals(99.0, psnrSame, 0.01)
    assertEquals(1.0, ssimSame, 0.001)

    val (psnrBlur, ssimBlur) = com.example.util.SharpnessBenchmark.computePsnrAndSsim(sharp, blurred, w, h)
    assertTrue("Expected lower PSNR on blurred ($psnrBlur)", psnrBlur in 10.0..40.0)
    assertTrue("Expected lower SSIM on blurred ($ssimBlur vs $ssimSame)", ssimBlur < ssimSame)
  }

  @Test
  fun stillImageProcessor_computeStepwiseHalvingCount_scalesGradually() {
    assertEquals(0, com.example.media.StillImageProcessor.computeStepwiseHalvingCount(1000, 1000))
    assertEquals(0, com.example.media.StillImageProcessor.computeStepwiseHalvingCount(1600, 1000))
    assertEquals(1, com.example.media.StillImageProcessor.computeStepwiseHalvingCount(4000, 1000)) // 4000 -> 2000 (>1000) -> draw 1000
    assertEquals(3, com.example.media.StillImageProcessor.computeStepwiseHalvingCount(4000, 420))  // 4000 -> 2000 -> 1000 -> 500 -> 420
  }
}
