package com.vrhub.proto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tela inicial do VR Hub: abas Cinema e Jogos, com vídeos e atalhos de apps escolhida pelo olhar (segurar a bolinha ~1,4 s).
 * update() roda na thread do GL; setItems()/setThumb() vêm de outras threads.
 */
class VrLauncher {

    companion object {
        const val TEX_W = 2048
        const val TEX_H = 1152
        const val DWELL_S = 1.4f

        const val ACT_OPEN = 1
        const val ACT_PICK = 2
        const val ACT_CALIB = 3
        const val ACT_TAB = 4
        const val ACT_FOLDERS = 5
        private const val ID_TAB = 30 // 30 = Cinema, 31 = Jogos
        private const val ID_FOLDERS = 32
        private const val ID_PREV = 20
        private const val ID_NEXT = 21
        private const val ID_PICK = 22
        private const val ID_CALIB = 23
        private const val ID_TILE = 100

        private const val COLS = 4
        private const val ROWS = 2
        private const val PER_PAGE = COLS * ROWS
    }

    private class El(val id: Int, val x: Float, val y: Float, val w: Float, val h: Float)

    @Volatile var tab = AppLibrary.TAB_CINEMA

    var onAction: ((Int, Int) -> Unit)? = null
    var onNeedThumbs: ((List<VideoItem>) -> Unit)? = null

    val hover = FloatArray(4)
    var dwell = 0f
        private set

    @Volatile private var items: List<VideoItem> = emptyList()
    @Volatile private var page = 0
    @Volatile var statusText = "Carregando vídeos..."
    private val thumbs = ConcurrentHashMap<String, Bitmap>()
    private val pending = ConcurrentHashMap<String, Boolean>()

    private val dirty = AtomicBoolean(true)
    private var bitmap: Bitmap? = null
    private var currentId = -1
    private var consumed = false

