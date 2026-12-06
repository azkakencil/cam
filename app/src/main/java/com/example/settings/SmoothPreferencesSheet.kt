package com.example.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.camera.CameraHardwareCapabilities
import com.example.camera.StabilizationPlan
import com.example.lut.LutConstants
import com.example.lut.LutItem
import com.example.ui.glass.GlassSheet
import com.example.ui.glass.GlassSurface
import com.example.ui.lut.IntensitySelector
import com.example.ui.theme.IosYellow
import com.example.ui.theme.SoftCamBlack
import com.example.ui.theme.TabularNumericStyle
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SmoothPreferencesSheet(
  settings: SmoothSettingsState,
  capabilities: CameraHardwareCapabilities,
  stabilizationPlan: StabilizationPlan,
  luts: List<LutItem>,
  onOpenLutLibrary: () -> Unit,
  onSelectLutIntensity: (Int) -> Unit,
  onSelectPreset: (SmoothPreset) -> Unit,
  onSelectZoomSpeed: (SmoothZoomSpeed) -> Unit,
  onChangeFocusDuration: (Int) -> Unit,
  onToggleExposureRamp: (Boolean) -> Unit,
  onToggleFrameGyro: (Boolean) -> Unit,
  onSelectUiQuality: (SmoothUiQuality) -> Unit,
  onSelectFps: (Int) -> Unit,
  onSelectEisMode: (EisMode) -> Unit,
  onSelectPhotoQualityPreset: (PhotoQualityPreset) -> Unit,
  onSelectPhotoFormat: (PhotoFormat) -> Unit,
  onToggleAutoNightMode: (Boolean) -> Unit,
  onToggleSmartHoldStill: (Boolean) -> Unit,
  onToggleMaxResolution: (Boolean) -> Unit,
  onSelectSharpnessLevel: (SharpnessLevel) -> Unit = {},
  onToggleHeic10Bit: (Boolean) -> Unit = {},
  onToggleFocusPeaking: (Boolean) -> Unit = {},
  onToggleShowIspDebug: (Boolean) -> Unit = {},
  onSelectVideoResolution: (VideoResolutionOption) -> Unit,
  onSelectVideoPriority: (VideoPriority) -> Unit,
  onToggleSaveSpaceHevc: (Boolean) -> Unit,
  onToggleHdr10Video: (Boolean) -> Unit,
  onToggleSoftwareStab: (Boolean) -> Unit,
  onToggleLiveAudio: (Boolean) -> Unit,
  onToggleSeparateLiveVideo: (Boolean) -> Unit,
  onToggleHoldStillHint: (Boolean) -> Unit,
  onToggleLiveClipStabilization: (Boolean) -> Unit = {},
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val activeLut = remember(luts, settings.selectedLutId) {
    luts.firstOrNull { it.id == settings.selectedLutId }
  }
  GlassSheet(
    modifier = modifier.testTag("smooth_preferences_sheet"),
    onDismiss = onDismiss,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(bottom = 18.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = stringResource(R.string.smooth_prefs_title),
          color = TextPrimary,
          fontSize = 19.sp,
          fontWeight = FontWeight.SemiBold,
        )
        Text(
          text = "Selesai",
          color = IosYellow,
          fontSize = 15.sp,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable { onDismiss() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        )
      }

      // LUT Color Grading Section
      SectionLabel(stringResource(R.string.lut_section_title))
      GlassSurface(
        modifier = Modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(18.dp))
          .testTag("open_lut_library_from_prefs")
          .clickable { onOpenLutLibrary() },
        shape = RoundedCornerShape(18.dp),
        tintAlpha = 0.36f,
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(14.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
              Text(
                text = activeLut?.name ?: "Asli (tanpa LUT)",
                color = TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              Text(
                text = if (activeLut == null || activeLut.isIdentity) {
                  "Ketuk untuk memilih LUT bawaan atau impor .cube / PNG"
                } else {
                  "${activeLut.gridSize}³ · Intensitas ${settings.lutIntensity}% · ${luts.size} LUT tersedia"
                },
                color = TextSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
            Text(
              text = stringResource(R.string.lut_open_library),
              color = IosYellow,
              fontSize = 12.5.sp,
              fontWeight = FontWeight.Bold,
            )
          }

          if (settings.selectedLutId != LutConstants.IDENTITY_LUT_ID) {
            IntensitySelector(
              selectedIntensity = settings.lutIntensity,
              onSelectIntensity = onSelectLutIntensity,
              compact = true,
            )
          }
        }
      }

      // Presets
      SectionLabel("Preset SoftCam")
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        SmoothPreset.entries.forEach { preset ->
          val active = settings.preset == preset
          GlassChip(
            label = preset.label,
            selected = active,
            onClick = { onSelectPreset(preset) },
            testTag = "preset_${preset.name}",
          )
        }
      }
      Text(
        text = settings.preset.subtitle,
        color = TextSecondary,
        fontSize = 12.sp,
      )

      // Kualitas Foto (iPhone-Crisp Photo Pipeline)
      SectionLabel(stringResource(R.string.photo_quality_section))
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        PhotoQualityPreset.entries.forEach { qPreset ->
          GlassChip(
            label = qPreset.label,
            selected = settings.photoQualityPreset == qPreset,
            onClick = { onSelectPhotoQualityPreset(qPreset) },
            testTag = "photo_quality_${qPreset.name}",
          )
        }
      }
      Text(
        text = "Maksimum memakai JPEG 100 / passthrough lossless tanpa decode-encode ulang.",
        color = TextSecondary,
        fontSize = 11.5.sp,
      )
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        PhotoFormat.entries.forEach { fmt ->
          val supported = fmt != PhotoFormat.JPEG_ULTRA_HDR || capabilities.supportsUltraHdr
          GlassChip(
            label = if (supported) fmt.label else "${fmt.label} (N/A)",
            selected = settings.photoFormat == fmt,
            enabled = supported,
            onClick = { onSelectPhotoFormat(fmt) },
            testTag = "photo_format_${fmt.name}",
          )
        }
      }
      SmoothToggleRow(
        title = "Malam Otomatis",
        subtitle = "Aktifkan multi-frame Malam saat cahaya redup otomatis",
        checked = settings.autoNightModeEnabled,
        onCheckedChange = onToggleAutoNightMode,
      )
      SmoothToggleRow(
        title = "Tahan Stabil",
        subtitle = "Tunggu sebentar (maks 0.2d) bila tangan goyang saat memotret",
        checked = settings.smartHoldStillEnabled,
        onCheckedChange = onToggleSmartHoldStill,
      )
      SmoothToggleRow(
        title = "Resolusi Maksimum",
        subtitle = "Utamakan resolusi sensor penuh di atas kecepatan bidik (ukuran file lebih besar)",
        checked = settings.maxResolutionEnabled,
        onCheckedChange = onToggleMaxResolution,
      )

      // Detail & Ketajaman
      SectionLabel(stringResource(R.string.detail_sharpness_section))
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        SharpnessLevel.entries.forEach { level ->
          GlassChip(
            label = level.label,
            selected = settings.sharpnessLevel == level,
            onClick = { onSelectSharpnessLevel(level) },
            testTag = "sharpness_${level.name}",
          )
        }
      }
      Text(
        text = stringResource(R.string.sharpness_note),
        color = TextSecondary,
        fontSize = 11.5.sp,
      )
      SmoothToggleRow(
        title = stringResource(R.string.heic_10bit_title),
        subtitle = stringResource(R.string.heic_10bit_subtitle),
        checked = settings.heic10BitEnabled,
        onCheckedChange = onToggleHeic10Bit,
      )
      SmoothToggleRow(
        title = stringResource(R.string.focus_peaking_title),
        subtitle = stringResource(R.string.focus_peaking_subtitle),
        checked = settings.focusPeakingEnabled,
        onCheckedChange = onToggleFocusPeaking,
      )
      SmoothToggleRow(
        title = stringResource(R.string.isp_debug_title),
        subtitle = stringResource(R.string.isp_debug_subtitle),
        checked = settings.showIspDebugBadge,
        onCheckedChange = onToggleShowIspDebug,
      )

      // Stabilisasi Otomatis + Video Kualitas Tinggi
      SectionLabel(stringResource(R.string.stab_section_title))
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        EisMode.entries.forEach { eis ->
          val supported = eis == EisMode.OFF || eis == EisMode.AUTO || capabilities.supportsEis || capabilities.supportsPreviewStabilization
          GlassChip(
            label = if (supported) eis.label else "${eis.label} (N/A)",
            selected = settings.eisMode == eis,
            enabled = supported,
            onClick = { onSelectEisMode(eis) },
            testTag = "eis_${eis.name}",
          )
        }
      }
      stabilizationPlan.statusReason?.let { reason ->
        Text(
          text = "Status: ${stabilizationPlan.pillLabel ?: "Otomatis"} — $reason",
          color = IosYellow,
          fontSize = 11.5.sp,
        )
      }
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        VideoResolutionOption.entries.forEach { resOpt ->
          val supported = resOpt != VideoResolutionOption.UHD_4K || capabilities.supports4k30
          GlassChip(
            label = if (supported) resOpt.label else "${resOpt.label} (N/A)",
            selected = settings.videoResolution == resOpt,
            enabled = supported,
            onClick = { onSelectVideoResolution(resOpt) },
            testTag = "video_res_${resOpt.name}",
          )
        }
        VideoPriority.entries.forEach { prio ->
          GlassChip(
            label = prio.label,
            selected = settings.videoPriority == prio,
            onClick = { onSelectVideoPriority(prio) },
            testTag = "video_prio_${prio.name}",
          )
        }
      }
      SmoothToggleRow(
        title = "Hemat Ruang (HEVC)",
        subtitle = if (capabilities.supportsHevcVideo) "Rekam efisiensi tinggi ukuran ~35% lebih hemat" else "Tidak didukung perangkat ini",
        checked = settings.saveSpaceHevcEnabled && capabilities.supportsHevcVideo,
        onCheckedChange = onToggleSaveSpaceHevc,
      )
      SmoothToggleRow(
        title = "Video HDR 10-bit (HLG)",
        subtitle = if (capabilities.supportsHdr10Video) "Rentang dinamis HLG10 warna luas" else "Sensor 10-bit HLG tidak tersedia",
        checked = settings.hdr10VideoEnabled && capabilities.supportsHdr10Video,
        onCheckedChange = onToggleHdr10Video,
      )
      if (!capabilities.supportsEis && !capabilities.supportsOis) {
        SmoothToggleRow(
          title = "Stabilisasi Software (Gyro)",
          subtitle = "Crop dinamis <= 7,5% dengan kompensasi giroskop bila EIS/OIS absen",
          checked = settings.softwareStabEnabled,
          onCheckedChange = onToggleSoftwareStab,
        )
      }
      GlassSurface(
        shape = RoundedCornerShape(14.dp),
        tintAlpha = 0.25f,
      ) {
        Text(
          text = stringResource(R.string.eis_auto_note),
          color = TextSecondary,
          fontSize = 12.sp,
          lineHeight = 16.sp,
          modifier = Modifier.padding(12.dp),
        )
      }

      // Smooth Zoom Speed
      SectionLabel("Smooth Zoom (Ease-In-Out)")
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmoothZoomSpeed.entries.forEach { speed ->
          GlassChip(
            label = speed.label,
            selected = settings.zoomSpeed == speed,
            onClick = { onSelectZoomSpeed(speed) },
            testTag = "zoom_speed_${speed.name}",
          )
        }
      }

      // Smooth Focus Rack Duration
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        SectionLabel("Smooth Focus (Rack Focus)")
        Text(
          text = "${settings.focusDurationMs} ms",
          style = TabularNumericStyle.copy(color = IosYellow, fontSize = 13.sp),
        )
      }
      Slider(
        value = settings.focusDurationMs.toFloat(),
        onValueChange = { onChangeFocusDuration(it.toInt()) },
        valueRange = 120f..800f,
        colors = SliderDefaults.colors(
          thumbColor = IosYellow,
          activeTrackColor = IosYellow,
          inactiveTrackColor = Color.White.copy(alpha = 0.2f),
        ),
      )

      // Smooth Exposure Ramp & Smooth Frame Gyro
      SmoothToggleRow(
        title = "Smooth Exposure",
        subtitle = "Transisi EV bertahap tanpa kedipan eksposur",
        checked = settings.smoothExposureRamp,
        onCheckedChange = onToggleExposureRamp,
      )
      SmoothToggleRow(
        title = "Smooth Frame (Gyro Filter)",
        subtitle = "Low-pass filter giroskop saat merekam video",
        checked = settings.smoothFrameGyro,
        onCheckedChange = onToggleFrameGyro,
      )

      // Smooth UI
      SectionLabel("Smooth UI (Efek Kaca & Animasi)")
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmoothUiQuality.entries.forEach { quality ->
          GlassChip(
            label = quality.label,
            selected = settings.smoothUiQuality == quality,
            onClick = { onSelectUiQuality(quality) },
            testTag = "ui_quality_${quality.name}",
          )
        }
      }

      // Frame rate
      SectionLabel("Frame Rate Video")
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        listOf(24, 30, 60, 120, 240).forEach { fps ->
          val available = fps < 120 || capabilities.supportedHighSpeedFps.isNotEmpty()
          GlassChip(
            label = if (fps >= 120) "${fps}fps Slo-Mo" else "${fps} fps",
            selected = settings.targetFps == fps,
            enabled = available,
            onClick = { onSelectFps(fps) },
            testTag = "fps_$fps",
          )
        }
      }

      // Live Photo options
      SectionLabel("Foto Live (Motion Photo)")
      SmoothToggleRow(
        title = "Rekam Audio Foto Live",
        subtitle = "Sertakan audio AAC 3 detik jika izin mikrofon aktif (default mati)",
        checked = settings.liveAudioEnabled,
        onCheckedChange = onToggleLiveAudio,
      )
      SmoothToggleRow(
        title = "Simpan Klip Video Terpisah",
        subtitle = "Ekspor MP4 pendamping terpisah selain MVIMG (default mati agar tidak ganda)",
        checked = settings.saveSeparateLiveVideo,
        onCheckedChange = onToggleSeparateLiveVideo,
      )
      SmoothToggleRow(
        title = "Peringatan Tahan Stabil",
        subtitle = "Tampilkan pengingat 1.5 detik pasca-shutter saat merekam klip Live",
        checked = settings.liveHoldStillHintEnabled,
        onCheckedChange = onToggleHoldStillHint,
      )
      SmoothToggleRow(
        title = stringResource(R.string.live_clip_stab_title),
        subtitle = stringResource(R.string.live_clip_stab_subtitle),
        checked = settings.liveClipStabilizationEnabled,
        onCheckedChange = onToggleLiveClipStabilization,
      )

      Spacer(modifier = Modifier.height(6.dp))
    }
  }
}

