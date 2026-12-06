package com.example.media

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.example.R
import com.example.settings.GlassChip
import com.example.ui.glass.GlassButton
import com.example.ui.glass.GlassPill
import com.example.ui.glass.GlassSurface
import com.example.ui.icons.SfLivePhotoIcon
import com.example.ui.theme.IosRed
import com.example.ui.theme.IosYellow
import com.example.ui.theme.SoftCamBlack
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class LiveEffectMode(val label: String) {
  LIVE("Live"),
  LOOP("Loop"),
  BOUNCE("Bounce"),
  LONG_EXPOSURE("Long Exposure"),
}

@Composable
fun GalleryScreen(
  items: List<SoftCamMediaItem>,
  onExtractLiveMp4: suspend (Uri) -> File?,
  onExtractBounceFrames: suspend (File) -> List<Bitmap>,
  onBuildLongExposure: suspend (File) -> Bitmap?,
  onClearPlaybackCache: () -> Unit,
  onShare: (SoftCamMediaItem) -> Unit,
  onDelete: (SoftCamMediaItem) -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler(onBack = onClose)

  DisposableEffect(Unit) {
    onDispose {
      onClearPlaybackCache()
    }
  }

  val pagerState = rememberPagerState(pageCount = { items.size.coerceAtLeast(1) })
  val currentItem = items.getOrNull(pagerState.currentPage)

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(SoftCamBlack)
      .testTag("gallery_screen"),
  ) {
    if (items.isEmpty()) {
      Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
      ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
          SfLivePhotoIcon(active = true, tint = TextSecondary, size = 44.dp)
          Spacer(modifier = Modifier.height(12.dp))
          Text(
            text = stringResource(R.string.gallery_empty),
            color = TextSecondary,
            fontSize = 15.sp,
          )
        }
      }
    } else {
      HorizontalPager(
        state = pagerState,
        modifier = Modifier.fillMaxSize(),
      ) { page ->
        val item = items[page]
        MediaPagerItemView(
          item = item,
          onExtractLiveMp4 = onExtractLiveMp4,
          onExtractBounceFrames = onExtractBounceFrames,
          onBuildLongExposure = onBuildLongExposure,
        )
      }
    }

    // Top bar (clean back button without filename / .jpg text)
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .statusBarsPadding()
        .padding(horizontal = 16.dp, vertical = 12.dp)
        .align(Alignment.TopCenter),
      horizontalArrangement = Arrangement.Start,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      GlassButton(onClick = onClose, modifier = Modifier.testTag("gallery_back_button")) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = stringResource(R.string.cd_close),
          tint = TextPrimary,
        )
      }
    }

    // Bottom action bar
    if (currentItem != null) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .navigationBarsPadding()
          .padding(horizontal = 24.dp, vertical = 18.dp)
          .align(Alignment.BottomCenter),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        GlassButton(onClick = { onShare(currentItem) }, modifier = Modifier.testTag("gallery_share_button")) {
          Icon(
            imageVector = Icons.Rounded.Share,
            contentDescription = stringResource(R.string.cd_share),
            tint = TextPrimary,
          )
        }

        if (currentItem.isMotionPhoto) {
          GlassPill(tintAlpha = 0.45f) {
            SfLivePhotoIcon(active = true, tint = IosYellow, size = 16.dp)
            Text(
              text = stringResource(R.string.gallery_live_hint),
              color = TextPrimary,
              fontSize = 11.sp,
            )
          }
        }

        GlassButton(
          onClick = { onDelete(currentItem) },
          modifier = Modifier.testTag("gallery_delete_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.DeleteOutline,
            contentDescription = stringResource(R.string.cd_delete),
            tint = IosRed,
          )
        }
      }
    }
  }
}

