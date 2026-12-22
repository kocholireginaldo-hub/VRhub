package com.vrhub.proto

import android.content.Context

/** Guarda e restaura os ajustes do Cinema (tamanho, curvatura, distância, lente), usados também na captura. */
object CinemaSettings {

    private const val PREFS = "vrhub_cinema"

    fun load(context: Context, scene: CinemaScene) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        scene.screenDistance = p.getFloat("dist", scene.screenDistance)
        scene.screenAngleDeg = p.getFloat("angle", scene.screenAngleDeg)
        scene.curvature = p.getFloat("curve", scene.curvature)
        scene.k1 = p.getFloat("k1", scene.k1)
        scene.k2 = p.getFloat("k2", scene.k2)
        scene.fovDeg = p.getFloat("fov", scene.fovDeg)
    }

    fun save(context: Context, scene: CinemaScene) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("dist", scene.screenDistance)
            .putFloat("angle", scene.screenAngleDeg)
            .putFloat("curve", scene.curvature)
            .putFloat("k1", scene.k1)
            .putFloat("k2", scene.k2)
            .putFloat("fov", scene.fovDeg)
            .apply()
    }
}
