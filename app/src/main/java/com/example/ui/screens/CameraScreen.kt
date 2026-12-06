package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.R
import com.example.camera.CameraUiState
import com.example.camera.CameraViewModel
import com.example.camera.LutPreviewMode
import com.example.camera.ZoomSpringMath
import com.example.lut.LutAgslPreviewEffect
import com.example.lut.LutConstants
import com.example.media.GalleryScreen
import com.example.settings.CameraMode
import com.example.settings.EisMode
import com.example.settings.FlashModeOption
import com.example.settings.SmoothPreferencesSheet
import com.example.settings.SmoothUiQuality
import com.example.ui.lut.LutLibraryScreen
import com.example.ui.components.AspectRatioMask
import com.example.ui.components.CountdownOverlay
import com.example.ui.components.FloatingFluidWatermarkOverlay
import com.example.ui.components.FocusExposureOverlay
import com.example.ui.components.HoldStillHintPill
import com.example.ui.components.HorizonLevelOverlay
import com.example.ui.components.LiveHistogramOverlay
import com.example.ui.components.LivePulsingBadge
import com.example.ui.components.MacroIndicatorBadge
import com.example.ui.components.ModeSelector
import com.example.ui.components.RuleOfThirdsGrid
import com.example.ui.components.ShutterButton
import com.example.ui.components.ZoomDial
import com.example.ui.components.ZoomSelector
import com.example.ui.glass.GlassButton
import com.example.ui.glass.GlassPill
import com.example.ui.glass.GlassSurface
import com.example.ui.glass.LocalGlassQuality
import com.example.ui.icons.SfFlashIcon
import com.example.ui.icons.SfFlipCameraIcon
import com.example.ui.icons.SfLivePhotoIcon
import com.example.ui.theme.GlassSpecularTop
import com.example.ui.theme.IosRed
import com.example.ui.theme.IosYellow
import com.example.ui.theme.SoftCamBlack
import com.example.ui.theme.TabularNumericStyle
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.util.HapticFeedbackHelper
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

@Composable
fun CameraScreen(
  viewModel: CameraViewModel,
  state: CameraUiState,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current

  var hasCameraPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED,
    )
  }

  val permissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions(),
  ) { grants ->
    hasCameraPermission = grants[Manifest.permission.CAMERA] == true
  }

  LaunchedEffect(Unit) {
    if (!hasCameraPermission) {
      permissionLauncher.launch(
        arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
      )
    }
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME -> {
          hasCameraPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
          ) == PackageManager.PERMISSION_GRANTED
          viewModel.onResumeSensors()
        }
        Lifecycle.Event.ON_PAUSE -> viewModel.onPauseSensors()
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  if (!hasCameraPermission) {
    PermissionRequiredView(
      onRequest = {
        permissionLauncher.launch(
          arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
        )
      },
      onOpenSettings = {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
          data = Uri.fromParts("package", context.packageName, null)
        }
        context.startActivity(intent)
      },
    )
    return
  }

  val isGalleryOpen by viewModel.isGalleryOpen.collectAsStateWithLifecycle()

  Box(modifier = Modifier.fillMaxSize()) {
    CameraViewfinderContent(
      viewModel = viewModel,
      state = state,
      isGalleryOpen = isGalleryOpen,
    )

    AnimatedVisibility(
      visible = isGalleryOpen,
      enter = fadeIn(tween(180)),
      exit = fadeOut(tween(180)),
      modifier = Modifier
        .fillMaxSize()
        .zIndex(50f),
    ) {
      GalleryScreen(
        onClose = {
          Log.d("SoftCamGalleryExit", "CameraScreen GalleryScreen onClose -> setGalleryOpen(false)")
          viewModel.setGalleryOpen(false)
        },
      )
    }
  }
}

