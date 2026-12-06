package com.example.camera

import android.util.Range
import androidx.camera.video.Quality
import com.example.settings.CameraMode
import com.example.settings.EisMode
import com.example.settings.VideoPriority
import com.example.settings.VideoResolutionOption

enum class StabilizationKind {
  NONE,
  OIS_ONLY,
  EIS_AND_OIS,
  EIS_ONLY,
  SOFTWARE_GYRO,
}

data class StabilizationPlan(
  val kind: StabilizationKind,
  val usePreviewStabilization: Boolean,
  val useVideoStabilization: Boolean,
  val useOis: Boolean,
  val useSoftwareGyroCrop: Boolean,
  val resolvedResolution: VideoResolutionOption,
  val resolvedFps: Int,
  val targetVideoBitrateBps: Int,
  val pillLabel: String?,
  val statusReason: String? = null,
  val switchNotice: String? = null,
)

data class StabilizationInput(
  val mode: CameraMode,
  val requestedEisMode: EisMode,
  val motionLevel: MotionLevel,
  val isRecordingLocked: Boolean,
  val previousPlan: StabilizationPlan?,
  val requestedResolution: VideoResolutionOption,
  val requestedFps: Int,
  val videoPriority: VideoPriority,
  val isLowLight: Boolean,
  val hasGyroSensor: Boolean,
  val softwareStabEnabled: Boolean,
  val supportsEis: Boolean,
  val supportsPreviewStabilization: Boolean,
  val supportsVideoStabilizationApi: Boolean,
  val supportsOis: Boolean,
  val supports4k30: Boolean,
  val supports4k60: Boolean,
  val supports1080p60: Boolean,
  val availableVideoQualities: List<Quality>,
  val usingLutEffect: Boolean,
  val useHevc: Boolean,
)

/**
 * Perencana stabilisasi murni (pure Kotlin, mudah diuji unit test di JVM) yang memutuskan:
 * - Foto/Potret/Pano bebas crop EIS (hanya OIS)
 * - Video/Cinematic memilih Stabil Otomatis berdasarkan gerak + kapabilitas hardware + prioritas
 * - Penguncian rencana saat rekaman berlangsung agar tidak terjadi lompatan FOV
 */
object StabilizationPlanner {

