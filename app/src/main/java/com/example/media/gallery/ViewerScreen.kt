package com.example.media.gallery

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.zIndex
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.exifinterface.media.ExifInterface
import com.example.media.StillImageProcessor
import com.example.R
import com.example.media.SoftCamMediaItem
import com.example.settings.SmoothUiQuality
import com.example.ui.glass.GlassPill
import com.example.ui.glass.GlassSurface
import com.example.ui.glass.LocalGlassQuality
import com.example.ui.icons.SfChevronBackIcon
import com.example.ui.icons.SfEllipsisIcon
import com.example.ui.icons.SfHeartIcon
import com.example.ui.icons.SfInfoCircleIcon
import com.example.ui.icons.SfLivePhotoIcon
import com.example.ui.icons.SfPauseIcon
import com.example.ui.icons.SfPlayIcon
import com.example.ui.icons.SfShareIcon
import com.example.ui.icons.SfSpeakerIcon
import com.example.ui.icons.SfTrashIcon
import com.example.ui.theme.IosRed
import com.example.ui.theme.IosYellow
import com.example.ui.theme.SoftCamBlack
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.util.HapticFeedbackHelper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.abs

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ViewerScreen(
  items: List<SoftCamMediaItem>,
  initialIndex: Int,
  defaultLiveEffect: LiveEffectMode,
  hasShownLiveHint: Boolean,
  sourceBoundsProvider: (uriString: String) -> Rect?,
  onPageChanged: (Int) -> Unit,
  onPrepareLiveAssets: suspend (SoftCamMediaItem) -> LiveMediaPreparedAssets,
  onLoadBounceFrames: suspend (SoftCamMediaItem) -> List<Bitmap>,
  onLoadBounceVideo: suspend (SoftCamMediaItem) -> File? = { null },
  onLoadLongExposure: suspend (SoftCamMediaItem) -> Bitmap?,
  onUpdateDefaultLiveEffect: (LiveEffectMode) -> Unit,
  onLiveHintShown: () -> Unit,
  onToggleFavorite: (SoftCamMediaItem) -> Unit,
  onShare: (SoftCamMediaItem) -> Unit,
  onSaveCopy: (SoftCamMediaItem) -> Unit,
  onOpenInfo: (SoftCamMediaItem) -> Unit,
  onRequestDelete: (SoftCamMediaItem) -> Unit,
  onDismiss: () -> Unit,
  onExitToCamera: () -> Unit = onDismiss,
  modifier: Modifier = Modifier,
) {
  if (items.isEmpty()) {
    LaunchedEffect(Unit) { onDismiss() }
    return
  }

  val context = LocalContext.current
  val view = LocalView.current
  val scope = rememberCoroutineScope()
  val haptic = remember { HapticFeedbackHelper() }
  val density = LocalDensity.current
  val quality = LocalGlassQuality.current

  val pagerState = rememberPagerState(
    initialPage = initialIndex.coerceIn(0, items.lastIndex),
    pageCount = { items.size },
  )

  LaunchedEffect(pagerState.currentPage) {
    onPageChanged(pagerState.currentPage)
  }

  val currentItem = items.getOrNull(pagerState.currentPage) ?: items.first()

  var chromeVisible by remember { mutableStateOf(true) }
  var liveMenuOpen by remember { mutableStateOf(false) }
  var overflowMenuOpen by remember { mutableStateOf(false) }
  var isZoomed by remember { mutableStateOf(false) }
  var showOneTimeHint by remember { mutableStateOf(false) }

  // Per-session effect map per item URI, initialized lazily from persisted defaultLiveEffect
  val sessionEffects = remember { mutableStateMapOf<String, LiveEffectMode>() }
  val activeLiveEffect = sessionEffects[currentItem.uri.toString()] ?: defaultLiveEffect

  var isMuted by remember { mutableStateOf(false) }
  val playingStateByUri = remember { mutableStateMapOf<String, Boolean>() }
  val loadingEffectByUri = remember { mutableStateMapOf<String, Boolean>() }
  val preparedAssetsByUri = remember { mutableStateMapOf<String, LiveMediaPreparedAssets>() }

  // Toggle system bars when chromeVisible hides/shows
  DisposableEffect(chromeVisible) {
    val window = context.findActivityWindow()
    if (window != null) {
      val controller = WindowCompat.getInsetsController(window, view)
      controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
      if (chromeVisible) {
        controller.show(WindowInsetsCompat.Type.systemBars())
      } else {
        controller.hide(WindowInsetsCompat.Type.systemBars())
      }
    }
    onDispose {
      val win = context.findActivityWindow()
      if (win != null) {
        WindowCompat.getInsetsController(win, view).show(WindowInsetsCompat.Type.systemBars())
      }
    }
  }

  // One-time Live Photo hint banner
  LaunchedEffect(currentItem.uri, currentItem.isMotionPhoto, hasShownLiveHint) {
    if (currentItem.isMotionPhoto && !hasShownLiveHint) {
      showOneTimeHint = true
      onLiveHintShown()
      delay(2800L)
      showOneTimeHint = false
    }
  }

  // Shared-bounds open/close spring animation
  val openProgress = remember { Animatable(0f) }
  var isClosing by remember { mutableStateOf(false) }
  var dismissDragOffset by remember { mutableStateOf(Offset.Zero) }
  val dismissThresholdPx = with(density) { 140.dp.toPx() }

  LaunchedEffect(Unit) {
    if (quality == SmoothUiQuality.OFF) {
      openProgress.snapTo(1f)
    } else {
      openProgress.animateTo(
        targetValue = 1f,
        animationSpec = spring(dampingRatio = 0.84f, stiffness = Spring.StiffnessMediumLow),
      )
    }
  }

  var predictiveBackProgress by remember { mutableFloatStateOf(0f) }

  fun performAnimatedDismiss() {
    if (isClosing) {
      Log.d("SoftCamGalleryExit", "Viewer performAnimatedDismiss ignored: already closing")
      return
    }
    Log.d("SoftCamGalleryExit", "Viewer performAnimatedDismiss started for ${currentItem.displayName}")
    isClosing = true
    chromeVisible = false
    liveMenuOpen = false
    overflowMenuOpen = false
    scope.launch {
      try {
        if (quality != SmoothUiQuality.OFF && sourceBoundsProvider(currentItem.uri.toString()) != null) {
          withTimeoutOrNull(GalleryBackNavigator.DEFAULT_DISMISS_TIMEOUT_MS) {
            openProgress.animateTo(
              targetValue = 0f,
              animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMedium),
            )
          }
        }
        Log.d("SoftCamGalleryExit", "Viewer calling onDismiss()")
        onDismiss()
      } finally {
        if (openProgress.value > 0.05f) {
          chromeVisible = true
        }
        isClosing = false
        dismissDragOffset = Offset.Zero
        predictiveBackProgress = 0f
      }
    }
  }

  BackHandler(enabled = overflowMenuOpen || liveMenuOpen) {
    when {
      overflowMenuOpen -> overflowMenuOpen = false
      liveMenuOpen -> liveMenuOpen = false
    }
  }

  PredictiveBackHandler(enabled = !overflowMenuOpen && !liveMenuOpen && !isClosing) { progress ->
    try {
      progress.collect { backEvent ->
        predictiveBackProgress = backEvent.progress.coerceIn(0f, 1f)
      }
      performAnimatedDismiss()
    } catch (_: CancellationException) {
      predictiveBackProgress = 0f
    }
  }

  val dragFraction = (abs(dismissDragOffset.y) / (dismissThresholdPx * 2.2f)).coerceIn(0f, 1f)
  val backFraction = predictiveBackProgress.coerceIn(0f, 1f)
  val combinedDismissFraction = maxOf(dragFraction, backFraction)
  val backdropAlpha = (openProgress.value * (1f - combinedDismissFraction * 0.85f)).coerceIn(0f, 1f)

  BoxWithConstraints(
    modifier = modifier
      .fillMaxSize()
      .background(SoftCamBlack.copy(alpha = backdropAlpha))
      .testTag("gallery_viewer_screen"),
  ) {
    val rootW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
    val rootH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
    val srcRect = sourceBoundsProvider(currentItem.uri.toString())
    val t = openProgress.value
    val enterScale = if (srcRect != null && !srcRect.isEmpty) {
      val baseScale = (maxOf(srcRect.width, srcRect.height) / minOf(rootW, rootH)).coerceIn(0.18f, 1f)
      baseScale + (1f - baseScale) * t
    } else {
      0.92f + 0.08f * t
    }
    val enterTransX = if (srcRect != null && !srcRect.isEmpty) {
      (srcRect.center.x - rootW / 2f) * (1f - t)
    } else 0f
    val enterTransY = if (srcRect != null && !srcRect.isEmpty) {
      (srcRect.center.y - rootH / 2f) * (1f - t)
    } else 0f

    val dragScale = (1f - combinedDismissFraction * 0.28f).coerceIn(0.70f, 1f)

    Box(
      modifier = Modifier
        .fillMaxSize()
        .graphicsLayer {
          scaleX = enterScale * dragScale
          scaleY = enterScale * dragScale
          translationX = enterTransX + dismissDragOffset.x
          translationY = enterTransY + dismissDragOffset.y
          alpha = t.coerceIn(0f, 1f)
        },
    ) {
      HorizontalPager(
        state = pagerState,
        pageSpacing = 16.dp,
        beyondViewportPageCount = 1,
        userScrollEnabled = !isZoomed && !liveMenuOpen && !overflowMenuOpen,
        modifier = Modifier.fillMaxSize(),
      ) { page ->
        val pageItem = items[page]
        val isActivePage = page == pagerState.currentPage && !isClosing
        val pageEffect = sessionEffects[pageItem.uri.toString()] ?: defaultLiveEffect

        ViewerPageContent(
          item = pageItem,
          isActivePage = isActivePage,
          liveEffect = pageEffect,
          isMuted = isMuted,
          onToggleChrome = {
            if (liveMenuOpen) {
              liveMenuOpen = false
            } else if (overflowMenuOpen) {
              overflowMenuOpen = false
            } else {
              chromeVisible = !chromeVisible
            }
          },
          onZoomStateChanged = { zoomed ->
            if (isActivePage) isZoomed = zoomed
          },
          onDismissDragUpdate = { offset ->
            if (isActivePage) dismissDragOffset = offset
          },
          onDismissDragEnd = { shouldDismiss ->
            if (shouldDismiss) {
              performAnimatedDismiss()
            } else {
              dismissDragOffset = Offset.Zero
            }
          },
          onPrepareLiveAssets = {
            val assets = onPrepareLiveAssets(pageItem)
            preparedAssetsByUri[pageItem.uri.toString()] = assets
            assets
          },
          onLoadBounceFrames = { onLoadBounceFrames(pageItem) },
          onLoadBounceVideo = { onLoadBounceVideo(pageItem) },
          onLoadLongExposure = { onLoadLongExposure(pageItem) },
          onPlayingStateChanged = { playing ->
            playingStateByUri[pageItem.uri.toString()] = playing
          },
          onEffectLoadingChanged = { loading ->
            loadingEffectByUri[pageItem.uri.toString()] = loading
          },
          onToggleMute = { isMuted = !isMuted },
        )
      }
    }

    // Dismiss scrim for menus
    GlassMenuOverlayScrim(
      visible = liveMenuOpen || overflowMenuOpen,
      onDismiss = {
        liveMenuOpen = false
        overflowMenuOpen = false
      },
    ) {}

    // TOP CHROME: Back chevron, 2-line iOS Date Header, direct Kamera pill + Overflow menu (...)
    AnimatedVisibility(
      visible = chromeVisible && !isClosing && dismissDragOffset == Offset.Zero,
      enter = fadeIn(tween(180)),
      exit = fadeOut(tween(160)),
      modifier = Modifier
        .align(Alignment.TopCenter)
        .zIndex(20f),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .displayCutoutPadding()
          .statusBarsPadding()
          .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Box(modifier = Modifier.fillMaxWidth()) {
          // Left: Back Chevron (56dp hitbox wrapping 46dp glass button; long-press goes straight to camera)
          val cdViewerBack = stringResource(R.string.cd_viewer_back)
          Box(
            modifier = Modifier
              .align(Alignment.CenterStart)
              .size(56.dp)
              .minimumInteractiveComponentSize()
              .clip(CircleShape)
              .semantics { contentDescription = cdViewerBack }
              .combinedClickable(
                onClick = {
                  haptic.tick(view)
                  performAnimatedDismiss()
                },
                onLongClick = {
                  haptic.confirm(view)
                  Log.d("SoftCamGalleryExit", "Viewer back button long-pressed -> exit to camera")
                  onExitToCamera()
                },
              )
              .testTag("viewer_back_button"),
            contentAlignment = Alignment.Center,
          ) {
            GlassSurface(
              shape = CircleShape,
              tintAlpha = 0.44f,
              tintColor = Color(0xFF1C1C1E),
              blurRadius = 20.dp,
              enableTouchMorph = false,
              modifier = Modifier.size(46.dp),
            ) {
              Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                SfChevronBackIcon(
                  tint = TextPrimary,
                  size = 19.dp,
                )
              }
            }
          }

          // Center: iOS 2-line Date & Time pill (bounded width to avoid overlapping right controls)
          GlassSurface(
            shape = CircleShape,
            tintAlpha = 0.42f,
            tintColor = Color(0xFF1C1C1E),
            blurRadius = 20.dp,
            modifier = Modifier
              .align(Alignment.Center)
              .widthIn(max = 164.dp),
          ) {
            Column(
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Text(
                text = GalleryDateFormatter.formatViewerDateHeader(currentItem.dateAddedSec),
                color = TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
              )
              val timeStr = GalleryDateFormatter.formatViewerTime(currentItem.dateAddedSec)
              if (timeStr.isNotEmpty()) {
                Text(
                  text = timeStr,
                  color = TextSecondary,
                  fontSize = 11.sp,
                  maxLines = 1,
                )
              }
            }
          }

          // Right: Direct-to-camera shortcut pill + Overflow (...) menu
          Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            GlassSurface(
              shape = CircleShape,
              tintAlpha = 0.44f,
              tintColor = Color(0xFF1C1C1E),
              blurRadius = 20.dp,
              enableTouchMorph = false,
              modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .clickable {
                  haptic.tick(view)
                  Log.d("SoftCamGalleryExit", "Viewer Kamera pill clicked -> exit to camera")
                  onExitToCamera()
                }
                .testTag("viewer_exit_camera_button"),
            ) {
              Box(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
              ) {
                Text(
                  text = stringResource(R.string.viewer_camera_shortcut),
                  color = TextPrimary,
                  fontSize = 12.5.sp,
                  fontWeight = FontWeight.SemiBold,
                )
              }
            }

            Box(
              modifier = Modifier
                .size(52.dp)
                .minimumInteractiveComponentSize()
                .clip(CircleShape)
                .clickable {
                  haptic.tick(view)
                  liveMenuOpen = false
                  overflowMenuOpen = !overflowMenuOpen
                }
                .testTag("viewer_more_button"),
              contentAlignment = Alignment.Center,
            ) {
              GlassSurface(
                shape = CircleShape,
                tintAlpha = 0.44f,
                tintColor = Color(0xFF1C1C1E),
                blurRadius = 20.dp,
                enableTouchMorph = false,
                modifier = Modifier.size(46.dp),
              ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                  SfEllipsisIcon(tint = TextPrimary, size = 20.dp)
                }
              }
            }
          }
        }

        // Row below top bar: Top-left LIVE effect pill (Motion Photo only) & Overflow dropdown
        Box(modifier = Modifier.fillMaxWidth()) {
          if (currentItem.isMotionPhoto) {
            Column(
              modifier = Modifier.align(Alignment.TopStart),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              LiveEffectPill(
                activeEffect = activeLiveEffect,
                isPlaying = playingStateByUri[currentItem.uri.toString()] == true,
                isLoadingEffect = loadingEffectByUri[currentItem.uri.toString()] == true,
                hasAudio = preparedAssetsByUri[currentItem.uri.toString()]?.hasAudio == true,
                isMuted = isMuted,
                onToggleMenu = {
                  overflowMenuOpen = false
                  liveMenuOpen = !liveMenuOpen
                },
                onToggleMute = { isMuted = !isMuted },
              )

              LiveEffectMenu(
                visible = liveMenuOpen,
                selectedEffect = activeLiveEffect,
                onSelectEffect = { chosen ->
                  sessionEffects[currentItem.uri.toString()] = chosen
                  onUpdateDefaultLiveEffect(chosen)
                  liveMenuOpen = false
                },
              )
            }
          }

          ViewerOverflowMenu(
            visible = overflowMenuOpen,
            onInfo = {
              overflowMenuOpen = false
              onOpenInfo(currentItem)
            },
            onShare = {
              overflowMenuOpen = false
              onShare(currentItem)
            },
            onSaveCopy = {
              overflowMenuOpen = false
              onSaveCopy(currentItem)
            },
            onDelete = {
              overflowMenuOpen = false
              onRequestDelete(currentItem)
            },
            modifier = Modifier.align(Alignment.TopEnd),
          )
        }
      }
    }

    // BOTTOM CHROME: One-time Live hint + Filmstrip scrubber + Outline GlassToolbar
    AnimatedVisibility(
      visible = chromeVisible && !isClosing && dismissDragOffset == Offset.Zero,
      enter = fadeIn(tween(180)),
      exit = fadeOut(tween(160)),
      modifier = Modifier.align(Alignment.BottomCenter),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .navigationBarsPadding()
          .padding(bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        AnimatedVisibility(
          visible = showOneTimeHint && currentItem.isMotionPhoto,
          enter = fadeIn() + scaleIn(initialScale = 0.92f),
          exit = fadeOut() + scaleOut(targetScale = 0.92f),
        ) {
          GlassPill(tintAlpha = 0.56f, tintColor = Color(0xFF1C1C1E)) {
            SfLivePhotoIcon(active = true, tint = IosYellow, size = 15.dp)
            Text(
              text = stringResource(R.string.gallery_live_hint_once),
              color = TextPrimary,
              fontSize = 12.sp,
            )
          }
        }

        Filmstrip(
          items = items,
          currentIndex = pagerState.currentPage,
          onSelectIndex = { idx ->
            scope.launch { pagerState.scrollToPage(idx) }
          },
        )

        // Favorite spring pop animation
        var heartPop by remember { mutableStateOf(false) }
        LaunchedEffect(currentItem.isFavorite) {
          if (currentItem.isFavorite) {
            heartPop = true
            delay(180L)
            heartPop = false
          }
        }
        val heartScale by animateFloatAsState(
          targetValue = if (heartPop) 1.30f else 1f,
          animationSpec = spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMediumLow),
          label = "heart_pop",
        )

        GlassToolbar(
          modifier = Modifier
            .padding(horizontal = 20.dp)
            .testTag("viewer_bottom_toolbar"),
        ) {
          GlassToolbarIconButton(
            onClick = { onShare(currentItem) },
            contentDescriptionText = stringResource(R.string.cd_share),
            modifier = Modifier.testTag("viewer_share_button"),
          ) {
            SfShareIcon(tint = TextPrimary)
          }

          GlassToolbarIconButton(
            onClick = {
              haptic.confirm(view)
              onToggleFavorite(currentItem)
            },
            contentDescriptionText = stringResource(R.string.cd_favorite),
            modifier = Modifier
              .graphicsLayer {
                scaleX = heartScale
                scaleY = heartScale
              }
              .testTag("viewer_favorite_button"),
          ) {
            SfHeartIcon(
              filled = currentItem.isFavorite,
              tint = if (currentItem.isFavorite) IosRed else TextPrimary,
            )
          }

          GlassToolbarIconButton(
            onClick = { onOpenInfo(currentItem) },
            contentDescriptionText = stringResource(R.string.cd_info),
            modifier = Modifier.testTag("viewer_info_button"),
          ) {
            SfInfoCircleIcon(tint = TextPrimary)
          }

          GlassToolbarIconButton(
            onClick = { onRequestDelete(currentItem) },
            contentDescriptionText = stringResource(R.string.cd_delete),
            modifier = Modifier.testTag("viewer_delete_button"),
          ) {
            SfTrashIcon(tint = IosRed)
          }
        }
      }
    }
  }
}

