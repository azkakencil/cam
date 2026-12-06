package com.example.media.gallery

import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.zIndex
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.media.SoftCamMediaItem
import com.example.settings.SmoothUiQuality
import com.example.ui.glass.GlassSurface
import com.example.ui.glass.LocalGlassQuality
import com.example.ui.icons.SfCheckmarkIcon
import com.example.ui.icons.SfChevronBackIcon
import com.example.ui.icons.SfHeartIcon
import com.example.ui.icons.SfLivePhotoIcon
import com.example.ui.icons.SfShareIcon
import com.example.ui.icons.SfTrashIcon
import com.example.ui.theme.IosBlue
import com.example.ui.theme.IosRed
import com.example.ui.theme.IosYellow
import com.example.ui.theme.SoftCamBlack
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.util.HapticFeedbackHelper
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun LibraryGrid(
  state: GalleryUiState,
  gridState: LazyGridState = rememberLazyGridState(),
  onClose: () -> Unit,
  onSelectTab: (GalleryTab) -> Unit,
  onToggleGridMode: () -> Unit,
  onChangeColumns: (Int) -> Unit,
  onToggleSelectionMode: () -> Unit,
  onToggleItemSelected: (String) -> Unit,
  onDragSelectRange: (orderedUris: List<String>, startIndex: Int, endIndex: Int, select: Boolean) -> Unit,
  onOpenViewer: (index: Int) -> Unit,
  onShareSelected: () -> Unit,
  onDeleteSelected: () -> Unit,
  onItemBoundsUpdated: (uri: String, bounds: Rect) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val view = LocalView.current
  val haptic = remember { HapticFeedbackHelper() }
  val density = LocalDensity.current
  val thumbLoader = remember(context) { GalleryThumbnailLoaderFactory.get(context) }

  // Collapsing header progress based on grid scroll offset
  val collapseProgress by remember {
    derivedStateOf {
      val firstIdx = gridState.firstVisibleItemIndex
      val firstOff = gridState.firstVisibleItemScrollOffset
      if (firstIdx > 0) 1f else (firstOff / 140f).coerceIn(0f, 1f)
    }
  }
  val titleAlpha by animateFloatAsState(
    targetValue = if (collapseProgress > 0.55f) 1f else 0f,
    label = "compact_title_alpha",
  )

  // Map ordered item indices & bounds for drag-to-select + shared transitions
  val orderedUris = remember(state.visibleItems) { state.visibleItems.map { it.uri.toString() } }
  val uriToVisibleIndex = remember(orderedUris) {
    orderedUris.withIndex().associate { (idx, uri) -> uri to idx }
  }
  val cellBoundsInRoot = remember { mutableMapOf<Int, Rect>() }

  var isDraggingSelection by remember { mutableStateOf(false) }
  var dragSelectAnchorIdx by remember { mutableIntStateOf(-1) }
  var dragSelectTargetValue by remember { mutableStateOf(true) }

  val targetThumbPx = remember(state.columns) {
    when (state.columns) {
      1 -> 1080
      2 -> 640
      3 -> 420
      4 -> 320
      else -> 240
    }
  }

  val gridPointerModifier = Modifier
    // Pinch to adjust column count smoothly (1..5)
    .pointerInput(state.columns) {
      awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var cumulativeScale = 1f
        while (true) {
          val event = awaitPointerEvent(PointerEventPass.Initial)
          val pressedCount = event.changes.count { it.pressed }
          if (pressedCount >= 2) {
            val zoom = event.calculateZoom()
            if (zoom != 1f) {
              cumulativeScale *= zoom
              if (cumulativeScale > 1.18f && state.columns > 1) {
                haptic.tick(view)
                onChangeColumns(state.columns - 1)
                cumulativeScale = 1f
              } else if (cumulativeScale < 0.84f && state.columns < 5) {
                haptic.tick(view)
                onChangeColumns(state.columns + 1)
                cumulativeScale = 1f
              }
              event.changes.forEach { it.consume() }
            }
          }
          if (event.changes.none { it.pressed }) break
        }
      }
    }
    // Drag across items in selection mode for iPhone-style sweep selection
    .pointerInput(state.selectionMode, orderedUris) {
      if (!state.selectionMode || orderedUris.isEmpty()) return@pointerInput
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var lastHitIdx = findIndexAtOffset(cellBoundsInRoot, down.position)
        val initialSlop = viewConfiguration.touchSlop
        var moved = false
        var startedSweep = false
        while (true) {
          val event = awaitPointerEvent(PointerEventPass.Main)
          if (event.changes.count { it.pressed } > 1) break
          val change = event.changes.firstOrNull() ?: break
          if (!change.pressed) {
            isDraggingSelection = false
            dragSelectAnchorIdx = -1
            break
          }
          val delta = change.position - down.position
          if (!moved && delta.getDistance() > initialSlop) {
            moved = true
            // Activate horizontal sweep selection when dragging side-to-side in selection mode
            if (kotlin.math.abs(delta.x) > kotlin.math.abs(delta.y) * 1.1f && lastHitIdx >= 0) {
              startedSweep = true
              isDraggingSelection = true
              dragSelectAnchorIdx = lastHitIdx
              val hitUri = orderedUris[lastHitIdx]
              dragSelectTargetValue = hitUri !in state.selectedUris
              onDragSelectRange(orderedUris, lastHitIdx, lastHitIdx, dragSelectTargetValue)
            }
          }
          if (startedSweep) {
            change.consume()
            val curIdx = findIndexAtOffset(cellBoundsInRoot, change.position)
            if (curIdx >= 0 && curIdx != lastHitIdx) {
              lastHitIdx = curIdx
              haptic.tick(view)
              onDragSelectRange(orderedUris, dragSelectAnchorIdx, curIdx, dragSelectTargetValue)
            }
          }
        }
      }
    }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(SoftCamBlack)
      .testTag("gallery_library_grid"),
  ) {
    val topBarHeightDp = 56.dp
    val headerTopInset = with(density) { topBarHeightDp.toPx() }

    if (state.visibleItems.isEmpty()) {
      LibraryEmptyState(
        tab = state.activeTab,
        modifier = Modifier.fillMaxSize(),
      )
    } else {
      Box(modifier = Modifier.fillMaxSize().then(gridPointerModifier)) {
        LazyVerticalGrid(
          state = gridState,
          columns = GridCells.Fixed(state.columns),
          horizontalArrangement = Arrangement.spacedBy(1.dp),
          verticalArrangement = Arrangement.spacedBy(1.dp),
          contentPadding = PaddingValues(top = 60.dp, bottom = 124.dp),
          userScrollEnabled = !isDraggingSelection,
          modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        ) {
          // Large collapsible "Pustaka" / "Favorit" header
          item(
            key = "large_title_header",
            contentType = "large_title",
            span = { GridItemSpan(state.columns) },
          ) {
            val largeScale = (1f - collapseProgress * 0.25f).coerceIn(0.75f, 1f)
            val largeAlpha = (1f - collapseProgress * 1.6f).coerceIn(0f, 1f)
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .graphicsLayer {
                  alpha = largeAlpha
                  scaleX = largeScale
                  scaleY = largeScale
                },
            ) {
              Text(
                text = if (state.activeTab == GalleryTab.FAVORITES) {
                  stringResource(R.string.gallery_tab_favorites)
                } else {
                  stringResource(R.string.gallery_tab_library)
                },
                color = TextPrimary,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
              )
              Text(
                text = MediaGroupingHelper.formatSummaryCount(state.photoCount, state.videoCount),
                color = TextSecondary,
                fontSize = 13.sp,
              )
            }
          }

          if (state.gridMode == GalleryGridMode.GROUPED_BY_DAY) {
            state.dayGroups.forEach { group ->
              item(
                key = "day_header_${group.dayKey}",
                contentType = "day_header",
                span = { GridItemSpan(state.columns) },
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 8.dp),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    text = group.title,
                    color = TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                  )
                  Text(
                    text = "${group.items.size}",
                    color = TextSecondary,
                    fontSize = 12.sp,
                  )
                }
              }

              itemsIndexed(
                items = group.items,
                key = { _, item -> "media_${group.dayKey}_${item.uri}" },
                contentType = { _, _ -> "media_thumb" },
              ) { _, item ->
                val globalIndex = uriToVisibleIndex[item.uri.toString()] ?: 0
                GridMediaCell(
                  item = item,
                  visibleIndex = globalIndex,
                  targetThumbPx = targetThumbPx,
                  thumbLoader = thumbLoader,
                  selectionMode = state.selectionMode,
                  isSelected = item.uri.toString() in state.selectedUris,
                  compactBadges = state.columns >= 4,
                  onBoundsUpdate = { idx, rect ->
                    cellBoundsInRoot[idx] = rect
                    onItemBoundsUpdated(item.uri.toString(), rect)
                  },
                  onClick = {
                    if (state.selectionMode) {
                      haptic.tick(view)
                      onToggleItemSelected(item.uri.toString())
                    } else {
                      onOpenViewer(globalIndex)
                    }
                  },
                  onLongClick = {
                    if (!state.selectionMode) {
                      haptic.confirm(view)
                      onToggleItemSelected(item.uri.toString())
                    }
                  },
                  modifier = Modifier.animateItem(
                    fadeInSpec = null,
                    fadeOutSpec = null,
                    placementSpec = spring(stiffness = Spring.StiffnessMediumLow),
                  ),
                )
              }
            }
          } else {
            itemsIndexed(
              items = state.visibleItems,
              key = { _, item -> "all_${item.uri}" },
              contentType = { _, _ -> "media_thumb" },
            ) { index, item ->
              GridMediaCell(
                item = item,
                visibleIndex = index,
                targetThumbPx = targetThumbPx,
                thumbLoader = thumbLoader,
                selectionMode = state.selectionMode,
                isSelected = item.uri.toString() in state.selectedUris,
                compactBadges = state.columns >= 4,
                onBoundsUpdate = { idx, rect ->
                  cellBoundsInRoot[idx] = rect
                  onItemBoundsUpdated(item.uri.toString(), rect)
                },
                onClick = {
                  if (state.selectionMode) {
                    haptic.tick(view)
                    onToggleItemSelected(item.uri.toString())
                  } else {
                    onOpenViewer(index)
                  }
                },
                onLongClick = {
                  if (!state.selectionMode) {
                    haptic.confirm(view)
                    onToggleItemSelected(item.uri.toString())
                  }
                },
                modifier = Modifier.animateItem(
                  fadeInSpec = null,
                  fadeOutSpec = null,
                  placementSpec = spring(stiffness = Spring.StiffnessMediumLow),
                ),
              )
            }
          }

          // Bottom item count footer ala iOS Photos ("128 Foto, 12 Video")
          item(
            key = "summary_footer",
            contentType = "summary_footer",
            span = { GridItemSpan(state.columns) },
          ) {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .padding(top = 24.dp, bottom = 12.dp),
              contentAlignment = Alignment.Center,
            ) {
              Text(
                text = MediaGroupingHelper.formatSummaryCount(state.photoCount, state.videoCount),
                color = TextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
              )
            }
          }
        }

        // Interactive right-edge fast scroller with floating date bubble
        if (state.visibleItems.size >= 12) {
          LibraryFastScroller(
            gridState = gridState,
            items = state.visibleItems,
            modifier = Modifier
              .align(Alignment.CenterEnd)
              .statusBarsPadding()
              .navigationBarsPadding()
              .padding(top = 64.dp, bottom = 96.dp, end = 4.dp),
          )
        }
      }
    }

    // Floating iOS Glass Top Bar (Collapsing compact title + Back + Mode + Pilih/Selesai)
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .zIndex(20f)
        .displayCutoutPadding()
        .statusBarsPadding()
        .padding(horizontal = 10.dp, vertical = 6.dp)
        .align(Alignment.TopCenter),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        // Left: Enlarged >=56dp hitbox around Back-to-Camera button outside GlassSurface
        val backDesc = stringResource(R.string.cd_gallery_back)
        Box(
          modifier = Modifier
            .defaultMinSize(minWidth = 56.dp, minHeight = 56.dp)
            .size(56.dp)
            .clip(CircleShape)
            .semantics { contentDescription = backDesc }
            .testTag("gallery_back_button")
            .clickable {
              Log.d("SoftCamGalleryExit", "LibraryGrid back button clicked -> onClose")
              haptic.tick(view)
              onClose()
            },
          contentAlignment = Alignment.Center,
        ) {
          GlassSurface(
            shape = CircleShape,
            tintAlpha = 0.46f,
            tintColor = Color(0xFF1C1C1E),
            blurRadius = 18.dp,
            enableTouchMorph = false,
            modifier = Modifier.size(44.dp),
          ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              SfChevronBackIcon(tint = TextPrimary, size = 19.dp)
            }
          }
        }

        // Right: Grid grouping toggle + Pilih/Selesai pill
        Row(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (!state.selectionMode && state.visibleItems.isNotEmpty()) {
            GlassSurface(
              shape = CircleShape,
              tintAlpha = 0.42f,
              tintColor = Color(0xFF1C1C1E),
              blurRadius = 18.dp,
              enableTouchMorph = true,
              modifier = Modifier
                .clip(CircleShape)
                .clickable {
                  haptic.tick(view)
                  onToggleGridMode()
                }
                .testTag("gallery_grid_mode_button"),
            ) {
              Text(
                text = state.gridMode.label,
                color = TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
              )
            }
          }

          if (state.visibleItems.isNotEmpty()) {
            GlassSurface(
              shape = CircleShape,
              tintAlpha = if (state.selectionMode) 0.65f else 0.42f,
              tintColor = if (state.selectionMode) IosBlue else Color(0xFF1C1C1E),
              blurRadius = 18.dp,
              enableTouchMorph = true,
              modifier = Modifier
                .clip(CircleShape)
                .clickable {
                  haptic.tick(view)
                  onToggleSelectionMode()
                }
                .testTag("gallery_select_button"),
            ) {
              Text(
                text = if (state.selectionMode) {
                  stringResource(R.string.gallery_done)
                } else {
                  stringResource(R.string.gallery_select)
                },
                color = TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
              )
            }
          }
        }
      }

      // Centered compact title fades in smoothly when large title scrolls out
      if (titleAlpha > 0.02f) {
        Box(
          modifier = Modifier
            .align(Alignment.Center)
            .graphicsLayer { alpha = titleAlpha },
        ) {
          GlassSurface(
            shape = CircleShape,
            tintAlpha = 0.42f,
            tintColor = Color(0xFF1C1C1E),
            blurRadius = 18.dp,
          ) {
            Text(
              text = state.activeTab.label,
              color = TextPrimary,
              fontSize = 15.sp,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
          }
        }
      }
    }

    // Bottom Floating Bar: Selection actions OR Liquid Glass Tab Bar
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp, vertical = 16.dp)
        .align(Alignment.BottomCenter),
      contentAlignment = Alignment.Center,
    ) {
      AnimatedVisibility(
        visible = state.selectionMode,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
      ) {
        val count = state.selectedUris.size
        GlassToolbar(modifier = Modifier.testTag("gallery_selection_toolbar")) {
          GlassToolbarIconButton(
            onClick = onShareSelected,
            contentDescriptionText = stringResource(R.string.cd_share),
            enabled = count > 0,
            modifier = Modifier.testTag("gallery_selection_share"),
          ) {
            SfShareIcon(
              tint = if (count > 0) TextPrimary else TextSecondary.copy(alpha = 0.45f),
            )
          }

          Text(
            text = if (count == 0) {
              stringResource(R.string.gallery_select_items)
            } else {
              stringResource(R.string.gallery_selected_count, count)
            },
            color = TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
          )

          GlassToolbarIconButton(
            onClick = onDeleteSelected,
            contentDescriptionText = stringResource(R.string.cd_delete),
            enabled = count > 0,
            modifier = Modifier.testTag("gallery_selection_delete"),
          ) {
            SfTrashIcon(
              tint = if (count > 0) IosRed else TextSecondary.copy(alpha = 0.45f),
            )
          }
        }
      }

      AnimatedVisibility(
        visible = !state.selectionMode,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
      ) {
        GlassTabBar(
          activeTab = state.activeTab,
          onSelectTab = onSelectTab,
        )
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GridMediaCell(
  item: SoftCamMediaItem,
  visibleIndex: Int,
  targetThumbPx: Int,
  thumbLoader: coil.ImageLoader,
  selectionMode: Boolean,
  isSelected: Boolean,
  compactBadges: Boolean,
  onBoundsUpdate: (Int, Rect) -> Unit,
  onClick: () -> Unit,
  onLongClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val desc = buildString {
    append(if (item.isVideo) "Video" else if (item.isMotionPhoto) "Foto Live" else "Foto")
    append(" ")
    append(item.displayName)
    if (isSelected) append(", dipilih")
  }

  Box(
    modifier = modifier
      .fillMaxWidth()
      .aspectRatio(1f)
      .background(Color(0xFF141416))
      .onGloballyPositioned { coords ->
        onBoundsUpdate(visibleIndex, coords.boundsInRoot())
      }
      .semantics { contentDescription = desc }
      .combinedClickable(
        onClick = onClick,
        onLongClick = onLongClick,
      )
      .testTag("grid_item_$visibleIndex"),
  ) {
    val thumbContext = LocalContext.current
    AsyncImage(
      model = remember(thumbContext, item.uri, item.isVideo, targetThumbPx) {
        coil.request.ImageRequest.Builder(thumbContext)
          .data(GalleryThumbRequest(item.uri, item.isVideo, targetThumbPx))
          .size(targetThumbPx, targetThumbPx)
          .build()
      },
      imageLoader = thumbLoader,
      contentDescription = null,
      contentScale = ContentScale.Crop,
      filterQuality = FilterQuality.High,
      modifier = Modifier.fillMaxSize(),
    )

    // Bottom gradient scrim for video duration or favorite readability
    if (item.isVideo || item.isFavorite) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(34.dp)
          .align(Alignment.BottomCenter)
          .background(
            Brush.verticalGradient(
              colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.56f)),
            ),
          ),
      )
    }

    // Minimalist Live badge (top-left)
    if (item.isMotionPhoto && !compactBadges) {
      SfLivePhotoIcon(
        active = true,
        tint = Color.White.copy(alpha = 0.92f),
        size = 15.dp,
        modifier = Modifier
          .align(Alignment.TopStart)
          .padding(5.dp),
      )
    }

    // Minimalist Favorite heart (bottom-left)
    if (item.isFavorite && !compactBadges) {
      SfHeartIcon(
        filled = true,
        tint = Color.White.copy(alpha = 0.94f),
        size = 13.dp,
        modifier = Modifier
          .align(Alignment.BottomStart)
          .padding(5.dp),
      )
    }

    // Video duration badge (bottom-right)
    if (item.isVideo && !compactBadges) {
      Text(
        text = GalleryDateFormatter.formatDuration(item.durationMs),
        color = Color.White,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        style = TextStyle(
          fontFeatureSettings = "tnum",
          shadow = Shadow(color = Color.Black.copy(alpha = 0.65f), blurRadius = 4f),
        ),
        modifier = Modifier
          .align(Alignment.BottomEnd)
          .padding(horizontal = 5.dp, vertical = 4.dp),
      )
    }

    // Selection overlay & iOS blue checkmark
    if (selectionMode) {
      if (isSelected) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(Color.White.copy(alpha = 0.18f)),
        )
      }
      Box(
        modifier = Modifier
          .align(Alignment.BottomEnd)
          .padding(6.dp)
          .size(22.dp)
          .clip(CircleShape)
          .background(if (isSelected) IosBlue else Color.Black.copy(alpha = 0.25f))
          .border(width = 1.5.dp, color = Color.White, shape = CircleShape),
        contentAlignment = Alignment.Center,
      ) {
        if (isSelected) {
          SfCheckmarkIcon(tint = Color.White, size = 12.dp)
        }
      }
    }
  }
}

