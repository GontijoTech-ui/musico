package com.example.bases.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel

/**
 * Toca as 4 faixas (WAV 16 bits estéreo 44,1 kHz) em sincronia perfeita, com volume por faixa.
 * Os arquivos são mapeados (mmap), então quase não usam memória do app.
 * Ordem das faixas: voz, outros (violão etc.), baixo, bateria.
 */
class MixerPlayer(dir: File) {

    companion object {
        val STEMS = listOf("vocals", "other", "bass", "drums")
        const val SR = 44100
        private const val HEADER = 44L
    }

    private val buffers: List<ShortBuffer>
    val totalFrames: Long
    private val gains = FloatArray(STEMS.size) { 1f }

    private val lock = Any()
    private var pos = 0L
    private var gen = 0
    @Volatile var playing = false
        private set
    @Volatile private var alive = true

    private val track: AudioTrack
    private val thread: Thread

    init {
        buffers = STEMS.map { name ->
            RandomAccessFile(File(dir, "$name.wav"), "r").use { raf ->
                raf.channel.map(FileChannel.MapMode.READ_ONLY, HEADER, raf.length() - HEADER)
                    .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            }
        }
        totalFrames = buffers.minOf { it.limit() } / 2L

        val minBuf = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SR)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(maxOf(minBuf, 32768))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        thread = Thread({ loop() }, "mixer").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    private fun loop() {
        val chunk = 2048
        val out = ShortArray(chunk * 2)
        while (alive) {
            var startPos = 0L
            var gen0 = 0
            val ready = synchronized(lock) {
                if (playing && pos < totalFrames) { startPos = pos; gen0 = gen; true }
                else {
                    if (playing) { playing = false; try { track.pause() } catch (_: Throwable) { } } // chegou ao fim
                    false
                }
            }
            if (!ready) { Thread.sleep(30); continue }

            val n = minOf(chunk.toLong(), totalFrames - startPos).toInt()
            val base = (startPos * 2).toInt()
            for (i in 0 until n * 2) {
                var sum = 0f
                for (s in buffers.indices) sum += buffers[s].get(base + i) * gains[s]
                out[i] = sum.coerceIn(-32768f, 32767f).toInt().toShort()
            }
            track.write(out, 0, n * 2)
            synchronized(lock) { if (gen == gen0) pos = startPos + n }
        }
    }

    fun setGain(index: Int, value: Float) { gains[index] = value.coerceIn(0f, 1f) }

    fun positionFrames(): Long = synchronized(lock) { pos }

    fun play() {
        synchronized(lock) {
            if (pos >= totalFrames) { track.pause(); track.flush(); gen++; pos = 0 }
            playing = true
            track.play()
        }
    }

    fun pause() {
        synchronized(lock) {
            playing = false
            track.pause()
        }
    }

    fun seekTo(frame: Long) {
        synchronized(lock) {
            val was = playing
            track.pause(); track.flush()
            gen++
            pos = frame.coerceIn(0L, totalFrames)
            if (was) track.play()
        }
    }

    fun release() {
        alive = false
        playing = false
        try { track.pause(); track.flush() } catch (_: Throwable) { }
        try { thread.join(500) } catch (_: Throwable) { }
        try { track.release() } catch (_: Throwable) { }
    }
}