@Composable
private fun ViewerOverflowMenu(
  visible: Boolean,
  onInfo: () -> Unit,
  onShare: () -> Unit,
  onSaveCopy: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val quality = LocalGlassQuality.current
  AnimatedVisibility(
    visible = visible,
    enter = if (quality == SmoothUiQuality.OFF) fadeIn() else fadeIn() + scaleIn(
      initialScale = 0.78f,
      transformOrigin = TransformOrigin(1f, 0f),
      animationSpec = spring(dampingRatio = 0.74f, stiffness = Spring.StiffnessMedium),
    ),
    exit = if (quality == SmoothUiQuality.OFF) fadeOut() else fadeOut() + scaleOut(
      targetScale = 0.82f,
      transformOrigin = TransformOrigin(1f, 0f),
    ),
    modifier = modifier.testTag("viewer_overflow_menu"),
  ) {
    GlassSurface(
      shape = RoundedCornerShape(20.dp),
      tintAlpha = 0.78f,
      tintColor = Color(0xFF1C1C1E),
      blurRadius = 24.dp,
      modifier = Modifier.width(196.dp),
    ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        OverflowMenuRow(
          label = stringResource(R.string.viewer_menu_info),
          color = TextPrimary,
          onClick = onInfo,
          tag = "viewer_menu_info",
        )
        HorizontalDivider(color = Color.White.copy(alpha = 0.12f), thickness = 0.5.dp)
        OverflowMenuRow(
          label = stringResource(R.string.viewer_menu_share),
          color = TextPrimary,
          onClick = onShare,
          tag = "viewer_menu_share",
        )
        HorizontalDivider(color = Color.White.copy(alpha = 0.12f), thickness = 0.5.dp)
        OverflowMenuRow(
          label = stringResource(R.string.viewer_menu_save_copy),
          color = TextPrimary,
          onClick = onSaveCopy,
          tag = "viewer_menu_copy",
        )
        HorizontalDivider(color = Color.White.copy(alpha = 0.12f), thickness = 0.5.dp)
        OverflowMenuRow(
          label = stringResource(R.string.viewer_menu_delete),
          color = IosRed,
          onClick = onDelete,
          tag = "viewer_menu_delete",
        )
      }
    }
  }
}

