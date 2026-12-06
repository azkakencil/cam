package com.example.media.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.media.ExifInfoMapper
import com.example.media.MediaExifDetails
import com.example.ui.glass.GlassSheet
import com.example.ui.glass.GlassSurface
import com.example.ui.icons.SfLivePhotoIcon
import com.example.ui.theme.IosYellow
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun InfoSheet(
  details: MediaExifDetails?,
  isLoading: Boolean,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val scrimInteraction = remember { MutableInteractionSource() }
  Box(
    modifier = modifier
      .fillMaxSize()
      .background(Color.Black.copy(alpha = 0.45f))
      .clickable(
        interactionSource = scrimInteraction,
        indication = null,
        onClick = onDismiss,
      ),
    contentAlignment = Alignment.BottomCenter,
  ) {
    GlassSheet(
      onDismiss = onDismiss,
      modifier = Modifier
        .clickable(
          interactionSource = remember { MutableInteractionSource() },
          indication = null,
          onClick = {},
        )
        .testTag("viewer_info_sheet"),
    ) {
      if (isLoading || details == null) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(160.dp),
          contentAlignment = Alignment.Center,
        ) {
          CircularProgressIndicator(color = IosYellow)
        }
      } else {
        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = GalleryDateFormatter.formatFullDateTime(details.dateAddedSec),
                color = TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
              )
              Spacer(modifier = Modifier.height(2.dp))
              Text(
                text = details.displayName,
                color = TextSecondary,
                fontSize = 12.sp,
              )
            }
            if (details.isMotionPhoto) {
              GlassSurface(
                shape = RoundedCornerShape(999.dp),
                tintAlpha = 0.45f,
                tintColor = Color(0xFF2C2C2E),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                  SfLivePhotoIcon(active = true, tint = IosYellow, size = 14.dp)
                  Text(
                    text = if (details.liveClipDurationMs > 0L) {
                      val sec = details.liveClipDurationMs / 1000.0
                      String.format("%.1f s", sec)
                    } else {
                      stringResource(R.string.live_badge)
                    },
                    color = IosYellow,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                  )
                }
              }
            }
          }

          // Camera & lens card (iPhone Photos EXIF card style)
          GlassSurface(
            shape = RoundedCornerShape(16.dp),
            tintAlpha = 0.48f,
            tintColor = Color(0xFF232326),
            blurRadius = 14.dp,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
              Text(
                text = details.cameraName ?: "SoftCam",
                color = TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
              )
              val subParts = buildList {
                if (!details.lensInfo.isNullOrBlank()) add(details.lensInfo)
                if (details.width > 0 && details.height > 0) {
                  val mp = (details.width.toLong() * details.height.toLong()) / 1_000_000.0
                  add(String.format("%.0f MP • %d × %d", mp.coerceAtLeast(1.0), details.width, details.height))
                }
                add(ExifInfoMapper.formatFileSize(details.sizeBytes))
                if (details.isVideo && details.videoDurationMs > 0L) {
                  add(GalleryDateFormatter.formatDuration(details.videoDurationMs))
                }
              }
              Text(
                text = subParts.joinToString("  •  "),
                color = TextSecondary,
                fontSize = 12.sp,
              )

              val exifMetrics = listOfNotNull(
                details.iso,
                details.focalLength,
                details.aperture,
                details.shutterSpeed,
              )
              if (exifMetrics.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = Color.White.copy(alpha = 0.12f), thickness = 0.5.dp)
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  exifMetrics.forEach { metric ->
                    Text(
                      text = metric,
                      color = TextPrimary,
                      fontSize = 12.5.sp,
                      fontWeight = FontWeight.Medium,
                    )
                  }
                }
              }
            }
          }

          if (!details.locationLabel.isNullOrBlank()) {
            GlassSurface(
              shape = RoundedCornerShape(16.dp),
              tintAlpha = 0.48f,
              tintColor = Color(0xFF232326),
              blurRadius = 14.dp,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = stringResource(R.string.info_location_label),
                  color = TextSecondary,
                  fontSize = 13.sp,
                )
                Text(
                  text = details.locationLabel,
                  color = TextPrimary,
                  fontSize = 13.sp,
                  fontWeight = FontWeight.Medium,
                )
              }
            }
          }

          Spacer(modifier = Modifier.height(6.dp))
        }
      }
    }
  }
}
