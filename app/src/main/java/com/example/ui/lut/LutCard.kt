package com.example.ui.lut

import android.graphics.Bitmap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.lut.LutItem
import com.example.lut.LutSource
import com.example.ui.glass.GlassSurface
import com.example.ui.theme.IosYellow
import com.example.ui.theme.SoftCamBlack
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.util.HapticFeedbackHelper

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LutCard(
  item: LutItem,
  selected: Boolean,
  loadThumbnail: suspend (LutItem) -> Bitmap?,
  onSelect: () -> Unit,
  onLongPress: () -> Unit,
  onToggleFavorite: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val view = LocalView.current
  val haptic = remember { HapticFeedbackHelper() }
  val thumbBitmap by produceState<Bitmap?>(initialValue = null, item.id, item.thumbnailPath) {
    value = loadThumbnail(item)
  }

  val borderColor = if (selected) IosYellow else Color.White.copy(alpha = 0.16f)
  val borderWidth = if (selected) 2.dp else 0.75.dp
  val cardShape = RoundedCornerShape(18.dp)
  val cardDesc = "${item.name}, ${if (item.source == LutSource.BUILTIN) "Bawaan" else "Impor"}"

  GlassSurface(
    modifier = modifier
      .fillMaxWidth()
      .clip(cardShape)
      .border(borderWidth, borderColor, cardShape)
      .testTag("lut_card_${item.id}")
      .semantics { contentDescription = cardDesc }
      .combinedClickable(
        onClick = {
          haptic.tick(view)
          onSelect()
        },
        onLongClick = {
          haptic.heavyLock(view)
          onLongPress()
        },
      ),
    shape = cardShape,
    tintAlpha = if (selected) 0.56f else 0.40f,
    blurRadius = 14.dp,
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .aspectRatio(4f / 3f)
          .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)),
      ) {
        val bmp = thumbBitmap
        if (bmp != null && !bmp.isRecycled) {
          Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        } else {
          ShimmerPlaceholder(modifier = Modifier.fillMaxSize())
        }

        // Subtle dark gradient for legible badges & titles
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(
              Brush.verticalGradient(
                0f to Color.Black.copy(alpha = 0.25f),
                0.45f to Color.Transparent,
                1f to Color.Black.copy(alpha = 0.55f),
              ),
            ),
        )

        // Grid size or "Asli" badge top-left
        val gridLabel = if (item.isIdentity) {
          stringResource(R.string.lut_badge_identity)
        } else {
          "${item.gridSize}³"
        }
        Box(
          modifier = Modifier
            .align(Alignment.TopStart)
            .padding(7.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 7.dp, vertical = 2.5.dp),
        ) {
          Text(
            text = gridLabel,
            color = if (selected) IosYellow else TextPrimary,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
          )
        }

        // Favorite star toggle top-right (not shown for identity LUT)
        if (!item.isIdentity) {
          Box(
            modifier = Modifier
              .align(Alignment.TopEnd)
              .minimumInteractiveComponentSize()
              .size(34.dp)
              .clip(CircleShape)
              .testTag("lut_fav_${item.id}")
              .clickable {
                haptic.tick(view)
                onToggleFavorite()
              },
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = if (item.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
              contentDescription = stringResource(R.string.cd_lut_favorite),
              tint = if (item.isFavorite) IosYellow else Color.White.copy(alpha = 0.8f),
              modifier = Modifier.size(18.dp),
            )
          }
        }
      }

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = item.name,
            color = if (selected) IosYellow else TextPrimary,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )
        }

        Row(
          horizontalArrangement = Arrangement.spacedBy(5.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val badgeText = if (item.source == LutSource.BUILTIN) {
            stringResource(R.string.lut_badge_builtin)
          } else {
            stringResource(R.string.lut_badge_imported)
          }
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(6.dp))
              .background(
                if (item.source == LutSource.IMPORTED) {
                  IosYellow.copy(alpha = 0.2f)
                } else {
                  Color.White.copy(alpha = 0.12f)
                },
              )
              .padding(horizontal = 5.dp, vertical = 1.5.dp),
          ) {
            Text(
              text = badgeText,
              color = if (item.source == LutSource.IMPORTED) IosYellow else TextSecondary,
              fontSize = 9.sp,
              fontWeight = FontWeight.SemiBold,
            )
          }
          Text(
            text = item.description,
            color = TextSecondary,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )
        }
      }
    }
  }
}

@Composable
fun ShimmerPlaceholder(modifier: Modifier = Modifier) {
  val transition = rememberInfiniteTransition(label = "lut_shimmer")
  val shift by transition.animateFloat(
    initialValue = 0f,
    targetValue = 600f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 1050, easing = LinearEasing),
      repeatMode = RepeatMode.Restart,
    ),
    label = "lut_shimmer_shift",
  )
  val brush = Brush.linearGradient(
    colors = listOf(
      SoftCamBlack,
      Color.White.copy(alpha = 0.11f),
      SoftCamBlack,
    ),
    start = Offset(shift - 300f, 0f),
    end = Offset(shift, 300f),
  )
  Box(modifier = modifier.background(brush))
}