  fun plan(input: StabilizationInput): StabilizationPlan {
    // 1. Kunci pilihan aktif selama perekaman video berlangsung
    if (input.isRecordingLocked && input.previousPlan != null) {
      return input.previousPlan
    }

    val isVideoMode = input.mode == CameraMode.VIDEO || input.mode == CameraMode.CINEMATIC
    val fallbackQualityRes = resolveBaselineResolution(
      requested = input.requestedResolution,
      available = input.availableVideoQualities,
      supports4k30 = input.supports4k30,
    )
    val baseBitrate = recommendVideoBitrate(
      resolution = fallbackQualityRes,
      fps = input.requestedFps.coerceAtMost(60),
      useHevc = input.useHevc,
    )

    // 2. Mode foto (FOTO / POTRET / PANO): jangan aktifkan EIS agar FOV tidak terpotong!
    if (!isVideoMode) {
      return StabilizationPlan(
        kind = if (input.supportsOis) StabilizationKind.OIS_ONLY else StabilizationKind.NONE,
        usePreviewStabilization = false,
        useVideoStabilization = false,
        useOis = input.supportsOis,
        useSoftwareGyroCrop = false,
        resolvedResolution = fallbackQualityRes,
        resolvedFps = 30,
        targetVideoBitrateBps = baseBitrate,
        pillLabel = null,
      )
    }

    // 3. Mode slow-motion (>=120fps): EIS hardware tidak kompatibel
    if (input.requestedFps >= 120) {
      return StabilizationPlan(
        kind = if (input.supportsOis) StabilizationKind.OIS_ONLY else StabilizationKind.NONE,
        usePreviewStabilization = false,
        useVideoStabilization = false,
        useOis = input.supportsOis,
        useSoftwareGyroCrop = false,
        resolvedResolution = VideoResolutionOption.FHD_1080P,
        resolvedFps = input.requestedFps,
        targetVideoBitrateBps = recommendVideoBitrate(VideoResolutionOption.FHD_1080P, 60, input.useHevc),
        pillLabel = if (input.supportsOis) "OIS" else "Off (Slo-Mo)",
        statusReason = "EIS nonaktif pada ${input.requestedFps} fps",
      )
    }

    // 4. Pengguna mematikan stabilisasi secara eksplisit
    if (input.requestedEisMode == EisMode.OFF && input.mode != CameraMode.CINEMATIC) {
      val (res, fps) = resolveVideoResolutionAndFps(
        requestedRes = input.requestedResolution,
        requestedFps = input.requestedFps,
        supports4k30 = input.supports4k30,
        supports4k60 = input.supports4k60,
        supports1080p60 = input.supports1080p60,
        availableQualities = input.availableVideoQualities,
      )
      return StabilizationPlan(
        kind = if (input.supportsOis) StabilizationKind.OIS_ONLY else StabilizationKind.NONE,
        usePreviewStabilization = false,
        useVideoStabilization = false,
        useOis = input.supportsOis,
        useSoftwareGyroCrop = false,
        resolvedResolution = res,
        resolvedFps = fps,
        targetVideoBitrateBps = recommendVideoBitrate(res, fps, input.useHevc),
        pillLabel = if (input.supportsOis) "OIS" else "Off",
        statusReason = if (input.supportsOis) "EIS mati, OIS tetap aktif" else "Stabilisasi dimatikan",
      )
    }

    val hasHardwareEis = input.supportsEis || input.supportsPreviewStabilization || input.supportsVideoStabilizationApi

    // 5. Mode OTOMATIS saat kamera diam stabil (tripod / diletakkan): hemat FOV dengan OIS saja
    if (input.requestedEisMode == EisMode.AUTO &&
      input.motionLevel == MotionLevel.STATIONARY &&
      input.mode != CameraMode.CINEMATIC
    ) {
      val (res, fps) = resolveVideoResolutionAndFps(
        requestedRes = input.requestedResolution,
        requestedFps = input.requestedFps,
        supports4k30 = input.supports4k30,
        supports4k60 = input.supports4k60,
        supports1080p60 = input.supports1080p60,
        availableQualities = input.availableVideoQualities,
      )
      return StabilizationPlan(
        kind = if (input.supportsOis) StabilizationKind.OIS_ONLY else StabilizationKind.NONE,
        usePreviewStabilization = false,
        useVideoStabilization = false,
        useOis = input.supportsOis,
        useSoftwareGyroCrop = false,
        resolvedResolution = res,
        resolvedFps = fps,
        targetVideoBitrateBps = recommendVideoBitrate(res, fps, input.useHevc),
        pillLabel = if (input.supportsOis) "Stabil Otomatis (OIS)" else "Stabil Otomatis",
        statusReason = "Kamera diam (tripod): bebas crop",
      )
    }

    // 6. Stabilisasi aktif (AUTO bergerak, STANDARD, atau CINEMATIC)
    if (hasHardwareEis) {
      val (rawRes, rawFps) = resolveVideoResolutionAndFps(
        requestedRes = input.requestedResolution,
        requestedFps = input.requestedFps,
        supports4k30 = input.supports4k30,
        supports4k60 = input.supports4k60,
        supports1080p60 = input.supports1080p60,
        availableQualities = input.availableVideoQualities,
      )

      // Cek kompromi resolusi/fps bila user meminta 4K60 dan stabilisasi 4K60 tidak didukung
      var finalRes = rawRes
      var finalFps = rawFps
      var notice: String? = null
      var canUseEisOnResolved = true

      val uhdCapable = input.supports4k30 ||
        input.supports4k60 ||
        (input.availableVideoQualities.isNotEmpty() && Quality.UHD in input.availableVideoQualities)
      val wants4k60 = (input.requestedResolution == VideoResolutionOption.UHD_4K ||
        input.requestedResolution == VideoResolutionOption.AUTO) &&
        input.requestedFps >= 60 &&
        uhdCapable

      if (wants4k60 && !input.supports4k60) {
        if (input.videoPriority == VideoPriority.STABILIZATION) {
          if (input.supports4k30) {
            finalRes = VideoResolutionOption.UHD_4K
            finalFps = 30
            notice = "Stabil aktif, 4K 30 fps"
          } else {
            finalRes = VideoResolutionOption.FHD_1080P
            finalFps = if (input.supports1080p60) 60 else 30
            notice = "Stabil aktif, 1080p $finalFps fps"
          }
        } else {
          // Prioritas Resolusi -> pertahankan setelan resolusi tinggi dan nonaktifkan EIS
          canUseEisOnResolved = false
          notice = "Prioritas resolusi: EIS nonaktif di 4K 60"
        }
      }

      if (!canUseEisOnResolved) {
        return StabilizationPlan(
          kind = if (input.supportsOis) StabilizationKind.OIS_ONLY else StabilizationKind.NONE,
          usePreviewStabilization = false,
          useVideoStabilization = false,
          useOis = input.supportsOis,
          useSoftwareGyroCrop = false,
          resolvedResolution = finalRes,
          resolvedFps = finalFps,
          targetVideoBitrateBps = recommendVideoBitrate(finalRes, finalFps, input.useHevc),
          pillLabel = if (input.supportsOis) "OIS" else "Off",
          statusReason = notice,
          switchNotice = notice,
        )
      }

      val kind = if (input.supportsOis) StabilizationKind.EIS_AND_OIS else StabilizationKind.EIS_ONLY
      val baseLabel = when {
        input.requestedEisMode == EisMode.AUTO -> "Stabil Otomatis"
        input.requestedEisMode == EisMode.CINEMATIC || input.mode == CameraMode.CINEMATIC -> "EIS+"
        else -> "EIS"
      }

      return StabilizationPlan(
        kind = kind,
        usePreviewStabilization = input.supportsPreviewStabilization,
        useVideoStabilization = input.supportsVideoStabilizationApi || input.supportsEis,
        useOis = input.supportsOis,
        useSoftwareGyroCrop = false,
        resolvedResolution = finalRes,
        resolvedFps = finalFps,
        targetVideoBitrateBps = recommendVideoBitrate(finalRes, finalFps, input.useHevc),
        pillLabel = baseLabel,
        statusReason = if (input.supportsOis) "EIS + OIS aktif" else "EIS aktif",
        switchNotice = notice,
      )
    }

    // 7. Tidak ada hardware EIS: cek OIS saja
    if (input.supportsOis) {
      val (res, fps) = resolveVideoResolutionAndFps(
        requestedRes = input.requestedResolution,
        requestedFps = input.requestedFps,
        supports4k30 = input.supports4k30,
        supports4k60 = input.supports4k60,
        supports1080p60 = input.supports1080p60,
        availableQualities = input.availableVideoQualities,
      )
      return StabilizationPlan(
        kind = StabilizationKind.OIS_ONLY,
        usePreviewStabilization = false,
        useVideoStabilization = false,
        useOis = true,
        useSoftwareGyroCrop = false,
        resolvedResolution = res,
        resolvedFps = fps,
        targetVideoBitrateBps = recommendVideoBitrate(res, fps, input.useHevc),
        pillLabel = "OIS",
        statusReason = "Hardware EIS tidak tersedia, memakai OIS optik",
      )
    }

    // 8. Fallback opsional: Stabilisasi perangkat lunak via gyro GL SurfaceProcessor
    val (res, fps) = resolveVideoResolutionAndFps(
      requestedRes = input.requestedResolution,
      requestedFps = input.requestedFps,
      supports4k30 = input.supports4k30,
      supports4k60 = input.supports4k60,
      supports1080p60 = input.supports1080p60,
      availableQualities = input.availableVideoQualities,
    )
    if (input.hasGyroSensor && input.softwareStabEnabled && !input.usingLutEffect) {
      return StabilizationPlan(
        kind = StabilizationKind.SOFTWARE_GYRO,
        usePreviewStabilization = false,
        useVideoStabilization = false,
        useOis = false,
        useSoftwareGyroCrop = true,
        resolvedResolution = res,
        resolvedFps = fps,
        targetVideoBitrateBps = recommendVideoBitrate(res, fps, input.useHevc),
        pillLabel = "Stabil (SW)",
        statusReason = "Kompensasi giroskop software (crop <= 7.5%)",
      )
    }

    return StabilizationPlan(
      kind = StabilizationKind.NONE,
      usePreviewStabilization = false,
      useVideoStabilization = false,
      useOis = false,
      useSoftwareGyroCrop = false,
      resolvedResolution = res,
      resolvedFps = fps,
      targetVideoBitrateBps = recommendVideoBitrate(res, fps, input.useHevc),
      pillLabel = "Off (Tdk Didukung)",
      statusReason = "Perangkat tidak mendukung EIS/OIS",
    )
  }

