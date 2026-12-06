package com.example

import androidx.camera.video.Quality
import com.example.camera.MotionLevel
import com.example.camera.StabilizationInput
import com.example.camera.StabilizationKind
import com.example.camera.StabilizationPlanner
import com.example.settings.CameraMode
import com.example.settings.EisMode
import com.example.settings.VideoPriority
import com.example.settings.VideoResolutionOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StabilizationPlannerTest {

  private fun baseInput(
    mode: CameraMode = CameraMode.VIDEO,
    requestedEisMode: EisMode = EisMode.AUTO,
    motionLevel: MotionLevel = MotionLevel.MODERATE,
    isRecordingLocked: Boolean = false,
    previousPlan: com.example.camera.StabilizationPlan? = null,
    requestedResolution: VideoResolutionOption = VideoResolutionOption.FHD_1080P,
    requestedFps: Int = 30,
    videoPriority: VideoPriority = VideoPriority.STABILIZATION,
    hasGyroSensor: Boolean = true,
    softwareStabEnabled: Boolean = true,
    supportsEis: Boolean = true,
    supportsPreviewStabilization: Boolean = true,
    supportsVideoStabilizationApi: Boolean = true,
    supportsOis: Boolean = true,
    supports4k30: Boolean = true,
    supports4k60: Boolean = false,
    supports1080p60: Boolean = true,
    availableVideoQualities: List<Quality> = emptyList(),
    usingLutEffect: Boolean = false,
    useHevc: Boolean = false,
  ) = StabilizationInput(
    mode = mode,
    requestedEisMode = requestedEisMode,
    motionLevel = motionLevel,
    isRecordingLocked = isRecordingLocked,
    previousPlan = previousPlan,
    requestedResolution = requestedResolution,
    requestedFps = requestedFps,
    videoPriority = videoPriority,
    isLowLight = false,
    hasGyroSensor = hasGyroSensor,
    softwareStabEnabled = softwareStabEnabled,
    supportsEis = supportsEis,
    supportsPreviewStabilization = supportsPreviewStabilization,
    supportsVideoStabilizationApi = supportsVideoStabilizationApi,
    supportsOis = supportsOis,
    supports4k30 = supports4k30,
    supports4k60 = supports4k60,
    supports1080p60 = supports1080p60,
    availableVideoQualities = availableVideoQualities,
    usingLutEffect = usingLutEffect,
    useHevc = useHevc,
  )

  @Test
  fun stillModes_disableEisCropAndKeepOnlyOis() {
    for (stillMode in listOf(CameraMode.FOTO, CameraMode.POTRET, CameraMode.PANO)) {
      val plan = StabilizationPlanner.plan(
        baseInput(mode = stillMode, motionLevel = MotionLevel.WALKING),
      )
      assertEquals(StabilizationKind.OIS_ONLY, plan.kind)
      assertFalse(plan.usePreviewStabilization)
      assertFalse(plan.useVideoStabilization)
      assertTrue(plan.useOis)
      assertFalse(plan.useSoftwareGyroCrop)
      assertNull(plan.pillLabel)
    }
  }

  @Test
  fun autoMode_stationaryTripod_keepsFullFovWithOisOnly() {
    val plan = StabilizationPlanner.plan(
      baseInput(
        mode = CameraMode.VIDEO,
        requestedEisMode = EisMode.AUTO,
        motionLevel = MotionLevel.STATIONARY,
      ),
    )
    assertEquals(StabilizationKind.OIS_ONLY, plan.kind)
    assertFalse(plan.usePreviewStabilization)
    assertFalse(plan.useVideoStabilization)
    assertTrue(plan.useOis)
    assertEquals("Stabil Otomatis (OIS)", plan.pillLabel)
  }

  @Test
  fun autoMode_walkingMotion_enablesCameraXPreviewAndVideoStabilization() {
    val plan = StabilizationPlanner.plan(
      baseInput(
        mode = CameraMode.VIDEO,
        requestedEisMode = EisMode.AUTO,
        motionLevel = MotionLevel.WALKING,
      ),
    )
    assertEquals(StabilizationKind.EIS_AND_OIS, plan.kind)
    assertTrue(plan.usePreviewStabilization)
    assertTrue(plan.useVideoStabilization)
    assertTrue(plan.useOis)
    assertEquals("Stabil Otomatis", plan.pillLabel)
  }

  @Test
  fun conflict4k60_stabilizationPriorityStepsDownTo4k30WithNotice() {
    val plan = StabilizationPlanner.plan(
      baseInput(
        requestedResolution = VideoResolutionOption.UHD_4K,
        requestedFps = 60,
        videoPriority = VideoPriority.STABILIZATION,
        supports4k30 = true,
        supports4k60 = false,
      ),
    )
    assertEquals(StabilizationKind.EIS_AND_OIS, plan.kind)
    assertEquals(VideoResolutionOption.UHD_4K, plan.resolvedResolution)
    assertEquals(30, plan.resolvedFps)
    assertTrue(plan.useVideoStabilization)
    assertEquals("Stabil aktif, 4K 30 fps", plan.switchNotice)
  }

  @Test
  fun conflict4k60_resolutionPriorityDisablesEisAndKeepsHigherResolutionPreference() {
    val plan = StabilizationPlanner.plan(
      baseInput(
        requestedResolution = VideoResolutionOption.UHD_4K,
        requestedFps = 60,
        videoPriority = VideoPriority.RESOLUTION,
        supports4k30 = true,
        supports4k60 = false,
      ),
    )
    assertEquals(StabilizationKind.OIS_ONLY, plan.kind)
    assertFalse(plan.useVideoStabilization)
    assertTrue(plan.useOis)
    assertEquals("Prioritas resolusi: EIS nonaktif di 4K 60", plan.switchNotice)
  }

  @Test
  fun recordingLocked_preservesActivePlanMidRecording() {
    val activePlan = StabilizationPlanner.plan(
      baseInput(
        requestedEisMode = EisMode.AUTO,
        motionLevel = MotionLevel.WALKING,
      ),
    )
    val lockedResult = StabilizationPlanner.plan(
      baseInput(
        requestedEisMode = EisMode.AUTO,
        motionLevel = MotionLevel.STATIONARY,
        isRecordingLocked = true,
        previousPlan = activePlan,
      ),
    )
    assertEquals(activePlan, lockedResult)
  }

  @Test
  fun fallbackWhenNoHardwareEisAndNoOis_usesSoftwareGyroIfSupportedAndNoLut() {
    val swPlan = StabilizationPlanner.plan(
      baseInput(
        supportsEis = false,
        supportsPreviewStabilization = false,
        supportsVideoStabilizationApi = false,
        supportsOis = false,
        hasGyroSensor = true,
        softwareStabEnabled = true,
        usingLutEffect = false,
      ),
    )
    assertEquals(StabilizationKind.SOFTWARE_GYRO, swPlan.kind)
    assertTrue(swPlan.useSoftwareGyroCrop)
    assertEquals("Stabil (SW)", swPlan.pillLabel)
    assertTrue(swPlan.statusReason?.contains("7.5%") == true)

    val nonePlanWhenLutActive = StabilizationPlanner.plan(
      baseInput(
        supportsEis = false,
        supportsPreviewStabilization = false,
        supportsVideoStabilizationApi = false,
        supportsOis = false,
        hasGyroSensor = true,
        softwareStabEnabled = true,
        usingLutEffect = true,
      ),
    )
    assertEquals(StabilizationKind.NONE, nonePlanWhenLutActive.kind)
    assertFalse(nonePlanWhenLutActive.useSoftwareGyroCrop)
  }

  @Test
  fun autoResolution_prefers4kWhenSupportedOtherwise1080p() {
    val uhdAutoPlan = StabilizationPlanner.plan(
      baseInput(
        requestedResolution = VideoResolutionOption.AUTO,
        requestedFps = 30,
        supports4k30 = true,
      ),
    )
    assertEquals(VideoResolutionOption.UHD_4K, uhdAutoPlan.resolvedResolution)
    assertEquals(30, uhdAutoPlan.resolvedFps)

    val fhdFallbackPlan = StabilizationPlanner.plan(
      baseInput(
        requestedResolution = VideoResolutionOption.AUTO,
        requestedFps = 30,
        supports4k30 = false,
        supports4k60 = false,
      ),
    )
    assertEquals(VideoResolutionOption.FHD_1080P, fhdFallbackPlan.resolvedResolution)
    assertEquals(30, fhdFallbackPlan.resolvedFps)
  }

  @Test
  fun recommendVideoBitrate_scalesForResolutionFpsAndHevc() {
    val avc1080p30 = StabilizationPlanner.recommendVideoBitrate(VideoResolutionOption.FHD_1080P, 30, useHevc = false)
    val hevc1080p30 = StabilizationPlanner.recommendVideoBitrate(VideoResolutionOption.FHD_1080P, 30, useHevc = true)
    val avc4k30 = StabilizationPlanner.recommendVideoBitrate(VideoResolutionOption.UHD_4K, 30, useHevc = false)
    val avc4k60 = StabilizationPlanner.recommendVideoBitrate(VideoResolutionOption.UHD_4K, 60, useHevc = false)

    assertEquals(22_000_000, avc1080p30)
    assertTrue(hevc1080p30 in 16_000_000..17_000_000)
    assertEquals(62_000_000, avc4k30)
    assertEquals(92_000_000, avc4k60)
  }
}
