package com.example.ui.lut

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.lut.LutConstants
import com.example.lut.LutFilterCategory
import com.example.lut.LutItem
import com.example.lut.LutSource
import com.example.settings.GlassChip
import com.example.ui.glass.GlassSurface
import com.example.ui.theme.IosRed
import com.example.ui.theme.IosYellow
import com.example.ui.theme.SoftCamBlack
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.util.HapticFeedbackHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LutLibraryScreen(
  luts: List<LutItem>,
  selectedLutId: String,
  lutIntensity: Int,
  isComparingOriginal: Boolean,
  isImporting: Boolean,
  feedbackMessage: String?,
  loadThumbnail: suspend (LutItem) -> Bitmap?,
  resolveInternalPath: (String) -> String,
  onSelectLut: (String) -> Unit,
  onSelectIntensity: (Int) -> Unit,
  onComparingChange: (Boolean) -> Unit,
  onToggleFavorite: (String) -> Unit,
  onRenameLut: (String, String) -> Unit,
  onDeleteLut: (String) -> Unit,
  onImportUris: (List<Uri>) -> Unit,
  onDismissFeedback: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BackHandler { onClose() }

  val view = LocalView.current
  val haptic = remember { HapticFeedbackHelper() }

  var searchQuery by remember { mutableStateOf("") }
  var selectedCategory by remember { mutableStateOf(LutFilterCategory.ALL) }
  var contextTarget by remember { mutableStateOf<LutItem?>(null) }
  var renameTarget by remember { mutableStateOf<LutItem?>(null) }
  var deleteTarget by remember { mutableStateOf<LutItem?>(null) }
  var infoTarget by remember { mutableStateOf<LutItem?>(null) }

  val importLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenMultipleDocuments(),
  ) { uris ->
    if (uris.isNotEmpty()) {
      onImportUris(uris)
    }
  }

  val filteredLuts = remember(luts, searchQuery, selectedCategory) {
    val q = searchQuery.trim().lowercase(Locale.ROOT)
    luts.filter { item ->
      val catMatch = when (selectedCategory) {
        LutFilterCategory.ALL -> true
        LutFilterCategory.FAVORITE -> item.isFavorite
        LutFilterCategory.BUILTIN -> item.source == LutSource.BUILTIN
        LutFilterCategory.IMPORTED -> item.source == LutSource.IMPORTED
      }
      val queryMatch = q.isEmpty() ||
        item.name.lowercase(Locale.ROOT).contains(q) ||
        item.description.lowercase(Locale.ROOT).contains(q)
      catMatch && queryMatch
    }
  }

  val activeLut = remember(luts, selectedLutId) {
    luts.firstOrNull { it.id == selectedLutId } ?: luts.firstOrNull()
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(
        Brush.verticalGradient(
          listOf(
            Color(0xFF0A0A0D),
            SoftCamBlack,
            Color(0xFF060608),
          ),
        ),
      )
      .statusBarsPadding()
      .navigationBarsPadding()
      .testTag("lut_library_screen"),
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = 760.dp)
        .align(Alignment.TopCenter)
        .padding(horizontal = 16.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      // Top header bar
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          GlassSurface(
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .size(44.dp)
              .clip(CircleShape)
              .testTag("lut_library_back")
              .clickable {
                haptic.tick(view)
                onClose()
              },
            shape = CircleShape,
            tintAlpha = 0.42f,
          ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(R.string.cd_lut_back),
                tint = TextPrimary,
                modifier = Modifier.size(20.dp),
              )
            }
          }

          Text(
            text = stringResource(R.string.lut_library_title),
            color = TextPrimary,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
          )
        }

        Button(
          onClick = {
            haptic.tick(view)
            importLauncher.launch(
              arrayOf(
                "application/octet-stream",
                "text/plain",
                "image/png",
                "*/*",
              ),
            )
          },
          colors = ButtonDefaults.buttonColors(
            containerColor = IosYellow,
            contentColor = SoftCamBlack,
          ),
          shape = RoundedCornerShape(999.dp),
          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("lut_import_button"),
        ) {
          Text(
            text = stringResource(R.string.lut_import_button),
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
          )
        }
      }

      // Search pill
      GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(999.dp),
        tintAlpha = 0.36f,
        blurRadius = 14.dp,
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = TextSecondary,
            modifier = Modifier.size(18.dp),
          )
          Box(modifier = Modifier.weight(1f)) {
            if (searchQuery.isEmpty()) {
              Text(
                text = stringResource(R.string.lut_search_hint),
                color = TextSecondary.copy(alpha = 0.7f),
                fontSize = 13.sp,
              )
            }
            BasicTextField(
              value = searchQuery,
              onValueChange = { searchQuery = it },
              singleLine = true,
              textStyle = TextStyle(color = TextPrimary, fontSize = 13.sp),
              cursorBrush = SolidColor(IosYellow),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("lut_search_input"),
            )
          }
          if (searchQuery.isNotEmpty()) {
            Box(
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(CircleShape)
                .clickable { searchQuery = "" },
              contentAlignment = Alignment.Center,
            ) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.cd_lut_clear_search),
                tint = TextSecondary,
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }

      // Filter chips
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        val categories = listOf(
          LutFilterCategory.ALL to stringResource(R.string.lut_filter_all),
          LutFilterCategory.FAVORITE to stringResource(R.string.lut_filter_favorites),
          LutFilterCategory.BUILTIN to stringResource(R.string.lut_filter_builtin),
          LutFilterCategory.IMPORTED to stringResource(R.string.lut_filter_imported),
        )
        categories.forEach { (cat, label) ->
          GlassChip(
            label = label,
            selected = selectedCategory == cat,
            onClick = {
              haptic.tick(view)
              selectedCategory = cat
            },
            testTag = "lut_filter_${cat.name.lowercase(Locale.ROOT)}",
          )
        }
      }

      // Active LUT Intensity & Hold-to-Compare strip
      if (activeLut != null && !activeLut.isIdentity) {
        GlassSurface(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(20.dp),
          tintAlpha = 0.42f,
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                  text = activeLut.name,
                  color = TextPrimary,
                  fontSize = 14.sp,
                  fontWeight = FontWeight.Bold,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text = "${activeLut.gridSize}³ · ${activeLut.description}",
                  color = TextSecondary,
                  fontSize = 11.5.sp,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              CompareOriginalPill(
                isComparing = isComparingOriginal,
                onComparingChange = onComparingChange,
              )
            }

            IntensitySelector(
              selectedIntensity = lutIntensity,
              onSelectIntensity = onSelectIntensity,
              compact = true,
            )
          }
        }
      }

      // Importing shimmer indicator
      if (isImporting) {
        GlassSurface(
          modifier = Modifier
            .fillMaxWidth()
            .border(0.75.dp, IosYellow.copy(alpha = 0.5f), RoundedCornerShape(16.dp)),
          shape = RoundedCornerShape(16.dp),
          tintAlpha = 0.5f,
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            CircularProgressIndicator(
              color = IosYellow,
              strokeWidth = 2.5.dp,
              modifier = Modifier.size(20.dp),
            )
            Text(
              text = stringResource(R.string.lut_importing_status),
              color = TextPrimary,
              fontSize = 13.sp,
              fontWeight = FontWeight.Medium,
            )
          }
        }
      }

      // Grid of LUT Cards or Empty State
      if (filteredLuts.isEmpty()) {
        Box(
          modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
          contentAlignment = Alignment.Center,
        ) {
          GlassSurface(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp),
            shape = RoundedCornerShape(24.dp),
            tintAlpha = 0.36f,
          ) {
            Column(
              modifier = Modifier.padding(24.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.ColorLens,
                contentDescription = null,
                tint = IosYellow,
                modifier = Modifier.size(36.dp),
              )
              Text(
                text = stringResource(R.string.lut_empty_title),
                color = TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
              )
              Text(
                text = when (selectedCategory) {
                  LutFilterCategory.IMPORTED -> stringResource(R.string.lut_empty_imported)
                  LutFilterCategory.FAVORITE -> stringResource(R.string.lut_empty_favorites)
                  else -> stringResource(R.string.lut_search_hint)
                },
                color = TextSecondary,
                fontSize = 12.5.sp,
                textAlign = TextAlign.Center,
              )
            }
          }
        }
      } else {
        LazyVerticalGrid(
          columns = GridCells.Adaptive(minSize = 112.dp),
          modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .testTag("lut_grid"),
          contentPadding = PaddingValues(bottom = 24.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          items(filteredLuts, key = { it.id }) { item ->
            LutCard(
              item = item,
              selected = item.id == selectedLutId,
              loadThumbnail = loadThumbnail,
              onSelect = { onSelectLut(item.id) },
              onLongPress = { contextTarget = item },
              onToggleFavorite = { onToggleFavorite(item.id) },
            )
          }
        }
      }
    }

    // Long-press context action sheet
    contextTarget?.let { target ->
      LutContextActionSheet(
        item = target,
        onToggleFavorite = {
          onToggleFavorite(target.id)
          contextTarget = null
        },
        onRename = {
          renameTarget = target
          contextTarget = null
        },
        onShowInfo = {
          infoTarget = target
          contextTarget = null
        },
        onDelete = {
          deleteTarget = target
          contextTarget = null
        },
        onDismiss = { contextTarget = null },
      )
    }

    // Rename dialog
    renameTarget?.let { target ->
      LutRenameDialog(
        currentName = target.name,
        onConfirm = { newName ->
          onRenameLut(target.id, newName)
          renameTarget = null
        },
        onDismiss = { renameTarget = null },
      )
    }

    // Delete confirmation dialog
    deleteTarget?.let { target ->
      LutDeleteDialog(
        lutName = target.name,
        onConfirm = {
          onDeleteLut(target.id)
          deleteTarget = null
        },
        onDismiss = { deleteTarget = null },
      )
    }

    // Info dialog
    infoTarget?.let { target ->
      LutInfoDialog(
        item = target,
        internalPath = resolveInternalPath(target.id),
        onDismiss = { infoTarget = null },
      )
    }

    // Fluid Glass Snackbar / feedback pill
    AnimatedVisibility(
      visible = feedbackMessage != null,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .padding(horizontal = 20.dp, vertical = 18.dp),
    ) {
      GlassSurface(
        shape = RoundedCornerShape(999.dp),
        tintAlpha = 0.72f,
        modifier = Modifier
          .border(0.75.dp, IosYellow.copy(alpha = 0.5f), RoundedCornerShape(999.dp))
          .testTag("lut_feedback_snackbar")
          .clickable { onDismissFeedback() },
      ) {
        Text(
          text = feedbackMessage.orEmpty(),
          color = TextPrimary,
          fontSize = 12.5.sp,
          fontWeight = FontWeight.Medium,
          textAlign = TextAlign.Center,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
      }
    }
  }
}