  private fun resolveBaselineResolution(
    requested: VideoResolutionOption,
    available: List<Quality>,
    supports4k30: Boolean,
  ): VideoResolutionOption {
    val uhdAvailable = supports4k30 || (available.isNotEmpty() && Quality.UHD in available)
    return when {
      requested == VideoResolutionOption.UHD_4K && uhdAvailable -> VideoResolutionOption.UHD_4K
      requested == VideoResolutionOption.AUTO && uhdAvailable -> VideoResolutionOption.UHD_4K
      else -> VideoResolutionOption.FHD_1080P
    }
  }

  private fun resolveVideoResolutionAndFps(
    requestedRes: VideoResolutionOption,
    requestedFps: Int,
    supports4k30: Boolean,
    supports4k60: Boolean,
    supports1080p60: Boolean,
    availableQualities: List<Quality>,
  ): Pair<VideoResolutionOption, Int> {
    val cleanFps = when {
      requestedFps >= 60 -> 60
      requestedFps <= 24 -> 24
      else -> 30
    }
    val uhdAvailable = supports4k30 || (availableQualities.isNotEmpty() && Quality.UHD in availableQualities)
    val resolvedRes = when {
      requestedRes == VideoResolutionOption.UHD_4K && uhdAvailable -> VideoResolutionOption.UHD_4K
      requestedRes == VideoResolutionOption.AUTO && uhdAvailable -> VideoResolutionOption.UHD_4K
      else -> VideoResolutionOption.FHD_1080P
    }
    val resolvedFps = when {
      resolvedRes == VideoResolutionOption.UHD_4K && cleanFps >= 60 && !supports4k60 -> 30
      resolvedRes == VideoResolutionOption.FHD_1080P && cleanFps >= 60 && !supports1080p60 -> 30
      else -> cleanFps
    }
    return resolvedRes to resolvedFps
  }

  fun recommendVideoBitrate(
    resolution: VideoResolutionOption,
    fps: Int,
    useHevc: Boolean,
  ): Int {
    val avcBps = when {
      resolution == VideoResolutionOption.UHD_4K && fps >= 60 -> 92_000_000
      resolution == VideoResolutionOption.UHD_4K -> 62_000_000
      fps >= 60 -> 34_000_000
      else -> 22_000_000
    }
    return if (useHevc) (avcBps * 0.75f).toInt() else avcBps
  }

  fun selectQualityOrder(
    resolvedResolution: VideoResolutionOption,
    available: List<Quality>,
  ): List<Quality> {
    val preferred = if (resolvedResolution == VideoResolutionOption.UHD_4K) {
      listOf(Quality.UHD, Quality.FHD, Quality.HD, Quality.SD)
    } else {
      listOf(Quality.FHD, Quality.HD, Quality.UHD, Quality.SD)
    }
    return preferred.filter { it in available }.ifEmpty { available }
  }
}
