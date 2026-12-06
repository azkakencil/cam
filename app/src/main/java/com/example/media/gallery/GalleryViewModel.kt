package com.example.media.gallery

import android.content.IntentSender
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.media.DeleteMediaResult
import com.example.media.MediaExifDetails
import com.example.media.MediaRepository
import com.example.media.SoftCamMediaItem
import com.example.settings.SmoothPreferencesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

data class LiveMediaPreparedAssets(
  val mp4File: File? = null,
  val hasAudio: Boolean = false,
)

@HiltViewModel
class GalleryViewModel @Inject constructor(
  private val mediaRepository: MediaRepository,
  private val preferences: SmoothPreferencesRepository,
) : ViewModel() {

  private val activeTabFlow = MutableStateFlow(GalleryTab.LIBRARY)
  private val gridModeFlow = MutableStateFlow(GalleryGridMode.GROUPED_BY_DAY)
  private val columnsFlow = MutableStateFlow(3)
  private val selectionModeFlow = MutableStateFlow(false)
  private val selectedUrisFlow = MutableStateFlow<Set<String>>(emptySet())
  private val viewerOpenFlow = MutableStateFlow(false)
  private val viewerIndexFlow = MutableStateFlow(0)
  private val deleteDialogFlow = MutableStateFlow<DeleteDialogRequest?>(null)
  private val infoDetailsFlow = MutableStateFlow<MediaExifDetails?>(null)
  private val infoLoadingFlow = MutableStateFlow(false)
  private val toastMessageFlow = MutableStateFlow<String?>(null)

  private val _pendingSystemDeleteSender = MutableStateFlow<Pair<IntentSender, List<Uri>>?>(null)
  val pendingSystemDeleteSender: StateFlow<Pair<IntentSender, List<Uri>>?> = _pendingSystemDeleteSender

  // In-memory LRU caches for Motion Photo effects so swiping remains snappy without leaking RAM
  private val preparedLiveAssets = LinkedHashMap<String, LiveMediaPreparedAssets>(16, 0.75f, true)
  private val bounceVideoCache = LinkedHashMap<String, File>(6, 0.75f, true)
  private val bounceFrameCache = LinkedHashMap<String, List<Bitmap>>(6, 0.75f, true)
  private val longExposureCache = LinkedHashMap<String, Bitmap>(6, 0.75f, true)

  val uiState: StateFlow<GalleryUiState> = combine(
    mediaRepository.galleryItemsFlow,
    activeTabFlow,
    gridModeFlow,
    columnsFlow,
    selectionModeFlow,
    selectedUrisFlow,
    viewerOpenFlow,
    viewerIndexFlow,
    preferences.defaultLiveEffectFlow,
    preferences.hasShownLiveHintFlow,
    deleteDialogFlow,
    infoDetailsFlow,
    infoLoadingFlow,
    toastMessageFlow,
  ) { values ->
    @Suppress("UNCHECKED_CAST")
    val allItems = values[0] as List<SoftCamMediaItem>
    val tab = values[1] as GalleryTab
    val gridMode = values[2] as GalleryGridMode
    val columns = values[3] as Int
    val selectionMode = values[4] as Boolean
    @Suppress("UNCHECKED_CAST")
    val selectedUris = values[5] as Set<String>
    val viewerOpen = values[6] as Boolean
    val rawViewerIndex = values[7] as Int
    val defaultEffectStr = values[8] as String
    val hasShownHint = values[9] as Boolean
    val deleteDialog = values[10] as DeleteDialogRequest?
    val infoDetails = values[11] as MediaExifDetails?
    val isInfoLoading = values[12] as Boolean
    val toastMsg = values[13] as String?

    val visible = MediaGroupingHelper.filterItems(allItems, tab)
    val groups = if (gridMode == GalleryGridMode.GROUPED_BY_DAY) {
      MediaGroupingHelper.groupByDay(visible)
    } else {
      emptyList()
    }
    val validSelected = selectedUris.intersect(visible.map { it.uri.toString() }.toSet())
    val safeViewerIdx = if (visible.isEmpty()) 0 else rawViewerIndex.coerceIn(0, visible.lastIndex)

    GalleryUiState(
      allItems = allItems,
      visibleItems = visible,
      dayGroups = groups,
      activeTab = tab,
      gridMode = gridMode,
      columns = columns,
      selectionMode = selectionMode,
      selectedUris = validSelected,
      viewerOpen = viewerOpen && visible.isNotEmpty(),
      viewerIndex = safeViewerIdx,
      defaultLiveEffect = LiveEffectMode.fromPersisted(defaultEffectStr),
      hasShownLiveHint = hasShownHint,
      deleteDialog = deleteDialog,
      infoSheetDetails = infoDetails,
      isInfoLoading = isInfoLoading,
      toastMessage = toastMsg,
      photoCount = visible.count { !it.isVideo },
      videoCount = visible.count { it.isVideo },
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(5_000),
    initialValue = GalleryUiState(),
  )

  fun setTab(tab: GalleryTab) {
    activeTabFlow.value = tab
    selectedUrisFlow.value = emptySet()
    if (selectionModeFlow.value) selectionModeFlow.value = false
  }

  fun toggleGridMode() {
    gridModeFlow.value = if (gridModeFlow.value == GalleryGridMode.GROUPED_BY_DAY) {
      GalleryGridMode.ALL_PHOTOS
    } else {
      GalleryGridMode.GROUPED_BY_DAY
    }
  }

  fun setColumns(cols: Int) {
    columnsFlow.value = cols.coerceIn(1, 5)
  }

  fun toggleSelectionMode(forceValue: Boolean? = null) {
    val next = forceValue ?: !selectionModeFlow.value
    selectionModeFlow.value = next
    if (!next) selectedUrisFlow.value = emptySet()
  }

  fun toggleItemSelected(uriString: String) {
    if (!selectionModeFlow.value) selectionModeFlow.value = true
    val cur = selectedUrisFlow.value.toMutableSet()
    if (!cur.add(uriString)) cur.remove(uriString)
    selectedUrisFlow.value = cur
  }

  fun setItemSelected(uriString: String, selected: Boolean) {
    val cur = selectedUrisFlow.value.toMutableSet()
    if (selected) cur.add(uriString) else cur.remove(uriString)
    selectedUrisFlow.value = cur
  }

  fun selectRange(orderedUris: List<String>, startIndex: Int, endIndex: Int, select: Boolean) {
    if (orderedUris.isEmpty()) return
    val from = minOf(startIndex, endIndex).coerceIn(0, orderedUris.lastIndex)
    val to = maxOf(startIndex, endIndex).coerceIn(0, orderedUris.lastIndex)
    val cur = selectedUrisFlow.value.toMutableSet()
    for (idx in from..to) {
      val id = orderedUris[idx]
      if (select) cur.add(id) else cur.remove(id)
    }
    selectedUrisFlow.value = cur
  }

  fun openViewerAt(index: Int) {
    val list = uiState.value.visibleItems
    if (list.isEmpty()) return
    viewerIndexFlow.value = index.coerceIn(0, list.lastIndex)
    viewerOpenFlow.value = true
  }

  fun openViewerForUri(uri: Uri) {
    val list = uiState.value.visibleItems
    val idx = list.indexOfFirst { it.uri == uri }
    if (idx >= 0) {
      openViewerAt(idx)
    }
  }

  fun onViewerPageChanged(index: Int) {
    viewerIndexFlow.value = index
  }

  fun closeViewer() {
    viewerOpenFlow.value = false
    infoDetailsFlow.value = null
  }

  fun toggleFavorite(item: SoftCamMediaItem) {
    viewModelScope.launch {
      val next = !item.isFavorite
      mediaRepository.toggleFavorite(item, next)
    }
  }

  fun shareItems(items: List<SoftCamMediaItem>) {
    if (items.isEmpty()) return
    mediaRepository.shareMediaMultiple(items)
  }

  fun shareSelected() {
    val selectedSet = uiState.value.selectedUris
    val items = uiState.value.visibleItems.filter { it.uri.toString() in selectedSet }
    shareItems(items)
  }

  fun saveCopy(item: SoftCamMediaItem) {
    viewModelScope.launch {
      val newUri = mediaRepository.saveCopy(item)
      showToast(if (newUri != null) "Salinan disimpan ke SoftCam" else "Gagal menyimpan salinan")
    }
  }

  fun requestDeleteItems(items: List<SoftCamMediaItem>) {
    if (items.isEmpty()) return
    deleteDialogFlow.value = DeleteDialogRequest(items)
  }

  fun requestDeleteSelected() {
    val selectedSet = uiState.value.selectedUris
    val items = uiState.value.visibleItems.filter { it.uri.toString() in selectedSet }
    requestDeleteItems(items)
  }

  fun dismissDeleteDialog() {
    deleteDialogFlow.value = null
  }

  fun confirmDeleteDialog() {
    val req = deleteDialogFlow.value ?: return
    deleteDialogFlow.value = null
    viewModelScope.launch {
      when (val result = mediaRepository.requestDeleteMedia(req.items.map { it.uri })) {
        is DeleteMediaResult.Success -> {
          onItemsDeleted(result.deletedUris)
        }
        is DeleteMediaResult.NeedsConfirmation -> {
          _pendingSystemDeleteSender.value = result.intentSender to result.pendingUris
        }
        is DeleteMediaResult.Failed -> {
          showToast(result.message)
        }
      }
    }
  }

  fun onSystemDeleteCompleted(confirmed: Boolean) {
    val pending = _pendingSystemDeleteSender.value ?: return
    _pendingSystemDeleteSender.value = null
    if (confirmed) {
      viewModelScope.launch {
        mediaRepository.confirmDeletedUris(pending.second)
        onItemsDeleted(pending.second)
      }
    }
  }

  private fun onItemsDeleted(deletedUris: List<Uri>) {
    if (deletedUris.isEmpty()) return
    val deletedSet = deletedUris.map { it.toString() }.toSet()
    selectedUrisFlow.value = selectedUrisFlow.value - deletedSet
    if (selectedUrisFlow.value.isEmpty() && selectionModeFlow.value) {
      selectionModeFlow.value = false
    }
    if (uiState.value.visibleItems.size <= deletedUris.size && viewerOpenFlow.value) {
      viewerOpenFlow.value = false
    }
    showToast(if (deletedUris.size == 1) "Media dihapus" else "${deletedUris.size} item dihapus")
  }

  fun openInfoSheet(item: SoftCamMediaItem) {
    infoLoadingFlow.value = true
    viewModelScope.launch {
      infoDetailsFlow.value = mediaRepository.extractExifDetails(item)
      infoLoadingFlow.value = false
    }
  }

  fun closeInfoSheet() {
    infoDetailsFlow.value = null
    infoLoadingFlow.value = false
  }

  fun updateDefaultLiveEffect(effect: LiveEffectMode) {
    viewModelScope.launch {
      preferences.updateDefaultLiveEffect(effect.name)
    }
  }

  fun markLiveHintShown() {
    viewModelScope.launch {
      preferences.markLiveHintShown()
    }
  }

  suspend fun prepareLiveAssets(item: SoftCamMediaItem): LiveMediaPreparedAssets {
    val key = item.uri.toString()
    preparedLiveAssets[key]?.let { existing ->
      if (existing.mp4File == null || existing.mp4File.exists()) return existing
    }
    if (!item.isMotionPhoto) {
      val audio = if (item.isVideo) mediaRepository.hasAudioTrack(item.uri) else false
      return LiveMediaPreparedAssets(mp4File = null, hasAudio = audio).also {
        preparedLiveAssets[key] = it
      }
    }
    val mp4 = mediaRepository.extractEmbeddedMotionMp4(item.uri)
    val audio = if (mp4 != null) mediaRepository.hasAudioTrack(Uri.fromFile(mp4)) else false
    return LiveMediaPreparedAssets(mp4File = mp4, hasAudio = audio).also {
      if (preparedLiveAssets.size > 16) {
        preparedLiveAssets.keys.firstOrNull()?.let { preparedLiveAssets.remove(it) }
      }
      preparedLiveAssets[key] = it
    }
  }

  suspend fun loadBounceVideo(item: SoftCamMediaItem): File? {
    val key = item.uri.toString()
    bounceVideoCache[key]?.let { cached ->
      if (cached.exists() && cached.length() > 1024L) return cached
    }
    val assets = prepareLiveAssets(item)
    val mp4 = assets.mp4File ?: return null
    val bounceMp4 = mediaRepository.buildBounceMp4(mp4) ?: return null
    while (bounceVideoCache.size >= 6) {
      val oldestKey = bounceVideoCache.keys.firstOrNull() ?: break
      bounceVideoCache.remove(oldestKey)
    }
    bounceVideoCache[key] = bounceMp4
    return bounceMp4
  }

  suspend fun loadBounceFrames(item: SoftCamMediaItem): List<Bitmap> {
    val key = item.uri.toString()
    bounceFrameCache[key]?.let { cached ->
      if (cached.isNotEmpty() && cached.none { it.isRecycled }) return cached
    }
    val assets = prepareLiveAssets(item)
    val mp4 = assets.mp4File ?: return emptyList()
    val frames = mediaRepository.extractBounceFrames(mp4, targetFrames = 72)
    if (frames.isNotEmpty()) {
      while (bounceFrameCache.size >= 4) {
        val oldestKey = bounceFrameCache.keys.firstOrNull() ?: break
        bounceFrameCache.remove(oldestKey)?.forEach { if (!it.isRecycled) it.recycle() }
      }
      bounceFrameCache[key] = frames
    }
    return frames
  }

  suspend fun loadLongExposure(item: SoftCamMediaItem): Bitmap? {
    val key = item.uri.toString()
    longExposureCache[key]?.let { cached ->
      if (!cached.isRecycled) return cached
    }
    val assets = prepareLiveAssets(item)
    val mp4 = assets.mp4File ?: return null
    val bmp = mediaRepository.buildLongExposurePreview(mp4) ?: return null
    while (longExposureCache.size >= 4) {
      val oldestKey = longExposureCache.keys.firstOrNull() ?: break
      longExposureCache.remove(oldestKey)?.let { if (!it.isRecycled) it.recycle() }
    }
    longExposureCache[key] = bmp
    return bmp
  }

  fun clearCaches() {
    bounceVideoCache.clear()
    bounceFrameCache.values.flatten().forEach { if (!it.isRecycled) it.recycle() }
    bounceFrameCache.clear()
    longExposureCache.values.forEach { if (!it.isRecycled) it.recycle() }
    longExposureCache.clear()
    preparedLiveAssets.clear()
    viewModelScope.launch { mediaRepository.clearPlaybackCache() }
  }

  fun showToast(msg: String) {
    toastMessageFlow.value = msg
    viewModelScope.launch {
      delay(2200L)
      if (toastMessageFlow.value == msg) toastMessageFlow.value = null
    }
  }

  override fun onCleared() {
    super.onCleared()
    clearCaches()
  }
}