@Composable
private fun LutContextActionSheet(
  item: LutItem,
  onToggleFavorite: () -> Unit,
  onRename: () -> Unit,
  onShowInfo: () -> Unit,
  onDelete: () -> Unit,
  onDismiss: () -> Unit,
) {
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color.Black.copy(alpha = 0.55f))
      .clickable { onDismiss() },
    contentAlignment = Alignment.BottomCenter,
  ) {
    GlassSurface(
      modifier = Modifier
        .fillMaxWidth()
        .widthIn(max = 520.dp)
        .padding(14.dp)
        .clickable(enabled = false) {},
      shape = RoundedCornerShape(26.dp),
      tintAlpha = 0.76f,
      blurRadius = 24.dp,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Text(
          text = item.name,
          color = TextPrimary,
          fontSize = 16.sp,
          fontWeight = FontWeight.Bold,
        )
        Text(
          text = item.description,
          color = TextSecondary,
          fontSize = 12.sp,
          modifier = Modifier.padding(bottom = 6.dp),
        )

        if (!item.isIdentity) {
          ContextMenuRow(
            icon = if (item.isFavorite) Icons.Rounded.StarOutline else Icons.Rounded.Star,
            label = if (item.isFavorite) {
              stringResource(R.string.lut_action_unfavorite)
            } else {
              stringResource(R.string.lut_action_favorite)
            },
            tint = IosYellow,
            onClick = onToggleFavorite,
            testTag = "lut_ctx_favorite",
          )
        }

        if (item.source == LutSource.IMPORTED) {
          ContextMenuRow(
            icon = Icons.Rounded.Edit,
            label = stringResource(R.string.lut_action_rename),
            tint = TextPrimary,
            onClick = onRename,
            testTag = "lut_ctx_rename",
          )
        }

        ContextMenuRow(
          icon = Icons.Rounded.Info,
          label = stringResource(R.string.lut_action_info),
          tint = TextPrimary,
          onClick = onShowInfo,
          testTag = "lut_ctx_info",
        )

        if (item.source == LutSource.IMPORTED && item.id != LutConstants.IDENTITY_LUT_ID) {
          ContextMenuRow(
            icon = Icons.Rounded.DeleteOutline,
            label = stringResource(R.string.lut_action_delete),
            tint = IosRed,
            onClick = onDelete,
            testTag = "lut_ctx_delete",
          )
        }
      }
    }
  }
}

