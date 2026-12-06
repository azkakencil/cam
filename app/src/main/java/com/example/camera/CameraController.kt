package com.example.camera

import android.Manifest
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Range
import android.util.Rational
import android.util.Size
import android.view.Surface
import android.view.animation.PathInterpolator
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.ExperimentalSessionConfig
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.ExperimentalHighSpeedVideo
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.HighSpeedVideoSessionConfig
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import com.example.lut.LutData
import com.example.lut.LutProcessor
import com.example.lut.LutRepository
import com.example.lut.LutSurfaceProcessor
import com.example.media.LivePhotoEngine
import com.example.media.LosslessStillSaver
import com.example.media.MediaRepository
import com.example.media.WatermarkRenderConfig
import com.example.settings.AspectRatioOption
import com.example.settings.CameraMode
import com.example.settings.EisMode
import com.example.settings.FlashModeOption
import com.example.settings.PhotoFormat
import com.example.settings.SmoothSettingsState
import com.example.settings.VideoResolutionOption
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

data class ProControlsState(
  val enabled: Boolean = false,
  val manualIso: Int? = null,
  val manualExposureNs: Long? = null,
  val manualWbMode: Int = CameraMetadata.CONTROL_AWB_MODE_AUTO,
  val manualFocusNorm: Float? = null, // 0f = infinity, 1f = macro
  val evIndex: Int = 0,
  val rawDngEnabled: Boolean = false,
)

enum class LutPreviewMode {
  GLES_CAMERA_EFFECT,
  AGSL_FALLBACK,
  CPU_APPROX_FALLBACK,
}

