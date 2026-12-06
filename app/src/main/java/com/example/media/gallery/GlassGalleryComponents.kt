package com.example.media.gallery

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.R
import com.example.settings.SmoothUiQuality
import com.example.ui.glass.GlassSurface
import com.example.ui.glass.LocalGlassQuality
import com.example.ui.icons.SfHeartIcon
import com.example.ui.icons.SfLibraryGridIcon
import com.example.ui.theme.IosBlue
import com.example.ui.theme.IosRed
import com.example.ui.theme.IosYellow
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.util.HapticFeedbackHelper

@Composable
fun GlassTabBar(
  activeTab: GalleryTab,
  onSelectTab: (GalleryTab) -> Unit,
  modifier: Modifier = Modifier,
) {
  val view = LocalView.current
  val haptic = remember { HapticFeedbackHelper() }
  val quality = LocalGlassQuality.current

  GlassSurface(
    modifier = modifier,
    shape = CircleShape,
    tintAlpha = 0.44f,
    tintColor = Color(0xFF1C1C1E),
    blurRadius = 22.dp,
    enableTouchMorph = true,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
      horizontalArrangement = Arrangement.spacedBy(4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      GalleryTab.entries.forEach { tab ->
        val selected = tab == activeTab
        val pillBg by animateColorAsState(
          targetValue = if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent,
          label = "tab_bg",
        )
        val tint = if (selected) IosYellow else TextPrimary.copy(alpha = 0.85f)
        val scale by animateFloatAsState(
          targetValue = if (selected && quality != SmoothUiQuality.OFF) 1.0f else 0.96f,
          animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
          label = "tab_scale",
        )
        val tag = if (tab == GalleryTab.LIBRARY) "gallery_tab_library" else "gallery_tab_favorites"
        Row(
          modifier = Modifier
            .testTag(tag)
            .graphicsLayer {
              scaleX = scale
              scaleY = scale
            }
            .clip(CircleShape)
            .background(pillBg)
            .clickable(role = Role.Tab) {
              haptic.tick(view)
              onSelectTab(tab)
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
          when (tab) {
            GalleryTab.LIBRARY -> SfLibraryGridIcon(tint = tint, size = 16.dp)
            GalleryTab.FAVORITES -> SfHeartIcon(filled = selected, tint = tint, size = 16.dp)
          }
          Text(
            text = tab.label,
            color = tint,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
          )
        }
      }
    }
  }
}

@Composable
fun GlassToolbar(
  modifier: Modifier = Modifier,
  content: @Composable RowScope.() -> Unit,
) {
  GlassSurface(
    modifier = modifier.fillMaxWidth(),
    shape = CircleShape,
    tintAlpha = 0.44f,
    tintColor = Color(0xFF1C1C1E),
    blurRadius = 22.dp,
    enableTouchMorph = true,
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 18.dp, vertical = 6.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
      content = content,
    )
  }
}

@Composable
fun GlassToolbarIconButton(
  onClick: () -> Unit,
  contentDescriptionText: String,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  content: @Composable () -> Unit,
) {
  val view = LocalView.current
  val haptic = remember { HapticFeedbackHelper() }
  Box(
    modifier = modifier
      .size(48.dp)
      .clip(CircleShape)
      .semantics { contentDescription = contentDescriptionText }
      .clickable(
        enabled = enabled,
        role = Role.Button,
        onClick = {
          haptic.tick(view)
          onClick()
        },
      ),
    contentAlignment = Alignment.Center,
  ) {
    content()
  }
}

@Composable
fun GlassConfirmationDialog(
  title: String,
  message: String,
  confirmLabel: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  Dialog(onDismissRequest = onDismiss) {
    GlassSurface(
      shape = RoundedCornerShape(24.dp),
      tintAlpha = 0.78f,
      tintColor = Color(0xFF1C1C1E),
      blurRadius = 26.dp,
      modifier = Modifier
        .fillMaxWidth()
        .widthIn(max = 320.dp)
        .testTag("gallery_delete_dialog"),
    ) {
      Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Column(
          modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Text(
            text = title,
            color = TextPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(6.dp))
          Text(
            text = message,
            color = TextSecondary,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
          )
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.14f), thickness = 0.5.dp)
        Row(modifier = Modifier.fillMaxWidth().height(48.dp)) {
          Box(
            modifier = Modifier
              .weight(1f)
              .fillMaxSize()
              .clickable { onDismiss() }
              .testTag("gallery_delete_cancel"),
            contentAlignment = Alignment.Center,
          ) {
            Text(
              text = stringResource(R.string.lut_cancel),
              color = IosBlue,
              fontSize = 16.sp,
              fontWeight = FontWeight.Medium,
            )
          }
          Box(
            modifier = Modifier
              .width(0.5.dp)
              .fillMaxSize()
              .background(Color.White.copy(alpha = 0.14f)),
          )
          Box(
            modifier = Modifier
              .weight(1f)
              .fillMaxSize()
              .clickable { onConfirm() }
              .testTag("gallery_delete_confirm"),
            contentAlignment = Alignment.Center,
          ) {
            Text(
              text = confirmLabel,
              color = IosRed,
              fontSize = 16.sp,
              fontWeight = FontWeight.SemiBold,
            )
          }
        }
      }
    }
  }
}

@Composable
fun GlassMenuOverlayScrim(
  visible: Boolean,
  onDismiss: () -> Unit,
  content: @Composable () -> Unit,
) {
  if (!visible) return
  val source = remember { MutableInteractionSource() }
  Box(
    modifier = Modifier
      .fillMaxSize()
      .clickable(
        interactionSource = source,
        indication = null,
        onClick = onDismiss,
      ),
  ) {
    content()
  }
}