@Composable
private fun ContextMenuRow(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  label: String,
  tint: Color,
  onClick: () -> Unit,
  testTag: String,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .minimumInteractiveComponentSize()
      .clip(RoundedCornerShape(14.dp))
      .background(Color.White.copy(alpha = 0.06f))
      .testTag(testTag)
      .clickable(onClick = onClick)
      .padding(horizontal = 14.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
    Text(text = label, color = tint, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
  }
}

@Composable
private fun LutRenameDialog(
  currentName: String,
  onConfirm: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  var name by remember(currentName) { mutableStateOf(currentName) }
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color.Black.copy(alpha = 0.6f))
      .clickable { onDismiss() },
    contentAlignment = Alignment.Center,
  ) {
    GlassSurface(
      modifier = Modifier
        .fillMaxWidth()
        .widthIn(max = 380.dp)
        .padding(24.dp)
        .clickable(enabled = false) {},
      shape = RoundedCornerShape(24.dp),
      tintAlpha = 0.8f,
      blurRadius = 24.dp,
    ) {
      Column(
        modifier = Modifier.padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        Text(
          text = stringResource(R.string.lut_rename_title),
          color = TextPrimary,
          fontSize = 17.sp,
          fontWeight = FontWeight.Bold,
        )
        OutlinedTextField(
          value = name,
          onValueChange = { if (it.length <= 42) name = it },
          singleLine = true,
          label = { Text(stringResource(R.string.lut_rename_hint)) },
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = IosYellow,
            unfocusedBorderColor = Color.White.copy(alpha = 0.28f),
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            focusedLabelColor = IosYellow,
            unfocusedLabelColor = TextSecondary,
            cursorColor = IosYellow,
          ),
          modifier = Modifier.fillMaxWidth(),
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.End,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = stringResource(R.string.lut_cancel),
            color = TextSecondary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
              .clip(RoundedCornerShape(999.dp))
              .clickable { onDismiss() }
              .padding(horizontal = 14.dp, vertical = 8.dp),
          )
          Spacer(modifier = Modifier.size(6.dp))
          Button(
            onClick = { if (name.trim().isNotEmpty()) onConfirm(name) },
            colors = ButtonDefaults.buttonColors(containerColor = IosYellow, contentColor = SoftCamBlack),
            shape = RoundedCornerShape(999.dp),
          ) {
            Text(stringResource(R.string.lut_save), fontWeight = FontWeight.Bold)
          }
        }
      }
    }
  }
}

