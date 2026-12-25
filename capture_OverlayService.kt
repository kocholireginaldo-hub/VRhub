package com.vrhub.proto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.app.NotificationCompat

/**
 * Serviço em primeiro plano que hospeda a janela de sobreposição NÃO focalizável com a cena estéreo.
 * O jogo continua em primeiro plano e recebe o controle Bluetooth diretamente; a captura
 * (MediaProjection) alimenta a Surface do CinemaScene. Usa a calibração salva do visor.
 * Menu pelo olhar: Lentes, Zoom, Formato, Recentrar e Ocultar VR. Engrenagem: painel lateral de ajustes.
 */
class OverlayService : Service() {

    companion object {
        private const val TAG = "OverlayService"
        /** Usado pelo painel do app para alternar entre iniciar e parar a captura. */
        @Volatile var running = false
            private set
        private const val CHANNEL_ID = "vrhub_capture"
        private const val NOTIFICATION_ID = 3401

        const val ACTION_START = "com.vrhub.proto.capture.START"
        const val ACTION_STOP = "com.vrhub.proto.capture.STOP"
        const val ACTION_TOGGLE_HIDE = "com.vrhub.proto.capture.TOGGLE_HIDE"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"

        fun stopIntent(context: Context): Intent =
            Intent(context, OverlayService::class.java).setAction(ACTION_STOP)

        fun toggleHideIntent(context: Context): Intent =
            Intent(context, OverlayService::class.java).setAction(ACTION_TOGGLE_HIDE)
    }

    private var windowManager: WindowManager? = null
    private var overlayRoot: FrameLayout? = null
    private var glView: VRGLSurfaceView? = null
    private var scene: CinemaScene? = null
    private var headTracker: HeadTracker? = null
    private var capture: CaptureController? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var pendingResultCode = 0
    private var pendingResultData: Intent? = null
    private var started = false
    private var stopping = false

    // Ocultar / restaurar a sobreposição sem encerrar a captura
    private var overlayLp: WindowManager.LayoutParams? = null
    private var restoreButton: Button? = null
    private var hidden = false
    private var manualHidden = false
    private var autoHidden = false
    private var autoHideEnabled = true
    private val toggleTimes = ArrayDeque<Long>()

    // Painel lateral do Modo Jogo (mesma janela da VR, sem foco)
    private var panel: ControlPanel? = null
    private var gearButton: Button? = null
    private var gameParams: CalibrationParams? = null
    private var quick: QuickAdjust? = null
    private val saveRunnable = Runnable { saveGameSettings() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        capture = CaptureController(this).also { ctrl ->
            ctrl.onStopped = { mainHandler.post { stopCaptureAndSelf() } }
            ctrl.onContentVisibility = { visible -> onGameVisibility(visible) }
        }
    }

    @Suppress("DEPRECATION")
    private fun readResultData(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            stopCaptureAndSelf()
            return START_NOT_STICKY
        }
        if (action == ACTION_TOGGLE_HIDE) {
            if (overlayRoot != null) {
                if (hidden) showOverlay() else hideOverlay(true)
            }
            return START_NOT_STICKY
        }
        if (action == ACTION_START && intent != null) {
            pendingResultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            pendingResultData = readResultData(intent)
            // Obrigatório: startForeground ANTES de getMediaProjection (Android 14+)
            startAsForeground()
            if (!started) {
                started = true
                setupOverlay()
            } else {
                tryStartCapture(null)
            }
        } else {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        teardownOverlay()
        capture?.stop()
        capture = null
        super.onDestroy()
    }

    // ---------------- notificação em primeiro plano ----------------

