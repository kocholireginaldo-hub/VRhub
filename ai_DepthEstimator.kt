package com.vrhub.proto

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.widget.Toast
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Estimativa de profundidade por IA (MiDaS small, fp16, 256x256) em uma thread própria.
 * O modelo (~33 MB) é baixado uma única vez para a pasta interna do app.
 * A thread do GL entrega quadros por submit() e recolhe o mapa por takeResult().
 * Se algo falhar (download, GPU, modelo), o estado vira FAILED e o motor 3D usa a profundidade simples.
 */
class DepthEstimator(private val context: Context) {

    companion object {
        private const val TAG = "DepthEstimator"
        const val SIZE = 256
        private const val MODEL_FILE = "midas_small_256_fp16.tflite"
        private const val MODEL_URL =
            "https://huggingface.co/litert-community/MiDaS-small/resolve/main/midas_small_256_fp16.tflite"
        private const val MIN_MODEL_BYTES = 20_000_000L
    }

    enum class State { IDLE, DOWNLOADING, LOADING, READY, FAILED }

    @Volatile
    var state = State.IDLE
        private set

    val isReady: Boolean
        get() = state == State.READY

    private val mainHandler = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("vrhub-depth").also { it.start() }
    private val handler = Handler(thread.looper)

    private var interpreter: Interpreter? = null
    private var gpuDelegate: GpuDelegate? = null

    private val busy = AtomicBoolean(false)
    private val latest = AtomicReference<ByteArray?>(null)

    private val rgbaCopy = ByteArray(SIZE * SIZE * 4)
    private val inputBuf: ByteBuffer =
        ByteBuffer.allocateDirect(SIZE * SIZE * 3 * 4).order(ByteOrder.nativeOrder())
    private val outputBuf: ByteBuffer =
        ByteBuffer.allocateDirect(SIZE * SIZE * 4).order(ByteOrder.nativeOrder())
    private val outFloats = FloatArray(SIZE * SIZE)
    private val prevMap = FloatArray(SIZE * SIZE)
    private var lo = 0f
    private var hi = 1f
    private var hasRange = false

    // Normalização ImageNet pré-calculada por valor de byte
    private val lutR = FloatArray(256) { ((it / 255f) - 0.485f) / 0.229f }
    private val lutG = FloatArray(256) { ((it / 255f) - 0.456f) / 0.224f }
    private val lutB = FloatArray(256) { ((it / 255f) - 0.406f) / 0.225f }

    val isBusy: Boolean
        get() = busy.get()

    /** Inicia (uma vez) o download e o carregamento do modelo. Seguro chamar várias vezes. */
    @Synchronized
    fun ensureStarted() {
        if (state != State.IDLE) return
        state = State.DOWNLOADING
        handler.post { initModel() }
    }

