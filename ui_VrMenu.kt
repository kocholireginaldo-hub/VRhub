package com.vrhub.proto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Menu do Cinema controlado pelo olhar: olhe para baixo para aparecer o botão "Menu",
 * segure a bolinha central sobre um item por ~1,6 s para ativá-lo.
 * update() roda na thread do GL; setInfo() vem da thread principal.
 */
class VrMenu {

    companion object {
        const val STATE_HIDDEN = 0
        const val STATE_BUTTON = 1
        const val STATE_OPEN = 2

        const val ACT_MENU = 1
        const val ACT_CLOSE = 2
        const val ACT_BACK = 3
        const val ACT_PLAY = 4
        const val ACT_FWD = 5
        const val ACT_LOOP = 6
        const val ACT_SEEK = 7
        const val ACT_VOLUME = 8
        const val ACT_HOME = 9
        const val ACT_RECENTER = 10
        const val ACT_STOP = 11
        const val ACT_HIDE = 12

        const val TEX_W = 1024
        const val TEX_H = 512
        const val DIST = 2.0f
        const val CENTER_Z = -1.5f
        const val HALF_W = 1.2f
        const val HALF_H = 0.6f
        const val DWELL_S = 1.6f
        const val RECENTER_DWELL_S = 2.0f
        private const val LOOK_DOWN_ON = -0.42f
        private const val LOOK_DOWN_OFF = -0.20f
    }

    private class El(val id: Int, val x: Float, val y: Float, val w: Float, val h: Float, val dwellS: Float = DWELL_S)

    private val menuButton = El(ACT_MENU, 0.30f, 0.30f, 0.40f, 0.40f)
    private val openElements = listOf(
        El(ACT_CLOSE, 0.88f, 0.03f, 0.10f, 0.17f),
        El(ACT_HOME, 0.03f, 0.03f, 0.20f, 0.17f),
        El(ACT_RECENTER, 0.60f, 0.03f, 0.26f, 0.17f, RECENTER_DWELL_S),
        El(ACT_SEEK, 0.06f, 0.28f, 0.88f, 0.12f),
        El(ACT_BACK, 0.05f, 0.54f, 0.18f, 0.20f),
        El(ACT_PLAY, 0.26f, 0.54f, 0.26f, 0.20f),
        El(ACT_FWD, 0.55f, 0.54f, 0.18f, 0.20f),
        El(ACT_LOOP, 0.76f, 0.54f, 0.19f, 0.20f),
        El(ACT_VOLUME, 0.30f, 0.82f, 0.64f, 0.10f)
    )

    /** Menu compacto (modo Jogo): apenas Recentralizar e Parar. */
    @Volatile var compact = false

    private val compactElements = listOf(
        El(ACT_CLOSE, 0.88f, 0.03f, 0.10f, 0.17f),
        El(ACT_RECENTER, 0.08f, 0.32f, 0.40f, 0.34f, RECENTER_DWELL_S),
        El(ACT_HIDE, 0.52f, 0.32f, 0.40f, 0.34f)
    )

    @Volatile
    var state = STATE_HIDDEN
        private set

    var onAction: ((Int, Float) -> Unit)? = null

    /** Retângulo (x, y, w, h) em coordenadas do painel (y para baixo) do item sob o olhar. */
    val hover = FloatArray(4)
    var dwell = 0f
        private set

    // Informações do vídeo (atualizadas pela thread principal)
    @Volatile private var posSec = 0
    @Volatile private var durSec = 0
    @Volatile private var playing = false
    @Volatile private var looping = false
    @Volatile private var volPct = 50

