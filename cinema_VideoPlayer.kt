package com.vrhub.proto

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import android.view.Surface

/**
 * Reprodutor de vídeo simples (MediaPlayer) que desenha numa Surface fornecida pelo renderer.
 * Todos os métodos devem ser chamados na thread principal.
 */
class VideoPlayer(private val context: Context) {

    companion object {
        private const val TAG = "VideoPlayer"
    }

    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var pendingUri: Uri? = null
    private var prepared = false
    private var looping = false

    var onVideoSize: ((Int, Int) -> Unit)? = null
    var onStarted: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    fun attachSurface(s: Surface) {
        if (!s.isValid) return
        surface = s
        try {
            player?.setSurface(s)
        } catch (e: Exception) {
            Log.w(TAG, "setSurface falhou", e)
        }
        val uri = pendingUri
        if (uri != null) {
            pendingUri = null
            startPlayback(uri)
        }
    }

    fun detachSurface() {
        surface = null
        try {
            player?.setSurface(null)
        } catch (e: Exception) {
            Log.w(TAG, "detach falhou", e)
        }
    }

    fun open(uri: Uri) {
        release()
        if (surface != null) {
            startPlayback(uri)
        } else {
            pendingUri = uri
        }
    }

    private fun startPlayback(uri: Uri) {
        try {
            val mp = MediaPlayer()
            prepared = false
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            mp.setSurface(surface)
            mp.isLooping = looping
            mp.setDataSource(context, uri)
            mp.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0) onVideoSize?.invoke(w, h)
            }
            mp.setOnPreparedListener { m ->
                prepared = true
                m.start()
                onStarted?.invoke()
            }
            mp.setOnErrorListener { _, what, extra ->
                onError?.invoke("Erro ao reproduzir o vídeo ($what/$extra)")
                true
            }
            mp.prepareAsync()
            player = mp
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao abrir vídeo", e)
            onError?.invoke("Não foi possível abrir o vídeo")
        }
    }

    fun isLooping(): Boolean = looping

    fun positionMs(): Int {
        val mp = player ?: return 0
        if (!prepared) return 0
        return try { mp.currentPosition } catch (e: Exception) { 0 }
    }

    fun durationMs(): Int {
        val mp = player ?: return 0
        if (!prepared) return 0
        return try { mp.duration } catch (e: Exception) { 0 }
    }

    fun isPlayingNow(): Boolean {
        val mp = player ?: return false
        if (!prepared) return false
        return try { mp.isPlaying } catch (e: Exception) { false }
    }

    fun seekToFraction(fraction: Float) {
        val mp = player ?: return
        if (!prepared) return
        try {
            val dur = mp.duration
            if (dur > 0) mp.seekTo((dur * fraction.coerceIn(0f, 1f)).toLong(), MediaPlayer.SEEK_CLOSEST)
        } catch (e: Exception) {
            Log.w(TAG, "seekToFraction falhou", e)
        }
    }

    fun setLooping(enabled: Boolean) {
        looping = enabled
        try {
            player?.isLooping = enabled
        } catch (e: Exception) {
            Log.w(TAG, "loop falhou", e)
        }
    }

    fun togglePlayPause() {
        val mp = player ?: return
        if (!prepared) return
        try {
            if (mp.isPlaying) mp.pause() else mp.start()
        } catch (e: Exception) {
            Log.w(TAG, "toggle falhou", e)
        }
    }

    fun play() {
        val mp = player ?: return
        if (!prepared) return
        try {
            if (!mp.isPlaying) mp.start()
        } catch (e: Exception) {
            Log.w(TAG, "play falhou", e)
        }
    }

    fun pause() {
        val mp = player ?: return
        if (!prepared) return
        try {
            if (mp.isPlaying) mp.pause()
        } catch (e: Exception) {
            Log.w(TAG, "pause falhou", e)
        }
    }

    fun seekBy(deltaMs: Int) {
        val mp = player ?: return
        if (!prepared) return
        try {
            val target = (mp.currentPosition + deltaMs).coerceIn(0, maxOf(0, mp.duration - 500))
            mp.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST)
        } catch (e: Exception) {
            Log.w(TAG, "seek falhou", e)
        }
    }

    fun release() {
        prepared = false
        pendingUri = null
        try {
            player?.release()
        } catch (e: Exception) {
            Log.w(TAG, "release falhou", e)
        }
        player = null
    }
}
