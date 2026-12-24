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
    private lateinit var controlPanel: View
    private lateinit var btnShowPanel: Button

    private var params = CalibrationParams.createDefault()
    private var panelVisible = true
    private var fpsVisible = true
    private var pxPerMm = CalibrationParams.FALLBACK_PX_PER_MM

    private lateinit var panel: ControlPanel
    private var pendingApp: String? = null // app a abrir depois de autorizar a captura
    private var capturedApp: String? = null // app escolhido na última autorização
    private val quick by lazy { QuickAdjust(this, cinemaScene, pxPerMm, game = false) }
    private var wasPlayingBeforeRecenter = false

    // Cinema
    private lateinit var headTracker: HeadTracker
    private lateinit var cinemaScene: CinemaScene
    private lateinit var videoPlayer: VideoPlayer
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
        const val REQ_FOLDER = 1003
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
            FrameLayout.LayoutParams(dp(250), ViewGroup.LayoutParams.MATCH_PARENT).apply {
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

    private fun buildControlPanel(): View {
        val actions = object : ControlPanel.CinemaActions {
            override fun pickVideo() = this@MainActivity.pickVideo()
            override fun seekBy(ms: Int) { videoPlayer.seekBy(ms) }
            override fun togglePlayPause() { videoPlayer.togglePlayPause() }
            override fun setLooping(loop: Boolean) { videoPlayer.setLooping(loop) }
            override fun startCapture() {
                pendingApp = null
                startCaptureFlow()
            }
            override fun stopCapture() { CaptureLauncher.stopOverlayService(this@MainActivity) }
            override fun openLauncher(tab: Int) = showLauncher(tab)
            override fun editApps(tab: Int) = chooseApps(tab)
            override fun editFolders() = manageFolders()
            override fun showTestPattern() = this@MainActivity.showTestPattern()
            override fun toggleFps() {
                fpsVisible = !fpsVisible
                fpsText.visibility = if (fpsVisible) View.VISIBLE else View.GONE
            }
        }
        panel = ControlPanel(
            this, cinemaScene, pxPerMm, params, quick, actions,
            onParams = { params = it; pushParams() },
            onChanged = {},
            onHidePanel = { panelVisible = false; applyPanelVisibility() }
        )
        return panel.view
    }

    private fun pushParams() {
        glView.updateParams(params.copyOf())
        cinemaScene.ipdMeters = params.separationPx / pxPerMm / 1000f
    }

    /** O Modo Jogo pode ter alterado a calibração: relê antes que o onPause salve valores antigos. */
    private fun reloadSharedSettings() {
        profileManager.loadVisorProfile()?.let {
            it.overlapPx = 0f
            it.centerDivider = true
            params = it
        }
        CinemaSettings.load(this, cinemaScene)
        panel.updateValues(params)
        pushParams()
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

    private fun chooseApps(tab: Int) = AppLibrary.chooseApps(this, tab) { loadLibrary() }

    private fun manageFolders() = AppLibrary.manageFolders(this, REQ_FOLDER) { loadLibrary() }

    /** Abre um jogo ou streaming; se a captura ainda não está ativa, pede autorização antes. */
    private fun openApp(pkg: String) {
        if (OverlayService.running && capturedApp == pkg) {
            launchApp(pkg)
            return
        }
        val name = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            android.util.Log.w("MainActivity", "App não encontrado: $pkg", e)
            pkg
        }
        Toast.makeText(this, "Na lista do Android, toque em $name", Toast.LENGTH_LONG).show()
        pendingApp = pkg
        if (OverlayService.running) {
            // A captura de app único fica presa ao app anterior: é preciso autorizar de novo
            CaptureLauncher.stopOverlayService(this)
            uiHandler.postDelayed({ startCaptureFlow() }, 700)
        } else {
            startCaptureFlow()
        }
    }

    private fun launchApp(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            startActivity(intent)
        } else {
            Toast.makeText(this, "Não foi possível abrir o app", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showLauncher(tab: Int = cinemaScene.launcher.tab) {
        cinemaScene.launcher.tab = tab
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

    private fun hasMediaPermission() =
        checkSelfPermission(mediaPermission()) == PackageManager.PERMISSION_GRANTED

    private fun ensureLibraryLoaded() {
        loadLibrary() // atalhos e pastas aparecem mesmo sem a permissão de vídeos
        if (cinemaScene.launcher.tab == AppLibrary.TAB_CINEMA && !hasMediaPermission() && !permissionAsked) {
            permissionAsked = true
            requestPermissions(arrayOf(mediaPermission()), REQ_PERM)
        }
    }

    private fun loadLibrary() {
        val tab = cinemaScene.launcher.tab
        Thread {
            var list = AppLibrary.shortcuts(this, tab)
            if (tab == AppLibrary.TAB_CINEMA) {
                list = list + AppLibrary.folderVideos(this)
                if (hasMediaPermission()) list = list + VideoLibrary.query(this)
            }
            // Ignora o resultado se a aba mudou durante a leitura
            if (tab == cinemaScene.launcher.tab) cinemaScene.launcher.setItems(list)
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
                Toast.makeText(this, "Sem acesso aos vídeos: use \"Escolher arquivo\" ou Pastas", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun handleLauncherAction(action: Int, index: Int) {
        when (action) {
            VrLauncher.ACT_OPEN -> {
                val item = cinemaScene.launcher.itemAt(index)
                if (item != null) when (item.uri.scheme) {
                    "add" -> chooseApps(cinemaScene.launcher.tab)
                    "app" -> openApp(item.uri.schemeSpecificPart)
                    else -> playVideo(item.uri)
                }
            }
            VrLauncher.ACT_PICK -> pickVideo()
            VrLauncher.ACT_TAB -> showLauncher(index)
            VrLauncher.ACT_FOLDERS -> manageFolders()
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
            VrMenu.ACT_LOOP -> panel.toggleLoop()
            VrMenu.ACT_SEEK -> videoPlayer.seekToFraction(value)
            VrMenu.ACT_VOLUME -> {
                val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
                val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.round(value * max), 0)
            }
        }
        quick.handle(action, panel)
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
            REQ_FOLDER -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) {
                    AppLibrary.addFolder(this, uri)
                    loadLibrary()
                }
            }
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
                    val app = pendingApp
                    pendingApp = null
                    capturedApp = app
                    if (app != null) {
                        // Dá tempo da sobreposição VR subir antes de abrir o app
                        uiHandler.postDelayed({ launchApp(app) }, 800)
                    } else {
                        moveTaskToBack(true)
                    }
                } else {
                    pendingApp = null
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
        reloadSharedSettings()
        glView.onResume()
        headTracker.start()
        cinemaScene.currentSurface()?.let { videoPlayer.attachSurface(it) }
        uiHandler.post(infoTicker)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(infoTicker)
        quick.cancelZoom() // não salvar um zoom sem confirmação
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
                panel.sync()
                pushParams()
                return true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                params.separationPx = (params.separationPx - 2f).coerceAtLeast(0f)
                panel.sync()
                pushParams()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}
