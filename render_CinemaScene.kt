package com.vrhub.proto

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.util.Log
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Cena do Cinema: uma tela virtual plana no mundo, vista por duas "câmeras" (olhos)
 * orientadas pelo rastreamento da cabeça. Cada pixel das janelas lança um raio e
 * encontra a tela virtual no fragment shader (sem FBO), reaproveitando a máscara das janelas.
 * Todos os métodos GL devem ser chamados na thread do GL.
 */
class CinemaScene {

    companion object {
        private const val TAG = "CinemaScene"

        private val FRAGMENT_SHADER = """
            #version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;

            in vec2 vTexCoord;
            out vec4 fragColor;

            uniform int uMaskShape;
            uniform float uCornerRadius;
            uniform vec2 uWindowSize;

            uniform vec3 uR0;
            uniform vec3 uR1;
            uniform vec3 uR2;
            uniform vec2 uHeading;
            uniform float uDist;
            uniform vec2 uHalf;
            uniform float uTanHalf;
            uniform float uEyeX;
            uniform float uInvR;
            uniform float uK1;
            uniform float uK2;
            uniform int uHasVideo;
            uniform mat4 uTexMatrix;
            uniform samplerExternalOES uVideo;

            float sdCircle(vec2 p, float r) {
                return length(p) - r;
            }

            float sdRoundedBox(vec2 p, vec2 b, float r) {
                vec2 q = abs(p) - b + r;
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }

            void main() {
                vec2 p = vTexCoord - 0.5;

                float sdf;
                if (uMaskShape == 0) {
                    sdf = sdCircle(p, 0.5);
                } else {
                    float rn = clamp(uCornerRadius / max(uWindowSize.x, uWindowSize.y), 0.0, 0.5);
                    sdf = sdRoundedBox(p, vec2(0.5, 0.5), rn);
                }
                float alpha = 1.0 - smoothstep(-0.002, 0.002, sdf);
                if (alpha < 0.01) {
                    discard;
                }

                vec2 q = p * 2.0;
                float r2 = dot(q, q);
                q *= (1.0 + uK1 * r2 + uK2 * r2 * r2);
                vec2 off = q * uTanHalf;
                off.x *= uWindowSize.x / uWindowSize.y;
                vec3 dc = normalize(vec3(off.x - uEyeX / uDist, off.y, -1.0));
                vec3 dw = vec3(dot(uR0, dc), dot(uR1, dc), dot(uR2, dc));
                vec3 origin = uEyeX * vec3(uR0.x, uR1.x, uR2.x);

                vec3 fh = vec3(uHeading, 0.0);
                vec3 center = uDist * fh;
                vec3 n = -fh;
                vec3 rightV = vec3(fh.y, -fh.x, 0.0);
                vec3 upV = vec3(0.0, 0.0, 1.0);

                vec3 color = vec3(0.0);
                bool hit = false;
                float x = 0.0;
                float y = 0.0;

                if (uInvR < 0.0001) {
                    float denom = dot(dw, n);
                    if (abs(denom) > 0.00001) {
                        float t = dot(center - origin, n) / denom;
                        if (t > 0.0) {
                            vec3 rel = origin + t * dw - center;
                            x = dot(rel, rightV) / uHalf.x;
                            y = dot(rel, upV) / uHalf.y;
                            hit = true;
                        }
                    }
                } else {
                    float R = 1.0 / uInvR;
                    vec2 cc = (uDist - R) * uHeading;
                    vec2 od = origin.xy - cc;
                    vec2 dh = dw.xy;
                    float qa = dot(dh, dh);
                    if (qa > 0.00000001) {
                        float qb = dot(dh, od);
                        float qc = dot(od, od) - R * R;
                        float disc = qb * qb - qa * qc;
                        if (disc > 0.0) {
                            float t = (-qb + sqrt(disc)) / qa;
                            if (t > 0.0) {
                                vec3 P = origin + t * dw;
                                vec2 rel = P.xy - cc;
                                float th = atan(dot(rel, rightV.xy), dot(rel, uHeading));
                                x = R * th / uHalf.x;
                                y = P.z / uHalf.y;
                                hit = true;
                            }
                        }
                    }
                }

                if (hit && abs(x) <= 1.0 && abs(y) <= 1.0) {
                    if (uHasVideo == 1) {
                        vec2 su = vec2(x, y) * 0.5 + 0.5;
                        vec2 tc = (uTexMatrix * vec4(su, 0.0, 1.0)).xy;
                        color = texture(uVideo, tc).rgb;
                    } else {
                        float edge = min(1.0 - abs(x), 1.0 - abs(y));
                        color = vec3(0.07, 0.08, 0.11);
                        if (abs(x) < 0.004 || abs(y) < 0.004) {
                            color = vec3(0.25, 0.30, 0.40);
                        }
                        if (edge < 0.012) {
                            color = vec3(0.55, 0.65, 0.80);
                        }
                    }
                }
                fragColor = vec4(color, alpha);
            }
        """.trimIndent()
    }

