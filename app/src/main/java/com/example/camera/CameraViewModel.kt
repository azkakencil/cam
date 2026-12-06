package com.example.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.camera.core.CameraSelector
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.lut.BuiltInLuts
import com.example.lut.LutConstants
import com.example.lut.LutData
import com.example.lut.LutImportResult
import com.example.lut.LutItem
import com.example.lut.LutRepository
import com.example.media.LivePhotoEngine
import com.example.media.MediaRepository
import com.example.media.SoftCamMediaItem
import com.example.settings.AspectRatioOption
import com.example.settings.CameraMode
import com.example.settings.EisMode
import com.example.settings.FlashModeOption
import com.example.settings.PhotoFormat
import com.example.settings.PhotoQualityPreset
import com.example.settings.SharpnessLevel
import com.example.settings.SmoothPreferencesRepository
import com.example.settings.SmoothPreset
import com.example.settings.SmoothSettingsState
import com.example.settings.SmoothUiQuality
import com.example.settings.SmoothZoomSpeed
import com.example.settings.UltraWideMode
import com.example.settings.VideoPriority
import com.example.settings.VideoResolutionOption
import com.example.settings.WatermarkPosition
import com.example.settings.WatermarkStyle
import com.example.util.FramePerformanceMonitor
import com.example.util.MotionSensorManager
import com.example.util.MotionTelemetry
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import android.util.Log
import java.io.File
import javax.inject.Inject

data class FocusReticleState(
  val normX: Float,
  val normY: Float,
  val locked: Boolean = false,
  val visible: Boolean = true,
)

data class CameraUiState(
  val settings: SmoothSettingsState = SmoothSettingsState(),
  val capabilities: CameraHardwareCapabilities = CameraHardwareCapabilities(),
  val mode: CameraMode = CameraMode.FOTO,
  val lensFacing: Int = CameraSelector.LENS_FACING_BACK,
  val flashMode: FlashModeOption = FlashModeOption.AUTO,
  val zoomRatio: Float = 1.0f,
  val isZoomDialOpen: Boolean = false,
  val isLensCrossfading: Boolean = false,
  val isSwitchingCamera: Boolean = false,
  val isTopPillVisible: Boolean = true,
  val isQuickSettingsOpen: Boolean = false,
  val isSmoothSheetOpen: Boolean = false,
  val isProSheetOpen: Boolean = false,
  val isWatermarkSheetOpen: Boolean = false,
  val isLutLibraryOpen: Boolean = false,
  val isGalleryOpen: Boolean = false,
  val proControls: ProControlsState = ProControlsState(),
  val focusReticle: FocusReticleState? = null,
  val countdownRemaining: Int = 0,
  val isCapturing: Boolean = false,
  val isLiveBadgePulsing: Boolean = false,
  val isRecording: Boolean = false,
  val recordingDurationMs: Long = 0L,
  val isMacroActive: Boolean = false,
  val panoProgress: Float = 0f,
  val isCapturingPano: Boolean = false,
  val histogramBins: List<Float> = List(32) { 0f },
  val telemetry: MotionTelemetry = MotionTelemetry(),
  val galleryItems: List<SoftCamMediaItem> = emptyList(),
  val toastMessage: String? = null,
  val degradedGlassByPerf: Boolean = false,
  val captureFlashOverlay: Boolean = false,
  val livePreviewThumbnail: Bitmap? = null,
  val showHoldStillHint: Boolean = false,
  val liveConfirmCounter: Int = 0,
  val busyRejectCounter: Int = 0,
  val isScreenFlashActive: Boolean = false,
  val luts: List<LutItem> = BuiltInLuts.catalog,
  val recentLutIds: List<String> = emptyList(),
  val activeLutData: LutData? = null,
  val lutPreviewMode: LutPreviewMode = LutPreviewMode.GLES_CAMERA_EFFECT,
  val isComparingOriginal: Boolean = false,
  val isImportingLut: Boolean = false,
  val lutFeedbackMessage: String? = null,
  val stabilizationPlan: StabilizationPlan = StabilizationPlan(
    kind = StabilizationKind.NONE,
    usePreviewStabilization = false,
    useVideoStabilization = false,
    useOis = false,
    useSoftwareGyroCrop = false,
    resolvedResolution = VideoResolutionOption.AUTO,
    resolvedFps = 30,
    targetVideoBitrateBps = 22_000_000,
    pillLabel = null,
  ),
  val activeExtensionBadge: String? = null,
  val isNightCaptureActive: Boolean = false,
  val isSteadyWaitActive: Boolean = false,
  val ispVerification: PhotoQualityConfig.IspVerificationResult? = null,
  val focusPeakingOverlay: Bitmap? = null,
)

private data class LutUiBundle(
  val luts: List<LutItem>,
  val recentIds: List<String>,
  val activeLutData: LutData?,
  val previewMode: LutPreviewMode,
  val isLibraryOpen: Boolean,
  val isComparingOriginal: Boolean,
  val isImporting: Boolean,
  val feedbackMessage: String?,
)

