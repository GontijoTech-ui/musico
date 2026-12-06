package com.example.bases

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.OpenableColumns
import com.example.bases.audio.AudioDecoder
import com.example.bases.separation.SeparationEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.CancellationException

/** Estado compartilhado entre o serviço e a tela. */
data class JobState(
    val running: Boolean = false,
    val step: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val jobStart: Long = 0L,
    val sepStart: Long = 0L,
    val message: String = ""
)

object SeparationJob {
    val state = MutableStateFlow(JobState())
}

/** Serviço em primeiro plano: a separação continua com a tela apagada ou com o app fechado na tela. */
class SeparationService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.bases.STOP"
        const val EXTRA_URI = "uri"
        private const val CHANNEL = "separacao"
        private const val NOTIF_ID = 1
        private const val DONE_ID = 2
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var cancelled = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        // sempre entra em primeiro plano logo de cara (exigência do Android)
        startForeground(NOTIF_ID, buildNotif("Preparando…", 0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        if (intent?.action == ACTION_STOP) { cancelled = true; return START_NOT_STICKY }
        if (SeparationJob.state.value.running) return START_NOT_STICKY
        val uriStr = intent?.getStringExtra(EXTRA_URI)
        if (uriStr == null) { stopSelf(); return START_NOT_STICKY }

        cancelled = false
        val start = SystemClock.elapsedRealtime()
        SeparationJob.state.value = JobState(running = true, step = "Etapa 1/3 · Lendo e decodificando o áudio", jobStart = start)

        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bases:separacao").apply { acquire(3 * 60 * 60 * 1000L) }

        scope.launch {
            var songDir: File? = null
            try {
                songDir = File(filesDir, "songs/${System.currentTimeMillis()}").apply { mkdirs() }
                File(songDir, "name.txt").writeText(displayName(Uri.parse(uriStr)))
                val pcm = AudioDecoder.decode(this@SeparationService, Uri.parse(uriStr))
                if (cancelled) throw CancellationException()

                setStep("Etapa 2/3 · Carregando o modelo")
                notifyProgress("Carregando o modelo…", 0, 0)
                val engine = SeparationEngine(File(filesDir, "htdemucs.onnx"))
                if (cancelled) throw CancellationException()

                val sepStart = SystemClock.elapsedRealtime()
                SeparationJob.state.value = SeparationJob.state.value.copy(step = "Etapa 3/3 · Separando as faixas", sepStart = sepStart)
                engine.separate(pcm, songDir, { d, t ->
                    SeparationJob.state.value = SeparationJob.state.value.copy(done = d, total = t)
                    notifyProgress("${if (t > 0) d * 100 / t else 0}% · trecho $d de $t", d, t)
                }, { cancelled })

                if (cancelled) { songDir.deleteRecursively(); finish("Cancelado.") }
                else { File(songDir, "ok.txt").writeText("ok"); finish("Pronto! Faixas salvas em ${songDir.name} (tempo total ${fmt(SystemClock.elapsedRealtime() - start)})", true) }
            } catch (e: Throwable) {
                songDir?.deleteRecursively()
                if (cancelled || e is CancellationException) finish("Cancelado.") else finish("Erro: ${e.message}")
            }
        }
        return START_NOT_STICKY
    }

    private fun displayName(uri: Uri): String {
        val raw = try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Throwable) { null }
        return raw?.substringBeforeLast('.')?.ifBlank { null } ?: "Música"
    }

    private fun setStep(s: String) { SeparationJob.state.value = SeparationJob.state.value.copy(step = s) }

    private fun finish(message: String, success: Boolean = false) {
        SeparationJob.state.value = JobState(running = false, message = message)
        wakeLock?.let { if (it.isHeld) it.release() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(if (success) "Separação concluída" else "Separação encerrada")
            .setContentText(message).setContentIntent(open).setAutoCancel(true).build()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(DONE_ID, n)
        stopSelf()
    }

    private fun notifyProgress(text: String, done: Int, total: Int) {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, buildNotif(text, done, total))
    }

    private fun buildNotif(text: String, done: Int, total: Int): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, SeparationService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Separando faixas")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(0, "Cancelar", stop).build())
        if (total > 0) b.setProgress(total, done, false) else b.setProgress(0, 0, true)
        return b.build()
    }

    private fun createChannel() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Separação de faixas", NotificationManager.IMPORTANCE_LOW))
    }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%02d:%02d".format(s / 60, s % 60)
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }
}
