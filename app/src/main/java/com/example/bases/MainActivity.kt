package com.example.bases

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private val modelFile by lazy { File(filesDir, "htdemucs.onnx") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { Screen() } } }
    }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%02d:%02d".format(s / 60, s % 60)
    }

    private fun startJob(uri: Uri) {
        startForegroundService(Intent(this, SeparationService::class.java).putExtra(SeparationService.EXTRA_URI, uri.toString()))
    }

    @Composable
    private fun Screen() {
        val scope = rememberCoroutineScope()
        val job by SeparationJob.state.collectAsState()

        var hasModel by remember { mutableStateOf(modelFile.exists() && modelFile.length() > 1_000_000) }
        var status by remember { mutableStateOf(if (hasModel) "Escolha uma música para separar" else "Primeiro, escolha o arquivo do modelo (htdemucs.onnx)") }
        var copying by remember { mutableStateOf(false) }
        var pendingUri by remember { mutableStateOf<Uri?>(null) }
        var now by remember { mutableStateOf(SystemClock.elapsedRealtime()) }

        LaunchedEffect(job.running) { while (job.running) { now = SystemClock.elapsedRealtime(); delay(500) } }

        val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            copying = true; status = "Copiando modelo…"
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(uri)!!.use { i -> modelFile.outputStream().use { o -> i.copyTo(o) } }
                    }
                    hasModel = true; status = "Modelo pronto. Escolha uma música."
                } catch (e: Throwable) { status = "Erro ao copiar modelo: ${e.message}" }
                copying = false
            }
        }

        // pede permissão de notificação (Android 13+) e então inicia o serviço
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

        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Spacer(Modifier.height(32.dp))
            Text("Bases", style = MaterialTheme.typography.headlineLarge)

            if (job.running) {
                Text("Processando em segundo plano — pode sair do app.")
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
                Text(if (job.message.isNotEmpty()) job.message else status)
                if (copying) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(10.dp))
                if (!hasModel) Button(enabled = !copying, onClick = { modelPicker.launch(arrayOf("*/*")) }) { Text("Escolher modelo (.onnx)") }
                else Button(enabled = !copying, onClick = { songPicker.launch(arrayOf("audio/*")) }) { Text("Importar e separar") }
            }
        }
    }
}
