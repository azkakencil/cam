package com.example

import com.example.lut.BuiltInLuts
import com.example.lut.CubeParseException
import com.example.lut.CubeParser
import com.example.lut.LutConstants
import com.example.lut.LutData
import com.example.lut.LutMigration
import com.example.lut.LutProcessor
import com.example.lut.PngLutParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale

class LutPipelineTest {

  @Test
  fun parseCube3D_validWithTitleCommentsAndDomain_normalizesToUnitCube() {
    val cube = buildString {
      appendLine("# Header comment")
      appendLine("TITLE \"Teal Warm\"")
      appendLine("DOMAIN_MIN 0.1 0.1 0.1")
      appendLine("DOMAIN_MAX 0.9 0.9 0.9")
      appendLine("LUT_3D_SIZE 2")
      // Order: R varies fastest, then G, then B
      val vals = listOf(0.0f, 1.0f)
      for (b in vals) {
        for (g in vals) {
          for (r in vals) {
            appendLine(String.format(Locale.US, "%.2f %.2f %.2f # inline", r, g, b))
          }
        }
      }
    }

    val result = CubeParser.parse(ByteArrayInputStream(cube.toByteArray()), lutId = "test_3d")
    assertEquals("Teal Warm", result.title)
    assertEquals(2, result.lutData.gridSize)
    assertEquals(64, result.contentHash.length)

    // With DOMAIN [0.1..0.9], sampling at x=0.5 normalizes to 0.5 -> output remains ~0.5
    val mid = LutProcessor.sampleTrilinear(result.lutData, 0.5f, 0.5f, 0.5f)
    assertEquals(0.5f, mid[0], 0.01f)
    assertEquals(0.5f, mid[1], 0.01f)
    assertEquals(0.5f, mid[2], 0.01f)
  }

  @Test
  fun parseCube1D_convertsCleanlyTo3DGrid() {
    val cube1d = """
      TITLE "Simple Invert 1D"
      LUT_1D_SIZE 3
      1.0 1.0 1.0
      0.5 0.5 0.5
      0.0 0.0 0.0
    """.trimIndent()

    val res = CubeParser.parse(ByteArrayInputStream(cube1d.toByteArray()), lutId = "test_1d")
    assertEquals(LutConstants.DEFAULT_BUILTIN_GRID_SIZE, res.lutData.gridSize)

    val cornerDark = LutProcessor.sampleTrilinear(res.lutData, 0f, 0f, 0f)
    assertEquals(1f, cornerDark[0], 0.01f)
    val cornerBright = LutProcessor.sampleTrilinear(res.lutData, 1f, 1f, 1f)
    assertEquals(0f, cornerBright[0], 0.01f)
  }

  @Test
  fun parseCube_malformedOrWrongRowCount_throwsCubeParseException() {
    val wrongCount = """
      LUT_3D_SIZE 2
      0.0 0.0 0.0
      1.0 1.0 1.0
    """.trimIndent()
    assertThrows(CubeParseException::class.java) {
      CubeParser.parse(ByteArrayInputStream(wrongCount.toByteArray()), lutId = "bad_count")
    }

    val badGridSize = """
      LUT_3D_SIZE 99
      0.0 0.0 0.0
    """.trimIndent()
    assertThrows(CubeParseException::class.java) {
      CubeParser.parse(ByteArrayInputStream(badGridSize.toByteArray()), lutId = "bad_grid")
    }

    val badToken = """
      LUT_3D_SIZE 2
      0.0 NaN 0.0
      0.0 0.0 0.0
      0.0 0.0 0.0
      0.0 0.0 0.0
      0.0 0.0 0.0
      0.0 0.0 0.0
      0.0 0.0 0.0
      0.0 0.0 0.0
    """.trimIndent()
    assertThrows(CubeParseException::class.java) {
      CubeParser.parse(ByteArrayInputStream(badToken.toByteArray()), lutId = "bad_nan")
    }
  }

  @Test
  fun parseCube65_downsamplesTo64Safely() {
    val n = 65
    val sb = StringBuilder("LUT_3D_SIZE 65\n")
    for (b in 0 until n) {
      for (g in 0 until n) {
        for (r in 0 until n) {
          sb.append(r / 64f).append(' ').append(g / 64f).append(' ').append(b / 64f).append('\n')
        }
      }
    }
    val res = CubeParser.parse(ByteArrayInputStream(sb.toString().toByteArray()), lutId = "test_65")
    assertEquals(65, res.originalGridSize)
    assertEquals(64, res.lutData.gridSize)
    val mid = LutProcessor.sampleTrilinear(res.lutData, 0.5f, 0.25f, 0.75f)
    assertEquals(0.5f, mid[0], 0.02f)
    assertEquals(0.25f, mid[1], 0.02f)
    assertEquals(0.75f, mid[2], 0.02f)
  }

