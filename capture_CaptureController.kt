package com.vrhub.proto

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface
import android.view.WindowManager

/**
 * Controla a sessão MediaProjection e a VirtualDisplay que alimenta a Surface
 * fornecida por CinemaScene.onSurfaceReady.
 *
 * Fluxo típico:
 * 1. Activity obtém o Intent de consentimento via CaptureLauncher.
 * 2. Após onActivityResult, o OverlayService chama [start] com resultCode + data
 *    e a Surface já pronta.
 * 3. A captura é enviada para a Surface; o jogo continua em primeiro plano.
 *
 * Observação: em Android 14+ o MediaProjection exige FGS do tipo mediaProjection
 * já em execução antes de getMediaProjection().
 */
class CaptureController(private val context: Context) {

    companion object {
        private const val TAG = "CaptureController"

        /** Resolução alvo da VirtualDisplay (largura). Ajuste conforme dispositivo. */
        const val TARGET_WIDTH = 1920

        /** Resolução alvo da VirtualDisplay (altura). */
        const val TARGET_HEIGHT = 1080

        /** DPI da VirtualDisplay (não precisa ser o real do aparelho). */
        const val TARGET_DPI = 320
    }

    private val projectionManager =
        context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var targetSurface: Surface? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection.onStop() — usuário ou sistema encerrou a captura")
            releaseVirtualDisplay()
            mediaProjection = null
            onStopped?.invoke()
        }

        // Android 14+: avisa quando o app capturado deixa de ficar visível (Início, Recentes...)
        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            Log.i(TAG, "Conteúdo capturado visível = $isVisible")
            mainHandler.post { onContentVisibility?.invoke(isVisible) }
        }
    }

    /** true = o app capturado está visível; false = foi para segundo plano ou está encoberto. */
    var onContentVisibility: ((Boolean) -> Unit)? = null

    /** Chamado quando a projeção é interrompida (pelo usuário ou pelo sistema). */
    var onStopped: (() -> Unit)? = null

    /**
     * Inicia a captura usando o resultado de startActivityForResult do consentimento.
     * Deve ser chamado a partir do serviço em primeiro plano (já com startForeground).
     *
     * @param resultCode RESULT_OK ou outro
     * @param data Intent de retorno do diálogo de captura
     * @param surface Surface entregue por CinemaScene.onSurfaceReady
     * @return true se a VirtualDisplay foi criada com sucesso
     */
    fun start(resultCode: Int, data: Intent, surface: Surface): Boolean {
        if (resultCode != Activity.RESULT_OK) {
            Log.w(TAG, "Consentimento de captura negado (resultCode=$resultCode)")
            return false
        }
        if (mediaProjection != null) {
            Log.w(TAG, "Já existe uma sessão MediaProjection ativa")
            return false
        }

        try {
            val projection = projectionManager.getMediaProjection(resultCode, data)
                ?: run {
                    Log.e(TAG, "getMediaProjection retornou null")
                    return false
                }

            // Obrigatório registrar o callback antes de createVirtualDisplay (API 34+)
            projection.registerCallback(projectionCallback, mainHandler)
            mediaProjection = projection
            targetSurface = surface

            val (w, h, dpi) = resolveDisplayMetrics()
            virtualDisplay = projection.createVirtualDisplay(
                "VRHubCapture",
                w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null, // callback
                mainHandler
            )

            if (virtualDisplay == null) {
                Log.e(TAG, "createVirtualDisplay falhou")
                release()
                return false
            }

            Log.i(TAG, "VirtualDisplay criada: ${w}x${h} @ ${dpi}dpi → Surface")
            return true
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException em start (ordem FGS / permissão?)", e)
            release()
            return false
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao iniciar captura", e)
            release()
            return false
        }
    }

    /**
     * Redimensiona a VirtualDisplay (ex.: após rotação ou mudança de Surface).
     * Se a Surface mudar, chame [updateSurface] em vez disso.
     */
    fun resize(width: Int, height: Int, dpi: Int = TARGET_DPI) {
        val vd = virtualDisplay ?: return
        try {
            vd.resize(width, height, dpi)
            Log.i(TAG, "VirtualDisplay redimensionada: ${width}x${height}")
        } catch (e: Exception) {
            Log.e(TAG, "resize falhou", e)
        }
    }

    /**
     * Troca a Surface de destino (necessário se o CinemaScene recriar a SurfaceTexture,
     * por exemplo depois de apagar e acender a tela).
     */
    fun updateSurface(newSurface: Surface) {
        val vd = virtualDisplay ?: return
        targetSurface = newSurface
        try {
            vd.setSurface(newSurface)
            Log.i(TAG, "Surface da VirtualDisplay atualizada")
        } catch (e: Exception) {
            Log.e(TAG, "updateSurface falhou", e)
        }
    }

    /** Tamanho que a VirtualDisplay vai usar (para dimensionar o buffer da SurfaceTexture antes). */
    fun plannedSize(): Pair<Int, Int> {
        val (w, h, _) = resolveDisplayMetrics()
        return Pair(w, h)
    }

    /** Encerra a sessão de captura e libera recursos. */
    fun stop() {
        release()
    }

    val isActive: Boolean
        get() = mediaProjection != null && virtualDisplay != null

    private fun release() {
        releaseVirtualDisplay()
        mediaProjection?.let { proj ->
            try {
                proj.unregisterCallback(projectionCallback)
            } catch (e: Exception) { Log.w(TAG, "unregisterCallback falhou", e) }
            try {
                proj.stop()
            } catch (e: Exception) { Log.w(TAG, "MediaProjection.stop falhou", e) }
        }
        mediaProjection = null
        targetSurface = null
    }

    private fun releaseVirtualDisplay() {
        try {
            virtualDisplay?.release()
        } catch (e: Exception) { Log.w(TAG, "VirtualDisplay.release falhou", e) }
        virtualDisplay = null
    }

    /**
     * Resolve largura/altura/dpi para a VirtualDisplay.
     * Preferimos resolução fixa (TARGET_*) para previsibilidade de latência e bandwidth.
     * Se o display físico for menor, usamos o físico para evitar upscaling desnecessário.
     */
    private fun resolveDisplayMetrics(): Triple<Int, Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)

        val physW = metrics.widthPixels.coerceAtLeast(1)
        val physH = metrics.heightPixels.coerceAtLeast(1)
        val dpi = metrics.densityDpi.coerceIn(160, 640)

        // Mantém aspect ratio do display físico, limitado a TARGET_*
        val targetW: Int
        val targetH: Int
        if (physW >= physH) {
            // paisagem
            targetW = TARGET_WIDTH.coerceAtMost(physW)
            targetH = (targetW * physH / physW.toFloat()).toInt().coerceAtLeast(1)
        } else {
            targetH = TARGET_HEIGHT.coerceAtMost(physH)
            targetW = (targetH * physW / physH.toFloat()).toInt().coerceAtLeast(1)
        }
        return Triple(targetW, targetH, dpi)
    }
}