@Composable
private fun OverflowMenuRow(
  label: String,
  color: Color,
  onClick: () -> Unit,
  tag: String,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 48.dp)
      .clickable(onClick = onClick)
      .padding(horizontal = 16.dp, vertical = 12.dp)
      .testTag(tag),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = label,
      color = color,
      fontSize = 14.5.sp,
      fontWeight = FontWeight.Medium,
    )
  }
}

@Composable
private fun ViewerPageContent(
  item: SoftCamMediaItem,
  isActivePage: Boolean,
  liveEffect: LiveEffectMode,
  isMuted: Boolean,
  onToggleChrome: () -> Unit,
  onZoomStateChanged: (Boolean) -> Unit,
  onDismissDragUpdate: (Offset) -> Unit,
  onDismissDragEnd: (shouldDismiss: Boolean) -> Unit,
  onPrepareLiveAssets: suspend () -> LiveMediaPreparedAssets,
  onLoadBounceFrames: suspend () -> List<Bitmap>,
  onLoadBounceVideo: suspend () -> File?,
  onLoadLongExposure: suspend () -> Bitmap?,
  onPlayingStateChanged: (Boolean) -> Unit,
  onEffectLoadingChanged: (Boolean) -> Unit,
  onToggleMute: () -> Unit,
) {
  val view = LocalView.current
  val haptic = remember { HapticFeedbackHelper() }
  val density = LocalDensity.current
  val dismissThresholdPx = with(density) { 130.dp.toPx() }

  var preparedAssets by remember(item.uri) { mutableStateOf<LiveMediaPreparedAssets?>(null) }
  var isLongPressPlaying by remember(item.uri) { mutableStateOf(false) }
  var bounceVideoFile by remember(item.uri) { mutableStateOf<File?>(null) }
  var bounceFrames by remember(item.uri) { mutableStateOf<List<Bitmap>>(emptyList()) }
  var bounceFrameIndex by remember(item.uri) { mutableIntStateOf(0) }
  var longExposureBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }

  // Zoom & Pan state
  var scale by remember(item.uri) { mutableFloatStateOf(1f) }
  var panOffset by remember(item.uri) { mutableStateOf(Offset.Zero) }
  val animatedScale by animateFloatAsState(
    targetValue = scale,
    animationSpec = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMedium),
    label = "viewer_zoom_scale",
  )

  LaunchedEffect(scale) {
    onZoomStateChanged(scale > 1.02f)
  }

  // Prepare live clip metadata as soon as active so long-press triggers instantaneously
  LaunchedEffect(item.uri, isActivePage, item.isMotionPhoto) {
    if (isActivePage && item.isMotionPhoto && preparedAssets == null) {
      preparedAssets = onPrepareLiveAssets()
    }
    if (!isActivePage) {
      isLongPressPlaying = false
      scale = 1f
      panOffset = Offset.Zero
    }
  }

  // Load Bounce / Long Exposure lazily only when selected & active
  LaunchedEffect(item.uri, isActivePage, liveEffect) {
    if (!isActivePage || !item.isMotionPhoto) return@LaunchedEffect
    when (liveEffect) {
      LiveEffectMode.BOUNCE -> {
        if (bounceVideoFile == null && bounceFrames.isEmpty()) {
          onEffectLoadingChanged(true)
          val video = onLoadBounceVideo()
          if (video != null && video.exists()) {
            bounceVideoFile = video
          } else {
            bounceFrames = onLoadBounceFrames()
          }
          onEffectLoadingChanged(false)
        }
      }
      LiveEffectMode.LONG_EXPOSURE -> {
        if (longExposureBitmap == null) {
          onEffectLoadingChanged(true)
          longExposureBitmap = onLoadLongExposure()
          onEffectLoadingChanged(false)
        }
      }
      else -> onEffectLoadingChanged(false)
    }
  }

  // VSync-paced forward-reverse Bounce fallback loop when hardware Bounce MP4 is unavailable
  LaunchedEffect(isActivePage, liveEffect, bounceVideoFile, bounceFrames) {
    if (isActivePage && liveEffect == LiveEffectMode.BOUNCE && bounceVideoFile == null && bounceFrames.size >= 2) {
      onPlayingStateChanged(true)
      val count = bounceFrames.size
      val cycleFrames = (count - 1) * 2
      val frameDurationNs = 24_000_000L // ~41.6 fps smooth scrub across 72 dense frames
      val startNs = withFrameNanos { it }
      while (true) {
        val elapsedNs = withFrameNanos { it } - startNs
        val step = ((elapsedNs / frameDurationNs) % cycleFrames).toInt()
        bounceFrameIndex = if (step < count) step else (cycleFrames - step)
      }
    } else if (liveEffect == LiveEffectMode.BOUNCE && isActivePage && bounceVideoFile != null) {
      onPlayingStateChanged(true)
    } else if (liveEffect == LiveEffectMode.LOOP && isActivePage && preparedAssets?.mp4File != null) {
      onPlayingStateChanged(true)
    } else {
      onPlayingStateChanged(isLongPressPlaying)
    }
  }

  val mp4File = preparedAssets?.mp4File
  val activePlaybackFile = when {
    !isActivePage || item.isVideo || !item.isMotionPhoto -> null
    liveEffect == LiveEffectMode.BOUNCE && bounceVideoFile != null -> bounceVideoFile
    liveEffect == LiveEffectMode.LOOP && mp4File != null -> mp4File
    liveEffect == LiveEffectMode.LIVE && mp4File != null -> mp4File
    else -> null
  }
  val shouldPlayVideoClip = activePlaybackFile != null && when (liveEffect) {
    LiveEffectMode.LIVE -> isLongPressPlaying
    LiveEffectMode.LOOP -> true
    LiveEffectMode.BOUNCE -> bounceVideoFile != null
    else -> false
  }

  LaunchedEffect(shouldPlayVideoClip, liveEffect) {
    if (liveEffect != LiveEffectMode.BOUNCE) {
      onPlayingStateChanged(shouldPlayVideoClip)
    }
  }

  if (item.isVideo) {
    ViewerVideoPlayer(
      uri = item.uri,
      isActivePage = isActivePage,
      isMuted = isMuted,
      hasAudio = preparedAssets?.hasAudio ?: true,
      onToggleMute = onToggleMute,
      onToggleChrome = onToggleChrome,
      onDismissDragUpdate = onDismissDragUpdate,
      onDismissDragEnd = onDismissDragEnd,
    )
    return
  }

  BoxWithConstraints(
    modifier = Modifier
      .fillMaxSize()
      // Double-tap zoom, single-tap chrome toggle, long-press Live Photo playback
      .pointerInput(item.uri, item.isMotionPhoto, liveEffect, mp4File) {
        detectTapGestures(
          onTap = {
            onToggleChrome()
          },
          onDoubleTap = { tapPos ->
            if (scale > 1.05f) {
              scale = 1f
              panOffset = Offset.Zero
            } else {
              val target = 2.5f
              val cx = size.width / 2f
              val cy = size.height / 2f
              panOffset = Offset(
                x = (cx - tapPos.x) * (target - 1f),
                y = (cy - tapPos.y) * (target - 1f),
              )
              scale = target
            }
          },
          onLongPress = {
            if (item.isMotionPhoto && liveEffect == LiveEffectMode.LIVE && mp4File != null) {
              haptic.tick(view)
              isLongPressPlaying = true
            }
          },
          onPress = {
            tryAwaitRelease()
            if (isLongPressPlaying) {
              isLongPressPlaying = false
            }
          },
        )
      }
      // Pinch zoom (up to 4x), pan with soft rubber-banding, and swipe-down-to-dismiss
      .pointerInput(item.uri, isActivePage) {
        awaitEachGesture {
          awaitFirstDown(requireUnconsumed = false)
          var dragAccum = Offset.Zero
          var isDismissDragging = false

          while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            val pressed = event.changes.count { it.pressed }
            if (pressed == 0) {
              if (isDismissDragging) {
                onDismissDragEnd(dragAccum.y > dismissThresholdPx)
                isDismissDragging = false
              }
              // Snap back rubber-banded pan bounds
              val maxX = ((scale - 1f) * size.width * 0.5f).coerceAtLeast(0f)
              val maxY = ((scale - 1f) * size.height * 0.5f).coerceAtLeast(0f)
              panOffset = Offset(
                panOffset.x.coerceIn(-maxX, maxX),
                panOffset.y.coerceIn(-maxY, maxY),
              )
              break
            }

            if (pressed >= 2) {
              val zoomChange = event.calculateZoom()
              val panChange = event.calculatePan()
              if (zoomChange != 1f || scale > 1.02f) {
                val newScale = (scale * zoomChange).coerceIn(1f, 4f)
                scale = newScale
                if (newScale <= 1.01f) {
                  panOffset = Offset.Zero
                } else {
                  val maxX = (newScale - 1f) * size.width * 0.55f
                  val maxY = (newScale - 1f) * size.height * 0.55f
                  panOffset = Offset(
                    (panOffset.x + panChange.x).coerceIn(-maxX, maxX),
                    (panOffset.y + panChange.y).coerceIn(-maxY, maxY),
                  )
                }
                event.changes.forEach { it.consume() }
              }
            } else if (scale > 1.02f) {
              val panChange = event.calculatePan()
              if (panChange != Offset.Zero) {
                val maxX = (scale - 1f) * size.width * 0.5f
                val maxY = (scale - 1f) * size.height * 0.5f
                val nextX = panOffset.x + panChange.x
                val nextY = panOffset.y + panChange.y
                // Soft rubber-banding if pushed slightly past edges
                val rubberX = if (abs(nextX) > maxX) panOffset.x + panChange.x * 0.35f else nextX
                val rubberY = if (abs(nextY) > maxY) panOffset.y + panChange.y * 0.35f else nextY
                panOffset = Offset(rubberX, rubberY)
                if (abs(nextX) <= maxX + 12f) {
                  event.changes.forEach { it.consume() }
                }
              }
            } else if (isActivePage && !isLongPressPlaying) {
              val panChange = event.calculatePan()
              if (panChange != Offset.Zero) {
                dragAccum += panChange
                if (!isDismissDragging && dragAccum.y > 24f && abs(dragAccum.y) > abs(dragAccum.x) * 1.35f) {
                  isDismissDragging = true
                }
                if (isDismissDragging) {
                  onDismissDragUpdate(Offset(dragAccum.x * 0.45f, dragAccum.y.coerceAtLeast(0f)))
                  event.changes.forEach { it.consume() }
                }
              }
            }
          }
        }
      },
    contentAlignment = Alignment.Center,
  ) {
    val contentTransformModifier = Modifier
      .fillMaxSize()
      .graphicsLayer {
        scaleX = animatedScale
        scaleY = animatedScale
        translationX = panOffset.x
        translationY = panOffset.y
      }

    when {
      liveEffect == LiveEffectMode.LONG_EXPOSURE && longExposureBitmap != null -> {
        Image(
          bitmap = longExposureBitmap!!.asImageBitmap(),
          contentDescription = item.displayName,
          contentScale = ContentScale.Fit,
          filterQuality = FilterQuality.High,
          modifier = contentTransformModifier,
        )
      }
      liveEffect == LiveEffectMode.BOUNCE && bounceVideoFile == null && bounceFrames.isNotEmpty() -> {
        val frame = bounceFrames[bounceFrameIndex.coerceIn(0, bounceFrames.lastIndex)]
        Image(
          bitmap = frame.asImageBitmap(),
          contentDescription = item.displayName,
          contentScale = ContentScale.Fit,
          filterQuality = FilterQuality.High,
          modifier = contentTransformModifier,
        )
      }
      else -> {
        val context = LocalContext.current
        AsyncImage(
          model = remember(context, item.uri) {
            ImageRequest.Builder(context)
              .data(item.uri)
              .size(2048, 2048)
              .scale(coil.size.Scale.FIT)
              .bitmapConfig(Bitmap.Config.ARGB_8888)
              .allowHardware(true)
              .build()
          },
          contentDescription = item.displayName,
          contentScale = ContentScale.Fit,
          filterQuality = FilterQuality.High,
          modifier = contentTransformModifier,
        )

        if (!item.isVideo && !shouldPlayVideoClip && animatedScale >= 1.65f) {
          ZoomedTileOverlay(
            uri = item.uri,
            viewportWidthPx = constraints.maxWidth.toFloat(),
            viewportHeightPx = constraints.maxHeight.toFloat(),
            scale = animatedScale,
            panOffset = panOffset,
          )
        }

        // Pre-mount ExoPlayer on the active page so playWhenReady engages immediately with zero black flash
        activePlaybackFile?.let { clipFile ->
          ClipTextureSurface(
            uri = Uri.fromFile(clipFile),
            isLooping = liveEffect == LiveEffectMode.LOOP || liveEffect == LiveEffectMode.BOUNCE,
            shouldPlay = shouldPlayVideoClip,
            isMuted = isMuted || liveEffect == LiveEffectMode.BOUNCE,
            modifier = contentTransformModifier,
          )
        }
      }
    }
  }
}

