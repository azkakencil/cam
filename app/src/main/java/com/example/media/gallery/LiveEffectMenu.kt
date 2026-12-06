package com.example.media.gallery

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.settings.SmoothUiQuality
import com.example.ui.glass.GlassSurface
import com.example.ui.glass.LocalGlassQuality
import com.example.ui.icons.SfCheckmarkIcon
import com.example.ui.theme.IosYellow
import com.example.ui.theme.TextPrimary
import com.example.util.HapticFeedbackHelper

@Composable
fun LiveEffectMenu(
  visible: Boolean,
  selectedEffect: LiveEffectMode,
  onSelectEffect: (LiveEffectMode) -> Unit,
  modifier: Modifier = Modifier,
) {
  val view = LocalView.current
  val haptic = remember { HapticFeedbackHelper() }
  val quality = LocalGlassQuality.current

  AnimatedVisibility(
    visible = visible,
    enter = if (quality == SmoothUiQuality.OFF) {
      fadeIn()
    } else {
      fadeIn() + scaleIn(
        initialScale = 0.72f,
        transformOrigin = TransformOrigin(0f, 0f),
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium),
      )
    },
    exit = if (quality == SmoothUiQuality.OFF) {
      fadeOut()
    } else {
      fadeOut() + scaleOut(
        targetScale = 0.78f,
        transformOrigin = TransformOrigin(0f, 0f),
      )
    },
    modifier = modifier.testTag("live_effect_menu"),
  ) {
    GlassSurface(
      shape = RoundedCornerShape(20.dp),
      tintAlpha = 0.78f,
      tintColor = Color(0xFF1C1C1E),
      blurRadius = 24.dp,
      enableTouchMorph = true,
      modifier = Modifier.width(216.dp),
    ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        LiveEffectMode.entries.forEachIndexed { idx, effect ->
          val isSelected = effect == selectedEffect
          val tint = if (isSelected) IosYellow else TextPrimary
          val label = when (effect) {
            LiveEffectMode.LIVE -> stringResource(R.string.live_effect_live)
            LiveEffectMode.LOOP -> stringResource(R.string.live_effect_loop)
            LiveEffectMode.BOUNCE -> stringResource(R.string.live_effect_bounce)
            LiveEffectMode.LONG_EXPOSURE -> stringResource(R.string.live_effect_long_exposure)
            LiveEffectMode.OFF -> stringResource(R.string.live_effect_off)
          }

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .clickable(role = Role.RadioButton) {
                haptic.tick(view)
                onSelectEffect(effect)
              }
              .padding(horizontal = 16.dp, vertical = 12.dp)
              .testTag("live_effect_option_${effect.name}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              LiveEffectBadgeIcon(effect = effect, tint = tint)
              Text(
                text = label,
                color = tint,
                fontSize = 14.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
              )
            }
            if (isSelected) {
              SfCheckmarkIcon(tint = IosYellow, size = 15.dp)
            } else {
              Spacer(modifier = Modifier.width(15.dp))
            }
          }

          if (idx < LiveEffectMode.entries.lastIndex) {
            HorizontalDivider(
              color = Color.White.copy(alpha = 0.12f),
              thickness = 0.5.dp,
            )
          }
        }
      }
    }
  }
}
