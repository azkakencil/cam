package com.example

import com.example.camera.CameraCapabilitiesInspector
import com.example.camera.ZoomController
import com.example.camera.ZoomSpringMath
import com.example.settings.SmoothZoomSpeed
import com.example.settings.UltraWideMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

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

  @Test
  fun zoomSpringMath_criticallyDampedSpringConvergesWithoutOvershootForAllSpeeds() {
    for (speed in SmoothZoomSpeed.entries) {
      var pos = ln(1.0f)
      var vel = 0f
      val target = ln(5.0f)
      var settled = false
      for (frame in 1..120) {
        val step = ZoomSpringMath.stepCriticallyDampedSpring(
          logPos = pos,
          logVel = vel,
          logTarget = target,
          dtSec = 1f / 60f,
          speed = speed,
        )
        assertTrue("Spring overshot target for $speed: ${exp(step.logPos)}", step.logPos <= target + 0.0001f)
        assertTrue("Spring regressed below start for $speed", step.logPos >= pos - 0.0001f)
        pos = step.logPos
        vel = step.logVel
        if (step.settled) {
          settled = true
          break
        }
      }
      assertTrue("Spring failed to settle within 2s for $speed", settled)
      assertEquals(5.0f, exp(pos), 0.01f)
    }
  }

  @Test
  fun zoomSpringMath_computePinchZoomScalesCumulativelyAndClampsBounds() {
    // Cumulative 2.0x pinch starting from 1.0x yields 2.0x without exponential compounding bug
    val z2 = ZoomSpringMath.computePinchZoom(startZoom = 1.0f, cumulativeScale = 2.0f, minZoom = 0.5f, maxZoom = 8.0f)
    assertEquals(2.0f, z2, 0.001f)

    // Clamps cleanly at min and max bounds
    val clampedMin = ZoomSpringMath.computePinchZoom(startZoom = 0.6f, cumulativeScale = 0.25f, minZoom = 0.5f, maxZoom = 8.0f)
    assertEquals(0.5f, clampedMin, 0.001f)
    val clampedMax = ZoomSpringMath.computePinchZoom(startZoom = 5.0f, cumulativeScale = 3.0f, minZoom = 0.5f, maxZoom = 8.0f)
    assertEquals(8.0f, clampedMax, 0.001f)
  }

  @Test
  fun zoomSpringMath_findSoftSnapStopMatchesNearbyStopsOnly() {
    val stops = listOf(0.5f, 1.0f, 2.0f, 5.0f)
    assertEquals(2.0f, ZoomSpringMath.findSoftSnapStop(2.04f, stops))
    assertEquals(1.0f, ZoomSpringMath.findSoftSnapStop(0.97f, stops))
    assertNull(ZoomSpringMath.findSoftSnapStop(1.45f, stops))
  }

  @Test
  fun zoomSpringMath_resolveCameraDispatchZoomConflatesSmallDeltas() {
    assertNull(
      ZoomSpringMath.resolveCameraDispatchZoom(
        displayZoom = 1.0008f,
        hardwareMin = 0.5f,
        hardwareMax = 8.0f,
        lastSent = 1.0f,
        forceFlush = false,
      ),
    )
    val dispatched = ZoomSpringMath.resolveCameraDispatchZoom(
      displayZoom = 1.05f,
      hardwareMin = 0.5f,
      hardwareMax = 8.0f,
      lastSent = 1.0f,
      forceFlush = false,
    )
    assertEquals(1.05f, dispatched ?: 0f, 0.0001f)
  }

  @Test
  fun zoomController_frameLockedConflationDispatchesAtMostOncePerFrame() = runBlocking {
    var fakeFrameNs = 16_666_667L
    var releaseFrame = kotlinx.coroutines.CompletableDeferred<Long>()
    val controller = ZoomController(
      scope = this,
      frameClockNanos = {
        releaseFrame.await().also {
          releaseFrame = kotlinx.coroutines.CompletableDeferred()
        }
      },
    )
    controller.updateBounds(displayMin = 0.5f, displayMax = 8.0f, hardwareMin = 0.5f, hardwareMax = 8.0f)

    val sentValues = mutableListOf<Float>()
    // Multiple rapid pinch updates before a single vsync tick must collapse to 1 camera call
    controller.setContinuousZoom(1.2f) { sentValues += it }
    controller.setContinuousZoom(1.4f) { sentValues += it }
    controller.setContinuousZoom(1.75f) { sentValues += it }

    // Advance one vsync frame and allow coroutine on main event loop to process
    releaseFrame.complete(fakeFrameNs)
    kotlinx.coroutines.yield()

    assertEquals(1, sentValues.size)
    assertEquals(1.75f, sentValues.single(), 0.001f)
    assertTrue(abs(controller.displayZoom.value - 1.75f) < 0.001f)
    controller.cancelAnimation()
  }
}