    @Volatile var active = false
    @Volatile var videoAspect = 16f / 9f
    @Volatile var screenDistance = 3.0f
    @Volatile var screenAngleDeg = 120f
    @Volatile var curvature = 0.5f
    @Volatile var k1 = 0f
    @Volatile var k2 = 0f
    @Volatile var fovDeg = 90f
    @Volatile var trackingEnabled = true
    @Volatile var recenterRequested = true
    @Volatile var ipdMeters = 0.0585f
    @Volatile private var videoVisible = false

    var head: HeadTracker? = null
    var onSurfaceReady: ((Surface) -> Unit)? = null

    private var ready = false
    private var failed = false
    private var program = 0
    private var texId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private val frameAvailable = AtomicBoolean(false)

    private val texMatrix = FloatArray(16)
    private val rot = FloatArray(9)
    private val frozenRot = FloatArray(9)
    private val usedRot = FloatArray(9)
    private var headingX = 0f
    private var headingY = 1f

    private var uMVP = 0
    private var uMaskShape = 0
    private var uCornerRadius = 0
    private var uWindowSize = 0
    private var uR0 = 0
    private var uR1 = 0
    private var uR2 = 0
    private var uHeading = 0
    private var uDist = 0
    private var uHalf = 0
    private var uTanHalf = 0
    private var uEyeX = 0
    private var uInvR = 0
    private var uK1 = 0
    private var uK2 = 0
    private var uHasVideo = 0
    private var uTexMatrix = 0
    private var uVideo = 0

    init {
        android.opengl.Matrix.setIdentityM(texMatrix, 0)
        setIdentity(frozenRot)
        setIdentity(usedRot)
    }

    private fun setIdentity(m: FloatArray) {
        for (i in 0 until 9) m[i] = 0f
        m[0] = 1f
        m[4] = 1f
        m[8] = 1f
    }

    /** Chamado quando um novo contexto GL é criado: recursos antigos ficam inválidos. */
    fun invalidateGl() {
        try {
            surface?.release()
            surfaceTexture?.release()
        } catch (e: Exception) {
            Log.w(TAG, "release antigo falhou", e)
        }
        surface = null
        surfaceTexture = null
        program = 0
        texId = 0
        ready = false
        failed = false
        videoVisible = false
        frameAvailable.set(false)
    }

    fun release() {
        if (program != 0) {
            GLES30.glDeleteProgram(program)
        }
        invalidateGl()
    }

    fun currentSurface(): Surface? = surface

    fun resetVideo() {
        videoVisible = false
        frameAvailable.set(false)
    }

    private fun ensureGl(): Boolean {
        if (ready) return true
        if (failed) return false

        program = ShaderProgram.createProgram(ShaderProgram.VERTEX_SHADER, FRAGMENT_SHADER)
        if (program == 0) {
            Log.e(TAG, "Falha ao criar o programa do Cinema")
            failed = true
            return false
        }
        uMVP = GLES30.glGetUniformLocation(program, "uMVP")
        uMaskShape = GLES30.glGetUniformLocation(program, "uMaskShape")
        uCornerRadius = GLES30.glGetUniformLocation(program, "uCornerRadius")
        uWindowSize = GLES30.glGetUniformLocation(program, "uWindowSize")
        uR0 = GLES30.glGetUniformLocation(program, "uR0")
        uR1 = GLES30.glGetUniformLocation(program, "uR1")
        uR2 = GLES30.glGetUniformLocation(program, "uR2")
        uHeading = GLES30.glGetUniformLocation(program, "uHeading")
        uDist = GLES30.glGetUniformLocation(program, "uDist")
        uHalf = GLES30.glGetUniformLocation(program, "uHalf")
        uTanHalf = GLES30.glGetUniformLocation(program, "uTanHalf")
        uEyeX = GLES30.glGetUniformLocation(program, "uEyeX")
        uInvR = GLES30.glGetUniformLocation(program, "uInvR")
        uK1 = GLES30.glGetUniformLocation(program, "uK1")
        uK2 = GLES30.glGetUniformLocation(program, "uK2")
        uHasVideo = GLES30.glGetUniformLocation(program, "uHasVideo")
        uTexMatrix = GLES30.glGetUniformLocation(program, "uTexMatrix")
        uVideo = GLES30.glGetUniformLocation(program, "uVideo")

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        texId = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(texId)
        st.setOnFrameAvailableListener { frameAvailable.set(true) }
        surfaceTexture = st
        val s = Surface(st)
        surface = s

        ready = true
        Log.i(TAG, "Cinema GL pronto, program=$program tex=$texId")
        onSurfaceReady?.invoke(s)
        return true
    }

