package com.example.media.gallery

import android.app.Activity
import android.net.Uri
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import kotlinx.coroutines.CancellationException

/**
 * Pure priority resolver for gallery back navigation, shared with JVM unit tests.
 */
object GalleryBackNavigator {
  const val DEFAULT_DISMISS_TIMEOUT_MS = 420L

  enum class BackAction {
    CLOSE_INFO_SHEET,
    DISMISS_DELETE_DIALOG,
    CLOSE_VIEWER,
    EXIT_SELECTION_MODE,
    CLOSE_GALLERY_TO_CAMERA,
  }

  fun resolveBackAction(
    hasInfoSheet: Boolean,
    hasDeleteDialog: Boolean,
    viewerOpen: Boolean,
    selectionMode: Boolean,
  ): BackAction = when {
    hasInfoSheet -> BackAction.CLOSE_INFO_SHEET
    hasDeleteDialog -> BackAction.DISMISS_DELETE_DIALOG
    viewerOpen -> BackAction.CLOSE_VIEWER
    selectionMode -> BackAction.EXIT_SELECTION_MODE
    else -> BackAction.CLOSE_GALLERY_TO_CAMERA
  }
}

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
  var predictiveBackProgress by remember { mutableFloatStateOf(0f) }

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

  val hasModalOrSubState = state.infoSheetDetails != null ||
    state.deleteDialog != null ||
    state.viewerOpen ||
    state.selectionMode

  // Nested BackHandler for modals/selection/fallback viewer
  BackHandler(enabled = hasModalOrSubState) {
    val action = GalleryBackNavigator.resolveBackAction(
      hasInfoSheet = state.infoSheetDetails != null,
      hasDeleteDialog = state.deleteDialog != null,
      viewerOpen = state.viewerOpen,
      selectionMode = state.selectionMode,
    )
    Log.d("SoftCamGalleryExit", "GalleryRoute BackHandler action=$action")
    when (action) {
      GalleryBackNavigator.BackAction.CLOSE_INFO_SHEET -> viewModel.closeInfoSheet()
      GalleryBackNavigator.BackAction.DISMISS_DELETE_DIALOG -> viewModel.dismissDeleteDialog()
      GalleryBackNavigator.BackAction.CLOSE_VIEWER -> viewModel.closeViewer()
      GalleryBackNavigator.BackAction.EXIT_SELECTION_MODE -> viewModel.toggleSelectionMode(false)
      GalleryBackNavigator.BackAction.CLOSE_GALLERY_TO_CAMERA -> onClose()
    }
  }

  // Predictive Back gesture to smoothly exit LibraryGrid back to Camera
  PredictiveBackHandler(enabled = !hasModalOrSubState) { progressFlow ->
    try {
      progressFlow.collect { backEvent ->
        predictiveBackProgress = backEvent.progress.coerceIn(0f, 1f)
      }
      predictiveBackProgress = 0f
      Log.d("SoftCamGalleryExit", "GalleryRoute PredictiveBackHandler completed -> onClose")
      onClose()
    } catch (ce: CancellationException) {
      predictiveBackProgress = 0f
      Log.d("SoftCamGalleryExit", "GalleryRoute PredictiveBackHandler canceled")
    }
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .graphicsLayer {
        val scale = (1f - predictiveBackProgress * 0.08f).coerceIn(0.90f, 1f)
        scaleX = scale
        scaleY = scale
        alpha = (1f - predictiveBackProgress * 0.25f).coerceIn(0.75f, 1f)
      }
      .background(SoftCamBlack)
      .testTag("gallery_screen"),
  ) {
    LibraryGrid(
      state = state,
      gridState = gridState,
      onClose = {
        Log.d("SoftCamGalleryExit", "GalleryRoute LibraryGrid onClose invoked")
        onClose()
      },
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
        onLoadBounceVideo = viewModel::loadBounceVideo,
        onLoadLongExposure = viewModel::loadLongExposure,
        onUpdateDefaultLiveEffect = viewModel::updateDefaultLiveEffect,
        onLiveHintShown = viewModel::markLiveHintShown,
        onToggleFavorite = viewModel::toggleFavorite,
        onShare = { item -> viewModel.shareItems(listOf(item)) },
        onSaveCopy = viewModel::saveCopy,
        onOpenInfo = viewModel::openInfoSheet,
        onRequestDelete = { item -> viewModel.requestDeleteItems(listOf(item)) },
        onDismiss = {
          Log.d("SoftCamGalleryExit", "GalleryRoute ViewerScreen onDismiss -> closeViewer")
          viewModel.closeViewer()
        },
        onExitToCamera = {
          Log.d("SoftCamGalleryExit", "GalleryRoute ViewerScreen onExitToCamera -> closeViewer + onClose")
          viewModel.closeViewer()
          onClose()
        },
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
