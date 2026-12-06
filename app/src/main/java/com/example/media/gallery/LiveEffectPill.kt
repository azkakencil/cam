package com.example.media.gallery

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.glass.GlassSurface
import com.example.ui.icons.SfLiveBounceIcon
import com.example.ui.icons.SfLiveLongExposureIcon
import com.example.ui.icons.SfLiveLoopIcon
import com.example.ui.icons.SfLivePhotoIcon
import com.example.ui.icons.SfSpeakerIcon
import com.example.ui.theme.IosYellow
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.util.HapticFeedbackHelper

@Composable
fun LiveEffectPill(
  activeEffect: LiveEffectMode,
  isPlaying: Boolean,
  isLoadingEffect: Boolean,
  hasAudio: Boolean,
  isMuted: Boolean,
  onToggleMenu: () -> Unit,
  onToggleMute: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val view = LocalView.current
  val haptic = remember { HapticFeedbackHelper() }

  val highlighted = isPlaying ||
    activeEffect == LiveEffectMode.LOOP ||
    activeEffect == LiveEffectMode.BOUNCE ||
    activeEffect == LiveEffectMode.LONG_EXPOSURE

  val tintColor by animateColorAsState(
    targetValue = when {
      highlighted -> IosYellow
      activeEffect == LiveEffectMode.OFF -> TextSecondary
      else -> TextPrimary
    },
    label = "live_pill_tint",
  )

  val pillScale by animateFloatAsState(
    targetValue = if (isPlaying) 1.05f else 1f,
    animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow),
    label = "live_pill_scale",
  )

  val labelText = when (activeEffect) {
    LiveEffectMode.LIVE, LiveEffectMode.OFF -> stringResource(R.string.live_badge)
    LiveEffectMode.LOOP -> stringResource(R.string.live_effect_loop).uppercase()
    LiveEffectMode.BOUNCE -> stringResource(R.string.live_effect_bounce).uppercase()
    LiveEffectMode.LONG_EXPOSURE -> stringResource(R.string.live_effect_long_exposure).uppercase()
  }

  Row(
    modifier = modifier,
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    GlassSurface(
      shape = RoundedCornerShape(999.dp),
      tintAlpha = 0.46f,
      tintColor = Color(0xFF1C1C1E),
      blurRadius = 18.dp,
      enableTouchMorph = true,
      modifier = Modifier
        .graphicsLayer {
          scaleX = pillScale
          scaleY = pillScale
        }
        .clip(RoundedCornerShape(999.dp))
        .clickable(role = Role.DropdownList) {
          haptic.tick(view)
          onToggleMenu()
        }
        .testTag("live_effect_pill"),
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        if (isLoadingEffect) {
          CircularProgressIndicator(
            color = IosYellow,
            strokeWidth = 2.dp,
            modifier = Modifier.size(15.dp),
          )
        } else {
          LiveEffectBadgeIcon(effect = activeEffect, tint = tintColor)
        }
        Text(
          text = labelText,
          color = tintColor,
          fontSize = 11.5.sp,
          fontWeight = FontWeight.Bold,
          letterSpacing = 0.6.sp,
        )
        Text(
          text = "▾",
          color = tintColor.copy(alpha = 0.85f),
          fontSize = 11.sp,
        )
      }
    }

    if (hasAudio && activeEffect != LiveEffectMode.OFF && activeEffect != LiveEffectMode.LONG_EXPOSURE) {
      val muteDesc = if (isMuted) {
        stringResource(R.string.cd_unmute_audio)
      } else {
        stringResource(R.string.cd_mute_audio)
      }
      GlassSurface(
        shape = CircleShape,
        tintAlpha = 0.46f,
        tintColor = Color(0xFF1C1C1E),
        blurRadius = 18.dp,
        enableTouchMorph = true,
        modifier = Modifier
          .size(34.dp)
          .clip(CircleShape)
          .semantics { contentDescription = muteDesc }
          .clickable(role = Role.Button) {
            haptic.tick(view)
            onToggleMute()
          }
          .testTag("live_audio_mute_button"),
      ) {
        Box(modifier = Modifier.padding(7.dp), contentAlignment = Alignment.Center) {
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

@Composable
fun LiveEffectBadgeIcon(
  effect: LiveEffectMode,
  tint: Color,
) {
  when (effect) {
    LiveEffectMode.LIVE -> SfLivePhotoIcon(active = true, tint = tint, size = 16.dp)
    LiveEffectMode.LOOP -> SfLiveLoopIcon(tint = tint, size = 16.dp)
    LiveEffectMode.BOUNCE -> SfLiveBounceIcon(tint = tint, size = 16.dp)
    LiveEffectMode.LONG_EXPOSURE -> SfLiveLongExposureIcon(tint = tint, size = 16.dp)
    LiveEffectMode.OFF -> SfLivePhotoIcon(active = false, tint = tint, size = 16.dp)
  }
}
