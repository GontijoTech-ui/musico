package com.example.bases.separation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.example.bases.audio.Pcm
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.sqrt

/**
 * Separa usando StemSplitio/htdemucs-onnx.
 *   entrada: "mix"   float32 [1, 2, 343980]
 *   saída  : "stems" float32 [1, 4, 2, 343980] -> drums, bass, other, vocals
 *
 * Processa em trechos e grava cada faixa direto no disco (pouca memória).
 * NORMALIZE_INPUT: se o som sair estranho, troque para false.
 */
class SeparationEngine(modelFile: File) {

    companion object {
        val STEMS = listOf("drums", "bass", "other", "vocals")
        const val SEGMENT = 343_980
        const val OVERLAP = SEGMENT / 10   // menos sobreposição = menos trechos = mais rápido
        const val NORMALIZE_INPUT = true
    }

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(7)
            // NNAPI desativado: com este modelo costuma deixar a execução mais lenta que a CPU pura
        }
        session = env.createSession(modelFile.absolutePath, opts)
    }

    /** onProgress(trechosConcluidos, totalDeTrechos) */
    fun separate(pcm: Pcm, outDir: File, onProgress: (Int, Int) -> Unit, cancelled: () -> Boolean = { false }) {
        val n = pcm.left.size
        val step = SEGMENT - OVERLAP
        val totalChunks = if (n <= SEGMENT) 1 else 1 + Math.ceil((n - SEGMENT).toDouble() / step).toInt()
        var done = 0
        onProgress(0, totalChunks)
        val writers = STEMS.map { StreamingWavWriter(File(outDir, "$it.wav")) }
        // acumuladores só do tamanho de UM trecho
        val acc = Array(STEMS.size) { Array(2) { FloatArray(SEGMENT) } }
        val wsum = FloatArray(SEGMENT)
        val win = FloatArray(SEGMENT) { i ->
            minOf(1f, minOf(i, SEGMENT - 1 - i).toFloat() / OVERLAP + 0.01f)
        }
        val tmpL = FloatArray(SEGMENT); val tmpR = FloatArray(SEGMENT)

        try {
            var start = 0
            while (true) {
                if (cancelled()) break
                val len = minOf(SEGMENT, n - start)
                val last = start + len >= n
                val buf = FloatArray(2 * SEGMENT)
                System.arraycopy(pcm.left, start, buf, 0, len)
                System.arraycopy(pcm.right, start, buf, SEGMENT, len)

                var mean = 0f
                var std = 1f
                if (NORMALIZE_INPUT) {
                    for (i in 0 until SEGMENT) mean += (buf[i] + buf[SEGMENT + i]) * 0.5f
                    mean /= SEGMENT
                    var v = 0f
                    for (i in 0 until SEGMENT) { val m = (buf[i] + buf[SEGMENT + i]) * 0.5f - mean; v += m * m }
                    std = sqrt(v / SEGMENT) + 1e-8f
                    for (i in buf.indices) buf[i] = (buf[i] - mean) / std
                }

                val input = OnnxTensor.createTensor(env, FloatBuffer.wrap(buf), longArrayOf(1, 2, SEGMENT.toLong()))
                session.run(mapOf(session.inputNames.first() to input)).use { res ->
                    @Suppress("UNCHECKED_CAST")
                    val out = res[0].value as Array<Array<Array<FloatArray>>>
                    for (s in STEMS.indices) for (c in 0..1) {
                        val src = out[0][s][c]; val a = acc[s][c]
                        for (i in 0 until len) a[i] += (src[i] * std + mean) * win[i]
                    }
                    for (i in 0 until len) wsum[i] += win[i]
                }
                input.close()

                // quanto já está "fechado" e pode ir para o disco
                val emit = if (last) len else step
                for (s in STEMS.indices) {
                    for (i in 0 until emit) {
                        val w = wsum[i].coerceAtLeast(1e-6f)
                        tmpL[i] = acc[s][0][i] / w; tmpR[i] = acc[s][1][i] / w
                    }
                    writers[s].write(tmpL, tmpR, emit)
                }
                done++; onProgress(done, totalChunks)
                if (last) break

                // desliza o que sobrou (a sobreposição) para o começo
                for (s in STEMS.indices) for (c in 0..1) {
                    val a = acc[s][c]
                    System.arraycopy(a, step, a, 0, OVERLAP)
                    java.util.Arrays.fill(a, OVERLAP, SEGMENT, 0f)
                }
                System.arraycopy(wsum, step, wsum, 0, OVERLAP)
                java.util.Arrays.fill(wsum, OVERLAP, SEGMENT, 0f)
                start += step
            }
        } finally {
            writers.forEach { it.close() }
        }
    }
}
