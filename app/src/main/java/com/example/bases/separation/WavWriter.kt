package com.example.bases.separation

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object WavWriter {
    fun write(file: File, left: FloatArray, right: FloatArray, sr: Int = 44100) {
        val n = left.size
        val data = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) {
            data.putShort((left[i].coerceIn(-1f, 1f) * 32767).toInt().toShort())
            data.putShort((right[i].coerceIn(-1f, 1f) * 32767).toInt().toShort())
        }
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + n * 4).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2)
        h.putInt(sr).putInt(sr * 4).putShort(4).putShort(16)
        h.put("data".toByteArray()).putInt(n * 4)
        RandomAccessFile(file, "rw").use { it.setLength(0); it.write(h.array()); it.write(data.array()) }
    }
}
