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
        const val ACT_SETTINGS = 13
        const val ACT_LENS_PAGE = 14
        const val ACT_ZOOM_PAGE = 15
        const val ACT_FORMAT_PAGE = 16
        const val ACT_POSTURE = 17
        const val ACT_DEPTH_PAGE = 18
        const val ACT_LENS = 20   // 20..22
        const val ACT_ZOOM = 30   // 30..33
        const val ACT_FORMAT = 40 // 40..42
        const val ACT_DEPTH = 60  // 60..63
        const val ACT_ZOOM_OK = 50
        const val ACT_ZOOM_CANCEL = 51

        private const val PAGE_MAIN = 0
        private const val PAGE_SETTINGS = 1
        private const val PAGE_LENS = 2
        private const val PAGE_ZOOM = 3
        private const val PAGE_FORMAT = 4
        private const val PAGE_DEPTH = 5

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
        El(ACT_SETTINGS, 0.29f, 0.03f, 0.26f, 0.17f),
        El(ACT_RECENTER, 0.60f, 0.03f, 0.26f, 0.17f, RECENTER_DWELL_S),
        El(ACT_SEEK, 0.06f, 0.28f, 0.88f, 0.12f),
        El(ACT_BACK, 0.05f, 0.54f, 0.18f, 0.20f),
        El(ACT_PLAY, 0.26f, 0.54f, 0.26f, 0.20f),
        El(ACT_FWD, 0.55f, 0.54f, 0.18f, 0.20f),
        El(ACT_LOOP, 0.76f, 0.54f, 0.19f, 0.20f),
        El(ACT_VOLUME, 0.30f, 0.82f, 0.64f, 0.10f)
    )

    /** Menu do Modo Jogo (sem controles de vídeo). */
    @Volatile var compact = false

    private val close = El(ACT_CLOSE, 0.88f, 0.03f, 0.10f, 0.17f)
    private val back = El(ACT_BACK, 0.03f, 0.03f, 0.24f, 0.17f)

    private fun adjustRow() = listOf(
        El(ACT_LENS_PAGE, 0.04f, 0.28f, 0.22f, 0.28f),
        El(ACT_ZOOM_PAGE, 0.285f, 0.28f, 0.22f, 0.28f),
        El(ACT_FORMAT_PAGE, 0.53f, 0.28f, 0.22f, 0.28f),
        El(ACT_DEPTH_PAGE, 0.775f, 0.28f, 0.185f, 0.28f)
    )

    private fun optionRow(first: Int) =
        (0..2).map { El(first + it, 0.04f + it * 0.31f, 0.34f, 0.30f, 0.34f) }

    private val compactElements = adjustRow() + listOf(
        close,
        El(ACT_RECENTER, 0.04f, 0.62f, 0.45f, 0.30f, RECENTER_DWELL_S),
        El(ACT_HIDE, 0.51f, 0.62f, 0.45f, 0.30f)
    )
    private val settingsElements = adjustRow() + listOf(close, back)
    private val depthElements = (0..3).map { El(ACT_DEPTH + it, 0.04f + it * 0.235f, 0.34f, 0.215f, 0.34f) } +
        listOf(close, back)
    private val lensElements = optionRow(ACT_LENS) + listOf(close, back)
    // Ordem na tela: Sala de TV, Cinema, Imersivo
    private val formatElements = intArrayOf(1, 2, 0).mapIndexed { col, mode ->
        El(ACT_FORMAT + mode, 0.04f + col * 0.31f, 0.28f, 0.30f, 0.30f)
    } + listOf(close, back, El(ACT_POSTURE, 0.20f, 0.64f, 0.60f, 0.28f))
    private val zoomElements = (0..3).map { El(ACT_ZOOM + it, 0.04f + it * 0.235f, 0.28f, 0.215f, 0.28f) } +
        listOf(
            close, back,
            El(ACT_ZOOM_OK, 0.04f, 0.62f, 0.45f, 0.30f),
            El(ACT_ZOOM_CANCEL, 0.51f, 0.62f, 0.45f, 0.30f)
        )

    @Volatile private var page = PAGE_MAIN
    @Volatile private var zoomPending = false
    @Volatile private var lensSel = -1
    @Volatile private var zoomSel = -1
    @Volatile private var formatSel = 0
    @Volatile private var seated = true
    @Volatile private var depthSel = 0
    private var blockNext = false

    private fun elements(): List<El> = when (page) {
        PAGE_SETTINGS -> settingsElements
        PAGE_LENS -> lensElements
        PAGE_ZOOM -> zoomElements
        PAGE_FORMAT -> formatElements
        PAGE_DEPTH -> depthElements
        else -> if (compact) compactElements else openElements
    }

    /** Destaques das opções atuais (vem da thread principal). */
    fun setAdjust(lens: Int, zoom: Int, format: Int, seated: Boolean, depth: Int = 0) {
        this.seated = seated
        depthSel = depth
        lensSel = lens
        zoomSel = zoom
        formatSel = format
        dirty.set(true)
    }

    private fun cancelPendingZoom() {
        if (zoomPending) {
            zoomPending = false
            onAction?.invoke(ACT_ZOOM_CANCEL, 0f)
        }
    }

    /** Troca de página: o item sob o olhar só conta depois que o olhar sair dele. */
    private fun openPage(p: Int) {
        page = p
        currentId = -1
        dwell = 0f
        blockNext = true
        dirty.set(true)
    }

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
        cancelPendingZoom()
        page = PAGE_MAIN
        blockNext = false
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
            blockNext = false
            return
        }

        if (el.id != currentId) {
            currentId = el.id
            dwell = 0f
            consumed = blockNext
            blockNext = false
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
        val list = if (state == STATE_OPEN) elements() else listOf(menuButton)
        for (e in list) {
            if (px >= e.x && px <= e.x + e.w && py >= e.y && py <= e.y + e.h) return e
        }
        return null
    }

    private fun fire(el: El, px: Float) {
        when (el.id) {
            ACT_MENU -> {
                setState(STATE_OPEN)
                onAction?.invoke(ACT_MENU, 0f) // atualiza os destaques
            }
            ACT_CLOSE -> setState(STATE_HIDDEN)
            ACT_SETTINGS -> openPage(PAGE_SETTINGS)
            ACT_LENS_PAGE -> openPage(PAGE_LENS)
            ACT_ZOOM_PAGE -> openPage(PAGE_ZOOM)
            ACT_FORMAT_PAGE -> openPage(PAGE_FORMAT)
            ACT_DEPTH_PAGE -> openPage(PAGE_DEPTH)
            ACT_BACK -> if (page == PAGE_MAIN) {
                onAction?.invoke(ACT_BACK, 0f) // no menu principal é o -10s do vídeo
            } else {
                cancelPendingZoom()
                openPage(if (page == PAGE_SETTINGS || compact) PAGE_MAIN else PAGE_SETTINGS)
            }
            ACT_ZOOM_OK, ACT_ZOOM_CANCEL -> {
                zoomPending = false
                onAction?.invoke(el.id, 0f)
                openPage(if (compact) PAGE_MAIN else PAGE_SETTINGS)
            }
            ACT_SEEK, ACT_VOLUME -> {
                val frac = ((px - el.x) / el.w).coerceIn(0f, 1f)
                onAction?.invoke(el.id, frac)
            }
            else -> {
                if (el.id in ACT_ZOOM until ACT_ZOOM + 4) zoomPending = true
                onAction?.invoke(el.id, 0f)
            }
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
        // Reduz a fonte quando o texto não cabe no botão
        textPaint.textSize = 62f
        val avail = r.width() - 32f
        val w = textPaint.measureText(text)
        if (w > avail) textPaint.textSize = 62f * avail / w
        drawLabel(c, r, text, textPaint)
        textPaint.textSize = 62f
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

    private fun elementOf(id: Int): El = elements().first { it.id == id }

    private fun caption(id: Int): String = when (id) {
        ACT_CLOSE -> "X"
        ACT_BACK -> "Voltar"
        ACT_LENS_PAGE -> "Lentes"
        ACT_ZOOM_PAGE -> "Zoom"
        ACT_FORMAT_PAGE -> "Modo"
        ACT_DEPTH_PAGE -> "3D"
        ACT_POSTURE -> if (seated) "Sentado" else "Deitado"
        ACT_HIDE -> "Ocultar VR"
        ACT_ZOOM_OK -> "Confirmar"
        ACT_ZOOM_CANCEL -> "Cancelar"
        in ACT_LENS until ACT_LENS + 3 -> arrayOf("Perto", "Centro", "Longe")[id - ACT_LENS]
        in ACT_ZOOM until ACT_ZOOM + 4 ->
            "%.0f°".format(ScreenFormats.ZOOMS[formatSel][id - ACT_ZOOM])
        in ACT_FORMAT until ACT_FORMAT + 3 -> ScreenFormats.NAMES[id - ACT_FORMAT]
        in ACT_DEPTH until ACT_DEPTH + 4 -> arrayOf("Desligado", "Suave", "Médio", "Forte")[id - ACT_DEPTH]
        else -> ""
    }

    private fun drawPage(c: Canvas) {
        for (e in elements()) {
            if (e.id == ACT_RECENTER) {
                drawRecenterButton(c, e)
                continue
            }
            val active = e.id == ACT_LENS + lensSel || e.id == ACT_ZOOM + zoomSel ||
                e.id == ACT_FORMAT + formatSel || e.id == ACT_DEPTH + depthSel
            drawButton(c, e, caption(e.id), active)
        }
    }

    fun bitmapIfDirty(): Bitmap? {
        if (!dirty.getAndSet(false)) return null
        val bmp = bitmap ?: Bitmap.createBitmap(TEX_W, TEX_H, Bitmap.Config.ARGB_8888).also { bitmap = it }
        bmp.eraseColor(Color.TRANSPARENT)
        val c = Canvas(bmp)
        when (state) {
            STATE_BUTTON -> drawButton(c, menuButton, "Menu", false)
            STATE_OPEN -> {
                c.drawRoundRect(RectF(0f, 0f, TEX_W.toFloat(), TEX_H.toFloat()), 40f, 40f, panelPaint)
                if (page != PAGE_MAIN || compact) {
                    drawPage(c)
                } else {
                    drawButton(c, elementOf(ACT_CLOSE), "X", false)
                    drawButton(c, elementOf(ACT_HOME), "Início", false)
                    drawButton(c, elementOf(ACT_SETTINGS), "Ajustes", false)
                    drawRecenterButton(c, elementOf(ACT_RECENTER))
                    // Tempo do vídeo entre a barra e os botões (o topo agora tem "Ajustes")
                    c.drawText("${fmt(posSec)} / ${fmt(durSec)}", 0.06f * TEX_W, 0.505f * TEX_H, timePaint)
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
