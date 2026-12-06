package com.example

import com.example.media.ExifInfoMapper
import com.example.media.gallery.GalleryBackNavigator
import com.example.media.gallery.GalleryDateFormatter
import com.example.media.gallery.LiveEffectMode
import com.example.media.gallery.MediaGroupingHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class GalleryLogicTest {

  @Test
  fun dateFormatter_dayHeaders_todayYesterdayAndPastDates() {
    val nowCal = Calendar.getInstance().apply {
      set(2026, Calendar.DECEMBER, 6, 15, 30, 0)
      set(Calendar.MILLISECOND, 0)
    }
    val nowMs = nowCal.timeInMillis

    val todaySec = nowMs / 1000L
    val yesterdaySec = (nowMs - 24L * 3600L * 1000L) / 1000L
    val olderThisYearCal = Calendar.getInstance().apply {
      set(2026, Calendar.OCTOBER, 12, 10, 0, 0)
      set(Calendar.MILLISECOND, 0)
    }

    assertEquals("Hari ini", GalleryDateFormatter.formatDayHeader(todaySec, nowMs))
    assertEquals("Kemarin", GalleryDateFormatter.formatDayHeader(yesterdaySec, nowMs))
    assertEquals("Hari ini", GalleryDateFormatter.formatViewerDateHeader(todaySec, nowMs))
    assertEquals("Kemarin", GalleryDateFormatter.formatViewerDateHeader(yesterdaySec, nowMs))
    assertEquals(
      true,
      GalleryDateFormatter.formatDayHeader(olderThisYearCal.timeInMillis / 1000L, nowMs)
        .contains("12"),
    )
  }

  @Test
  fun dateFormatter_durationFormatting_handlesSecondsMinutesAndHours() {
    assertEquals("0:00", GalleryDateFormatter.formatDuration(0L))
    assertEquals("0:12", GalleryDateFormatter.formatDuration(12_000L))
    assertEquals("2:05", GalleryDateFormatter.formatDuration(125_000L))
    assertEquals("1:05:09", GalleryDateFormatter.formatDuration((3600L + 300L + 9L) * 1000L))
  }

  @Test
  fun groupingHelper_summaryCount_formatsPhotosAndVideosCleanly() {
    assertEquals("128 Foto, 12 Video", MediaGroupingHelper.formatSummaryCount(128, 12))
    assertEquals("4 Foto", MediaGroupingHelper.formatSummaryCount(4, 0))
    assertEquals("2 Video", MediaGroupingHelper.formatSummaryCount(0, 2))
    assertEquals("0 Item", MediaGroupingHelper.formatSummaryCount(0, 0))
  }

  @Test
  fun liveEffectMode_persistedRoundTripAndFallback() {
    LiveEffectMode.entries.forEach { mode ->
      assertEquals(mode, LiveEffectMode.fromPersisted(mode.name))
    }
    assertEquals(LiveEffectMode.LIVE, LiveEffectMode.fromPersisted(null))
    assertEquals(LiveEffectMode.LIVE, LiveEffectMode.fromPersisted("UNKNOWN_MODE"))
  }

  @Test
  fun exifInfoMapper_formatsExposureApertureFocalLengthSizeAndCamera() {
    assertEquals("1/250 s", ExifInfoMapper.formatExposureTime("0.004"))
    assertEquals("1/125 s", ExifInfoMapper.formatExposureTime("1/125"))
    assertEquals("2.0 s", ExifInfoMapper.formatExposureTime("2.0"))
    assertNull(ExifInfoMapper.formatExposureTime("0"))

    assertEquals("f/1.8", ExifInfoMapper.formatAperture("1.8"))
    assertEquals("f/2", ExifInfoMapper.formatAperture("2.0"))
    assertEquals("24 mm", ExifInfoMapper.formatFocalLength("24/1"))
    assertEquals("512 KB", ExifInfoMapper.formatFileSize(512L * 1024L))
    assertEquals("3.2 MB", ExifInfoMapper.formatFileSize((3.2 * 1024.0 * 1024.0).toLong()))

    assertEquals("Google Pixel 9", ExifInfoMapper.buildCameraLabel("Google", "Pixel 9"))
    assertEquals("Google Pixel 9", ExifInfoMapper.buildCameraLabel("Google", "Google Pixel 9"))
    assertNull(ExifInfoMapper.buildCameraLabel("", null))
  }

  @Test
  fun galleryBackNavigator_prioritizesInfoDeleteViewerSelectionBeforeCameraExit() {
    assertEquals(
      GalleryBackNavigator.BackAction.CLOSE_INFO_SHEET,
      GalleryBackNavigator.resolveBackAction(hasInfoSheet = true, hasDeleteDialog = true, viewerOpen = true, selectionMode = true),
    )
    assertEquals(
      GalleryBackNavigator.BackAction.DISMISS_DELETE_DIALOG,
      GalleryBackNavigator.resolveBackAction(hasInfoSheet = false, hasDeleteDialog = true, viewerOpen = true, selectionMode = true),
    )
    assertEquals(
      GalleryBackNavigator.BackAction.CLOSE_VIEWER,
      GalleryBackNavigator.resolveBackAction(hasInfoSheet = false, hasDeleteDialog = false, viewerOpen = true, selectionMode = true),
    )
    assertEquals(
      GalleryBackNavigator.BackAction.EXIT_SELECTION_MODE,
      GalleryBackNavigator.resolveBackAction(hasInfoSheet = false, hasDeleteDialog = false, viewerOpen = false, selectionMode = true),
    )
    assertEquals(
      GalleryBackNavigator.BackAction.CLOSE_GALLERY_TO_CAMERA,
      GalleryBackNavigator.resolveBackAction(hasInfoSheet = false, hasDeleteDialog = false, viewerOpen = false, selectionMode = false),
    )
  }

  @Test
  fun galleryBackNavigator_dismissTimeoutMatchesBoundedFallbackWindow() {
    assertTrue(GalleryBackNavigator.DEFAULT_DISMISS_TIMEOUT_MS in 250L..600L)
  }

  @Test
  fun galleryThumbMath_cacheKeysVaryByTargetPx_andPreserveAspectRatioWithoutUpscaling() {
    val kSmall = com.example.media.gallery.GalleryThumbMath.computeCacheKey("content://media/1", false, 320)
    val kLarge = com.example.media.gallery.GalleryThumbMath.computeCacheKey("content://media/1", false, 1080)
    assertTrue(kSmall != kLarge)

    // 4000x3000 (4:3) into 420x420 grid with 1.15x oversample (~483px short edge -> 644x483)
    val (w, h) = com.example.media.gallery.GalleryThumbMath.computeAspectPreservingTargetSize(4000, 3000, 420, 420)
    assertEquals(483, h)
    assertEquals(644, w)

    // Never upscale smaller source (300x200 into 640x640 stays 300x200)
    val (noUpW, noUpH) = com.example.media.gallery.GalleryThumbMath.computeAspectPreservingTargetSize(300, 200, 640, 640)
    assertEquals(300, noUpW)
    assertEquals(200, noUpH)
  }

  @Test
  fun galleryViewerTileMath_sampleSizeAndExifSensorRectMappingAreAccurate() {
    assertEquals(1, com.example.media.gallery.GalleryViewerTileMath.computeRegionSampleSize(1200, 900, 1920))
    assertEquals(2, com.example.media.gallery.GalleryViewerTileMath.computeRegionSampleSize(3200, 2400, 1920))

    // Normal orientation: top-left quadrant of 4000x3000 -> [0, 0, 1000, 750]
    val normalRect = com.example.media.gallery.GalleryViewerTileMath.mapNormalizedViewportToSensorRect(
      0f, 0f, 0.25f, 0.25f, 4000, 3000, android.media.ExifInterface.ORIENTATION_NORMAL,
    )
    assertEquals(0, normalRect[0])
    assertEquals(0, normalRect[1])
    assertEquals(1000, normalRect[2])
    assertEquals(750, normalRect[3])

    // 90 deg CW: displayed top-left [0..0.25, 0..0.25] maps to sensor [0..0.25, 0.75..1.0]
    val rot90Rect = com.example.media.gallery.GalleryViewerTileMath.mapNormalizedViewportToSensorRect(
      0f, 0f, 0.25f, 0.25f, 4000, 3000, android.media.ExifInterface.ORIENTATION_ROTATE_90,
    )
    assertEquals(0, rot90Rect[0])
    assertEquals(2250, rot90Rect[1])
    assertEquals(1000, rot90Rect[2])
    assertEquals(3000, rot90Rect[3])
  }
}
