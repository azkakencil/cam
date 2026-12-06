package com.example.media

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.Build
import androidx.camera.core.ImageProxy
import androidx.core.content.ContextCompat
import com.example.camera.GyroSample
import com.example.lut.LutData
import com.example.lut.LutProcessor
import com.example.settings.SharpnessLevel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class LiveCaptureState {
  IDLE,
  PRE_ROLL,
  POST_ROLL,
  ENCODING,
  SAVING,
}

data class EncodedLiveClip(
  val mp4File: File,
  val presentationTimestampUs: Long,
  val frameCount: Int,
  val durationMs: Long,
)

/**
 * Drift-free constant frame rate sampler targeting 30fps (33.33ms nominal grid).
 * Avoids throwing away jittery 30fps frames while downsampling 60fps feeds cleanly.
 */
class CfrFrameSampler(
  private val targetIntervalNs: Long = 33_333_333L,
  private val toleranceNs: Long = 5_000_000L,
) {
  private var nextTargetNs: Long = 0L

  fun reset() {
    nextTargetNs = 0L
  }

  fun shouldAccept(sensorTsNs: Long): Boolean {
    if (sensorTsNs <= 0L) return false
    val currentTarget = nextTargetNs
    if (currentTarget == 0L) {
      nextTargetNs = sensorTsNs + targetIntervalNs
      return true
    }
    // Clock discontinuity / large rewind
    if (sensorTsNs < currentTarget - targetIntervalNs * 4L) {
      nextTargetNs = sensorTsNs + targetIntervalNs
      return true
    }
    // Frame arrived too early for this slot (e.g. 60fps intermediate frame)
    if (sensorTsNs < currentTarget - toleranceNs) {
      return false
    }
    // Re-anchor smoothly if stream paused/gapped > 2 intervals; otherwise advance fixed grid
    if (sensorTsNs - currentTarget > targetIntervalNs * 2L) {
      nextTargetNs = sensorTsNs + targetIntervalNs
    } else {
      nextTargetNs = currentTarget + targetIntervalNs
    }
    return true
  }
}

data class TimedFrameRef(
  val index: Int,
  val timestampNs: Long,
)

data class CfrSlotFrame(
  val sourceIndex: Int,
  val ptsUs: Long,
  val isDuplicate: Boolean,
)

data class CfrTimelineResult(
  val slots: List<CfrSlotFrame>,
  val presentationTimestampUs: Long,
)

/**
 * Resamples variable-interval sensor frames onto a strictly monotonic 30fps CFR grid (33,333 us/slot).
 * Bridges single dropped frames with at most [maxConsecutiveDuplicates] frame holds without stalling on big gaps.
 */
object CfrFrameResampler {
  const val DEFAULT_FRAME_DURATION_US = 33_333L

  fun resampleToCfr(
    frames: List<TimedFrameRef>,
    shutterTimestampNs: Long,
    frameDurationUs: Long = DEFAULT_FRAME_DURATION_US,
    maxConsecutiveDuplicates: Int = 2,
  ): CfrTimelineResult {
    if (frames.isEmpty()) return CfrTimelineResult(emptyList(), 0L)
    if (frames.size == 1) {
      return CfrTimelineResult(
        slots = listOf(CfrSlotFrame(sourceIndex = frames[0].index, ptsUs = 0L, isDuplicate = false)),
        presentationTimestampUs = 0L,
      )
    }

    val sorted = frames.sortedBy { it.timestampNs }
    val intervalNs = frameDurationUs * 1000L
    val baseNs = sorted.first().timestampNs
    val endNs = sorted.last().timestampNs
    val halfSlotNs = intervalNs / 2L

    val slots = ArrayList<CfrSlotFrame>(sorted.size + 8)
    var slotPtsUs = 0L
    var targetNs = baseNs
    var cursor = 0
    var lastSourceIdx = -1
    var dupStreak = 0

    // Track source frame closest to real shutter timestamp to compute exact main-frame PTS
    var bestShutterSourceIdx = sorted.first().index
    var bestShutterDiff = Long.MAX_VALUE
    for (f in sorted) {
      val diff = abs(f.timestampNs - shutterTimestampNs)
      if (diff < bestShutterDiff) {
        bestShutterDiff = diff
        bestShutterSourceIdx = f.index
      }
    }
    var shutterSlotPtsUs = -1L

    var guard = 0
    while (targetNs <= endNs + halfSlotNs && guard < sorted.size * 3 + 32) {
      guard++
      while (cursor + 1 < sorted.size &&
        abs(sorted[cursor + 1].timestampNs - targetNs) <= abs(sorted[cursor].timestampNs - targetNs)
      ) {
        cursor++
      }
      val chosen = sorted[cursor]
      val isDup = chosen.index == lastSourceIdx
      if (isDup && dupStreak >= maxConsecutiveDuplicates) {
        // Long camera gap: jump to the next newer real frame without emitting endless frozen frames
        val nextRealIdx = (cursor + 1).coerceAtMost(sorted.lastIndex)
        if (nextRealIdx == cursor) break
        cursor = nextRealIdx
        val nextFrame = sorted[cursor]
        targetNs = nextFrame.timestampNs + intervalNs
        slots += CfrSlotFrame(sourceIndex = nextFrame.index, ptsUs = slotPtsUs, isDuplicate = false)
        if (nextFrame.index == bestShutterSourceIdx && shutterSlotPtsUs < 0L) {
          shutterSlotPtsUs = slotPtsUs
        }
        lastSourceIdx = nextFrame.index
        dupStreak = 0
        slotPtsUs += frameDurationUs
        continue
      }

      slots += CfrSlotFrame(
        sourceIndex = chosen.index,
        ptsUs = slotPtsUs,
        isDuplicate = isDup,
      )
      if (chosen.index == bestShutterSourceIdx && shutterSlotPtsUs < 0L) {
        shutterSlotPtsUs = slotPtsUs
      }
      if (isDup) {
        dupStreak++
      } else {
        dupStreak = 0
        lastSourceIdx = chosen.index
      }
      slotPtsUs += frameDurationUs
      targetNs += intervalNs
    }

    val maxPts = slots.lastOrNull()?.ptsUs?.coerceAtLeast(0L) ?: 0L
    val finalPresentationPtsUs = if (shutterSlotPtsUs >= 0L) {
      val matchedFrameNs = sorted.firstOrNull { it.index == bestShutterSourceIdx }?.timestampNs ?: shutterTimestampNs
      val subFrameDeltaUs = ((shutterTimestampNs - matchedFrameNs) / 1000L)
        .coerceIn(-frameDurationUs / 2L, frameDurationUs / 2L)
      (shutterSlotPtsUs + subFrameDeltaUs).coerceIn(0L, maxPts.coerceAtLeast(1L))
    } else {
      ((shutterTimestampNs - baseNs) / 1000L).coerceIn(0L, maxPts.coerceAtLeast(1L))
    }

    return CfrTimelineResult(
      slots = slots,
      presentationTimestampUs = finalPresentationPtsUs,
    )
  }
}