private data class DecodedViewportTile(
  val bitmap: Bitmap,
  val dstLeftPx: Int,
  val dstTopPx: Int,
  val dstWidthPx: Int,
  val dstHeightPx: Int,
)

@Composable
private fun ZoomedTileOverlay(
  uri: Uri,
  viewportWidthPx: Float,
  viewportHeightPx: Float,
  scale: Float,
  panOffset: Offset,
) {
  val context = LocalContext.current
  var imageMeta by remember(uri) { mutableStateOf<Triple<Int, Int, Int>?>(null) } // rawW, rawH, exifOrientation
  var activeTile by remember(uri) { mutableStateOf<DecodedViewportTile?>(null) }

  LaunchedEffect(uri) {
    imageMeta = withContext(Dispatchers.IO) {
      runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
          BitmapFactory.decodeStream(it, null, bounds)
        }
        val orientation = context.contentResolver.openInputStream(uri)?.use { stream ->
          ExifInterface(stream).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
          )
        } ?: ExifInterface.ORIENTATION_NORMAL
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
          Triple(bounds.outWidth, bounds.outHeight, orientation)
        } else null
      }.getOrNull()
    }
  }

  val meta = imageMeta ?: return
  val (rawW, rawH, exifOrientation) = meta
  val isQuarterTurn = exifOrientation == ExifInterface.ORIENTATION_ROTATE_90 ||
    exifOrientation == ExifInterface.ORIENTATION_ROTATE_270 ||
    exifOrientation == ExifInterface.ORIENTATION_TRANSPOSE ||
    exifOrientation == ExifInterface.ORIENTATION_TRANSVERSE
  val dispW = if (isQuarterTurn) rawH else rawW
  val dispH = if (isQuarterTurn) rawW else rawH
  if (maxOf(dispW, dispH) <= 2048 || viewportWidthPx <= 0f || viewportHeightPx <= 0f) return

  val fitAspect = dispW.toFloat() / dispH.toFloat()
  val boxAspect = viewportWidthPx / viewportHeightPx
  val fitW = if (fitAspect > boxAspect) viewportWidthPx else viewportHeightPx * fitAspect
  val fitH = if (fitAspect > boxAspect) viewportWidthPx / fitAspect else viewportHeightPx

  LaunchedEffect(uri, dispW, dispH, scale, panOffset, viewportWidthPx, viewportHeightPx) {
    delay(85L)
    val halfBoxW = viewportWidthPx * 0.5f
    val halfBoxH = viewportHeightPx * 0.5f
    val halfFitW = fitW * 0.5f
    val halfFitH = fitH * 0.5f

    val normLeft = (((0f - halfBoxW - panOffset.x) / scale + halfFitW) / fitW).coerceIn(0f, 1f)
    val normTop = (((0f - halfBoxH - panOffset.y) / scale + halfFitH) / fitH).coerceIn(0f, 1f)
    val normRight = (((viewportWidthPx - halfBoxW - panOffset.x) / scale + halfFitW) / fitW).coerceIn(0f, 1f)
    val normBottom = (((viewportHeightPx - halfBoxH - panOffset.y) / scale + halfFitH) / fitH).coerceIn(0f, 1f)
    if (normRight <= normLeft + 0.01f || normBottom <= normTop + 0.01f) return@LaunchedEffect

    val decoded = withContext(Dispatchers.IO) {
      runCatching {
        val sensorCoords = GalleryViewerTileMath.mapNormalizedViewportToSensorRect(
          normLeft = normLeft,
          normTop = normTop,
          normRight = normRight,
          normBottom = normBottom,
          rawW = rawW,
          rawH = rawH,
          exifOrientation = exifOrientation,
        )
        val sensorRect = android.graphics.Rect(
          sensorCoords[0],
          sensorCoords[1],
          sensorCoords[2],
          sensorCoords[3],
        )
        val regionW = sensorRect.width()
        val regionH = sensorRect.height()
        if (regionW < 32 || regionH < 32) return@runCatching null

        val decodeOpts = BitmapFactory.Options().apply {
          inSampleSize = GalleryViewerTileMath.computeRegionSampleSize(regionW, regionH, 1920)
          inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val regionBmp = context.contentResolver.openInputStream(uri)?.use { stream ->
          @Suppress("DEPRECATION")
          val decoder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(stream)
          } else {
            BitmapRegionDecoder.newInstance(stream, false)
          }
          try {
            decoder?.decodeRegion(sensorRect, decodeOpts)
          } finally {
            decoder?.recycle()
          }
        } ?: return@runCatching null

        val upright = orientRegionBitmap(regionBmp, exifOrientation)
        if (upright !== regionBmp) regionBmp.recycle()

        val dstLeft = ((normLeft * fitW - halfFitW) * scale + halfBoxW + panOffset.x).toInt()
        val dstTop = ((normTop * fitH - halfFitH) * scale + halfBoxH + panOffset.y).toInt()
        val dstRight = ((normRight * fitW - halfFitW) * scale + halfBoxW + panOffset.x).toInt()
        val dstBottom = ((normBottom * fitH - halfFitH) * scale + halfBoxH + panOffset.y).toInt()
        val dstW = (dstRight - dstLeft).coerceAtLeast(1)
        val dstH = (dstBottom - dstTop).coerceAtLeast(1)
        DecodedViewportTile(upright, dstLeft, dstTop, dstW, dstH)
      }.getOrNull()
    }
    if (decoded != null) {
      val prev = activeTile
      activeTile = decoded
      if (prev != null && prev.bitmap !== decoded.bitmap && !prev.bitmap.isRecycled) {
        prev.bitmap.recycle()
      }
    }
  }

  DisposableEffect(uri) {
    onDispose {
      activeTile?.bitmap?.let { if (!it.isRecycled) it.recycle() }
      activeTile = null
    }
  }

  val tile = activeTile
  if (tile != null && !tile.bitmap.isRecycled) {
    Canvas(modifier = Modifier.fillMaxSize()) {
      drawImage(
        image = tile.bitmap.asImageBitmap(),
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(tile.bitmap.width, tile.bitmap.height),
        dstOffset = IntOffset(tile.dstLeftPx, tile.dstTopPx),
        dstSize = IntSize(tile.dstWidthPx, tile.dstHeightPx),
        filterQuality = FilterQuality.High,
      )
    }
  }
}

