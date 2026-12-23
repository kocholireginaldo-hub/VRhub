package com.vrhub.proto

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/**
 * Painel lateral compartilhado entre o Cinema (MainActivity) e o Modo Jogo (OverlayService).
 * [cinema] = null significa Modo Jogo: os controles de vídeo, captura e launcher não aparecem.
 */
class ControlPanel(
    private val context: Context,
    private val scene: CinemaScene,
    private val pxPerMm: Float,
    initialParams: CalibrationParams,
    private val cinema: CinemaActions?,
    private val onParams: (CalibrationParams) -> Unit,
    private val onChanged: () -> Unit,
    private val onHidePanel: () -> Unit
) {

    /** Ações que só existem no Cinema. */
    interface CinemaActions {
        fun pickVideo()
        fun seekBy(ms: Int)
        fun togglePlayPause()
        fun setLooping(loop: Boolean)
        fun startCapture()
        fun stopCapture()
        fun openLauncher()
        fun showTestPattern()
        fun toggleFps()
    }

    private class Slider(
        val seek: SeekBar, val label: TextView, val min: Float, val max: Float,
        val format: (Float) -> String, val read: () -> Float
    )

    var params = initialParams
        private set

    private val sliders = ArrayList<Slider>()
    private lateinit var radioCircle: RadioButton
    private lateinit var radioRounded: RadioButton
    private var checkLoop: CheckBox? = null
    private var syncing = false

    val view: ScrollView = build()

    /** Troca os parâmetros (ex.: recarregados do disco) e atualiza os controles. */
    fun updateValues(p: CalibrationParams) {
        params = p
        sync()
    }

    /** Preset de lentes: 0 = Perto, 1 = Centro, 2 = Longe. */
    fun applyPreset(index: Int) = preset(
        floatArrayOf(
            CalibrationParams.IPD_NEAR_MM, CalibrationParams.IPD_CENTER_MM, CalibrationParams.IPD_FAR_MM
        )[index]
    )

    fun toggleLoop() {
        checkLoop?.let { it.isChecked = !it.isChecked }
    }

    /** Atualiza todos os controles a partir dos valores atuais. */
    fun sync() {
        syncing = true
        for (s in sliders) {
            CalibrationController.setSeekProgress(s.seek, s.min, s.max, s.read())
            s.label.text = s.format(s.read())
        }
        if (params.maskShape == 0) radioCircle.isChecked = true else radioRounded.isChecked = true
        syncing = false
    }

    private fun apply(p: CalibrationParams) {
        params = p
        sync()
        onParams(p)
        onChanged()
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics
    ).toInt()

    private fun title(text: String, accent: Boolean = false) = TextView(context).apply {
        this.text = text
        setTextColor(if (accent) Color.parseColor("#03DAC6") else Color.WHITE)
        textSize = if (accent) 12f else 14f
        if (!accent) setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(6), 0, dp(4))
    }

    private fun btn(text: String, outlined: Boolean = false, click: () -> Unit) = Button(context).apply {
        this.text = text
        textSize = 11f
        isAllCaps = false
        minimumHeight = dp(36)
        if (outlined) setBackgroundColor(Color.parseColor("#333333"))
        setOnClickListener { click() }
    }

    private fun row(vararg buttons: Button) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        for (b in buttons) addView(b, LinearLayout.LayoutParams(0, dp(36), 1f))
    }

    private fun check(text: String, checked: Boolean, onCheck: (Boolean) -> Unit) = CheckBox(context).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 11f
        isChecked = checked
        setOnCheckedChangeListener { _, value -> onCheck(value) }
    }

    private fun slider(
        col: LinearLayout, min: Float, max: Float,
        format: (Float) -> String, read: () -> Float, write: (Float) -> Unit
    ) {
        val label = TextView(context).apply { setTextColor(Color.WHITE); textSize = 11f }
        val seek = SeekBar(context)
        col.addView(label)
        col.addView(seek)
        CalibrationController.bindSeekBar(seek, label, min, max, read(), format) {
            write(it)
            onChanged()
        }
        sliders.add(Slider(seek, label, min, max, format, read))
    }

    private fun calibSlider(
        col: LinearLayout, min: Float, max: Float,
        format: (Float) -> String, read: () -> Float, write: (Float) -> Unit
    ) = slider(col, min, max, format, read) {
        write(it)
        onParams(params)
    }

    private fun preset(ipdMm: Float) {
        val p = params.copyOf()
        p.separationPx = ipdMm * pxPerMm
        p.overlapPx = 0f
        p.cornerRadiusPx = 40f
        apply(p)
    }

    private fun build(): ScrollView {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val actions = cinema

        col.addView(title("VR Hub Calibration"))
        col.addView(title(if (actions != null) "Cinema" else "Tela do Jogo", accent = true))
        if (actions != null) {
            col.addView(btn("Escolher vídeo") { actions.pickVideo() })
            col.addView(row(
                btn("-10s", true) { actions.seekBy(-10_000) },
                btn("Play/Pausa", true) { actions.togglePlayPause() },
                btn("+10s", true) { actions.seekBy(10_000) }
            ))
        }
        col.addView(btn("Recentralizar tela") { scene.recenterRequested = true })
        col.addView(check("Rastrear cabeça", scene.trackingEnabled) { scene.trackingEnabled = it })

        slider(col, 1.5f, 15f, { "Tela: distância %.1f m".format(it) },
            { scene.screenDistance }) { scene.screenDistance = it }
        slider(col, 40f, 150f, { "Tela: tamanho %.0f°".format(it) },
            { scene.screenAngleDeg }) { scene.screenAngleDeg = it }
        slider(col, 0f, 1f, { "Tela: curvatura %.0f%%".format(it * 100f) },
            { scene.curvature }) { scene.curvature = it }
        slider(col, -0.3f, 0.6f, { "Lente k1: %.2f".format(it) }, { scene.k1 }) { scene.k1 = it }
        slider(col, -0.2f, 0.4f, { "Lente k2: %.2f".format(it) }, { scene.k2 }) { scene.k2 = it }
        if (actions != null) {
            val loop = check("Repetir vídeo (loop)", false) { actions.setLooping(it) }
            checkLoop = loop
            col.addView(loop)
        }
        slider(col, 60f, 120f, { "Campo de visão: %.0f°".format(it) }, { scene.fovDeg }) { scene.fovDeg = it }

        if (actions != null) {
            col.addView(title("Jogo (captura)", accent = true))
            col.addView(btn("Captura VR (jogo)") { actions.startCapture() })
            col.addView(btn("Parar captura", true) { actions.stopCapture() })
            col.addView(btn("Abrir Launcher") { actions.openLauncher() })
            col.addView(btn("Ver padrão de calibração", true) { actions.showTestPattern() })
        }

        col.addView(title("Presets IPD", accent = true))
        col.addView(row(
            btn("Perto", true) { preset(CalibrationParams.IPD_NEAR_MM) },
            btn("Centro", true) { preset(CalibrationParams.IPD_CENTER_MM) },
            btn("Longe", true) { preset(CalibrationParams.IPD_FAR_MM) }
        ))

        calibSlider(col, 0.1f, 2.0f, { "Escala: %.2f".format(it) }, { params.scale }) { params.scale = it }
        calibSlider(col, 0f, 1600f, { "Separação: %.0f px".format(it) },
            { params.separationPx }) { params.separationPx = it }
        calibSlider(col, -200f, 200f, { "Pos. Vertical: %.0f".format(it) },
            { params.verticalOffsetPx }) { params.verticalOffsetPx = it }
        calibSlider(col, 200f, 1200f, { "Largura: %.0f".format(it) },
            { params.windowWidthPx }) { params.windowWidthPx = it }
        calibSlider(col, 200f, 1200f, { "Altura: %.0f".format(it) },
            { params.windowHeightPx }) { params.windowHeightPx = it }
        calibSlider(col, 0.95f, 1.05f, { "Escala Esq: %.3f".format(it) },
            { params.scaleLeft }) { params.scaleLeft = it }
        calibSlider(col, 0.95f, 1.05f, { "Escala Dir: %.3f".format(it) },
            { params.scaleRight }) { params.scaleRight = it }

        col.addView(title("Formato Máscara", accent = true))
        val group = RadioGroup(context).apply { orientation = LinearLayout.HORIZONTAL }
        radioCircle = RadioButton(context).apply {
            text = "Círculo"; setTextColor(Color.WHITE); textSize = 11f; id = View.generateViewId()
        }
        radioRounded = RadioButton(context).apply {
            text = "Ret. Ard."; setTextColor(Color.WHITE); textSize = 11f; id = View.generateViewId()
        }
        group.addView(radioCircle)
        group.addView(radioRounded)
        if (params.maskShape == 0) radioCircle.isChecked = true else radioRounded.isChecked = true
        group.setOnCheckedChangeListener { _, checkedId ->
            if (!syncing) {
                params.maskShape = if (checkedId == radioCircle.id) 0 else 1
                onParams(params)
                onChanged()
            }
        }
        col.addView(group)

        col.addView(TextView(context).apply {
            text = "px/mm: %.2f".format(pxPerMm)
            setTextColor(Color.parseColor("#888888"))
            textSize = 10f
            setPadding(0, dp(4), 0, 0)
        })

        if (actions != null) col.addView(btn("Toggle FPS") { actions.toggleFps() })
        col.addView(btn("Esconder Painel") { onHidePanel() })
        val profiles = ProfileManager(context)
        col.addView(btn("Salvar Perfil") {
            toast(if (profiles.saveVisorProfile(params)) "Perfil salvo" else "Erro ao salvar")
        })
        col.addView(btn("Carregar Perfil") {
            val loaded = profiles.loadVisorProfile()
            if (loaded != null) {
                apply(loaded)
                toast("Perfil carregado")
            } else {
                toast("Nenhum perfil salvo")
            }
        })
        col.addView(btn("Reset", true) {
            apply(CalibrationParams.createPreset(CalibrationParams.IPD_CENTER_MM, pxPerMm))
        })

        return ScrollView(context).apply {
            setBackgroundColor(Color.parseColor("#CC000000"))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(col)
        }
    }

    private fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
}