  @Test
  fun trilinearInterpolation_cornersAndMidpointAreAccurate() {
    // 2x2x2 cube mapping corners non-uniformly
    // Order: (0,0,0), (1,0,0), (0,1,0), (1,1,0), (0,0,1), (1,0,1), (0,1,1), (1,1,1)
    val rgb = floatArrayOf(
      0.0f, 0.0f, 0.0f, // 000
      0.8f, 0.0f, 0.0f, // 100
      0.0f, 0.6f, 0.0f, // 010
      0.8f, 0.6f, 0.0f, // 110
      0.0f, 0.0f, 0.4f, // 001
      0.8f, 0.0f, 0.4f, // 101
      0.0f, 0.6f, 0.4f, // 011
      0.8f, 0.6f, 0.4f, // 111
    )
    val lut = LutData(id = "tri", gridSize = 2, rgbData = rgb)

    val corner = LutProcessor.sampleTrilinear(lut, 1f, 0f, 1f)
    assertEquals(0.8f, corner[0], 0.0001f)
    assertEquals(0.0f, corner[1], 0.0001f)
    assertEquals(0.4f, corner[2], 0.0001f)

    val center = LutProcessor.sampleTrilinear(lut, 0.5f, 0.5f, 0.5f)
    assertEquals(0.4f, center[0], 0.0001f)
    assertEquals(0.3f, center[1], 0.0001f)
    assertEquals(0.2f, center[2], 0.0001f)
  }

  @Test
  fun intensityMixing_25_50_75_100_producesLinearBlend() {
    // Constant output LUT -> (1.0, 0.0, 0.0) everywhere
    val rgb = FloatArray(8 * 3)
    for (i in 0 until 8) {
      rgb[i * 3] = 1f
      rgb[i * 3 + 1] = 0f
      rgb[i * 3 + 2] = 0f
    }
    val lut = LutData(id = "red_const", gridSize = 2, rgbData = rgb)

    // Input (0.0, 1.0, 0.0) blended with (1.0, 0.0, 0.0)
    val p25 = LutProcessor.sampleWithIntensity(lut, 0f, 1f, 0f, 0.25f)
    assertEquals(0.25f, p25[0], 0.0001f)
    assertEquals(0.75f, p25[1], 0.0001f)

    val p50 = LutProcessor.sampleWithIntensity(lut, 0f, 1f, 0f, 0.50f)
    assertEquals(0.50f, p50[0], 0.0001f)
    assertEquals(0.50f, p50[1], 0.0001f)

    val p75 = LutProcessor.sampleWithIntensity(lut, 0f, 1f, 0f, 0.75f)
    assertEquals(0.75f, p75[0], 0.0001f)
    assertEquals(0.25f, p75[1], 0.0001f)

    val p100 = LutProcessor.sampleWithIntensity(lut, 0f, 1f, 0f, 1.00f)
    assertEquals(1.00f, p100[0], 0.0001f)
    assertEquals(0.00f, p100[1], 0.0001f)
  }

  @Test
  fun builtInCatalog_andLegacyFilterPresetMigration_areValidAndComplete() {
    assertTrue(BuiltInLuts.catalog.size >= 12)
    assertEquals(LutConstants.IDENTITY_LUT_ID, BuiltInLuts.catalog.first().id)

    assertEquals("none", LutMigration.migrateFilterPresetName(null))
    assertEquals("none", LutMigration.migrateFilterPresetName("ORIGINAL"))
    assertEquals("builtin_cerah", LutMigration.migrateFilterPresetName("VIVID"))
    assertEquals("builtin_hangat", LutMigration.migrateFilterPresetName("WARM_GLASS"))
    assertEquals("builtin_mono", LutMigration.migrateFilterPresetName("MONO"))
    assertEquals("builtin_noir", LutMigration.migrateFilterPresetName("NOIR"))

    for (item in BuiltInLuts.catalog.drop(1)) {
      val data = BuiltInLuts.buildLutData(item.id)
      assertNotNull("Expected LUT data for ${item.id}", data)
      assertEquals(33, data!!.gridSize)
      for (v in data.rgbData) {
        assertTrue("LUT value out of range in ${item.id}: $v", v in 0f..1f)
      }
    }

    // Roundtrip writeCanonicalCube -> CubeParser.parse
    val cerah = BuiltInLuts.buildLutData("builtin_cerah")!!
    val out = ByteArrayOutputStream()
    CubeParser.writeCanonicalCube(cerah, "Cerah Test", out)
    val reparsed = CubeParser.parse(ByteArrayInputStream(out.toByteArray()), lutId = "reparse")
    assertEquals(33, reparsed.lutData.gridSize)
    assertEquals(cerah.rgbData[500], reparsed.lutData.rgbData[500], 0.001f)
  }

