package com.vrhub.proto

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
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

        /** Intervalo mínimo entre quadros enviados à IA (~15 por segundo). */
        private const val AI_PERIOD_MS = 40L

        private val AI_INPUT_FRAGMENT_SHADER = """
            #version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            in vec2 vUv;
            out vec4 o;
            uniform samplerExternalOES uVideo;
            uniform mat4 uTexMatrix;
            void main() {
                // Linha 0 do buffer = topo da imagem (é assim que a IA espera)
                vec2 uv = vec2(vUv.x, 1.0 - vUv.y);
                vec2 tc = (uTexMatrix * vec4(uv, 0.0, 1.0)).xy;
                o = vec4(texture(uVideo, tc).rgb, 1.0);
            }
        """.trimIndent()

        const val DEPTH_W = 256
        const val DEPTH_H = 144
        /** Deslocamento máximo por olho (em graus) quando a profundidade vai de longe a perto. */
        private const val DEPTH_MAX_DEG = 0.5f
        val DEPTH_LEVELS = floatArrayOf(0f, 0.6f, 1.0f, 1.5f)

        private val DEPTH_VERTEX_SHADER = """
            #version 300 es
            out vec2 vUv;
            void main() {
                vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
                vUv = p;
                gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
            }
        """.trimIndent()

        /**
         * Profundidade simples (sem IA), só para validar o motor 3D: parte de baixo da imagem = perto,
         * com leve ajuda de luminosidade e nitidez. A IA entra depois no lugar deste passo.
         */
        private val DEPTH_FRAGMENT_SHADER = """
            #version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            in vec2 vUv;
            out vec4 o;
            uniform samplerExternalOES uVideo;
            uniform mat4 uTexMatrix;

            float lumAt(vec2 uv) {
                vec2 tc = (uTexMatrix * vec4(uv, 0.0, 1.0)).xy;
                return dot(texture(uVideo, tc).rgb, vec3(0.299, 0.587, 0.114));
            }

            void main() {
                float l0 = lumAt(vUv);
                float l1 = lumAt(vUv + vec2(0.004, 0.0));
                float l2 = lumAt(vUv + vec2(0.0, 0.007));
                float sharp = clamp((abs(l0 - l1) + abs(l0 - l2)) * 8.0, 0.0, 1.0);
                float near = 1.0 - vUv.y;
                float d = 0.80 * near + 0.12 * l0 + 0.08 * sharp;
                o = vec4(d, 0.0, 0.0, 1.0);
            }
        """.trimIndent()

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
            uniform vec3 uF;
            uniform vec3 uRt;
            uniform vec3 uUp;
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
            uniform sampler2D uMenuTex;
            uniform sampler2D uLauncherTex;
            uniform int uScreenMode;
            uniform vec3 uMenuCenter;
            uniform vec2 uMenuHalf;
            uniform int uMenuState;
            uniform vec4 uHoverRect;
            uniform float uDwell;
            uniform int uShowReticle;
            uniform sampler2D uHudTex;
            uniform int uHudOn;
            uniform sampler2D uDepthTex;
            uniform int uDepthOn;
            uniform float uDepthAmount;
            uniform float uDepthConv;
            uniform float uDepthSoft;

            // Profundidade suavizada só na horizontal (direção do deslocamento) e "presa" às bordas da
            // imagem: amostras de cor muito diferente pesam pouco (filtro bilateral cruzado).
            float depthSmooth(vec2 p) {
                float center = texture(uDepthTex, p).r;
                if (uDepthSoft < 0.02) return center;
                vec2 ts = 1.0 / vec2(textureSize(uDepthTex, 0));
                float stepX = ts.x * (0.5 + uDepthSoft * 3.0);
                vec3 c0 = texture(uVideo, (uTexMatrix * vec4(p, 0.0, 1.0)).xy).rgb;
                float acc = center;
                float wsum = 1.0;
                for (int k = -3; k <= 3; k++) {
                    if (k == 0) continue;
                    vec2 q = p + vec2(float(k) * stepX, 0.0);
                    float dq = texture(uDepthTex, q).r;
                    vec3 cq = texture(uVideo, (uTexMatrix * vec4(q, 0.0, 1.0)).xy).rgb;
                    vec3 dc = cq - c0;
                    float w = exp(-dot(dc, dc) / 0.03) * exp(-float(k * k) / 6.0);
                    acc += dq * w;
                    wsum += w;
                }
                return acc / wsum;
            }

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

                vec3 fh = uF;
                vec3 center = uDist * fh;
                vec3 n = -fh;
                vec3 rightV = uRt;
                vec3 upV = uUp;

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
                    vec3 oB = vec3(dot(origin, uF), dot(origin, uRt), dot(origin, uUp));
                    vec3 dB = vec3(dot(dw, uF), dot(dw, uRt), dot(dw, uUp));
                    vec2 cc = vec2(uDist - R, 0.0);
                    vec2 od = oB.xy - cc;
                    vec2 dh = dB.xy;
                    float qa = dot(dh, dh);
                    if (qa > 0.00000001) {
                        float qb = dot(dh, od);
                        float qc = dot(od, od) - R * R;
                        float disc = qb * qb - qa * qc;
                        if (disc > 0.0) {
                            float t = (-qb + sqrt(disc)) / qa;
                            if (t > 0.0) {
                                vec3 P = oB + t * dB;
                                vec2 rel = P.xy - cc;
                                float th = atan(rel.y, rel.x);
                                x = R * th / uHalf.x;
                                y = P.z / uHalf.y;
                                hit = true;
                            }
                        }
                    }
                }

                if (hit && abs(x) <= 1.0 && abs(y) <= 1.0) {
                    if (uScreenMode == 1) {
                        vec2 lu = vec2(x * 0.5 + 0.5, 0.5 - y * 0.5);
                        color = texture(uLauncherTex, lu).rgb;
                        if (uDwell > 0.0 && uHoverRect.z > 0.0 &&
                            lu.x >= uHoverRect.x && lu.x <= uHoverRect.x + uHoverRect.z &&
                            lu.y >= uHoverRect.y && lu.y <= uHoverRect.y + uHoverRect.w) {
                            float lfill = (lu.x - uHoverRect.x) / uHoverRect.z;
                            if (lfill <= uDwell) {
                                color = mix(color, vec3(0.15, 0.85, 0.75), 0.5);
                            }
                        }
                    } else if (uHasVideo == 1) {
                        vec2 su = vec2(x, y) * 0.5 + 0.5;
                        if (uDepthOn == 1) {
                            // 2D -> 3D: cada olho enxerga o quadro deslocado conforme a profundidade
                            // (perto = 1, longe = 0). Esquerdo: perto vai para a direita; direito: esquerda.
                            float es = uEyeX >= 0.0 ? 1.0 : -1.0;
                            vec2 s = su;
                            for (int i = 0; i < 2; i++) {
                                float d1 = texture(uDepthTex, s).r;
                                s.x = su.x + es * uDepthAmount * (d1 - uDepthConv);
                            }
                            float dd = depthSmooth(s);
                            s.x = su.x + es * uDepthAmount * (dd - uDepthConv);
                            su = s;
                        }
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
                if (uMenuState > 0) {
                    float md = dot(dw, n);
                    if (abs(md) > 0.00001) {
                        float mt = dot(uMenuCenter - origin, n) / md;
                        if (mt > 0.0) {
                            vec3 mrel = origin + mt * dw - uMenuCenter;
                            float mu = dot(mrel, rightV) / uMenuHalf.x;
                            float mv = dot(mrel, upV) / uMenuHalf.y;
                            if (abs(mu) <= 1.0 && abs(mv) <= 1.0) {
                                vec2 pu = vec2(mu * 0.5 + 0.5, 0.5 - mv * 0.5);
                                vec4 m = texture(uMenuTex, pu);
                                color = color * (1.0 - m.a) + m.rgb;
                                if (uDwell > 0.0 && uHoverRect.z > 0.0 &&
                                    pu.x >= uHoverRect.x && pu.x <= uHoverRect.x + uHoverRect.z &&
                                    pu.y >= uHoverRect.y && pu.y <= uHoverRect.y + uHoverRect.w) {
                                    float fillx = (pu.x - uHoverRect.x) / uHoverRect.z;
                                    if (fillx <= uDwell) {
                                        color = mix(color, vec3(0.15, 0.85, 0.75), 0.5);
                                    }
                                }
                            }
                        }
                    }
                }
                if (uShowReticle == 1) {
                    float rp = length(p * uWindowSize);
                    if ((rp > 6.0 && rp < 9.0) || rp < 2.5) {
                        color = vec3(1.0, 0.9, 0.2);
                    }
                }
                if (uHudOn == 1) {
                    float hw = 0.84;
                    float hh = hw * uWindowSize.x / uWindowSize.y / 4.0;
                    float hu = vTexCoord.x - (0.5 - hw * 0.5);
                    float hv = vTexCoord.y - (0.72 - hh * 0.5);
                    if (hu >= 0.0 && hu <= hw && hv >= 0.0 && hv <= hh) {
                        vec4 hc = texture(uHudTex, vec2(hu / hw, 1.0 - hv / hh));
                        color = color * (1.0 - hc.a) + hc.rgb;
                    }
                }
                fragColor = vec4(color, alpha);
            }
        """.trimIndent()
    }

    @Volatile var active = false
    @Volatile var videoAspect = 16f / 9f
    @Volatile var screenDistance = 3.0f
    @Volatile var screenAngleDeg = 130f
    @Volatile var curvature = 0.5f
    @Volatile var k1 = 0f
    @Volatile var k2 = 0f
    @Volatile var fovDeg = 90f
    @Volatile var trackingEnabled = true
    @Volatile var leveled = true // Sentado: tela em pé e na altura do horizonte
    @Volatile var recenterRequested = true
    @Volatile var ipdMeters = 0.0585f
    @Volatile private var bufW = 0
    @Volatile private var bufH = 0
    @Volatile private var videoVisible = false

    val menu = VrMenu()
    val launcher = VrLauncher()
    @Volatile var launcherMode = false

    // ----- Motor 3D (2D -> 3D por profundidade) -----
    /** 0 = desligado; 1.0 = efeito médio. */
    @Volatile var depthIntensity = 0f
    /** Nível de profundidade que fica no plano da tela (0 = longe, 1 = perto). */
    @Volatile var depthConvergence = 0.4f
    private var depthProgram = 0
    private var depthTex = 0
    private var depthFbo = 0
    private var uDepthVideo = 0
    private var uDepthTexMatrix = 0
    private var uDepthTex = 0
    private var uDepthOn = 0
    private var uDepthAmount = 0
    private var uDepthConv = 0
    private var depthValid = false
    private var depthStale = true

    // ----- IA de profundidade -----
    @Volatile var depthUseAi = true
    /** 0..1: quanto suavizar/alinhar as bordas do mapa de profundidade. */
    @Volatile var depthSoftness = 0.5f
    /** 0..1: quanto reduzir o 3D quando a cena está se mexendo (esconde as franjas). */
    @Volatile var depthMotionCut = 0.5f
    private var uDepthSoft = 0
    private var motionTarget = 0f
    private var motionLevel = 0f
    private var hasPrevLuma = false
    private val prevLuma = IntArray(64 * 64)
    var aiDepth: DepthEstimator? = null
    private var aiTex = 0
    private var aiInTex = 0
    private var aiInFbo = 0
    private var aiInProgram = 0
    private var uAiVideo = 0
    private var uAiTexMatrix = 0
    private var aiValid = false
    private var usingAi = false
    private var aiFrameDirty = false
    private var lastAiSubmit = 0L
    private val aiReadBuf: ByteBuffer =
        ByteBuffer.allocateDirect(DepthEstimator.SIZE * DepthEstimator.SIZE * 4).order(ByteOrder.nativeOrder())
    private val aiUploadBuf: ByteBuffer =
        ByteBuffer.allocateDirect(DepthEstimator.SIZE * DepthEstimator.SIZE).order(ByteOrder.nativeOrder())

    fun depthLevel(): Int {
        for (i in DEPTH_LEVELS.indices) {
            if (kotlin.math.abs(depthIntensity - DEPTH_LEVELS[i]) < 0.05f) return i
        }
        return -1
    }

    fun setDepthLevel(level: Int) {
        depthIntensity = DEPTH_LEVELS[level.coerceIn(0, DEPTH_LEVELS.size - 1)]
    }

    var head: HeadTracker? = null
    var onSurfaceReady: ((Surface) -> Unit)? = null

    private var ready = false
    private var failed = false
    private var program = 0
    private var texId = 0
    private var menuTex = 0
    private var launcherTex = 0
    private var lastFrameNs = 0L
    private val gaze = FloatArray(2)
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private val frameAvailable = AtomicBoolean(false)

    private val texMatrix = FloatArray(16)
    private val rot = FloatArray(9)
    private val frozenRot = FloatArray(9)
    private val usedRot = FloatArray(9)
    // Base da referência da cabeça (no mundo): frente, direita e cima
    private val basisF = floatArrayOf(0f, 1f, 0f)
    private val basisR = floatArrayOf(1f, 0f, 0f)
    private val basisU = floatArrayOf(0f, 0f, 1f)
    private val menuCenterWorld = FloatArray(3)

    val countdown = RecenterCountdown()
    @Volatile private var pendingCountdown = false
    private var hudTex = 0
    private var uHudTex = 0
    private var uHudOn = 0

    private var uMVP = 0
    private var uMaskShape = 0
    private var uCornerRadius = 0
    private var uWindowSize = 0
    private var uR0 = 0
    private var uR1 = 0
    private var uR2 = 0
    private var uF = 0
    private var uRt = 0
    private var uUp = 0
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
    private var uMenuTex = 0
    private var uLauncherTex = 0
    private var uScreenMode = 0
    private var uMenuCenter = 0
    private var uMenuHalf = 0
    private var uMenuState = 0
    private var uHoverRect = 0
    private var uDwell = 0
    private var uShowReticle = 0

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
        menuTex = 0
        launcherTex = 0
        hudTex = 0
        depthProgram = 0
        depthTex = 0
        depthFbo = 0
        depthValid = false
        depthStale = true
        aiTex = 0
        aiInTex = 0
        aiInFbo = 0
        aiInProgram = 0
        aiValid = false
        usingAi = false
        ready = false
        failed = false
        videoVisible = false
        frameAvailable.set(false)
    }

    fun release() {
        if (program != 0) {
            GLES30.glDeleteProgram(program)
        }
        if (depthProgram != 0) {
            GLES30.glDeleteProgram(depthProgram)
        }
        if (aiInProgram != 0) {
            GLES30.glDeleteProgram(aiInProgram)
        }
        invalidateGl()
    }

    fun currentSurface(): Surface? = surface

    /** Tamanho do buffer da SurfaceTexture (necessário antes de ligar a captura de tela a ela). */
    fun setBufferSize(w: Int, h: Int) {
        bufW = w
        bufH = h
        try {
            surfaceTexture?.setDefaultBufferSize(w, h)
        } catch (e: Exception) {
            Log.w(TAG, "setDefaultBufferSize falhou", e)
        }
    }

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
        uF = GLES30.glGetUniformLocation(program, "uF")
        uRt = GLES30.glGetUniformLocation(program, "uRt")
        uUp = GLES30.glGetUniformLocation(program, "uUp")
        uHudTex = GLES30.glGetUniformLocation(program, "uHudTex")
        uHudOn = GLES30.glGetUniformLocation(program, "uHudOn")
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
        uMenuTex = GLES30.glGetUniformLocation(program, "uMenuTex")
        uLauncherTex = GLES30.glGetUniformLocation(program, "uLauncherTex")
        uScreenMode = GLES30.glGetUniformLocation(program, "uScreenMode")
        uMenuCenter = GLES30.glGetUniformLocation(program, "uMenuCenter")
        uMenuHalf = GLES30.glGetUniformLocation(program, "uMenuHalf")
        uMenuState = GLES30.glGetUniformLocation(program, "uMenuState")
        uHoverRect = GLES30.glGetUniformLocation(program, "uHoverRect")
        uDwell = GLES30.glGetUniformLocation(program, "uDwell")
        uShowReticle = GLES30.glGetUniformLocation(program, "uShowReticle")
        uDepthTex = GLES30.glGetUniformLocation(program, "uDepthTex")
        uDepthOn = GLES30.glGetUniformLocation(program, "uDepthOn")
        uDepthAmount = GLES30.glGetUniformLocation(program, "uDepthAmount")
        uDepthConv = GLES30.glGetUniformLocation(program, "uDepthConv")
        uDepthSoft = GLES30.glGetUniformLocation(program, "uDepthSoft")

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        texId = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val mids = IntArray(1)
        GLES30.glGenTextures(1, mids, 0)
        menuTex = mids[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, menuTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val lids = IntArray(1)
        GLES30.glGenTextures(1, lids, 0)
        launcherTex = lids[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, launcherTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val hids = IntArray(1)
        GLES30.glGenTextures(1, hids, 0)
        hudTex = hids[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hudTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        createDepthResources()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        menu.markDirty()
        launcher.markDirty()
        countdown.markDirty()

        val st = SurfaceTexture(texId)
        if (bufW > 0 && bufH > 0) st.setDefaultBufferSize(bufW, bufH)
        st.setOnFrameAvailableListener { frameAvailable.set(true) }
        surfaceTexture = st
        val s = Surface(st)
        surface = s

        ready = true
        Log.i(TAG, "Cinema GL pronto, program=$program tex=$texId")
        onSurfaceReady?.invoke(s)
        return true
    }

    /** Textura R8 + FBO + programa da passagem de profundidade. Se falhar, o 3D fica indisponível. */
    private fun createDepthResources() {
        depthProgram = ShaderProgram.createProgram(DEPTH_VERTEX_SHADER, DEPTH_FRAGMENT_SHADER)
        if (depthProgram == 0) {
            Log.e(TAG, "Programa de profundidade falhou - 3D indisponível")
            return
        }
        uDepthVideo = GLES30.glGetUniformLocation(depthProgram, "uVideo")
        uDepthTexMatrix = GLES30.glGetUniformLocation(depthProgram, "uTexMatrix")

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        depthTex = ids[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, DEPTH_W, DEPTH_H, 0,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val fb = IntArray(1)
        GLES30.glGenFramebuffers(1, fb, 0)
        depthFbo = fb[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, depthFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, depthTex, 0
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.e(TAG, "FBO de profundidade incompleto: $status - 3D indisponível")
            depthFbo = 0
        }
        depthValid = false
        depthStale = true
        createAiResources()
    }

    /** Texturas, FBO e programa para enviar quadros à IA e receber o mapa dela. */
    private fun createAiResources() {
        aiInProgram = ShaderProgram.createProgram(DEPTH_VERTEX_SHADER, AI_INPUT_FRAGMENT_SHADER)
        if (aiInProgram == 0) {
            Log.e(TAG, "Programa de entrada da IA falhou - IA de profundidade indisponível")
            return
        }
        uAiVideo = GLES30.glGetUniformLocation(aiInProgram, "uVideo")
        uAiTexMatrix = GLES30.glGetUniformLocation(aiInProgram, "uTexMatrix")

        val n = DepthEstimator.SIZE
        val ids = IntArray(2)
        GLES30.glGenTextures(2, ids, 0)
        aiTex = ids[0]
        aiInTex = ids[1]

        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, aiTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, n, n, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, aiInTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, n, n, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val fb = IntArray(1)
        GLES30.glGenFramebuffers(1, fb, 0)
        aiInFbo = fb[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, aiInFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, aiInTex, 0
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.e(TAG, "FBO da IA incompleto: $status")
            aiInFbo = 0
        }
        aiValid = false
    }

    /** Reduz o quadro atual para 256x256, lê os pixels e entrega à IA (sem bloquear o desenho). */
    private fun submitAiFrame(ai: DepthEstimator) {
        if (aiInProgram == 0 || aiInFbo == 0) return
        val n = DepthEstimator.SIZE
        val vp = IntArray(4)
        GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, vp, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, aiInFbo)
        GLES30.glViewport(0, 0, n, n)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(aiInProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glUniform1i(uAiVideo, 0)
        GLES30.glUniformMatrix4fv(uAiTexMatrix, 1, false, texMatrix, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        aiReadBuf.clear()
        GLES30.glReadPixels(0, 0, n, n, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, aiReadBuf)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(vp[0], vp[1], vp[2], vp[3])
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        updateMotion()
        ai.submit(aiReadBuf)
    }

    /** Mede o quanto a imagem mudou desde o último quadro enviado à IA (0 = parada, 1 = muito movimento). */
    private fun updateMotion() {
        val n = DepthEstimator.SIZE
        var sum = 0
        var idx = 0
        var y = 0
        while (y < n) {
            var x = 0
            while (x < n) {
                val p = (y * n + x) * 4
                val l = ((aiReadBuf.get(p).toInt() and 0xFF) * 77 +
                    (aiReadBuf.get(p + 1).toInt() and 0xFF) * 150 +
                    (aiReadBuf.get(p + 2).toInt() and 0xFF) * 29) shr 8
                if (hasPrevLuma) sum += kotlin.math.abs(l - prevLuma[idx])
                prevLuma[idx] = l
                idx++
                x += 4
            }
            y += 4
        }
        if (hasPrevLuma) {
            val mean = sum / (64f * 64f) / 255f
            motionTarget = (mean * 12f).coerceIn(0f, 1f)
        }
        hasPrevLuma = true
    }

    /** Sobe para a GPU o último mapa de profundidade da IA, se houver um novo. */
    private fun uploadAiResult(ai: DepthEstimator) {
        val res = ai.takeResult() ?: return
        val n = DepthEstimator.SIZE
        aiUploadBuf.clear()
        aiUploadBuf.put(res, 0, n * n)
        aiUploadBuf.rewind()
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, aiTex)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, 0, 0, n, n, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, aiUploadBuf
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        aiValid = true
    }

    /** Calcula o mapa de profundidade do quadro atual (misturando com o anterior para não piscar). */
    private fun runDepthPass(first: Boolean) {
        if (depthProgram == 0 || depthFbo == 0) return
        val vp = IntArray(4)
        GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, vp, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, depthFbo)
        GLES30.glViewport(0, 0, DEPTH_W, DEPTH_H)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendColor(0f, 0f, 0f, if (first) 1f else 0.25f)
        GLES30.glBlendFunc(GLES30.GL_CONSTANT_ALPHA, GLES30.GL_ONE_MINUS_CONSTANT_ALPHA)
        GLES30.glUseProgram(depthProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES30.glUniform1i(uDepthVideo, 0)
        GLES30.glUniformMatrix4fv(uDepthTexMatrix, 1, false, texMatrix, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(vp[0], vp[1], vp[2], vp[3])
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        depthValid = true
    }

    /** Prepara o quadro (textura de vídeo e orientação). Retorna false se o Cinema não puder desenhar. */
    fun beginFrame(): Boolean {
        if (!ensureGl()) return false

        var newFrame = false
        if (frameAvailable.getAndSet(false)) {
            try {
                surfaceTexture?.updateTexImage()
                surfaceTexture?.getTransformMatrix(texMatrix)
                videoVisible = true
                newFrame = true
            } catch (e: Exception) {
                Log.w(TAG, "updateTexImage falhou", e)
            }
        }

        if (newFrame) aiFrameDirty = true
        val wantDepth = depthIntensity > 0.001f && !launcherMode && videoVisible

        // IA de profundidade (se ligada e pronta); senão, profundidade simples
        val ai = aiDepth
        val wantAi = wantDepth && depthUseAi && ai != null
        if (wantAi) {
            ai!!.ensureStarted()
            if (ai.isReady) {
                val t = SystemClock.uptimeMillis()
                if (aiFrameDirty && t - lastAiSubmit >= AI_PERIOD_MS && !ai.isBusy) {
                    submitAiFrame(ai)
                    lastAiSubmit = t
                    aiFrameDirty = false
                }
                uploadAiResult(ai)
            }
        } else {
            aiValid = false
        }
        usingAi = wantAi && aiValid
        if (wantDepth) {
            val k = if (motionTarget > motionLevel) 0.35f else 0.04f
            motionLevel += (motionTarget - motionLevel) * k
        } else {
            motionLevel = 0f
            motionTarget = 0f
            hasPrevLuma = false
        }

        if (wantDepth) {
            if (!usingAi && (newFrame || depthStale)) {
                runDepthPass(!depthValid)
                depthStale = false
            }
        } else {
            depthValid = false
            depthStale = true
        }

        val h = head
        if (h != null) h.copyRotation(rot) else setIdentity(rot)

        val now = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0f else minOf(0.1f, (now - lastFrameNs) / 1_000_000_000f)
        lastFrameNs = now

        if (pendingCountdown) {
            pendingCountdown = false
            if (!launcherMode && !countdown.running) {
                menu.hide()
                countdown.start()
            }
        }
        if (countdown.running && countdown.update(dt)) {
            recenterRequested = true
        }

        if (recenterRequested) {
            recenterRequested = false
            computeBasis(rot)
            System.arraycopy(rot, 0, frozenRot, 0, 9)
        }

        System.arraycopy(if (trackingEnabled) rot else frozenRot, 0, usedRot, 0, 9)

        if (launcherMode) {
            if (gazeOnScreen(gaze)) {
                launcher.update(gaze[0] * 0.5f + 0.5f, 0.5f - gaze[1] * 0.5f, dt)
            } else {
                launcher.update(-1f, -1f, dt)
            }
            val lb = launcher.bitmapIfDirty()
            if (lb != null) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, launcherTex)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, lb, 0)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            }
        } else {
            if (!countdown.running) {
                val fx = -usedRot[2]
                val fy = -usedRot[5]
                val fz = -usedRot[8]
                menu.update(
                    dot3(fx, fy, fz, basisF),
                    dot3(fx, fy, fz, basisR),
                    dot3(fx, fy, fz, basisU),
                    now
                )
            }
            val bmp = menu.bitmapIfDirty()
            if (bmp != null) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, menuTex)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            }
            val hb = countdown.bitmapIfDirty()
            if (hb != null) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hudTex)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, hb, 0)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            }
        }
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

    private fun dot3(x: Float, y: Float, z: Float, v: FloatArray): Float =
        x * v[0] + y * v[1] + z * v[2]

    /**
     * Fixa a referência da cabeça: frente = olhar atual; cima = cima do aparelho (com leve
     * "encaixe" na vertical real quando a inclinação lateral é pequena). Funciona também
     * deitado ou reclinado, pois não depende de o olhar estar na horizontal.
     */
    private fun computeBasis(r: FloatArray) {
        var fx = -r[2]
        var fy = -r[5]
        var fz = -r[8]
        var ux = r[1]
        var uy = r[4]
        var uz = r[7]

        if (leveled) {
            var hx = fx
            var hy = fy
            // Olhando quase para o chão ou teto, a direção vem do topo da cabeça
            if (kotlin.math.abs(fz) > 0.9f) {
                val s = if (fz < 0f) 1f else -1f
                hx = s * ux
                hy = s * uy
            }
            val hn = sqrt(hx * hx + hy * hy)
            if (hn > 0.0001f) {
                fx = hx / hn
                fy = hy / hn
                fz = 0f
                ux = 0f
                uy = 0f
                uz = 1f
            }
        } else if (kotlin.math.abs(fz) < 0.85f) {
            var gx = -fz * fx
            var gy = -fz * fy
            var gz = 1f - fz * fz
            val gn = sqrt(gx * gx + gy * gy + gz * gz)
            if (gn > 0.0001f) {
                gx /= gn
                gy /= gn
                gz /= gn
                if (gx * ux + gy * uy + gz * uz > 0.978f) {
                    ux = gx
                    uy = gy
                    uz = gz
                }
            }
        }
        val d = ux * fx + uy * fy + uz * fz
        ux -= d * fx
        uy -= d * fy
        uz -= d * fz
        val un = sqrt(ux * ux + uy * uy + uz * uz)
        if (un < 0.0001f) return
        ux /= un
        uy /= un
        uz /= un

        basisF[0] = fx
        basisF[1] = fy
        basisF[2] = fz
        basisU[0] = ux
        basisU[1] = uy
        basisU[2] = uz
        // direita = frente x cima
        basisR[0] = fy * uz - fz * uy
        basisR[1] = fz * ux - fx * uz
        basisR[2] = fx * uy - fy * ux
    }

    /** Pede a contagem regressiva de recentralização (seguro chamar de qualquer thread). */
    fun requestRecenterCountdown() {
        pendingCountdown = true
    }

    /** Onde o olhar (centro da janela) toca a tela virtual, em [-1, 1]; false se não toca. */
    private fun gazeOnScreen(out: FloatArray): Boolean {
        val fx = -usedRot[2]
        val fy = -usedRot[5]
        val fz = -usedRot[8]
        val ga = dot3(fx, fy, fz, basisF)
        val gb = dot3(fx, fy, fz, basisR)
        val gc = dot3(fx, fy, fz, basisU)
        val halfW = computeHalfWidth()
        val halfH = halfW / videoAspect
        val d = screenDistance
        if (curvature < 0.01f) {
            if (ga <= 0.05f) return false
            val t = d / ga
            out[0] = (t * gb) / halfW
            out[1] = (t * gc) / halfH
            return true
        }
        val r = d / curvature
        val ccx = d - r
        val odx = -ccx
        val a = ga * ga + gb * gb
        if (a < 0.00000001f) return false
        val b = ga * odx
        val cq = odx * odx - r * r
        val disc = b * b - a * cq
        if (disc <= 0f) return false
        val t = (-b + sqrt(disc)) / a
        if (t <= 0f) return false
        val relx = t * ga - ccx
        val rely = t * gb
        val th = atan2(rely, relx)
        out[0] = r * th / halfW
        out[1] = (t * gc) / halfH
        return true
    }

    fun setCommonUniforms(p: CalibrationParams) {
        GLES30.glUseProgram(program)
        GLES30.glUniform1i(uMaskShape, p.maskShape)
        GLES30.glUniform1f(uCornerRadius, p.cornerRadiusPx)
        GLES30.glUniform3f(uR0, usedRot[0], usedRot[1], usedRot[2])
        GLES30.glUniform3f(uR1, usedRot[3], usedRot[4], usedRot[5])
        GLES30.glUniform3f(uR2, usedRot[6], usedRot[7], usedRot[8])
        GLES30.glUniform3f(uF, basisF[0], basisF[1], basisF[2])
        GLES30.glUniform3f(uRt, basisR[0], basisR[1], basisR[2])
        GLES30.glUniform3f(uUp, basisU[0], basisU[1], basisU[2])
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

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, menuTex)
        GLES30.glUniform1i(uMenuTex, 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        for (i in 0 until 3) {
            menuCenterWorld[i] = VrMenu.DIST * basisF[i] + VrMenu.CENTER_Z * basisU[i]
        }
        GLES30.glUniform3f(uMenuCenter, menuCenterWorld[0], menuCenterWorld[1], menuCenterWorld[2])
        GLES30.glUniform2f(uMenuHalf, VrMenu.HALF_W, VrMenu.HALF_H)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, launcherTex)
        GLES30.glUniform1i(uLauncherTex, 2)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUniform1i(uScreenMode, if (launcherMode) 1 else 0)
        if (launcherMode) {
            GLES30.glUniform1i(uMenuState, 0)
            GLES30.glUniform4f(uHoverRect, launcher.hover[0], launcher.hover[1], launcher.hover[2], launcher.hover[3])
            GLES30.glUniform1f(uDwell, launcher.dwell)
            GLES30.glUniform1i(uShowReticle, 1)
        } else {
            val counting = countdown.running
            GLES30.glUniform1i(uMenuState, if (counting) 0 else menu.state)
            GLES30.glUniform4f(uHoverRect, menu.hover[0], menu.hover[1], menu.hover[2], menu.hover[3])
            GLES30.glUniform1f(uDwell, menu.dwell)
            GLES30.glUniform1i(uShowReticle, if (!counting && menu.state != VrMenu.STATE_HIDDEN) 1 else 0)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hudTex)
        GLES30.glUniform1i(uHudTex, 3)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUniform1i(uHudOn, if (!launcherMode && countdown.running) 1 else 0)

        // 2D -> 3D
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (usingAi) aiTex else depthTex)
        GLES30.glUniform1i(uDepthTex, 4)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        val depthOn = depthIntensity > 0.001f && (usingAi || depthValid) && !launcherMode && videoVisible
        GLES30.glUniform1i(uDepthOn, if (depthOn) 1 else 0)
        val motionFactor = 1f - depthMotionCut * motionLevel
        GLES30.glUniform1f(
            uDepthAmount,
            depthIntensity * motionFactor * DEPTH_MAX_DEG / maxOf(screenAngleDeg, 20f)
        )
        GLES30.glUniform1f(uDepthSoft, depthSoftness)
        GLES30.glUniform1f(uDepthConv, depthConvergence)
    }

    /** eyeSign: -1 para o olho esquerdo, +1 para o direito. */
    fun setEyeUniforms(eyeSign: Float, mvp: FloatArray, width: Float, height: Float) {
        GLES30.glUniformMatrix4fv(uMVP, 1, false, mvp, 0)
        GLES30.glUniform2f(uWindowSize, width, height)
        GLES30.glUniform1f(uEyeX, eyeSign * ipdMeters * 0.5f)
    }
}
