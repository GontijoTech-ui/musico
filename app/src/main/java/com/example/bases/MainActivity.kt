package com.example.bases

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.bases.player.MixerPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val modelFile by lazy { File(filesDir, "htdemucs.onnx") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { Root() } } }
    }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%02d:%02d".format(s / 60, s % 60)
    }

    private fun startJob(uri: Uri) {
        startForegroundService(Intent(this, SeparationService::class.java).putExtra(SeparationService.EXTRA_URI, uri.toString()))
    }

    // ---------- biblioteca ----------
    private fun loadSongs(): List<File> =
        File(filesDir, "songs").listFiles()
            ?.filter { File(it, "vocals.wav").exists() && (File(it, "ok.txt").exists() || !File(it, "name.txt").exists()) }
            ?.sortedByDescending { it.name } ?: emptyList()

    private fun songTitle(d: File): String {
        val n = File(d, "name.txt").takeIf { it.exists() }?.readText()?.trim()
        if (!n.isNullOrEmpty()) return n
        return "Música de " + SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(d.lastModified()))
    }

    @Composable
    private fun Root() {
        var current by remember { mutableStateOf<File?>(null) }
        val c = current
        if (c == null) LibraryScreen { current = it } else PlayerScreen(c) { current = null }
    }

    @Composable
    private fun LibraryScreen(onOpen: (File) -> Unit) {
        val scope = rememberCoroutineScope()
        val job by SeparationJob.state.collectAsState()

        var songs by remember { mutableStateOf(loadSongs()) }
        var hasModel by remember { mutableStateOf(modelFile.exists() && modelFile.length() > 1_000_000) }
        var status by remember { mutableStateOf(if (hasModel) "" else "Primeiro, escolha o arquivo do modelo (htdemucs.onnx)") }
        var copying by remember { mutableStateOf(false) }
        var pendingUri by remember { mutableStateOf<Uri?>(null) }
        var toDelete by remember { mutableStateOf<File?>(null) }
        var now by remember { mutableStateOf(SystemClock.elapsedRealtime()) }

        LaunchedEffect(job.running) { songs = loadSongs(); while (job.running) { now = SystemClock.elapsedRealtime(); delay(500) } }

        val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            copying = true; status = "Copiando modelo…"
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(uri)!!.use { i -> modelFile.outputStream().use { o -> i.copyTo(o) } }
                    }
                    hasModel = true; status = "Modelo pronto."
                } catch (e: Throwable) { status = "Erro ao copiar modelo: ${e.message}" }
                copying = false
            }
        }
        val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            pendingUri?.let { startJob(it) }; pendingUri = null
        }
        val songPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) { }
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                pendingUri = uri; notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else startJob(uri)
        }

        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Spacer(Modifier.height(24.dp))
            Text("Bases", style = MaterialTheme.typography.headlineLarge)

            if (job.running) {
                Text("Separando em segundo plano — pode sair do app.")
                Text(job.step, style = MaterialTheme.typography.titleSmall)
                val elapsed = now - job.jobStart
                if (job.total > 0) {
                    val frac = job.done.toFloat() / job.total
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().height(10.dp))
                    Text("${(frac * 100).toInt()}%  ·  Trecho ${job.done} de ${job.total}", style = MaterialTheme.typography.titleMedium)
                    val sepElapsed = now - job.sepStart
                    val eta = if (job.done > 0) sepElapsed * (job.total - job.done) / job.done else -1L
                    Text("Decorrido ${fmt(elapsed)}  ·  Restante ${if (eta >= 0) "~" + fmt(eta) else "calculando…"}")
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(10.dp))
                    Text("Decorrido ${fmt(elapsed)}")
                }
                OutlinedButton(onClick = {
                    startService(Intent(this@MainActivity, SeparationService::class.java).setAction(SeparationService.ACTION_STOP))
                }) { Text("Cancelar") }
            } else {
                val msg = if (job.message.isNotEmpty()) job.message else status
                if (msg.isNotEmpty()) Text(msg)
                if (copying) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(10.dp))
                if (!hasModel) Button(enabled = !copying, onClick = { modelPicker.launch(arrayOf("*/*")) }) { Text("Escolher modelo (.onnx)") }
                else Button(enabled = !copying, onClick = { songPicker.launch(arrayOf("audio/*")) }) { Text("Importar e separar") }
            }

            Spacer(Modifier.height(8.dp))
            Text("Suas músicas", style = MaterialTheme.typography.titleMedium)
            if (songs.isEmpty()) Text("Nenhuma música separada ainda.")
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(songs, key = { it.name }) { dir ->
                    Card(Modifier.fillMaxWidth().clickable { onOpen(dir) }) {
                        Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(songTitle(dir), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            TextButton(onClick = { toDelete = dir }) { Text("Excluir") }
                        }
                    }
                }
            }
        }

        toDelete?.let { d ->
            AlertDialog(
                onDismissRequest = { toDelete = null },
                title = { Text("Excluir música?") },
                text = { Text(songTitle(d)) },
                confirmButton = { TextButton(onClick = { d.deleteRecursively(); songs = loadSongs(); toDelete = null }) { Text("Excluir") } },
                dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancelar") } }
            )
        }
    }

    // ---------- player / mixer ----------
    @Composable
    private fun PlayerScreen(dir: File, onBack: () -> Unit) {
        val player = remember(dir) { runCatching { MixerPlayer(dir) }.getOrNull() }
        DisposableEffect(player) { onDispose { player?.release() } }
        BackHandler { onBack() }

        if (player == null) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Spacer(Modifier.height(24.dp))
                Text("Não foi possível abrir as faixas desta música.")
                Button(onClick = onBack) { Text("Voltar") }
            }
            return
        }

        val labels = listOf("Voz", "Violão e outros", "Baixo", "Bateria")
        val vols = remember { mutableStateListOf(1f, 1f, 1f, 1f) }
        val muted = remember { mutableStateListOf(false, false, false, false) }
        var playing by remember { mutableStateOf(false) }
        var pos by remember { mutableStateOf(0L) }
        var dragging by remember { mutableStateOf(false) }
        var dragValue by remember { mutableStateOf(0f) }

        fun applyGains() { for (i in 0..3) player.setGain(i, if (muted[i]) 0f else vols[i]) }
        fun time(frames: Long): String { val s = frames / MixerPlayer.SR; return "%d:%02d".format(s / 60, s % 60) }

        LaunchedEffect(player) {
            while (true) {
                if (!dragging) pos = player.positionFrames()
                playing = player.playing
                delay(200)
            }
        }

        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onBack) { Text("← Voltar") }
            Text(songTitle(dir), style = MaterialTheme.typography.titleLarge)

            val total = maxOf(1L, player.totalFrames)
            Slider(
                value = if (dragging) dragValue else pos.toFloat(),
                onValueChange = { dragging = true; dragValue = it },
                onValueChangeFinished = { player.seekTo(dragValue.toLong()); pos = dragValue.toLong(); dragging = false },
                valueRange = 0f..total.toFloat()
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(time(if (dragging) dragValue.toLong() else pos)); Text(time(total))
            }
            Button(onClick = { if (playing) player.pause() else player.play(); playing = player.playing },
                modifier = Modifier.fillMaxWidth()) { Text(if (playing) "Pausar" else "Tocar") }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { for (i in 0..3) muted[i] = (i == 0); applyGains() }) { Text("Sem voz") }
                OutlinedButton(onClick = { for (i in 0..3) muted[i] = (i != 0); applyGains() }) { Text("Só voz") }
                OutlinedButton(onClick = { for (i in 0..3) muted[i] = false; applyGains() }) { Text("Tudo") }
            }

            for (i in 0..3) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(labels[i], Modifier.width(120.dp))
                    Slider(vols[i], { vols[i] = it; applyGains() }, Modifier.weight(1f), enabled = !muted[i])
                    Switch(checked = !muted[i], onCheckedChange = { muted[i] = !it; applyGains() })
                }
            }
        }
    }
}
