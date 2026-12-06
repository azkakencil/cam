package com.example.ui.lut

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.lut.LutConstants
import com.example.ui.glass.GlassSurface
import com.example.ui.theme.IosYellow
import com.example.ui.theme.SoftCamBlack
import com.example.ui.theme.TabularNumericStyle
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.util.HapticFeedbackHelper

/**
 * Fluid Glass 4-stop capsule selector (25% | 50% | 75% | 100%) with spring morphing highlight.
 */
@Composable
fun IntensitySelector(
  selectedIntensity: Int,
  onSelectIntensity: (Int) -> Unit,
  modifier: Modifier = Modifier,
  compact: Boolean = false,
) {
  val view = LocalView.current
  val haptic = remember { HapticFeedbackHelper() }
  val stops = LutConstants.ALLOWED_INTENSITIES
  val selectedIndex = stops.indexOf(selectedIntensity).let { if (it >= 0) it else stops.lastIndex }

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = stringResource(R.string.lut_intensity_label),
        color = TextSecondary,
        fontSize = if (compact) 11.sp else 12.5.sp,
        fontWeight = FontWeight.Medium,
      )
      Text(
        text = "${stops[selectedIndex]}%",
        style = TabularNumericStyle.copy(
          color = IosYellow,
          fontSize = if (compact) 11.5.sp else 13.sp,
          fontWeight = FontWeight.Bold,
        ),
      )
    }

    GlassSurface(
      modifier = Modifier
        .fillMaxWidth()
        .testTag("lut_intensity_selector"),
      shape = RoundedCornerShape(999.dp),
      tintAlpha = 0.38f,
      blurRadius = 16.dp,
    ) {
      val capsuleHeight = if (compact) 44.dp else 48.dp
      val pillHeight = capsuleHeight - 8.dp
      BoxWithConstraints(
        modifier = Modifier
          .fillMaxWidth()
          .height(capsuleHeight)
          .padding(4.dp),
      ) {
        val itemWidth = maxWidth / stops.size
        val indicatorOffset by animateDpAsState(
          targetValue = itemWidth * selectedIndex,
          animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium),
          label = "lut_intensity_blob_offset",
        )

        Box(
          modifier = Modifier
            .offset(x = indicatorOffset)
            .width(itemWidth)
            .height(pillHeight)
            .clip(RoundedCornerShape(999.dp))
            .background(IosYellow),
        )

        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          stops.forEach { stop ->
            val active = stop == stops[selectedIndex]
            val textColor by animateColorAsState(
              targetValue = if (active) SoftCamBlack else TextPrimary,
              label = "lut_intensity_text_$stop",
            )
            Box(
              modifier = Modifier
                .width(itemWidth)
                .height(pillHeight)
                .clip(RoundedCornerShape(999.dp))
                .testTag("lut_intensity_$stop")
                .clickable(
                  interactionSource = remember { MutableInteractionSource() },
                  indication = null,
                ) {
                  if (!active) {
                    haptic.tick(view)
                    onSelectIntensity(stop)
                  }
                },
              contentAlignment = Alignment.Center,
            ) {
              Text(
                text = "$stop%",
                color = textColor,
                fontSize = if (compact) 11.5.sp else 12.5.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 1,
              )
            }
          }
        }
      }
    }
  }
}

/**
 * Hold-to-compare glass pill that temporarily shows the original ungraded image while pressed.
 */
@Composable
fun CompareOriginalPill(
  isComparing: Boolean,
  onComparingChange: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  val view = LocalView.current
  val haptic = remember { HapticFeedbackHelper() }

  GlassSurface(
    modifier = modifier
      .minimumInteractiveComponentSize()
      .testTag("lut_compare_button")
      .border(
        width = 0.75.dp,
        color = if (isComparing) IosYellow else Color.White.copy(alpha = 0.25f),
        shape = RoundedCornerShape(999.dp),
      )
      .pointerInput(Unit) {
        detectTapGestures(
          onPress = {
            haptic.tick(view)
            onComparingChange(true)
            try {
              tryAwaitRelease()
            } finally {
              onComparingChange(false)
            }
          },
        )
      },
    shape = RoundedCornerShape(999.dp),
    tintAlpha = if (isComparing) 0.72f else 0.42f,
    blurRadius = 16.dp,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = Icons.Rounded.Visibility,
        contentDescription = stringResource(R.string.lut_compare_button),
        tint = if (isComparing) IosYellow else TextPrimary,
        modifier = Modifier.size(16.dp),
      )
      Text(
        text = if (isComparing) {
          stringResource(R.string.lut_compare_active)
        } else {
          stringResource(R.string.lut_compare_button)
        },
        color = if (isComparing) IosYellow else TextPrimary,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
      )
    }
  }
}
