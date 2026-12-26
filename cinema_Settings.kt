package com.vrhub.proto

import android.content.Context

/** Guarda e restaura os ajustes do Cinema (tamanho, curvatura, distância, lente), com tela separada para o Modo Jogo. */
object CinemaSettings {

    private const val PREFS = "vrhub_cinema"
    private const val GAME = "game_"

    /** Tela (distância, tamanho, curvatura) é separada por modo; a lente (k1, k2, fov) é do visor. */
    fun load(context: Context, scene: CinemaScene, game: Boolean = false) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Instalação nova começa no modo Sala de TV; quem já ajustou mantém a sua tela
        if (!p.contains("dist") && !p.contains("angle")) {
            scene.screenAngleDeg = ScreenFormats.DEFAULT_ANGLE[1]
            scene.curvature = 0f
        }
        scene.leveled = p.getBoolean("seated", true)
        scene.screenDistance = p.getFloat("dist", scene.screenDistance)
        scene.screenAngleDeg = p.getFloat("angle", scene.screenAngleDeg)
        scene.curvature = p.getFloat("curve", scene.curvature)
        if (game) {
            // Sem valores próprios ainda, o Jogo parte dos valores atuais do Cinema
            scene.screenDistance = p.getFloat(GAME + "dist", scene.screenDistance)
            scene.screenAngleDeg = p.getFloat(GAME + "angle", scene.screenAngleDeg)
            scene.curvature = p.getFloat(GAME + "curve", scene.curvature)
        }
        scene.depthIntensity = p.getFloat((if (game) GAME else "") + "depth", 0f)
        scene.depthConvergence = p.getFloat("depth_conv", scene.depthConvergence)
        scene.depthUseAi = p.getBoolean("depth_ai", true)
        scene.depthSoftness = p.getFloat("depth_soft", scene.depthSoftness)
        scene.depthMotionCut = p.getFloat("depth_motion", scene.depthMotionCut)
        scene.k1 = p.getFloat("k1", scene.k1)
        scene.k2 = p.getFloat("k2", scene.k2)
        scene.fovDeg = p.getFloat("fov", scene.fovDeg)
    }

    fun save(context: Context, scene: CinemaScene, game: Boolean = false) {
        val prefix = if (game) GAME else ""
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat(prefix + "dist", scene.screenDistance)
            .putFloat(prefix + "angle", scene.screenAngleDeg)
            .putFloat(prefix + "curve", scene.curvature)
            .putFloat(prefix + "depth", scene.depthIntensity)
            .putFloat("depth_conv", scene.depthConvergence)
            .putBoolean("depth_ai", scene.depthUseAi)
            .putFloat("depth_soft", scene.depthSoftness)
            .putFloat("depth_motion", scene.depthMotionCut)
            .putFloat("k1", scene.k1)
            .putFloat("k2", scene.k2)
            .putFloat("fov", scene.fovDeg)
            .apply()
    }
}
