package com.vrhub.proto

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.util.concurrent.Executors
import android.os.Handler
import android.os.Looper
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.app.Activity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Activity principal — UI 100% programática (sem pasta res/).
 * Calcula px/mm a partir de DisplayMetrics.
 */
class MainActivity : Activity() {

    private lateinit var glView: VRGLSurfaceView
    private lateinit var profileManager: ProfileManager
    private lateinit var rootLayout: FrameLayout
    private lateinit var fpsText: TextView
    private lateinit var controlPanel: ScrollView
    private lateinit var btnShowPanel: Button

    private var params = CalibrationParams.createDefault()
    private var panelVisible = true
    private var fpsVisible = true
    private var pxPerMm = CalibrationParams.FALLBACK_PX_PER_MM

    // Labels e SeekBars (referências para sync)
    private lateinit var labelScale: TextView
    private lateinit var seekScale: SeekBar
    private lateinit var labelSep: TextView
    private lateinit var seekSep: SeekBar
    private lateinit var labelVert: TextView
    private lateinit var seekVert: SeekBar
    private lateinit var labelWidth: TextView
    private lateinit var seekWidth: SeekBar
    private lateinit var labelHeight: TextView
    private lateinit var seekHeight: SeekBar
    private lateinit var labelScaleL: TextView
    private lateinit var seekScaleL: SeekBar
    private lateinit var labelScaleR: TextView
    private lateinit var seekScaleR: SeekBar
    private lateinit var radioMask: RadioGroup
    private lateinit var radioCircle: RadioButton
    private lateinit var radioRounded: RadioButton
    private var wasPlayingBeforeRecenter = false

    // Cinema
    private lateinit var headTracker: HeadTracker
    private lateinit var cinemaScene: CinemaScene
    private lateinit var videoPlayer: VideoPlayer
    private lateinit var checkLoop: CheckBox
    private val uiHandler = Handler(Looper.getMainLooper())
    private val thumbExecutor = Executors.newSingleThreadExecutor()
    private var permissionAsked = false
    private val infoTicker = object : Runnable {
        override fun run() {
            refreshMenuInfo()
            uiHandler.postDelayed(this, 500)
        }
    }

    private companion object {
        const val REQ_VIDEO = 1001
        const val REQ_PERM = 1002
        const val REQ_CAPTURE = 4001
        const val REQ_OVERLAY = 4002
        const val REQ_NOTIF = 4003
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Usar a tela inteira, inclusive a area da camera frontal (senao o centro das imagens desloca)
        val lp = window.attributes
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        window.attributes = lp
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        // Densidade real
        val dm = resources.displayMetrics
        val xdpi = if (dm.xdpi > 50f) dm.xdpi else 0f
        val ydpi = if (dm.ydpi > 50f) dm.ydpi else 0f
        pxPerMm = when {
            xdpi > 0f && ydpi > 0f -> ((xdpi + ydpi) / 2f) / 25.4f
            xdpi > 0f -> xdpi / 25.4f
            ydpi > 0f -> ydpi / 25.4f
            else -> CalibrationParams.FALLBACK_PX_PER_MM
        }

        profileManager = ProfileManager(this)

        // Carrega perfil ou preset centro
        val loaded = profileManager.loadVisorProfile()
        params = loaded ?: CalibrationParams.createPreset(CalibrationParams.IPD_CENTER_MM, pxPerMm)
        params.overlapPx = 0f
        params.centerDivider = true

        val exp = profileManager.loadExperienceProfile()
        fpsVisible = exp.showFps
        panelVisible = exp.panelVisible

        volumeControlStream = android.media.AudioManager.STREAM_MUSIC

        headTracker = HeadTracker(this) { windowManager.defaultDisplay.rotation }
        cinemaScene = CinemaScene()
        CinemaSettings.load(this, cinemaScene)
        cinemaScene.head = headTracker
        videoPlayer = VideoPlayer(this)
        cinemaScene.onSurfaceReady = { s -> runOnUiThread { videoPlayer.attachSurface(s) } }
        videoPlayer.onVideoSize = { w, h -> cinemaScene.videoAspect = w.toFloat() / h.toFloat() }
        videoPlayer.onStarted = { cinemaScene.recenterRequested = true }
        cinemaScene.menu.onAction = { act, value -> runOnUiThread { handleMenuAction(act, value) } }
        cinemaScene.launcher.onAction = { act, index -> runOnUiThread { handleLauncherAction(act, index) } }
        cinemaScene.countdown.onStarted = {
            runOnUiThread {
                wasPlayingBeforeRecenter = videoPlayer.isPlayingNow()
                videoPlayer.pause()
            }
        }
        cinemaScene.countdown.onFinished = {
            runOnUiThread {
                if (wasPlayingBeforeRecenter) videoPlayer.play()
                wasPlayingBeforeRecenter = false
            }
        }
        cinemaScene.launcher.onNeedThumbs = { list ->
            for (item in list) {
                thumbExecutor.execute {
                    val bmp = VideoLibrary.thumbnail(this, item.uri)
                    if (bmp != null) cinemaScene.launcher.setThumb(item.uri.toString(), bmp)
                }
            }
        }
        videoPlayer.onError = { msg ->
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
        }

        buildUi()
        hideSystemUI()
        pushParams()
        showLauncher()
    }