data class GyroStabilizationWindow(
  val cropLeft: Int,
  val cropTop: Int,
  val cropWidth: Int,
  val cropHeight: Int,
  val active: Boolean,
)

/**
 * Lightweight gyro crop-and-shift stabilizer for Live Photo NV12 frames.
 * Leaves 0% crop when handheld motion is stationary and limits crop margin to <= 7% total trim.
 */
object LiveClipGyroStabilizer {
  private const val MAX_TOTAL_TRIM_RATIO = 0.07f
  private const val STATIONARY_RMS_RAD_PER_SEC = 0.08f
  private const val RAD_TO_PIXELS_GAIN = 0.35f

  fun computeStabilizationWindow(
    width: Int,
    height: Int,
    gyroSamples: List<GyroSample>,
    frameTimestampNs: Long,
  ): GyroStabilizationWindow {
    val evenW = (width / 2) * 2
    val evenH = (height / 2) * 2
    if (evenW < 32 || evenH < 32 || gyroSamples.size < 2) {
      return GyroStabilizationWindow(0, 0, evenW, evenH, active = false)
    }

    var sumSq = 0.0
    for (s in gyroSamples) {
      val mag = hypot(s.gx.toDouble(), s.gy.toDouble())
      sumSq += mag * mag
    }
    val rms = sqrt(sumSq / gyroSamples.size).toFloat()
    if (rms < STATIONARY_RMS_RAD_PER_SEC) {
      return GyroStabilizationWindow(0, 0, evenW, evenH, active = false)
    }

    // Reserve symmetric <= 3.5% margin per side (total crop reduction <= 7%)
    val trimW = (((evenW * MAX_TOTAL_TRIM_RATIO).roundToInt()) / 2) * 2
    val trimH = (((evenH * MAX_TOTAL_TRIM_RATIO).roundToInt()) / 2) * 2
    val maxMarginX = (trimW / 2).coerceAtLeast(0)
    val maxMarginY = (trimH / 2).coerceAtLeast(0)
    val cropW = (evenW - trimW).coerceAtLeast(16)
    val cropH = (evenH - trimH).coerceAtLeast(16)
    if (maxMarginX < 2 || maxMarginY < 2) {
      return GyroStabilizationWindow(0, 0, evenW, evenH, active = false)
    }

    // High-pass estimate around frameTimestampNs (~0.35s local gyro burst minus slow pan baseline)
    var avgGx = 0f
    var avgGy = 0f
    for (s in gyroSamples) {
      avgGx += s.gx
      avgGy += s.gy
    }
    avgGx /= gyroSamples.size.toFloat()
    avgGy /= gyroSamples.size.toFloat()

    var shiftRadX = 0f
    var shiftRadY = 0f
    for (i in 1 until gyroSamples.size) {
      val prev = gyroSamples[i - 1]
      val curr = gyroSamples[i]
      if (curr.timestampNs > frameTimestampNs) break
      if (curr.timestampNs < frameTimestampNs - 350_000_000L) continue
      val dt = ((curr.timestampNs - prev.timestampNs).coerceIn(0L, 50_000_000L)) / 1_000_000_000f
      shiftRadX += (curr.gy - avgGy) * dt
      shiftRadY += (curr.gx - avgGx) * dt
    }

    val offsetPxX = (-shiftRadX * evenW * RAD_TO_PIXELS_GAIN).roundToInt().coerceIn(-maxMarginX, maxMarginX)
    val offsetPxY = (-shiftRadY * evenH * RAD_TO_PIXELS_GAIN).roundToInt().coerceIn(-maxMarginY, maxMarginY)
    val left = (((maxMarginX + offsetPxX) / 2) * 2).coerceIn(0, (evenW - cropW).coerceAtLeast(0))
    val top = (((maxMarginY + offsetPxY) / 2) * 2).coerceIn(0, (evenH - cropH).coerceAtLeast(0))

    return GyroStabilizationWindow(
      cropLeft = left,
      cropTop = top,
      cropWidth = cropW,
      cropHeight = cropH,
      active = true,
    )
  }

  fun cropAndScaleNv12(
    srcNv12: ByteArray,
    width: Int,
    height: Int,
    window: GyroStabilizationWindow,
    dstOut: ByteArray,
  ) {
    if (!window.active || (window.cropWidth == width && window.cropHeight == height && window.cropLeft == 0 && window.cropTop == 0)) {
      System.arraycopy(srcNv12, 0, dstOut, 0, min(srcNv12.size, dstOut.size))
      return
    }
    val cropL = window.cropLeft
    val cropT = window.cropTop
    val cropW = window.cropWidth
    val cropH = window.cropHeight
    val ySize = width * height

    // Nearest/integer-scaled Y plane copy
    for (dy in 0 until height) {
      val sy = cropT + (dy * cropH) / height
      val srcRow = sy * width
      val dstRow = dy * width
      for (dx in 0 until width) {
        val sx = cropL + (dx * cropW) / width
        dstOut[dstRow + dx] = srcNv12[srcRow + sx]
      }
    }

    // UV interleaved plane (NV12)
    val dstChromaW = width / 2
    val dstChromaH = height / 2
    val srcChromaL = cropL / 2
    val srcChromaT = cropT / 2
    val srcChromaW = cropW / 2
    val srcChromaH = cropH / 2
    for (dy in 0 until dstChromaH) {
      val sy = srcChromaT + (dy * srcChromaH) / dstChromaH
      val srcRow = ySize + sy * dstChromaW * 2
      val dstRow = ySize + dy * dstChromaW * 2
      for (dx in 0 until dstChromaW) {
        val sx = srcChromaL + (dx * srcChromaW) / dstChromaW
        val sIdx = srcRow + sx * 2
        val dIdx = dstRow + dx * 2
        dstOut[dIdx] = srcNv12[sIdx]
        dstOut[dIdx + 1] = srcNv12[sIdx + 1]
      }
    }
  }
}