@Composable
private fun LutDeleteDialog(
  lutName: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color.Black.copy(alpha = 0.6f))
      .clickable { onDismiss() },
    contentAlignment = Alignment.Center,
  ) {
    GlassSurface(
      modifier = Modifier
        .fillMaxWidth()
        .widthIn(max = 380.dp)
        .padding(24.dp)
        .clickable(enabled = false) {},
      shape = RoundedCornerShape(24.dp),
      tintAlpha = 0.8f,
      blurRadius = 24.dp,
    ) {
      Column(
        modifier = Modifier.padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Text(
          text = stringResource(R.string.lut_delete_title),
          color = TextPrimary,
          fontSize = 17.sp,
          fontWeight = FontWeight.Bold,
        )
        Text(
          text = stringResource(R.string.lut_delete_message, lutName),
          color = TextSecondary,
          fontSize = 13.sp,
          lineHeight = 18.sp,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.End,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = stringResource(R.string.lut_cancel),
            color = TextSecondary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
              .clip(RoundedCornerShape(999.dp))
              .clickable { onDismiss() }
              .padding(horizontal = 14.dp, vertical = 8.dp),
          )
          Spacer(modifier = Modifier.size(6.dp))
          Button(
            onClick = onConfirm,
            colors = ButtonDefaults.buttonColors(containerColor = IosRed, contentColor = TextPrimary),
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier.testTag("lut_confirm_delete"),
          ) {
            Text(stringResource(R.string.lut_delete_confirm), fontWeight = FontWeight.Bold)
          }
        }
      }
    }
  }
}

