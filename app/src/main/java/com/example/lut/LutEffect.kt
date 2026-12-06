package com.example.lut

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.annotation.RequiresApi
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * CameraX [SurfaceProcessor] + [CameraEffect] implementing real-time WYSIWYG 3D LUT color grading
 * across PREVIEW | VIDEO_CAPTURE | IMAGE_CAPTURE in OpenGL ES 3.0 (GL_TEXTURE_3D trilinear)
 * with automatic OpenGL ES 2.0 (2D strip trilinear) fallback.
 */
class LutSurfaceProcessor(
  private val onPipelineError: (Throwable) -> Unit = {},
) : SurfaceProcessor {

  private val glThread = HandlerThread("SoftCamLutGL").apply { start() }
  private val glHandler = Handler(glThread.looper)
  val glExecutor: Executor = Executor { command ->
    if (Thread.currentThread() === glThread) {
      command.run()
    } else {
      glHandler.post(command)
    }
  }

  private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
  private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
  private var eglConfig: EGLConfig? = null
  private var pbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE
  private var isGles3: Boolean = false
  private var glReady: Boolean = false
  private var released: Boolean = false

  private var programId: Int = 0
  private var aPosLoc: Int = -1
  private var aTexLoc: Int = -1
  private var uTexMatrixLoc: Int = -1
  private var uCameraTexLoc: Int = -1
  private var uLutTexLoc: Int = -1
  private var uLutEnabledLoc: Int = -1
  private var uIntensityLoc: Int = -1
  private var uGridSizeLoc: Int = -1

  private var cameraTexId: Int = 0
  private var activeSurfaceTexture: SurfaceTexture? = null
  private var activeInputSurface: Surface? = null
  private val outputSurfaces = LinkedHashMap<SurfaceOutput, OutputTarget>()
  private val lutTexture = LutTexture()

  private val texMatrix = FloatArray(16)
  private val outputMatrix = FloatArray(16)

  private val quadBuffer: FloatBuffer = ByteBuffer.allocateDirect(QUAD_COORDS.size * 4)
    .order(ByteOrder.nativeOrder())
    .asFloatBuffer()
    .apply {
      put(QUAD_COORDS)
      position(0)
    }

  @Volatile
  private var desiredLutData: LutData? = null

  @Volatile
  private var desiredIntensity: Float = 1.0f

  @Volatile
  private var desiredCompareOriginal: Boolean = false

  @Volatile
  private var pipelineHealthy: Boolean = true

  private data class OutputTarget(
    val surfaceOutput: SurfaceOutput,
    val surface: Surface,
    val eglSurface: EGLSurface,
  )

  init {
    val latch = CountDownLatch(1)
    glExecutor.execute {
      try {
        initEglAndShaders()
      } catch (t: Throwable) {
        pipelineHealthy = false
        onPipelineError(t)
      } finally {
        latch.countDown()
      }
    }
    latch.await(2, TimeUnit.SECONDS)
  }

  val isAvailable: Boolean
    get() = glReady && pipelineHealthy && !released

  val supportsHardware3DLut: Boolean
    get() = isGles3

  fun createCameraEffect(
    targets: Int = CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE or CameraEffect.IMAGE_CAPTURE,
  ): CameraEffect {
    return LutCameraEffect(targets, glExecutor, this) { throwable ->
      pipelineHealthy = false
      onPipelineError(throwable)
    }
  }

  private class LutCameraEffect(
    targets: Int,
    executor: Executor,
    processor: SurfaceProcessor,
    onError: androidx.core.util.Consumer<Throwable>,
  ) : CameraEffect(targets, executor, processor, onError)

  fun updateLutState(
    lutData: LutData?,
    intensityPercent: Int,
    compareOriginal: Boolean,
  ) {
    desiredLutData = lutData
    desiredIntensity = (intensityPercent.coerceIn(0, 100)) / 100f
    desiredCompareOriginal = compareOriginal
    if (!released && glReady) {
      glExecutor.execute {
        if (!released && glReady) {
          makeCurrentPbuffer()
          val activeLut = if (desiredCompareOriginal) null else desiredLutData
          lutTexture.ensureUploaded(activeLut, isGles3)
        }
      }
    }
  }

  override fun onInputSurface(request: SurfaceRequest) {
    if (released || !glReady) {
      request.willNotProvideSurface()
      return
    }
    try {
      makeCurrentPbuffer()
      activeSurfaceTexture?.release()
      activeInputSurface?.release()

      if (cameraTexId == 0) {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        cameraTexId = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
      }

      val st = SurfaceTexture(cameraTexId).apply {
        setDefaultBufferSize(request.resolution.width, request.resolution.height)
        setOnFrameAvailableListener({ renderAvailableFrame(it) }, glHandler)
      }
      val surface = Surface(st)
      activeSurfaceTexture = st
      activeInputSurface = surface

      request.provideSurface(surface, glExecutor) {
        st.setOnFrameAvailableListener(null)
        st.release()
        surface.release()
        if (activeSurfaceTexture === st) activeSurfaceTexture = null
        if (activeInputSurface === surface) activeInputSurface = null
      }
    } catch (t: Throwable) {
      pipelineHealthy = false
      request.willNotProvideSurface()
      onPipelineError(t)
    }
  }

  override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
    if (released || !glReady) {
      surfaceOutput.close()
      return
    }
    try {
      val surface = surfaceOutput.getSurface(glExecutor) {
        removeOutputSurface(surfaceOutput)
      }
      val cfg = eglConfig ?: run {
        surfaceOutput.close()
        return
      }
      val winSurface = EGL14.eglCreateWindowSurface(
        eglDisplay,
        cfg,
        surface,
        intArrayOf(EGL14.EGL_NONE),
        0,
      )
      if (winSurface == null || winSurface == EGL14.EGL_NO_SURFACE) {
        surfaceOutput.close()
        return
      }
      outputSurfaces[surfaceOutput] = OutputTarget(surfaceOutput, surface, winSurface)
    } catch (t: Throwable) {
      surfaceOutput.close()
      onPipelineError(t)
    }
  }

  private fun removeOutputSurface(surfaceOutput: SurfaceOutput) {
    val target = outputSurfaces.remove(surfaceOutput) ?: return
    makeCurrentPbuffer()
    if (target.eglSurface != EGL14.EGL_NO_SURFACE) {
      runCatching { EGL14.eglDestroySurface(eglDisplay, target.eglSurface) }
    }
    runCatching { target.surfaceOutput.close() }
  }

  private fun renderAvailableFrame(st: SurfaceTexture) {
    if (released || !glReady || st !== activeSurfaceTexture) return
    try {
      makeCurrentPbuffer()
      st.updateTexImage()
      st.getTransformMatrix(texMatrix)
      val timestampNs = st.timestamp

      if (outputSurfaces.isEmpty()) return

      val activeLut = if (desiredCompareOriginal) null else desiredLutData
      val hasLut = lutTexture.ensureUploaded(activeLut, isGles3) && desiredIntensity > 0.001f

      val deadOutputs = mutableListOf<SurfaceOutput>()
      for (target in outputSurfaces.values.toList()) {
        if (released) break
        if (!target.surface.isValid || target.eglSurface == EGL14.EGL_NO_SURFACE) {
          deadOutputs += target.surfaceOutput
          continue
        }
        if (!EGL14.eglMakeCurrent(eglDisplay, target.eglSurface, target.eglSurface, eglContext)) {
          val err = EGL14.eglGetError()
          if (err == EGL14.EGL_BAD_SURFACE || !target.surface.isValid) {
            deadOutputs += target.surfaceOutput
          }
          continue
        }
        target.surfaceOutput.updateTransformMatrix(outputMatrix, texMatrix)
        val outSize = target.surfaceOutput.size
        GLES20.glViewport(0, 0, outSize.width, outSize.height)
        drawQuad(outputMatrix, hasLut, lutTexture.gridSize)
        if (timestampNs > 0L) {
          EGLExt.eglPresentationTimeANDROID(eglDisplay, target.eglSurface, timestampNs)
        }
        val swapped = EGL14.eglSwapBuffers(eglDisplay, target.eglSurface)
        if (!swapped) {
          val swapErr = EGL14.eglGetError()
          if (swapErr == EGL14.EGL_BAD_SURFACE || swapErr == EGL14.EGL_BAD_NATIVE_WINDOW || !target.surface.isValid) {
            deadOutputs += target.surfaceOutput
          }
        }
      }
      deadOutputs.forEach { removeOutputSurface(it) }
    } catch (t: Throwable) {
      if (!released) {
        pipelineHealthy = false
        onPipelineError(t)
      }
    } finally {
      if (!released && glReady) {
        runCatching { makeCurrentPbuffer() }
      }
    }
  }

  private fun drawQuad(matrix: FloatArray, hasLut: Boolean, gridSize: Int) {
    GLES20.glUseProgram(programId)

    quadBuffer.position(0)
    GLES20.glEnableVertexAttribArray(aPosLoc)
    GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)

    quadBuffer.position(2)
    GLES20.glEnableVertexAttribArray(aTexLoc)
    GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)

    GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, matrix, 0)

    GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexId)
    GLES20.glUniform1i(uCameraTexLoc, 0)

    if (hasLut && lutTexture.textureId != 0 && gridSize >= 2) {
      GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
      val texTarget = if (isGles3) GLES30.GL_TEXTURE_3D else GLES20.GL_TEXTURE_2D
      GLES20.glBindTexture(texTarget, lutTexture.textureId)
      GLES20.glUniform1i(uLutTexLoc, 1)
      GLES20.glUniform1f(uLutEnabledLoc, 1f)
      GLES20.glUniform1f(uIntensityLoc, desiredIntensity)
      GLES20.glUniform1f(uGridSizeLoc, gridSize.toFloat())
    } else {
      GLES20.glUniform1f(uLutEnabledLoc, 0f)
      GLES20.glUniform1f(uIntensityLoc, 0f)
      GLES20.glUniform1f(uGridSizeLoc, 33f)
    }

    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

    GLES20.glDisableVertexAttribArray(aPosLoc)
    GLES20.glDisableVertexAttribArray(aTexLoc)
  }

  private fun initEglAndShaders() {
    eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    require(eglDisplay != EGL14.EGL_NO_DISPLAY) { "EGL display unavailable" }

    val version = IntArray(2)
    require(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "EGL init failed" }

    var initialized = false
    val (cfg3, ctx3) = tryCreateContext(renderableType = EGLExt.EGL_OPENGL_ES3_BIT_KHR, clientVersion = 3)
    if (cfg3 != null && ctx3 != null && ctx3 != EGL14.EGL_NO_CONTEXT) {
      val es3Attempt = runCatching {
        setupContextAndProgram(cfg3, ctx3, VERTEX_SHADER_300, FRAGMENT_SHADER_300)
      }
      if (es3Attempt.isSuccess) {
        isGles3 = true
        initialized = true
      } else {
        cleanupPartialContext()
      }
    }

    if (!initialized) {
      val (cfg2, ctx2) = tryCreateContext(renderableType = EGL14.EGL_OPENGL_ES2_BIT, clientVersion = 2)
      require(cfg2 != null && ctx2 != null && ctx2 != EGL14.EGL_NO_CONTEXT) {
        "OpenGL ES 2/3 context creation failed"
      }
      setupContextAndProgram(cfg2, ctx2, VERTEX_SHADER_100, FRAGMENT_SHADER_100)
      isGles3 = false
    }

    aPosLoc = GLES20.glGetAttribLocation(programId, "aPosition")
    aTexLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")
    uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
    uCameraTexLoc = GLES20.glGetUniformLocation(programId, "uCameraTex")
    uLutTexLoc = GLES20.glGetUniformLocation(programId, "uLutTex")
    uLutEnabledLoc = GLES20.glGetUniformLocation(programId, "uLutEnabled")
    uIntensityLoc = GLES20.glGetUniformLocation(programId, "uIntensity")
    uGridSizeLoc = GLES20.glGetUniformLocation(programId, "uGridSize")

    glReady = true
  }

  private fun setupContextAndProgram(
    cfg: EGLConfig,
    ctx: EGLContext,
    vsSrc: String,
    fsSrc: String,
  ) {
    eglConfig = cfg
    eglContext = ctx
    pbufferSurface = EGL14.eglCreatePbufferSurface(
      eglDisplay,
      cfg,
      intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
      0,
    )
    require(pbufferSurface != EGL14.EGL_NO_SURFACE) { "Pbuffer surface creation failed" }
    makeCurrentPbuffer()
    programId = compileProgram(vsSrc, fsSrc)
  }

  private fun cleanupPartialContext() {
    runCatching {
      if (programId != 0) {
        GLES20.glDeleteProgram(programId)
        programId = 0
      }
      if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
        EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (pbufferSurface != EGL14.EGL_NO_SURFACE) {
          EGL14.eglDestroySurface(eglDisplay, pbufferSurface)
          pbufferSurface = EGL14.EGL_NO_SURFACE
        }
        if (eglContext != EGL14.EGL_NO_CONTEXT) {
          EGL14.eglDestroyContext(eglDisplay, eglContext)
          eglContext = EGL14.EGL_NO_CONTEXT
        }
      }
      eglConfig = null
    }
  }

  private fun tryCreateContext(renderableType: Int, clientVersion: Int): Pair<EGLConfig?, EGLContext?> {
    val recordableConfigs = intArrayOf(
      EGL14.EGL_RED_SIZE, 8,
      EGL14.EGL_GREEN_SIZE, 8,
      EGL14.EGL_BLUE_SIZE, 8,
      EGL14.EGL_ALPHA_SIZE, 8,
      EGL14.EGL_RENDERABLE_TYPE, renderableType,
      EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
      0x3142, 1, // EGL_RECORDABLE_ANDROID
      EGL14.EGL_NONE,
    )
    val baseConfigs = intArrayOf(
      EGL14.EGL_RED_SIZE, 8,
      EGL14.EGL_GREEN_SIZE, 8,
      EGL14.EGL_BLUE_SIZE, 8,
      EGL14.EGL_ALPHA_SIZE, 8,
      EGL14.EGL_RENDERABLE_TYPE, renderableType,
      EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
      EGL14.EGL_NONE,
    )
    val chosen = chooseConfig(recordableConfigs) ?: chooseConfig(baseConfigs) ?: return null to null
    val ctxAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, clientVersion, EGL14.EGL_NONE)
    val ctx = EGL14.eglCreateContext(eglDisplay, chosen, EGL14.EGL_NO_CONTEXT, ctxAttrs, 0)
    return if (ctx != null && ctx != EGL14.EGL_NO_CONTEXT && EGL14.eglGetError() == EGL14.EGL_SUCCESS) {
      chosen to ctx
    } else {
      null to null
    }
  }

  private fun chooseConfig(attrs: IntArray): EGLConfig? {
    val configs = arrayOfNulls<EGLConfig>(1)
    val numConfigs = IntArray(1)
    return if (EGL14.eglChooseConfig(eglDisplay, attrs, 0, configs, 0, 1, numConfigs, 0) &&
      numConfigs[0] > 0 && configs[0] != null
    ) {
      configs[0]
    } else {
      null
    }
  }

  private fun makeCurrentPbuffer() {
    if (eglDisplay != EGL14.EGL_NO_DISPLAY && pbufferSurface != EGL14.EGL_NO_SURFACE && eglContext != EGL14.EGL_NO_CONTEXT) {
      EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
    }
  }

  private fun compileProgram(vsSrc: String, fsSrc: String): Int {
    val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc)
    val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
    val prog = GLES20.glCreateProgram()
    GLES20.glAttachShader(prog, vs)
    GLES20.glAttachShader(prog, fs)
    GLES20.glLinkProgram(prog)
    val linkStatus = IntArray(1)
    GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
    if (linkStatus[0] == 0) {
      val log = GLES20.glGetProgramInfoLog(prog)
      GLES20.glDeleteProgram(prog)
      error("GL program link failed: $log")
    }
    GLES20.glDeleteShader(vs)
    GLES20.glDeleteShader(fs)
    return prog
  }

  private fun compileShader(type: Int, src: String): Int {
    val shader = GLES20.glCreateShader(type)
    GLES20.glShaderSource(shader, src)
    GLES20.glCompileShader(shader)
    val status = IntArray(1)
    GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
    if (status[0] == 0) {
      val log = GLES20.glGetShaderInfoLog(shader)
      GLES20.glDeleteShader(shader)
      error("GL shader compile failed: $log")
    }
    return shader
  }

  fun release() {
    if (released) return
    released = true
    val latch = CountDownLatch(1)
    val onGlThread = Thread.currentThread() === glThread
    glExecutor.execute {
      try {
        runCatching {
          makeCurrentPbuffer()
          activeSurfaceTexture?.setOnFrameAvailableListener(null)
          outputSurfaces.values.toList().forEach { target ->
            if (target.eglSurface != EGL14.EGL_NO_SURFACE) {
              EGL14.eglDestroySurface(eglDisplay, target.eglSurface)
            }
            runCatching { target.surfaceOutput.close() }
          }
          outputSurfaces.clear()
          activeSurfaceTexture?.release()
          activeSurfaceTexture = null
          activeInputSurface?.release()
          activeInputSurface = null
          if (cameraTexId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(cameraTexId), 0)
            cameraTexId = 0
          }
          lutTexture.release()
          if (programId != 0) {
            GLES20.glDeleteProgram(programId)
            programId = 0
          }
          if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (pbufferSurface != EGL14.EGL_NO_SURFACE) {
              EGL14.eglDestroySurface(eglDisplay, pbufferSurface)
              pbufferSurface = EGL14.EGL_NO_SURFACE
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
              EGL14.eglDestroyContext(eglDisplay, eglContext)
              eglContext = EGL14.EGL_NO_CONTEXT
            }
            EGL14.eglTerminate(eglDisplay)
            eglDisplay = EGL14.EGL_NO_DISPLAY
          }
        }
        glThread.quitSafely()
      } finally {
        latch.countDown()
      }
    }
    if (!onGlThread) {
      runCatching { latch.await(250, TimeUnit.MILLISECONDS) }
    }
  }

  companion object {
    private val QUAD_COORDS = floatArrayOf(
      -1f, -1f, 0f, 0f,
      1f, -1f, 1f, 0f,
      -1f, 1f, 0f, 1f,
      1f, 1f, 1f, 1f,
    )

    private const val VERTEX_SHADER_300 = """#version 300 es
      in vec4 aPosition;
      in vec4 aTexCoord;
      uniform mat4 uTexMatrix;
      out vec2 vTexCoord;
      void main() {
        gl_Position = aPosition;
        vTexCoord = (uTexMatrix * vec4(aTexCoord.xy, 0.0, 1.0)).xy;
      }
    """

    private const val FRAGMENT_SHADER_300 = """#version 300 es
      #extension GL_OES_EGL_image_external_essl3 : require
      precision highp float;
      precision highp sampler3D;
      in vec2 vTexCoord;
      uniform samplerExternalOES uCameraTex;
      uniform sampler3D uLutTex;
      uniform float uLutEnabled;
      uniform float uIntensity;
      uniform float uGridSize;
      out vec4 fragColor;

      void main() {
        vec4 base = texture(uCameraTex, vTexCoord);
        if (uLutEnabled > 0.5 && uIntensity > 0.001) {
          vec3 scale = vec3((uGridSize - 1.0) / uGridSize);
          vec3 offset = vec3(0.5 / uGridSize);
          vec3 coord = clamp(base.rgb, 0.0, 1.0) * scale + offset;
          vec3 graded = texture(uLutTex, coord).rgb;
          fragColor = vec4(mix(base.rgb, graded, uIntensity), base.a);
        } else {
          fragColor = base;
        }
      }
    """

    private const val VERTEX_SHADER_100 = """#version 100
      attribute vec4 aPosition;
      attribute vec4 aTexCoord;
      uniform mat4 uTexMatrix;
      varying vec2 vTexCoord;
      void main() {
        gl_Position = aPosition;
        vTexCoord = (uTexMatrix * vec4(aTexCoord.xy, 0.0, 1.0)).xy;
      }
    """

    private const val FRAGMENT_SHADER_100 = """#version 100
      #extension GL_OES_EGL_image_external : require
      precision highp float;
      varying vec2 vTexCoord;
      uniform samplerExternalOES uCameraTex;
      uniform sampler2D uLutTex;
      uniform float uLutEnabled;
      uniform float uIntensity;
      uniform float uGridSize;

      void main() {
        vec4 base = texture2D(uCameraTex, vTexCoord);
        if (uLutEnabled > 0.5 && uIntensity > 0.001) {
          float n = uGridSize;
          vec3 rgb = clamp(base.rgb, 0.0, 1.0);
          float bScaled = rgb.b * (n - 1.0);
          float b0 = floor(bScaled);
          float b1 = min(b0 + 1.0, n - 1.0);
          float fb = bScaled - b0;
          float rx = 0.5 + rgb.r * (n - 1.0);
          float gy = 0.5 + rgb.g * (n - 1.0);
          float invW = 1.0 / (n * n);
          float v = gy / n;
          vec3 c0 = texture2D(uLutTex, vec2((b0 * n + rx) * invW, v)).rgb;
          vec3 c1 = texture2D(uLutTex, vec2((b1 * n + rx) * invW, v)).rgb;
          vec3 graded = mix(c0, c1, fb);
          gl_FragColor = vec4(mix(base.rgb, graded, uIntensity), base.a);
        } else {
          gl_FragColor = base;
        }
      }
    """
  }
}

