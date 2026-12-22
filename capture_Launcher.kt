package com.vrhub.proto

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * Helper estático para a Activity solicitar as permissões necessárias e
 * iniciar / parar o OverlayService de captura.
 *
 * Uso mínimo na MainActivity:
 *   - CaptureLauncher.requestOverlayPermission(activity)   // se necessário
 *   - CaptureLauncher.requestCaptureConsent(activity, REQUEST_CODE)
 *   - no onActivityResult / ActivityResultCallback:
 *         CaptureLauncher.startOverlayService(activity, resultCode, data)
 *   - para parar: CaptureLauncher.stopOverlayService(activity)
 */
object CaptureLauncher {

    private const val TAG = "CaptureLauncher"

    /**
     * Verifica se a permissão SYSTEM_ALERT_WINDOW (sobreposição) está concedida.
     */
    fun canDrawOverlays(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    /**
     * Abre a tela de configurações para o usuário conceder "Exibir sobre outros apps".
     * Chame quando [canDrawOverlays] retornar false.
     */
    fun requestOverlayPermission(activity: Activity, requestCode: Int = 0) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${activity.packageName}")
        )
        activity.startActivityForResult(intent, requestCode)
    }

    /**
     * Lança o diálogo de consentimento MediaProjection.
     *
     * Em API 34+ usamos MediaProjectionConfig.createConfigForUserChoice() para
     * permitir que o usuário escolha "um único app" (recomendado para evitar
     * capturar a própria sobreposição) ou a tela inteira.
     *
     * O resultado deve ser tratado em onActivityResult e passado a
     * [startOverlayService].
     */
    fun requestCaptureConsent(activity: Activity, requestCode: Int) {
        val mgr = activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Android 14+: deixa o usuário escolher app único ou tela inteira
            mgr.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())
        } else {
            mgr.createScreenCaptureIntent()
        }
        activity.startActivityForResult(intent, requestCode)
    }

    /**
     * Inicia o OverlayService em primeiro plano com o resultado do consentimento.
     * O serviço chama startForeground e, em seguida, getMediaProjection.
     *
     * Pré-condições:
     *  - canDrawOverlays == true
     *  - resultCode == Activity.RESULT_OK e data != null
     */
    fun startOverlayService(context: Context, resultCode: Int, data: Intent?) {
        if (data == null) {
            Log.w(TAG, "startOverlayService: data nulo")
            return
        }
        if (!canDrawOverlays(context)) {
            Log.w(TAG, "startOverlayService: SYSTEM_ALERT_WINDOW não concedida")
            return
        }
        val intent = Intent(context, OverlayService::class.java).apply {
            action = OverlayService.ACTION_START
            putExtra(OverlayService.EXTRA_RESULT_CODE, resultCode)
            putExtra(OverlayService.EXTRA_RESULT_DATA, data)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
        Log.i(TAG, "OverlayService solicitado (startForegroundService)")
    }

    /** Encerra o OverlayService e a sessão de captura. */
    fun stopOverlayService(context: Context) {
        context.startService(OverlayService.stopIntent(context))
        Log.i(TAG, "OverlayService stop solicitado")
    }

    /**
     * Variante que força captura da tela inteira (sem opção de app único).
     * Útil se a UI de escolha de app for indesejada.
     * Disponível apenas em API 34+.
     */
    @RequiresApi(34)
    fun requestFullDisplayConsent(activity: Activity, requestCode: Int) {
        val mgr = activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager
        val intent = mgr.createScreenCaptureIntent(
            MediaProjectionConfig.createConfigForDefaultDisplay()
        )
        activity.startActivityForResult(intent, requestCode)
    }
}