/**
 * Maintains a memory-bounded, buffer-pooled YUV NV12 ring buffer (~1.5s pre-shutter + ~1.5s post-shutter)
 * using sensor timestamps, optional AAC audio track, and encodes clean 30fps CFR H.264 MP4 clips for Motion Photo.
 */
@Singleton
class LivePhotoEngine @Inject constructor(
  @ApplicationContext private val context: Context,
) {
  internal data class BufferedYuvFrame(
    val nv12Bytes: ByteArray,
    val width: Int,
    val height: Int,
    val timestampNs: Long,
    val rotationDeg: Int,
    val isMirrored: Boolean,
  )

  internal data class AudioChunk(
    val pcmBytes: ByteArray,
    val timestampNs: Long,
  )

  private data class EncoderSelection(
    val codecName: String,
    val colorFormat: Int,
    val useGetInputImage: Boolean,
    val supportsHighProfile: Boolean,
    val supportsVbrMode: Boolean,
  )

  companion object {
    private const val PRE_ROLL_NS = 1_500_000_000L
    private const val POST_ROLL_NS = 1_500_000_000L
    private const val HIGH_RAM_BUDGET_BYTES = 120L * 1024L * 1024L
    private const val LOW_RAM_BUDGET_BYTES = 28L * 1024L * 1024L
    private const val MIN_HIGH_RAM_TOTAL_BYTES = 3_500L * 1024L * 1024L
    private const val AUDIO_SAMPLE_RATE = 44_100
    private const val AUDIO_CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
    private const val AUDIO_ENCODING = AudioFormat.ENCODING_PCM_16BIT

    fun recommendClipBitrateBps(width: Int, height: Int): Int {
      val pixelArea = width * height
      return when {
        pixelArea >= 1920 * 1080 -> 18_000_000
        pixelArea >= 1440 * 1080 -> 16_000_000
        pixelArea >= 1280 * 720 -> 11_000_000
        else -> 7_500_000
      }
    }
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val lock = Any()
  private val preBuffer = ArrayDeque<BufferedYuvFrame>(48)
  private val postBuffer = mutableListOf<BufferedYuvFrame>()
  private val freeBufferPool = ArrayDeque<ByteArray>(52)
  private val cfrSampler = CfrFrameSampler()

  private val audioLock = Any()
  private val preAudioChunks = ArrayDeque<AudioChunk>(64)
  private val postAudioChunks = mutableListOf<AudioChunk>()
  private var audioJob: Job? = null

  private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager

  @Volatile
  private var enabled = false

  @Volatile
  private var audioEnabled = false

  @Volatile
  private var isFrontCamera = false

  @Volatile
  private var activeShutterTimestampNs = 0L

  @Volatile
  private var postRollCompletion: CompletableDeferred<Unit>? = null

  @Volatile
  private var lastKnownSensorNs = 0L

  @Volatile
  private var lastKnownWallMonoNs = 0L

  private var poolWidth = 0
  private var poolHeight = 0
  private var dynamicMaxFrames = 45

  private val _captureState = MutableStateFlow(LiveCaptureState.IDLE)
  val captureState: StateFlow<LiveCaptureState> = _captureState.asStateFlow()

  private val _isCapturingLive = MutableStateFlow(false)
  val isCapturingLive: StateFlow<Boolean> = _isCapturingLive.asStateFlow()

  fun setEnabled(isEnabled: Boolean, withAudio: Boolean = audioEnabled) {
    enabled = isEnabled
    audioEnabled = withAudio && isEnabled && hasRecordAudioPermission()
    if (!isEnabled) {
      resetBuffersAndState()
    } else {
      if (_captureState.value == LiveCaptureState.IDLE) {
        _captureState.value = LiveCaptureState.PRE_ROLL
      }
      if (audioEnabled) {
        startAudioRingIfNeeded()
      } else {
        stopAudioRing()
      }
    }
  }

  fun setFrontCamera(front: Boolean) {
    if (isFrontCamera != front) {
      isFrontCamera = front
      clearPreBufferOnly()
    }
  }

  fun resetBuffersAndState() {
    stopAudioRing()
    postRollCompletion?.complete(Unit)
    postRollCompletion = null
    synchronized(lock) {
      preBuffer.clear()
      postBuffer.clear()
      freeBufferPool.clear()
      poolWidth = 0
      poolHeight = 0
      cfrSampler.reset()
    }
    _captureState.value = if (enabled) LiveCaptureState.PRE_ROLL else LiveCaptureState.IDLE
    _isCapturingLive.value = false
  }

  private fun clearPreBufferOnly() {
    synchronized(lock) {
      while (preBuffer.isNotEmpty()) {
        returnBufferToPoolLocked(preBuffer.removeFirst().nv12Bytes)
      }
      cfrSampler.reset()
    }
  }

  /**
   * Estimates current camera sensor timestamp (ns) in the same clock domain as [ImageProxy.getImageInfo().getTimestamp()].
   */
  fun estimateCurrentSensorTimestampNs(): Long {
    val sensor = lastKnownSensorNs
    val wall = lastKnownWallMonoNs
    return if (sensor > 0L && wall > 0L) {
      sensor + (System.nanoTime() - wall).coerceAtLeast(0L)
    } else {
      System.nanoTime()
    }
  }

  /**
   * Called on low-priority ImageAnalysis executor. Zero-allocation steady state via pooled buffers.
   * Continues filling [preBuffer] cleanly even during [LiveCaptureState.ENCODING] or [LiveCaptureState.SAVING]
   * so consecutive Live Photo captures always keep a full ~1.5s pre-roll.
   */
  fun offerFrame(image: ImageProxy) {
    if (!enabled) return

    val sensorTs = image.imageInfo.timestamp.takeIf { it > 0L } ?: System.nanoTime()
    lastKnownSensorNs = sensorTs
    lastKnownWallMonoNs = System.nanoTime()

    val accepted = synchronized(lock) {
      cfrSampler.shouldAccept(sensorTs)
    }
    if (!accepted) return

    val isConstrainedRam = isConstrainedMemoryDevice()
    val maxLongEdge = if (isConstrainedRam) 1280 else 1920
    val crop = image.cropRect
    val alignedCrop = YuvUtils.computeAlignedCropRect(
      srcWidth = image.width,
      srcHeight = image.height,
      cropLeftRaw = crop.left,
      cropTopRaw = crop.top,
      cropRightRaw = crop.right,
      cropBottomRaw = crop.bottom,
    )
    val cropW = alignedCrop[2]
    val cropH = alignedCrop[3]
    val (dstW, dstH) = YuvUtils.computeTargetDimensions(cropW, cropH, maxLongEdge)

    val recycledBuf = synchronized(lock) {
      ensurePoolGeometryLocked(dstW, dstH, isConstrainedRam)
      freeBufferPool.removeFirstOrNull()
    }

    val nv12 = try {
      YuvUtils.copyImageProxyToTightYuv(
        image = image,
        dstWidth = dstW,
        dstHeight = dstH,
        layout = YuvTargetLayout.NV12,
        mirrorForUprightFront = isFrontCamera,
        reuseBuffer = recycledBuf,
      )
    } catch (_: OutOfMemoryError) {
      clearPreBufferOnly()
      null
    } ?: return

    val frame = BufferedYuvFrame(
      nv12Bytes = nv12,
      width = dstW,
      height = dstH,
      timestampNs = sensorTs,
      rotationDeg = image.imageInfo.rotationDegrees,
      isMirrored = isFrontCamera,
    )

    synchronized(lock) {
      if (_captureState.value == LiveCaptureState.POST_ROLL) {
        if (postBuffer.size < dynamicMaxFrames + 12) {
          postBuffer.add(frame)
        } else {
          returnBufferToPoolLocked(frame.nv12Bytes)
        }
        val elapsedPost = sensorTs - activeShutterTimestampNs
        if (elapsedPost >= POST_ROLL_NS) {
          postRollCompletion?.complete(Unit)
        }
      } else if (enabled) {
        if (_captureState.value == LiveCaptureState.IDLE) {
          _captureState.value = LiveCaptureState.PRE_ROLL
        }
        preBuffer.addLast(frame)
        YuvUtils.trimRingBufferByTimestamp(
          buffer = preBuffer,
          latestTimestampNs = sensorTs,
          retentionNs = PRE_ROLL_NS,
          maxFrames = dynamicMaxFrames,
          timestampSelector = { it.timestampNs },
          onEvict = { evicted -> returnBufferToPoolLocked(evicted.nv12Bytes) },
        )
      } else {
        returnBufferToPoolLocked(frame.nv12Bytes)
      }
    }
  }

  /**
   * Captures a pre-shutter snapshot immediately when shutter is pressed and begins collecting
   * 1.5s post-shutter frames. Returns null if disabled or a previous capture is still in flight.
   */
  class ActiveCaptureSession internal constructor(
    val shutterTimestampNs: Long,
    internal val preSnapshot: List<BufferedYuvFrame>,
    internal val preAudio: List<AudioChunk>,
    internal val postDone: CompletableDeferred<Unit>,
  )

  fun tryBeginCaptureSession(): ActiveCaptureSession? {
    if (!enabled) return null
    val current = _captureState.value
    if (current == LiveCaptureState.POST_ROLL ||
      current == LiveCaptureState.ENCODING ||
      current == LiveCaptureState.SAVING
    ) {
      return null
    }

    val shutterTs = estimateCurrentSensorTimestampNs()
    val deferred = CompletableDeferred<Unit>()

    val preSnapshot: List<BufferedYuvFrame>
    synchronized(lock) {
      // Detach frames into snapshot so preBuffer keeps refilling safely during encode/save
      preSnapshot = preBuffer.toList()
      preBuffer.clear()
      postBuffer.clear()
      activeShutterTimestampNs = shutterTs
      postRollCompletion = deferred
      _captureState.value = LiveCaptureState.POST_ROLL
    }

    val preAudio = synchronized(audioLock) {
      val list = preAudioChunks.toList()
      postAudioChunks.clear()
      list
    }

    _isCapturingLive.value = true
    return ActiveCaptureSession(
      shutterTimestampNs = shutterTs,
      preSnapshot = preSnapshot,
      preAudio = preAudio,
      postDone = deferred,
    )
  }

  /**
   * Awaits ~1.5s post-shutter frames (in parallel with still takePicture) and encodes a 30fps CFR MP4
   * on Dispatchers.Default. Uses [actualShutterTimestampDeferred] from the real still ImageProxy when
   * available so the Motion Photo PresentationTimestampUs aligns accurately with the captured photo.
   */
  suspend fun awaitPostRollAndEncode(
    session: ActiveCaptureSession,
    lutData: LutData? = null,
    lutIntensityPercent: Int = 100,
    actualShutterTimestampDeferred: CompletableDeferred<Long>? = null,
    stabilizeClip: Boolean = false,
    gyroSamplesProvider: (() -> List<GyroSample>)? = null,
    sharpnessLevel: SharpnessLevel = SharpnessLevel.NATURAL,
  ): EncodedLiveClip? {
    return try {
      val timeoutJob = scope.launch {
        delay(1650L)
        session.postDone.complete(Unit)
      }
      session.postDone.await()
      timeoutJob.cancel()

      val realStillTs = if (actualShutterTimestampDeferred != null) {
        withTimeoutOrNull(140L) {
          actualShutterTimestampDeferred.await()
        }?.takeIf { it > 0L }
      } else {
        null
      }
      val effectiveShutterTs = realStillTs ?: session.shutterTimestampNs

      val postSnapshot: List<BufferedYuvFrame>
      synchronized(lock) {
        _captureState.value = LiveCaptureState.ENCODING
        postSnapshot = postBuffer.toList()
        postBuffer.clear()
        postRollCompletion = null
      }

      val postAudio = synchronized(audioLock) {
        val list = postAudioChunks.toList()
        postAudioChunks.clear()
        list
      }

      val allFrames = (session.preSnapshot + postSnapshot)
        .distinctBy { it.timestampNs }
        .sortedBy { it.timestampNs }

      val allAudio = (session.preAudio + postAudio)
        .sortedBy { it.timestampNs }

      val gyroSnapshot = if (stabilizeClip) gyroSamplesProvider?.invoke().orEmpty() else emptyList()

      try {
        withContext(Dispatchers.Default) {
          encodeFramesToMp4(
            frames = allFrames,
            shutterTimestampNs = effectiveShutterTs,
            audioChunks = if (audioEnabled) allAudio else emptyList(),
            lutData = lutData,
            lutIntensityPercent = lutIntensityPercent,
            stabilizeClip = stabilizeClip && gyroSnapshot.size >= 4,
            gyroSamples = gyroSnapshot,
            sharpnessLevel = sharpnessLevel,
          )
        }
      } finally {
        synchronized(lock) {
          allFrames.forEach { returnBufferToPoolLocked(it.nv12Bytes) }
        }
      }
    } catch (_: Throwable) {
      null
    }
  }

  fun markSaving(saving: Boolean) {
    if (saving) {
      _captureState.value = LiveCaptureState.SAVING
    } else {
      _captureState.value = if (enabled) LiveCaptureState.PRE_ROLL else LiveCaptureState.IDLE
      _isCapturingLive.value = false
    }
  }

  private fun ensurePoolGeometryLocked(width: Int, height: Int, isLowRam: Boolean) {
    if (poolWidth == width && poolHeight == height) return
    preBuffer.clear()
    postBuffer.clear()
    freeBufferPool.clear()
    poolWidth = width
    poolHeight = height
    val frameSize = YuvUtils.yuv420SizeBytes(width, height).toLong().coerceAtLeast(1L)
    val budget = if (isLowRam) LOW_RAM_BUDGET_BYTES else HIGH_RAM_BUDGET_BYTES
    dynamicMaxFrames = (budget / frameSize).toInt().coerceIn(24, 52)
  }

  private fun returnBufferToPoolLocked(buf: ByteArray) {
    if (poolWidth <= 0 || poolHeight <= 0) return
    val expected = poolWidth * poolHeight * 3 / 2
    if (buf.size == expected && freeBufferPool.size < dynamicMaxFrames + 12) {
      freeBufferPool.addLast(buf)
    }
  }

  private data class PreparedEncodeFrame(
    val nv12Bytes: ByteArray,
    val ptsUs: Long,
  )

  private fun isConstrainedMemoryDevice(): Boolean {
    val am = activityManager ?: return true
    if (am.isLowRamDevice) return true
    val memInfo = ActivityManager.MemoryInfo()
    am.getMemoryInfo(memInfo)
    return memInfo.totalMem < MIN_HIGH_RAM_TOTAL_BYTES
  }

  private suspend fun encodeFramesToMp4(
    frames: List<BufferedYuvFrame>,
    shutterTimestampNs: Long,
    audioChunks: List<AudioChunk>,
    lutData: LutData?,
    lutIntensityPercent: Int,
    stabilizeClip: Boolean,
    gyroSamples: List<GyroSample>,
    sharpnessLevel: SharpnessLevel = SharpnessLevel.NATURAL,
  ): EncodedLiveClip? {
    if (frames.size < 4) return null

    val first = frames.first()
    val width = (first.width / 2) * 2
    val height = (first.height / 2) * 2
    if (width < 16 || height < 16) return null
    val rotationHint = ((first.rotationDeg % 360) + 360) % 360
    val targetRatio = width.toFloat() / height.toFloat()

    // Reject frames with mismatched dimensions, orientation, or aspect ratio instead of stretching
    val validFrames = frames.filter { f ->
      val fRot = ((f.rotationDeg % 360) + 360) % 360
      val fRatio = if (f.height > 0) f.width.toFloat() / f.height.toFloat() else 0f
      f.width == width &&
        f.height == height &&
        fRot == rotationHint &&
        abs(fRatio - targetRatio) <= 0.015f
    }
    if (validFrames.size < 4) return null

    val cfrResult = CfrFrameResampler.resampleToCfr(
      frames = validFrames.mapIndexed { idx, f -> TimedFrameRef(index = idx, timestampNs = f.timestampNs) },
      shutterTimestampNs = shutterTimestampNs,
    )
    if (cfrResult.slots.size < 4) return null

    val outFile = File(context.cacheDir, "live_${System.currentTimeMillis()}.mp4")
    if (outFile.exists()) outFile.delete()

    val selection = selectAvcEncoder() ?: return null
    var videoCodec: MediaCodec? = null
    var audioCodec: MediaCodec? = null
    var muxer: MediaMuxer? = null
    var muxerStarted = false

    val hasAudioTrack = audioChunks.size >= 4
    var videoTrackIndex = -1
    var audioTrackIndex = -1
    @Suppress("UNUSED_VARIABLE")
    var videoFormatReady = false
    @Suppress("UNUSED_VARIABLE")
    var audioFormatReady = !hasAudioTrack

    val bitrate = recommendClipBitrateBps(width, height)

    return try {
      val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_WIDTH, width)
        setInteger(MediaFormat.KEY_HEIGHT, height)
        setInteger(MediaFormat.KEY_COLOR_FORMAT, selection.colorFormat)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        if (selection.supportsVbrMode) {
          setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        }
        setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
          setInteger(MediaFormat.KEY_PRIORITY, 0)
        }
        if (selection.supportsHighProfile) {
          setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
          setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel41)
        }
      }

      videoCodec = MediaCodec.createByCodecName(selection.codecName)
      videoCodec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
      videoCodec.start()

      muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
      muxer.setOrientationHint(rotationHint)

      if (hasAudioTrack) {
        val aFormat = MediaFormat.createAudioFormat(
          MediaFormat.MIMETYPE_AUDIO_AAC,
          AUDIO_SAMPLE_RATE,
          1,
        ).apply {
          setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
          setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
          setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        audioCodec.configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audioCodec.start()
      }

      val vBufInfo = MediaCodec.BufferInfo()
      val aBufInfo = MediaCodec.BufferInfo()
      var videoEosDone = false
      var audioEosDone = !hasAudioTrack
      var scratchI420: ByteArray? = null
      var lastQueuedVideoPtsUs = -1L
      var videoSamplesWritten = 0
      var audioSamplesWritten = 0
      var muxerStopped = false

      var pendingVideoFormat: MediaFormat? = null
      var pendingAudioFormat: MediaFormat? = null

      data class BufferedSample(
        val bytes: ByteArray,
        val size: Int,
        val ptsUs: Long,
        val flags: Int,
      )
      val queuedVideoSamples = mutableListOf<BufferedSample>()
      val queuedAudioSamples = mutableListOf<BufferedSample>()

      fun flushBufferedSamplesIfReady(forceDropEmptyAudio: Boolean = false) {
        if (!muxerStarted) {
          val vFmt = pendingVideoFormat
          val hasVideoSample = queuedVideoSamples.isNotEmpty()
          val aFmt = pendingAudioFormat
          val audioReadyOrSkipped = !hasAudioTrack ||
            (aFmt != null && queuedAudioSamples.isNotEmpty()) ||
            (forceDropEmptyAudio && (aFmt == null || queuedAudioSamples.isEmpty()))

          if (vFmt != null && hasVideoSample && audioReadyOrSkipped) {
            videoTrackIndex = muxer.addTrack(vFmt)
            if (hasAudioTrack && aFmt != null && queuedAudioSamples.isNotEmpty()) {
              audioTrackIndex = muxer.addTrack(aFmt)
            }
            muxer.start()
            muxerStarted = true

            val tmpInfo = MediaCodec.BufferInfo()
            for (s in queuedVideoSamples) {
              tmpInfo.set(0, s.size, s.ptsUs, s.flags)
              muxer.writeSampleData(videoTrackIndex, ByteBuffer.wrap(s.bytes), tmpInfo)
              videoSamplesWritten++
            }
            queuedVideoSamples.clear()

            if (audioTrackIndex >= 0) {
              for (s in queuedAudioSamples) {
                tmpInfo.set(0, s.size, s.ptsUs, s.flags)
                muxer.writeSampleData(audioTrackIndex, ByteBuffer.wrap(s.bytes), tmpInfo)
                audioSamplesWritten++
              }
            }
            queuedAudioSamples.clear()
          }
        }
      }

      fun drainVideoStep(waitForEos: Boolean) {
        val deadlineMs = System.currentTimeMillis() + if (waitForEos) 2500L else 8L
        while (!videoEosDone) {
          val outIdx = videoCodec.dequeueOutputBuffer(vBufInfo, if (waitForEos) 10_000L else 0L)
          when {
            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
              if (pendingVideoFormat == null) {
                pendingVideoFormat = videoCodec.outputFormat
                videoFormatReady = true
                flushBufferedSamplesIfReady()
              }
            }
            outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
              if (!waitForEos || System.currentTimeMillis() > deadlineMs) break
            }
            outIdx >= 0 -> {
              val outBuf = videoCodec.getOutputBuffer(outIdx)
              val isConfig = (vBufInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
              if (outBuf != null && vBufInfo.size > 0 && !isConfig) {
                outBuf.position(vBufInfo.offset)
                outBuf.limit(vBufInfo.offset + vBufInfo.size)
                if (muxerStarted && videoTrackIndex >= 0) {
                  muxer.writeSampleData(videoTrackIndex, outBuf, vBufInfo)
                  videoSamplesWritten++
                } else {
                  val copy = ByteArray(vBufInfo.size)
                  outBuf.get(copy)
                  queuedVideoSamples += BufferedSample(
                    bytes = copy,
                    size = vBufInfo.size,
                    ptsUs = vBufInfo.presentationTimeUs,
                    flags = vBufInfo.flags,
                  )
                  flushBufferedSamplesIfReady()
                }
              }
              val eos = (vBufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
              videoCodec.releaseOutputBuffer(outIdx, false)
              if (eos) {
                videoEosDone = true
                break
              }
            }
          }
        }
      }

      fun drainAudioStep(waitForEos: Boolean) {
        val ac = audioCodec ?: return
        val deadlineMs = System.currentTimeMillis() + if (waitForEos) 1500L else 5L
        while (!audioEosDone) {
          val outIdx = ac.dequeueOutputBuffer(aBufInfo, if (waitForEos) 10_000L else 0L)
          when {
            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
              if (pendingAudioFormat == null) {
                pendingAudioFormat = ac.outputFormat
                audioFormatReady = true
                flushBufferedSamplesIfReady()
              }
            }
            outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
              if (!waitForEos || System.currentTimeMillis() > deadlineMs) break
            }
            outIdx >= 0 -> {
              val outBuf = ac.getOutputBuffer(outIdx)
              val isConfig = (aBufInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
              if (outBuf != null && aBufInfo.size > 0 && !isConfig) {
                outBuf.position(aBufInfo.offset)
                outBuf.limit(aBufInfo.offset + aBufInfo.size)
                if (muxerStarted && audioTrackIndex >= 0) {
                  muxer.writeSampleData(audioTrackIndex, outBuf, aBufInfo)
                  audioSamplesWritten++
                } else if (!muxerStarted) {
                  val copy = ByteArray(aBufInfo.size)
                  outBuf.get(copy)
                  queuedAudioSamples += BufferedSample(
                    bytes = copy,
                    size = aBufInfo.size,
                    ptsUs = aBufInfo.presentationTimeUs,
                    flags = aBufInfo.flags,
                  )
                  flushBufferedSamplesIfReady()
                }
              }
              val eos = (aBufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
              ac.releaseOutputBuffer(outIdx, false)
              if (eos) {
                audioEosDone = true
                break
              }
            }
          }
        }
      }

      fun dequeueInputWithRetry(codec: MediaCodec, timeoutTotalMs: Long = 500L): Int {
        val endMs = System.currentTimeMillis() + timeoutTotalMs
        while (System.currentTimeMillis() < endMs) {
          val idx = codec.dequeueInputBuffer(10_000L)
          if (idx >= 0) return idx
          drainVideoStep(false)
          drainAudioStep(false)
        }
        return -1
      }

      // Pipeline LUT + Gyro crop preparation concurrently on Dispatchers.Default with MediaCodec feeding.
      // Never mutates pooled source frame buffers so duplicate holds & concurrent pool refills stay clean.
      val frameByteSize = width * height * 3 / 2
      val needsProcessing = (lutData != null && lutIntensityPercent > 0) ||
        stabilizeClip ||
        sharpnessLevel == SharpnessLevel.SHARP
      if (needsProcessing) {
        coroutineScope {
          val preparedChannel = Channel<PreparedEncodeFrame>(capacity = 3)
          val recycleChannel = Channel<ByteArray>(capacity = 5)
          repeat(4) { recycleChannel.trySend(ByteArray(frameByteSize)) }

          val producerJob = launch(Dispatchers.Default) {
            try {
              var prevSourceIdx = -1
              var cachedProcessed: ByteArray? = null
              for (slot in cfrResult.slots) {
                val srcFrame = validFrames[slot.sourceIndex]
                val staging = recycleChannel.receive()
                if (slot.sourceIndex == prevSourceIdx && cachedProcessed != null) {
                  System.arraycopy(cachedProcessed!!, 0, staging, 0, frameByteSize)
                } else {
                  if (stabilizeClip) {
                    val win = LiveClipGyroStabilizer.computeStabilizationWindow(
                      width = width,
                      height = height,
                      gyroSamples = gyroSamples,
                      frameTimestampNs = srcFrame.timestampNs,
                    )
                    LiveClipGyroStabilizer.cropAndScaleNv12(
                      srcNv12 = srcFrame.nv12Bytes,
                      width = width,
                      height = height,
                      window = win,
                      dstOut = staging,
                    )
                  } else {
                    System.arraycopy(srcFrame.nv12Bytes, 0, staging, 0, frameByteSize)
                  }
                  if (lutData != null && lutIntensityPercent > 0) {
                    LutProcessor.applyToNv12InPlace(
                      nv12 = staging,
                      width = width,
                      height = height,
                      lut = lutData,
                      intensityPercent = lutIntensityPercent,
                    )
                  }
                  if (sharpnessLevel == SharpnessLevel.SHARP) {
                    StillImageProcessor.sharpenNv12LumaInPlace(
                      nv12 = staging,
                      width = width,
                      height = height,
                      level = sharpnessLevel,
                    )
                  }
                  prevSourceIdx = slot.sourceIndex
                  val copyCache = cachedProcessed ?: ByteArray(frameByteSize).also { cachedProcessed = it }
                  System.arraycopy(staging, 0, copyCache, 0, frameByteSize)
                }
                preparedChannel.send(PreparedEncodeFrame(staging, slot.ptsUs))
              }
            } finally {
              preparedChannel.close()
            }
          }

          for (prepared in preparedChannel) {
            try {
              val inIdx = dequeueInputWithRetry(videoCodec)
              if (inIdx < 0) continue

              val ptsUs = if (prepared.ptsUs <= lastQueuedVideoPtsUs) lastQueuedVideoPtsUs + 1L else prepared.ptsUs
              lastQueuedVideoPtsUs = ptsUs

              var payloadSize = prepared.nv12Bytes.size
              val wroteViaImage = if (selection.useGetInputImage) {
                val codecImage = runCatching { videoCodec.getInputImage(inIdx) }.getOrNull()
                codecImage != null && YuvUtils.writeTightNv12ToCodecImage(prepared.nv12Bytes, width, height, codecImage)
              } else false

              if (!wroteViaImage) {
                val inputBuf: ByteBuffer? = videoCodec.getInputBuffer(inIdx)
                inputBuf?.clear()
                val bytesToWrite = if (selection.colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
                  YuvUtils.convertNv12ToI420(prepared.nv12Bytes, width, height, scratchI420).also { scratchI420 = it }
                } else {
                  prepared.nv12Bytes
                }
                payloadSize = min(bytesToWrite.size, inputBuf?.remaining() ?: bytesToWrite.size)
                inputBuf?.put(bytesToWrite, 0, payloadSize)
              }

              videoCodec.queueInputBuffer(inIdx, 0, payloadSize, ptsUs, 0)
              drainVideoStep(false)
            } finally {
              recycleChannel.trySend(prepared.nv12Bytes)
            }
          }
          producerJob.join()
        }
      } else {
        for (slot in cfrResult.slots) {
          val frame = validFrames[slot.sourceIndex]
          val inIdx = dequeueInputWithRetry(videoCodec)
          if (inIdx < 0) continue

          val ptsUs = if (slot.ptsUs <= lastQueuedVideoPtsUs) lastQueuedVideoPtsUs + 1L else slot.ptsUs
          lastQueuedVideoPtsUs = ptsUs

          var payloadSize = frame.nv12Bytes.size
          val wroteViaImage = if (selection.useGetInputImage) {
            val codecImage = runCatching { videoCodec.getInputImage(inIdx) }.getOrNull()
            codecImage != null && YuvUtils.writeTightNv12ToCodecImage(frame.nv12Bytes, width, height, codecImage)
          } else false

          if (!wroteViaImage) {
            val inputBuf: ByteBuffer? = videoCodec.getInputBuffer(inIdx)
            inputBuf?.clear()
            val bytesToWrite = if (selection.colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
              YuvUtils.convertNv12ToI420(frame.nv12Bytes, width, height, scratchI420).also { scratchI420 = it }
            } else {
              frame.nv12Bytes
            }
            payloadSize = min(bytesToWrite.size, inputBuf?.remaining() ?: bytesToWrite.size)
            inputBuf?.put(bytesToWrite, 0, payloadSize)
          }

          videoCodec.queueInputBuffer(inIdx, 0, payloadSize, ptsUs, 0)
          drainVideoStep(false)
        }
      }

      // Feed audio chunks aligned to first video frame timestamp when available
      if (hasAudioTrack && audioCodec != null) {
        val audioBaseNs = audioChunks.first().timestampNs
        var lastAudioPtsUs = -1L
        for (chunk in audioChunks) {
          val aInIdx = dequeueInputWithRetry(audioCodec, 200L)
          if (aInIdx < 0) continue
          val inBuf = audioCodec.getInputBuffer(aInIdx) ?: continue
          inBuf.clear()
          val len = min(chunk.pcmBytes.size, inBuf.remaining())
          inBuf.put(chunk.pcmBytes, 0, len)
          val rawPts = ((chunk.timestampNs - audioBaseNs) / 1000L).coerceAtLeast(0L)
          val pts = if (rawPts <= lastAudioPtsUs) lastAudioPtsUs + 1L else rawPts
          lastAudioPtsUs = pts
          audioCodec.queueInputBuffer(aInIdx, 0, len, pts, 0)
          drainAudioStep(false)
        }
        val aEosIdx = dequeueInputWithRetry(audioCodec, 300L)
        if (aEosIdx >= 0) {
          audioCodec.queueInputBuffer(
            aEosIdx,
            0,
            0,
            lastAudioPtsUs.coerceAtLeast(0L),
            MediaCodec.BUFFER_FLAG_END_OF_STREAM,
          )
        }
      }

      // Queue video EOS and drain until EOS flag received
      val vEosIdx = dequeueInputWithRetry(videoCodec, 600L)
      if (vEosIdx >= 0) {
        videoCodec.queueInputBuffer(
          vEosIdx,
          0,
          0,
          (lastQueuedVideoPtsUs + CfrFrameResampler.DEFAULT_FRAME_DURATION_US).coerceAtLeast(0L),
          MediaCodec.BUFFER_FLAG_END_OF_STREAM,
        )
      }

      drainVideoStep(waitForEos = true)
      if (hasAudioTrack) drainAudioStep(waitForEos = true)
      flushBufferedSamplesIfReady(forceDropEmptyAudio = true)

      val allTracksWritten = muxerStarted &&
        videoSamplesWritten > 0 &&
        (audioTrackIndex < 0 || audioSamplesWritten > 0)

      if (allTracksWritten) {
        muxer.stop()
        muxerStarted = true
        muxerStopped = true
      }

      val durationMs = ((lastQueuedVideoPtsUs.coerceAtLeast(0L)) / 1000L)
      val presentationTimestampUs = cfrResult.presentationTimestampUs
        .coerceIn(0L, lastQueuedVideoPtsUs.coerceAtLeast(1L))

      if (muxerStopped && outFile.exists() && outFile.length() > 1024L) {
        EncodedLiveClip(
          mp4File = outFile,
          presentationTimestampUs = presentationTimestampUs,
          frameCount = cfrResult.slots.size,
          durationMs = durationMs,
        )
      } else {
        outFile.delete()
        null
      }
    } catch (_: Throwable) {
      outFile.delete()
      null
    } finally {
      runCatching { videoCodec?.stop() }
      runCatching { videoCodec?.release() }
      runCatching { audioCodec?.stop() }
      runCatching { audioCodec?.release() }
      runCatching { muxer?.release() }
    }
  }

  private fun selectAvcEncoder(): EncoderSelection? {
    val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
    val candidates = mutableListOf<Pair<Boolean, EncoderSelection>>()
    for (info in list.codecInfos) {
      if (!info.isEncoder) continue
      if (!info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }) continue
      val caps = runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull() ?: continue
      val formats = caps.colorFormats
      val hasFlexible = formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
      val hasSemiPlanar = formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)
      val hasPlanar = formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar)

      val chosenFormat = when {
        hasFlexible -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        hasSemiPlanar -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
        hasPlanar -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
        else -> continue
      }
      val supportsHigh = caps.profileLevels.any {
        it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
      }
      val supportsVbr = runCatching {
        caps.encoderCapabilities?.isBitrateModeSupported(
          MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR,
        ) == true
      }.getOrDefault(false)
      val isSoftware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        info.isSoftwareOnly
      } else {
        info.name.startsWith("OMX.google.", ignoreCase = true) ||
          info.name.startsWith("c2.android.", ignoreCase = true)
      }
      candidates += (isSoftware to EncoderSelection(
        codecName = info.name,
        colorFormat = chosenFormat,
        useGetInputImage = hasFlexible,
        supportsHighProfile = supportsHigh,
        supportsVbrMode = supportsVbr,
      ))
    }
    return candidates.sortedBy { it.first }.firstOrNull()?.second
  }

  private fun hasRecordAudioPermission(): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
      PackageManager.PERMISSION_GRANTED

  private fun startAudioRingIfNeeded() {
    if (audioJob?.isActive == true || !hasRecordAudioPermission()) return
    audioJob = scope.launch(Dispatchers.IO) {
      val minBuf = AudioRecord.getMinBufferSize(AUDIO_SAMPLE_RATE, AUDIO_CHANNEL_CONFIG, AUDIO_ENCODING)
      if (minBuf <= 0) return@launch
      val recorder = runCatching {
        AudioRecord(
          MediaRecorder.AudioSource.CAMCORDER,
          AUDIO_SAMPLE_RATE,
          AUDIO_CHANNEL_CONFIG,
          AUDIO_ENCODING,
          minBuf * 2,
        )
      }.getOrNull() ?: return@launch

      try {
        if (recorder.state != AudioRecord.STATE_INITIALIZED) return@launch
        recorder.startRecording()
        val buf = ByteArray(2048)
        while (enabled && audioEnabled) {
          val read = recorder.read(buf, 0, buf.size)
          if (read > 0) {
            val copy = buf.copyOf(read)
            val ts = System.nanoTime()
            synchronized(audioLock) {
              if (_captureState.value == LiveCaptureState.POST_ROLL) {
                if (postAudioChunks.size < 180) postAudioChunks.add(AudioChunk(copy, ts))
              } else {
                preAudioChunks.addLast(AudioChunk(copy, ts))
                val cutoff = ts - PRE_ROLL_NS
                while (preAudioChunks.isNotEmpty() && (preAudioChunks.size > 120 || preAudioChunks.first().timestampNs < cutoff)) {
                  preAudioChunks.removeFirst()
                }
              }
            }
          }
        }
      } catch (_: Throwable) {
      } finally {
        runCatching { recorder.stop() }
        runCatching { recorder.release() }
      }
    }
  }

  private fun stopAudioRing() {
    audioJob?.cancel()
    audioJob = null
    synchronized(audioLock) {
      preAudioChunks.clear()
      postAudioChunks.clear()
    }
  }
}
