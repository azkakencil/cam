package com.example.media.gallery

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.media.SoftCamMediaItem
import com.example.util.HapticFeedbackHelper

@Composable
fun Filmstrip(
  items: List<SoftCamMediaItem>,
  currentIndex: Int,
  onSelectIndex: (Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  if (items.size <= 1) return
  val context = LocalContext.current
  val view = LocalView.current
  val haptic = remember { HapticFeedbackHelper() }
  val thumbLoader = remember(context) { GalleryThumbnailLoaderFactory.get(context) }
  val listState = rememberLazyListState()

  LaunchedEffect(currentIndex) {
    if (currentIndex in items.indices) {
      val visible = listState.layoutInfo.visibleItemsInfo
      val isCenteredAlready = visible.any { it.index == currentIndex }
      if (!isCenteredAlready) {
        listState.animateScrollToItem((currentIndex - 2).coerceAtLeast(0))
      } else {
        listState.animateScrollToItem((currentIndex - 3).coerceAtLeast(0))
      }
    }
  }

  LazyRow(
    state = listState,
    contentPadding = PaddingValues(horizontal = 140.dp),
    horizontalArrangement = Arrangement.spacedBy(2.dp),
    verticalAlignment = Alignment.CenterVertically,
    modifier = modifier
      .fillMaxWidth()
      .height(42.dp)
      .testTag("viewer_filmstrip"),
  ) {
    itemsIndexed(
      items = items,
      key = { _, item -> "strip_${item.uri}" },
      contentType = { _, _ -> "filmstrip_thumb" },
    ) { index, item ->
      val isActive = index == currentIndex
      val thumbWidth by animateDpAsState(
        targetValue = if (isActive) 34.dp else 20.dp,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow),
        label = "strip_width",
      )
      val horizontalMargin by animateDpAsState(
        targetValue = if (isActive) 4.dp else 0.dp,
        label = "strip_margin",
      )

      Box(
        modifier = Modifier
          .padding(horizontal = horizontalMargin)
          .width(thumbWidth)
          .height(36.dp)
          .clip(RoundedCornerShape(3.dp))
          .background(Color(0xFF1C1C1E))
          .then(
            if (isActive) {
              Modifier.border(1.5.dp, Color.White, RoundedCornerShape(3.dp))
            } else {
              Modifier
            }
          )
          .clickable {
            haptic.tick(view)
            onSelectIndex(index)
          }
          .testTag("filmstrip_item_$index"),
      ) {
        AsyncImage(
          model = remember(item.uri, item.isVideo) {
            GalleryThumbRequest(item.uri, item.isVideo, targetPx = 140)
          },
          imageLoader = thumbLoader,
          contentDescription = item.displayName,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
      }
    }
  }
}
