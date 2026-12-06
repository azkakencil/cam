package com.example.media.gallery

import android.net.Uri
import com.example.media.MediaExifDetails
import com.example.media.SoftCamMediaItem
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class GalleryTab(val label: String) {
  LIBRARY("Pustaka"),
  FAVORITES("Favorit"),
}

enum class GalleryGridMode(val label: String) {
  GROUPED_BY_DAY("Per Hari"),
  ALL_PHOTOS("Semua Foto"),
}

enum class LiveEffectMode(val label: String) {
  LIVE("Live"),
  LOOP("Loop"),
  BOUNCE("Bouncing"),
  LONG_EXPOSURE("Eksposur Lama"),
  OFF("Mati");

  companion object {
    fun fromPersisted(raw: String?): LiveEffectMode {
      return entries.firstOrNull { it.name == raw } ?: LIVE
    }
  }
}

data class MediaDayGroup(
  val dayKey: Long,
  val title: String,
  val items: List<SoftCamMediaItem>,
)

data class DeleteDialogRequest(
  val items: List<SoftCamMediaItem>,
)

data class GalleryUiState(
  val allItems: List<SoftCamMediaItem> = emptyList(),
  val visibleItems: List<SoftCamMediaItem> = emptyList(),
  val dayGroups: List<MediaDayGroup> = emptyList(),
  val activeTab: GalleryTab = GalleryTab.LIBRARY,
  val gridMode: GalleryGridMode = GalleryGridMode.GROUPED_BY_DAY,
  val columns: Int = 3,
  val selectionMode: Boolean = false,
  val selectedUris: Set<String> = emptySet(),
  val viewerOpen: Boolean = false,
  val viewerIndex: Int = 0,
  val defaultLiveEffect: LiveEffectMode = LiveEffectMode.LIVE,
  val hasShownLiveHint: Boolean = false,
  val deleteDialog: DeleteDialogRequest? = null,
  val infoSheetDetails: MediaExifDetails? = null,
  val isInfoLoading: Boolean = false,
  val toastMessage: String? = null,
  val photoCount: Int = 0,
  val videoCount: Int = 0,
)

object GalleryDateFormatter {
  private val indonesiaLocale = Locale("id", "ID")

  fun dayKeyForEpochSec(epochSec: Long): Long {
    if (epochSec <= 0L) return 0L
    val cal = Calendar.getInstance()
    cal.timeInMillis = epochSec * 1000L
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    return cal.timeInMillis / 1000L
  }

  fun formatDayHeader(epochSec: Long, nowMillis: Long = System.currentTimeMillis()): String {
    if (epochSec <= 0L) return "Terbaru"
    val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
    val itemCal = Calendar.getInstance().apply { timeInMillis = epochSec * 1000L }

    if (nowCal.get(Calendar.YEAR) == itemCal.get(Calendar.YEAR) &&
      nowCal.get(Calendar.DAY_OF_YEAR) == itemCal.get(Calendar.DAY_OF_YEAR)
    ) {
      return "Hari ini"
    }

    val yesterdayCal = Calendar.getInstance().apply {
      timeInMillis = nowMillis
      add(Calendar.DAY_OF_YEAR, -1)
    }
    if (yesterdayCal.get(Calendar.YEAR) == itemCal.get(Calendar.YEAR) &&
      yesterdayCal.get(Calendar.DAY_OF_YEAR) == itemCal.get(Calendar.DAY_OF_YEAR)
    ) {
      return "Kemarin"
    }

    val pattern = if (nowCal.get(Calendar.YEAR) == itemCal.get(Calendar.YEAR)) {
      "d MMMM"
    } else {
      "d MMMM yyyy"
    }
    return SimpleDateFormat(pattern, indonesiaLocale).format(Date(epochSec * 1000L))
  }

  fun formatViewerDateHeader(epochSec: Long, nowMillis: Long = System.currentTimeMillis()): String {
    if (epochSec <= 0L) return "SoftCam"
    val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
    val itemCal = Calendar.getInstance().apply { timeInMillis = epochSec * 1000L }
    if (nowCal.get(Calendar.YEAR) == itemCal.get(Calendar.YEAR) &&
      nowCal.get(Calendar.DAY_OF_YEAR) == itemCal.get(Calendar.DAY_OF_YEAR)
    ) {
      return "Hari ini"
    }
    val yesterdayCal = Calendar.getInstance().apply {
      timeInMillis = nowMillis
      add(Calendar.DAY_OF_YEAR, -1)
    }
    if (yesterdayCal.get(Calendar.YEAR) == itemCal.get(Calendar.YEAR) &&
      yesterdayCal.get(Calendar.DAY_OF_YEAR) == itemCal.get(Calendar.DAY_OF_YEAR)
    ) {
      return "Kemarin"
    }
    val pattern = if (nowCal.get(Calendar.YEAR) == itemCal.get(Calendar.YEAR)) {
      "d MMM"
    } else {
      "d MMM yyyy"
    }
    return SimpleDateFormat(pattern, indonesiaLocale).format(Date(epochSec * 1000L))
  }

  fun formatViewerTime(epochSec: Long): String {
    if (epochSec <= 0L) return ""
    return SimpleDateFormat("HH.mm", indonesiaLocale).format(Date(epochSec * 1000L))
  }

  fun formatFullDateTime(epochSec: Long): String {
    if (epochSec <= 0L) return "Tidak diketahui"
    return SimpleDateFormat("EEEE, d MMMM yyyy • HH.mm", indonesiaLocale).format(Date(epochSec * 1000L))
  }

  fun formatDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "0:00"
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val hrs = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hrs > 0L) {
      String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
      String.format(Locale.US, "%d:%02d", mins, secs)
    }
  }
}

object MediaGroupingHelper {
  fun filterItems(items: List<SoftCamMediaItem>, tab: GalleryTab): List<SoftCamMediaItem> {
    return when (tab) {
      GalleryTab.LIBRARY -> items
      GalleryTab.FAVORITES -> items.filter { it.isFavorite }
    }
  }

  fun groupByDay(
    items: List<SoftCamMediaItem>,
    nowMillis: Long = System.currentTimeMillis(),
  ): List<MediaDayGroup> {
    if (items.isEmpty()) return emptyList()
    val grouped = linkedMapOf<Long, MutableList<SoftCamMediaItem>>()
    for (item in items) {
      val key = GalleryDateFormatter.dayKeyForEpochSec(item.dateAddedSec)
      grouped.getOrPut(key) { mutableListOf() }.add(item)
    }
    return grouped.map { (key, dayItems) ->
      val sampleEpoch = dayItems.firstOrNull()?.dateAddedSec ?: key
      MediaDayGroup(
        dayKey = key,
        title = GalleryDateFormatter.formatDayHeader(sampleEpoch, nowMillis),
        items = dayItems,
      )
    }
  }

  fun formatSummaryCount(photoCount: Int, videoCount: Int): String {
    return when {
      photoCount > 0 && videoCount > 0 -> "$photoCount Foto, $videoCount Video"
      photoCount > 0 -> "$photoCount Foto"
      videoCount > 0 -> "$videoCount Video"
      else -> "0 Item"
    }
  }
}