private fun orientRegionBitmap(src: Bitmap, exifOrientation: Int): Bitmap {
  return when (exifOrientation) {
    ExifInterface.ORIENTATION_ROTATE_90 -> StillImageProcessor.transformExactOrtho(src, 90, false)
    ExifInterface.ORIENTATION_ROTATE_180 -> StillImageProcessor.transformExactOrtho(src, 180, false)
    ExifInterface.ORIENTATION_ROTATE_270 -> StillImageProcessor.transformExactOrtho(src, 270, false)
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> StillImageProcessor.transformExactOrtho(src, 0, true)
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> StillImageProcessor.transformExactOrtho(src, 180, true)
    ExifInterface.ORIENTATION_TRANSPOSE -> StillImageProcessor.transformExactOrtho(src, 90, true)
    ExifInterface.ORIENTATION_TRANSVERSE -> StillImageProcessor.transformExactOrtho(src, 270, true)
    else -> src
  }
}

@Composable
private fun ClipTextureSurface(
  uri: Uri,
  isLooping: Boolean,
  shouldPlay: Boolean,
  isMuted: Boolean,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val exoPlayer = remember(uri) {
    ExoPlayer.Builder(context).build().apply {
      setMediaItem(MediaItem.fromUri(uri))
      prepare()
    }
  }
  var firstFrameRendered by remember(uri) { mutableStateOf(false) }
  var displayAspectRatio by remember(uri) { mutableStateOf<Float?>(null) }

  LaunchedEffect(exoPlayer, isLooping) {
    exoPlayer.repeatMode = if (isLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
  }

  LaunchedEffect(exoPlayer, isMuted) {
    exoPlayer.volume = if (isMuted) 0f else 1f
  }

  LaunchedEffect(exoPlayer, shouldPlay) {
    if (shouldPlay) {
      val dur = exoPlayer.duration
      if (exoPlayer.playbackState == Player.STATE_ENDED || (dur > 0L && exoPlayer.currentPosition >= dur - 60L)) {
        exoPlayer.seekTo(0L)
      }
      exoPlayer.volume = if (isMuted) 0f else 1f
      exoPlayer.playWhenReady = true
    } else {
      exoPlayer.playWhenReady = false
      delay(170L)
      exoPlayer.seekTo(0L)
    }
  }

  LaunchedEffect(uri) {
    val ratio = withContext(Dispatchers.IO) {
      val retriever = MediaMetadataRetriever()
      runCatching {
        if (uri.scheme == "file" && uri.path != null) {
          retriever.setDataSource(uri.path)
        } else {
          retriever.setDataSource(context, uri)
        }
        val vw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val vh = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rot = ((retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0) % 360 + 360) % 360
        if (vw > 0 && vh > 0) {
          val effW = if (rot == 90 || rot == 270) vh else vw
          val effH = if (rot == 90 || rot == 270) vw else vh
          effW.toFloat() / effH.toFloat()
        } else null
      }.also {
        runCatching { retriever.release() }
      }.getOrNull()
    }
    if (ratio != null && ratio > 0f) displayAspectRatio = ratio
  }

  DisposableEffect(exoPlayer) {
    val listener = object : Player.Listener {
      override fun onRenderedFirstFrame() {
        firstFrameRendered = true
      }

      override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
        if (displayAspectRatio == null && videoSize.width > 0 && videoSize.height > 0) {
          displayAspectRatio = (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
        }
      }
    }
    exoPlayer.addListener(listener)
    onDispose {
      exoPlayer.removeListener(listener)
      exoPlayer.clearVideoSurface()
      exoPlayer.release()
    }
  }

  // Reveal video only after ExoPlayer actually rendered the first frame over the TextureView
  val clipVisible = shouldPlay && firstFrameRendered
  val clipAlpha by animateFloatAsState(
    targetValue = if (clipVisible) 1f else 0f,
    animationSpec = tween(durationMillis = if (clipVisible) 140 else 150),
    label = "live_clip_crossfade",
  )

  BoxWithConstraints(
    modifier = modifier
      .fillMaxSize()
      .graphicsLayer { alpha = clipAlpha },
    contentAlignment = Alignment.Center,
  ) {
    val ratio = displayAspectRatio
    val containerRatio = if (maxHeight > 0.dp) maxWidth / maxHeight else 1f
    val videoBoxModifier = when {
      ratio == null || ratio <= 0f -> Modifier.fillMaxWidth().aspectRatio(3f / 4f)
      containerRatio > ratio -> Modifier.fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = true)
      else -> Modifier.fillMaxWidth().aspectRatio(ratio, matchHeightConstraintsFirst = false)
    }

    AndroidView(
      factory = { ctx ->
        TextureView(ctx).apply {
          exoPlayer.setVideoTextureView(this)
        }
      },
      update = { tv ->
        exoPlayer.setVideoTextureView(tv)
      },
      modifier = videoBoxModifier,
    )
  }
}