/**
 * AGSL RuntimeShader fallback (Android 13+, API 33+) for TextureView preview when GLES CameraEffect
 * cannot be attached (e.g., OEM CameraX Extensions mode or unsupported SurfaceProcessor).
 */
object LutAgslPreviewEffect {
  private const val AGSL_LUT_SHADER = """
    uniform shader content;
    uniform shader lutStrip;
    uniform float gridSize;
    uniform float intensity;

    half4 main(float2 fragCoord) {
      half4 base = content.eval(fragCoord);
      float n = max(gridSize, 2.0);
      float3 rgb = clamp(float3(base.rgb), 0.0, 1.0);
      float bScaled = rgb.b * (n - 1.0);
      float b0 = floor(bScaled);
      float b1 = min(b0 + 1.0, n - 1.0);
      float fb = bScaled - b0;
      float rx = 0.5 + rgb.r * (n - 1.0);
      float gy = 0.5 + rgb.g * (n - 1.0);
      half3 c0 = lutStrip.eval(float2(b0 * n + rx, gy)).rgb;
      half3 c1 = lutStrip.eval(float2(b1 * n + rx, gy)).rgb;
      half3 graded = mix(c0, c1, half(fb));
      return half4(mix(base.rgb, graded, half(intensity)), base.a);
    }
  """

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  fun buildStripBitmap(lutData: LutData): Bitmap {
    val n = lutData.gridSize
    val bmp = Bitmap.createBitmap(n * n, n, Bitmap.Config.ARGB_8888)
    bmp.copyPixelsFromBuffer(lutData.to2DStripRgbaBuffer())
    return bmp
  }

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  fun createRenderEffect(
    lutData: LutData,
    stripBitmap: Bitmap,
    intensityPercent: Int,
  ): RenderEffect {
    val shader = RuntimeShader(AGSL_LUT_SHADER)
    val stripShader = BitmapShader(stripBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
      filterMode = BitmapShader.FILTER_MODE_LINEAR
    }
    shader.setInputShader("lutStrip", stripShader)
    shader.setFloatUniform("gridSize", lutData.gridSize.toFloat())
    shader.setFloatUniform("intensity", (intensityPercent.coerceIn(0, 100)) / 100f)
    return RenderEffect.createRuntimeShaderEffect(shader, "content")
  }

