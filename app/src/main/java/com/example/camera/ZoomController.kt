package com.example.camera

import android.util.Log
import androidx.compose.runtime.withFrameNanos
import com.example.settings.SmoothZoomSpeed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

data class SpringStepResult(
  val logPos: Float,
  val logVel: Float,
  val settled: Boolean,
)

/**
 * Pure logarithmic-domain critically damped spring & pinch math for deterministic JVM testing.
 */
object ZoomSpringMath {
  private const val MIN_ZOOM_FLOOR = 0.5f

  fun timeConstantSeconds(speed: SmoothZoomSpeed): Float = when (speed) {
    SmoothZoomSpeed.SLOW -> 0.135f
    SmoothZoomSpeed.NORMAL -> 0.075f
    SmoothZoomSpeed.FAST -> 0.036f
  }

  /**
   * Advances a critically damped spring in log-zoom space without overshoot while preserving velocity
   * when retargeted mid-flight.
   */
  fun stepCriticallyDampedSpring(
    logPos: Float,
    logVel: Float,
    logTarget: Float,
    dtSec: Float,
    speed: SmoothZoomSpeed,
  ): SpringStepResult {
    val safeDt = dtSec.coerceIn(0.0001f, 0.05f)
    val x0 = logPos - logTarget
    if (abs(x0) < 0.0006f && abs(logVel) < 0.002f) {
      return SpringStepResult(logPos = logTarget, logVel = 0f, settled = true)
    }

    val omega = 1f / timeConstantSeconds(speed)
    val c2 = logVel + omega * x0
    val decay = exp(-omega * safeDt)
    var nextX = (x0 + c2 * safeDt) * decay
    var nextV = (logVel - omega * c2 * safeDt) * decay

    // Enforce zero overshoot if high mid-flight velocity attempts to cross the new target
    if ((x0 < 0f && nextX > 0f) || (x0 > 0f && nextX < 0f)) {
      nextX = 0f
      nextV = 0f
    }

    val nextPos = logTarget + nextX
    val settled = abs(nextX) < 0.0006f && abs(nextV) < 0.002f
    return if (settled) {
      SpringStepResult(logPos = logTarget, logVel = 0f, settled = true)
    } else {
      SpringStepResult(logPos = nextPos, logVel = nextV, settled = false)
    }
  }

  fun computePinchZoom(
    startZoom: Float,
    cumulativeScale: Float,
    minZoom: Float,
    maxZoom: Float,
  ): Float {
    val safeMin = minZoom.coerceAtLeast(MIN_ZOOM_FLOOR)
    val safeMax = maxZoom.coerceAtLeast(safeMin)
    val clampedStart = startZoom.coerceIn(safeMin, safeMax)
    val safeScale = cumulativeScale.coerceIn(0.1f, 10f)
    val logNext = (ln(clampedStart) + ln(safeScale)).coerceIn(ln(safeMin), ln(safeMax))
    return exp(logNext).coerceIn(safeMin, safeMax)
  }

  fun findSoftSnapStop(
    currentZoom: Float,
    stops: List<Float>,
    logTolerance: Float = 0.045f,
  ): Float? {
    if (stops.isEmpty() || currentZoom <= 0f) return null
    val logCurrent = ln(currentZoom.coerceAtLeast(MIN_ZOOM_FLOOR))
    var bestStop: Float? = null
    var bestDist = Float.MAX_VALUE
    for (stop in stops) {
      val dist = abs(logCurrent - ln(stop.coerceAtLeast(MIN_ZOOM_FLOOR)))
      if (dist <= logTolerance && dist < bestDist) {
        bestDist = dist
        bestStop = stop
      }
    }
    return bestStop
  }

  fun resolveCameraDispatchZoom(
    displayZoom: Float,
    hardwareMin: Float,
    hardwareMax: Float,
    lastSent: Float,
    minDelta: Float = 0.002f,
    forceFlush: Boolean = false,
  ): Float? {
    val safeMin = hardwareMin.coerceAtLeast(0.4f)
    val safeMax = hardwareMax.coerceAtLeast(safeMin)
    val clamped = displayZoom.coerceIn(safeMin, safeMax)
    if (forceFlush) {
      return if (lastSent < 0f || abs(clamped - lastSent) >= 0.0005f) clamped else null
    }
    return if (lastSent < 0f || abs(clamped - lastSent) >= minDelta) clamped else null
  }
}

/**
 * Single frame-locked VSync zoom coordinator for pinch gestures, curved dial drags, and stop transitions.
 * Guarantees at most 1 CameraControl.setZoomRatio call per rendered frame without awaiting futures.
 */
