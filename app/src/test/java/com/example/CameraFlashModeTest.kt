package com.example

import androidx.camera.core.ImageCapture
import com.example.camera.CameraController
import com.example.settings.FlashModeOption
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraFlashModeTest {

  @Test
  fun resolveCameraXFlashMode_backCameraWithFlashUnit_mapsAllModes() {
    assertEquals(
      ImageCapture.FLASH_MODE_AUTO,
      CameraController.resolveCameraXFlashMode(FlashModeOption.AUTO, hasFlashUnit = true),
    )
    assertEquals(
      ImageCapture.FLASH_MODE_ON,
      CameraController.resolveCameraXFlashMode(FlashModeOption.ON, hasFlashUnit = true),
    )
    assertEquals(
      ImageCapture.FLASH_MODE_OFF,
      CameraController.resolveCameraXFlashMode(FlashModeOption.OFF, hasFlashUnit = true),
    )
  }

  @Test
  fun resolveCameraXFlashMode_frontCameraWithoutFlashUnit_usesScreenFlashWhenOn() {
    assertEquals(
      ImageCapture.FLASH_MODE_SCREEN,
      CameraController.resolveCameraXFlashMode(
        option = FlashModeOption.ON,
        hasFlashUnit = false,
        hasScreenFlash = true,
      ),
    )
    assertEquals(
      ImageCapture.FLASH_MODE_OFF,
      CameraController.resolveCameraXFlashMode(
        option = FlashModeOption.AUTO,
        hasFlashUnit = false,
        hasScreenFlash = true,
      ),
    )
    assertEquals(
      ImageCapture.FLASH_MODE_OFF,
      CameraController.resolveCameraXFlashMode(
        option = FlashModeOption.OFF,
        hasFlashUnit = false,
        hasScreenFlash = true,
      ),
    )
  }
}
