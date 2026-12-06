package com.example.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

enum class MotionLevel {
  STATIONARY,
  MODERATE,
  WALKING,
}

data class MotionWindowStats(
  val rmsRadPerSec: Float = 0f,
  val instantLowPassRadPerSec: Float = 0f,
  val level: MotionLevel = MotionLevel.MODERATE,
  val isSteadyForCapture: Boolean = true,
)

/**
 * Evaluator murni (dapat diuji unit test di JVM) untuk menghitung RMS giroskop dalam jendela
 * 0.3–1.0 detik, low-pass magnitude, dan klasifikasi tingkat guncangan dengan histeresis.
 */
class MotionWindowEvaluator(
  private val windowNs: Long = 700_000_000L,
  private val levelHoldNs: Long = 1_100_000_000L,
) {
  private data class Sample(val magSq: Float, val tsNs: Long)

  private val samples = ArrayDeque<Sample>(128)
  private var lowPassMag = 0f
  private var currentLevel = MotionLevel.MODERATE
  private var lastLevelChangeNs = 0L

  fun reset() {
    samples.clear()
    lowPassMag = 0f
    currentLevel = MotionLevel.MODERATE
    lastLevelChangeNs = 0L
  }

  fun onGyroSample(gx: Float, gy: Float, gz: Float, timestampNs: Long): MotionWindowStats {
    val magSq = gx * gx + gy * gy + gz * gz
    val mag = sqrt(magSq)
    lowPassMag = if (samples.isEmpty()) mag else (lowPassMag * 0.68f + mag * 0.32f)

    samples.addLast(Sample(magSq, timestampNs))
    val minTs = timestampNs - windowNs
    while (samples.size > 2 && samples.first().tsNs < minTs) {
      samples.removeFirst()
    }

    var sumSq = 0.0
    for (s in samples) {
      sumSq += s.magSq
    }
    val rms = sqrt((sumSq / samples.size.coerceAtLeast(1))).toFloat()

    val spanNs = if (samples.size >= 2) timestampNs - samples.first().tsNs else 0L
    val nextCandidate = classifyWithHysteresis(rms, currentLevel)
    if (nextCandidate != currentLevel &&
      spanNs >= 300_000_000L &&
      (lastLevelChangeNs == 0L || (timestampNs - lastLevelChangeNs) >= levelHoldNs)
    ) {
      currentLevel = nextCandidate
      lastLevelChangeNs = timestampNs
    }

    return MotionWindowStats(
      rmsRadPerSec = rms,
      instantLowPassRadPerSec = lowPassMag,
      level = currentLevel,
      isSteadyForCapture = lowPassMag <= STEADY_CAPTURE_THRESHOLD_RAD_S,
    )
  }

  companion object {
    const val STEADY_CAPTURE_THRESHOLD_RAD_S = 0.24f
    private const val STATIONARY_ENTER = 0.07f
    private const val STATIONARY_EXIT = 0.14f
    private const val WALKING_ENTER = 0.45f
    private const val WALKING_EXIT = 0.28f

    fun classifyWithHysteresis(rms: Float, previous: MotionLevel): MotionLevel {
      return when (previous) {
        MotionLevel.STATIONARY -> when {
          rms > WALKING_ENTER -> MotionLevel.WALKING
          rms > STATIONARY_EXIT -> MotionLevel.MODERATE
          else -> MotionLevel.STATIONARY
        }
        MotionLevel.MODERATE -> when {
          rms < STATIONARY_ENTER -> MotionLevel.STATIONARY
          rms > WALKING_ENTER -> MotionLevel.WALKING
          else -> MotionLevel.MODERATE
        }
        MotionLevel.WALKING -> when {
          rms < STATIONARY_ENTER -> MotionLevel.STATIONARY
          rms < WALKING_EXIT -> MotionLevel.MODERATE
          else -> MotionLevel.WALKING
        }
      }
    }
  }
}

data class GyroSample(
  val timestampNs: Long,
  val gx: Float,
  val gy: Float,
)

/**
 * Sensor giroskop lifecycle-aware untuk stabilisasi video otomatis dan fitur "Tahan Stabil" saat memotret.
 */
@Singleton
class MotionAnalyzer @Inject constructor(
  @ApplicationContext context: Context,
) : SensorEventListener {

  private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
  private val gyroscope: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
  private val evaluator = MotionWindowEvaluator()
  private val historyLock = Any()
  private val gyroHistory = ArrayDeque<GyroSample>(256)

  val hasGyroscope: Boolean = gyroscope != null

  private val _stats = MutableStateFlow(MotionWindowStats())
  val stats: StateFlow<MotionWindowStats> = _stats.asStateFlow()

  @Volatile
  private var latestGyroX = 0f

  @Volatile
  private var latestGyroY = 0f

  @Volatile
  private var isRegistered = false

  fun start() {
    if (isRegistered || gyroscope == null) return
    evaluator.reset()
    synchronized(historyLock) { gyroHistory.clear() }
    isRegistered = sensorManager.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_GAME)
  }

  fun stop() {
    if (!isRegistered) return
    sensorManager.unregisterListener(this)
    isRegistered = false
    latestGyroX = 0f
    latestGyroY = 0f
    evaluator.reset()
    synchronized(historyLock) { gyroHistory.clear() }
  }

  fun currentGyroRates(): Pair<Float, Float> = latestGyroX to latestGyroY

  fun snapshotGyroHistory(minTimestampNs: Long = 0L): List<GyroSample> = synchronized(historyLock) {
    if (minTimestampNs <= 0L) {
      gyroHistory.toList()
    } else {
      gyroHistory.filter { it.timestampNs >= minTimestampNs }
    }
  }

  /**
   * Menunggu sebentar (maks 150–250ms) sampai guncangan tangan mereda sebelum shutter memotret.
   * Mengembalikan true jika sempat menunggu agar UI bisa memberi feedback halus jika diperlukan.
   */
  suspend fun waitForStableMoment(
    enabled: Boolean,
    bypassWait: Boolean,
    maxWaitMs: Long = 220L,
  ): Boolean {
    if (!enabled || bypassWait || !hasGyroscope || !isRegistered) return false
    if (_stats.value.isSteadyForCapture) return false
    val startMs = System.currentTimeMillis()
    var waited = false
    while (System.currentTimeMillis() - startMs < maxWaitMs) {
      waited = true
      delay(18L)
      if (_stats.value.isSteadyForCapture) break
    }
    return waited
  }

  override fun onSensorChanged(event: SensorEvent) {
    if (event.sensor.type != Sensor.TYPE_GYROSCOPE) return
    val gx = event.values[0]
    val gy = event.values[1]
    val gz = event.values[2]
    latestGyroX = gx
    latestGyroY = gy
    val ts = event.timestamp
    synchronized(historyLock) {
      gyroHistory.addLast(GyroSample(timestampNs = ts, gx = gx, gy = gy))
      while (gyroHistory.size > 240) {
        gyroHistory.removeFirst()
      }
    }
    _stats.value = evaluator.onGyroSample(gx, gy, gz, ts)
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