@Composable
private fun LibraryFastScroller(
  gridState: LazyGridState,
  items: List<SoftCamMediaItem>,
  modifier: Modifier = Modifier,
) {
  val scope = rememberCoroutineScope()
  val isScrolling by remember { derivedStateOf { gridState.isScrollInProgress } }
  var isDragging by remember { mutableStateOf(false) }
  var dragFraction by remember { mutableFloatStateOf(0f) }

  val currentFraction by remember(items.size) {
    derivedStateOf {
      if (items.size <= 1) 0f
      else (gridState.firstVisibleItemIndex.toFloat() / items.size.toFloat()).coerceIn(0f, 1f)
    }
  }
  val activeFraction = if (isDragging) dragFraction else currentFraction
  val visible = isScrolling || isDragging

  AnimatedVisibility(
    visible = visible,
    enter = fadeIn(),
    exit = fadeOut(),
    modifier = modifier,
  ) {
    BoxWithConstraints(
      modifier = Modifier
        .fillMaxHeight()
        .width(130.dp),
      contentAlignment = Alignment.TopEnd,
    ) {
      val trackHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
      val thumbHeightPx = with(LocalDensity.current) { 44.dp.toPx() }
      val usablePx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
      val thumbY = (activeFraction * usablePx).roundToInt()

      val hoveredItemIndex = (activeFraction * items.lastIndex).roundToInt().coerceIn(0, items.lastIndex)
      val hoveredDate = remember(hoveredItemIndex, items) {
        GalleryDateFormatter.formatDayHeader(items[hoveredItemIndex].dateAddedSec)
      }

      if (isDragging) {
        GlassSurface(
          shape = RoundedCornerShape(999.dp),
          tintAlpha = 0.58f,
          tintColor = Color(0xFF1C1C1E),
          modifier = Modifier
            .offset { IntOffset(x = (-34).dp.roundToPx(), y = thumbY) },
        ) {
          Text(
            text = hoveredDate,
            color = TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
          )
        }
      }

      // Vertical drag handle
      Box(
        modifier = Modifier
          .offset { IntOffset(x = 0, y = thumbY) }
          .width(24.dp)
          .height(44.dp)
          .pointerInput(items.size, usablePx) {
            detectVerticalDragGestures(
              onDragStart = { offset ->
                isDragging = true
                dragFraction = activeFraction
              },
              onDragEnd = { isDragging = false },
              onDragCancel = { isDragging = false },
            ) { change, dragAmount ->
              change.consume()
              dragFraction = (dragFraction + dragAmount / usablePx).coerceIn(0f, 1f)
              val targetIdx = (dragFraction * items.lastIndex).roundToInt().coerceIn(0, items.lastIndex)
              scope.launch {
                gridState.scrollToItem(targetIdx)
              }
            }
          },
        contentAlignment = Alignment.CenterEnd,
      ) {
        GlassSurface(
          shape = RoundedCornerShape(999.dp),
          tintAlpha = 0.65f,
          tintColor = Color(0xFF2C2C2E),
          blurRadius = 10.dp,
          modifier = Modifier
            .width(10.dp)
            .height(36.dp),
        ) {}
      }
    }
  }
}

