package com.example.guard

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Offscreen EGL14 + SurfaceTexture video frame grabber so ExoPlayer can decode RTSP frames
 * inside AiGuardForegroundService and provide Bitmap snapshots for AI analysis.
 */
class EglFrameGrabber(
    private val width: Int = 640,
    private val height: Int = 360
) {
    private val glThread = HandlerThread("AiGuardFrameGrabber").apply { start() }
    private val glHandler = Handler(glThread.looper)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var oesTextureId = 0
    private var programId = 0
    private var uStMatrixHandle = 0
    private var aPositionHandle = 0
    private var aTexCoordHandle = 0

    private var surfaceTexture: SurfaceTexture? = null
    private var outputSurface: Surface? = null
    private val frameAvailable = AtomicBoolean(false)
    private val stMatrix = FloatArray(16)
    private val pixelBuffer: ByteBuffer = ByteBuffer.allocateDirect(width * height * 4)
        .order(ByteOrder.nativeOrder())

    private val vertexCoords = floatArrayOf(
        -1f, -1f, 0f, 0f,
         1f, -1f, 1f, 0f,
        -1f,  1f, 0f, 1f,
         1f,  1f, 1f, 1f
    )
    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(vertexCoords.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .put(vertexCoords)
        .apply { position(0) }

    fun getOrCreateSurface(): Surface {
        outputSurface?.let { return it }
        val latch = CountDownLatch(1)
        var createdSurface: Surface? = null
        glHandler.post {
            initEgl()
            initGlShader()
            val st = SurfaceTexture(oesTextureId).apply {
                setDefaultBufferSize(width, height)
                setOnFrameAvailableListener({
                    frameAvailable.set(true)
                }, glHandler)
            }
            surfaceTexture = st
            createdSurface = Surface(st)
            outputSurface = createdSurface
            latch.countDown()
        }
        latch.await(3, TimeUnit.SECONDS)
        return createdSurface ?: error("Failed to initialize offscreen EGL Surface.")
    }

    fun grabLatestBitmap(): Bitmap? {
        if (!frameAvailable.getAndSet(false)) return null
        val latch = CountDownLatch(1)
        var bitmap: Bitmap? = null
        glHandler.post {
            val st = surfaceTexture ?: run {
                latch.countDown()
                return@post
            }
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)

            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(programId)

            vertexBuffer.position(0)
            GLES20.glVertexAttribPointer(aPositionHandle, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)
            GLES20.glEnableVertexAttribArray(aPositionHandle)

            vertexBuffer.position(2)
            GLES20.glVertexAttribPointer(aTexCoordHandle, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)
            GLES20.glEnableVertexAttribArray(aTexCoordHandle)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
            GLES20.glUniformMatrix4fv(uStMatrixHandle, 1, false, stMatrix, 0)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            pixelBuffer.rewind()
            GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixelBuffer)

            val rawBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            pixelBuffer.rewind()
            rawBmp.copyPixelsFromBuffer(pixelBuffer)

            // Flip vertically because glReadPixels is bottom-up
            val matrix = android.graphics.Matrix().apply { postScale(1f, -1f, width / 2f, height / 2f) }
            bitmap = Bitmap.createBitmap(rawBmp, 0, 0, width, height, matrix, false)
            rawBmp.recycle()

            latch.countDown()
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
        return bitmap
    }

    fun release() {
        val latch = CountDownLatch(1)
        glHandler.post {
            runCatching { outputSurface?.release() }
            runCatching { surfaceTexture?.release() }
            if (programId != 0) GLES20.glDeleteProgram(programId)
            if (oesTextureId != 0) GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglReleaseThread()
                EGL14.eglTerminate(eglDisplay)
            }
            outputSurface = null
            surfaceTexture = null
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        glThread.quitSafely()
    }

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)

        val surfAttribs = intArrayOf(EGL14.EGL_WIDTH, width, EGL14.EGL_HEIGHT, height, EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, configs[0], surfAttribs, 0)
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
    }

    private fun initGlShader() {
        val vs = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uStMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uStMatrix * aTexCoord).xy;
            }
        """.trimIndent()
        val fs = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """.trimIndent()

        val vsId = compileShader(GLES20.GL_VERTEX_SHADER, vs)
        val fsId = compileShader(GLES20.GL_FRAGMENT_SHADER, fs)
        programId = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, vsId)
            GLES20.glAttachShader(it, fsId)
            GLES20.glLinkProgram(it)
        }
        aPositionHandle = GLES20.glGetAttribLocation(programId, "aPosition")
        aTexCoordHandle = GLES20.glGetAttribLocation(programId, "aTexCoord")
        uStMatrixHandle = GLES20.glGetUniformLocation(programId, "uStMatrix")

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        oesTextureId = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        return shader
    }
}
