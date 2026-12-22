package com.vrhub.proto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.app.NotificationCompat

/**
 * Serviço em primeiro plano que hospeda a janela de sobreposição NÃO focalizável com a cena estéreo.
 * O jogo continua em primeiro plano e recebe o controle Bluetooth diretamente; a captura
 * (MediaProjection) alimenta a Surface do CinemaScene. Usa a calibração salva do visor.
 * Menu pelo olhar (compacto): Recentrar e Parar.
 */
class OverlayService : Service() {

    companion object {
        private const val TAG = "OverlayService"
        private const val CHANNEL_ID = "vrhub_capture"
        private const val NOTIFICATION_ID = 3401

        const val ACTION_START = "com.vrhub.proto.capture.START"
        const val ACTION_STOP = "com.vrhub.proto.capture.STOP"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"

        fun stopIntent(context: Context): Intent =
            Intent(context, OverlayService::class.java).setAction(ACTION_STOP)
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        capture = CaptureController(this).also { ctrl ->
            ctrl.onStopped = { mainHandler.post { stopCaptureAndSelf() } }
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
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VR Hub - captura ativa")
            .setContentText("Use \"Parar\" para encerrar a sobreposição VR")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Parar", stopPi)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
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
        CinemaSettings.load(this, sc)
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
            // Não focalizável + não tocável: o jogo embaixo mantém foco, toque e controle
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        try {
            windowManager?.addView(root, lp)
            Log.i(TAG, "Overlay adicionada")
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao adicionar overlay (permissão de sobreposição concedida?)", e)
            stopCaptureAndSelf()
        }
    }

    private fun handleMenuAction(action: Int) {
        when (action) {
            VrMenu.ACT_RECENTER -> scene?.requestRecenterCountdown()
            VrMenu.ACT_STOP -> stopCaptureAndSelf()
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
        capture?.stop()
        teardownOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}
