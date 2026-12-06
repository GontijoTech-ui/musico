package com.example.bases.separation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.example.bases.audio.Pcm
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.sqrt

/**
 * Separa um Pcm em stems usando StemSplitio/htdemucs-onnx.
 *
 * CONTRATO (conforme a página do modelo):
 *   entrada: "mix"   float32 [1, 2, 343980]
 *   saída  : "stems" float32 [1, 4, 2, 343980] -> drums, bass, other, vocals
 *
 * NORMALIZE_INPUT: o Demucs original normaliza (média/desvio) fora do modelo.
 * Se o resultado soar estranho (volume errado/distorcido), troque para false.
 */
class SeparationEngine(modelFile: File) {

    companion object {
        val STEMS = listOf("drums", "bass", "other", "vocals")
        const val SEGMENT = 343_980            // ~7,8 s a 44,1 kHz
        const val OVERLAP = SEGMENT / 4
        const val NORMALIZE_INPUT = true
    }

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            try { addNnapi() } catch (_: Throwable) { /* cai para CPU */ }
        }
        session = env.createSession(modelFile.absolutePath, opts)
    }

    /** Retorna map stem -> [canal L, canal R]. */
    fun separate(pcm: Pcm, onProgress: (Float) -> Unit): Map<String, Array<FloatArray>> {
        val n = pcm.left.size
        val acc = Array(STEMS.size) { Array(2) { FloatArray(n) } }
        val wsum = FloatArray(n)
        val step = SEGMENT - OVERLAP
        val win = FloatArray(SEGMENT) { i ->       // janela triangular p/ costurar os trechos
            val t = minOf(i, SEGMENT - 1 - i).toFloat() / OVERLAP
            minOf(1f, t + 0.01f)
        }

        var start = 0
        while (start < n) {
            val len = minOf(SEGMENT, n - start)
            val buf = FloatArray(2 * SEGMENT)       // zero-padding no fim
            System.arraycopy(pcm.left, start, buf, 0, len)
            System.arraycopy(pcm.right, start, buf, SEGMENT, len)

            // normalização usada pelo Demucs
            var mean = 0f
            for (i in 0 until SEGMENT) mean += (buf[i] + buf[SEGMENT + i]) * 0.5f
            mean /= SEGMENT
            var v = 0f
            for (i in 0 until SEGMENT) { val m = (buf[i] + buf[SEGMENT + i]) * 0.5f - mean; v += m * m }
            var std = sqrt(v / SEGMENT) + 1e-8f
            if (!NORMALIZE_INPUT) { std = 1f; mean = 0f }
            else for (i in buf.indices) buf[i] = (buf[i] - mean) / std

            val input = OnnxTensor.createTensor(env, FloatBuffer.wrap(buf), longArrayOf(1, 2, SEGMENT.toLong()))
            session.run(mapOf(session.inputNames.first() to input)).use { res ->
                @Suppress("UNCHECKED_CAST")
                val out = res[0].value as Array<Array<Array<FloatArray>>>   // [1][4][2][SEGMENT]
                for (s in STEMS.indices) for (c in 0..1) {
                    val src = out[0][s][c]
                    for (i in 0 until len) acc[s][c][start + i] += (src[i] * std + mean) * win[i]
                }
                for (i in 0 until len) wsum[start + i] += win[i]
            }
            input.close()

            onProgress(minOf(1f, (start + len).toFloat() / n))
            if (start + len >= n) break
            start += step
        }
        for (s in STEMS.indices) for (c in 0..1) for (i in 0 until n) acc[s][c][i] /= wsum[i].coerceAtLeast(1e-6f)
        return STEMS.indices.associate { STEMS[it] to acc[it] }
    }
}
