package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.lut.LutConstants
import com.example.lut.LutItem
import com.example.settings.AspectRatioOption
import com.example.settings.GlassChip
import com.example.settings.PhotoFormat
import com.example.settings.SmoothSettingsState
import com.example.settings.UltraWideMode
import com.example.ui.glass.GlassSurface
import com.example.ui.lut.IntensitySelector
import com.example.ui.theme.IosYellow
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickSettingsPanel(
  visible: Boolean,
  settings: SmoothSettingsState,
  supportsUltraHdr: Boolean,
  luts: List<LutItem>,
  recentLutIds: List<String>,
  onSelectAspect: (AspectRatioOption) -> Unit,
  onSelectTimer: (Int) -> Unit,
  onSelectLut: (String) -> Unit,
  onSelectLutIntensity: (Int) -> Unit,
  onOpenLutLibrary: () -> Unit,
  onToggleGrid: () -> Unit,
  onToggleHorizon: () -> Unit,
  onToggleHistogram: () -> Unit,
  onToggleHdr: () -> Unit,
  onSelectFormat: (PhotoFormat) -> Unit,
  onSelectUltraWideMode: (UltraWideMode) -> Unit,
  onOpenWatermarkSettings: () -> Unit,
  onOpenSmoothPreferences: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val quickLuts = remember(luts, recentLutIds, settings.selectedLutId) {
    val byId = luts.associateBy { it.id }
    val picked = LinkedHashMap<String, LutItem>()
    byId[LutConstants.IDENTITY_LUT_ID]?.let { picked[it.id] = it }
    byId[settings.selectedLutId]?.let { picked[it.id] = it }
    luts.filter { it.isFavorite }.forEach { picked[it.id] = it }
    recentLutIds.forEach { id -> byId[id]?.let { picked[id] = it } }
    for (item in luts) {
      if (picked.size >= 8) break
      picked[item.id] = item
    }
    picked.values.toList()
  }

  AnimatedVisibility(
    visible = visible,
    enter = fadeIn() + slideInVertically { -it / 3 },
    exit = fadeOut() + slideOutVertically { -it / 3 },
    modifier = modifier,
  ) {
    GlassSurface(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp)
        .testTag("quick_settings_panel"),
      shape = RoundedCornerShape(26.dp),
      tintAlpha = 0.56f,
      blurRadius = 22.dp,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "Pengaturan Cepat",
            color = TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
          )
          Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "Watermark ▸",
              color = if (settings.watermarkEnabled) IosYellow else TextSecondary,
              fontSize = 12.5.sp,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .testTag("open_watermark_settings_button")
                .clickable { onOpenWatermarkSettings() }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            Text(
              text = "SoftCam ▸",
              color = IosYellow,
              fontSize = 12.5.sp,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .testTag("open_smooth_prefs_button")
                .clickable { onOpenSmoothPreferences() }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            )
          }
        }

        // Aspect Ratio & Timer
        Text("Rasio & Timer", color = TextSecondary, fontSize = 11.sp)
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          AspectRatioOption.entries.forEach { ratio ->
            GlassChip(
              label = ratio.label,
              selected = settings.aspectRatio == ratio,
              onClick = { onSelectAspect(ratio) },
            )
          }
          listOf(0, 3, 5, 10).forEach { sec ->
            GlassChip(
              label = if (sec == 0) "Timer Off" else "${sec}d",
              selected = settings.timerSeconds == sec,
              onClick = { onSelectTimer(sec) },
            )
          }
        }

        // LUT Quick Selector (Favorites + Recent + Library shortcut) + Intensity
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(stringResource(R.string.lut_quick_label), color = TextSecondary, fontSize = 11.sp)
          Text(
            text = stringResource(R.string.lut_quick_library),
            color = IosYellow,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
              .clip(RoundedCornerShape(999.dp))
              .testTag("open_lut_library_from_quick")
              .clickable { onOpenLutLibrary() }
              .padding(horizontal = 8.dp, vertical = 2.dp),
          )
        }
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          quickLuts.forEach { lut ->
            GlassChip(
              label = if (lut.isIdentity) "Asli" else lut.name,
              selected = settings.selectedLutId == lut.id,
              onClick = { onSelectLut(lut.id) },
              testTag = "quick_lut_${lut.id}",
            )
          }
        }
        if (settings.selectedLutId != LutConstants.IDENTITY_LUT_ID) {
          IntensitySelector(
            selectedIntensity = settings.lutIntensity,
            onSelectIntensity = onSelectLutIntensity,
            compact = true,
          )
        }

        // Assistants & Format
        Text("Bantuan & Format", color = TextSecondary, fontSize = 11.sp)
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          GlassChip(label = "Grid 3×3", selected = settings.showGrid, onClick = onToggleGrid)
          GlassChip(label = "Horizon", selected = settings.showHorizonLevel, onClick = onToggleHorizon)
          GlassChip(label = "Histogram", selected = settings.showHistogram, onClick = onToggleHistogram)
          GlassChip(label = "HDR", selected = settings.hdrEnabled, onClick = onToggleHdr)
          PhotoFormat.entries.forEach { fmt ->
            val supported = fmt != PhotoFormat.JPEG_ULTRA_HDR || supportsUltraHdr
            GlassChip(
              label = if (supported) fmt.label else "${fmt.label} (N/A)",
              selected = settings.photoFormat == fmt,
              enabled = supported,
              onClick = { onSelectFormat(fmt) },
            )
          }
        }

        // Ultra-Wide Zoom Option (0.5x / 0.6x)
        Text("Lensa Ultra-Wide", color = TextSecondary, fontSize = 11.sp)
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          UltraWideMode.entries.forEach { uw ->
            GlassChip(
              label = uw.label,
              selected = settings.ultraWideMode == uw,
              onClick = { onSelectUltraWideMode(uw) },
              testTag = "uw_mode_${uw.name}",
            )
          }
        }
      }
    }
  }
}
