package com.vrhub.proto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

/**
 * Contagem regressiva de recentralização (reutilizável no Cinema e no futuro modo Jogo).
 * Lógica independente de OpenGL: o dono chama update() a cada quadro (thread do GL) e
 * desenha o bitmap do aviso fixo na frente do olhar.
 */
class RecenterCountdown {

    companion object {
        const val DURATION_S = 5f
        const val TEX_W = 1024
        const val TEX_H = 256
    }

    @Volatile
    var running = false
        private set

    /** Chamados na thread do GL. */
    var onStarted: (() -> Unit)? = null
    var onFinished: (() -> Unit)? = null

    private var remaining = 0f
    private var shownSecond = -1
    private val dirty = AtomicBoolean(true)
    private var bitmap: Bitmap? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 8, 10, 18) }
    private val barBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(255, 70, 74, 90) }
    private val barFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(255, 30, 190, 170) }
    private val bigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 92f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val smallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(255, 215, 220, 235)
        textSize = 40f
        textAlign = Paint.Align.CENTER
    }

    fun markDirty() {
        dirty.set(true)
    }

    fun start() {
        remaining = DURATION_S
        shownSecond = -1
        running = true
        dirty.set(true)
        onStarted?.invoke()
    }

    fun cancel() {
        running = false
        dirty.set(true)
    }

    /** Retorna true no quadro em que a contagem termina. */
    fun update(dt: Float): Boolean {
        if (!running) return false
        remaining -= dt
        val sec = ceil(maxOf(0f, remaining)).toInt()
        if (sec != shownSecond) {
            shownSecond = sec
            dirty.set(true)
        }
        if (remaining <= 0f) {
            running = false
            onFinished?.invoke()
            return true
        }
        return false
    }

    fun bitmapIfDirty(): Bitmap? {
        if (!dirty.getAndSet(false)) return null
        val bmp = bitmap ?: Bitmap.createBitmap(TEX_W, TEX_H, Bitmap.Config.ARGB_8888).also { bitmap = it }
        bmp.eraseColor(Color.TRANSPARENT)
        if (!running) return bmp
        val c = Canvas(bmp)
        c.drawRoundRect(RectF(0f, 0f, TEX_W.toFloat(), TEX_H.toFloat()), 36f, 36f, bgPaint)
        c.drawText("Recentralizando em $shownSecond", TEX_W / 2f, 100f, bigPaint)
        c.drawText("Olhe para frente na posição desejada", TEX_W / 2f, 160f, smallPaint)
        val bar = RectF(80f, 190f, TEX_W - 80f, 218f)
        c.drawRoundRect(bar, 14f, 14f, barBg)
        val frac = (1f - remaining / DURATION_S).coerceIn(0f, 1f)
        if (frac > 0.01f) {
            c.drawRoundRect(RectF(bar.left, bar.top, bar.left + bar.width() * frac, bar.bottom), 14f, 14f, barFill)
        }
        return bmp
    }
}