@Composable
private fun CameraViewfinderContent(
  viewModel: CameraViewModel,
  state: CameraUiState,
  isGalleryOpen: Boolean,
) {
  val lifecycleOwner = LocalLifecycleOwner.current
  val localContext = LocalContext.current
  val view = LocalView.current
  val haptic = remember { HapticFeedbackHelper() }
  val lensSwitchSnapshot by viewModel.lensSwitchSnapshot.collectAsStateWithLifecycle()
  val glassQuality = LocalGlassQuality.current

  LaunchedEffect(state.liveConfirmCounter) {
    if (state.liveConfirmCounter > 0) {
      haptic.confirm(view)
    }
  }
  LaunchedEffect(state.busyRejectCounter) {
    if (state.busyRejectCounter > 0) {
      haptic.tick(view)
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      viewModel.unbindCamera()
    }
  }

  DisposableEffect(state.isScreenFlashActive) {
    val window = localContext.findActivity()?.window
    if (window != null && state.isScreenFlashActive) {
      val prevBrightness = window.attributes.screenBrightness
      val params = window.attributes
      params.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
      window.attributes = params
      onDispose {
        val reset = window.attributes
        reset.screenBrightness = prevBrightness
        window.attributes = reset
      }
    } else {
      onDispose {}
    }
  }

  var viewfinderSize by remember { mutableStateOf(IntSize.Zero) }
  var previewView by remember { mutableStateOf<PreviewView?>(null) }
  var flipRotation by remember { mutableFloatStateOf(0f) }

  val animatedFlipDeg by animateFloatAsState(
    targetValue = flipRotation,
    animationSpec = spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow),
    label = "flip_rotation",
  )

  val smoothOffsetX = if (state.isRecording && state.settings.smoothFrameGyro) state.telemetry.smoothOffsetX else 0f
  val smoothOffsetY = if (state.isRecording && state.settings.smoothFrameGyro) state.telemetry.smoothOffsetY else 0f
  val smoothOffsetMag = kotlin.math.hypot(smoothOffsetX, smoothOffsetY)
  val smoothFrameScale = if (state.isRecording && state.settings.smoothFrameGyro && smoothOffsetMag > 0.5f) {
    (1.0f + (smoothOffsetMag / 40f).coerceIn(0.005f, 0.02f)).coerceAtMost(1.02f)
  } else {
    1.0f
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(SoftCamBlack)
      .onSizeChanged { viewfinderSize = it },
  ) {
    // Prepare optional AGSL RuntimeShader RenderEffect fallback on API 33+
    val agslStripBitmap = remember(state.activeLutData?.id, state.activeLutData?.gridSize) {
      val data = state.activeLutData
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && data != null) {
        LutAgslPreviewEffect.buildStripBitmap(data)
      } else {
        null
      }
    }
    val agslRenderEffect = remember(
      state.lutPreviewMode,
      state.activeLutData?.id,
      state.settings.lutIntensity,
      state.isComparingOriginal,
      agslStripBitmap,
    ) {
      val data = state.activeLutData
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        state.lutPreviewMode == LutPreviewMode.AGSL_FALLBACK &&
        !state.isComparingOriginal &&
        data != null &&
        agslStripBitmap != null
      ) {
        LutAgslPreviewEffect.createRenderEffect(data, agslStripBitmap, state.settings.lutIntensity)
          .asComposeRenderEffect()
      } else {
        null
      }
    }

    // Full-bleed CameraX PreviewView with WYSIWYG GLES SurfaceProcessor / AGSL fallback (never blurred live)
    AndroidView(
      factory = { ctx ->
        PreviewView(ctx).apply {
          implementationMode = PreviewView.ImplementationMode.PERFORMANCE
          scaleType = PreviewView.ScaleType.FILL_CENTER
          previewView = this
          viewModel.bindCamera(lifecycleOwner, this)
        }
      },
      modifier = Modifier
        .fillMaxSize()
        .graphicsLayer {
          scaleX = smoothFrameScale
          scaleY = smoothFrameScale
          translationX = smoothOffsetX
          translationY = smoothOffsetY
          renderEffect = agslRenderEffect
        },
    )

    // Subtle Focus Peaking edge highlight overlay when enabled by user
    if (state.settings.focusPeakingEnabled && state.focusPeakingOverlay != null && !state.focusPeakingOverlay.isRecycled) {
      Image(
        bitmap = state.focusPeakingOverlay.asImageBitmap(),
        contentDescription = stringResource(R.string.focus_peaking_title),
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
      )
    }

    // Static frozen bitmap crossfade mask during physical lens switch or camera flip
    AnimatedVisibility(
      visible = (state.isLensCrossfading || state.isSwitchingCamera) && lensSwitchSnapshot != null,
      enter = fadeIn(tween(40)),
      exit = fadeOut(tween(160)),
      modifier = Modifier.fillMaxSize(),
    ) {
      lensSwitchSnapshot?.let { snap ->
        val applyStaticBlur = glassQuality == SmoothUiQuality.FULL && !state.degradedGlassByPerf
        Image(
          bitmap = snap.asImageBitmap(),
          contentDescription = null,
          contentScale = ContentScale.Crop,
          modifier = Modifier
            .fillMaxSize()
            .then(if (applyStaticBlur) Modifier.blur(8.dp) else Modifier),
        )
      }
    }

    // Gesture surface over viewfinder: pinch-to-zoom (no restarts), tap-to-focus, AE/AF lock, swipe modes
    val latestMinZoom by rememberUpdatedState(state.capabilities.ultraWideMinZoom)
    val latestMaxZoom by rememberUpdatedState(state.capabilities.maxZoomRatio)
    val latestZoomStops by rememberUpdatedState(state.capabilities.availableZoomStops)
    val latestGalleryOpen by rememberUpdatedState(isGalleryOpen)
    Box(
      modifier = Modifier
        .fillMaxSize()
        .pointerInput(Unit) {
          awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            if (latestGalleryOpen) return@awaitEachGesture
            var pinchActive = false
            var startZoom = 1f
            var cumulativeScale = 1f
            while (true) {
              val event = awaitPointerEvent(PointerEventPass.Main)
              val pressed = event.changes.count { it.pressed }
              if (pressed == 0) {
                if (pinchActive) {
                  pinchActive = false
                  if (viewModel.snapPinchZoomToStopIfNear(latestZoomStops)) {
                    haptic.tick(view)
                  }
                }
                break
              }
              if (pressed >= 2) {
                if (!pinchActive) {
                  pinchActive = true
                  startZoom = viewModel.zoomRatio.value
                  cumulativeScale = 1f
                }
                val zoomChange = event.calculateZoom()
                if (zoomChange != 1f) {
                  cumulativeScale *= zoomChange
                  val next = ZoomSpringMath.computePinchZoom(
                    startZoom = startZoom,
                    cumulativeScale = cumulativeScale,
                    minZoom = latestMinZoom,
                    maxZoom = latestMaxZoom,
                  )
                  viewModel.setZoomContinuous(next)
                }
                event.changes.forEach { it.consume() }
              } else if (pinchActive) {
                pinchActive = false
                if (viewModel.snapPinchZoomToStopIfNear(latestZoomStops)) {
                  haptic.tick(view)
                }
              }
            }
          }
        }
        .pointerInput(viewfinderSize) {
          detectTapGestures(
            onTap = { offset ->
              if (!latestGalleryOpen && viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                viewModel.onTapToFocus(
                  normX = offset.x / viewfinderSize.width,
                  normY = offset.y / viewfinderSize.height,
                  lockAeAf = false,
                )
              }
            },
            onLongPress = { offset ->
              if (!latestGalleryOpen && viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                haptic.heavyLock(view)
                viewModel.onTapToFocus(
                  normX = offset.x / viewfinderSize.width,
                  normY = offset.y / viewfinderSize.height,
                  lockAeAf = true,
                )
              }
            },
          )
        }
        .pointerInput(state.mode) {
          var dragX = 0f
          detectHorizontalDragGestures(
            onDragEnd = { dragX = 0f },
            onDragCancel = { dragX = 0f },
          ) { _, dragAmount ->
            if (latestGalleryOpen) return@detectHorizontalDragGestures
            dragX += dragAmount
            val modes = CameraMode.entries
            val idx = modes.indexOf(state.mode)
            if (dragX > 120f && idx > 0) {
              dragX = 0f
              haptic.tick(view)
              viewModel.switchMode(modes[idx - 1])
            } else if (dragX < -120f && idx < modes.lastIndex) {
              dragX = 0f
              haptic.tick(view)
              viewModel.switchMode(modes[idx + 1])
            }
          }
        },
    )

    // Aspect ratio mask, 3x3 grid, focus reticle & exposure slider
    AspectRatioMask(aspectRatio = state.settings.aspectRatio)
    RuleOfThirdsGrid(visible = state.settings.showGrid)
    FocusExposureOverlay(
      reticle = state.focusReticle,
      evIndex = state.proControls.evIndex,
      evRange = state.capabilities.exposureCompRange,
      onExposureChange = viewModel::onExposureSliderChanged,
    )

    // Capture flash feedback (dark shutter blink when physical flash or no screen flash)
    if (state.captureFlashOverlay && !state.isScreenFlashActive) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(Color.Black.copy(alpha = 0.45f)),
      )
    }

    // Horizon Level centered
    HorizonLevelOverlay(
      visible = state.settings.showHorizonLevel,
      rollDegrees = state.telemetry.horizonRollDeg,
      modifier = Modifier.align(Alignment.Center),
    )

    // Live Histogram
    LiveHistogramOverlay(
      visible = state.settings.showHistogram,
      bins = state.histogramBins,
      modifier = Modifier
        .align(Alignment.TopEnd)
        .statusBarsPadding()
        .padding(top = 68.dp, end = 16.dp),
    )

    // Floating customizable Fluid Glass Watermark preview (tappable to customize)
    FloatingFluidWatermarkOverlay(
      settings = state.settings,
      zoomFlow = viewModel.zoomRatio,
      onTapWatermark = {
        haptic.tick(view)
        viewModel.setWatermarkSheetOpen(true)
      },
    )

    // Countdown overlay
    CountdownOverlay(remainingSeconds = state.countdownRemaining)

    // TOP FLOATING GLASS PILL (permanently visible)
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .statusBarsPadding()
        .padding(top = 10.dp)
        .align(Alignment.TopCenter),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      GlassPill(
        visible = state.isTopPillVisible,
        tintAlpha = 0.36f,
        horizontalPadding = 12.dp,
        verticalPadding = 6.dp,
        modifier = Modifier
          .widthIn(max = 560.dp)
          .padding(horizontal = 14.dp)
          .testTag("top_status_pill"),
      ) {
        // Left: Flash mode
        Box(
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(36.dp)
            .clip(CircleShape)
            .testTag("flash_button")
            .clickable {
              haptic.tick(view)
              viewModel.cycleFlash()
            },
          contentAlignment = Alignment.Center,
        ) {
          SfFlashIcon(
            mode = state.flashMode,
            tint = if (state.flashMode == FlashModeOption.ON) IosYellow else TextPrimary,
            size = 20.dp,
          )
        }

        // Center: Live Photo toggle, EIS pill, Recording Timer, Smoothcam shortcut
        if (state.isRecording) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
              .clip(RoundedCornerShape(999.dp))
              .background(IosRed)
              .padding(horizontal = 10.dp, vertical = 4.dp),
          ) {
            Box(
              modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(TextPrimary),
            )
            Text(
              text = formatDurationMs(state.recordingDurationMs),
              style = TabularNumericStyle.copy(fontSize = 12.sp, color = TextPrimary),
            )
          }
        } else {
          val liveEligible = state.mode == CameraMode.FOTO
          val liveActiveVisual = liveEligible && state.settings.livePhotoEnabled
          Box(
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .size(36.dp)
              .clip(CircleShape)
              .testTag("live_photo_button")
              .clickable {
                haptic.tick(view)
                viewModel.toggleLivePhoto()
              },
            contentAlignment = Alignment.Center,
          ) {
            SfLivePhotoIcon(
              active = liveActiveVisual,
              tint = when {
                liveActiveVisual -> IosYellow
                liveEligible -> TextSecondary
                else -> TextSecondary.copy(alpha = 0.38f)
              },
              size = 20.dp,
            )
          }

          val stabLabel = state.stabilizationPlan.pillLabel
          if (stabLabel != null && (state.mode == CameraMode.VIDEO || state.mode == CameraMode.CINEMATIC)) {
            Box(
              modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(Color.White.copy(alpha = 0.14f))
                .testTag("top_stabilization_pill")
                .clickable { viewModel.setSmoothSheetOpen(true) }
                .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
              Text(
                text = stabLabel,
                color = if (stabLabel.startsWith("Off", ignoreCase = true)) TextSecondary else IosYellow,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
              )
            }
          } else if (state.activeExtensionBadge != null) {
            Box(
              modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(IosYellow.copy(alpha = 0.20f))
                .border(0.75.dp, IosYellow.copy(alpha = 0.65f), RoundedCornerShape(999.dp))
                .testTag("top_extension_badge")
                .clickable { viewModel.setSmoothSheetOpen(true) }
                .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
              Text(
                text = state.activeExtensionBadge,
                color = IosYellow,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
              )
            }
          }
        }

        if (state.settings.selectedLutId != LutConstants.IDENTITY_LUT_ID) {
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(999.dp))
              .background(IosYellow.copy(alpha = 0.18f))
              .border(0.75.dp, IosYellow.copy(alpha = 0.6f), RoundedCornerShape(999.dp))
              .testTag("top_lut_indicator_pill")
              .clickable {
                haptic.tick(view)
                viewModel.setLutLibraryOpen(true)
              }
              .padding(horizontal = 8.dp, vertical = 3.dp),
          ) {
            Text(
              text = "LUT ${state.settings.lutIntensity}%",
              color = IosYellow,
              fontSize = 10.sp,
              fontWeight = FontWeight.Bold,
            )
          }
        }

        // Smoothcam shortcut icon
        Box(
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(36.dp)
            .clip(CircleShape)
            .testTag("smooth_shortcut_button")
            .clickable {
              haptic.tick(view)
              viewModel.setSmoothSheetOpen(true)
            },
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.Tune,
            contentDescription = stringResource(R.string.cd_smooth_preferences),
            tint = TextPrimary,
            modifier = Modifier.size(19.dp),
          )
        }

        // Right: Chevron quick settings toggle
        Box(
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(36.dp)
            .clip(CircleShape)
            .testTag("quick_settings_chevron")
            .clickable {
              haptic.tick(view)
              viewModel.toggleQuickSettings()
            },
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = if (state.isQuickSettingsOpen) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
            contentDescription = stringResource(R.string.cd_quick_settings),
            tint = TextPrimary,
            modifier = Modifier.size(22.dp),
          )
        }
      }

      // Live Photo pulsing indicator & hold-still hint
      LivePulsingBadge(visible = state.isLiveBadgePulsing)
      HoldStillHintPill(visible = state.showHoldStillHint)

      if (state.isNightCaptureActive) {
        GlassSurface(shape = RoundedCornerShape(999.dp), tintAlpha = 0.55f) {
          Text(
            text = stringResource(R.string.photo_night_capturing),
            color = IosYellow,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
          )
        }
      } else if (state.isSteadyWaitActive) {
        GlassSurface(shape = RoundedCornerShape(999.dp), tintAlpha = 0.50f) {
          Text(
            text = stringResource(R.string.photo_steady_wait),
            color = TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
          )
        }
      }

      DigitalZoomHintBadge(
        zoomFlow = viewModel.zoomRatio,
        threshold = state.capabilities.opticalZoomThreshold,
        visibleWhenPanelClosed = !state.isQuickSettingsOpen,
      )

      if (state.focusReticle?.locked == true) {
        GlassSurface(shape = RoundedCornerShape(999.dp), tintAlpha = 0.50f) {
          Text(
            text = stringResource(R.string.focus_locked_badge),
            color = IosYellow,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }

      if (state.settings.showIspDebugBadge && state.ispVerification != null) {
        GlassSurface(shape = RoundedCornerShape(999.dp), tintAlpha = 0.58f) {
          Text(
            text = state.ispVerification.summaryText,
            color = if (state.ispVerification.allMatched) TextPrimary else IosYellow,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }

      if (state.lutPreviewMode == LutPreviewMode.CPU_APPROX_FALLBACK &&
        state.settings.selectedLutId != LutConstants.IDENTITY_LUT_ID
      ) {
        GlassSurface(
          shape = RoundedCornerShape(999.dp),
          tintAlpha = 0.45f,
        ) {
          Text(
            text = stringResource(R.string.lut_preview_approx),
            color = TextSecondary,
            fontSize = 10.5.sp,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }

      if (state.proControls.enabled &&
        state.proControls.rawDngEnabled &&
        state.settings.selectedLutId != LutConstants.IDENTITY_LUT_ID
      ) {
        GlassSurface(
          shape = RoundedCornerShape(999.dp),
          tintAlpha = 0.45f,
        ) {
          Text(
            text = stringResource(R.string.lut_raw_note),
            color = IosYellow,
            fontSize = 10.5.sp,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }

      // Quick Settings top-down glass panel
      QuickSettingsPanel(
        visible = state.isQuickSettingsOpen,
        settings = state.settings,
        supportsUltraHdr = state.capabilities.supportsUltraHdr,
        luts = state.luts,
        recentLutIds = state.recentLutIds,
        onSelectAspect = viewModel::setAspectRatio,
        onSelectTimer = viewModel::setTimerSeconds,
        onSelectLut = viewModel::selectLut,
        onSelectLutIntensity = viewModel::setLutIntensity,
        onOpenLutLibrary = { viewModel.setLutLibraryOpen(true) },
        onToggleGrid = { viewModel.setShowGrid(!state.settings.showGrid) },
        onToggleHorizon = { viewModel.setShowHorizon(!state.settings.showHorizonLevel) },
        onToggleHistogram = { viewModel.setShowHistogram(!state.settings.showHistogram) },
        onToggleHdr = { viewModel.setHdrEnabled(!state.settings.hdrEnabled) },
        onSelectFormat = viewModel::setPhotoFormat,
        onSelectUltraWideMode = viewModel::setUltraWideMode,
        onOpenWatermarkSettings = { viewModel.setWatermarkSheetOpen(true) },
        onOpenSmoothPreferences = { viewModel.setSmoothSheetOpen(true) },
      )

      // Toast / Error glass pill
      AnimatedVisibility(
        visible = state.toastMessage != null,
        enter = fadeIn(),
        exit = fadeOut(),
      ) {
        GlassSurface(
          shape = RoundedCornerShape(999.dp),
          tintAlpha = 0.56f,
          modifier = Modifier
            .padding(horizontal = 24.dp)
            .clickable { viewModel.dismissToast() },
        ) {
          Text(
            text = state.toastMessage.orEmpty(),
            color = TextPrimary,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
          )
        }
      }
    }

    // BOTTOM FLOATING CONTROLS (Zoom Selector + Dial + Shutter Row + Mode Selector)
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(bottom = 14.dp)
        .align(Alignment.BottomCenter)
        .widthIn(max = 560.dp)
        .pointerInput(Unit) {
          var dragY = 0f
          detectVerticalDragGestures(
            onDragEnd = { dragY = 0f },
            onDragCancel = { dragY = 0f },
          ) { _, dragAmount ->
            dragY += dragAmount
            if (dragY < -70f) {
              dragY = 0f
              haptic.tick(view)
              viewModel.setProSheetOpen(true)
            }
          }
        },
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      MacroIndicatorBadge(visible = state.isMacroActive)

      ZoomDial(
        visible = state.isZoomDialOpen,
        zoomFlow = viewModel.zoomRatio,
        minZoom = state.capabilities.ultraWideMinZoom,
        maxZoom = state.capabilities.maxZoomRatio,
        zoomStops = state.capabilities.availableZoomStops,
        onZoomChange = viewModel::setZoomContinuous,
        onDismiss = { viewModel.setZoomDialOpen(false) },
      )

      if (!state.isZoomDialOpen) {
        ZoomSelector(
          zoomStops = state.capabilities.availableZoomStops,
          zoomFlow = viewModel.zoomRatio,
          minZoom = state.capabilities.ultraWideMinZoom,
          maxZoom = state.capabilities.maxZoomRatio,
          onSelectStop = viewModel::selectZoomStop,
          onOpenDial = { viewModel.setZoomDialOpen(true) },
          onContinuousDragZoom = viewModel::setZoomContinuous,
          onCloseDial = { viewModel.setZoomDialOpen(false) },
        )
      }

      // Main Shutter Row: Gallery Thumb | Shutter | Flip Camera
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 28.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        // Gallery thumbnail (shows instant still preview while Live Photo finishes encoding)
        val latestMedia = state.galleryItems.firstOrNull()
        val livePendingThumb = state.livePreviewThumbnail
        GlassButton(
          onClick = { viewModel.setGalleryOpen(true) },
          size = 52.dp,
          modifier = Modifier.testTag("gallery_thumb_button"),
        ) {
          when {
            livePendingThumb != null -> {
              Box(modifier = Modifier.fillMaxSize()) {
                Image(
                  bitmap = livePendingThumb.asImageBitmap(),
                  contentDescription = stringResource(R.string.cd_gallery_thumb),
                  contentScale = ContentScale.Crop,
                  modifier = Modifier
                    .fillMaxSize()
                    .padding(3.dp)
                    .clip(CircleShape),
                )
                Box(
                  modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(IosYellow)
                    .border(1.dp, SoftCamBlack, CircleShape),
                )
              }
            }
            latestMedia != null -> {
              Box(modifier = Modifier.fillMaxSize()) {
                AsyncImage(
                  model = latestMedia.uri,
                  contentDescription = stringResource(R.string.cd_gallery_thumb),
                  contentScale = ContentScale.Crop,
                  modifier = Modifier
                    .fillMaxSize()
                    .padding(3.dp)
                    .clip(CircleShape),
                )
                if (latestMedia.isMotionPhoto) {
                  Box(
                    modifier = Modifier
                      .align(Alignment.BottomEnd)
                      .padding(4.dp)
                      .size(9.dp)
                      .clip(CircleShape)
                      .background(IosYellow)
                      .border(1.dp, SoftCamBlack, CircleShape),
                  )
                }
              }
            }
            else -> {
              Icon(
                imageVector = Icons.Rounded.PhotoLibrary,
                contentDescription = stringResource(R.string.cd_gallery_thumb),
                tint = TextPrimary,
                modifier = Modifier.size(22.dp),
              )
            }
          }
        }

        ShutterButton(
          mode = state.mode,
          isRecording = state.isRecording,
          isCapturing = state.isCapturing || state.isCapturingPano,
          panoProgress = state.panoProgress,
          onClick = {
            haptic.tick(view)
            viewModel.onShutterPressed()
          },
        )

        // Flip Camera button with 180 deg spring rotation
        GlassButton(
          onClick = {
            flipRotation += 180f
            viewModel.switchCameraFacing()
          },
          size = 52.dp,
          modifier = Modifier.testTag("switch_camera_button"),
        ) {
          SfFlipCameraIcon(
            tint = TextPrimary,
            size = 24.dp,
            modifier = Modifier.graphicsLayer { rotationZ = animatedFlipDeg },
          )
        }
      }

      // Pro swipe-up subtle handle + ModeSelector
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = if (state.proControls.enabled) "PRO AKTIF" else "▲ PRO",
          color = if (state.proControls.enabled) IosYellow else TextSecondary,
          fontSize = 10.sp,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .testTag("pro_controls_pill")
            .clickable { viewModel.setProSheetOpen(true) }
            .padding(horizontal = 10.dp, vertical = 3.dp),
        )
      }

      ModeSelector(
        selectedMode = state.mode,
        onSelectMode = viewModel::switchMode,
      )
    }

    // Bottom sheets: Smoothcam Preferences & Pro Controls
    if (state.isSmoothSheetOpen) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(Color.Black.copy(alpha = 0.45f))
          .clickable { viewModel.setSmoothSheetOpen(false) },
        contentAlignment = Alignment.BottomCenter,
      ) {
        SmoothPreferencesSheet(
          settings = state.settings,
          capabilities = state.capabilities,
          stabilizationPlan = state.stabilizationPlan,
          luts = state.luts,
          onOpenLutLibrary = { viewModel.setLutLibraryOpen(true) },
          onSelectLutIntensity = viewModel::setLutIntensity,
          onSelectPreset = viewModel::applySmoothPreset,
          onSelectZoomSpeed = viewModel::setSmoothZoomSpeed,
          onChangeFocusDuration = viewModel::setSmoothFocusDuration,
          onToggleExposureRamp = viewModel::setSmoothExposureRamp,
          onToggleFrameGyro = viewModel::setSmoothFrameGyro,
          onSelectUiQuality = viewModel::setSmoothUiQuality,
          onSelectFps = viewModel::setTargetFps,
          onSelectEisMode = viewModel::setEisMode,
          onSelectPhotoQualityPreset = viewModel::setPhotoQualityPreset,
          onSelectPhotoFormat = viewModel::setPhotoFormat,
          onToggleAutoNightMode = viewModel::setAutoNightModeEnabled,
          onToggleSmartHoldStill = viewModel::setSmartHoldStillEnabled,
          onToggleMaxResolution = viewModel::setMaxResolutionEnabled,
          onSelectSharpnessLevel = viewModel::setSharpnessLevel,
          onToggleHeic10Bit = viewModel::setHeic10BitEnabled,
          onToggleFocusPeaking = viewModel::setFocusPeakingEnabled,
          onToggleShowIspDebug = viewModel::setShowIspDebugBadge,
          onSelectVideoResolution = viewModel::setVideoResolution,
          onSelectVideoPriority = viewModel::setVideoPriority,
          onToggleSaveSpaceHevc = viewModel::setSaveSpaceHevcEnabled,
          onToggleHdr10Video = viewModel::setHdr10VideoEnabled,
          onToggleSoftwareStab = viewModel::setSoftwareStabEnabled,
          onToggleLiveAudio = viewModel::setLiveAudioEnabled,
          onToggleSeparateLiveVideo = viewModel::setSaveSeparateLiveVideo,
          onToggleHoldStillHint = viewModel::setLiveHoldStillHintEnabled,
          onToggleLiveClipStabilization = viewModel::setLiveClipStabilizationEnabled,
          onDismiss = { viewModel.setSmoothSheetOpen(false) },
          modifier = Modifier.clickable(enabled = false) {},
        )
      }
    }

    if (state.isProSheetOpen) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(Color.Black.copy(alpha = 0.45f))
          .clickable { viewModel.setProSheetOpen(false) },
        contentAlignment = Alignment.BottomCenter,
      ) {
        ProControlsSheet(
          pro = state.proControls,
          capabilities = state.capabilities,
          onUpdate = viewModel::updateProControls,
          onDismiss = { viewModel.setProSheetOpen(false) },
          modifier = Modifier.clickable(enabled = false) {},
        )
      }
    }

    if (state.isWatermarkSheetOpen) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(Color.Black.copy(alpha = 0.45f))
          .clickable { viewModel.setWatermarkSheetOpen(false) },
        contentAlignment = Alignment.BottomCenter,
      ) {
        WatermarkSettingsSheet(
          settings = state.settings,
          zoomFlow = viewModel.zoomRatio,
          onToggleEnabled = viewModel::setWatermarkEnabled,
          onSelectStyle = viewModel::setWatermarkStyle,
          onChangeText = viewModel::setWatermarkText,
          onSelectPosition = viewModel::setWatermarkPosition,
          onToggleLensBadge = viewModel::setWatermarkShowLensBadge,
          onToggleTimestamp = viewModel::setWatermarkShowTimestamp,
          onChangeGlassAlpha = viewModel::setWatermarkGlassAlpha,
          onDismiss = { viewModel.setWatermarkSheetOpen(false) },
          modifier = Modifier.clickable(enabled = false) {},
        )
      }
    }

    // Full-screen warm-white illumination for front camera Screen Flash (Foto & Foto Live)
    if (state.isScreenFlashActive) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(Color(0xFFFFF8E8))
          .testTag("screen_flash_overlay"),
      )
    }

    // Full-screen Fluid Glass LUT Library overlay
    AnimatedVisibility(
      visible = state.isLutLibraryOpen,
      enter = fadeIn(),
      exit = fadeOut(),
    ) {
      LutLibraryScreen(
        luts = state.luts,
        selectedLutId = state.settings.selectedLutId,
        lutIntensity = state.settings.lutIntensity,
        isComparingOriginal = state.isComparingOriginal,
        isImporting = state.isImportingLut,
        feedbackMessage = state.lutFeedbackMessage,
        loadThumbnail = viewModel::loadLutThumbnail,
        resolveInternalPath = viewModel::internalLutPath,
        onSelectLut = viewModel::selectLut,
        onSelectIntensity = viewModel::setLutIntensity,
        onComparingChange = viewModel::setComparingOriginal,
        onToggleFavorite = viewModel::toggleLutFavorite,
        onRenameLut = viewModel::renameLut,
        onDeleteLut = viewModel::deleteLut,
        onImportUris = viewModel::importLuts,
        onDismissFeedback = viewModel::dismissLutFeedback,
        onClose = { viewModel.setLutLibraryOpen(false) },
      )
    }
  }
}

