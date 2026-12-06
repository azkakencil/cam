package com.example

import com.example.camera.CameraCapabilitiesInspector
import com.example.settings.UltraWideMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraZoomStopsTest {

  @Test
  fun resolveZoomStops_includesZeroPointFiveForDefaultAndZeroFiveModes() {
    val bothStops = CameraCapabilitiesInspector.resolveZoomStops(
      maxZoom = 4.0f,
      ultraWideMode = UltraWideMode.BOTH,
    )
    assertEquals(listOf(0.5f, 0.6f, 1.0f, 2.0f), bothStops)

    val halfOnlyStops = CameraCapabilitiesInspector.resolveZoomStops(
      maxZoom = 2.0f,
      ultraWideMode = UltraWideMode.ZOOM_0_5,
    )
    assertEquals(listOf(0.5f, 1.0f, 2.0f), halfOnlyStops)

    val sixOnlyStops = CameraCapabilitiesInspector.resolveZoomStops(
      maxZoom = 8.0f,
      ultraWideMode = UltraWideMode.ZOOM_0_6,
    )
    assertEquals(listOf(0.6f, 1.0f, 2.0f, 5.0f), sixOnlyStops)
  }

  @Test
  fun resolveEffectiveMinZoom_allowsSelectingZeroFiveEvenWhenHardwareMinIsOne() {
    val stops = CameraCapabilitiesInspector.resolveZoomStops(
      maxZoom = 2.0f,
      ultraWideMode = UltraWideMode.BOTH,
    )
    val effectiveMin = CameraCapabilitiesInspector.resolveEffectiveMinZoom(
      hardwareMinZoom = 1.0f,
      stops = stops,
    )
    assertTrue(effectiveMin <= 0.5f)
    assertEquals(0.5f, effectiveMin, 0.0001f)
  }
}