    private val dirty = AtomicBoolean(true)
    private var bitmap: Bitmap? = null
    private var lastNs = 0L
    private var currentId = -1
    private var consumed = false

    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(225, 10, 12, 20) }
    private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(255, 55, 60, 78) }
    private val onPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(255, 30, 140, 130) }
    private val barBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(255, 70, 74, 90) }
    private val barFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(255, 230, 235, 245) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 62f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 38f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.LEFT
    }
    private val leftTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 46f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.LEFT
    }

    fun markDirty() {
        dirty.set(true)
    }

    fun hide() {
        setState(STATE_HIDDEN)
    }

    fun setInfo(posMs: Int, durMs: Int, isPlaying: Boolean, isLooping: Boolean, volume: Float) {
        val p = posMs / 1000
        val d = durMs / 1000
        val v = (volume * 100f).toInt()
        if (p != posSec || d != durSec || isPlaying != playing || isLooping != looping || v != volPct) {
            posSec = p
            durSec = d
            playing = isPlaying
            looping = isLooping
            volPct = v
            dirty.set(true)
        }
    }

    private fun setState(s: Int) {
        state = s
        currentId = -1
        dwell = 0f
        consumed = false
        dirty.set(true)
    }

    /**
     * (ga, gb, gc) = direção do olhar na referência da cabeça: frente, direita, cima.
     */
    fun update(ga: Float, gb: Float, gc: Float, nowNs: Long) {
        val dt = if (lastNs == 0L) 0f else minOf(0.1f, (nowNs - lastNs) / 1_000_000_000f)
        lastNs = nowNs

        if (state == STATE_HIDDEN && gc < LOOK_DOWN_ON) {
            setState(STATE_BUTTON)
        } else if (state == STATE_BUTTON && gc > LOOK_DOWN_OFF) {
            setState(STATE_HIDDEN)
        }

        hover[0] = 0f
        hover[1] = 0f
        hover[2] = 0f
        hover[3] = 0f

        if (state == STATE_HIDDEN) {
            currentId = -1
            dwell = 0f
            consumed = false
            return
        }

        var px = -1f
        var py = -1f
        if (ga > 0.05f) {
            val t = DIST / ga
            val u = (t * gb) / HALF_W
            val v = (t * gc - CENTER_Z) / HALF_H
            px = u * 0.5f + 0.5f
            py = 0.5f - v * 0.5f
        }

        val el = findElement(px, py)
        if (el == null) {
            currentId = -1
            dwell = 0f
            consumed = false
            return
        }

        if (el.id != currentId) {
            currentId = el.id
            dwell = 0f
            consumed = false
        } else if (!consumed) {
            dwell += dt / el.dwellS
        }

        if (!consumed) {
            hover[0] = el.x
            hover[1] = el.y
            hover[2] = el.w
            hover[3] = el.h
            if (dwell >= 1f) {
                consumed = true
                dwell = 0f
                fire(el, px)
            }
        }
    }

    private fun findElement(px: Float, py: Float): El? {
        if (px < 0f || py < 0f || px > 1f || py > 1f) return null
        val list = if (state == STATE_OPEN) (if (compact) compactElements else openElements) else listOf(menuButton)
        for (e in list) {
            if (px >= e.x && px <= e.x + e.w && py >= e.y && py <= e.y + e.h) return e
        }
        return null
    }

    private fun fire(el: El, px: Float) {
        when (el.id) {
            ACT_MENU -> setState(STATE_OPEN)
            ACT_CLOSE -> setState(STATE_HIDDEN)
            ACT_SEEK, ACT_VOLUME -> {
                val frac = ((px - el.x) / el.w).coerceIn(0f, 1f)
                onAction?.invoke(el.id, frac)
            }
            else -> onAction?.invoke(el.id, 0f)
        }
    }

    // ---------- desenho do painel ----------

    private fun rectOf(e: El): RectF =
        RectF(e.x * TEX_W, e.y * TEX_H, (e.x + e.w) * TEX_W, (e.y + e.h) * TEX_H)

    private fun fmt(sec: Int): String {
        val s = maxOf(0, sec)
        val h = s / 3600
        val m = (s % 3600) / 60
        val ss = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, ss) else "%d:%02d".format(m, ss)
    }

    private fun drawLabel(c: Canvas, r: RectF, text: String, paint: Paint) {
        val y = r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        c.drawText(text, r.centerX(), y, paint)
    }

    private fun drawButton(c: Canvas, e: El, text: String, active: Boolean) {
        val r = rectOf(e)
        c.drawRoundRect(r, 28f, 28f, if (active) onPaint else btnPaint)
        drawLabel(c, r, text, textPaint)
    }

    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val iconFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 40f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.LEFT
    }

    private fun drawRecenterButton(c: Canvas, e: El) {
        val r = rectOf(e)
        c.drawRoundRect(r, 28f, 28f, btnPaint)
        val cx = r.left + 52f
        val cy = r.centerY()
        c.drawOval(RectF(cx - 34f, cy - 20f, cx + 34f, cy + 20f), iconPaint)
        c.drawCircle(cx, cy, 11f, iconFill)
        // Ajusta o tamanho do texto para caber dentro do botão
        val avail = r.right - (cx + 52f) - 16f
        labelPaint.textSize = 40f
        val w = labelPaint.measureText("Recentrar")
        if (w > avail && avail > 20f) labelPaint.textSize = 40f * avail / w
        val y = cy - (labelPaint.descent() + labelPaint.ascent()) / 2f
        c.drawText("Recentrar", cx + 52f, y, labelPaint)
    }

    private fun drawBar(c: Canvas, e: El, frac: Float) {
        val r = rectOf(e)
        c.drawRoundRect(r, 24f, 24f, barBgPaint)
        val f = frac.coerceIn(0f, 1f)
        if (f > 0.001f) {
            val fill = RectF(r.left, r.top, r.left + r.width() * f, r.bottom)
            c.drawRoundRect(fill, 24f, 24f, barFillPaint)
        }
    }

    private fun elementOf(id: Int): El =
        (if (compact) compactElements else openElements).first { it.id == id }

    fun bitmapIfDirty(): Bitmap? {
        if (!dirty.getAndSet(false)) return null
        val bmp = bitmap ?: Bitmap.createBitmap(TEX_W, TEX_H, Bitmap.Config.ARGB_8888).also { bitmap = it }
        bmp.eraseColor(Color.TRANSPARENT)
        val c = Canvas(bmp)
        when (state) {
            STATE_BUTTON -> drawButton(c, menuButton, "Menu", false)
            STATE_OPEN -> {
                c.drawRoundRect(RectF(0f, 0f, TEX_W.toFloat(), TEX_H.toFloat()), 40f, 40f, panelPaint)
                drawButton(c, elementOf(ACT_CLOSE), "X", false)
                if (compact) {
                    drawRecenterButton(c, elementOf(ACT_RECENTER))
                    drawButton(c, elementOf(ACT_HIDE), "Ocultar VR", false)
                } else {
                    drawButton(c, elementOf(ACT_HOME), "Início", false)
                    drawRecenterButton(c, elementOf(ACT_RECENTER))
                    c.drawText("${fmt(posSec)} / ${fmt(durSec)}", 0.25f * TEX_W, 0.20f * TEX_H, timePaint)
                    val frac = if (durSec > 0) posSec.toFloat() / durSec.toFloat() else 0f
                    drawBar(c, elementOf(ACT_SEEK), frac)
                    drawButton(c, elementOf(ACT_BACK), "-10s", false)
                    drawButton(c, elementOf(ACT_PLAY), if (playing) "Pausar" else "Tocar", false)
                    drawButton(c, elementOf(ACT_FWD), "+10s", false)
                    drawButton(c, elementOf(ACT_LOOP), "Loop", looping)
                    c.drawText("Volume", 0.05f * TEX_W, 0.905f * TEX_H, leftTextPaint)
                    drawBar(c, elementOf(ACT_VOLUME), volPct / 100f)
                }
            }
        }
        return bmp
    }
}