    private val bgPaint = Paint().apply { color = Color.rgb(9, 11, 18) }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 35, 50) }
    private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(52, 58, 78) }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 84f
        typeface = Typeface.DEFAULT_BOLD
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 38f
        typeface = Typeface.DEFAULT_BOLD
    }
    private val smallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(255, 200, 205, 220)
        textSize = 32f
    }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 40f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    private val plusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 100f
        textAlign = Paint.Align.CENTER
    }

    fun markDirty() {
        dirty.set(true)
    }

    fun setItems(list: List<VideoItem>) {
        items = list
        page = 0
        statusText = if (list.isEmpty()) "Nenhum vídeo encontrado no aparelho" else ""
        dirty.set(true)
        requestVisibleThumbs()
    }

    fun setThumb(key: String, bmp: Bitmap) {
        thumbs[key] = bmp
        dirty.set(true)
    }

    private fun pageCount(): Int = maxOf(1, (items.size + PER_PAGE - 1) / PER_PAGE)

    private fun visibleItems(): List<VideoItem> {
        val all = items
        val start = page * PER_PAGE
        if (start >= all.size) return emptyList()
        return all.subList(start, minOf(start + PER_PAGE, all.size))
    }

    private fun requestVisibleThumbs() {
        val need = visibleItems().filter {
            val k = it.uri.toString()
            !thumbs.containsKey(k) && pending.putIfAbsent(k, true) == null
        }
        if (need.isNotEmpty()) onNeedThumbs?.invoke(need)
    }

    // ---------- geometria (coordenadas do painel, y para baixo) ----------

    private fun tile(i: Int): El {
        val c = i % COLS
        val r = i / COLS
        return El(ID_TILE + i, 0.03f + c * 0.24f, 0.15f + r * 0.36f, 0.225f, 0.33f)
    }

    private val prevBtn = El(ID_PREV, 0.03f, 0.89f, 0.15f, 0.085f)
    private val nextBtn = El(ID_NEXT, 0.20f, 0.89f, 0.15f, 0.085f)
    private val pickBtn = El(ID_PICK, 0.50f, 0.89f, 0.24f, 0.085f)
    private val calibBtn = El(ID_CALIB, 0.76f, 0.89f, 0.21f, 0.085f)

    private val cinemaTab = El(ID_TAB, 0.22f, 0.025f, 0.18f, 0.10f)
    private val gamesTab = El(ID_TAB + 1, 0.42f, 0.025f, 0.18f, 0.10f)
    private val foldersBtn = El(ID_FOLDERS, 0.76f, 0.025f, 0.21f, 0.10f)

    private fun elements(): List<El> {
        val list = ArrayList<El>()
        for (i in visibleItems().indices) list.add(tile(i))
        if (page > 0) list.add(prevBtn)
        if (page < pageCount() - 1) list.add(nextBtn)
        list.add(cinemaTab)
        list.add(gamesTab)
        if (tab == AppLibrary.TAB_CINEMA) {
            list.add(pickBtn)
            list.add(foldersBtn)
        }
        list.add(calibBtn)
        return list
    }

    fun update(px: Float, py: Float, dt: Float) {
        hover[0] = 0f
        hover[1] = 0f
        hover[2] = 0f
        hover[3] = 0f

        var el: El? = null
        if (px in 0f..1f && py in 0f..1f) {
            for (e in elements()) {
                if (px >= e.x && px <= e.x + e.w && py >= e.y && py <= e.y + e.h) {
                    el = e
                    break
                }
            }
        }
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
            dwell += dt / DWELL_S
        }
        if (!consumed) {
            hover[0] = el.x
            hover[1] = el.y
            hover[2] = el.w
            hover[3] = el.h
            if (dwell >= 1f) {
                consumed = true
                dwell = 0f
                fire(el)
            }
        }
    }

    private fun fire(el: El) {
        when {
            el.id >= ID_TILE -> {
                val index = page * PER_PAGE + (el.id - ID_TILE)
                onAction?.invoke(ACT_OPEN, index)
            }
            el.id == ID_TAB || el.id == ID_TAB + 1 -> onAction?.invoke(ACT_TAB, el.id - ID_TAB)
            el.id == ID_FOLDERS -> onAction?.invoke(ACT_FOLDERS, 0)
            el.id == ID_PREV -> changePage(-1)
            el.id == ID_NEXT -> changePage(1)
            el.id == ID_PICK -> onAction?.invoke(ACT_PICK, 0)
            el.id == ID_CALIB -> onAction?.invoke(ACT_CALIB, 0)
        }
    }

    private fun changePage(delta: Int) {
        page = (page + delta).coerceIn(0, pageCount() - 1)
        currentId = -1
        dirty.set(true)
        requestVisibleThumbs()
    }

    fun itemAt(index: Int): VideoItem? = items.getOrNull(index)

    // ---------- desenho ----------

    private fun rectOf(e: El): RectF =
        RectF(e.x * TEX_W, e.y * TEX_H, (e.x + e.w) * TEX_W, (e.y + e.h) * TEX_H)

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).toInt()
        val h = s / 3600
        val m = (s % 3600) / 60
        val ss = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, ss) else "%d:%02d".format(m, ss)
    }

    private fun drawButton(c: Canvas, e: El, text: String) {
        val r = rectOf(e)
        c.drawRoundRect(r, 26f, 26f, btnPaint)
        val y = r.centerY() - (centerPaint.descent() + centerPaint.ascent()) / 2f
        c.drawText(text, r.centerX(), y, centerPaint)
    }

    fun bitmapIfDirty(): Bitmap? {
        if (!dirty.getAndSet(false)) return null
        val bmp = bitmap ?: Bitmap.createBitmap(TEX_W, TEX_H, Bitmap.Config.ARGB_8888).also { bitmap = it }
        val c = Canvas(bmp)
        c.drawRect(0f, 0f, TEX_W.toFloat(), TEX_H.toFloat(), bgPaint)
        c.drawText("VR Hub", 0.03f * TEX_W, 0.105f * TEX_H, titlePaint)
        drawButton(c, cinemaTab, if (tab == AppLibrary.TAB_CINEMA) "● Cinema" else "Cinema")
        drawButton(c, gamesTab, if (tab == AppLibrary.TAB_GAMES) "● Jogos" else "Jogos")
        if (tab == AppLibrary.TAB_CINEMA) drawButton(c, foldersBtn, "Pastas")

        val vis = visibleItems()
        for ((i, item) in vis.withIndex()) {
            val e = tile(i)
            val r = rectOf(e)
            c.drawRoundRect(r, 22f, 22f, tilePaint)
            val thumbRect = RectF(r.left + 10f, r.top + 10f, r.right - 10f, r.top + 10f + (r.width() - 20f) * 9f / 16f)
            val thumb = thumbs[item.uri.toString()]
            val scheme = item.uri.scheme
            if (scheme == "add") {
                c.drawRoundRect(thumbRect, 14f, 14f, btnPaint)
                c.drawText("+", thumbRect.centerX(), thumbRect.centerY() + 30f, plusPaint)
            } else if (scheme == "app" && thumb != null) {
                // Ícone do app centralizado, sem cortar
                val half = thumbRect.height() * 0.4f
                val cx = thumbRect.centerX()
                val cy = thumbRect.centerY()
                c.drawBitmap(thumb, null, RectF(cx - half, cy - half, cx + half, cy + half), null)
            } else if (thumb != null) {
                val srcW = thumb.width.toFloat()
                val srcH = thumb.height.toFloat()
                val dstRatio = thumbRect.width() / thumbRect.height()
                val srcRatio = srcW / srcH
                val src = if (srcRatio > dstRatio) {
                    val w = (srcH * dstRatio).toInt()
                    val left = ((srcW - w) / 2f).toInt()
                    Rect(left, 0, left + w, thumb.height)
                } else {
                    val h = (srcW / dstRatio).toInt()
                    val top = ((srcH - h) / 2f).toInt()
                    Rect(0, top, thumb.width, top + h)
                }
                c.drawBitmap(thumb, src, thumbRect, null)
            } else {
                c.drawRoundRect(thumbRect, 14f, 14f, btnPaint)
            }
            if (item.durationMs > 0) c.drawText(fmt(item.durationMs), thumbRect.right - 110f, thumbRect.bottom - 14f, smallPaint)
            val maxW = r.width() - 24f
            val title = TextUtils.ellipsize(item.title, android.text.TextPaint(textPaint), maxW, TextUtils.TruncateAt.END)
            c.drawText(title.toString(), r.left + 12f, thumbRect.bottom + 52f, textPaint)
        }

        if (statusText.isNotEmpty()) {
            c.drawText(statusText, 0.05f * TEX_W, 0.45f * TEX_H, textPaint)
        }

        if (page > 0) drawButton(c, prevBtn, "< Anterior")
        if (page < pageCount() - 1) drawButton(c, nextBtn, "Próxima >")
        c.drawText("${page + 1}/${pageCount()}", 0.37f * TEX_W, 0.945f * TEX_H, smallPaint)
        if (tab == AppLibrary.TAB_CINEMA) drawButton(c, pickBtn, "Escolher arquivo")
        drawButton(c, calibBtn, "Calibração")
        return bmp
    }
}