@Singleton
@OptIn(
  ExperimentalHighSpeedVideo::class,
  ExperimentalSessionConfig::class,
)
class CameraController @Inject constructor(
  @ApplicationContext private val context: Context,
  private val preloader: CameraProviderPreloader,
  private val capabilitiesInspector: CameraCapabilitiesInspector,
  private val livePhotoEngine: LivePhotoEngine,
  private val portraitProcessor: PortraitProcessor,
  private val panoStitcher: PanoStitcher,
  private val mediaRepository: MediaRepository,
  private val lutRepository: LutRepository,
  private val motionAnalyzer: MotionAnalyzer,
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val analysisExecutor = Executors.newSingleThreadExecutor { r ->
    Thread(r, "SoftCamAnalysis").apply { priority = Thread.MIN_PRIORITY + 1 }
  }
  private val captureExecutor = Executors.newSingleThreadExecutor { r ->
    Thread(r, "SoftCamCapture")
  }
  private val captureMutex = Mutex()

  private var cameraProvider: ProcessCameraProvider? = null
  private var extensionsManager: ExtensionsManager? = null
  private var activeCamera: Camera? = null
  private var previewUseCase: Preview? = null
  private var imageCaptureUseCase: ImageCapture? = null
  private var videoCaptureUseCase: VideoCapture<Recorder>? = null
  private var imageAnalysisUseCase: ImageAnalysis? = null
  private var activeRecording: Recording? = null

  private var previewViewRef: PreviewView? = null
  private var lifecycleOwnerRef: LifecycleOwner? = null

  private var zoomAnimator: ValueAnimator? = null
  private val zoomInterpolator = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
  private var lastSentCameraZoom: Float = -1f
  private var evAnimJob: Job? = null
  private var focusAnimJob: Job? = null

  private val _capabilities = MutableStateFlow(CameraHardwareCapabilities())
  val capabilities: StateFlow<CameraHardwareCapabilities> = _capabilities.asStateFlow()

  private val _currentZoom = MutableStateFlow(1.0f)
  val currentZoom: StateFlow<Float> = _currentZoom.asStateFlow()

  private val _macroActive = MutableStateFlow(false)
  val macroActive: StateFlow<Boolean> = _macroActive.asStateFlow()

  private val _histogramBins = MutableStateFlow(List(32) { 0f })
  val histogramBins: StateFlow<List<Float>> = _histogramBins.asStateFlow()

  private val _cameraError = MutableStateFlow<String?>(null)
  val cameraError: StateFlow<String?> = _cameraError.asStateFlow()

  private val _isRecording = MutableStateFlow(false)
  val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

  private val _recordingDurationMs = MutableStateFlow(0L)
  val recordingDurationMs: StateFlow<Long> = _recordingDurationMs.asStateFlow()

  private val _livePreviewThumbnail = MutableStateFlow<Bitmap?>(null)
  val livePreviewThumbnail: StateFlow<Bitmap?> = _livePreviewThumbnail.asStateFlow()

  private val _holdStillHint = MutableStateFlow(false)
  val holdStillHint: StateFlow<Boolean> = _holdStillHint.asStateFlow()

  private val _isScreenFlashActive = MutableStateFlow(false)
  val isScreenFlashActive: StateFlow<Boolean> = _isScreenFlashActive.asStateFlow()

  private val _lutPreviewMode = MutableStateFlow(LutPreviewMode.GLES_CAMERA_EFFECT)
  val lutPreviewMode: StateFlow<LutPreviewMode> = _lutPreviewMode.asStateFlow()

  private val _videoLutNotice = MutableStateFlow<String?>(null)
  val videoLutNotice: StateFlow<String?> = _videoLutNotice.asStateFlow()

  private val _stabilizationPlan = MutableStateFlow(
    StabilizationPlan(
      kind = StabilizationKind.NONE,
      usePreviewStabilization = false,
      useVideoStabilization = false,
      useOis = false,
      useSoftwareGyroCrop = false,
      resolvedResolution = VideoResolutionOption.FHD_1080P,
      resolvedFps = 30,
      targetVideoBitrateBps = 18_000_000,
      pillLabel = null,
    ),
  )
  val stabilizationPlan: StateFlow<StabilizationPlan> = _stabilizationPlan.asStateFlow()

  private val _activeExtensionBadge = MutableStateFlow<String?>(null)
  val activeExtensionBadge: StateFlow<String?> = _activeExtensionBadge.asStateFlow()

  private val _isNightCaptureActive = MutableStateFlow(false)
  val isNightCaptureActive: StateFlow<Boolean> = _isNightCaptureActive.asStateFlow()

  private val _isSteadyWaitActive = MutableStateFlow(false)
  val isSteadyWaitActive: StateFlow<Boolean> = _isSteadyWaitActive.asStateFlow()

  private val _qualityNotice = MutableStateFlow<String?>(null)
  val qualityNotice: StateFlow<String?> = _qualityNotice.asStateFlow()

  private var lutSurfaceProcessor: LutSurfaceProcessor? = null
  private var softwareStabProcessor: SoftwareStabProcessor? = null
  private var softwareStabDisabledByPerf = false
  private var activeLutData: LutData? = null
  private var activeLutIntensity: Int = 100
  private var compareOriginalActive: Boolean = false
  private var effectAppliedToImageCapture: Boolean = false
  private var effectAppliedToVideoCapture: Boolean = false
  private var notifiedVideoLutDisabledOnce: Boolean = false
  private var cachedVideoQualitiesByCam = mutableMapOf<String, Pair<Int, List<Quality>>>()
  private val bindMutex = Mutex()

  @Volatile
  private var latestAfState: Int = CaptureResult.CONTROL_AF_STATE_INACTIVE

  @Volatile
  private var isLowLightScene: Boolean = false

  @Volatile
  private var isHighContrastScene: Boolean = false

  private var lastAutoRebindMs: Long = 0L

  init {
    scope.launch {
      motionAnalyzer.stats
        .map { it.level }
        .distinctUntilChanged()
        .collect { newLevel ->
          if (!hasBoundOnce || _isRecording.value) return@collect
          val isVideo = lastBoundMode == CameraMode.VIDEO || lastBoundMode == CameraMode.CINEMATIC
          if (!isVideo || lastBoundSettings.eisMode != EisMode.AUTO) return@collect
          val now = System.currentTimeMillis()
          if (now - lastAutoRebindMs < 1500L) return@collect

          val currentPlan = _stabilizationPlan.value
          val probePreview = computeStabilizationPlan(
            mode = lastBoundMode,
            settings = lastBoundSettings,
            baseCaps = _capabilities.value,
            motionLevel = newLevel,
            availableQualities = cachedVideoQualitiesByCam.values.firstOrNull()?.second ?: listOf(Quality.FHD, Quality.HD),
            wantsLutEffect = activeLutData != null,
          )
          if (probePreview.kind != currentPlan.kind) {
            val lo = lifecycleOwnerRef
            val pv = previewViewRef
            if (lo != null && pv != null) {
              lastAutoRebindMs = now
              bindCamera(
                lifecycleOwner = lo,
                previewView = pv,
                lensFacing = currentLensFacing,
                mode = lastBoundMode,
                settings = lastBoundSettings,
                flashMode = lastBoundFlash,
                proControls = lastBoundPro,
                forcePhysicalUltraWide = usingPhysicalUltraWide,
              )
            }
          }
        }
    }
  }

  private val screenFlashHandler = object : ImageCapture.ScreenFlash {
    override fun apply(
      expirationTimeMillis: Long,
      screenFlashListener: ImageCapture.ScreenFlashListener,
    ) {
      scope.launch {
        _isScreenFlashActive.value = true
        delay(120L)
        screenFlashListener.onCompleted()
      }
    }

    override fun clear() {
      _isScreenFlashActive.value = false
    }
  }

  private var currentLensFacing = CameraSelector.LENS_FACING_BACK
  private var hasBoundOnce = false
  private var usingPhysicalUltraWide = false
  private var lastHistogramSampleMs = 0L
  private var lastFocusDiopters = 0f
  private var lastAspectRatio: AspectRatioOption? = null
  private var lastBoundMode: CameraMode = CameraMode.FOTO
  private var lastBoundSettings: SmoothSettingsState = SmoothSettingsState()
  private var lastBoundFlash: FlashModeOption = FlashModeOption.AUTO
  private var lastBoundPro: ProControlsState = ProControlsState()

  fun clearError() {
    _cameraError.value = null
  }

  fun clearVideoLutNotice() {
    _videoLutNotice.value = null
  }

  fun clearQualityNotice() {
    _qualityNotice.value = null
  }

  fun updateLutRenderState(
    lutData: LutData?,
    intensityPercent: Int,
    compareOriginal: Boolean,
  ) {
    val prevWantsEffect = activeLutData != null
    activeLutData = lutData
    activeLutIntensity = intensityPercent
    compareOriginalActive = compareOriginal
    val nowWantsEffect = lutData != null
    lastBoundSettings = lastBoundSettings.copy(
      selectedLutId = lutData?.id ?: com.example.lut.LutConstants.IDENTITY_LUT_ID,
      lutIntensity = intensityPercent,
    )
    lutSurfaceProcessor?.updateLutState(lutData, intensityPercent, compareOriginal)

    if (prevWantsEffect != nowWantsEffect && hasBoundOnce) {
      val lo = lifecycleOwnerRef
      val pv = previewViewRef
      if (lo != null && pv != null) {
        scope.launch {
          bindCamera(
            lifecycleOwner = lo,
            previewView = pv,
            lensFacing = currentLensFacing,
            mode = lastBoundMode,
            settings = lastBoundSettings,
            flashMode = lastBoundFlash,
            proControls = lastBoundPro,
            forcePhysicalUltraWide = usingPhysicalUltraWide,
          )
        }
      }
    }
  }

  private var glesEffectUnavailable: Boolean = false

  private fun ensureLutProcessor(): LutSurfaceProcessor {
    val existing = lutSurfaceProcessor
    if (existing != null && existing.isAvailable) return existing
    existing?.release()
    val created = LutSurfaceProcessor {
      scope.launch {
        glesEffectUnavailable = true
        _lutPreviewMode.value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          LutPreviewMode.AGSL_FALLBACK
        } else {
          LutPreviewMode.CPU_APPROX_FALLBACK
        }
        val lo = lifecycleOwnerRef
        val pv = previewViewRef
        if (hasBoundOnce && activeLutData != null && lo != null && pv != null) {
          releaseLutProcessor()
          bindCamera(
            lifecycleOwner = lo,
            previewView = pv,
            lensFacing = currentLensFacing,
            mode = lastBoundMode,
            settings = lastBoundSettings,
            flashMode = lastBoundFlash,
            proControls = lastBoundPro,
            forcePhysicalUltraWide = usingPhysicalUltraWide,
          )
        }
      }
    }
    created.updateLutState(activeLutData, activeLutIntensity, compareOriginalActive)
    lutSurfaceProcessor = created
    return created
  }

  private fun releaseLutProcessor() {
    lutSurfaceProcessor?.release()
    lutSurfaceProcessor = null
  }

  private fun releaseSoftwareStabProcessor() {
    softwareStabProcessor?.release()
    softwareStabProcessor = null
  }

  fun releaseBuffersOnPause() {
    livePhotoEngine.resetBuffersAndState()
    _holdStillHint.value = false
  }

  fun stopRecordingIfActive() {
    val rec = activeRecording ?: return
    runCatching { rec.stop() }
    activeRecording = null
    _isRecording.value = false
    _recordingDurationMs.value = 0L
  }

  fun unbindCamera() {
    zoomAnimator?.cancel()
    zoomAnimator = null
    evAnimJob?.cancel()
    evAnimJob = null
    focusAnimJob?.cancel()
    focusAnimJob = null
    lastSentCameraZoom = -1f
    stopRecordingIfActive()
    releaseBuffersOnPause()
    runCatching { previewUseCase?.surfaceProvider = null }
    runCatching { cameraProvider?.unbindAll() }
    previewUseCase = null
    imageCaptureUseCase = null
    imageAnalysisUseCase = null
    videoCaptureUseCase = null
    activeCamera = null
    effectAppliedToImageCapture = false
    effectAppliedToVideoCapture = false
    releaseLutProcessor()
    releaseSoftwareStabProcessor()
  }

  suspend fun bindCamera(
    lifecycleOwner: LifecycleOwner,
    previewView: PreviewView,
    lensFacing: Int,
    mode: CameraMode,
    settings: SmoothSettingsState,
    flashMode: FlashModeOption,
    proControls: ProControlsState,
    forcePhysicalUltraWide: Boolean = false,
  ) = bindMutex.withLock {
    _cameraError.value = null
    zoomAnimator?.cancel()
    zoomAnimator = null
    lastSentCameraZoom = -1f
    previewViewRef = previewView
    lifecycleOwnerRef = lifecycleOwner
    val facingChanged = hasBoundOnce && currentLensFacing != lensFacing
    hasBoundOnce = true
    currentLensFacing = lensFacing
    if (facingChanged) {
      _currentZoom.value = 1.0f
    }
    usingPhysicalUltraWide = forcePhysicalUltraWide
    lastBoundMode = mode
    lastBoundSettings = settings
    lastBoundFlash = flashMode
    lastBoundPro = proControls

    if (lastAspectRatio != null && lastAspectRatio != settings.aspectRatio) {
      livePhotoEngine.resetBuffersAndState()
    }
    lastAspectRatio = settings.aspectRatio

    try {
      val provider = cameraProvider ?: preloader.awaitProvider().also { cameraProvider = it }
      if (extensionsManager == null) {
        extensionsManager = runCatching {
          awaitExtensionsManager(provider)
        }.getOrNull()
      }

      val baseCaps = capabilitiesInspector.inspectBasicHardware(
        if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
          CameraCharacteristics.LENS_FACING_FRONT
        } else {
          CameraCharacteristics.LENS_FACING_BACK
        },
      )

      val selector = buildCameraSelector(lensFacing, baseCaps, forcePhysicalUltraWide)
      val supportsBokeh = extensionsManager?.isExtensionAvailable(selector, ExtensionMode.BOKEH) == true
      val supportsHdr = extensionsManager?.isExtensionAvailable(selector, ExtensionMode.HDR) == true
      val supportsNight = extensionsManager?.isExtensionAvailable(selector, ExtensionMode.NIGHT) == true
      val supportsAutoExt = extensionsManager?.isExtensionAvailable(selector, ExtensionMode.AUTO) == true

      val extDecision = PhotoQualityConfig.resolveExtensionMode(
        mode = mode,
        settings = settings,
        flashMode = flashMode,
        proEnabled = proControls.enabled,
        forcePhysicalUltraWide = forcePhysicalUltraWide,
        isLowLight = isLowLightScene,
        isHighContrastHdr = isHighContrastScene || settings.hdrEnabled,
        supportsBokeh = supportsBokeh,
        supportsNight = supportsNight,
        supportsHdr = supportsHdr,
        supportsAuto = supportsAutoExt,
      )
      _activeExtensionBadge.value = extDecision.badgeLabel

      val effectiveSelector = if (extDecision.extensionMode != ExtensionMode.NONE) {
        extensionsManager?.getExtensionEnabledCameraSelector(selector, extDecision.extensionMode) ?: selector
      } else {
        selector
      }

      val usingExtension = effectiveSelector !== selector
      val resolvedLut = if (settings.selectedLutId != com.example.lut.LutConstants.IDENTITY_LUT_ID) {
        val cached = activeLutData
        if (cached != null && cached.id == settings.selectedLutId) {
          cached
        } else {
          lutRepository.loadLutData(settings.selectedLutId)
        }
      } else {
        null
      }
      activeLutData = resolvedLut
      val wantsLutEffect = resolvedLut != null

      val processor = if (wantsLutEffect && !usingExtension && !glesEffectUnavailable) {
        ensureLutProcessor()
      } else {
        releaseLutProcessor()
        null
      }
      val canUseGlesEffect = processor != null && processor.isAvailable && !usingExtension && !glesEffectUnavailable

      val needsAgslSurface = wantsLutEffect && !canUseGlesEffect && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
      val desiredImplMode = if (needsAgslSurface) {
        PreviewView.ImplementationMode.COMPATIBLE
      } else {
        PreviewView.ImplementationMode.PERFORMANCE
      }
      if (previewView.implementationMode != desiredImplMode) {
        runCatching { previewUseCase?.surfaceProvider = null }
        runCatching { cameraProvider?.unbindAll() }
        previewView.implementationMode = desiredImplMode
      }

      val displayRotation = previewView.display?.rotation ?: Surface.ROTATION_0
      val aspectRatioInt = when (settings.aspectRatio) {
        AspectRatioOption.RATIO_16_9 -> AspectRatio.RATIO_16_9
        else -> AspectRatio.RATIO_4_3
      }
      val resolutionBuilder = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy(aspectRatioInt, AspectRatioStrategy.FALLBACK_RULE_AUTO))
        .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
      if (settings.maxResolutionEnabled) {
        resolutionBuilder.setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
      }
      val resolutionSelector = resolutionBuilder.build()

      val viewPort = ViewPort.Builder(
        computeViewPortRational(settings.aspectRatio, displayRotation),
        displayRotation,
      ).setScaleType(ViewPort.FILL_CENTER).build()

      val isVideoOrCinematic = mode == CameraMode.VIDEO || mode == CameraMode.CINEMATIC
      val isHighSpeed = isVideoOrCinematic && settings.targetFps >= 120 && baseCaps.supportedHighSpeedFps.isNotEmpty()

      runCatching { previewUseCase?.surfaceProvider = null }
      provider.unbindAll()
      effectAppliedToImageCapture = false
      effectAppliedToVideoCapture = false

      if (isVideoOrCinematic) {
        val probeInfo = runCatching {
          effectiveSelector.filter(provider.availableCameraInfos).firstOrNull()
        }.getOrNull() ?: provider.availableCameraInfos.firstOrNull()
        val probeCamId = probeInfo?.let {
          runCatching { Camera2CameraInfo.from(it).cameraId }.getOrNull()
        }
        val cacheKey = probeCamId ?: "default"
        val (capSource, preferredOrder) = cachedVideoQualitiesByCam[cacheKey] ?: run {
          val hasValidProfiles = capabilitiesInspector.hasHighResCamcorderProfile(probeCamId)
          val initialSource = if (hasValidProfiles) {
            Recorder.VIDEO_CAPABILITIES_SOURCE_CAMCORDER_PROFILE
          } else {
            Recorder.VIDEO_CAPABILITIES_SOURCE_CODEC_CAPABILITIES
          }
          val qualities = if (hasValidProfiles && probeInfo != null) {
            val caps = runCatching { Recorder.getVideoCapabilities(probeInfo, initialSource) }.getOrNull()
            caps?.getSupportedQualities(DynamicRange.SDR).orEmpty()
          } else if (baseCaps.supportsVideoRecording && capabilitiesInspector.hasVideoCodecSupport()) {
            listOf(Quality.FHD, Quality.HD, Quality.SD)
          } else {
            emptyList()
          }
          val ordered = listOf(Quality.UHD, Quality.FHD, Quality.HD, Quality.SD)
            .filter { it in qualities }
            .ifEmpty { qualities }
          val resolved = if (ordered.isNotEmpty()) {
            initialSource to ordered
          } else if (hasValidProfiles && baseCaps.supportsVideoRecording && capabilitiesInspector.hasVideoCodecSupport()) {
            Recorder.VIDEO_CAPABILITIES_SOURCE_CODEC_CAPABILITIES to listOf(Quality.HD, Quality.SD)
          } else {
            initialSource to emptyList()
          }
          if (resolved.second.isNotEmpty()) {
            cachedVideoQualitiesByCam[cacheKey] = resolved
          }
          resolved
        }

        val enrichedProbeCaps = if (probeInfo != null) {
          capabilitiesInspector.enrichWithCameraXInfo(
            base = baseCaps,
            cameraInfo = probeInfo,
            supportsBokehExt = supportsBokeh,
            supportsHdrExt = supportsHdr,
            supportsNightExt = supportsNight,
            supportsAutoExt = supportsAutoExt,
            ultraWideMode = settings.ultraWideMode,
          )
        } else {
          baseCaps
        }

        val plan = computeStabilizationPlan(
          mode = mode,
          settings = settings,
          baseCaps = enrichedProbeCaps,
          motionLevel = motionAnalyzer.stats.value.level,
          availableQualities = preferredOrder,
          wantsLutEffect = wantsLutEffect,
        )
        _stabilizationPlan.value = plan
        plan.switchNotice?.let { _qualityNotice.value = it }

        val previewBuilder = Preview.Builder()
          .setResolutionSelector(resolutionSelector)
          .setTargetRotation(displayRotation)
        if (plan.usePreviewStabilization) {
          runCatching { previewBuilder.setPreviewStabilizationEnabled(true) }
        }
        applyPreviewCamera2Interop(
          builder = previewBuilder,
          baseCaps = enrichedProbeCaps,
          mode = mode,
          settings = settings,
          plan = plan,
          isUltraWideZoom = forcePhysicalUltraWide || _currentZoom.value <= 0.85f,
        )
        val preview = previewBuilder.build().apply {
          surfaceProvider = previewView.surfaceProvider
        }

        // Siapkan fallback GL software stabilizer bila perangkat tidak punya EIS/OIS dan tidak sedang memakai LUT GL
        val swProcessor = if (plan.useSoftwareGyroCrop && !canUseGlesEffect && !softwareStabDisabledByPerf) {
          softwareStabProcessor ?: SoftwareStabProcessor(motionAnalyzer) {
            softwareStabDisabledByPerf = true
            _qualityNotice.value = "Stabilisasi software dinonaktifkan untuk menjaga kelancaran frame"
          }.also { softwareStabProcessor = it }
        } else {
          releaseSoftwareStabProcessor()
          null
        }

        if (preferredOrder.isEmpty()) {
          val analysis = buildAnalysisUseCase(settings, displayRotation)
          val group = buildUseCaseGroupSafely(
            viewPort = viewPort,
            useCases = listOf(preview, analysis),
            processor = if (canUseGlesEffect) processor else null,
            targets = CameraEffect.PREVIEW,
          )
          activeCamera = bindGroupWithEffectFallback(
            provider = provider,
            lifecycleOwner = lifecycleOwner,
            selector = effectiveSelector,
            viewPort = viewPort,
            useCases = listOf(preview, analysis),
            primaryGroup = group,
            canTryEffect = canUseGlesEffect,
            wantsLutEffect = wantsLutEffect,
            processor = processor,
            previewView = previewView,
            preview = preview,
            isVideoMode = true,
          )
          videoCaptureUseCase = null
          imageAnalysisUseCase = analysis
          imageCaptureUseCase = null
          _cameraError.value = "Perangkat/emulator ini tidak menyediakan profil encoder video."
        } else {
          val qualityOrder = StabilizationPlanner.selectQualityOrder(plan.resolvedResolution, preferredOrder)
          val fallbackQuality = if (plan.resolvedFps >= 60 && Quality.HD in qualityOrder) {
            Quality.HD
          } else {
            qualityOrder.last()
          }
          val qualitySelector = QualitySelector.fromOrderedList(
            qualityOrder,
            FallbackStrategy.lowerQualityOrHigherThan(fallbackQuality),
          )

          val recorder = Recorder.Builder()
            .setVideoCapabilitiesSource(capSource)
            .setQualitySelector(qualitySelector)
            .setTargetVideoEncodingBitRate(plan.targetVideoBitrateBps)
            .build()

          val videoBuilder = VideoCapture.Builder(recorder)
            .setTargetRotation(displayRotation)
          if (plan.useVideoStabilization) {
            runCatching { videoBuilder.setVideoStabilizationEnabled(true) }
          }
          if (settings.hdr10VideoEnabled && enrichedProbeCaps.supportsHdr10Video && !wantsLutEffect && swProcessor == null) {
            runCatching { videoBuilder.setDynamicRange(DynamicRange.HLG_10_BIT) }
          }
          if (plan.resolvedFps in listOf(24, 30, 60)) {
            videoBuilder.setTargetFrameRate(Range(plan.resolvedFps, plan.resolvedFps))
          }
          val videoCapture = videoBuilder.build()

          val canCheckHighSpeed = isHighSpeed && probeInfo != null &&
            capabilitiesInspector.hasAnyHighSpeedProfile(probeCamId)
          if (canCheckHighSpeed) {
            val highSpeedCaps = runCatching { Recorder.getHighSpeedVideoCapabilities(probeInfo!!) }.getOrNull()
            val hsQualities = highSpeedCaps?.getSupportedQualities(DynamicRange.SDR)
            if (!hsQualities.isNullOrEmpty()) {
              val hsRecorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(hsQualities.first()))
                .setTargetVideoEncodingBitRate(75_000_000)
                .build()
              val hsVideo = VideoCapture.withOutput(hsRecorder)
              val hsBuilder = HighSpeedVideoSessionConfig.Builder(hsVideo)
                .setPreview(preview)
                .setSlowMotionEnabled(true)
              val fpsRanges = probeInfo!!.getSupportedFrameRateRanges(hsBuilder.build())
              val preferred = fpsRanges.firstOrNull { it.upper >= settings.targetFps } ?: fpsRanges.firstOrNull()
              if (preferred != null) hsBuilder.setFrameRateRange(preferred)
              activeCamera = provider.bindToLifecycle(lifecycleOwner, effectiveSelector, hsBuilder.build())
              videoCaptureUseCase = hsVideo
              effectAppliedToVideoCapture = false
              _lutPreviewMode.value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                LutPreviewMode.AGSL_FALLBACK
              } else {
                LutPreviewMode.CPU_APPROX_FALLBACK
              }
              maybeNotifyVideoLutDisabled()
            } else {
              val analysis = buildAnalysisUseCase(settings, displayRotation)
              val group = buildUseCaseGroupSafely(
                viewPort = viewPort,
                useCases = listOf(preview, videoCapture, analysis),
                processor = if (canUseGlesEffect) processor else null,
                softwareStabProcessor = swProcessor,
                targets = CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE,
              )
              activeCamera = bindGroupWithEffectFallback(
                provider = provider,
                lifecycleOwner = lifecycleOwner,
                selector = effectiveSelector,
                viewPort = viewPort,
                useCases = listOf(preview, videoCapture, analysis),
                primaryGroup = group,
                canTryEffect = canUseGlesEffect,
                wantsLutEffect = wantsLutEffect,
                processor = processor,
                previewView = previewView,
                preview = preview,
                isVideoMode = true,
              )
              videoCaptureUseCase = videoCapture
              imageAnalysisUseCase = analysis
            }
          } else {
            val analysis = buildAnalysisUseCase(settings, displayRotation)
            val group = buildUseCaseGroupSafely(
              viewPort = viewPort,
              useCases = listOf(preview, videoCapture, analysis),
              processor = if (canUseGlesEffect) processor else null,
              softwareStabProcessor = swProcessor,
              targets = CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE,
            )
            activeCamera = bindGroupWithEffectFallback(
              provider = provider,
              lifecycleOwner = lifecycleOwner,
              selector = effectiveSelector,
              viewPort = viewPort,
              useCases = listOf(preview, videoCapture, analysis),
              primaryGroup = group,
              canTryEffect = canUseGlesEffect,
              wantsLutEffect = wantsLutEffect,
              processor = processor,
              previewView = previewView,
              preview = preview,
              isVideoMode = true,
            )
            videoCaptureUseCase = videoCapture
            imageAnalysisUseCase = analysis
          }
          imageCaptureUseCase = null
        }
        previewUseCase = preview
      } else {
        releaseSoftwareStabProcessor()
        val photoPlan = computeStabilizationPlan(
          mode = mode,
          settings = settings,
          baseCaps = baseCaps,
          motionLevel = motionAnalyzer.stats.value.level,
          availableQualities = emptyList(),
          wantsLutEffect = wantsLutEffect,
        )
        _stabilizationPlan.value = photoPlan

        val previewBuilder = Preview.Builder()
          .setResolutionSelector(resolutionSelector)
          .setTargetRotation(displayRotation)
        applyPreviewCamera2Interop(
          builder = previewBuilder,
          baseCaps = baseCaps,
          mode = mode,
          settings = settings,
          plan = photoPlan,
          isUltraWideZoom = forcePhysicalUltraWide || _currentZoom.value <= 0.85f,
        )
        val preview = previewBuilder.build().apply {
          surfaceProvider = previewView.surfaceProvider
        }
        previewUseCase = preview

        val probeInfo = runCatching {
          effectiveSelector.filter(provider.availableCameraInfos).firstOrNull()
        }.getOrNull() ?: provider.availableCameraInfos.firstOrNull()

        val photoCaps = if (probeInfo != null) {
          capabilitiesInspector.enrichWithCameraXInfo(
            base = baseCaps,
            cameraInfo = probeInfo,
            supportsBokehExt = supportsBokeh,
            supportsHdrExt = supportsHdr,
            supportsNightExt = supportsNight,
            supportsAutoExt = supportsAutoExt,
            ultraWideMode = settings.ultraWideMode,
          )
        } else {
          baseCaps
        }

        val effectiveLiveWanted = mode == CameraMode.FOTO && settings.livePhotoEnabled && !usingExtension
        val captureMode = PhotoQualityConfig.resolveCaptureMode(
          mode = mode,
          livePhotoEnabled = effectiveLiveWanted,
          capabilities = photoCaps,
        )
        val jpegQuality = LosslessStillSaver.resolveEffectiveJpegQuality(
          preset = settings.photoQualityPreset,
          format = settings.photoFormat,
        )

        val icBuilder = ImageCapture.Builder()
          .setCaptureMode(captureMode)
          .setJpegQuality(jpegQuality)
          .setResolutionSelector(resolutionSelector)
          .setTargetRotation(displayRotation)
          .setScreenFlash(screenFlashHandler)
          .setFlashMode(
            resolveCameraXFlashMode(
              option = flashMode,
              hasFlashUnit = lensFacing != CameraSelector.LENS_FACING_FRONT,
              hasScreenFlash = true,
            ),
          )

        val resolvedOutFormat = PhotoQualityConfig.resolveOutputFormat(
          format = settings.photoFormat,
          capabilities = photoCaps,
          usingCameraEffect = canUseGlesEffect || wantsLutEffect,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
          resolvedOutFormat == ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR
        ) {
          runCatching { icBuilder.setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR) }
        }

        if (!usingExtension) {
          PhotoQualityConfig.applyStillIspOptions(
            builder = icBuilder,
            capabilities = photoCaps,
            mode = mode,
            isUltraWideZoom = forcePhysicalUltraWide || _currentZoom.value <= 0.85f,
          )
        }

        val imageCapture = icBuilder.build()
        val analysis = buildAnalysisUseCase(settings, displayRotation)
        val group = buildUseCaseGroupSafely(
          viewPort = viewPort,
          useCases = listOf(preview, imageCapture, analysis),
          processor = if (canUseGlesEffect) processor else null,
          targets = CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE or CameraEffect.IMAGE_CAPTURE,
        )

        activeCamera = bindGroupWithEffectFallback(
          provider = provider,
          lifecycleOwner = lifecycleOwner,
          selector = effectiveSelector,
          viewPort = viewPort,
          useCases = listOf(preview, imageCapture, analysis),
          primaryGroup = group,
          canTryEffect = canUseGlesEffect,
          wantsLutEffect = wantsLutEffect,
          processor = processor,
          previewView = previewView,
          preview = preview,
          isVideoMode = false,
          hasImageCapture = true,
        )
        imageCaptureUseCase = imageCapture
        imageAnalysisUseCase = analysis
        videoCaptureUseCase = null
      }

      livePhotoEngine.setFrontCamera(lensFacing == CameraSelector.LENS_FACING_FRONT)
      livePhotoEngine.setEnabled(
        isEnabled = mode == CameraMode.FOTO && settings.livePhotoEnabled && !usingExtension,
        withAudio = settings.liveAudioEnabled,
      )

      activeCamera?.let { cam ->
        val enriched = capabilitiesInspector.enrichWithCameraXInfo(
          base = baseCaps,
          cameraInfo = cam.cameraInfo,
          supportsBokehExt = supportsBokeh,
          supportsHdrExt = supportsHdr,
          supportsNightExt = supportsNight,
          supportsAutoExt = supportsAutoExt,
          ultraWideMode = settings.ultraWideMode,
        )
        _capabilities.value = enriched
        if (videoCaptureUseCase == null) {
          runCatching { cam.cameraControl.enableTorch(false) }
          syncImageCaptureFlashMode(flashMode, cam.cameraInfo.hasFlashUnit())
        }
        applyProCamera2Options(cam, proControls, enriched)
        if (forcePhysicalUltraWide) {
          _currentZoom.value = _currentZoom.value.coerceIn(0.5f, 0.65f)
        } else {
          val hardwareMin = cam.cameraInfo.zoomState.value?.minZoomRatio ?: 1.0f
          val hardwareMax = cam.cameraInfo.zoomState.value?.maxZoomRatio ?: enriched.maxZoomRatio
          val clamped = _currentZoom.value.coerceIn(hardwareMin, hardwareMax)
          runCatching { cam.cameraControl.setZoomRatio(clamped) }
        }
      }
    } catch (e: Exception) {
      val msg = when {
        e.message?.contains("CAMERA_IN_USE", ignoreCase = true) == true ->
          "Kamera sedang digunakan aplikasi lain. Tutup aplikasi lain lalu coba lagi."
        else -> "Gagal menginisialisasi kamera: ${e.localizedMessage ?: "Periksa hardware kamera"}"
      }
      _cameraError.value = msg
    }
  }

  private fun computeStabilizationPlan(
    mode: CameraMode,
    settings: SmoothSettingsState,
    baseCaps: CameraHardwareCapabilities,
    motionLevel: MotionLevel,
    availableQualities: List<Quality>,
    wantsLutEffect: Boolean,
  ): StabilizationPlan {
    return StabilizationPlanner.plan(
      StabilizationInput(
        mode = mode,
        requestedEisMode = settings.eisMode,
        motionLevel = motionLevel,
        isRecordingLocked = _isRecording.value,
        previousPlan = _stabilizationPlan.value,
        requestedResolution = settings.videoResolution,
        requestedFps = settings.targetFps,
        videoPriority = settings.videoPriority,
        isLowLight = isLowLightScene,
        hasGyroSensor = motionAnalyzer.hasGyroscope,
        softwareStabEnabled = settings.softwareStabEnabled && !softwareStabDisabledByPerf,
        supportsEis = baseCaps.supportsEis,
        supportsPreviewStabilization = baseCaps.supportsPreviewStabilization,
        supportsVideoStabilizationApi = baseCaps.supportsVideoStabilizationApi,
        supportsOis = baseCaps.supportsOis,
        supports4k30 = baseCaps.supports4k30,
        supports4k60 = baseCaps.supports4k60,
        supports1080p60 = baseCaps.supports1080p60,
        availableVideoQualities = availableQualities,
        usingLutEffect = wantsLutEffect,
        useHevc = settings.saveSpaceHevcEnabled && baseCaps.supportsHevcVideo,
      ),
    )
  }

  private fun buildUseCaseGroupSafely(
    viewPort: ViewPort,
    useCases: List<androidx.camera.core.UseCase>,
    processor: LutSurfaceProcessor?,
    targets: Int,
    softwareStabProcessor: SoftwareStabProcessor? = null,
  ): UseCaseGroup {
    val effect = when {
      processor != null -> {
        runCatching { processor.createCameraEffect(targets) }
          .recoverCatching { processor.createCameraEffect(CameraEffect.PREVIEW) }
          .getOrNull()
      }
      softwareStabProcessor != null -> {
        runCatching { softwareStabProcessor.createCameraEffect(targets) }.getOrNull()
      }
      else -> null
    }
    return UseCaseGroup.Builder()
      .setViewPort(viewPort)
      .apply {
        useCases.forEach { addUseCase(it) }
        if (effect != null) addEffect(effect)
      }
      .build()
  }

  private fun bindGroupWithEffectFallback(
    provider: ProcessCameraProvider,
    lifecycleOwner: LifecycleOwner,
    selector: CameraSelector,
    viewPort: ViewPort,
    useCases: List<androidx.camera.core.UseCase>,
    primaryGroup: UseCaseGroup,
    canTryEffect: Boolean,
    wantsLutEffect: Boolean,
    processor: LutSurfaceProcessor?,
    previewView: PreviewView,
    preview: Preview,
    isVideoMode: Boolean,
    hasImageCapture: Boolean = false,
  ): Camera {
    if (canTryEffect && processor != null) {
      val primaryResult = runCatching {
        provider.bindToLifecycle(lifecycleOwner, selector, primaryGroup)
      }
      if (primaryResult.isSuccess) {
        val effectTargets = primaryGroup.effects.firstOrNull()?.targets ?: 0
        _lutPreviewMode.value = LutPreviewMode.GLES_CAMERA_EFFECT
        effectAppliedToImageCapture = hasImageCapture && (effectTargets and CameraEffect.IMAGE_CAPTURE) != 0
        effectAppliedToVideoCapture = isVideoMode && (effectTargets and CameraEffect.VIDEO_CAPTURE) != 0
        if (isVideoMode && !effectAppliedToVideoCapture) {
          maybeNotifyVideoLutDisabled()
        }
        return primaryResult.getOrThrow()
      }

      // Some HALs disallow IMAGE_CAPTURE / VIDEO_CAPTURE SurfaceProcessor; retry with PREVIEW only
      if (hasImageCapture || isVideoMode) {
        runCatching { provider.unbindAll() }
        val previewOnlyEffect = runCatching { processor.createCameraEffect(CameraEffect.PREVIEW) }.getOrNull()
        if (previewOnlyEffect != null) {
          val previewOnlyGroup = UseCaseGroup.Builder()
            .setViewPort(viewPort)
            .apply { useCases.forEach { addUseCase(it) } }
            .addEffect(previewOnlyEffect)
            .build()
          val previewResult = runCatching {
            provider.bindToLifecycle(lifecycleOwner, selector, previewOnlyGroup)
          }
          if (previewResult.isSuccess) {
            _lutPreviewMode.value = LutPreviewMode.GLES_CAMERA_EFFECT
            effectAppliedToImageCapture = false
            effectAppliedToVideoCapture = false
            if (isVideoMode) {
              maybeNotifyVideoLutDisabled()
            }
            return previewResult.getOrThrow()
          }
        }
      }
      runCatching { provider.unbindAll() }
      releaseLutProcessor()
    }

    // Plain UseCaseGroup binding (when no LUT is selected OR CameraEffect fallback)
    if (wantsLutEffect) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        previewView.implementationMode != PreviewView.ImplementationMode.COMPATIBLE
      ) {
        runCatching { preview.surfaceProvider = null }
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        preview.surfaceProvider = previewView.surfaceProvider
      }
      _lutPreviewMode.value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        LutPreviewMode.AGSL_FALLBACK
      } else {
        LutPreviewMode.CPU_APPROX_FALLBACK
      }
      if (isVideoMode) {
        maybeNotifyVideoLutDisabled()
      }
    } else {
      _lutPreviewMode.value = LutPreviewMode.GLES_CAMERA_EFFECT
    }
    effectAppliedToImageCapture = false
    effectAppliedToVideoCapture = false
    val plainGroup = UseCaseGroup.Builder()
      .setViewPort(viewPort)
      .apply { useCases.forEach { addUseCase(it) } }
      .build()
    val plainAttempt = runCatching {
      provider.bindToLifecycle(lifecycleOwner, selector, plainGroup)
    }
    if (plainAttempt.isSuccess) {
      return plainAttempt.getOrThrow()
    }

    // Last-resort recovery: retry plain binding cleanly
    runCatching { provider.unbindAll() }
    if (wantsLutEffect) {
      _lutPreviewMode.value = LutPreviewMode.CPU_APPROX_FALLBACK
    }
    val retryGroup = UseCaseGroup.Builder()
      .setViewPort(viewPort)
      .apply { useCases.forEach { addUseCase(it) } }
      .build()
    return provider.bindToLifecycle(lifecycleOwner, selector, retryGroup)
  }

  private fun maybeNotifyVideoLutDisabled() {
    if (!notifiedVideoLutDisabledOnce && activeLutData != null && !compareOriginalActive) {
      notifiedVideoLutDisabledOnce = true
      _videoLutNotice.value = "Efek LUT video tidak didukung perangkat ini; rekaman memakai warna standar."
    }
  }

  private fun buildCameraSelector(
    lensFacing: Int,
    baseCaps: CameraHardwareCapabilities,
    forcePhysicalUltraWide: Boolean,
  ): CameraSelector {
    val builder = CameraSelector.Builder().requireLensFacing(lensFacing)
    if (forcePhysicalUltraWide && baseCaps.ultraWidePhysicalId != null &&
      lensFacing == CameraSelector.LENS_FACING_BACK
    ) {
      val targetId = baseCaps.ultraWidePhysicalId
      builder.addCameraFilter { infos: List<CameraInfo> ->
        val match = infos.filter { info ->
          runCatching { Camera2CameraInfo.from(info).cameraId == targetId }.getOrDefault(false)
        }
        match.ifEmpty { infos }
      }
    }
    return builder.build()
  }

  private fun applyPreviewCamera2Interop(
    builder: Preview.Builder,
    baseCaps: CameraHardwareCapabilities,
    mode: CameraMode,
    settings: SmoothSettingsState,
    plan: StabilizationPlan,
    isUltraWideZoom: Boolean,
  ) {
    val ext = Camera2Interop.Extender(builder)
    val isVideo = mode == CameraMode.VIDEO || mode == CameraMode.CINEMATIC

    // Hanya terapkan OIS optik (tidak konflik dengan Preview/Video stabilization CameraX)
    if (plan.useOis && baseCaps.supportsOis) {
      ext.setCaptureRequestOption(
        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
        CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON,
      )
    }

    // Jika EIS resmi tidak didukung via Preview.Builder.setPreviewStabilizationEnabled (API < 33),
    // fallback ke CaptureRequest video stabilization hanya di mode Video & bila diminta
    if (isVideo && !plan.usePreviewStabilization && plan.useVideoStabilization && baseCaps.supportsEis) {
      ext.setCaptureRequestOption(
        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
        CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON,
      )
    } else if (!isVideo && baseCaps.supportsEis) {
      // Pastikan mode Foto bebas crop EIS
      ext.setCaptureRequestOption(
        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
        CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
      )
    }

    if (isVideo) {
      val (aeRange, warnLowLight60) = PhotoQualityConfig.selectAdaptiveVideoAeFpsRange(
        targetFps = plan.resolvedFps,
        isLowLight = isLowLightScene,
        availableRanges = baseCaps.supportedAeFpsRanges,
      )
      if (aeRange != null) {
        ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, aeRange)
      }
      if (warnLowLight60) {
        _qualityNotice.value = "Cahaya redup di ${plan.resolvedFps} fps — pertimbangkan 30 fps"
      }
    }

    // Koreksi distorsi lensa berkualitas tinggi (terutama pada 0.5x / 0.6x Ultra-Wide)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && baseCaps.supportsDistortionCorrection) {
      ext.setCaptureRequestOption(
        CaptureRequest.DISTORTION_CORRECTION_MODE,
        if (isUltraWideZoom || !isVideo) CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY
        else CameraMetadata.DISTORTION_CORRECTION_MODE_FAST,
      )
    }

    // Pantau AF state, jarak fokus (Makro), serta ISO/Eksposur untuk deteksi cahaya redup
    ext.setSessionCaptureCallback(
      object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
          session: CameraCaptureSession,
          request: CaptureRequest,
          result: TotalCaptureResult,
        ) {
          latestAfState = result.get(CaptureResult.CONTROL_AF_STATE) ?: CaptureResult.CONTROL_AF_STATE_INACTIVE
          val dist = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
          lastFocusDiopters = dist
          val isMacro = _currentZoom.value <= 0.85f && dist > 4.2f
          if (_macroActive.value != isMacro) {
            _macroActive.value = isMacro
          }
          val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
          val expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
          if (iso != null && expNs != null) {
            val isDarkNow = iso >= 1000 && expNs >= 25_000_000L
            isLowLightScene = isDarkNow
          }
        }
      },
    )
  }

  private fun computeViewPortRational(
    option: AspectRatioOption,
    displayRotation: Int,
  ): Rational {
    val isPortrait = displayRotation == Surface.ROTATION_0 || displayRotation == Surface.ROTATION_180
    return when (option) {
      AspectRatioOption.RATIO_1_1 -> Rational(1, 1)
      AspectRatioOption.RATIO_16_9 -> if (isPortrait) Rational(9, 16) else Rational(16, 9)
      AspectRatioOption.RATIO_4_3 -> if (isPortrait) Rational(3, 4) else Rational(4, 3)
    }
  }

  private fun buildAnalysisUseCase(
    settings: SmoothSettingsState,
    displayRotation: Int,
  ): ImageAnalysis {
    val aspectRatioInt = when (settings.aspectRatio) {
      AspectRatioOption.RATIO_16_9 -> AspectRatio.RATIO_16_9
      else -> AspectRatio.RATIO_4_3
    }
    val targetAnalysisSize = when (settings.aspectRatio) {
      AspectRatioOption.RATIO_16_9 -> Size(1280, 720)
      else -> Size(1280, 960)
    }
    val analysisRes = ResolutionSelector.Builder()
      .setAspectRatioStrategy(AspectRatioStrategy(aspectRatioInt, AspectRatioStrategy.FALLBACK_RULE_AUTO))
      .setResolutionStrategy(
        ResolutionStrategy(targetAnalysisSize, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
      )
      .build()
    val analysis = ImageAnalysis.Builder()
      .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
      .setResolutionSelector(analysisRes)
      .setTargetRotation(displayRotation)
      .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
      .build()

    analysis.setAnalyzer(analysisExecutor) { image ->
      try {
        livePhotoEngine.offerFrame(image)
        val now = System.currentTimeMillis()
        if (now - lastHistogramSampleMs > 160L) {
          lastHistogramSampleMs = now
          val bins = computeLumaHistogram(image)
          if (settings.showHistogram) {
            _histogramBins.value = bins
          }
          // Deteksi kontras tinggi (banyak bayangan gelap & highlight terang bersamaan)
          val shadowRatio = bins.take(4).sum()
          val highlightRatio = bins.takeLast(4).sum()
          isHighContrastScene = shadowRatio > 0.45f && highlightRatio > 0.35f
        }
      } finally {
        image.close()
      }
    }
    return analysis
  }

  private fun computeLumaHistogram(image: ImageProxy): List<Float> {
    val buffer = image.planes[0].buffer
    buffer.rewind()
    val bins = IntArray(32)
    val step = (buffer.remaining() / 2048).coerceAtLeast(1)
    var count = 0
    while (buffer.hasRemaining()) {
      val y = buffer.get().toInt() and 0xFF
      bins[(y * 31) / 255]++
      count++
      val nextPos = buffer.position() + step - 1
      if (nextPos < buffer.limit()) buffer.position(nextPos) else break
    }
    val maxBin = bins.maxOrNull()?.coerceAtLeast(1) ?: 1
    return bins.map { (it.toFloat() / maxBin).coerceIn(0f, 1f) }
  }

  fun setFlashMode(option: FlashModeOption) {
    lastBoundFlash = option
    val hasFlashUnit = activeCamera?.cameraInfo?.hasFlashUnit() ?: _capabilities.value.hasFlashUnit
    syncImageCaptureFlashMode(option, hasFlashUnit)
    activeCamera?.cameraControl?.enableTorch(option == FlashModeOption.ON && videoCaptureUseCase != null)
  }

  private fun syncImageCaptureFlashMode(option: FlashModeOption, hasFlashUnit: Boolean) {
    val ic = imageCaptureUseCase ?: return
    val targetMode = resolveCameraXFlashMode(
      option = option,
      hasFlashUnit = hasFlashUnit,
      hasScreenFlash = ic.screenFlash != null,
    )
    runCatching {
      ic.flashMode = targetMode
    }.onFailure {
      runCatching { ic.flashMode = ImageCapture.FLASH_MODE_OFF }
    }
  }

  fun setZoomImmediate(targetZoom: Float) {
    zoomAnimator?.cancel()
    zoomAnimator = null
    val caps = _capabilities.value
    val hardwareMin = activeCamera?.cameraInfo?.zoomState?.value?.minZoomRatio ?: caps.ultraWideMinZoom
    val displayClamped = targetZoom.coerceIn(caps.ultraWideMinZoom, caps.maxZoomRatio)
    val camClamped = displayClamped.coerceIn(hardwareMin, caps.maxZoomRatio)
    if (abs(_currentZoom.value - displayClamped) >= 0.001f) {
      _currentZoom.value = displayClamped
    }
    if (abs(camClamped - lastSentCameraZoom) >= 0.002f) {
      lastSentCameraZoom = camClamped
      runCatching {
        activeCamera?.cameraControl?.setZoomRatio(camClamped)
      }
    }
  }

  /**
   * Smoothly interpolates zoom on VSync in logarithmic space, syncing AE/AWB only on physical lens switches.
   */
  fun animateZoomTo(
    targetZoom: Float,
    durationMs: Int,
    onLensCrossfade: () -> Unit,
  ) {
    val caps = _capabilities.value
    val clamped = targetZoom.coerceIn(caps.ultraWideMinZoom, caps.maxZoomRatio)
    val startZoom = _currentZoom.value
    if (abs(clamped - startZoom) < 0.002f) return

    // Check if we need physical Ultra-Wide fallback when logical minZoom > 0.7f
    val logicalMin = activeCamera?.cameraInfo?.zoomState?.value?.minZoomRatio ?: 1.0f
    val isBackCamera = currentLensFacing == CameraSelector.LENS_FACING_BACK
    val needsPhysicalSwitch = isBackCamera && (
      (clamped <= 0.7f && logicalMin > 0.7f && caps.ultraWidePhysicalId != null && !usingPhysicalUltraWide) ||
        (clamped > 0.85f && usingPhysicalUltraWide)
      )

    if (needsPhysicalSwitch) {
      zoomAnimator?.cancel()
      zoomAnimator = null
      onLensCrossfade()
      syncAeAwbDuringLensSwitch()
      val lifecycleOwner = lifecycleOwnerRef
      val previewView = previewViewRef
      if (lifecycleOwner != null && previewView != null) {
        scope.launch {
          _currentZoom.value = clamped
          bindCamera(
            lifecycleOwner = lifecycleOwner,
            previewView = previewView,
            lensFacing = currentLensFacing,
            mode = lastBoundMode,
            settings = lastBoundSettings,
            flashMode = lastBoundFlash,
            proControls = lastBoundPro,
            forcePhysicalUltraWide = clamped <= 0.7f,
          )
        }
        return
      }
    }

    zoomAnimator?.cancel()
    val logStart = ln(startZoom.coerceAtLeast(0.5f))
    val logEnd = ln(clamped.coerceAtLeast(0.5f))
    val animator = ValueAnimator.ofFloat(0f, 1f).apply {
      duration = durationMs.toLong().coerceIn(90L, 600L)
      interpolator = zoomInterpolator
      addUpdateListener { anim ->
        val frac = anim.animatedValue as Float
        val z = if (frac >= 1f) clamped else exp(logStart + (logEnd - logStart) * frac)
        _currentZoom.value = z
        val camZ = z.coerceIn(logicalMin, caps.maxZoomRatio)
        if (abs(camZ - lastSentCameraZoom) >= 0.002f || frac >= 1f) {
          lastSentCameraZoom = camZ
          runCatching { activeCamera?.cameraControl?.setZoomRatio(camZ) }
        }
      }
    }
    zoomAnimator = animator
    animator.start()
  }

  private fun syncAeAwbDuringLensSwitch() {
    val cam = activeCamera ?: return
    scope.launch {
      runCatching {
        val c2 = Camera2CameraControl.from(cam.cameraControl)
        c2.addCaptureRequestOptions(
          CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
            .build(),
        )
        delay(180L)
        c2.addCaptureRequestOptions(
          CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, false)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, false)
            .build(),
        )
      }
    }
  }

  fun focusAt(
    normX: Float,
    normY: Float,
    lockAeAf: Boolean,
    focusDurationMs: Int,
  ) {
    val previewView = previewViewRef ?: return
    val cam = activeCamera ?: return
    val point = previewView.meteringPointFactory.createPoint(
      normX * previewView.width,
      normY * previewView.height,
    )
    val builder = FocusMeteringAction.Builder(
      point,
      FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB,
    )
    if (lockAeAf) {
      builder.disableAutoCancel()
    } else {
      builder.setAutoCancelDuration(4, TimeUnit.SECONDS)
    }

    focusAnimJob?.cancel()
    focusAnimJob = scope.launch {
      if (focusDurationMs > 250) {
        delay((focusDurationMs * 0.15f).toLong())
      }
      runCatching { cam.cameraControl.startFocusAndMetering(builder.build()) }
    }
  }

  fun setExposureCompensation(targetIndex: Int, smoothRamp: Boolean) {
    val cam = activeCamera ?: return
    val range = cam.cameraInfo.exposureState.exposureCompensationRange
    val clamped = targetIndex.coerceIn(range.lower, range.upper)
    val current = cam.cameraInfo.exposureState.exposureCompensationIndex

    evAnimJob?.cancel()
    if (!smoothRamp || kotlin.math.abs(clamped - current) <= 1) {
      runCatching { cam.cameraControl.setExposureCompensationIndex(clamped) }
      return
    }

    evAnimJob = scope.launch {
      val step = if (clamped > current) 1 else -1
      var idx = current
      while (idx != clamped) {
        idx += step
        runCatching { cam.cameraControl.setExposureCompensationIndex(idx) }
        delay(24L)
      }
    }
  }

  fun applyProControls(pro: ProControlsState) {
    val cam = activeCamera ?: return
    applyProCamera2Options(cam, pro, _capabilities.value)
  }

  private fun applyProCamera2Options(
    cam: Camera,
    pro: ProControlsState,
    caps: CameraHardwareCapabilities,
  ) {
    runCatching {
      val c2 = Camera2CameraControl.from(cam.cameraControl)
      val builder = CaptureRequestOptions.Builder()

      if (!pro.enabled) {
        c2.clearCaptureRequestOptions()
        return
      } else {
        if (pro.manualIso != null || pro.manualExposureNs != null) {
          builder.setCaptureRequestOption(
            CaptureRequest.CONTROL_AE_MODE,
            CameraMetadata.CONTROL_AE_MODE_OFF,
          )
          pro.manualIso?.let { iso ->
            builder.setCaptureRequestOption(
              CaptureRequest.SENSOR_SENSITIVITY,
              iso.coerceIn(caps.isoRange.lower, caps.isoRange.upper),
            )
          }
          pro.manualExposureNs?.let { exp ->
            builder.setCaptureRequestOption(
              CaptureRequest.SENSOR_EXPOSURE_TIME,
              exp.coerceIn(caps.exposureTimeRangeNs.lower, caps.exposureTimeRangeNs.upper),
            )
          }
        }

        builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, pro.manualWbMode)

        if (pro.manualFocusNorm != null && caps.minFocusDistanceDiopters > 0f) {
          builder.setCaptureRequestOption(
            CaptureRequest.CONTROL_AF_MODE,
            CameraMetadata.CONTROL_AF_MODE_OFF,
          )
          builder.setCaptureRequestOption(
            CaptureRequest.LENS_FOCUS_DISTANCE,
            (pro.manualFocusNorm * caps.minFocusDistanceDiopters).coerceIn(0f, caps.minFocusDistanceDiopters),
          )
        } else {
          builder.setCaptureRequestOption(
            CaptureRequest.CONTROL_AF_MODE,
            CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
          )
        }
      }
      c2.setCaptureRequestOptions(builder.build())
    }
  }

  private data class CapturedStillResult(
    val bitmap: Bitmap?,
    val rawJpegBytes: ByteArray,
    val rotationDegrees: Int,
    val isRawPassthrough: Boolean,
  )

  sealed class CapturePhotoOutcome {
    data class MotionPhotoSaved(val uri: Uri) : CapturePhotoOutcome()
    data class StillSaved(val uri: Uri, val liveFallbackReason: String? = null) : CapturePhotoOutcome()
    data object BusyRejected : CapturePhotoOutcome()
    data class Failed(val reason: String) : CapturePhotoOutcome()
  }

  private suspend fun waitForAfConvergenceIfScanning(maxWaitMs: Long = 220L) {
    if (latestAfState != CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN &&
      latestAfState != CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN
    ) {
      return
    }
    val startMs = System.currentTimeMillis()
    while (System.currentTimeMillis() - startMs < maxWaitMs) {
      if (latestAfState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
        latestAfState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
        latestAfState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
      ) {
        break
      }
      delay(20L)
    }
  }

  suspend fun capturePhoto(
    mode: CameraMode,
    settings: SmoothSettingsState,
    bypassHoldStill: Boolean = false,
  ): CapturePhotoOutcome {
    val ic = imageCaptureUseCase ?: return CapturePhotoOutcome.Failed("Kamera belum siap")
    if (!captureMutex.tryLock()) {
      return CapturePhotoOutcome.BusyRejected
    }

    try {
      if (!mediaRepository.hasEnoughStorageSpace()) {
        return CapturePhotoOutcome.Failed("Penyimpanan hampir penuh. Kosongkan ruang untuk memotret.")
      }

      val isFront = currentLensFacing == CameraSelector.LENS_FACING_FRONT
      val hasFlashUnit = activeCamera?.cameraInfo?.hasFlashUnit() ?: _capabilities.value.hasFlashUnit
      syncImageCaptureFlashMode(lastBoundFlash, hasFlashUnit)

      // 1. Tahan Stabil cerdas (tunggu guncangan tangan mereda 150-220ms) & fokus konvergen
      if (settings.smartHoldStillEnabled && !bypassHoldStill) {
        if (!motionAnalyzer.stats.value.isSteadyForCapture) {
          _isSteadyWaitActive.value = true
          motionAnalyzer.waitForStableMoment(enabled = true, bypassWait = false, maxWaitMs = 220L)
          _isSteadyWaitActive.value = false
        }
      }
      if (lastBoundPro.manualFocusNorm == null) {
        waitForAfConvergenceIfScanning(maxWaitMs = 200L)
      }

      if (_activeExtensionBadge.value == "Malam") {
        _isNightCaptureActive.value = true
      }

      val zoomLabel = com.example.ui.components.formatZoomLabel(_currentZoom.value)
      val watermark = WatermarkRenderConfig.fromSettings(settings, zoomLabel)
      val usingExt = _activeExtensionBadge.value != null
      val wantLive = mode == CameraMode.FOTO && settings.livePhotoEnabled && !usingExt

      val snapshotLut = if (compareOriginalActive) null else {
        activeLutData ?: lutRepository.loadLutData(settings.selectedLutId)
      }
      val snapshotIntensity = settings.lutIntensity
      val cpuStillLut = if (effectAppliedToImageCapture) null else snapshotLut
      val needsCpuLut = cpuStillLut != null && snapshotIntensity > 0
      val needsWatermark = watermark.enabled
      val needsSoftwareBokeh = mode == CameraMode.POTRET && !_capabilities.value.supportsBokehExtension
      val effectiveQuality = LosslessStillSaver.resolveEffectiveJpegQuality(
        preset = settings.photoQualityPreset,
        format = settings.photoFormat,
      )
      val allowRawPassthrough = LosslessStillSaver.canUseRawJpegPassthrough(
        format = settings.photoFormat,
        needsCpuLut = needsCpuLut,
        needsWatermark = needsWatermark,
        needsSoftwareBokeh = needsSoftwareBokeh,
        needsAspectCrop1x1 = false,
        mirrorFrontPixels = isFront,
        needsHalCropRect = false,
      )

      if (wantLive) {
        val liveSession = livePhotoEngine.tryBeginCaptureSession()
        if (liveSession == null) {
          return CapturePhotoOutcome.BusyRejected
        }

        _holdStillHint.value = settings.liveHoldStillHintEnabled

        val resultPair = coroutineScope {
          val stillDeferred = async(Dispatchers.IO) {
            captureStillFromUseCase(
              ic = ic,
              mirrorFront = isFront,
              targetAspect = settings.aspectRatio,
              allowRawPassthrough = allowRawPassthrough,
            )
          }
          val clipDeferred = async(Dispatchers.Default) {
            livePhotoEngine.awaitPostRollAndEncode(
              session = liveSession,
              lutData = snapshotLut,
              lutIntensityPercent = snapshotIntensity,
            )
          }

          val still = stillDeferred.await()
          if (still != null) {
            val thumb = still.bitmap?.let { createInstantThumbnail(it) }
              ?: createInstantThumbnailFromBytes(still.rawJpegBytes)
            _livePreviewThumbnail.value = thumb
          }
          val encodedClip = clipDeferred.await()
          _holdStillHint.value = false
          still to encodedClip
        }

        val still = resultPair.first
        val encodedClip = resultPair.second
        if (still == null) {
          encodedClip?.mp4File?.delete()
          livePhotoEngine.markSaving(false)
          _livePreviewThumbnail.value = null
          return CapturePhotoOutcome.Failed("Gagal mengambil foto utama")
        }

        livePhotoEngine.markSaving(true)
        return try {
          if (encodedClip != null) {
            val motionUri = mediaRepository.saveMotionPhoto(
              stillBitmap = still.bitmap,
              mp4ClipFile = encodedClip.mp4File,
              presentationTimestampUs = encodedClip.presentationTimestampUs,
              lutData = cpuStillLut,
              lutIntensity = snapshotIntensity,
              watermark = watermark,
              originalExifBytes = still.rawJpegBytes,
              saveSeparateClip = settings.saveSeparateLiveVideo,
              rawPassthroughJpegBytes = if (still.isRawPassthrough) still.rawJpegBytes else null,
              rotationDegrees = still.rotationDegrees,
              mirrorFront = isFront,
              jpegQuality = effectiveQuality,
            )
            if (motionUri != null) {
              CapturePhotoOutcome.MotionPhotoSaved(motionUri)
            } else {
              CapturePhotoOutcome.Failed("Gagal menyimpan Motion Photo ke penyimpanan")
            }
          } else {
            val fallbackUri = if (still.isRawPassthrough) {
              mediaRepository.saveRawStillPhoto(
                rawJpegBytes = still.rawJpegBytes,
                rotationDegrees = still.rotationDegrees,
                mirrorFront = isFront,
              )
            } else {
              still.bitmap?.let { bmp ->
                mediaRepository.saveStillPhoto(
                  bitmap = bmp,
                  format = settings.photoFormat,
                  lutData = cpuStillLut,
                  lutIntensity = snapshotIntensity,
                  watermark = watermark,
                  originalExifBytes = still.rawJpegBytes,
                  jpegQuality = effectiveQuality,
                )
              }
            }
            if (fallbackUri != null) {
              CapturePhotoOutcome.StillSaved(
                uri = fallbackUri,
                liveFallbackReason = "Klip Live gagal di-encode, foto disimpan sebagai still JPEG",
              )
            } else {
              CapturePhotoOutcome.Failed("Gagal menyimpan foto")
            }
          }
        } finally {
          still.bitmap?.recycle()
          livePhotoEngine.markSaving(false)
          _livePreviewThumbnail.value = null
        }
      } else {
        val still = captureStillFromUseCase(
          ic = ic,
          mirrorFront = isFront,
          targetAspect = settings.aspectRatio,
          allowRawPassthrough = allowRawPassthrough,
        ) ?: return CapturePhotoOutcome.Failed("Gagal mengambil foto")

        if (still.isRawPassthrough && !needsSoftwareBokeh) {
          val rawUri = mediaRepository.saveRawStillPhoto(
            rawJpegBytes = still.rawJpegBytes,
            rotationDegrees = still.rotationDegrees,
            mirrorFront = isFront,
          )
          return if (rawUri != null) {
            CapturePhotoOutcome.StillSaved(rawUri)
          } else {
            CapturePhotoOutcome.Failed("Gagal menyimpan foto")
          }
        }

        val srcBmp = still.bitmap
          ?: LosslessStillSaver.decodeHighPrecisionBitmap(still.rawJpegBytes)
          ?: return CapturePhotoOutcome.Failed("Gagal mendekode gambar")

        val processed = if (needsSoftwareBokeh) {
          portraitProcessor.applyPortraitBokeh(srcBmp).also {
            if (it !== srcBmp) srcBmp.recycle()
          }
        } else {
          srcBmp
        }
        val uri = mediaRepository.saveStillPhoto(
          bitmap = processed,
          format = settings.photoFormat,
          lutData = cpuStillLut,
          lutIntensity = snapshotIntensity,
          watermark = watermark,
          originalExifBytes = still.rawJpegBytes,
          jpegQuality = effectiveQuality,
        )
        processed.recycle()
        return if (uri != null) {
          CapturePhotoOutcome.StillSaved(uri)
        } else {
          CapturePhotoOutcome.Failed("Gagal menyimpan foto")
        }
      }
    } finally {
      _isNightCaptureActive.value = false
      _isSteadyWaitActive.value = false
      _isScreenFlashActive.value = false
      _holdStillHint.value = false
      captureMutex.unlock()
    }
  }

  private fun createInstantThumbnail(src: Bitmap): Bitmap? {
    return runCatching {
      val maxSide = maxOf(src.width, src.height).coerceAtLeast(1)
      val scale = 256f / maxSide.toFloat()
      val w = (src.width * scale).toInt().coerceAtLeast(32)
      val h = (src.height * scale).toInt().coerceAtLeast(32)
      Bitmap.createScaledBitmap(src, w, h, true)
    }.getOrNull()
  }

  private fun createInstantThumbnailFromBytes(jpegBytes: ByteArray): Bitmap? {
    return runCatching {
      val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
      BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts)
    }.getOrNull()
  }

  suspend fun capturePanoramaFramesAndStitch(
    frameCount: Int = 4,
    settings: SmoothSettingsState,
    onFrameProgress: (Int) -> Unit,
  ): Uri? {
    val ic = imageCaptureUseCase ?: return null
    val isFront = currentLensFacing == CameraSelector.LENS_FACING_FRONT
    val zoomLabel = com.example.ui.components.formatZoomLabel(_currentZoom.value)
    val watermark = WatermarkRenderConfig.fromSettings(settings, zoomLabel)
    val snapshotLut = if (compareOriginalActive) null else {
      activeLutData ?: lutRepository.loadLutData(settings.selectedLutId)
    }
    val snapshotIntensity = settings.lutIntensity
    val bitmaps = mutableListOf<Bitmap>()
    try {
      for (i in 0 until frameCount) {
        val still = captureStillFromUseCase(
          ic = ic,
          mirrorFront = isFront,
          targetAspect = settings.aspectRatio,
          allowRawPassthrough = false,
        ) ?: break
        val bmp = still.bitmap ?: continue
        val gradedFrame = if (!effectAppliedToImageCapture && snapshotLut != null && snapshotIntensity > 0) {
          LutProcessor.applyToBitmapParallel(bmp, snapshotLut, snapshotIntensity).also {
            if (it !== bmp) bmp.recycle()
          }
        } else {
          bmp
        }
        bitmaps.add(gradedFrame)
        onFrameProgress(i + 1)
        if (i < frameCount - 1) delay(420L)
      }
      val stitched = panoStitcher.stitchHorizontal(bitmaps) ?: return null
      val uri = mediaRepository.saveStillPhoto(
        bitmap = stitched,
        format = settings.photoFormat,
        lutData = null,
        displayNamePrefix = "PANO",
        watermark = watermark,
        jpegQuality = settings.photoQualityPreset.jpegQuality,
      )
      stitched.recycle()
      return uri
    } finally {
      bitmaps.forEach { it.recycle() }
    }
  }

  private suspend fun captureStillFromUseCase(
    ic: ImageCapture,
    mirrorFront: Boolean,
    targetAspect: AspectRatioOption = AspectRatioOption.RATIO_4_3,
    allowRawPassthrough: Boolean = false,
  ): CapturedStillResult? = suspendCancellableCoroutine { cont ->
    ic.takePicture(
      captureExecutor,
      object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
          try {
            val res = imageProxyToCapturedStill(image, mirrorFront, targetAspect, allowRawPassthrough)
            cont.resume(res)
          } catch (_: Exception) {
            cont.resume(null)
          } finally {
            image.close()
          }
        }

        override fun onError(exception: ImageCaptureException) {
          _cameraError.value = "Gagal mengambil foto: ${exception.localizedMessage}"
          cont.resume(null)
        }
      },
    )
  }

  private fun imageProxyToCapturedStill(
    image: ImageProxy,
    mirrorFront: Boolean,
    targetAspect: AspectRatioOption,
    allowRawPassthrough: Boolean,
  ): CapturedStillResult? {
    val buffer = image.planes[0].buffer
    buffer.rewind()
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)

    val rot = ((image.imageInfo.rotationDegrees % 360) + 360) % 360
    val crop = image.cropRect
    val hasHalCropRect = crop.width() > 0 && crop.height() > 0 &&
      (crop.left > 0 || crop.top > 0 || crop.width() < image.width || crop.height() < image.height)

    // Jalur tanpa degradasi: langsung kembalikan byte JPEG asli ISP tanpa decode/compress ulang
    if (allowRawPassthrough &&
      !mirrorFront &&
      !hasHalCropRect &&
      !LosslessStillSaver.needsAspectCrop1x1(image.width, image.height, targetAspect)
    ) {
      return CapturedStillResult(
        bitmap = null,
        rawJpegBytes = bytes,
        rotationDegrees = rot,
        isRawPassthrough = true,
      )
    }

    var working = LosslessStillSaver.decodeHighPrecisionBitmap(bytes) ?: return null

    if (working.width == image.width &&
      working.height == image.height &&
      hasHalCropRect
    ) {
      val left = crop.left.coerceIn(0, working.width - 1)
      val top = crop.top.coerceIn(0, working.height - 1)
      val cw = crop.width().coerceIn(1, working.width - left)
      val ch = crop.height().coerceIn(1, working.height - top)
      val cropped = Bitmap.createBitmap(working, left, top, cw, ch)
      if (cropped !== working) {
        working.recycle()
        working = cropped
      }
    }

    if (rot != 0 || mirrorFront) {
      val matrix = Matrix().apply {
        if (rot != 0) postRotate(rot.toFloat())
        if (mirrorFront) postScale(-1f, 1f)
      }
      val transformed = Bitmap.createBitmap(working, 0, 0, working.width, working.height, matrix, true)
      if (transformed !== working) {
        working.recycle()
        working = transformed
      }
    }

    if (targetAspect == AspectRatioOption.RATIO_1_1 && kotlin.math.abs(working.width - working.height) > 2) {
      val side = minOf(working.width, working.height)
      val x = ((working.width - side) / 2).coerceAtLeast(0)
      val y = ((working.height - side) / 2).coerceAtLeast(0)
      val square = Bitmap.createBitmap(working, x, y, side, side)
      if (square !== working) {
        working.recycle()
        working = square
      }
    }

    return CapturedStillResult(
      bitmap = working,
      rawJpegBytes = bytes,
      rotationDegrees = rot,
      isRawPassthrough = false,
    )
  }

  fun toggleVideoRecording(onVideoSaved: (Uri) -> Unit) {
    val currentRec = activeRecording
    if (currentRec != null) {
      runCatching { currentRec.stop() }
      activeRecording = null
      _isRecording.value = false
      _recordingDurationMs.value = 0L
      return
    }

    val vc = videoCaptureUseCase ?: run {
      _cameraError.value = "Perekam video belum siap."
      return
    }

    val ts = System.currentTimeMillis()
    val filename = "VID_$ts.mp4"
    val hasAudio = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED

    val pending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val contentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/SoftCam")
      }
      val outputOptions = MediaStoreOutputOptions.Builder(
        context.contentResolver,
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
      ).setContentValues(contentValues).build()
      vc.output.prepareRecording(context, outputOptions)
    } else {
      val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DCIM), "SoftCam").apply { mkdirs() }
      val file = File(dir, filename)
      val outputOptions = FileOutputOptions.Builder(file).build()
      vc.output.prepareRecording(context, outputOptions)
    }

    // Reassign immutable PendingRecording when enabling audio per CameraX immutable pattern
    val prepared = if (hasAudio) pending.withAudioEnabled() else pending

    activeRecording = prepared.start(ContextCompat.getMainExecutor(context)) { event ->
      when (event) {
        is VideoRecordEvent.Start -> {
          _isRecording.value = true
        }
        is VideoRecordEvent.Status -> {
          _recordingDurationMs.value = event.recordingStats.recordedDurationNanos / 1_000_000L
        }
        is VideoRecordEvent.Finalize -> {
          _isRecording.value = false
          _recordingDurationMs.value = 0L
          activeRecording = null
          if (event.hasError()) {
            _cameraError.value = when (event.error) {
              VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE ->
                "Penyimpanan perangkat penuh. Kosongkan ruang untuk merekam."
              VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA ->
                "Rekaman terlalu singkat, belum ada frame video yang tersimpan."
              else -> "Perekaman berhenti (${event.cause?.localizedMessage ?: "error ${event.error}"})."
            }
          } else {
            val uri = event.outputResults.outputUri
            val resolvedUri = if (uri == Uri.EMPTY && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
              val f = File(context.getExternalFilesDir(Environment.DIRECTORY_DCIM), "SoftCam/$filename")
              if (f.exists()) FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f) else uri
            } else {
              uri
            }
            if (resolvedUri != Uri.EMPTY) {
              scope.launch {
                mediaRepository.registerVideoUri(resolvedUri)
                onVideoSaved(resolvedUri)
              }
            }
          }
        }
      }
    }
  }

  private suspend fun awaitExtensionsManager(provider: ProcessCameraProvider): ExtensionsManager =
    suspendCancellableCoroutine { cont ->
      val future = ExtensionsManager.getInstanceAsync(context, provider)
      future.addListener(
        {
          try {
            cont.resume(future.get())
          } catch (e: Exception) {
            cont.cancel(CancellationException("Extensions unavailable", e))
          }
        },
        context.mainExecutor,
      )
    }

  companion object {
    internal fun resolveCameraXFlashMode(
      option: FlashModeOption,
      hasFlashUnit: Boolean,
      hasScreenFlash: Boolean = true,
    ): Int {
      return if (hasFlashUnit) {
        when (option) {
          FlashModeOption.AUTO -> ImageCapture.FLASH_MODE_AUTO
          FlashModeOption.ON -> ImageCapture.FLASH_MODE_ON
          FlashModeOption.OFF -> ImageCapture.FLASH_MODE_OFF
        }
      } else {
        when (option) {
          FlashModeOption.ON -> if (hasScreenFlash) ImageCapture.FLASH_MODE_SCREEN else ImageCapture.FLASH_MODE_OFF
          FlashModeOption.AUTO, FlashModeOption.OFF -> ImageCapture.FLASH_MODE_OFF
        }
      }
    }
  }
}