private data class QualityStabBundle(
  val plan: StabilizationPlan,
  val extBadge: String?,
  val nightActive: Boolean,
  val steadyWait: Boolean,
  val ispVerification: PhotoQualityConfig.IspVerificationResult?,
  val focusPeakingOverlay: Bitmap?,
)

@HiltViewModel
class CameraViewModel @Inject constructor(
  @ApplicationContext private val appContext: Context,
  private val cameraController: CameraController,
  private val preferences: SmoothPreferencesRepository,
  private val mediaRepository: MediaRepository,
  private val livePhotoEngine: LivePhotoEngine,
  private val motionSensorManager: MotionSensorManager,
  private val motionAnalyzer: MotionAnalyzer,
  private val framePerfMonitor: FramePerformanceMonitor,
  private val lutRepository: LutRepository,
) : ViewModel() {

  private val modeFlow = MutableStateFlow(CameraMode.FOTO)
  private val lensFacingFlow = MutableStateFlow(CameraSelector.LENS_FACING_BACK)
  private val flashModeFlow = MutableStateFlow(FlashModeOption.AUTO)
  private val zoomDialOpenFlow = MutableStateFlow(false)
  private val lensCrossfadeFlow = MutableStateFlow(false)
  private val switchingCameraFlow = MutableStateFlow(false)
  private val quickSettingsOpenFlow = MutableStateFlow(false)
  private val smoothSheetOpenFlow = MutableStateFlow(false)
  private val proSheetOpenFlow = MutableStateFlow(false)
  private val watermarkSheetOpenFlow = MutableStateFlow(false)
  private val lutLibraryOpenFlow = MutableStateFlow(false)
  private val galleryOpenFlow = MutableStateFlow(false)
  private val proControlsFlow = MutableStateFlow(ProControlsState())
  private val focusReticleFlow = MutableStateFlow<FocusReticleState?>(null)
  private val countdownFlow = MutableStateFlow(0)
  private val capturingFlow = MutableStateFlow(false)
  private val panoCapturingFlow = MutableStateFlow(false)
  private val toastFlow = MutableStateFlow<String?>(null)
  private val captureFlashFlow = MutableStateFlow(false)
  private val liveConfirmCounterFlow = MutableStateFlow(0)
  private val busyRejectCounterFlow = MutableStateFlow(0)
  private val comparingOriginalFlow = MutableStateFlow(false)
  private val importingLutFlow = MutableStateFlow(false)
  private val lutFeedbackFlow = MutableStateFlow<String?>(null)

  private var reticleHideJob: Job? = null
  private var toastJob: Job? = null
  private var lutFeedbackJob: Job? = null

  private var lastLifecycleOwner: LifecycleOwner? = null
  private var lastPreviewView: PreviewView? = null

  private val lutUiBundleFlow = combine(
    lutRepository.lutsFlow,
    lutRepository.recentLutIdsFlow,
    lutRepository.activeLutDataFlow,
    cameraController.lutPreviewMode,
    lutLibraryOpenFlow,
    comparingOriginalFlow,
    importingLutFlow,
    lutFeedbackFlow,
  ) { values ->
    @Suppress("UNCHECKED_CAST")
    LutUiBundle(
      luts = values[0] as List<LutItem>,
      recentIds = values[1] as List<String>,
      activeLutData = values[2] as LutData?,
      previewMode = values[3] as LutPreviewMode,
      isLibraryOpen = values[4] as Boolean,
      isComparingOriginal = values[5] as Boolean,
      isImporting = values[6] as Boolean,
      feedbackMessage = values[7] as String?,
    )
  }

  private val qualityStabBundleFlow = combine(
    cameraController.stabilizationPlan,
    cameraController.activeExtensionBadge,
    cameraController.isNightCaptureActive,
    cameraController.isSteadyWaitActive,
    cameraController.ispVerification,
    cameraController.focusPeakingOverlay,
  ) { values ->
    QualityStabBundle(
      plan = values[0] as StabilizationPlan,
      extBadge = values[1] as String?,
      nightActive = values[2] as Boolean,
      steadyWait = values[3] as Boolean,
      ispVerification = values[4] as PhotoQualityConfig.IspVerificationResult?,
      focusPeakingOverlay = values[5] as Bitmap?,
    )
  }

  val zoomRatio: StateFlow<Float> = cameraController.currentZoom
  val zoomTarget: StateFlow<Float> = cameraController.zoomTarget
  val isGalleryOpen: StateFlow<Boolean> = galleryOpenFlow.asStateFlow()
  val lensSwitchSnapshot: StateFlow<Bitmap?> = cameraController.lensSwitchSnapshot

  val uiState: StateFlow<CameraUiState> = combine(
    preferences.settingsFlow,
    cameraController.capabilities,
    modeFlow,
    lensFacingFlow,
    flashModeFlow,
    zoomDialOpenFlow,
    lensCrossfadeFlow,
    switchingCameraFlow,
    quickSettingsOpenFlow,
    smoothSheetOpenFlow,
    proSheetOpenFlow,
    watermarkSheetOpenFlow,
    proControlsFlow,
    focusReticleFlow,
    countdownFlow,
    capturingFlow,
    livePhotoEngine.isCapturingLive,
    cameraController.isRecording,
    cameraController.recordingDurationMs,
    cameraController.macroActive,
    panoCapturingFlow,
    cameraController.histogramBins,
    motionSensorManager.telemetry,
    mediaRepository.galleryItemsFlow,
    toastFlow,
    cameraController.cameraError,
    framePerfMonitor.degradedGlass,
    captureFlashFlow,
    cameraController.livePreviewThumbnail,
    cameraController.holdStillHint,
    liveConfirmCounterFlow,
    busyRejectCounterFlow,
    cameraController.isScreenFlashActive,
    lutUiBundleFlow,
    qualityStabBundleFlow,
  ) { values ->
    val settings = values[0] as SmoothSettingsState
    val caps = values[1] as CameraHardwareCapabilities
    val mode = values[2] as CameraMode
    val facing = values[3] as Int
    val flash = values[4] as FlashModeOption
    val dialOpen = values[5] as Boolean
    val crossfade = values[6] as Boolean
    val switching = values[7] as Boolean
    val quickOpen = values[8] as Boolean
    val smoothOpen = values[9] as Boolean
    val proOpen = values[10] as Boolean
    val watermarkOpen = values[11] as Boolean
    val pro = values[12] as ProControlsState
    val reticle = values[13] as FocusReticleState?
    val countdown = values[14] as Int
    val capturing = values[15] as Boolean
    val livePulsing = values[16] as Boolean
    val recording = values[17] as Boolean
    val recMs = values[18] as Long
    val macro = values[19] as Boolean
    val panoCap = values[20] as Boolean
    val hist = (values[21] as? List<*>)?.filterIsInstance<Float>().orEmpty()
    val telemetry = values[22] as MotionTelemetry
    val gallery = (values[23] as? List<*>)?.filterIsInstance<SoftCamMediaItem>().orEmpty()
    val toast = values[24] as String?
    val camError = values[25] as String?
    val perfDegraded = values[26] as Boolean
    val flashOverlay = values[27] as Boolean
    val liveThumb = values[28] as Bitmap?
    val holdStill = values[29] as Boolean
    val liveConfirm = values[30] as Int
    val busyReject = values[31] as Int
    val screenFlashActive = values[32] as Boolean
    val lutBundle = values[33] as LutUiBundle
    val qsBundle = values[34] as QualityStabBundle

    CameraUiState(
      settings = settings,
      capabilities = caps,
      mode = mode,
      lensFacing = facing,
      flashMode = flash,
      isZoomDialOpen = dialOpen,
      isLensCrossfading = crossfade,
      isSwitchingCamera = switching,
      isTopPillVisible = true,
      isQuickSettingsOpen = quickOpen,
      isSmoothSheetOpen = smoothOpen,
      isProSheetOpen = proOpen,
      isWatermarkSheetOpen = watermarkOpen,
      isLutLibraryOpen = lutBundle.isLibraryOpen,
      proControls = pro,
      focusReticle = reticle,
      countdownRemaining = countdown,
      isCapturing = capturing,
      isLiveBadgePulsing = livePulsing,
      isRecording = recording,
      recordingDurationMs = recMs,
      isMacroActive = macro,
      panoProgress = telemetry.panoYawProgress,
      isCapturingPano = panoCap,
      histogramBins = hist,
      telemetry = telemetry,
      galleryItems = gallery,
      toastMessage = camError ?: toast,
      degradedGlassByPerf = perfDegraded,
      captureFlashOverlay = flashOverlay,
      livePreviewThumbnail = liveThumb,
      showHoldStillHint = holdStill,
      liveConfirmCounter = liveConfirm,
      busyRejectCounter = busyReject,
      isScreenFlashActive = screenFlashActive,
      luts = lutBundle.luts,
      recentLutIds = lutBundle.recentIds,
      activeLutData = lutBundle.activeLutData,
      lutPreviewMode = lutBundle.previewMode,
      isComparingOriginal = lutBundle.isComparingOriginal,
      isImportingLut = lutBundle.isImporting,
      lutFeedbackMessage = lutBundle.feedbackMessage,
      stabilizationPlan = qsBundle.plan,
      activeExtensionBadge = qsBundle.extBadge,
      isNightCaptureActive = qsBundle.nightActive,
      isSteadyWaitActive = qsBundle.steadyWait,
      ispVerification = qsBundle.ispVerification,
      focusPeakingOverlay = qsBundle.focusPeakingOverlay,
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CameraUiState())

  init {
    viewModelScope.launch {
      combine(
        lutRepository.activeLutDataFlow,
        preferences.settingsFlow.map { it.lutIntensity }.distinctUntilChanged(),
        comparingOriginalFlow,
      ) { lutData, intensity, comparing ->
        Triple(lutData, intensity, comparing)
      }.collect { (lutData, intensity, comparing) ->
        cameraController.updateLutRenderState(lutData, intensity, comparing)
      }
    }
    viewModelScope.launch {
      cameraController.videoLutNotice.collect { notice ->
        if (notice != null) {
          showToast(notice)
          cameraController.clearVideoLutNotice()
        }
      }
    }
    viewModelScope.launch {
      cameraController.qualityNotice.collect { notice ->
        if (notice != null) {
          showToast(notice)
          cameraController.clearQualityNotice()
        }
      }
    }
  }

  fun onResumeSensors() {
    motionSensorManager.start()
    motionAnalyzer.start()
    framePerfMonitor.start()
    val st = uiState.value
    livePhotoEngine.setEnabled(
      isEnabled = st.mode == CameraMode.FOTO && st.settings.livePhotoEnabled,
      withAudio = st.settings.liveAudioEnabled,
    )
  }

  fun onPauseSensors() {
    motionSensorManager.stop()
    motionAnalyzer.stop()
    framePerfMonitor.stop()
    cameraController.stopRecordingIfActive()
    cameraController.releaseBuffersOnPause()
  }

  fun unbindCamera() {
    cameraController.unbindCamera()
  }

  fun bindCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
    lastLifecycleOwner = lifecycleOwner
    lastPreviewView = previewView
    viewModelScope.launch {
      val state = uiState.value
      cameraController.bindCamera(
        lifecycleOwner = lifecycleOwner,
        previewView = previewView,
        lensFacing = lensFacingFlow.value,
        mode = modeFlow.value,
        settings = state.settings,
        flashMode = flashModeFlow.value,
        proControls = proControlsFlow.value,
      )
    }
  }

  private fun rebindCurrent() {
    val lo = lastLifecycleOwner ?: return
    val pv = lastPreviewView ?: return
    bindCamera(lo, pv)
  }

  fun onUserInteraction() {
    // Top navigation stays permanently visible
  }

  fun showToast(message: String) {
    cameraController.clearError()
    toastFlow.value = message
    toastJob?.cancel()
    toastJob = viewModelScope.launch {
      delay(2800L)
      toastFlow.value = null
    }
  }

  fun dismissToast() {
    cameraController.clearError()
    toastFlow.value = null
  }

  fun cycleFlash() {
    onUserInteraction()
    val prev = flashModeFlow.value
    val next = when (prev) {
      FlashModeOption.AUTO -> FlashModeOption.ON
      FlashModeOption.ON -> FlashModeOption.OFF
      FlashModeOption.OFF -> FlashModeOption.AUTO
    }
    flashModeFlow.value = next
    cameraController.setFlashMode(next)
    val st = uiState.value
    if (modeFlow.value == CameraMode.FOTO &&
      st.capabilities.supportsHdrExtension &&
      st.settings.hdrEnabled &&
      !st.proControls.enabled &&
      (prev == FlashModeOption.OFF || next == FlashModeOption.OFF)
    ) {
      rebindCurrent()
    }
  }

  fun toggleLivePhoto() {
    onUserInteraction()
    if (modeFlow.value != CameraMode.FOTO) {
      showToast("Foto Live hanya tersedia pada mode FOTO (nonaktif di ${modeFlow.value.label})")
      return
    }
    viewModelScope.launch {
      val st = uiState.value
      val next = !st.settings.livePhotoEnabled
      preferences.updateLivePhotoEnabled(next)
      livePhotoEngine.setEnabled(next, withAudio = st.settings.liveAudioEnabled)
      showToast(if (next) "Foto Live Aktif" else "Foto Live Nonaktif")
    }
  }

  fun switchMode(mode: CameraMode) {
    if (modeFlow.value == mode) return
    if (cameraController.isRecording.value) return
    onUserInteraction()
    modeFlow.value = mode
    if (mode != CameraMode.FOTO) {
      livePhotoEngine.setEnabled(false)
      if (uiState.value.settings.livePhotoEnabled) {
        showToast("Foto Live otomatis nonaktif di mode ${mode.label}")
      }
    }
    rebindCurrent()
  }

  fun switchCameraFacing() {
    if (cameraController.isRecording.value) return
    onUserInteraction()
    val caps = uiState.value.capabilities
    val nextFacing = if (lensFacingFlow.value == CameraSelector.LENS_FACING_BACK) {
      if (!caps.hasFrontCamera) {
        showToast("Kamera depan tidak tersedia")
        return
      }
      CameraSelector.LENS_FACING_FRONT
    } else {
      CameraSelector.LENS_FACING_BACK
    }
    viewModelScope.launch {
      switchingCameraFlow.value = true
      lensFacingFlow.value = nextFacing
      rebindCurrent()
      delay(240L)
      switchingCameraFlow.value = false
    }
  }

  fun selectZoomStop(targetZoom: Float) {
    onUserInteraction()
    cameraController.animateZoomTo(
      targetZoom = targetZoom,
      speed = uiState.value.settings.zoomSpeed,
      onLensCrossfade = { triggerLensCrossfade() },
    )
  }

  fun setZoomContinuous(zoom: Float) {
    onUserInteraction()
    cameraController.setZoomImmediate(zoom)
  }

  fun snapPinchZoomToStopIfNear(zoomStops: List<Float>): Boolean {
    val snapTarget = ZoomSpringMath.findSoftSnapStop(
      currentZoom = zoomRatio.value,
      stops = zoomStops,
    ) ?: return false
    selectZoomStop(snapTarget)
    return true
  }

  fun setZoomDialOpen(open: Boolean) {
    onUserInteraction()
    zoomDialOpenFlow.value = open
  }

  private fun triggerLensCrossfade() {
    viewModelScope.launch {
      lensCrossfadeFlow.value = true
      delay(165L)
      lensCrossfadeFlow.value = false
      cameraController.clearLensSwitchSnapshot()
    }
  }

  fun onTapToFocus(normX: Float, normY: Float, lockAeAf: Boolean) {
    onUserInteraction()
    focusReticleFlow.value = FocusReticleState(normX, normY, locked = lockAeAf, visible = true)
    cameraController.focusAt(
      normX = normX,
      normY = normY,
      lockAeAf = lockAeAf,
      focusDurationMs = uiState.value.settings.focusDurationMs,
    )
    reticleHideJob?.cancel()
    if (!lockAeAf) {
      reticleHideJob = viewModelScope.launch {
        delay(3500L)
        focusReticleFlow.value = null
      }
    }
  }

  fun onExposureSliderChanged(evIndex: Int) {
    onUserInteraction()
    proControlsFlow.value = proControlsFlow.value.copy(evIndex = evIndex)
    cameraController.setExposureCompensation(
      targetIndex = evIndex,
      smoothRamp = uiState.value.settings.smoothExposureRamp,
    )
  }

  fun onShutterPressed() {
    onUserInteraction()
    val state = uiState.value
    when (state.mode) {
      CameraMode.VIDEO, CameraMode.CINEMATIC -> {
        cameraController.toggleVideoRecording {
          showToast("Video disimpan ke DCIM/SoftCam")
        }
      }
      CameraMode.PANO -> {
        if (panoCapturingFlow.value) return
        viewModelScope.launch {
          panoCapturingFlow.value = true
          motionSensorManager.resetPanoTracking(true)
          showToast("Geser kamera perlahan ke kanan untuk Panorama")
          val uri = cameraController.capturePanoramaFramesAndStitch(
            frameCount = 4,
            settings = state.settings,
          ) {}
          motionSensorManager.resetPanoTracking(false)
          panoCapturingFlow.value = false
          if (uri != null) showToast("Panorama disimpan ke DCIM/SoftCam")
        }
      }
      CameraMode.FOTO, CameraMode.POTRET -> {
        if (capturingFlow.value || countdownFlow.value > 0) {
          busyRejectCounterFlow.value += 1
          showToast("Sedang memproses Foto Live sebelumnya...")
          return
        }
        viewModelScope.launch {
          val timer = state.settings.timerSeconds
          if (timer > 0) {
            for (sec in timer downTo 1) {
              countdownFlow.value = sec
              delay(1000L)
            }
            countdownFlow.value = 0
          }
          capturingFlow.value = true
          launch {
            captureFlashFlow.value = true
            delay(90L)
            captureFlashFlow.value = false
          }
          val outcome = cameraController.capturePhoto(
            mode = state.mode,
            settings = state.settings,
            bypassHoldStill = timer > 0,
          )
          capturingFlow.value = false
          when (outcome) {
            is CameraController.CapturePhotoOutcome.MotionPhotoSaved -> {
              liveConfirmCounterFlow.value += 1
            }
            is CameraController.CapturePhotoOutcome.StillSaved -> {
              if (outcome.liveFallbackReason != null) {
                showToast(outcome.liveFallbackReason)
              } else if (state.mode == CameraMode.POTRET) {
                showToast("Potret disimpan ke DCIM/SoftCam")
              }
            }
            is CameraController.CapturePhotoOutcome.BusyRejected -> {
              busyRejectCounterFlow.value += 1
              showToast("Sedang menyelesaikan Foto Live sebelumnya...")
            }
            is CameraController.CapturePhotoOutcome.Failed -> {
              showToast(outcome.reason)
            }
          }
        }
      }
    }
  }

  fun toggleQuickSettings() {
    onUserInteraction()
    quickSettingsOpenFlow.value = !quickSettingsOpenFlow.value
    if (quickSettingsOpenFlow.value) {
      smoothSheetOpenFlow.value = false
      proSheetOpenFlow.value = false
      watermarkSheetOpenFlow.value = false
      lutLibraryOpenFlow.value = false
    }
  }

  fun setQuickSettingsOpen(open: Boolean) {
    quickSettingsOpenFlow.value = open
  }

  fun setSmoothSheetOpen(open: Boolean) {
    onUserInteraction()
    smoothSheetOpenFlow.value = open
    if (open) {
      quickSettingsOpenFlow.value = false
      proSheetOpenFlow.value = false
      watermarkSheetOpenFlow.value = false
      lutLibraryOpenFlow.value = false
    }
  }

  fun setProSheetOpen(open: Boolean) {
    onUserInteraction()
    proSheetOpenFlow.value = open
    if (open) {
      quickSettingsOpenFlow.value = false
      smoothSheetOpenFlow.value = false
      watermarkSheetOpenFlow.value = false
      lutLibraryOpenFlow.value = false
    }
  }

  fun setWatermarkSheetOpen(open: Boolean) {
    onUserInteraction()
    watermarkSheetOpenFlow.value = open
    if (open) {
      quickSettingsOpenFlow.value = false
      smoothSheetOpenFlow.value = false
      proSheetOpenFlow.value = false
      lutLibraryOpenFlow.value = false
    }
  }

  fun setLutLibraryOpen(open: Boolean) {
    onUserInteraction()
    lutLibraryOpenFlow.value = open
    if (open) {
      quickSettingsOpenFlow.value = false
      smoothSheetOpenFlow.value = false
      proSheetOpenFlow.value = false
      watermarkSheetOpenFlow.value = false
    } else {
      comparingOriginalFlow.value = false
    }
  }

  fun setGalleryOpen(open: Boolean) {
    Log.d("SoftCamGalleryExit", "CameraViewModel.setGalleryOpen($open)")
    galleryOpenFlow.value = open
    cameraController.setGalleryPaused(open)
    if (!open) {
      mediaRepository.refreshGallery()
    }
  }

  // Quick Settings updates
  fun setAspectRatio(option: AspectRatioOption) {
    viewModelScope.launch {
      preferences.updateAspectRatio(option)
      rebindCurrent()
    }
  }

  fun setTimerSeconds(seconds: Int) {
    viewModelScope.launch { preferences.updateTimerSeconds(seconds) }
  }

  // LUT actions
  fun selectLut(id: String) {
    onUserInteraction()
    viewModelScope.launch {
      lutRepository.selectLut(id)
    }
  }

  fun setLutIntensity(percent: Int) {
    onUserInteraction()
    viewModelScope.launch {
      lutRepository.setIntensity(percent)
    }
  }

  fun setComparingOriginal(comparing: Boolean) {
    comparingOriginalFlow.value = comparing
  }

  fun toggleLutFavorite(id: String) {
    viewModelScope.launch {
      lutRepository.toggleFavorite(id)
    }
  }

  fun renameLut(id: String, newName: String) {
    viewModelScope.launch {
      val renamed = lutRepository.renameLut(id, newName)
      if (renamed) {
        showLutFeedback("Nama LUT diperbarui")
      }
    }
  }

  fun deleteLut(id: String) {
    viewModelScope.launch {
      val wasActive = uiState.value.settings.selectedLutId == id
      val ok = lutRepository.deleteLut(id)
      if (ok) {
        showLutFeedback(
          if (wasActive) "LUT dihapus, kembali ke Asli" else "LUT dihapus",
        )
      }
    }
  }

  fun importLuts(uris: List<Uri>) {
    if (uris.isEmpty()) return
    viewModelScope.launch {
      importingLutFlow.value = true
      var successCount = 0
      var lastImportedId: String? = null
      val issues = mutableListOf<String>()

      for (uri in uris) {
        when (val res = lutRepository.importLutFromUri(uri)) {
          is LutImportResult.Success -> {
            successCount += 1
            lastImportedId = res.item.id
          }
          is LutImportResult.Duplicate -> {
            issues += "Duplikat dengan \"${res.existingName}\""
          }
          is LutImportResult.Error -> {
            issues += res.message
          }
        }
      }
      importingLutFlow.value = false

      if (lastImportedId != null) {
        lutRepository.selectLut(lastImportedId)
      }

      val summary = when {
        successCount > 0 && issues.isEmpty() ->
          if (successCount == 1) "LUT berhasil diimpor dan diaktifkan" else "$successCount LUT berhasil diimpor"
        successCount > 0 && issues.isNotEmpty() ->
          "$successCount LUT diimpor · Gagal: ${issues.joinToString("; ")}"
        else -> issues.firstOrNull() ?: "Gagal mengimpor LUT"
      }
      showLutFeedback(summary)
    }
  }

  private fun showLutFeedback(message: String) {
    lutFeedbackFlow.value = message
    lutFeedbackJob?.cancel()
    lutFeedbackJob = viewModelScope.launch {
      delay(3400L)
      lutFeedbackFlow.value = null
    }
  }

  fun dismissLutFeedback() {
    lutFeedbackFlow.value = null
  }

  suspend fun loadLutThumbnail(item: LutItem): Bitmap? {
    return lutRepository.getOrGenerateThumbnailBitmap(item)
  }

  fun internalLutPath(id: String): String {
    return lutRepository.internalLutFilePath(id)
  }

  fun setShowGrid(show: Boolean) {
    viewModelScope.launch { preferences.updateShowGrid(show) }
  }

  fun setShowHorizon(show: Boolean) {
    viewModelScope.launch { preferences.updateShowHorizon(show) }
  }

  fun setShowHistogram(show: Boolean) {
    viewModelScope.launch {
      preferences.updateShowHistogram(show)
      rebindCurrent()
    }
  }

  fun setHdrEnabled(enabled: Boolean) {
    viewModelScope.launch {
      preferences.updateHdrEnabled(enabled)
      rebindCurrent()
    }
  }

  fun setPhotoFormat(format: PhotoFormat) {
    if (format == PhotoFormat.JPEG_ULTRA_HDR && !uiState.value.capabilities.supportsUltraHdr) {
      showToast("Ultra HDR tidak didukung pada kamera ini")
      return
    }
    viewModelScope.launch {
      preferences.updatePhotoFormat(format)
      rebindCurrent()
    }
  }

  fun setPhotoQualityPreset(preset: PhotoQualityPreset) {
    viewModelScope.launch { preferences.updatePhotoQualityPreset(preset) }
  }

  fun setAutoNightModeEnabled(enabled: Boolean) {
    viewModelScope.launch {
      preferences.updateAutoNightModeEnabled(enabled)
      rebindCurrent()
    }
  }

  fun setSmartHoldStillEnabled(enabled: Boolean) {
    viewModelScope.launch { preferences.updateSmartHoldStillEnabled(enabled) }
  }

  fun setMaxResolutionEnabled(enabled: Boolean) {
    viewModelScope.launch {
      preferences.updateMaxResolutionEnabled(enabled)
      rebindCurrent()
    }
  }

  fun setSharpnessLevel(level: SharpnessLevel) {
    viewModelScope.launch { preferences.updateSharpnessLevel(level) }
  }

  fun setHeic10BitEnabled(enabled: Boolean) {
    viewModelScope.launch { preferences.updateHeic10BitEnabled(enabled) }
  }

  fun setFocusPeakingEnabled(enabled: Boolean) {
    viewModelScope.launch {
      preferences.updateFocusPeakingEnabled(enabled)
      rebindCurrent()
    }
  }

  fun setShowIspDebugBadge(enabled: Boolean) {
    viewModelScope.launch { preferences.updateShowIspDebugBadge(enabled) }
  }

  fun setVideoResolution(resolution: VideoResolutionOption) {
    viewModelScope.launch {
      preferences.updateVideoResolution(resolution)
      rebindCurrent()
    }
  }

  fun setVideoPriority(priority: VideoPriority) {
    viewModelScope.launch {
      preferences.updateVideoPriority(priority)
      rebindCurrent()
    }
  }

  fun setSaveSpaceHevcEnabled(enabled: Boolean) {
    if (enabled && !uiState.value.capabilities.supportsHevcVideo) {
      showToast("Encoder HEVC tidak tersedia pada perangkat ini")
      return
    }
    viewModelScope.launch {
      preferences.updateSaveSpaceHevcEnabled(enabled)
      rebindCurrent()
    }
  }

  fun setHdr10VideoEnabled(enabled: Boolean) {
    if (enabled && !uiState.value.capabilities.supportsHdr10Video) {
      showToast("Video HDR 10-bit (HLG) tidak didukung perangkat ini")
      return
    }
    viewModelScope.launch {
      preferences.updateHdr10VideoEnabled(enabled)
      rebindCurrent()
    }
  }

  fun setSoftwareStabEnabled(enabled: Boolean) {
    viewModelScope.launch {
      preferences.updateSoftwareStabEnabled(enabled)
      rebindCurrent()
    }
  }

  fun setEisMode(mode: EisMode) {
    val caps = uiState.value.capabilities
    if (mode != EisMode.OFF && mode != EisMode.AUTO && !caps.supportsEis && !caps.supportsPreviewStabilization) {
      showToast("EIS hardware tidak didukung — gunakan mode Otomatis")
      return
    }
    viewModelScope.launch {
      preferences.updateEisMode(mode)
      rebindCurrent()
    }
  }

  // Smooth Preferences updates
  fun applySmoothPreset(preset: SmoothPreset) {
    viewModelScope.launch {
      preferences.applyPreset(preset)
      rebindCurrent()
    }
  }

  fun setSmoothZoomSpeed(speed: SmoothZoomSpeed) {
    viewModelScope.launch { preferences.updateZoomSpeed(speed) }
  }

  fun setSmoothFocusDuration(ms: Int) {
    viewModelScope.launch { preferences.updateFocusDurationMs(ms) }
  }

  fun setSmoothExposureRamp(enabled: Boolean) {
    viewModelScope.launch { preferences.updateSmoothExposureRamp(enabled) }
  }

  fun setSmoothFrameGyro(enabled: Boolean) {
    viewModelScope.launch { preferences.updateSmoothFrameGyro(enabled) }
  }

  fun setSmoothUiQuality(quality: SmoothUiQuality) {
    viewModelScope.launch { preferences.updateSmoothUiQuality(quality) }
  }

  fun setTargetFps(fps: Int) {
    val caps = uiState.value.capabilities
    if (fps >= 120 && caps.supportedHighSpeedFps.isEmpty()) {
      showToast("Slow motion ${fps}fps tidak didukung perangkat ini")
      return
    }
    viewModelScope.launch {
      preferences.updateTargetFps(fps)
      rebindCurrent()
    }
  }

  // Pro Controls updates
  fun updateProControls(updated: ProControlsState) {
    proControlsFlow.value = updated
    cameraController.applyProControls(updated)
  }

  // Ultra-Wide 0.5x / 0.6x & Watermark settings
  fun setUltraWideMode(mode: UltraWideMode) {
    onUserInteraction()
    viewModelScope.launch {
      preferences.updateUltraWideMode(mode)
      rebindCurrent()
    }
  }

  fun setWatermarkEnabled(enabled: Boolean) {
    onUserInteraction()
    viewModelScope.launch { preferences.updateWatermarkEnabled(enabled) }
  }

  fun setWatermarkStyle(style: WatermarkStyle) {
    onUserInteraction()
    viewModelScope.launch { preferences.updateWatermarkStyle(style) }
  }

  fun setWatermarkText(text: String) {
    onUserInteraction()
    viewModelScope.launch { preferences.updateWatermarkText(text) }
  }

  fun setWatermarkPosition(position: WatermarkPosition) {
    onUserInteraction()
    viewModelScope.launch { preferences.updateWatermarkPosition(position) }
  }

  fun setWatermarkShowLensBadge(show: Boolean) {
    onUserInteraction()
    viewModelScope.launch { preferences.updateWatermarkShowLensBadge(show) }
  }

  fun setWatermarkShowTimestamp(show: Boolean) {
    onUserInteraction()
    viewModelScope.launch { preferences.updateWatermarkShowTimestamp(show) }
  }

  fun setWatermarkGlassAlpha(alpha: Float) {
    onUserInteraction()
    viewModelScope.launch { preferences.updateWatermarkGlassAlpha(alpha) }
  }

  // Live Photo settings updates
  fun setLiveAudioEnabled(enabled: Boolean) {
    onUserInteraction()
    if (enabled) {
      val hasAudio = ContextCompat.checkSelfPermission(
        appContext,
        Manifest.permission.RECORD_AUDIO,
      ) == PackageManager.PERMISSION_GRANTED
      if (!hasAudio) {
        showToast("Izin mikrofon diperlukan untuk merekam audio Foto Live")
        return
      }
    }
    viewModelScope.launch {
      preferences.updateLiveAudioEnabled(enabled)
      val st = uiState.value
      livePhotoEngine.setEnabled(
        isEnabled = st.mode == CameraMode.FOTO && st.settings.livePhotoEnabled,
        withAudio = enabled,
      )
    }
  }

  fun setSaveSeparateLiveVideo(enabled: Boolean) {
    onUserInteraction()
    viewModelScope.launch { preferences.updateSaveSeparateLiveVideo(enabled) }
  }

  fun setLiveHoldStillHintEnabled(enabled: Boolean) {
    onUserInteraction()
    viewModelScope.launch { preferences.updateLiveHoldStillHintEnabled(enabled) }
  }

  fun setLiveClipStabilizationEnabled(enabled: Boolean) {
    onUserInteraction()
    viewModelScope.launch { preferences.updateLiveClipStabilizationEnabled(enabled) }
  }

  // Gallery actions
  suspend fun extractLiveVideoFile(uri: Uri) = mediaRepository.extractEmbeddedMotionMp4(uri)

  suspend fun extractBounceFrames(mp4File: File) = mediaRepository.extractBounceFrames(mp4File)

  suspend fun buildLongExposureBitmap(mp4File: File) =
    mediaRepository.buildLongExposurePreview(mp4File)

  fun clearPlaybackCache() {
    viewModelScope.launch { mediaRepository.clearPlaybackCache() }
  }

  fun shareMedia(item: SoftCamMediaItem) {
    mediaRepository.shareMedia(item.uri, item.isVideo)
  }

  fun deleteMedia(item: SoftCamMediaItem) {
    viewModelScope.launch {
      mediaRepository.deleteMedia(item.uri)
    }
  }
}