    private fun buildUi() {
        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            keepScreenOn = true
        }

        // GL Surface
        glView = VRGLSurfaceView(this)
        glView.renderer.cinema = cinemaScene
        rootLayout.addView(
            glView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // FPS overlay
        fpsText = TextView(this).apply {
            setTextColor(Color.parseColor("#03DAC6"))
            setBackgroundColor(Color.parseColor("#80000000"))
            setPadding(dp(8), dp(6), dp(8), dp(6))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            visibility = if (fpsVisible) View.VISIBLE else View.GONE
            text = "FPS: --"
        }
        rootLayout.addView(
            fpsText,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                setMargins(dp(8), dp(8), 0, 0)
            }
        )

        glView.renderer.onFpsUpdate = { fps, frameMs ->
            runOnUiThread {
                if (fpsVisible) {
                    fpsText.text = "FPS: $fps | Frame: %.1f ms".format(frameMs)
                }
            }
        }

        // Control panel
        controlPanel = buildControlPanel()
        rootLayout.addView(
            controlPanel,
            FrameLayout.LayoutParams(dp(220), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.END
            }
        )

        // Floating show button
        btnShowPanel = Button(this).apply {
            text = "⚙"
            textSize = 18f
            visibility = View.GONE
            setOnClickListener {
                panelVisible = true
                applyPanelVisibility()
            }
        }
        rootLayout.addView(
            btnShowPanel,
            FrameLayout.LayoutParams(dp(48), dp(48)).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setMargins(0, 0, dp(8), 0)
            }
        )

        applyPanelVisibility()
        setContentView(rootLayout)
    }

    private fun buildControlPanel(): ScrollView {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#CC000000"))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun title(text: String, accent: Boolean = false): TextView {
            return TextView(this).apply {
                this.text = text
                setTextColor(if (accent) Color.parseColor("#03DAC6") else Color.WHITE)
                textSize = if (accent) 12f else 14f
                if (!accent) setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(6), 0, dp(4))
            }
        }

        fun label(): TextView {
            return TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = 11f
            }
        }

        fun seek(): SeekBar {
            return SeekBar(this).apply {
                max = 1000
            }
        }

        fun btn(text: String, outlined: Boolean = false): Button {
            return Button(this).apply {
                this.text = text
                textSize = 11f
                isAllCaps = false
                minimumHeight = dp(36)
                if (outlined) {
                    setBackgroundColor(Color.parseColor("#333333"))
                }
            }
        }

        col.addView(title("VR Hub Calibration"))

        // ---- Cinema ----
        col.addView(title("Cinema", accent = true))
        val btnPick = btn("Escolher vídeo")
        btnPick.setOnClickListener { pickVideo() }
        col.addView(btnPick)

        val playRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnBack = btn("-10s", true)
        val btnPlay = btn("Play/Pausa", true)
        val btnFwd = btn("+10s", true)
        val lpc = LinearLayout.LayoutParams(0, dp(36), 1f)
        playRow.addView(btnBack, lpc)
        playRow.addView(btnPlay, lpc)
        playRow.addView(btnFwd, lpc)
        col.addView(playRow)
        btnBack.setOnClickListener { videoPlayer.seekBy(-10_000) }
        btnPlay.setOnClickListener { videoPlayer.togglePlayPause() }
        btnFwd.setOnClickListener { videoPlayer.seekBy(10_000) }

        val btnRecenter = btn("Recentralizar tela")
        btnRecenter.setOnClickListener { cinemaScene.recenterRequested = true }
        col.addView(btnRecenter)

        val checkTrack = CheckBox(this).apply {
            text = "Rastrear cabeça"
            setTextColor(Color.WHITE)
            textSize = 11f
            isChecked = true
            setOnCheckedChangeListener { _, checked -> cinemaScene.trackingEnabled = checked }
        }
        col.addView(checkTrack)

        val lblDist = label()
        val skDist = seek()
        col.addView(lblDist)
        col.addView(skDist)
        CalibrationController.bindSeekBar(skDist, lblDist, 1.5f, 15f, cinemaScene.screenDistance,
            { "Tela: distância %.1f m".format(it) }) { cinemaScene.screenDistance = it }

        val lblAngle = label()
        val skAngle = seek()
        col.addView(lblAngle)
        col.addView(skAngle)
        CalibrationController.bindSeekBar(skAngle, lblAngle, 40f, 150f, cinemaScene.screenAngleDeg,
            { "Tela: tamanho %.0f°".format(it) }) { cinemaScene.screenAngleDeg = it }

        val lblCurve = label()
        val skCurve = seek()
        col.addView(lblCurve)
        col.addView(skCurve)
        CalibrationController.bindSeekBar(skCurve, lblCurve, 0f, 1f, cinemaScene.curvature,
            { "Tela: curvatura %.0f%%".format(it * 100f) }) { cinemaScene.curvature = it }

        val lblK1 = label()
        val skK1 = seek()
        col.addView(lblK1)
        col.addView(skK1)
        CalibrationController.bindSeekBar(skK1, lblK1, -0.3f, 0.6f, cinemaScene.k1,
            { "Lente k1: %.2f".format(it) }) { cinemaScene.k1 = it }

        val lblK2 = label()
        val skK2 = seek()
        col.addView(lblK2)
        col.addView(skK2)
        CalibrationController.bindSeekBar(skK2, lblK2, -0.2f, 0.4f, cinemaScene.k2,
            { "Lente k2: %.2f".format(it) }) { cinemaScene.k2 = it }

        checkLoop = CheckBox(this).apply {
            text = "Repetir vídeo (loop)"
            setTextColor(Color.WHITE)
            textSize = 11f
            isChecked = false
            setOnCheckedChangeListener { _, checked -> videoPlayer.setLooping(checked) }
        }
        col.addView(checkLoop)

        val lblFov = label()
        val skFov = seek()
        col.addView(lblFov)
        col.addView(skFov)
        CalibrationController.bindSeekBar(skFov, lblFov, 60f, 120f, cinemaScene.fovDeg,
            { "Campo de visão: %.0f°".format(it) }) { cinemaScene.fovDeg = it }

        // ---- Jogo (captura de app) ----
        col.addView(title("Jogo (captura)", accent = true))
        val btnCapture = btn("Captura VR (jogo)")
        btnCapture.setOnClickListener { startCaptureFlow() }
        col.addView(btnCapture)
        val btnStopCapture = btn("Parar captura", true)
        btnStopCapture.setOnClickListener { CaptureLauncher.stopOverlayService(this) }
        col.addView(btnStopCapture)

        val btnLauncher = btn("Abrir Launcher")
        btnLauncher.setOnClickListener { showLauncher() }
        col.addView(btnLauncher)

        val btnExitCinema = btn("Ver padrão de calibração", true)
        btnExitCinema.setOnClickListener { showTestPattern() }
        col.addView(btnExitCinema)

        // Presets
        col.addView(title("Presets IPD", accent = true))
        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnNear = btn("Perto", true)
        val btnCenter = btn("Centro", true)
        val btnFar = btn("Longe", true)
        val lp = LinearLayout.LayoutParams(0, dp(36), 1f)
        presetRow.addView(btnNear, lp)
        presetRow.addView(btnCenter, lp)
        presetRow.addView(btnFar, lp)
        col.addView(presetRow)
        btnNear.setOnClickListener { applyPreset(CalibrationParams.IPD_NEAR_MM) }
        btnCenter.setOnClickListener { applyPreset(CalibrationParams.IPD_CENTER_MM) }
        btnFar.setOnClickListener { applyPreset(CalibrationParams.IPD_FAR_MM) }

        // Scale
        labelScale = label()
        seekScale = seek()
        col.addView(labelScale)
        col.addView(seekScale)
        CalibrationController.bindSeekBar(seekScale, labelScale, 0.1f, 2.0f, params.scale,
            { "Escala: %.2f".format(it) }) {
            params.scale = it; pushParams()
        }

        // Separation
        labelSep = label()
        seekSep = seek()
        col.addView(labelSep)
        col.addView(seekSep)
        CalibrationController.bindSeekBar(seekSep, labelSep, 0f, 1600f, params.separationPx,
            { "Separação: %.0f px".format(it) }) {
            params.separationPx = it; pushParams()
        }

        // Vertical
        labelVert = label()
        seekVert = seek()
        col.addView(labelVert)
        col.addView(seekVert)
        CalibrationController.bindSeekBar(seekVert, labelVert, -200f, 200f, params.verticalOffsetPx,
            { "Pos. Vertical: %.0f".format(it) }) {
            params.verticalOffsetPx = it; pushParams()
        }

        // Width
        labelWidth = label()
        seekWidth = seek()
        col.addView(labelWidth)
        col.addView(seekWidth)
        CalibrationController.bindSeekBar(seekWidth, labelWidth, 200f, 1200f, params.windowWidthPx,
            { "Largura: %.0f".format(it) }) {
            params.windowWidthPx = it; pushParams()
        }

        // Height
        labelHeight = label()
        seekHeight = seek()
        col.addView(labelHeight)
        col.addView(seekHeight)
        CalibrationController.bindSeekBar(seekHeight, labelHeight, 200f, 1200f, params.windowHeightPx,
            { "Altura: %.0f".format(it) }) {
            params.windowHeightPx = it; pushParams()
        }

        // Scale left
        labelScaleL = label()
        seekScaleL = seek()
        col.addView(labelScaleL)
        col.addView(seekScaleL)
        CalibrationController.bindSeekBar(seekScaleL, labelScaleL, 0.95f, 1.05f, params.scaleLeft,
            { "Escala Esq: %.3f".format(it) }) {
            params.scaleLeft = it; pushParams()
        }

        // Scale right
        labelScaleR = label()
        seekScaleR = seek()
        col.addView(labelScaleR)
        col.addView(seekScaleR)
        CalibrationController.bindSeekBar(seekScaleR, labelScaleR, 0.95f, 1.05f, params.scaleRight,
            { "Escala Dir: %.3f".format(it) }) {
            params.scaleRight = it; pushParams()
        }

        // Mask shape
        col.addView(title("Formato Máscara", accent = true))
        radioMask = RadioGroup(this).apply { orientation = LinearLayout.HORIZONTAL }
        radioCircle = RadioButton(this).apply {
            text = "Círculo"
            setTextColor(Color.WHITE)
            textSize = 11f
            id = View.generateViewId()
        }
        radioRounded = RadioButton(this).apply {
            text = "Ret. Ard."
            setTextColor(Color.WHITE)
            textSize = 11f
            id = View.generateViewId()
        }
        radioMask.addView(radioCircle)
        radioMask.addView(radioRounded)
        if (params.maskShape == 0) radioCircle.isChecked = true else radioRounded.isChecked = true
        radioMask.setOnCheckedChangeListener { _, checkedId ->
            params.maskShape = if (checkedId == radioCircle.id) 0 else 1
            pushParams()
        }
        col.addView(radioMask)

        // Info densidade
        col.addView(TextView(this).apply {
            text = "px/mm: %.2f".format(pxPerMm)
            setTextColor(Color.parseColor("#888888"))
            textSize = 10f
            setPadding(0, dp(4), 0, 0)
        })

        // Buttons
        val btnToggleFps = btn("Toggle FPS")
        btnToggleFps.setOnClickListener {
            fpsVisible = !fpsVisible
            fpsText.visibility = if (fpsVisible) View.VISIBLE else View.GONE
        }
        col.addView(btnToggleFps)

        val btnHide = btn("Esconder Painel")
        btnHide.setOnClickListener {
            panelVisible = false
            applyPanelVisibility()
        }
        col.addView(btnHide)

        val btnSave = btn("Salvar Perfil")
        btnSave.setOnClickListener {
            val ok = profileManager.saveVisorProfile(params)
            Toast.makeText(this, if (ok) "Perfil salvo" else "Erro ao salvar", Toast.LENGTH_SHORT).show()
        }
        col.addView(btnSave)

        val btnLoad = btn("Carregar Perfil")
        btnLoad.setOnClickListener {
            val loaded = profileManager.loadVisorProfile()
            if (loaded != null) {
                params = loaded
                syncUi()
                pushParams()
                Toast.makeText(this, "Perfil carregado", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Nenhum perfil salvo", Toast.LENGTH_SHORT).show()
            }
        }
        col.addView(btnLoad)

        val btnReset = btn("Reset", true)
        btnReset.setOnClickListener {
            params = CalibrationParams.createPreset(CalibrationParams.IPD_CENTER_MM, pxPerMm)
            syncUi()
            pushParams()
        }
        col.addView(btnReset)

        scroll.addView(col)
        return scroll
    }

    private fun syncUi() {
        CalibrationController.setSeekProgress(seekScale, 0.1f, 2.0f, params.scale)
        labelScale.text = "Escala: %.2f".format(params.scale)
        CalibrationController.setSeekProgress(seekSep, 0f, 1600f, params.separationPx)
        labelSep.text = "Separação: %.0f px".format(params.separationPx)
        CalibrationController.setSeekProgress(seekVert, -200f, 200f, params.verticalOffsetPx)
        labelVert.text = "Pos. Vertical: %.0f".format(params.verticalOffsetPx)
        CalibrationController.setSeekProgress(seekWidth, 200f, 1200f, params.windowWidthPx)
        labelWidth.text = "Largura: %.0f".format(params.windowWidthPx)
        CalibrationController.setSeekProgress(seekHeight, 200f, 1200f, params.windowHeightPx)
        labelHeight.text = "Altura: %.0f".format(params.windowHeightPx)
        CalibrationController.setSeekProgress(seekScaleL, 0.95f, 1.05f, params.scaleLeft)
        labelScaleL.text = "Escala Esq: %.3f".format(params.scaleLeft)
        CalibrationController.setSeekProgress(seekScaleR, 0.95f, 1.05f, params.scaleRight)
        labelScaleR.text = "Escala Dir: %.3f".format(params.scaleRight)
        if (params.maskShape == 0) radioCircle.isChecked = true else radioRounded.isChecked = true
    }

    private fun applyPreset(ipdMm: Float) {
        val preset = CalibrationParams.createPreset(ipdMm, pxPerMm)
        preset.scale = params.scale
        preset.verticalOffsetPx = params.verticalOffsetPx
        preset.windowWidthPx = params.windowWidthPx
        preset.windowHeightPx = params.windowHeightPx
        preset.overlapPx = 0f
        preset.scaleLeft = params.scaleLeft
        preset.scaleRight = params.scaleRight
        preset.maskShape = params.maskShape
        preset.drawLeftFirst = params.drawLeftFirst
        preset.centerDivider = params.centerDivider
        params = preset
        syncUi()
        pushParams()
    }

    private fun pushParams() {
        glView.updateParams(params.copyOf())
        cinemaScene.ipdMeters = params.separationPx / pxPerMm / 1000f
    }

    private fun startCaptureFlow() {
        if (!CaptureLauncher.canDrawOverlays(this)) {
            Toast.makeText(this, "Permita \"Exibir sobre outros apps\" e volte", Toast.LENGTH_LONG).show()
            CaptureLauncher.requestOverlayPermission(this, REQ_OVERLAY)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
            return
        }
        CaptureLauncher.requestCaptureConsent(this, REQ_CAPTURE)
    }

    private fun showLauncher() {
        cinemaScene.countdown.cancel()
        videoPlayer.pause()
        cinemaScene.menu.hide()
        cinemaScene.launcherMode = true
        cinemaScene.videoAspect = VrLauncher.TEX_W.toFloat() / VrLauncher.TEX_H.toFloat()
        cinemaScene.recenterRequested = true
        cinemaScene.active = true
        ensureLibraryLoaded()
    }

    private fun playVideo(uri: Uri) {
        cinemaScene.launcherMode = false
        cinemaScene.resetVideo()
        cinemaScene.active = true
        videoPlayer.open(uri)
    }

    private fun showTestPattern() {
        videoPlayer.pause()
        cinemaScene.launcherMode = false
        cinemaScene.active = false
    }

    private fun mediaPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun ensureLibraryLoaded() {
        if (checkSelfPermission(mediaPermission()) == PackageManager.PERMISSION_GRANTED) {
            loadLibrary()
        } else if (!permissionAsked) {
            permissionAsked = true
            cinemaScene.launcher.statusText = "Permita o acesso aos vídeos no aviso do celular"
            cinemaScene.launcher.markDirty()
            requestPermissions(arrayOf(mediaPermission()), REQ_PERM)
        } else {
            cinemaScene.launcher.statusText = "Sem acesso aos vídeos: use \"Escolher arquivo\""
            cinemaScene.launcher.markDirty()
        }
    }

    private fun loadLibrary() {
        Thread {
            val list = VideoLibrary.query(this)
            cinemaScene.launcher.setItems(list)
        }.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIF) {
            // A notificação é só informativa; seguimos para o consentimento de captura
            CaptureLauncher.requestCaptureConsent(this, REQ_CAPTURE)
            return
        }
        if (requestCode == REQ_PERM) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                loadLibrary()
            } else {
                cinemaScene.launcher.statusText = "Sem acesso aos vídeos: use \"Escolher arquivo\""
                cinemaScene.launcher.markDirty()
            }
        }
    }

    private fun handleLauncherAction(action: Int, index: Int) {
        when (action) {
            VrLauncher.ACT_OPEN -> {
                val item = cinemaScene.launcher.itemAt(index)
                if (item != null) playVideo(item.uri)
            }
            VrLauncher.ACT_PICK -> pickVideo()
            VrLauncher.ACT_CALIB -> showTestPattern()
        }
    }

    private fun refreshMenuInfo() {
        val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        val cur = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        val vol = if (max > 0) cur.toFloat() / max.toFloat() else 0f
        cinemaScene.menu.setInfo(
            videoPlayer.positionMs(), videoPlayer.durationMs(),
            videoPlayer.isPlayingNow(), videoPlayer.isLooping(), vol
        )
    }

    private fun handleMenuAction(action: Int, value: Float) {
        when (action) {
            VrMenu.ACT_HOME -> showLauncher()
            VrMenu.ACT_RECENTER -> cinemaScene.requestRecenterCountdown()
            VrMenu.ACT_BACK -> videoPlayer.seekBy(-10_000)
            VrMenu.ACT_FWD -> videoPlayer.seekBy(10_000)
            VrMenu.ACT_PLAY -> videoPlayer.togglePlayPause()
            VrMenu.ACT_LOOP -> checkLoop.isChecked = !checkLoop.isChecked
            VrMenu.ACT_SEEK -> videoPlayer.seekToFraction(value)
            VrMenu.ACT_VOLUME -> {
                val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
                val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.round(value * max), 0)
            }
        }
        refreshMenuInfo()
    }

    private fun pickVideo() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
        }
        try {
            startActivityForResult(intent, REQ_VIDEO)
        } catch (e: Exception) {
            Toast.makeText(this, "Não foi possível abrir o seletor de vídeos", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_VIDEO -> {
                if (resultCode == RESULT_OK) {
                    val uri = data?.data ?: return
                    playVideo(uri)
                }
            }
            REQ_OVERLAY -> {
                if (CaptureLauncher.canDrawOverlays(this)) startCaptureFlow()
            }
            REQ_CAPTURE -> {
                if (resultCode == RESULT_OK && data != null) {
                    CaptureLauncher.startOverlayService(this, resultCode, data)
                    Toast.makeText(
                        this,
                        "Captura ativa. Abra o jogo e coloque o celular no visor.",
                        Toast.LENGTH_LONG
                    ).show()
                    moveTaskToBack(true)
                }
            }
        }
    }

    private fun applyPanelVisibility() {
        controlPanel.visibility = if (panelVisible) View.VISIBLE else View.GONE
        btnShowPanel.visibility = if (panelVisible) View.GONE else View.VISIBLE
    }

    private fun hideSystemUI() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
        ).toInt()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUI()
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
        headTracker.start()
        cinemaScene.currentSurface()?.let { videoPlayer.attachSurface(it) }
        uiHandler.post(infoTicker)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(infoTicker)
        CinemaSettings.save(this, cinemaScene)
        headTracker.stop()
        videoPlayer.pause()
        videoPlayer.detachSurface()
        glView.onPause()
        profileManager.saveVisorProfile(params)
        profileManager.saveExperienceProfile(
            ProfileManager.ExperienceProfile(fpsVisible, panelVisible, "center")
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        thumbExecutor.shutdownNow()
        videoPlayer.release()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // REGRA DE ENTRADA: so o modo Cinema consome teclas/controle. No modo Jogo (futuro) este app
        // nao pode consumir nada: a sobreposicao sera nao focalizavel e o controle vai direto ao jogo.
        if (cinemaScene.active) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN ->
                    return super.onKeyDown(keyCode, event)
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_BUTTON_A,
                KeyEvent.KEYCODE_DPAD_CENTER -> {
                    videoPlayer.togglePlayPause()
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    videoPlayer.seekBy(-10_000)
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    videoPlayer.seekBy(10_000)
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_SELECT -> {
                    cinemaScene.recenterRequested = true
                    return true
                }
            }
        }
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                params.separationPx = (params.separationPx + 2f).coerceAtMost(1600f)
                syncUi()
                pushParams()
                return true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                params.separationPx = (params.separationPx - 2f).coerceAtLeast(0f)
                syncUi()
                pushParams()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}