@Composable
private fun LutInfoDialog(
  item: LutItem,
  internalPath: String,
  onDismiss: () -> Unit,
) {
  val dateStr = remember(item.createdAt) {
    if (item.createdAt <= 0L) "-" else SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date(item.createdAt))
  }
  val sizeStr = remember(item.sizeBytes) {
    when {
      item.sizeBytes <= 0L -> "Prosedural"
      item.sizeBytes < 1024L -> "${item.sizeBytes} B"
      item.sizeBytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", item.sizeBytes / 1024f)
      else -> String.format(Locale.US, "%.2f MB", item.sizeBytes / (1024f * 1024f))
    }
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color.Black.copy(alpha = 0.6f))
      .clickable { onDismiss() },
    contentAlignment = Alignment.Center,
  ) {
    GlassSurface(
      modifier = Modifier
        .fillMaxWidth()
        .widthIn(max = 420.dp)
        .padding(20.dp)
        .clickable(enabled = false) {},
      shape = RoundedCornerShape(24.dp),
      tintAlpha = 0.82f,
      blurRadius = 24.dp,
    ) {
      Column(
        modifier = Modifier.padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = stringResource(R.string.lut_info_title),
          color = TextPrimary,
          fontSize = 17.sp,
          fontWeight = FontWeight.Bold,
        )
        InfoRow("Nama", item.name)
        InfoRow("Deskripsi", item.description)
        InfoRow("Sumber", if (item.source == LutSource.BUILTIN) "Bawaan" else "Impor pengguna")
        InfoRow("Ukuran Grid", if (item.isIdentity) "Asli (tanpa LUT)" else "${item.gridSize} × ${item.gridSize} × ${item.gridSize}")
        InfoRow("Nama File", item.fileName)
        InfoRow("Ukuran File", sizeStr)
        if (item.source == LutSource.IMPORTED) {
          InfoRow("Diimpor pada", dateStr)
        }
        InfoRow("Lokasi Internal", internalPath)

        Box(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .border(0.75.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .padding(10.dp),
        ) {
          Text(
            text = stringResource(R.string.lut_info_colorspace_note),
            color = TextSecondary,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
          )
        }

        Spacer(modifier = Modifier.height(2.dp))
        Button(
          onClick = onDismiss,
          colors = ButtonDefaults.buttonColors(containerColor = IosYellow, contentColor = SoftCamBlack),
          shape = RoundedCornerShape(999.dp),
          modifier = Modifier.align(Alignment.End),
        ) {
          Text(stringResource(R.string.lut_close), fontWeight = FontWeight.Bold)
        }
      }
    }
  }
}

@Composable
private fun InfoRow(label: String, value: String) {
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(text = label, color = TextSecondary, fontSize = 11.sp)
    Text(text = value, color = TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
  }
}
