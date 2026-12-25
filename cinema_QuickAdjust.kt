package com.vrhub.proto

import android.content.Context
import kotlin.math.abs

/** Formatos de tela e níveis de zoom (tamanho angular em graus). */
object ScreenFormats {
    val NAMES = arrayOf("Imersivo", "Sala de TV", "Cinema")
    val ZOOMS = arrayOf(
        floatArrayOf(100f, 115f, 130f, 145f),
        floatArrayOf(65f, 75f, 85f, 95f),
        floatArrayOf(100f, 110f, 120f, 130f)
    )
    val DEFAULT_ANGLE = floatArrayOf(130f, 75f, 110f)
}

/** Ações rápidas do menu de olhar (lentes, zoom e formato), separadas por modo. Usar na thread principal. */
class QuickAdjust(
    private val context: Context,
    private val scene: CinemaScene,
    private val pxPerMm: Float,
    private val game: Boolean
) {
    private val prefs = context.getSharedPreferences("vrhub_cinema", Context.MODE_PRIVATE)
    private val prefix = if (game) "game_" else ""
    private var zoomBefore: Float? = null

    fun format(): Int {
        // Sem formato salvo, deduz pela tela atual para não alterar o que o usuário já ajustou
        val guess = if (scene.curvature >= 0.05f) 0 else if (scene.screenAngleDeg <= 97f) 1 else 2
        return prefs.getInt(prefix + "format", guess).coerceIn(0, 2)
    }

    fun selectFormat(next: Int) {
        cancelZoom()
        val old = format()
        if (next != old) {
            val edit = prefs.edit().putFloat(prefix + "angle_f$old", scene.screenAngleDeg)
            if (old == 0) edit.putFloat(prefix + "curve_f0", scene.curvature)
            edit.putInt(prefix + "format", next).apply()
            scene.screenAngleDeg = prefs.getFloat(prefix + "angle_f$next", ScreenFormats.DEFAULT_ANGLE[next])
            val curved = prefs.getFloat(prefix + "curve_f0", 0.5f)
            scene.curvature = if (next != 0) 0f else if (curved >= 0.05f) curved else 0.5f
        } else {
            prefs.edit().putInt(prefix + "format", next).apply()
        }
        CinemaSettings.save(context, scene, game)
    }

    /** Sentado = tela nivelada; Deitado = tela na direção do olhar. */
    fun setSeated(seated: Boolean) {
        scene.leveled = seated
        prefs.edit().putBoolean("seated", seated).apply()
        scene.requestRecenterCountdown()
    }

    /** Desfaz um zoom ainda não confirmado. */
    fun cancelZoom() {
        zoomBefore?.let { scene.screenAngleDeg = it }
        zoomBefore = null
    }

    /** Trata a ação do menu e atualiza os destaques e o painel. */
    fun handle(action: Int, panel: ControlPanel) {
        when (action) {
            in VrMenu.ACT_LENS until VrMenu.ACT_LENS + 3 -> panel.applyPreset(action - VrMenu.ACT_LENS)
            in VrMenu.ACT_ZOOM until VrMenu.ACT_ZOOM + 4 -> {
                if (zoomBefore == null) zoomBefore = scene.screenAngleDeg
                scene.screenAngleDeg = ScreenFormats.ZOOMS[format()][action - VrMenu.ACT_ZOOM]
            }
            VrMenu.ACT_ZOOM_OK -> {
                zoomBefore = null
                CinemaSettings.save(context, scene, game)
            }
            VrMenu.ACT_ZOOM_CANCEL -> cancelZoom()
            VrMenu.ACT_POSTURE -> setSeated(!scene.leveled)
            in VrMenu.ACT_DEPTH until VrMenu.ACT_DEPTH + 4 -> {
                scene.setDepthLevel(action - VrMenu.ACT_DEPTH)
                CinemaSettings.save(context, scene, game)
            }
            in VrMenu.ACT_FORMAT until VrMenu.ACT_FORMAT + 3 -> selectFormat(action - VrMenu.ACT_FORMAT)
        }
        panel.updateValues(panel.params)
        refresh(panel.params)
    }

    private fun refresh(params: CalibrationParams) {
        val ipd = params.separationPx / pxPerMm
        val presets = floatArrayOf(
            CalibrationParams.IPD_NEAR_MM, CalibrationParams.IPD_CENTER_MM, CalibrationParams.IPD_FAR_MM
        )
        val lens = presets.indexOfFirst { abs(it - ipd) < 0.5f }
        val f = format()
        val zoom = ScreenFormats.ZOOMS[f].indexOfFirst { abs(it - scene.screenAngleDeg) < 0.5f }
        scene.menu.setAdjust(lens, zoom, f, scene.leveled, scene.depthLevel())
    }
}