@Composable
private fun DigitalZoomHintBadge(
  zoomFlow: StateFlow<Float>,
  threshold: Float,
  visibleWhenPanelClosed: Boolean,
) {
  val zoomState = zoomFlow.collectAsStateWithLifecycle()
  val visible by remember(threshold, visibleWhenPanelClosed) {
    derivedStateOf {
      visibleWhenPanelClosed && zoomState.value > threshold + 0.1f
    }
  }
  AnimatedVisibility(
    visible = visible,
    enter = fadeIn(tween(140)),
    exit = fadeOut(tween(140)),
  ) {
    GlassSurface(shape = RoundedCornerShape(999.dp), tintAlpha = 0.42f) {
      Text(
        text = stringResource(R.string.photo_digital_zoom_hint),
        color = TextSecondary,
        fontSize = 10.5.sp,
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
      )
    }
  }
}

@Composable
private fun PermissionRequiredView(
  onRequest: () -> Unit,
  onOpenSettings: () -> Unit,
) {
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(SoftCamBlack)
      .padding(24.dp),
    contentAlignment = Alignment.Center,
  ) {
    GlassSurface(
      shape = RoundedCornerShape(28.dp),
      tintAlpha = 0.48f,
    ) {
      Column(
        modifier = Modifier
          .padding(24.dp)
          .widthIn(max = 400.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        SfLivePhotoIcon(active = true, tint = IosYellow, size = 44.dp)
        Text(
          text = stringResource(R.string.permission_camera_title),
          color = TextPrimary,
          fontSize = 19.sp,
          fontWeight = FontWeight.SemiBold,
          textAlign = TextAlign.Center,
        )
        Text(
          text = stringResource(R.string.permission_camera_desc),
          color = TextSecondary,
          fontSize = 14.sp,
          textAlign = TextAlign.Center,
        )
        Text(
          text = stringResource(R.string.permission_audio_desc),
          color = TextSecondary.copy(alpha = 0.75f),
          fontSize = 12.sp,
          textAlign = TextAlign.Center,
        )
        Button(
          onClick = onRequest,
          colors = ButtonDefaults.buttonColors(containerColor = IosYellow, contentColor = SoftCamBlack),
          shape = RoundedCornerShape(999.dp),
          modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize(),
        ) {
          Text(stringResource(R.string.permission_grant_button), fontWeight = FontWeight.SemiBold)
        }
        Text(
          text = stringResource(R.string.permission_settings_button),
          color = IosYellow,
          fontSize = 13.sp,
          modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable { onOpenSettings() }
            .padding(10.dp),
        )
      }
    }
  }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}

private fun formatDurationMs(ms: Long): String {
  val totalSec = (ms / 1000L).coerceAtLeast(0L)
  val mins = totalSec / 60L
  val secs = totalSec % 60L
  return String.format(Locale.US, "%02d:%02d", mins, secs)
}