class ZoomController(
  private val scope: CoroutineScope,
  private val frameClockNanos: suspend () -> Long = { withFrameNanos { it } },
) {
  companion object {
    private const val TAG = "SoftCamZoom"
  }

  private val _targetZoom = MutableStateFlow(1.0f)
  val targetZoom: StateFlow<Float> = _targetZoom.asStateFlow()

  private val _displayZoom = MutableStateFlow(1.0f)
  val displayZoom: StateFlow<Float> = _displayZoom.asStateFlow()

  private var uiMinZoom = 1.0f
  private var uiMaxZoom = 8.0f
  private var hwMinZoom = 1.0f
  private var hwMaxZoom = 8.0f
  private var lastSentCameraZoom = -1f
  private var logVelocity = 0f

  private var frameLoopJob: Job? = null
  private var springActive = false
  private var pendingContinuousFlush = false
  private var activeSpeed = SmoothZoomSpeed.NORMAL
  private var activeDispatcher: ((Float) -> Unit)? = null

  fun updateBounds(
    displayMin: Float,
    displayMax: Float,
    hardwareMin: Float,
    hardwareMax: Float,
  ) {
    uiMinZoom = displayMin.coerceAtLeast(0.5f)
    uiMaxZoom = displayMax.coerceAtLeast(uiMinZoom)
    hwMinZoom = hardwareMin.coerceAtLeast(0.4f)
    hwMaxZoom = hardwareMax.coerceAtLeast(hwMinZoom)
  }

  fun resetSentCache() {
    lastSentCameraZoom = -1f
  }

  fun snapImmediately(zoom: Float, dispatchToCamera: ((Float) -> Unit)? = null) {
    cancelAnimation()
    val clamped = zoom.coerceIn(uiMinZoom, uiMaxZoom)
    logVelocity = 0f
    _targetZoom.value = clamped
    _displayZoom.value = clamped
    if (dispatchToCamera != null) {
      val camZoom = ZoomSpringMath.resolveCameraDispatchZoom(
        displayZoom = clamped,
        hardwareMin = hwMinZoom,
        hardwareMax = hwMaxZoom,
        lastSent = lastSentCameraZoom,
        forceFlush = true,
      )
      if (camZoom != null) {
        lastSentCameraZoom = camZoom
        dispatchSafely(dispatchToCamera, camZoom)
      }
    }
  }

  fun setContinuousZoom(zoom: Float, dispatchToCamera: (Float) -> Unit) {
    // Immediate handoff: cancel any active stop spring on the spot
    springActive = false
    logVelocity = 0f
    val clamped = zoom.coerceIn(uiMinZoom, uiMaxZoom)
    _targetZoom.value = clamped
    _displayZoom.value = clamped
    pendingContinuousFlush = true
    activeDispatcher = dispatchToCamera
    ensureFrameLoopRunning()
  }

  fun animateToZoom(
    target: Float,
    speed: SmoothZoomSpeed,
    dispatchToCamera: (Float) -> Unit,
  ) {
    val clamped = target.coerceIn(uiMinZoom, uiMaxZoom)
    _targetZoom.value = clamped
    activeSpeed = speed
    activeDispatcher = dispatchToCamera
    if (abs(clamped - _displayZoom.value) < 0.001f) {
      snapImmediately(clamped, dispatchToCamera)
      return
    }
    springActive = true
    pendingContinuousFlush = false
    ensureFrameLoopRunning()
  }

  fun cancelAnimation() {
    springActive = false
    pendingContinuousFlush = false
    logVelocity = 0f
    frameLoopJob?.cancel()
    frameLoopJob = null
  }

  private fun ensureFrameLoopRunning() {
    if (frameLoopJob?.isActive == true) return
    frameLoopJob = scope.launch {
      var prevFrameNs = 0L
      try {
        while (isActive && (springActive || pendingContinuousFlush)) {
          val nowNs = frameClockNanos()
          val dtSec = if (prevFrameNs > 0L) {
            ((nowNs - prevFrameNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
          } else {
            1f / 60f
          }
          prevFrameNs = nowNs

          val dispatcher = activeDispatcher
          if (springActive) {
            val curLog = ln(_displayZoom.value.coerceAtLeast(0.5f))
            val targetLog = ln(_targetZoom.value.coerceAtLeast(0.5f))
            val step = ZoomSpringMath.stepCriticallyDampedSpring(
              logPos = curLog,
              logVel = logVelocity,
              logTarget = targetLog,
              dtSec = dtSec,
              speed = activeSpeed,
            )
            logVelocity = step.logVel
            val nextZoom = exp(step.logPos).coerceIn(uiMinZoom, uiMaxZoom)
            _displayZoom.value = nextZoom
            if (step.settled) {
              springActive = false
              logVelocity = 0f
            }
            if (dispatcher != null) {
              val camZoom = ZoomSpringMath.resolveCameraDispatchZoom(
                displayZoom = nextZoom,
                hardwareMin = hwMinZoom,
                hardwareMax = hwMaxZoom,
                lastSent = lastSentCameraZoom,
                forceFlush = !springActive,
              )
              if (camZoom != null) {
                lastSentCameraZoom = camZoom
                dispatchSafely(dispatcher, camZoom)
              }
            }
          } else if (pendingContinuousFlush) {
            pendingContinuousFlush = false
            val curZoom = _displayZoom.value
            if (dispatcher != null) {
              val camZoom = ZoomSpringMath.resolveCameraDispatchZoom(
                displayZoom = curZoom,
                hardwareMin = hwMinZoom,
                hardwareMax = hwMaxZoom,
                lastSent = lastSentCameraZoom,
                forceFlush = false,
              )
              if (camZoom != null) {
                lastSentCameraZoom = camZoom
                dispatchSafely(dispatcher, camZoom)
              }
            }
          }
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        Log.w(TAG, "Zoom frame loop stopped unexpectedly", t)
      } finally {
        frameLoopJob = null
      }
    }
  }

  private fun dispatchSafely(dispatch: (Float) -> Unit, camZoom: Float) {
    try {
      dispatch(camZoom)
    } catch (t: Throwable) {
      Log.w(TAG, "Failed to dispatch zoom=$camZoom to camera", t)
    }
  }
}