@Composable
private fun LibraryEmptyState(
  tab: GalleryTab,
  modifier: Modifier = Modifier,
) {
  Box(modifier = modifier, contentAlignment = Alignment.Center) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      modifier = Modifier.padding(horizontal = 36.dp),
    ) {
      if (tab == GalleryTab.FAVORITES) {
        SfHeartIcon(filled = false, tint = TextSecondary, size = 44.dp)
      } else {
        SfLivePhotoIcon(active = true, tint = TextSecondary, size = 44.dp)
      }
      Spacer(modifier = Modifier.height(14.dp))
      Text(
        text = if (tab == GalleryTab.FAVORITES) {
          stringResource(R.string.gallery_favorites_empty)
        } else {
          stringResource(R.string.gallery_empty)
        },
        color = TextPrimary,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
      )
      Spacer(modifier = Modifier.height(6.dp))
      Text(
        text = if (tab == GalleryTab.FAVORITES) {
          stringResource(R.string.gallery_favorites_empty_sub)
        } else {
          stringResource(R.string.gallery_empty_sub)
        },
        color = TextSecondary,
        fontSize = 13.sp,
        textAlign = TextAlign.Center,
      )
    }
  }
}

private fun findIndexAtOffset(boundsMap: Map<Int, Rect>, position: Offset): Int {
  for ((idx, rect) in boundsMap) {
    if (rect.contains(position)) return idx
  }
  return -1
}
