package com.example.bases.separation

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Grava WAV estéreo 16 bits aos poucos, sem guardar a música inteira na memória. */
class StreamingWavWriter(file: File, private val sr: Int = 44100) {
    private val raf = RandomAccessFile(file, "rw").apply { setLength(0); write(ByteArray(44)) }
    private var frames = 0L

    fun write(left: FloatArray, right: FloatArray, count: Int) {
        val b = ByteBuffer.allocate(count * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            b.putShort((left[i].coerceIn(-1f, 1f) * 32767).toInt().toShort())
            b.putShort((right[i].coerceIn(-1f, 1f) * 32767).toInt().toShort())
        }
        raf.write(b.array()); frames += count
    }

    fun close() {
        val dataBytes = (frames * 4).toInt()
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2)
        h.putInt(sr).putInt(sr * 4).putShort(4).putShort(16)
        h.put("data".toByteArray()).putInt(dataBytes)
        raf.seek(0); raf.write(h.array()); raf.close()
    }
}
