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
import com.example.lut.LutData
import com.example.lut.LutProcessor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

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
 * Maintains a memory-bounded, buffer-pooled YUV NV12 ring buffer (~1.5s pre-shutter + ~1.5s post-shutter)
 * using sensor timestamps, optional AAC audio track, and encodes clean H.264 MP4 clips for Motion Photo.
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
  )

  companion object {
    private const val PRE_ROLL_NS = 1_500_000_000L
    private const val POST_ROLL_NS = 1_500_000_000L
    private const val MIN_FRAME_INTERVAL_NS = 30_000_000L // ~30fps cap (33.3ms nominal)
    private const val HIGH_RAM_BUDGET_BYTES = 64L * 1024L * 1024L
    private const val LOW_RAM_BUDGET_BYTES = 28L * 1024L * 1024L
    private const val AUDIO_SAMPLE_RATE = 44_100
    private const val AUDIO_CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
    private const val AUDIO_ENCODING = AudioFormat.ENCODING_PCM_16BIT
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val lock = Any()
  private val preBuffer = ArrayDeque<BufferedYuvFrame>(48)
  private val postBuffer = mutableListOf<BufferedYuvFrame>()
  private val freeBufferPool = ArrayDeque<ByteArray>(52)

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
  private var lastSampledSensorNs = 0L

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
      lastSampledSensorNs = 0L
    }
    _captureState.value = if (enabled) LiveCaptureState.PRE_ROLL else LiveCaptureState.IDLE
    _isCapturingLive.value = false
  }

  private fun clearPreBufferOnly() {
    synchronized(lock) {
      while (preBuffer.isNotEmpty()) {
        returnBufferToPoolLocked(preBuffer.removeFirst().nv12Bytes)
      }
      lastSampledSensorNs = 0L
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
   */
  fun offerFrame(image: ImageProxy) {
    if (!enabled) return
    val state = _captureState.value
    if (state == LiveCaptureState.ENCODING || state == LiveCaptureState.SAVING) return

    val sensorTs = image.imageInfo.timestamp.takeIf { it > 0L } ?: System.nanoTime()
    lastKnownSensorNs = sensorTs
    lastKnownWallMonoNs = System.nanoTime()

    if (lastSampledSensorNs > 0L && sensorTs > lastSampledSensorNs &&
      (sensorTs - lastSampledSensorNs) < MIN_FRAME_INTERVAL_NS
    ) {
      return
    }
    lastSampledSensorNs = sensorTs

    val isLowRam = activityManager?.isLowRamDevice == true
    val maxLongEdge = if (isLowRam) 1280 else 1920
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
      ensurePoolGeometryLocked(dstW, dstH, isLowRam)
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
      // Clone or detach frames into snapshot so pool refills independently later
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
   * Awaits ~1.5s post-shutter frames (in parallel with still takePicture) and encodes MP4 on Dispatchers.Default.
   * Applies [lutData] at [lutIntensityPercent] consistently to every frame before H.264 encoding
   * because ImageAnalysis does not pass through CameraEffect.
   */
  suspend fun awaitPostRollAndEncode(
    session: ActiveCaptureSession,
    lutData: LutData? = null,
    lutIntensityPercent: Int = 100,
  ): EncodedLiveClip? {
    return try {
      // Wait up to 1.65s wall-time or until sensor-timestamp post-roll reaches 1.5s
      val timeoutJob = scope.launch {
        delay(1650L)
        session.postDone.complete(Unit)
      }
      session.postDone.await()
      timeoutJob.cancel()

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

      try {
        withContext(Dispatchers.Default) {
          encodeFramesToMp4(
            frames = allFrames,
            shutterTimestampNs = session.shutterTimestampNs,
            audioChunks = if (audioEnabled) allAudio else emptyList(),
            lutData = lutData,
            lutIntensityPercent = lutIntensityPercent,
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
    if (buf.size == expected && freeBufferPool.size < dynamicMaxFrames + 8) {
      freeBufferPool.addLast(buf)
    }
  }

  private fun encodeFramesToMp4(
    frames: List<BufferedYuvFrame>,
    shutterTimestampNs: Long,
    audioChunks: List<AudioChunk>,
    lutData: LutData?,
    lutIntensityPercent: Int,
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
        kotlin.math.abs(fRatio - targetRatio) <= 0.015f
    }
    if (validFrames.size < 4) return null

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
    var videoFormatReady = false
    var audioFormatReady = !hasAudioTrack

    val baseTimestampNs = validFrames.first().timestampNs
    val bitrate = if (maxOf(width, height) >= 1600) 9_000_000 else 6_500_000

    return try {
      val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_WIDTH, width)
        setInteger(MediaFormat.KEY_HEIGHT, height)
        setInteger(MediaFormat.KEY_COLOR_FORMAT, selection.colorFormat)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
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

      // Feed video frames with true sensor-derived monotonic PTS (microseconds)
      for (frame in validFrames) {
        if (lutData != null && lutIntensityPercent > 0) {
          LutProcessor.applyToNv12InPlace(
            nv12 = frame.nv12Bytes,
            width = width,
            height = height,
            lut = lutData,
            intensityPercent = lutIntensityPercent,
          )
        }
        val inIdx = dequeueInputWithRetry(videoCodec)
        if (inIdx < 0) continue

        val rawPtsUs = ((frame.timestampNs - baseTimestampNs) / 1000L).coerceAtLeast(0L)
        val ptsUs = if (rawPtsUs <= lastQueuedVideoPtsUs) lastQueuedVideoPtsUs + 1L else rawPtsUs
        lastQueuedVideoPtsUs = ptsUs

        var payloadSize = frame.nv12Bytes.size
        val wroteViaImage = if (selection.useGetInputImage) {
          val codecImage = runCatching { videoCodec.getInputImage(inIdx) }.getOrNull()
          if (codecImage != null) {
            YuvUtils.writeTightNv12ToCodecImage(frame.nv12Bytes, width, height, codecImage)
          } else {
            false
          }
        } else {
          false
        }

        if (!wroteViaImage) {
          val inputBuf: ByteBuffer? = videoCodec.getInputBuffer(inIdx)
          inputBuf?.clear()
          val bytesToWrite = if (selection.colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
            YuvUtils.convertNv12ToI420(frame.nv12Bytes, width, height, scratchI420).also {
              scratchI420 = it
            }
          } else {
            frame.nv12Bytes
          }
          payloadSize = min(bytesToWrite.size, inputBuf?.remaining() ?: bytesToWrite.size)
          inputBuf?.put(bytesToWrite, 0, payloadSize)
        }

        videoCodec.queueInputBuffer(inIdx, 0, payloadSize, ptsUs, 0)
        drainVideoStep(false)
      }

      // Feed audio chunks if enabled & available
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
          (lastQueuedVideoPtsUs + 33_333L).coerceAtLeast(0L),
          MediaCodec.BUFFER_FLAG_END_OF_STREAM,
        )
      }

      drainVideoStep(waitForEos = true)
      if (hasAudioTrack) drainAudioStep(waitForEos = true)
      // If audio track produced 0 samples while video samples exist, still flush video cleanly without empty audio track
      flushBufferedSamplesIfReady(forceDropEmptyAudio = true)

      val allTracksWritten = muxerStarted &&
        videoSamplesWritten > 0 &&
        (audioTrackIndex < 0 || audioSamplesWritten > 0)

      if (allTracksWritten) {
        muxer.stop()
        muxerStopped = true
      }

      val durationMs = ((lastQueuedVideoPtsUs.coerceAtLeast(0L)) / 1000L)
      val presentationTimestampUs = ((shutterTimestampNs - baseTimestampNs) / 1000L)
        .coerceIn(0L, lastQueuedVideoPtsUs.coerceAtLeast(1L))

      if (muxerStopped && outFile.exists() && outFile.length() > 1024L) {
        EncodedLiveClip(
          mp4File = outFile,
          presentationTimestampUs = presentationTimestampUs,
          frameCount = validFrames.size,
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
      // Never call muxer.stop() if no samples were written (avoids E/MPEG4Writer: Stop() called but track is not started or stopped)
      if (muxerStarted) {
        runCatching { muxer?.release() }
      } else {
        runCatching { muxer?.release() }
      }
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
