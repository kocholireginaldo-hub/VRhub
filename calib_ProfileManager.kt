package com.vrhub.proto

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.io.File

/**
 * Persistência de perfis de calibração.
 * Separa perfil do visor (físico) de perfil da experiência (UI).
 */
class ProfileManager(private val context: Context) {

    companion object {
        private const val TAG = "ProfileManager"
        private const val PREFS_NAME = "vrhub_prefs"
        private const val KEY_VISOR = "visor_profile"
        private const val KEY_EXPERIENCE = "experience_profile"
        private const val FILE_VISOR = "visor_profile.json"
        private const val FILE_EXPERIENCE = "experience_profile.json"
    }

    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveVisorProfile(params: CalibrationParams): Boolean {
        return try {
            val json = gson.toJson(params)
            prefs.edit().putString(KEY_VISOR, json).apply()
            File(context.filesDir, FILE_VISOR).writeText(json)
            Log.i(TAG, "Visor profile saved")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save visor profile", e)
            false
        }
    }

    fun loadVisorProfile(): CalibrationParams? {
        return try {
            val file = File(context.filesDir, FILE_VISOR)
            val json = if (file.exists()) file.readText() else prefs.getString(KEY_VISOR, null)
            if (json != null) gson.fromJson(json, CalibrationParams::class.java) else null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load visor profile", e)
            null
        }
    }

    data class ExperienceProfile(
        var showFps: Boolean = true,
        var panelVisible: Boolean = true,
        var lastPreset: String = "center"
    )

    fun saveExperienceProfile(profile: ExperienceProfile): Boolean {
        return try {
            val json = gson.toJson(profile)
            prefs.edit().putString(KEY_EXPERIENCE, json).apply()
            File(context.filesDir, FILE_EXPERIENCE).writeText(json)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save experience profile", e)
            false
        }
    }

    fun loadExperienceProfile(): ExperienceProfile {
        return try {
            val file = File(context.filesDir, FILE_EXPERIENCE)
            val json = if (file.exists()) file.readText() else prefs.getString(KEY_EXPERIENCE, null)
            if (json != null) gson.fromJson(json, ExperienceProfile::class.java)
            else ExperienceProfile()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load experience profile", e)
            ExperienceProfile()
        }
    }
}
