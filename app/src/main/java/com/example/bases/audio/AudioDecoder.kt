package com.example.bases.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/** Áudio estéreo float [-1,1] a 44.1 kHz. */
class Pcm(val left: FloatArray, val right: FloatArray)

object AudioDecoder {
    const val TARGET_SR = 44100

    fun decode(context: Context, uri: Uri): Pcm {
        val ex = MediaExtractor()
        ex.setDataSource(context, uri, null)
        val track = (0 until ex.trackCount).first {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
        }
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()

        var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val out = ArrayList<ShortArray>()
        val info = MediaCodec.BufferInfo()
        var inDone = false
        var outDone = false
        while (!outDone) {
            if (!inDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance()
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            if (o >= 0) {
                val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                val arr = ShortArray(buf.remaining()); buf.get(arr); out.add(arr)
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
            } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val nf = codec.outputFormat
                sr = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
        }
        codec.stop(); codec.release(); ex.release()

        val total = out.sumOf { it.size } / ch
        var l = FloatArray(total); var r = FloatArray(total)
        var idx = 0
        for (blk in out) {
            var k = 0
            while (k + ch <= blk.size) {
                l[idx] = blk[k] / 32768f
                r[idx] = if (ch > 1) blk[k + 1] / 32768f else l[idx]
                idx++; k += ch
            }
            blk.fill(0)
        }
        out.clear()
        if (sr != TARGET_SR) { l = resample(l, sr); r = resample(r, sr) }
        return Pcm(l, r)
    }

    // Reamostragem linear simples (suficiente para o MVP).
    private fun resample(x: FloatArray, from: Int): FloatArray {
        val n = (x.size.toLong() * TARGET_SR / from).toInt()
        val y = FloatArray(n)
        val ratio = from.toDouble() / TARGET_SR
        for (i in 0 until n) {
            val p = i * ratio; val i0 = p.toInt(); val f = (p - i0).toFloat()
            val a = x[i0.coerceAtMost(x.size - 1)]; val b = x[(i0 + 1).coerceAtMost(x.size - 1)]
            y[i] = a + (b - a) * f
        }
        return y
    }
}
