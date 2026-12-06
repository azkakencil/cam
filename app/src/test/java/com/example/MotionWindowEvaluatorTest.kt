package com.example

import com.example.camera.GyroSample
import com.example.camera.MotionLevel
import com.example.camera.MotionWindowEvaluator
import com.example.media.LiveClipGyroStabilizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionWindowEvaluatorTest {

  @Test
  fun stationaryGyroStream_transitionsToStationaryAndSteadyAfterWindow() {
    val evaluator = MotionWindowEvaluator()
    var lastStats = evaluator.onGyroSample(0.01f, 0.01f, 0.0f, 0L)
    for (i in 1..25) {
      val tsNs = i * 25_000_000L // 25ms steps -> 625ms total
      lastStats = evaluator.onGyroSample(0.01f, 0.01f, 0.005f, tsNs)
    }
    assertEquals(MotionLevel.STATIONARY, lastStats.level)
    assertTrue(lastStats.isSteadyForCapture)
    assertTrue(lastStats.rmsRadPerSec < 0.05f)
  }

  @Test
  fun walkingGyroStream_transitionsToWalkingAndFlagsUnsteady() {
    val evaluator = MotionWindowEvaluator()
    var lastStats = evaluator.onGyroSample(0.7f, 0.5f, 0.2f, 0L)
    for (i in 1..30) {
      val tsNs = i * 25_000_000L // 750ms total
      lastStats = evaluator.onGyroSample(0.7f, 0.5f, 0.2f, tsNs)
    }
    assertEquals(MotionLevel.WALKING, lastStats.level)
    assertFalse(lastStats.isSteadyForCapture)
    assertTrue(lastStats.rmsRadPerSec > 0.6f)
  }

  @Test
  fun classifyWithHysteresis_preventsRapidOscillationInDeadband() {
    // Stationary stays stationary up to 0.14 rad/s
    assertEquals(
      MotionLevel.STATIONARY,
      MotionWindowEvaluator.classifyWithHysteresis(0.11f, MotionLevel.STATIONARY),
    )
    // Walking stays walking down to 0.28 rad/s
    assertEquals(
      MotionLevel.WALKING,
      MotionWindowEvaluator.classifyWithHysteresis(0.35f, MotionLevel.WALKING),
    )
    // Moderate stays moderate between 0.07 and 0.45 rad/s
    assertEquals(
      MotionLevel.MODERATE,
      MotionWindowEvaluator.classifyWithHysteresis(0.11f, MotionLevel.MODERATE),
    )
  }

  @Test
  fun liveClipGyroStabilizer_stationaryStreamLeavesFullFrameWithZeroTrim() {
    val samples = (0..10).map { idx ->
      GyroSample(timestampNs = idx * 25_000_000L, gx = 0.01f, gy = -0.01f)
    }
    val win = LiveClipGyroStabilizer.computeStabilizationWindow(
      width = 1280,
      height = 960,
      gyroSamples = samples,
      frameTimestampNs = 250_000_000L,
    )
    assertFalse(win.active)
    assertEquals(0, win.cropLeft)
    assertEquals(0, win.cropTop)
    assertEquals(1280, win.cropWidth)
    assertEquals(960, win.cropHeight)
  }

  @Test
  fun liveClipGyroStabilizer_activeHandShakeLimitsCropTrimWithinSevenPercentAndEvenBounds() {
    val samples = (0..14).map { idx ->
      val burst = if (idx in 8..13) 0.48f else 0.05f
      GyroSample(timestampNs = idx * 25_000_000L, gx = burst, gy = -burst * 0.6f)
    }
    val win = LiveClipGyroStabilizer.computeStabilizationWindow(
      width = 1280,
      height = 960,
      gyroSamples = samples,
      frameTimestampNs = 350_000_000L,
    )
    assertTrue(win.active)
    assertEquals(0, win.cropLeft % 2)
    assertEquals(0, win.cropTop % 2)
    assertEquals(0, win.cropWidth % 2)
    assertEquals(0, win.cropHeight % 2)
    assertTrue(win.cropLeft + win.cropWidth <= 1280)
    assertTrue(win.cropTop + win.cropHeight <= 960)
    // Trim <= 7% total margin on width and height
    assertTrue("Crop width trim exceeded 7%: ${win.cropWidth}", win.cropWidth >= (1280 * 0.92f).toInt())
    assertTrue("Crop height trim exceeded 7%: ${win.cropHeight}", win.cropHeight >= (960 * 0.92f).toInt())
  }
}