@Composable
private fun SectionLabel(text: String) {
  Text(
    text = text,
    color = TextPrimary,
    fontSize = 14.sp,
    fontWeight = FontWeight.SemiBold,
  )
}

@Composable
private fun SmoothToggleRow(
  title: String,
  subtitle: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
      Text(text = title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
      Text(text = subtitle, color = TextSecondary, fontSize = 12.sp)
    }
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      colors = SwitchDefaults.colors(
        checkedThumbColor = SoftCamBlack,
        checkedTrackColor = IosYellow,
        uncheckedThumbColor = TextPrimary,
        uncheckedTrackColor = Color.White.copy(alpha = 0.2f),
      ),
    )
  }
}

@Composable
fun GlassChip(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  testTag: String? = null,
) {
  Box(
    modifier = modifier
      .clip(RoundedCornerShape(999.dp))
      .background(
        when {
          !enabled -> Color.White.copy(alpha = 0.05f)
          selected -> IosYellow
          else -> Color.White.copy(alpha = 0.12f)
        },
      )
      .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
      .clickable(enabled = enabled, onClick = onClick)
      .padding(horizontal = 14.dp, vertical = 8.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = label,
      color = when {
        !enabled -> TextSecondary.copy(alpha = 0.4f)
        selected -> SoftCamBlack
        else -> TextPrimary
      },
      fontSize = 12.sp,
      fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
    )
  }
}