    /** Prepara o quadro (textura de vídeo e orientação). Retorna false se o Cinema não puder desenhar. */
    fun beginFrame(): Boolean {
        if (!ensureGl()) return false

        if (frameAvailable.getAndSet(false)) {
            try {
                surfaceTexture?.updateTexImage()
                surfaceTexture?.getTransformMatrix(texMatrix)
                videoVisible = true
            } catch (e: Exception) {
                Log.w(TAG, "updateTexImage falhou", e)
            }
        }

        val h = head
        if (h != null) h.copyRotation(rot) else setIdentity(rot)

        if (recenterRequested) {
            recenterRequested = false
            val fx = -rot[2]
            val fy = -rot[5]
            val n = sqrt(fx * fx + fy * fy)
            if (n > 0.2f) {
                headingX = fx / n
                headingY = fy / n
            }
            System.arraycopy(rot, 0, frozenRot, 0, 9)
        }

        System.arraycopy(if (trackingEnabled) rot else frozenRot, 0, usedRot, 0, 9)
        return true
    }

    /** Meia largura da tela (em metros ao longo da superfície) para o ângulo horizontal pedido. */
    private fun computeHalfWidth(): Float {
        val d = screenDistance.toDouble()
        val target = Math.toRadians(screenAngleDeg / 2.0)
        if (curvature < 0.01f) return (d * tan(target)).toFloat()
        val r = d / curvature
        var lo = 0.0
        var hi = Math.PI * 0.95
        repeat(40) {
            val mid = (lo + hi) / 2.0
            val ang = atan2(r * sin(mid), d - r + r * cos(mid))
            if (ang < target) {
                lo = mid
            } else {
                hi = mid
            }
        }
        return (r * (lo + hi) / 2.0).toFloat()
    }

    fun setCommonUniforms(p: CalibrationParams) {
        GLES30.glUseProgram(program)
        GLES30.glUniform1i(uMaskShape, p.maskShape)
        GLES30.glUniform1f(uCornerRadius, p.cornerRadiusPx)
        GLES30.glUniform3f(uR0, usedRot[0], usedRot[1], usedRot[2])
        GLES30.glUniform3f(uR1, usedRot[3], usedRot[4], usedRot[5])
        GLES30.glUniform3f(uR2, usedRot[6], usedRot[7], usedRot[8])
        GLES30.glUniform2f(uHeading, headingX, headingY)
        GLES30.glUniform1f(uDist, screenDistance)
        val halfW = computeHalfWidth()
        val halfH = halfW / videoAspect
        GLES30.glUniform1f(uInvR, if (curvature < 0.01f) 0f else curvature / screenDistance)
        GLES30.glUniform1f(uK1, k1)
        GLES30.glUniform1f(uK2, k2)
        GLES30.glUniform2f(uHalf, halfW, halfH)
        GLES30.glUniform1f(uTanHalf, tan(Math.toRadians(fovDeg / 2.0)).toFloat())
        GLES30.glUniform1i(uHasVideo, if (videoVisible) 1 else 0)
        GLES30.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glUniform1i(uVideo, 0)
    }

    /** eyeSign: -1 para o olho esquerdo, +1 para o direito. */
    fun setEyeUniforms(eyeSign: Float, mvp: FloatArray, width: Float, height: Float) {
        GLES30.glUniformMatrix4fv(uMVP, 1, false, mvp, 0)
        GLES30.glUniform2f(uWindowSize, width, height)
        GLES30.glUniform1f(uEyeX, eyeSign * ipdMeters * 0.5f)
    }
}
