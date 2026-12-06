package com.example

import com.example.media.ExifInfoMapper
import com.example.media.gallery.GalleryDateFormatter
import com.example.media.gallery.LiveEffectMode
import com.example.media.gallery.MediaGroupingHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