  @Test
  fun pngStripAndHald_parseArgbPixels_andValidateDimensions() {
    assertEquals(64, PngLutParser.validateDimensions(512, 512))
    assertEquals(32, PngLutParser.validateDimensions(1024, 32))
    assertEquals(64, PngLutParser.validateDimensions(4096, 64))
    assertThrows(CubeParseException::class.java) {
      PngLutParser.validateDimensions(100, 37)
    }

    // 2D Strip 16x4 -> grid 4^3 where red channel is inverted
    val n = 4
    val stripW = n * n
    val stripPixels = IntArray(stripW * n)
    for (b in 0 until n) {
      for (g in 0 until n) {
        for (r in 0 until n) {
          val cr = ((r / (n - 1f)) * 255f).toInt().coerceIn(0, 255)
          val cg = ((g / (n - 1f)) * 255f).toInt().coerceIn(0, 255)
          val cb = ((b / (n - 1f)) * 255f).toInt().coerceIn(0, 255)
          val argb = (0xFF shl 24) or ((255 - cr) shl 16) or (cg shl 8) or cb
          stripPixels[g * stripW + (b * n + r)] = argb
        }
      }
    }
    val stripLut = PngLutParser.parseArgbPixels(stripPixels, stripW, n, lutId = "strip_test")
    assertEquals(n, stripLut.gridSize)
    val sampledStrip = LutProcessor.sampleTrilinear(stripLut, 0f, 1f, 0f)
    assertEquals(1f, sampledStrip[0], 0.01f)
    assertEquals(1f, sampledStrip[1], 0.01f)
    assertEquals(0f, sampledStrip[2], 0.01f)

    // HALD 8x8 -> 64 pixels -> grid 4^3 identity
    val haldPixels = IntArray(64)
    for (idx in 0 until 64) {
      val r = idx % n
      val g = (idx / n) % n
      val b = idx / (n * n)
      val cr = ((r / (n - 1f)) * 255f).toInt().coerceIn(0, 255)
      val cg = ((g / (n - 1f)) * 255f).toInt().coerceIn(0, 255)
      val cb = ((b / (n - 1f)) * 255f).toInt().coerceIn(0, 255)
      haldPixels[idx] = (0xFF shl 24) or (cr shl 16) or (cg shl 8) or cb
    }
    val haldLut = PngLutParser.parseArgbPixels(haldPixels, 8, 8, lutId = "hald_test")
    assertEquals(4, haldLut.gridSize)
    val sampledHald = LutProcessor.sampleTrilinear(haldLut, 0.5f, 0.5f, 0.5f)
    assertEquals(0.5f, sampledHald[0], 0.02f)
    assertEquals(0.5f, sampledHald[1], 0.02f)
    assertEquals(0.5f, sampledHald[2], 0.02f)
  }

  @Test
  fun photoQualityConfig_adaptiveIspSpec_andVerificationMatchHalModes() {
    val caps = com.example.camera.CameraHardwareCapabilities(
      supportsOis = true,
      supportsNoiseReductionHq = true,
      supportsEdgeHq = true,
      supportsAberrationHq = true,
      supportsShadingHq = true,
      supportsHotPixelHq = true,
      supportsDistortionCorrection = true,
    )
    // Bright daylight ISO 100 -> FAST NR to preserve fine micro-texture + HQ edge sharpening
    val brightSpec = com.example.camera.PhotoQualityConfig.resolveAdaptiveIspSpec(
      capabilities = caps,
      isUltraWideZoom = false,
      isoHint = 100,
      isLowLight = false,
    )
    assertEquals(android.hardware.camera2.CameraMetadata.NOISE_REDUCTION_MODE_FAST, brightSpec.noiseReductionMode)
    assertEquals(android.hardware.camera2.CameraMetadata.EDGE_MODE_HIGH_QUALITY, brightSpec.edgeMode)

    // Low-light / high ISO 1200 -> HIGH_QUALITY NR
    val darkSpec = com.example.camera.PhotoQualityConfig.resolveAdaptiveIspSpec(
      capabilities = caps,
      isUltraWideZoom = false,
      isoHint = 1200,
      isLowLight = true,
    )
    assertEquals(android.hardware.camera2.CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY, darkSpec.noiseReductionMode)

    val matched = com.example.camera.PhotoQualityConfig.verifyIspModes(
      requested = brightSpec,
      observedEdge = android.hardware.camera2.CameraMetadata.EDGE_MODE_HIGH_QUALITY,
      observedNr = android.hardware.camera2.CameraMetadata.NOISE_REDUCTION_MODE_FAST,
      observedOis = android.hardware.camera2.CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON,
      activeIso = 100,
      activeExposureNs = 4_000_000L,
    )
    assertTrue(matched.allMatched)
    assertTrue(matched.summaryText.contains("ISO 100"))
    assertTrue(matched.summaryText.contains("[OK]"))

    val overridden = com.example.camera.PhotoQualityConfig.verifyIspModes(
      requested = brightSpec,
      observedEdge = android.hardware.camera2.CameraMetadata.EDGE_MODE_OFF,
      observedNr = android.hardware.camera2.CameraMetadata.NOISE_REDUCTION_MODE_FAST,
      observedOis = android.hardware.camera2.CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON,
      activeIso = 100,
      activeExposureNs = 4_000_000L,
    )
    assertTrue(!overridden.allMatched)
    assertTrue(overridden.summaryText.contains("[OVR]"))
  }
}
