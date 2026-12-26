package com.vrhub.proto

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
 * [cinema] = null significa Modo Jogo: a seção de vídeo e captura não aparece.
 */
class ControlPanel(
    private val context: Context,
    private val scene: CinemaScene,
    private val pxPerMm: Float,
    initialParams: CalibrationParams,
    private val quick: QuickAdjust,
    private val cinema: CinemaActions?,
    private val onParams: (CalibrationParams) -> Unit,
    private val onChanged: () -> Unit,
    private val onHidePanel: () -> Unit,
    private val onGuide: () -> Unit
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
        fun editFolders()
        fun showTestPattern()
        fun toggleFps()
    }

    private class Slider(
        val seek: SeekBar, val label: TextView, val min: Float, val max: Float,
        val format: (Float) -> String, val read: () -> Float
    )

    var params = initialParams
        private set

    private val ui = context.getSharedPreferences("vrhub_ui", Context.MODE_PRIVATE)
    private val sliders = ArrayList<Slider>()
    private val summaries = ArrayList<() -> Unit>()
    private val modeButtons = ArrayList<Button>()
    private lateinit var postureButton: Button
    private lateinit var radioCircle: RadioButton
    private lateinit var radioRounded: RadioButton
    private var checkLoop: CheckBox? = null
    private var captureButton: Button? = null
    private var fpsOn = false
    private var syncing = false

    val view: LinearLayout = build()

    init {
        refreshState()
    }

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
        refreshState()
    }

    private fun refreshState() {
        val mode = quick.format()
        for (b in modeButtons) tint(b, b.tag == mode)
        postureButton.text = if (scene.leveled) "Sentado (tela nivelada)" else "Deitado (segue o olhar)"
        captureButton?.text = if (OverlayService.running) "Parar captura" else "Abrir jogo"
        for (update in summaries) update()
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

    private fun tint(b: Button, active: Boolean) {
        b.background = GradientDrawable().apply {
            cornerRadius = dp(6).toFloat()
            setColor(Color.parseColor(if (active) "#00897B" else "#333333"))
            setStroke(dp(1), Color.parseColor("#111111"))
        }
    }

    private fun text(value: String, size: Float = 11f) = TextView(context).apply {
        text = value
        setTextColor(Color.WHITE)
        textSize = size
    }

    private fun btn(label: String, click: () -> Unit) = Button(context).apply {
        text = label
        textSize = 11f
        isAllCaps = false
        setTextColor(Color.WHITE)
        minHeight = 0
        minimumHeight = 0
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(2), 0, dp(2), 0)
        tint(this, false)
        setOnClickListener { click() }
    }

    private fun full(col: LinearLayout, v: View) =
        col.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(32)))

    private fun row(col: LinearLayout, vararg buttons: Button) {
        val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for (b in buttons) line.addView(b, LinearLayout.LayoutParams(0, dp(32), 1f))
        col.addView(line)
    }

    private fun check(label: String, checked: Boolean, onCheck: (Boolean) -> Unit) = CheckBox(context).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 11f
        isChecked = checked
        setOnCheckedChangeListener { _, value -> onCheck(value) }
    }

    /** Seção retrátil; o estado aberto/fechado fica salvo à parte do perfil de calibração. */
    private fun section(
        parent: LinearLayout, key: String, title: String, openByDefault: Boolean, summary: () -> String
    ): LinearLayout {
        var open = ui.getBoolean("open_$key", openByDefault)
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val header = text("", 12f).apply {
            setTextColor(Color.parseColor("#03DAC6"))
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(9), 0, dp(7))
        }
        val update = {
            val info = summary()
            header.text = (if (open) "▾ " else "▸ ") + title + if (info.isEmpty()) "" else "  ·  $info"
            body.visibility = if (open) View.VISIBLE else View.GONE
        }
        header.setOnClickListener {
            open = !open
            ui.edit().putBoolean("open_$key", open).apply()
            update()
        }
        summaries.add(update)
        parent.addView(header)
        parent.addView(body)
        return body
    }

    private fun slider(
        col: LinearLayout, min: Float, max: Float,
        format: (Float) -> String, read: () -> Float, write: (Float) -> Unit
    ) {
        val label = text("")
        val seek = SeekBar(context)
        col.addView(label)
        col.addView(seek)
        CalibrationController.bindSeekBar(seek, label, min, max, read(), format) {
            write(it)
            onChanged()
            for (update in summaries) update()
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

    private fun lensName(): String {
        val ipd = params.separationPx / pxPerMm
        return when {
            kotlin.math.abs(ipd - CalibrationParams.IPD_NEAR_MM) < 0.5f -> "Perto"
            kotlin.math.abs(ipd - CalibrationParams.IPD_CENTER_MM) < 0.5f -> "Centro"
            kotlin.math.abs(ipd - CalibrationParams.IPD_FAR_MM) < 0.5f -> "Longe"
            else -> "%.0f px".format(params.separationPx)
        }
    }

    private fun build(): LinearLayout {
        val actions = cinema
        val profiles = ProfileManager(context)

        // Topo fixo
        val top = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val hide = btn("Esconder") { onHidePanel() }
        if (actions != null) {
            lateinit var fps: Button
            fps = btn("FPS: off") {
                actions.toggleFps()
                fpsOn = !fpsOn
                fps.text = if (fpsOn) "FPS: on" else "FPS: off"
                tint(fps, fpsOn)
            }
            row(top, hide, fps)
        } else {
            row(top, hide)
        }
        row(top,
            btn("Salvar") {
                toast(if (profiles.saveVisorProfile(params)) "Perfil salvo" else "Erro ao salvar")
            },
            btn("Carregar") {
                val loaded = profiles.loadVisorProfile()
                if (loaded != null) {
                    apply(loaded)
                    toast("Perfil carregado")
                } else {
                    toast("Nenhum perfil salvo")
                }
            }
        )

        full(top, btn("Guia de uso") { onGuide() })

        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        // Sempre visível
        col.addView(text("Modo", 12f))
        for (mode in intArrayOf(1, 2, 0)) {
            val b = btn(ScreenFormats.NAMES[mode]) {
                quick.selectFormat(mode)
                sync()
            }
            b.tag = mode
            modeButtons.add(b)
            full(col, b)
        }
        postureButton = btn("") {
            quick.setSeated(!scene.leveled)
            refreshState()
        }
        full(col, postureButton)
        slider(col, 40f, 150f, { "Tamanho da tela: %.0f°".format(it) },
            { scene.screenAngleDeg }) { scene.screenAngleDeg = it }
        full(col, btn("Recentralizar tela") { scene.recenterRequested = true })

        if (actions != null) {
            val media = section(col, "media", "Vídeo e Captura", true) {
                if (checkLoop?.isChecked == true) "Loop on" else "Loop off"
            }
            full(media, btn("Escolher vídeo") { actions.pickVideo() })
            row(media,
                btn("-10s") { actions.seekBy(-10_000) },
                btn("Play/Pausa") { actions.togglePlayPause() },
                btn("+10s") { actions.seekBy(10_000) }
            )
            val loop = check("Repetir vídeo (loop)", false) {
                actions.setLooping(it)
                for (update in summaries) update()
            }
            checkLoop = loop
            media.addView(loop)
            val capture = btn("Abrir jogo") {
                if (OverlayService.running) actions.stopCapture() else actions.startCapture()
                view.postDelayed({ refreshState() }, 700)
            }
            captureButton = capture
            full(media, capture)
            full(media, btn("Abrir Launcher") { actions.openLauncher() })
            full(media, btn("Pastas de vídeos") { actions.editFolders() })
        }

        val optics = section(col, "optics", "Tela e Óptica", false) {
            "%.0f° · IPD %s".format(scene.fovDeg, lensName())
        }
        row(optics, btn("Perto") { applyPreset(0) }, btn("Centro") { applyPreset(1) }, btn("Longe") { applyPreset(2) })
        slider(optics, 60f, 120f, { "Campo de visão (FOV): %.0f°".format(it) },
            { scene.fovDeg }) { scene.fovDeg = it }
        calibSlider(optics, 0.1f, 2.0f, { "Escala: %.2f".format(it) }, { params.scale }) { params.scale = it }
        slider(optics, 1.5f, 15f, { "Distância: %.1f m".format(it) },
            { scene.screenDistance }) { scene.screenDistance = it }
        slider(optics, 0f, 1f, { "Curvatura: %.0f%%".format(it * 100f) },
            { scene.curvature }) { scene.curvature = it }

        val depth3d = section(col, "depth3d", "3D (profundidade)", false) {
            if (scene.depthIntensity > 0.05f) "ligado %.0f%%".format(scene.depthIntensity * 100f) else "desligado"
        }
        depth3d.addView(text("Experimental: estima a profundidade de vídeos e jogos 2D.", 10f).apply {
            setTextColor(Color.GRAY)
        })
        depth3d.addView(check("IA de profundidade (baixa 33 MB na 1ª vez)", scene.depthUseAi) {
            scene.depthUseAi = it
            onChanged()
        })
        slider(depth3d, 0f, 2f, { if (it < 0.05f) "3D: desligado" else "3D: intensidade %.0f%%".format(it * 100f) },
            { scene.depthIntensity }) { scene.depthIntensity = it }
        slider(depth3d, 0f, 1f, { "Plano da tela (convergência): %.0f%%".format(it * 100f) },
            { scene.depthConvergence }) { scene.depthConvergence = it }
        slider(depth3d, 0f, 1f, { "Suavidade das bordas: %.0f%%".format(it * 100f) },
            { scene.depthSoftness }) { scene.depthSoftness = it }
        slider(depth3d, 0f, 1f, { "Reduzir o 3D em movimento: %.0f%%".format(it * 100f) },
            { scene.depthMotionCut }) { scene.depthMotionCut = it }

        val fine = section(col, "fine", "Calibração fina", false) { "" }
        calibSlider(fine, 200f, 1200f, { "Largura: %.0f".format(it) },
            { params.windowWidthPx }) { params.windowWidthPx = it }
        calibSlider(fine, 200f, 1200f, { "Altura: %.0f".format(it) },
            { params.windowHeightPx }) { params.windowHeightPx = it }
        calibSlider(fine, -200f, 200f, { "Pos. vertical: %.0f".format(it) },
            { params.verticalOffsetPx }) { params.verticalOffsetPx = it }
        calibSlider(fine, 0f, 1600f, { "Separação: %.0f px".format(it) },
            { params.separationPx }) { params.separationPx = it }
        calibSlider(fine, 0.95f, 1.05f, { "Escala Esq: %.3f".format(it) },
            { params.scaleLeft }) { params.scaleLeft = it }
        calibSlider(fine, 0.95f, 1.05f, { "Escala Dir: %.3f".format(it) },
            { params.scaleRight }) { params.scaleRight = it }
        val group = RadioGroup(context).apply { orientation = LinearLayout.HORIZONTAL }
        radioCircle = RadioButton(context).apply {
            text = "Círculo"; setTextColor(Color.WHITE); textSize = 11f; id = View.generateViewId()
        }
        radioRounded = RadioButton(context).apply {
            text = "Ret. Arred."; setTextColor(Color.WHITE); textSize = 11f; id = View.generateViewId()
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
        fine.addView(group)
        slider(fine, -0.3f, 0.6f, { "Lente k1: %.2f".format(it) }, { scene.k1 }) { scene.k1 = it }
        slider(fine, -0.2f, 0.4f, { "Lente k2: %.2f".format(it) }, { scene.k2 }) { scene.k2 = it }
        fine.addView(text("px/mm: %.2f".format(pxPerMm), 10f).apply { setTextColor(Color.GRAY) })

        val diag = section(col, "diag", "Diagnóstico", false) { "" }
        diag.addView(check("Rastrear cabeça", scene.trackingEnabled) { scene.trackingEnabled = it })
        if (actions != null) full(diag, btn("Ver padrão de calibração") { actions.showTestPattern() })
        // Confirmação no próprio botão: o segundo toque precisa vir em até 3 segundos
        var armed = false
        lateinit var reset: Button
        val disarm = Runnable {
            armed = false
            reset.text = "Restaurar calibração padrão"
        }
        reset = btn("Restaurar calibração padrão") {
            reset.removeCallbacks(disarm)
            if (armed) {
                disarm.run()
                apply(CalibrationParams.createPreset(CalibrationParams.IPD_CENTER_MM, pxPerMm))
            } else {
                armed = true
                reset.text = "Toque de novo para confirmar"
                reset.postDelayed(disarm, 3000)
            }
        }
        full(diag, reset)

        val scroll = ScrollView(context).apply { addView(col) }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#CC000000"))
            setPadding(dp(8), dp(6), dp(8), dp(6))
            isClickable = true
            addView(top)
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    private fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
}
