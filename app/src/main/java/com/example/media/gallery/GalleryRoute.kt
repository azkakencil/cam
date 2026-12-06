package com.example.media.gallery

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.glass.GlassSurface
import com.example.ui.theme.SoftCamBlack
import com.example.ui.theme.TextPrimary

@Composable
fun GalleryRoute(
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  initialMediaUri: Uri? = null,
  viewModel: GalleryViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val pendingSender by viewModel.pendingSystemDeleteSender.collectAsStateWithLifecycle()

  val gridState = rememberLazyGridState()
  val itemBoundsByUri = remember { mutableStateMapOf<String, Rect>() }

  LaunchedEffect(initialMediaUri) {
    if (initialMediaUri != null) {
      viewModel.openViewerForUri(initialMediaUri)
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      viewModel.clearCaches()
    }
  }

  // System delete consent launcher for MediaStore createDeleteRequest (API 30+) / RecoverableSecurityException (API 29)
  val deleteRequestLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartIntentSenderForResult(),
  ) { result ->
    viewModel.onSystemDeleteCompleted(result.resultCode == Activity.RESULT_OK)
  }

  LaunchedEffect(pendingSender) {
    pendingSender?.let { (sender, _) ->
      deleteRequestLauncher.launch(IntentSenderRequest.Builder(sender).build())
    }
  }

  BackHandler {
    when {
      state.infoSheetDetails != null -> viewModel.closeInfoSheet()
      state.deleteDialog != null -> viewModel.dismissDeleteDialog()
      state.viewerOpen -> viewModel.closeViewer()
      state.selectionMode -> viewModel.toggleSelectionMode(false)
      else -> onClose()
    }
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(SoftCamBlack)
      .testTag("gallery_screen"),
  ) {
    LibraryGrid(
      state = state,
      gridState = gridState,
      onClose = onClose,
      onSelectTab = viewModel::setTab,
      onToggleGridMode = viewModel::toggleGridMode,
      onChangeColumns = viewModel::setColumns,
      onToggleSelectionMode = { viewModel.toggleSelectionMode() },
      onToggleItemSelected = viewModel::toggleItemSelected,
      onDragSelectRange = viewModel::selectRange,
      onOpenViewer = viewModel::openViewerAt,
      onShareSelected = viewModel::shareSelected,
      onDeleteSelected = viewModel::requestDeleteSelected,
      onItemBoundsUpdated = { uri, rect -> itemBoundsByUri[uri] = rect },
    )

    if (state.viewerOpen) {
      ViewerScreen(
        items = state.visibleItems,
        initialIndex = state.viewerIndex,
        defaultLiveEffect = state.defaultLiveEffect,
        hasShownLiveHint = state.hasShownLiveHint,
        sourceBoundsProvider = { uriStr -> itemBoundsByUri[uriStr] },
        onPageChanged = viewModel::onViewerPageChanged,
        onPrepareLiveAssets = viewModel::prepareLiveAssets,
        onLoadBounceFrames = viewModel::loadBounceFrames,
        onLoadLongExposure = viewModel::loadLongExposure,
        onUpdateDefaultLiveEffect = viewModel::updateDefaultLiveEffect,
        onLiveHintShown = viewModel::markLiveHintShown,
        onToggleFavorite = viewModel::toggleFavorite,
        onShare = { item -> viewModel.shareItems(listOf(item)) },
        onSaveCopy = viewModel::saveCopy,
        onOpenInfo = viewModel::openInfoSheet,
        onRequestDelete = { item -> viewModel.requestDeleteItems(listOf(item)) },
        onDismiss = viewModel::closeViewer,
      )
    }

    if (state.isInfoLoading || state.infoSheetDetails != null) {
      InfoSheet(
        details = state.infoSheetDetails,
        isLoading = state.isInfoLoading,
        onDismiss = viewModel::closeInfoSheet,
      )
    }

    state.deleteDialog?.let { req ->
      val count = req.items.size
      val title = if (count == 1) {
        if (req.items.first().isVideo) {
          stringResource(R.string.gallery_delete_video_title)
        } else {
          stringResource(R.string.gallery_delete_photo_title)
        }
      } else {
        stringResource(R.string.gallery_delete_multi_title, count)
      }
      val msg = if (count == 1) {
        stringResource(R.string.gallery_delete_single_message)
      } else {
        stringResource(R.string.gallery_delete_multi_message, count)
      }
      GlassConfirmationDialog(
        title = title,
        message = msg,
        confirmLabel = stringResource(R.string.lut_delete_confirm),
        onConfirm = viewModel::confirmDeleteDialog,
        onDismiss = viewModel::dismissDeleteDialog,
      )
    }

    AnimatedVisibility(
      visible = state.toastMessage != null,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .navigationBarsPadding()
        .padding(bottom = 92.dp),
    ) {
      GlassSurface(
        shape = RoundedCornerShape(999.dp),
        tintAlpha = 0.64f,
        tintColor = Color(0xFF1C1C1E),
      ) {
        Text(
          text = state.toastMessage.orEmpty(),
          color = TextPrimary,
          fontSize = 13.sp,
          fontWeight = FontWeight.Medium,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
        )
      }
    }
  }
}
