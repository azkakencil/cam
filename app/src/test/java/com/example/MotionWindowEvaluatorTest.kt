package com.example

import com.example.camera.MotionLevel
import com.example.camera.MotionWindowEvaluator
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
}
