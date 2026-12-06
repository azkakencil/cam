package com.example.camera

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fallback stabilisasi video berbasis perangkat lunak ringan (~10% crop + kompensasi gyro)
 * untuk perangkat tanpa hardware EIS maupun OIS. Memiliki FPS watchdog agar tidak memaksa frame drop.
 */
class SoftwareStabProcessor(
  private val motionAnalyzer: MotionAnalyzer,
  private val onPerformanceDrop: () -> Unit = {},
) : SurfaceProcessor {

  private val released = AtomicBoolean(false)
  private val glThread = HandlerThread("SoftCamSwStabGL").apply { start() }
  private val glHandler = Handler(glThread.looper)
  val glExecutor: Executor = Executor { cmd ->
    if (!released.get()) {
      glHandler.post(cmd)
    }
  }

  private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
  private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
  private var eglConfig: EGLConfig? = null
  private var dummyPbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
  private var programId = 0
  private var oesTextureId = 0

  private val outputSurfaces = LinkedHashMap<SurfaceOutput, Surface>()
  private val outputEglSurfaces = LinkedHashMap<SurfaceOutput, EGLSurface>()
  private var inputSurface: Surface? = null
  private var inputSurfaceTexture: SurfaceTexture? = null

  private val stMatrix = FloatArray(16)
  private val mvpMatrix = FloatArray(16)
  private var smoothShiftX = 0f
  private var smoothShiftY = 0f
  private var lowFpsStartMs = 0L
  private var lastFrameMs = 0L
  private var emaFrameDtMs = 33f

  private val vertexCoords = floatArrayOf(
    -1f, -1f, 0f, 0f,
    1f, -1f, 1f, 0f,
    -1f, 1f, 0f, 1f,
    1f, 1f, 1f, 1f,
  )
  private val vertexBuf: FloatBuffer = ByteBuffer
    .allocateDirect(vertexCoords.size * 4)
    .order(ByteOrder.nativeOrder())
    .asFloatBuffer()
    .apply {
      put(vertexCoords)
      position(0)
    }

  fun createCameraEffect(targets: Int): CameraEffect {
    return object : CameraEffect(
      targets,
      glExecutor,
      this,
      { },
    ) {}
  }

  override fun onInputSurface(request: SurfaceRequest) {
    if (released.get()) {
      request.willNotProvideSurface()
      return
    }
    glHandler.post {
      if (released.get()) {
        request.willNotProvideSurface()
        return@post
      }
      if (!ensureEglInitialized()) {
        request.willNotProvideSurface()
        return@post
      }
      val size = request.resolution
      val tex = SurfaceTexture(oesTextureId).apply {
        setDefaultBufferSize(size.width, size.height)
        setOnFrameAvailableListener({ st ->
          if (!released.get()) {
            drawFrame(st)
          }
        }, glHandler)
      }
      val surface = Surface(tex)
      inputSurfaceTexture = tex
      inputSurface = surface
      request.provideSurface(surface, glExecutor) {
        glHandler.post {
          tex.setOnFrameAvailableListener(null)
          runCatching { tex.release() }
          runCatching { surface.release() }
          if (inputSurfaceTexture === tex) inputSurfaceTexture = null
          if (inputSurface === surface) inputSurface = null
        }
      }
    }
  }

  override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
    if (released.get()) {
      surfaceOutput.close()
      return
    }
    glHandler.post {
      if (released.get()) {
        surfaceOutput.close()
        return@post
      }
      if (!ensureEglInitialized()) {
        surfaceOutput.close()
        return@post
      }
      val surface = surfaceOutput.getSurface(glExecutor) {
        glHandler.post {
          outputEglSurfaces.remove(surfaceOutput)?.let { eglSurf ->
            EGL14.eglDestroySurface(eglDisplay, eglSurf)
          }
          outputSurfaces.remove(surfaceOutput)
          surfaceOutput.close()
        }
      }
      outputSurfaces[surfaceOutput] = surface
      val eglSurf = runCatching {
        EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
      }.getOrNull()
      if (eglSurf != null && eglSurf != EGL14.EGL_NO_SURFACE) {
        outputEglSurfaces[surfaceOutput] = eglSurf
      }
    }
  }

  private fun drawFrame(st: SurfaceTexture) {
    if (released.get()) return
    runCatching {
      EGL14.eglMakeCurrent(eglDisplay, dummyPbuffer, dummyPbuffer, eglContext)
      st.updateTexImage()
      st.getTransformMatrix(stMatrix)
    }.onFailure { return }

    val nowMs = System.currentTimeMillis()
    if (lastFrameMs > 0L) {
      val dt = (nowMs - lastFrameMs).toFloat().coerceIn(1f, 250f)
      emaFrameDtMs = emaFrameDtMs * 0.85f + dt * 0.15f
      if (emaFrameDtMs > 46f) { // < ~21.7 fps
        if (lowFpsStartMs == 0L) lowFpsStartMs = nowMs
        else if (nowMs - lowFpsStartMs > 1600L) {
          onPerformanceDrop()
          lowFpsStartMs = Long.MAX_VALUE
        }
      } else {
        lowFpsStartMs = 0L
      }
    }
    lastFrameMs = nowMs

    val (gx, gy) = motionAnalyzer.currentGyroRates()
    val maxMargin = 0.068f
    val targetX = (-gy * 0.022f).coerceIn(-maxMargin, maxMargin)
    val targetY = (gx * 0.022f).coerceIn(-maxMargin, maxMargin)
    smoothShiftX = (smoothShiftX * 0.72f + targetX * 0.28f).coerceIn(-maxMargin, maxMargin)
    smoothShiftY = (smoothShiftY * 0.72f + targetY * 0.28f).coerceIn(-maxMargin, maxMargin)

    val shiftMag = kotlin.math.hypot(smoothShiftX, smoothShiftY)
    val dynamicScale = (1.015f + shiftMag * 0.90f).coerceIn(1.015f, 1.075f)
    val ts = st.timestamp
    for ((outObj, eglSurf) in outputEglSurfaces) {
      val surf = outputSurfaces[outObj] ?: continue
      if (!surf.isValid) continue
      if (!EGL14.eglMakeCurrent(eglDisplay, eglSurf, eglSurf, eglContext)) continue
      GLES20.glViewport(0, 0, outObj.size.width, outObj.size.height)

      Matrix.setIdentityM(mvpMatrix, 0)
      Matrix.translateM(mvpMatrix, 0, smoothShiftX, smoothShiftY, 0f)
      Matrix.scaleM(mvpMatrix, 0, dynamicScale, dynamicScale, 1f)

      outObj.updateTransformMatrix(stMatrix, stMatrix)
      GLES20.glUseProgram(programId)

      val aPos = GLES20.glGetAttribLocation(programId, "aPosition")
      val aTex = GLES20.glGetAttribLocation(programId, "aTexCoord")
      vertexBuf.position(0)
      GLES20.glEnableVertexAttribArray(aPos)
      GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, vertexBuf)
      vertexBuf.position(2)
      GLES20.glEnableVertexAttribArray(aTex)
      GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, vertexBuf)

      GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(programId, "uMvpMatrix"), 1, false, mvpMatrix, 0)
      GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(programId, "uTexMatrix"), 1, false, stMatrix, 0)
      GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
      GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
      GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uTexture"), 0)

      GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
      EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurf, ts)
      EGL14.eglSwapBuffers(eglDisplay, eglSurf)
    }
  }

  private fun ensureEglInitialized(): Boolean {
    if (eglDisplay != EGL14.EGL_NO_DISPLAY && programId != 0) return true
    eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    val ver = IntArray(2)
    if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) return false
    val cfgAttr = intArrayOf(
      EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
      EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
      EGL14.EGL_RED_SIZE, 8,
      EGL14.EGL_GREEN_SIZE, 8,
      EGL14.EGL_BLUE_SIZE, 8,
      EGL14.EGL_ALPHA_SIZE, 8,
      EGL14.EGL_NONE,
    )
    val cfgs = arrayOfNulls<EGLConfig>(1)
    val num = IntArray(1)
    if (!EGL14.eglChooseConfig(eglDisplay, cfgAttr, 0, cfgs, 0, 1, num, 0) || num[0] <= 0) return false
    eglConfig = cfgs[0]
    eglContext = EGL14.eglCreateContext(
      eglDisplay,
      eglConfig,
      EGL14.EGL_NO_CONTEXT,
      intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
      0,
    )
    dummyPbuffer = EGL14.eglCreatePbufferSurface(
      eglDisplay,
      eglConfig,
      intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
      0,
    )
    if (!EGL14.eglMakeCurrent(eglDisplay, dummyPbuffer, dummyPbuffer, eglContext)) return false

    val texArr = IntArray(1)
    GLES20.glGenTextures(1, texArr, 0)
    oesTextureId = texArr[0]
    GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

    val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
    val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
    programId = GLES20.glCreateProgram().also { prog ->
      GLES20.glAttachShader(prog, vs)
      GLES20.glAttachShader(prog, fs)
      GLES20.glLinkProgram(prog)
    }
    return programId != 0
  }

  private fun compileShader(type: Int, src: String): Int {
    val shader = GLES20.glCreateShader(type)
    GLES20.glShaderSource(shader, src)
    GLES20.glCompileShader(shader)
    return shader
  }

  fun release() {
    if (!released.compareAndSet(false, true)) return
    glHandler.post {
      outputEglSurfaces.values.forEach { runCatching { EGL14.eglDestroySurface(eglDisplay, it) } }
      outputEglSurfaces.clear()
      outputSurfaces.keys.forEach { runCatching { it.close() } }
      outputSurfaces.clear()
      inputSurfaceTexture?.let { runCatching { it.release() } }
      inputSurface?.let { runCatching { it.release() } }
      if (dummyPbuffer != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(eglDisplay, dummyPbuffer) }
      if (eglContext != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
      if (eglDisplay != EGL14.EGL_NO_DISPLAY) runCatching { EGL14.eglTerminate(eglDisplay) }
      glThread.quitSafely()
    }
  }

  companion object {
    private const val VERTEX_SHADER = """
      attribute vec4 aPosition;
      attribute vec4 aTexCoord;
      uniform mat4 uMvpMatrix;
      uniform mat4 uTexMatrix;
      varying vec2 vTexCoord;
      void main() {
        gl_Position = uMvpMatrix * aPosition;
        vTexCoord = (uTexMatrix * aTexCoord).xy;
      }
    """
    private const val FRAGMENT_SHADER = """
      #extension GL_OES_EGL_image_external : require
      precision mediump float;
      varying vec2 vTexCoord;
      uniform samplerExternalOES uTexture;
      void main() {
        gl_FragColor = texture2D(uTexture, vTexCoord);
      }
    """
  }
}