    private fun toast(msg: String) {
        mainHandler.post {
            try {
                Toast.makeText(context.applicationContext, msg, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Log.w(TAG, "toast falhou", e)
            }
        }
    }

    private fun fail(msg: String, e: Throwable? = null) {
        Log.e(TAG, msg, e)
        state = State.FAILED
        toast("IA de profundidade indisponível: $msg Usando a profundidade simples.")
    }

    private fun initModel() {
        val file = File(context.filesDir, MODEL_FILE)
        if (!file.exists() || file.length() < MIN_MODEL_BYTES) {
            state = State.DOWNLOADING
            toast("Baixando o modelo de IA (cerca de 33 MB), só desta vez...")
            if (!download(file)) {
                fail("não consegui baixar o modelo (confira a internet).")
                return
            }
        }
        state = State.LOADING
        try {
            loadInterpreter(file)
            state = State.READY
            toast("IA de profundidade pronta.")
        } catch (e: Throwable) {
            // Modelo corrompido: apaga para tentar baixar de novo na próxima vez
            try {
                file.delete()
            } catch (ignored: Exception) {
            }
            fail("erro ao carregar o modelo.", e)
        }
    }

    private fun download(target: File): Boolean {
        val tmp = File(target.parentFile, "$MODEL_FILE.part")
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(MODEL_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            if (conn.responseCode != 200) {
                Log.w(TAG, "HTTP ${conn.responseCode} ao baixar o modelo")
                false
            } else {
                conn.inputStream.use { input ->
                    FileOutputStream(tmp).use { out -> input.copyTo(out) }
                }
                if (tmp.length() < MIN_MODEL_BYTES) {
                    tmp.delete()
                    false
                } else {
                    tmp.renameTo(target)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Falha no download", e)
            tmp.delete()
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun loadInterpreter(file: File) {
        val mapped = FileInputStream(file).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length()) }
        val options = Interpreter.Options()
        try {
            val d = GpuDelegate()
            options.addDelegate(d)
            gpuDelegate = d
        } catch (e: Throwable) {
            Log.w(TAG, "GPU indisponível, tentando CPU", e)
            options.setNumThreads(4)
        }
        val interp = Interpreter(mapped, options)
        val shape = interp.getInputTensor(0).shape()
        if (shape.size != 4 || shape[1] != SIZE || shape[2] != SIZE || shape[3] != 3) {
            interp.close()
            throw IllegalStateException("entrada inesperada do modelo")
        }
        // Rodada de aquecimento (também revela falhas da GPU antes de usar de verdade)
        inputBuf.rewind()
        outputBuf.rewind()
        interp.run(inputBuf, outputBuf)
        interpreter = interp
    }

    /**
     * Entrega um quadro RGBA 256x256 (linha 0 = topo da imagem). Chamado na thread do GL.
     * Retorna false se a IA não está pronta ou ainda está ocupada com o quadro anterior.
     */
    fun submit(rgba: ByteBuffer): Boolean {
        if (state != State.READY) return false
        if (!busy.compareAndSet(false, true)) return false
        rgba.rewind()
        rgba.get(rgbaCopy, 0, rgbaCopy.size)
        handler.post { infer() }
        return true
    }

    /** Último mapa de profundidade (R8 256x256, linha 0 = parte de baixo), ou null se não há novo. */
    fun takeResult(): ByteArray? = latest.getAndSet(null)

    private fun infer() {
        try {
            val interp = interpreter ?: return
            inputBuf.rewind()
            val fin = inputBuf.asFloatBuffer()
            var p = 0
            for (i in 0 until SIZE * SIZE) {
                fin.put(lutR[rgbaCopy[p].toInt() and 0xFF])
                fin.put(lutG[rgbaCopy[p + 1].toInt() and 0xFF])
                fin.put(lutB[rgbaCopy[p + 2].toInt() and 0xFF])
                p += 4
            }
            outputBuf.rewind()
            interp.run(inputBuf, outputBuf)
            outputBuf.rewind()
            outputBuf.asFloatBuffer().get(outFloats)

            var mn = Float.MAX_VALUE
            var mx = -Float.MAX_VALUE
            for (v in outFloats) {
                if (v < mn) mn = v
                if (v > mx) mx = v
            }
            if (!hasRange) {
                lo = mn
                hi = mx
                hasRange = true
            } else {
                lo += (mn - lo) * 0.15f
                hi += (mx - hi) * 0.15f
            }
            val scale = 1f / maxOf(hi - lo, 0.001f)

            val out = ByteArray(SIZE * SIZE)
            for (row in 0 until SIZE) {
                // A saída vem de cima para baixo; a textura do shader é de baixo para cima
                val src = (SIZE - 1 - row) * SIZE
                val dst = row * SIZE
                for (col in 0 until SIZE) {
                    val v = ((outFloats[src + col] - lo) * scale).coerceIn(0f, 1f)
                    val prev = prevMap[dst + col]
                    val nv = prev + (v - prev) * 0.6f
                    prevMap[dst + col] = nv
                    out[dst + col] = (nv * 255f + 0.5f).toInt().toByte()
                }
            }
            latest.set(out)
        } catch (e: Throwable) {
            fail("erro durante a estimativa.", e)
        } finally {
            busy.set(false)
        }
    }

    fun release() {
        state = State.FAILED
        handler.post {
            try {
                interpreter?.close()
                gpuDelegate?.close()
            } catch (e: Throwable) {
                Log.w(TAG, "release falhou", e)
            }
            interpreter = null
            gpuDelegate = null
            thread.quitSafely()
        }
    }
}