@Composable
private fun MediaPagerItemView(
  item: SoftCamMediaItem,
  onExtractLiveMp4: suspend (Uri) -> File?,
  onExtractBounceFrames: suspend (File) -> List<Bitmap>,
  onBuildLongExposure: suspend (File) -> Bitmap?,
) {
  val scope = rememberCoroutineScope()
  var liveMode by remember(item.uri) { mutableStateOf(LiveEffectMode.LIVE) }
  var isPlayingLive by remember(item.uri) { mutableStateOf(false) }
  var extractedMp4 by remember(item.uri) { mutableStateOf<File?>(null) }
  var bounceFrames by remember(item.uri) { mutableStateOf<List<Bitmap>>(emptyList()) }
  var bounceFrameIndex by remember(item.uri) { mutableIntStateOf(0) }
  var longExposureBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }

  LaunchedEffect(item.uri, item.isMotionPhoto) {
    if (item.isMotionPhoto) {
      extractedMp4 = onExtractLiveMp4(item.uri)
    }
  }

  // Clean up decoded bounce & long exposure bitmaps when item leaves composition
  DisposableEffect(item.uri) {
    onDispose {
      bounceFrames.forEach { if (!it.isRecycled) it.recycle() }
      longExposureBitmap?.let { if (!it.isRecycled) it.recycle() }
    }
  }

  // Ping-pong forward-reverse playback loop for true Bounce effect
  LaunchedEffect(liveMode, bounceFrames) {
    if (liveMode == LiveEffectMode.BOUNCE && bounceFrames.size >= 2) {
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
    }
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .pointerInput(item.uri, item.isMotionPhoto, liveMode, extractedMp4) {
        detectTapGestures(
          onLongPress = {
            if (item.isMotionPhoto && extractedMp4 != null && liveMode == LiveEffectMode.LIVE) {
              isPlayingLive = true
            }
          },
          onPress = {
            tryAwaitRelease()
            if (liveMode == LiveEffectMode.LIVE) {
              isPlayingLive = false
            }
          },
        )
      },
    contentAlignment = Alignment.Center,
  ) {
    when {
      item.isVideo -> {
        VideoPlayerSurface(uri = item.uri, isLooping = false)
      }
      liveMode == LiveEffectMode.LONG_EXPOSURE && longExposureBitmap != null -> {
        Image(
          bitmap = longExposureBitmap!!.asImageBitmap(),
          contentDescription = item.displayName,
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxSize(),
        )
      }
      liveMode == LiveEffectMode.BOUNCE && bounceFrames.isNotEmpty() -> {
        val frame = bounceFrames[bounceFrameIndex.coerceIn(0, bounceFrames.lastIndex)]
        Image(
          bitmap = frame.asImageBitmap(),
          contentDescription = item.displayName,
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxSize(),
        )
      }
      else -> {
        AsyncImage(
          model = item.uri,
          contentDescription = item.displayName,
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxSize(),
        )

        val shouldPlayMotion = item.isMotionPhoto && extractedMp4 != null &&
          ((liveMode == LiveEffectMode.LIVE && isPlayingLive) || liveMode == LiveEffectMode.LOOP)

        AnimatedVisibility(
          visible = shouldPlayMotion,
          enter = fadeIn(animationSpec = tween(150)),
          exit = fadeOut(animationSpec = tween(150)),
          modifier = Modifier.fillMaxSize(),
        ) {
          extractedMp4?.let { mp4 ->
            VideoPlayerSurface(
              uri = Uri.fromFile(mp4),
              isLooping = liveMode == LiveEffectMode.LOOP,
              playbackSpeed = 1.0f,
            )
          }
        }
      }
    }

    if (item.isMotionPhoto) {
      // Top LIVE badge so every Motion Photo is clearly marked in the viewer
      GlassSurface(
        shape = RoundedCornerShape(999.dp),
        tintAlpha = 0.45f,
        modifier = Modifier
          .align(Alignment.TopCenter)
          .statusBarsPadding()
          .padding(top = 66.dp),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          SfLivePhotoIcon(active = true, tint = IosYellow, size = 15.dp)
          Text(
            text = stringResource(R.string.live_badge),
            color = IosYellow,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
          )
        }
      }

      Row(
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .navigationBarsPadding()
          .padding(bottom = 86.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        LiveEffectMode.entries.forEach { effect ->
          GlassChip(
            label = effect.label,
            selected = liveMode == effect,
            onClick = {
              liveMode = effect
              isPlayingLive = effect == LiveEffectMode.LOOP
              when (effect) {
                LiveEffectMode.BOUNCE -> {
                  if (bounceFrames.isEmpty()) {
                    scope.launch {
                      val mp4 = extractedMp4 ?: onExtractLiveMp4(item.uri)?.also { extractedMp4 = it }
                      if (mp4 != null) {
                        bounceFrames = onExtractBounceFrames(mp4)
                      }
                    }
                  }
                }
                LiveEffectMode.LONG_EXPOSURE -> {
                  if (longExposureBitmap == null) {
                    scope.launch {
                      val mp4 = extractedMp4 ?: onExtractLiveMp4(item.uri)?.also { extractedMp4 = it }
                      if (mp4 != null) {
                        longExposureBitmap = onBuildLongExposure(mp4)
                      }
                    }
                  }
                }
                else -> Unit
              }
            },
          )
        }
      }
    }

    if (item.isVideo) {
      GlassSurface(
        shape = RoundedCornerShape(999.dp),
        tintAlpha = 0.45f,
        modifier = Modifier
          .align(Alignment.TopCenter)
          .statusBarsPadding()
          .padding(top = 66.dp),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = IosYellow, modifier = Modifier.size(16.dp))
          Text("VIDEO", color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
      }
    }
  }
}

@Composable
private fun VideoPlayerSurface(
  uri: Uri,
  isLooping: Boolean,
  playbackSpeed: Float = 1.0f,
) {
  val context = LocalContext.current
  val mediaPlayer = remember(uri, isLooping, playbackSpeed) { MediaPlayer() }
  val activeSurfaceRef = remember(uri, isLooping, playbackSpeed) { arrayOfNulls<Surface>(1) }
  var displayAspectRatio by remember(uri) { mutableStateOf<Float?>(null) }

  // Read authoritative coded width/height + METADATA_KEY_VIDEO_ROTATION to match still ContentScale.Fit bounds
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
        } else {
          null
        }
      }.also {
        runCatching { retriever.release() }
      }.getOrNull()
    }
    if (ratio != null && ratio > 0f) {
      displayAspectRatio = ratio
    }
  }

  DisposableEffect(uri, isLooping, playbackSpeed) {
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
      containerRatio > ratio ->
        Modifier.fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = true)
      else ->
        Modifier.fillMaxWidth().aspectRatio(ratio, matchHeightConstraintsFirst = false)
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
                mediaPlayer.setOnVideoSizeChangedListener { _, vw, vh ->
                  if (displayAspectRatio == null && vw > 0 && vh > 0) {
                    displayAspectRatio = vw.toFloat() / vh.toFloat()
                  }
                }
                mediaPlayer.setOnPreparedListener { mp ->
                  if (displayAspectRatio == null && mp.videoWidth > 0 && mp.videoHeight > 0) {
                    displayAspectRatio = mp.videoWidth.toFloat() / mp.videoHeight.toFloat()
                  }
                  runCatching {
                    mp.playbackParams = mp.playbackParams.setSpeed(playbackSpeed)
                  }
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
