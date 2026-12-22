package com.vrhub.proto

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max

/**
 * Renderer OpenGL ES 3.0 side-by-side com máscara SDF e parâmetros em tempo real.
 */
class VRRenderer : GLSurfaceView.Renderer {

    companion object {
        private const val TAG = "VRRenderer"
    }

    @Volatile
    var params: CalibrationParams = CalibrationParams.createDefault()

    @Volatile
    var showFps: Boolean = true

    var onFpsUpdate: ((fps: Int, frameMs: Float) -> Unit)? = null

    @Volatile
    var cinema: CinemaScene? = null
    private var cinemaOn = false
    private var dividerOn = false

    private var program = 0
    private var aPosition = 0
    private var aTexCoord = 0
    private var uMVP = 0
    private var uMaskShape = 0
    private var uCornerRadius = 0
    private var uWindowSize = 0
    private var uTime = 0

    private var vertexBuffer: FloatBuffer? = null
    private var screenWidth = 1
    private var screenHeight = 1

    private val mvpMatrix = FloatArray(16)
    private val projMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)

    private var frameCount = 0
    private var lastFpsTime = 0L
    private var currentFps = 0
    private var currentFrameMs = 0f

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        cinema?.invalidateGl()
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        program = ShaderProgram.createProgram(
            ShaderProgram.VERTEX_SHADER,
            ShaderProgram.FRAGMENT_SHADER
        )
        if (program == 0) {
            Log.e(TAG, "Failed to create shader program")
            return
        }

        aPosition = GLES30.glGetAttribLocation(program, "aPosition")
        aTexCoord = GLES30.glGetAttribLocation(program, "aTexCoord")
        uMVP = GLES30.glGetUniformLocation(program, "uMVP")
        uMaskShape = GLES30.glGetUniformLocation(program, "uMaskShape")
        uCornerRadius = GLES30.glGetUniformLocation(program, "uCornerRadius")
        uWindowSize = GLES30.glGetUniformLocation(program, "uWindowSize")
        uTime = GLES30.glGetUniformLocation(program, "uTime")

        val quad = floatArrayOf(
            -0.5f, -0.5f, 0f, 0f,
             0.5f, -0.5f, 1f, 0f,
            -0.5f,  0.5f, 0f, 1f,
             0.5f,  0.5f, 1f, 1f
        )
        vertexBuffer = ByteBuffer.allocateDirect(quad.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(quad)
        vertexBuffer?.position(0)

        lastFpsTime = SystemClock.elapsedRealtime()
        Log.i(TAG, "Surface created, program=$program")
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        screenWidth = max(1, width)
        screenHeight = max(1, height)
        GLES30.glViewport(0, 0, screenWidth, screenHeight)
        Matrix.orthoM(
            projMatrix, 0,
            -screenWidth / 2f, screenWidth / 2f,
            -screenHeight / 2f, screenHeight / 2f,
            -1f, 1f
        )
        Log.i(TAG, "Surface changed: ${width}x${height}")
    }

    override fun onDrawFrame(gl: GL10?) {
        val frameStart = SystemClock.elapsedRealtimeNanos()
        GLES30.glColorMask(true, true, true, true)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        // Canal alfa fica sempre 1: a superfície nunca fica translúcida sobre o jogo
        GLES30.glColorMask(true, true, true, false)
        if (program == 0) return

        val p = params
        val cin = cinema
        cinemaOn = cin != null && cin.active && cin.beginFrame()
        if (cinemaOn) {
            cin!!.setCommonUniforms(p)
        } else {
            GLES30.glUseProgram(program)
        }

        vertexBuffer?.position(0)
        GLES30.glEnableVertexAttribArray(aPosition)
        GLES30.glVertexAttribPointer(aPosition, 2, GLES30.GL_FLOAT, false, 16, vertexBuffer)

        vertexBuffer?.position(2)
        GLES30.glEnableVertexAttribArray(aTexCoord)
        GLES30.glVertexAttribPointer(aTexCoord, 2, GLES30.GL_FLOAT, false, 16, vertexBuffer)

        if (!cinemaOn) {
            GLES30.glUniform1i(uMaskShape, p.maskShape)
            GLES30.glUniform1f(uCornerRadius, p.cornerRadiusPx)
            GLES30.glUniform1f(uTime, SystemClock.elapsedRealtime() / 1000f)
        }

        val effectiveSep = p.separationPx.coerceAtLeast(0f)
        val halfEffSep = effectiveSep / 2f
        val leftCenterX = -halfEffSep
        val rightCenterX = halfEffSep
        val centerY = p.verticalOffsetPx

        val leftW = p.windowWidthPx * p.scale * p.scaleLeft
        val leftH = p.windowHeightPx * p.scale * p.scaleLeft
        val rightW = p.windowWidthPx * p.scale * p.scaleRight
        val rightH = p.windowHeightPx * p.scale * p.scaleRight

        dividerOn = true
        if (dividerOn) GLES30.glEnable(GLES30.GL_SCISSOR_TEST)

        if (p.drawLeftFirst) {
            drawEye(leftCenterX, centerY, leftW, leftH, -1f)
            drawEye(rightCenterX, centerY, rightW, rightH, 1f)
        } else {
            drawEye(rightCenterX, centerY, rightW, rightH, 1f)
            drawEye(leftCenterX, centerY, leftW, leftH, -1f)
        }

        if (dividerOn) GLES30.glDisable(GLES30.GL_SCISSOR_TEST)

        GLES30.glDisableVertexAttribArray(aPosition)
        GLES30.glDisableVertexAttribArray(aTexCoord)
        updateFps(frameStart)
    }

    private fun drawEye(cx: Float, cy: Float, width: Float, height: Float, eyeSign: Float) {
        if (dividerOn) {
            // Linha central inviolável: cada olho só desenha na sua metade física da tela
            val half = screenWidth / 2
            if (eyeSign < 0f) {
                GLES30.glScissor(0, 0, half, screenHeight)
            } else {
                GLES30.glScissor(half, 0, screenWidth - half, screenHeight)
            }
        }
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, cx, cy, 0f)
        Matrix.scaleM(modelMatrix, 0, width, height, 1f)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, modelMatrix, 0)
        if (cinemaOn) {
            cinema?.setEyeUniforms(eyeSign, mvpMatrix, width, height)
        } else {
            GLES30.glUniformMatrix4fv(uMVP, 1, false, mvpMatrix, 0)
            GLES30.glUniform2f(uWindowSize, width, height)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun updateFps(frameStartNanos: Long) {
        frameCount++
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - lastFpsTime
        if (elapsed >= 500) {
            currentFps = ((frameCount * 1000f) / elapsed).toInt()
            frameCount = 0
            lastFpsTime = now
            onFpsUpdate?.invoke(currentFps, currentFrameMs)
        }
        val frameEnd = SystemClock.elapsedRealtimeNanos()
        currentFrameMs = (frameEnd - frameStartNanos) / 1_000_000f
    }

    fun release() {
        cinema?.release()
        if (program != 0) {
            GLES30.glDeleteProgram(program)
            program = 0
        }
    }
}