  /**
   * GPU-accelerated full-resolution still bitmap LUT grading via API 33+ HardwareRenderer + AGSL.
   * Returns null if image dimensions exceed typical GPU texture limits (> 4096px) or hardware render fails,
   * so caller safely falls back to parallel CPU trilinear LUT processing.
   */
  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  fun applyToBitmapHardware(
    source: Bitmap,
    lutData: LutData,
    intensityPercent: Int,
  ): Bitmap? {
    if (intensityPercent <= 0) return source
    val w = source.width
    val h = source.height
    if (w < 8 || h < 8 || maxOf(w, h) > 4096) return null

    var stripBmp: Bitmap? = null
    var imageReader: ImageReader? = null
    var renderer: HardwareRenderer? = null
    return runCatching {
      stripBmp = buildStripBitmap(lutData)
      val effect = createRenderEffect(lutData, stripBmp!!, intensityPercent)
      imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
      renderer = HardwareRenderer().apply {
        setSurface(imageReader!!.surface)
      }
      val node = RenderNode("SoftCamStillLut").apply {
        setPosition(0, 0, w, h)
        setRenderEffect(effect)
        val canvas = beginRecording()
        canvas.drawBitmap(source, 0f, 0f, null)
        endRecording()
      }
      renderer!!.setContentRoot(node)
      val syncResult = renderer!!.createRenderRequest()
        .setWaitForPresent(true)
        .syncAndDraw()
      if (syncResult != HardwareRenderer.SYNC_OK && syncResult != HardwareRenderer.SYNC_REDRAW_REQUESTED) {
        return@runCatching null
      }
      val image = imageReader!!.acquireLatestImage() ?: return@runCatching null
      try {
        val plane = image.planes.firstOrNull() ?: return@runCatching null
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val rowPadding = rowStride - pixelStride * w
        val cs = source.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
        val target = Bitmap.createBitmap(
          w + rowPadding / pixelStride,
          h,
          Bitmap.Config.ARGB_8888,
          source.hasAlpha(),
          cs,
        )
        plane.buffer.rewind()
        target.copyPixelsFromBuffer(plane.buffer)
        if (target.width != w || target.height != h) {
          val cropped = Bitmap.createBitmap(target, 0, 0, w, h)
          target.recycle()
          cropped
        } else {
          target
        }
      } finally {
        image.close()
      }
    }.also {
      runCatching { renderer?.destroy() }
      runCatching { imageReader?.close() }
      stripBmp?.let { if (!it.isRecycled) it.recycle() }
    }.getOrNull()
  }
}