    private fun startAsForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "VR Hub Captura", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Captura de tela para visualização VR"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val stopPi = PendingIntent.getService(
            this, 0, stopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val togglePi = PendingIntent.getService(
            this, 1, toggleHideIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VR Hub - captura ativa")
            .setContentText(if (hidden) "VR oculto" else "VR visível")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .addAction(
                android.R.drawable.ic_menu_view,
                if (hidden) "Restaurar VR" else "Ocultar VR",
                togglePi
            )
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Encerrar", stopPi)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun updateNotification() {
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            Log.w(TAG, "notify falhou", e)
        }
    }

    // ---------------- janela de sobreposição ----------------

    private fun computePxPerMm(): Float {
        val dm = resources.displayMetrics
        val xdpi = if (dm.xdpi > 50f) dm.xdpi else 0f
        val ydpi = if (dm.ydpi > 50f) dm.ydpi else 0f
        return when {
            xdpi > 0f && ydpi > 0f -> ((xdpi + ydpi) / 2f) / 25.4f
            xdpi > 0f -> xdpi / 25.4f
            ydpi > 0f -> ydpi / 25.4f
            else -> CalibrationParams.FALLBACK_PX_PER_MM
        }
    }

    private fun setupOverlay() {
        if (overlayRoot != null) return

        val pxPerMm = computePxPerMm()
        val params = ProfileManager(this).loadVisorProfile()
            ?: CalibrationParams.createPreset(CalibrationParams.IPD_CENTER_MM, pxPerMm)
        params.overlapPx = 0f
        params.centerDivider = true

        val sc = CinemaScene().also { scene = it }
        sc.aiDepth = DepthEstimator(this)
        CinemaSettings.load(this, sc, game = true)
        CinemaSettings.save(this, sc, game = true) // fixa a cópia inicial do Jogo
        sc.launcherMode = false
        sc.active = true
        sc.videoAspect = 16f / 9f
        sc.recenterRequested = true
        sc.ipdMeters = params.separationPx / pxPerMm / 1000f
        sc.menu.compact = true
        sc.menu.onAction = { act, _ -> mainHandler.post { handleMenuAction(act) } }

        val tracker = HeadTracker(this) {
            windowManager?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        }.also { headTracker = it }
        sc.head = tracker
        tracker.start()

        sc.onSurfaceReady = { surface -> mainHandler.post { tryStartCapture(surface) } }

        val view = VRGLSurfaceView(this).also { glView = it }
        view.renderer.cinema = sc
        view.updateParams(params)

        val root = FrameLayout(this).also { overlayRoot = it }
        root.addView(
            view,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Não focalizável: o jogo embaixo mantém o foco e recebe o controle Bluetooth.
            // Janela OPACA e totalmente visível (alpha 1): sem transparência, o jogo real não
            // aparece por baixo. (Sem FLAG_NOT_TOUCHABLE: o Android 12+ trata janelas
            // opacas "atravessáveis" como não confiáveis.)
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.OPAQUE
        ).apply {
            alpha = 1f
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        addPanel(root, sc, params, pxPerMm)
        running = true

        overlayLp = lp
        try {
            windowManager?.addView(root, lp)
            Log.i(TAG, "Overlay adicionada")
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao adicionar overlay (permissão de sobreposição concedida?)", e)
            stopCaptureAndSelf()
        }
    }

    private fun addPanel(root: FrameLayout, sc: CinemaScene, params: CalibrationParams, pxPerMm: Float) {
        gameParams = params
        // Mesmo tema da Activity, para o painel ter a mesma aparência do Cinema
        val themed = ContextThemeWrapper(this, android.R.style.Theme_Material_NoActionBar)
        val adjust = QuickAdjust(this, sc, pxPerMm, game = true)
        quick = adjust
        val side = ControlPanel(
            themed, sc, pxPerMm, params, adjust, null,
            onParams = { p ->
                gameParams = p
                glView?.updateParams(p.copyOf())
                sc.ipdMeters = p.separationPx / pxPerMm / 1000f
            },
            onChanged = {
                mainHandler.removeCallbacks(saveRunnable)
                mainHandler.postDelayed(saveRunnable, 500)
            },
            onHidePanel = { showPanel(false) },
            onGuide = { panel?.let { Guide.show(root, themed, sc, adjust, it) } }
        )
        panel = side
        val width = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 250f, resources.displayMetrics).toInt()
        val size = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 48f, resources.displayMetrics).toInt()
        root.addView(side.view, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END))
        val gear = Button(themed).apply {
            text = "⚙"
            textSize = 18f
            setOnClickListener { showPanel(true) }
        }
        gearButton = gear
        root.addView(gear, FrameLayout.LayoutParams(size, size, Gravity.END or Gravity.CENTER_VERTICAL))
        showPanel(false)
    }

    private fun showPanel(show: Boolean) {
        panel?.view?.visibility = if (show) View.VISIBLE else View.GONE
        gearButton?.visibility = if (show) View.GONE else View.VISIBLE
    }

    private fun saveGameSettings() {
        val sc = scene ?: return
        CinemaSettings.save(this, sc, game = true)
        gameParams?.let { ProfileManager(this).saveVisorProfile(it) }
    }

    /** Ao restaurar a VR, aplica calibração e lente que possam ter mudado no app. */
    private fun reloadGameSettings() {
        val sc = scene ?: return
        CinemaSettings.load(this, sc, game = true)
        val p = ProfileManager(this).loadVisorProfile() ?: return
        p.overlapPx = 0f
        p.centerDivider = true
        gameParams = p
        panel?.updateValues(p)
        glView?.updateParams(p.copyOf())
        sc.ipdMeters = p.separationPx / computePxPerMm() / 1000f
    }

    private fun handleMenuAction(action: Int) {
        val side = panel
        if (side != null) quick?.handle(action, side)
        when (action) {
            VrMenu.ACT_RECENTER -> scene?.requestRecenterCountdown()
            VrMenu.ACT_HIDE -> hideOverlay(true)
            VrMenu.ACT_STOP -> stopCaptureAndSelf()
        }
    }

    /** Esconde a janela VR (toque volta a funcionar no jogo) SEM encerrar a captura. */
    private fun hideOverlay(manual: Boolean) {
        val root = overlayRoot ?: return
        val lp = overlayLp ?: return
        if (hidden) {
            if (manual) manualHidden = true
            return
        }
        hidden = true
        manualHidden = manual
        autoHidden = !manual
        scene?.menu?.hide()
        quick?.cancelZoom()
        mainHandler.removeCallbacks(saveRunnable)
        saveGameSettings()
        showPanel(false)
        glView?.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        root.visibility = View.INVISIBLE
        lp.alpha = 0f
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try {
            windowManager?.updateViewLayout(root, lp)
        } catch (e: Exception) {
            Log.w(TAG, "updateViewLayout (ocultar) falhou", e)
        }
        addRestoreButton()
        updateNotification()
    }

    private fun showOverlay() {
        val root = overlayRoot ?: return
        val lp = overlayLp ?: return
        if (!hidden) return
        reloadGameSettings()
        hidden = false
        manualHidden = false
        autoHidden = false
        lp.alpha = 1f
        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        root.visibility = View.VISIBLE
        glView?.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        try {
            windowManager?.updateViewLayout(root, lp)
        } catch (e: Exception) {
            Log.w(TAG, "updateViewLayout (restaurar) falhou", e)
        }
        removeRestoreButton()
        updateNotification()
    }

    private fun addRestoreButton() {
        if (restoreButton != null) return
        val b = Button(this).apply {
            text = "VR"
            setTextColor(Color.WHITE)
            textSize = 14f
            setBackgroundColor(Color.argb(210, 25, 120, 110))
            minWidth = 0
            minimumWidth = 0
            setOnClickListener { showOverlay() }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        try {
            windowManager?.addView(b, lp)
            restoreButton = b
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao adicionar botão Restaurar", e)
        }
    }

    private fun removeRestoreButton() {
        restoreButton?.let { b ->
            try {
                windowManager?.removeView(b)
            } catch (e: Exception) {
                Log.w(TAG, "removeView do botão falhou", e)
            }
        }
        restoreButton = null
    }

    /**
     * O Android 14+ avisa se o jogo capturado ficou visível ou não (Início, Recentes etc.).
     * Ocultamos a VR sozinhos para você poder usar o sistema, e voltamos quando o jogo volta.
     * Se isso oscilar demais (ex.: a própria sobreposição contar como "encobrindo"), desliga.
     */
    private fun onGameVisibility(visible: Boolean) {
        if (!autoHideEnabled) return
        val now = SystemClock.elapsedRealtime()
        toggleTimes.addLast(now)
        while (toggleTimes.isNotEmpty() && now - toggleTimes.first() > 10_000L) toggleTimes.removeFirst()
        if (toggleTimes.size > 6) {
            autoHideEnabled = false
            Toast.makeText(this, "VR Hub: ocultação automática desativada (instável)", Toast.LENGTH_LONG).show()
            if (hidden && !manualHidden) showOverlay()
            return
        }
        if (!visible) {
            if (!hidden) hideOverlay(false)
        } else if (autoHidden && !manualHidden) {
            showOverlay()
        }
    }

    private fun tryStartCapture(surface: Surface?) {
        val ctrl = capture ?: return
        val sc = scene ?: return
        val s = surface ?: sc.currentSurface()
        if (s == null || !s.isValid) {
            Log.w(TAG, "Surface ainda não disponível; aguardando onSurfaceReady")
            return
        }
        if (ctrl.isActive) {
            // Contexto GL recriado (tela apagou/acendeu): aponta a captura para a nova Surface
            ctrl.updateSurface(s)
            return
        }
        val data = pendingResultData ?: return
        val size = ctrl.plannedSize()
        sc.setBufferSize(size.first, size.second)
        sc.videoAspect = size.first.toFloat() / size.second.toFloat()

        val ok = ctrl.start(pendingResultCode, data, s)
        pendingResultData = null // o consentimento é de uso único
        if (!ok) {
            Log.e(TAG, "CaptureController.start falhou - encerrando")
            stopCaptureAndSelf()
        }
    }

    private fun teardownOverlay() {
        running = false
        removeRestoreButton()
        scene?.aiDepth?.release()
        quick?.cancelZoom()
        quick = null
        // Salva alterações ainda pendentes do painel
        if (mainHandler.hasCallbacks(saveRunnable)) {
            mainHandler.removeCallbacks(saveRunnable)
            saveGameSettings()
        }
        panel = null
        gearButton = null
        headTracker?.stop()
        headTracker = null
        scene?.onSurfaceReady = null
        scene?.active = false
        scene = null
        glView?.let { v ->
            try {
                v.onPause()
            } catch (e: Exception) {
                Log.w(TAG, "onPause falhou", e)
            }
        }
        glView = null
        overlayRoot?.let { root ->
            try {
                windowManager?.removeView(root)
            } catch (e: Exception) {
                Log.w(TAG, "removeView falhou", e)
            }
        }
        overlayRoot = null
        started = false
    }

    private fun stopCaptureAndSelf() {
        if (stopping) return
        stopping = true
        capture?.stop()
        teardownOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}
