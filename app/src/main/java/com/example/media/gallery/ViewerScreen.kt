package com.example.media.gallery

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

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
  onLoadLongExposure: suspend (SoftCamMediaItem) -> Bitmap?,
  onUpdateDefaultLiveEffect: (LiveEffectMode) -> Unit,
  onLiveHintShown: () -> Unit,
  onToggleFavorite: (SoftCamMediaItem) -> Unit,
  onShare: (SoftCamMediaItem) -> Unit,
  onSaveCopy: (SoftCamMediaItem) -> Unit,
  onOpenInfo: (SoftCamMediaItem) -> Unit,
  onRequestDelete: (SoftCamMediaItem) -> Unit,
  onDismiss: () -> Unit,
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

  fun performAnimatedDismiss() {
    if (isClosing) return
    isClosing = true
    chromeVisible = false
    liveMenuOpen = false
    overflowMenuOpen = false
    scope.launch {
      if (quality != SmoothUiQuality.OFF && sourceBoundsProvider(currentItem.uri.toString()) != null) {
        openProgress.animateTo(
          targetValue = 0f,
          animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMedium),
        )
      }
      onDismiss()
    }
  }

  BackHandler {
    when {
      overflowMenuOpen -> overflowMenuOpen = false
      liveMenuOpen -> liveMenuOpen = false
      else -> performAnimatedDismiss()
    }
  }

  val dragFraction = (abs(dismissDragOffset.y) / (dismissThresholdPx * 2.2f)).coerceIn(0f, 1f)
  val backdropAlpha = (openProgress.value * (1f - dragFraction * 0.85f)).coerceIn(0f, 1f)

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

    val dragScale = (1f - dragFraction * 0.28f).coerceIn(0.70f, 1f)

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

    // TOP CHROME: Back chevron, 2-line iOS Date Header, Overflow menu (...) + LIVE effect pill
    AnimatedVisibility(
      visible = chromeVisible && !isClosing && dismissDragOffset == Offset.Zero,
      enter = fadeIn(tween(180)),
      exit = fadeOut(tween(160)),
      modifier = Modifier.align(Alignment.TopCenter),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .statusBarsPadding()
          .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Box(modifier = Modifier.fillMaxWidth()) {
          // Left: Back Chevron
          GlassSurface(
            shape = CircleShape,
            tintAlpha = 0.44f,
            tintColor = Color(0xFF1C1C1E),
            blurRadius = 20.dp,
            enableTouchMorph = true,
            modifier = Modifier
              .align(Alignment.CenterStart)
              .size(46.dp)
              .clip(CircleShape)
              .clickable {
                haptic.tick(view)
                performAnimatedDismiss()
              }
              .testTag("viewer_back_button"),
          ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              SfChevronBackIcon(tint = TextPrimary, size = 19.dp)
            }
          }

          // Center: iOS 2-line Date & Time pill
          GlassSurface(
            shape = CircleShape,
            tintAlpha = 0.42f,
            tintColor = Color(0xFF1C1C1E),
            blurRadius = 20.dp,
            modifier = Modifier.align(Alignment.Center),
          ) {
            Column(
              modifier = Modifier.padding(horizontal = 18.dp, vertical = 5.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Text(
                text = GalleryDateFormatter.formatViewerDateHeader(currentItem.dateAddedSec),
                color = TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
              )
              val timeStr = GalleryDateFormatter.formatViewerTime(currentItem.dateAddedSec)
              if (timeStr.isNotEmpty()) {
                Text(
                  text = timeStr,
                  color = TextSecondary,
                  fontSize = 11.sp,
                )
              }
            }
          }

          // Right: Overflow (...) menu
          GlassSurface(
            shape = CircleShape,
            tintAlpha = 0.44f,
            tintColor = Color(0xFF1C1C1E),
            blurRadius = 20.dp,
            enableTouchMorph = true,
            modifier = Modifier
              .align(Alignment.CenterEnd)
              .size(46.dp)
              .clip(CircleShape)
              .clickable {
                haptic.tick(view)
                liveMenuOpen = false
                overflowMenuOpen = !overflowMenuOpen
              }
              .testTag("viewer_more_button"),
          ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              SfEllipsisIcon(tint = TextPrimary, size = 20.dp)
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

  // Prepare live clip metadata when nearby/active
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
        if (bounceFrames.isEmpty()) {
          onEffectLoadingChanged(true)
          bounceFrames = onLoadBounceFrames()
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

  // True forward-reverse Bounce ping-pong playback loop
  LaunchedEffect(isActivePage, liveEffect, bounceFrames) {
    if (isActivePage && liveEffect == LiveEffectMode.BOUNCE && bounceFrames.size >= 2) {
      onPlayingStateChanged(true)
      var idx = 0
      var dir = 1
      while (true) {
        bounceFrameIndex = idx.coerceIn(0, bounceFrames.lastIndex)
        delay(42L)
        idx += dir
        if (idx >= bounceFrames.lastIndex) {
          idx = bounceFrames.lastIndex
          dir = -1
        } else if (idx <= 0) {
          idx = 0
          dir = 1
        }
      }
    } else if (liveEffect == LiveEffectMode.LOOP && isActivePage && preparedAssets?.mp4File != null) {
      onPlayingStateChanged(true)
    } else {
      onPlayingStateChanged(isLongPressPlaying)
    }
  }

  val mp4File = preparedAssets?.mp4File
  val shouldPlayVideoClip = !item.isVideo && item.isMotionPhoto && isActivePage && mp4File != null &&
    ((liveEffect == LiveEffectMode.LIVE && isLongPressPlaying) || liveEffect == LiveEffectMode.LOOP)

  LaunchedEffect(shouldPlayVideoClip) {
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
          modifier = contentTransformModifier,
        )
      }
      liveEffect == LiveEffectMode.BOUNCE && bounceFrames.isNotEmpty() -> {
        val frame = bounceFrames[bounceFrameIndex.coerceIn(0, bounceFrames.lastIndex)]
        Image(
          bitmap = frame.asImageBitmap(),
          contentDescription = item.displayName,
          contentScale = ContentScale.Fit,
          modifier = contentTransformModifier,
        )
      }
      else -> {
        AsyncImage(
          model = item.uri,
          contentDescription = item.displayName,
          contentScale = ContentScale.Fit,
          modifier = contentTransformModifier,
        )

        AnimatedVisibility(
          visible = shouldPlayVideoClip,
          enter = fadeIn(animationSpec = tween(150)),
          exit = fadeOut(animationSpec = tween(150)),
          modifier = contentTransformModifier,
        ) {
          mp4File?.let { mp4 ->
            ClipTextureSurface(
              uri = Uri.fromFile(mp4),
              isLooping = liveEffect == LiveEffectMode.LOOP,
              isMuted = isMuted,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ClipTextureSurface(
  uri: Uri,
  isLooping: Boolean,
  isMuted: Boolean,
) {
  val context = LocalContext.current
  val mediaPlayer = remember(uri, isLooping) { MediaPlayer() }
  val activeSurfaceRef = remember(uri, isLooping) { arrayOfNulls<Surface>(1) }
  var displayAspectRatio by remember(uri) { mutableStateOf<Float?>(null) }

  LaunchedEffect(isMuted) {
    runCatching {
      val vol = if (isMuted) 0f else 1f
      mediaPlayer.setVolume(vol, vol)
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

  DisposableEffect(uri, isLooping) {
    onDispose {
      runCatching {
        mediaPlayer.setSurface(null)
        if (mediaPlayer.isPlaying) mediaPlayer.stop()
        mediaPlayer.reset()
        mediaPlayer.release()
      }
      runCatching {
        activeSurfaceRef[0]?.release()
        activeSurfaceRef[0] = null
      }
    }
  }

  BoxWithConstraints(
    modifier = Modifier.fillMaxSize(),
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
          surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
              runCatching {
                activeSurfaceRef[0]?.release()
                val surface = Surface(st)
                activeSurfaceRef[0] = surface
                mediaPlayer.reset()
                mediaPlayer.setDataSource(context, uri)
                mediaPlayer.setSurface(surface)
                mediaPlayer.isLooping = isLooping
                mediaPlayer.setOnPreparedListener { mp ->
                  if (displayAspectRatio == null && mp.videoWidth > 0 && mp.videoHeight > 0) {
                    displayAspectRatio = mp.videoWidth.toFloat() / mp.videoHeight.toFloat()
                  }
                  val vol = if (isMuted) 0f else 1f
                  mp.setVolume(vol, vol)
                  mp.start()
                }
                mediaPlayer.prepareAsync()
              }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
              runCatching {
                mediaPlayer.setSurface(null)
                if (mediaPlayer.isPlaying) mediaPlayer.stop()
                mediaPlayer.reset()
              }
              runCatching {
                activeSurfaceRef[0]?.release()
                activeSurfaceRef[0] = null
              }
              return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
          }
        }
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

  val mediaPlayer = remember(uri, isActivePage) {
    if (isActivePage) MediaPlayer() else null
  }
  val activeSurfaceRef = remember(uri, isActivePage) { arrayOfNulls<Surface>(1) }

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

  LaunchedEffect(isMuted, mediaPlayer, isPrepared) {
    if (mediaPlayer != null && isPrepared) {
      runCatching {
        val vol = if (isMuted) 0f else 1f
        mediaPlayer.setVolume(vol, vol)
      }
    }
  }

  // Poll video playback progress smoothly
  LaunchedEffect(mediaPlayer, isPlaying, isScrubbing) {
    while (mediaPlayer != null && isPlaying && !isScrubbing) {
      runCatching {
        positionMs = mediaPlayer.currentPosition.toLong().coerceAtLeast(0L)
      }
      delay(80L)
    }
  }

  DisposableEffect(uri, isActivePage) {
    onDispose {
      isPlaying = false
      isPrepared = false
      mediaPlayer?.let { mp ->
        runCatching {
          mp.setSurface(null)
          if (mp.isPlaying) mp.stop()
          mp.reset()
          mp.release()
        }
      }
      runCatching {
        activeSurfaceRef[0]?.release()
        activeSurfaceRef[0] = null
      }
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
    if (!isActivePage || mediaPlayer == null) {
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
              surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                  runCatching {
                    activeSurfaceRef[0]?.release()
                    val surface = Surface(st)
                    activeSurfaceRef[0] = surface
                    mediaPlayer.reset()
                    mediaPlayer.setDataSource(context, uri)
                    mediaPlayer.setSurface(surface)
                    mediaPlayer.setOnPreparedListener { mp ->
                      isPrepared = true
                      totalMs = mp.duration.toLong().coerceAtLeast(0L)
                      if (displayAspectRatio == null && mp.videoWidth > 0 && mp.videoHeight > 0) {
                        displayAspectRatio = mp.videoWidth.toFloat() / mp.videoHeight.toFloat()
                      }
                      val vol = if (isMuted) 0f else 1f
                      mp.setVolume(vol, vol)
                      mp.start()
                      isPlaying = true
                    }
                    mediaPlayer.setOnCompletionListener {
                      isPlaying = false
                      positionMs = totalMs
                    }
                    mediaPlayer.prepareAsync()
                  }
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                  runCatching {
                    mediaPlayer.setSurface(null)
                    if (mediaPlayer.isPlaying) mediaPlayer.stop()
                    mediaPlayer.reset()
                  }
                  runCatching {
                    activeSurfaceRef[0]?.release()
                    activeSurfaceRef[0] = null
                  }
                  return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
              }
            }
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
              runCatching { mediaPlayer.pause() }
              isPlaying = false
            } else {
              runCatching {
                if (positionMs >= totalMs - 80L && totalMs > 0L) {
                  mediaPlayer.seekTo(0)
                }
                mediaPlayer.start()
              }
              isPlaying = true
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
              runCatching { mediaPlayer.seekTo(positionMs.toInt()) }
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
                .size(32.dp)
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
