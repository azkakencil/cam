package com.example.lut

import android.opengl.GLES20
import android.opengl.GLES30

/**
 * Manages the active GPU LUT texture on the OpenGL ES thread.
 * Caches the uploaded texture so frames reuse it without re-uploading until LUT changes.
 */
class LutTexture {
  var textureId: Int = 0
    private set
  var is3D: Boolean = false
    private set
  var gridSize: Int = 0
    private set
  var uploadedLutId: String = ""
    private set

  fun ensureUploaded(lutData: LutData?, useGles3: Boolean): Boolean {
    if (lutData == null) {
      if (textureId != 0) {
        release()
      }
      uploadedLutId = ""
      gridSize = 0
      return false
    }

    if (textureId != 0 &&
      uploadedLutId == lutData.id &&
      gridSize == lutData.gridSize &&
      is3D == useGles3
    ) {
      return true
    }

    if (textureId != 0 && is3D != useGles3) {
      release()
    }

    if (textureId == 0) {
      val ids = IntArray(1)
      GLES20.glGenTextures(1, ids, 0)
      textureId = ids[0]
      if (textureId == 0) return false
    }

    is3D = useGles3
    gridSize = lutData.gridSize
    uploadedLutId = lutData.id

    GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)

    if (useGles3) {
      val n = lutData.gridSize
      val buffer = lutData.toRgba8888Buffer()
      GLES20.glBindTexture(GLES30.GL_TEXTURE_3D, textureId)
      GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
      GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
      GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
      GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
      GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES20.GL_CLAMP_TO_EDGE)
      GLES30.glTexImage3D(
        GLES30.GL_TEXTURE_3D,
        0,
        GLES30.GL_RGBA8,
        n,
        n,
        n,
        0,
        GLES20.GL_RGBA,
        GLES20.GL_UNSIGNED_BYTE,
        buffer,
      )
      GLES20.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
    } else {
      val n = lutData.gridSize
      val buffer = lutData.to2DStripRgbaBuffer()
      GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
      GLES20.glTexImage2D(
        GLES20.GL_TEXTURE_2D,
        0,
        GLES20.GL_RGBA,
        n * n,
        n,
        0,
        GLES20.GL_RGBA,
        GLES20.GL_UNSIGNED_BYTE,
        buffer,
      )
      GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    return true
  }

  fun release() {
    if (textureId != 0) {
      val ids = intArrayOf(textureId)
      GLES20.glDeleteTextures(1, ids, 0)
      textureId = 0
    }
    uploadedLutId = ""
    gridSize = 0
  }
}