@Composable
private fun ViewerVideoPlayer(
  uri: Uri,
  isActivePage: Boolean,
  isMuted: Boolean,
  hasAudio: Boolean,
  onToggleMute: () -> Unit,
  onToggleChrome: () -> Unit,
  onDismissDragUpdate: (Offset) -> Unit,
  onDismissDragEnd: (Boolean) -> Unit,
) {
  val context = LocalContext.current
  val density = LocalDensity.current
  val dismissThresholdPx = with(density) { 130.dp.toPx() }

  var isPlaying by remember(uri) { mutableStateOf(false) }
  var isPrepared by remember(uri) { mutableStateOf(false) }
  var totalMs by remember(uri) { mutableLongStateOf(0L) }
  var positionMs by remember(uri) { mutableLongStateOf(0L) }
  var isScrubbing by remember(uri) { mutableStateOf(false) }
  var displayAspectRatio by remember(uri) { mutableStateOf<Float?>(null) }

  val exoPlayer = remember(uri, isActivePage) {
    if (isActivePage) {
      ExoPlayer.Builder(context).build().apply {
        setMediaItem(MediaItem.fromUri(uri))
        playWhenReady = true
        prepare()
      }
    } else null
  }

  LaunchedEffect(uri) {
    val ratio = withContext(Dispatchers.IO) {
      val retriever = MediaMetadataRetriever()
      runCatching {
        retriever.setDataSource(context, uri)
        val vw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val vh = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rot = ((retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0) % 360 + 360) % 360
        if (vw > 0 && vh > 0) {
          val effW = if (rot == 90 || rot == 270) vh else vw
          val effH = if (rot == 90 || rot == 270) vw else vh
          effW.toFloat() / effH.toFloat()
        } else null
      }.also {
        runCatching { retriever.release() }
      }.getOrNull()
    }
    if (ratio != null && ratio > 0f) displayAspectRatio = ratio
  }

  LaunchedEffect(isMuted, exoPlayer, isPrepared) {
    if (exoPlayer != null && isPrepared) {
      exoPlayer.volume = if (isMuted) 0f else 1f
    }
  }

  // Poll video playback progress smoothly
  LaunchedEffect(exoPlayer, isPlaying, isScrubbing) {
    while (exoPlayer != null && isPlaying && !isScrubbing) {
      positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
      if (totalMs <= 0L && exoPlayer.duration > 0L) {
        totalMs = exoPlayer.duration
      }
      delay(80L)
    }
  }

  DisposableEffect(exoPlayer) {
    if (exoPlayer == null) return@DisposableEffect onDispose {}
    val listener = object : Player.Listener {
      override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_READY) {
          isPrepared = true
          val dur = exoPlayer.duration
          if (dur > 0L) totalMs = dur
          exoPlayer.volume = if (isMuted) 0f else 1f
        } else if (playbackState == Player.STATE_ENDED) {
          isPlaying = false
          positionMs = totalMs
        }
      }

      override fun onIsPlayingChanged(playing: Boolean) {
        isPlaying = playing
      }

      override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
        if (displayAspectRatio == null && videoSize.width > 0 && videoSize.height > 0) {
          displayAspectRatio = (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
        }
      }
    }
    exoPlayer.addListener(listener)
    onDispose {
      isPlaying = false
      isPrepared = false
      exoPlayer.removeListener(listener)
      exoPlayer.clearVideoSurface()
      exoPlayer.release()
    }
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .pointerInput(uri, isActivePage) {
        detectTapGestures(onTap = { onToggleChrome() })
      }
      .pointerInput(uri, isActivePage) {
        if (!isActivePage) return@pointerInput
        awaitEachGesture {
          awaitFirstDown(requireUnconsumed = false)
          var dragAccum = Offset.Zero
          var dragging = false
          while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            if (event.changes.none { it.pressed }) {
              if (dragging) onDismissDragEnd(dragAccum.y > dismissThresholdPx)
              break
            }
            val pan = event.calculatePan()
            dragAccum += pan
            if (!dragging && dragAccum.y > 24f && abs(dragAccum.y) > abs(dragAccum.x) * 1.35f) {
              dragging = true
            }
            if (dragging) {
              onDismissDragUpdate(Offset(dragAccum.x * 0.45f, dragAccum.y.coerceAtLeast(0f)))
              event.changes.forEach { it.consume() }
            }
          }
        }
      },
    contentAlignment = Alignment.Center,
  ) {
    if (!isActivePage || exoPlayer == null) {
      AsyncImage(
        model = uri,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize(),
      )
    } else {
      BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
      ) {
        val ratio = displayAspectRatio
        val containerRatio = if (maxHeight > 0.dp) maxWidth / maxHeight else 1f
        val videoBoxModifier = when {
          ratio == null || ratio <= 0f -> Modifier.fillMaxWidth().aspectRatio(9f / 16f)
          containerRatio > ratio -> Modifier.fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = true)
          else -> Modifier.fillMaxWidth().aspectRatio(ratio, matchHeightConstraintsFirst = false)
        }

        AndroidView(
          factory = { ctx ->
            TextureView(ctx).apply {
              exoPlayer.setVideoTextureView(this)
            }
          },
          update = { tv ->
            exoPlayer.setVideoTextureView(tv)
          },
          modifier = videoBoxModifier,
        )
      }

      // Centered Play / Pause glass button
      GlassSurface(
        shape = CircleShape,
        tintAlpha = 0.46f,
        tintColor = Color(0xFF1C1C1E),
        blurRadius = 20.dp,
        enableTouchMorph = true,
        modifier = Modifier
          .size(64.dp)
          .clip(CircleShape)
          .clickable {
            if (!isPrepared) return@clickable
            if (isPlaying) {
              exoPlayer.pause()
            } else {
              if (positionMs >= totalMs - 80L && totalMs > 0L) {
                exoPlayer.seekTo(0L)
              }
              exoPlayer.play()
            }
          }
          .testTag("viewer_video_play_pause"),
      ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          if (isPlaying) {
            SfPauseIcon(tint = TextPrimary, size = 28.dp)
          } else {
            SfPlayIcon(tint = TextPrimary, size = 28.dp)
          }
        }
      }

      // Thin iOS scrubbing bar + duration + mute button above filmstrip/toolbar
      GlassSurface(
        shape = RoundedCornerShape(999.dp),
        tintAlpha = 0.46f,
        tintColor = Color(0xFF1C1C1E),
        blurRadius = 18.dp,
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .navigationBarsPadding()
          .padding(start = 18.dp, end = 18.dp, bottom = 132.dp)
          .fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = GalleryDateFormatter.formatDuration(positionMs),
            color = TextPrimary,
            fontSize = 11.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
          )
          Slider(
            value = if (totalMs > 0L) (positionMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f) else 0f,
            onValueChange = { frac ->
              isScrubbing = true
              positionMs = (frac * totalMs).toLong()
            },
            onValueChangeFinished = {
              isScrubbing = false
              exoPlayer.seekTo(positionMs)
            },
            colors = SliderDefaults.colors(
              thumbColor = Color.White,
              activeTrackColor = Color.White,
              inactiveTrackColor = Color.White.copy(alpha = 0.28f),
            ),
            modifier = Modifier.weight(1f),
          )
          Text(
            text = GalleryDateFormatter.formatDuration(totalMs),
            color = TextSecondary,
            fontSize = 11.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
          )
          if (hasAudio) {
            Box(
              modifier = Modifier
                .size(40.dp)
                .minimumInteractiveComponentSize()
                .clip(CircleShape)
                .clickable { onToggleMute() }
                .testTag("viewer_video_mute"),
              contentAlignment = Alignment.Center,
            ) {
              SfSpeakerIcon(
                muted = isMuted,
                tint = if (isMuted) TextSecondary else TextPrimary,
                size = 16.dp,
              )
            }
          }
        }
      }
    }
  }
}

private tailrec fun Context.findActivityWindow(): android.view.Window? = when (this) {
  is Activity -> window
  is ContextWrapper -> baseContext.findActivityWindow()
  else -> null
}
