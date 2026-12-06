package com.example.bases

import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.bases.audio.AudioDecoder
import com.example.bases.separation.SeparationEngine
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

    @Composable
    private fun Screen() {
        val scope = rememberCoroutineScope()
        var hasModel by remember { mutableStateOf(modelFile.exists() && modelFile.length() > 1_000_000) }
        var status by remember { mutableStateOf(if (hasModel) "Escolha uma música para separar" else "Primeiro, escolha o arquivo do modelo (htdemucs.onnx)") }
        var busy by remember { mutableStateOf(false) }

        // progresso detalhado
        var step by remember { mutableStateOf("") }          // etapa atual
        var done by remember { mutableStateOf(0) }
        var total by remember { mutableStateOf(0) }
        var startedAt by remember { mutableStateOf(0L) }       // início da separação
        var elapsed by remember { mutableStateOf(0L) }         // tempo total desde o início
        var jobStart by remember { mutableStateOf(0L) }

        LaunchedEffect(busy) {
            while (busy) { elapsed = SystemClock.elapsedRealtime() - jobStart; delay(500) }
        }

        val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            busy = true; jobStart = SystemClock.elapsedRealtime(); step = "Copiando modelo…"; total = 0
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(uri)!!.use { i -> modelFile.outputStream().use { o -> i.copyTo(o) } }
                    }
                    hasModel = true; status = "Modelo pronto. Escolha uma música."
                } catch (e: Throwable) { status = "Erro ao copiar modelo: ${e.message}" }
                step = ""; busy = false
            }
        }

        val songPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            busy = true; done = 0; total = 0; jobStart = SystemClock.elapsedRealtime()
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // tela acesa durante o processo
            status = "Processando…"; step = "Etapa 1/3 · Lendo e decodificando o áudio"
            scope.launch {
                try {
                    val songDir = File(filesDir, "songs/${System.currentTimeMillis()}").apply { mkdirs() }
                    withContext(Dispatchers.Default) {
                        val pcm = AudioDecoder.decode(this@MainActivity, uri)
                        step = "Etapa 2/3 · Carregando o modelo"
                        val engine = SeparationEngine(modelFile)
                        startedAt = SystemClock.elapsedRealtime()
                        step = "Etapa 3/3 · Separando as faixas"
                        engine.separate(pcm, songDir) { d, t -> done = d; total = t }
                    }
                    status = "Pronto! Faixas salvas em ${songDir.name} (tempo total ${fmt(SystemClock.elapsedRealtime() - jobStart)})"
                    step = ""
                } catch (e: Throwable) { status = "Erro: ${e.message}"; step = "" }
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                busy = false
            }
        }

        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Spacer(Modifier.height(32.dp))
            Text("Bases", style = MaterialTheme.typography.headlineLarge)
            Text(status)

            if (busy) {
                Text(step, style = MaterialTheme.typography.titleSmall)
                if (total > 0) {
                    val frac = done.toFloat() / total
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().height(10.dp))
                    Text("${(frac * 100).toInt()}%  ·  Trecho $done de $total", style = MaterialTheme.typography.titleMedium)
                    val sepElapsed = SystemClock.elapsedRealtime() - startedAt
                    val eta = if (done > 0) sepElapsed * (total - done) / done else -1L
                    Text("Decorrido ${fmt(elapsed)}  ·  Restante ${if (eta >= 0) "~" + fmt(eta) else "calculando…"}")
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(10.dp))   // etapa sem % (indeterminada)
                    Text("Decorrido ${fmt(elapsed)}")
                }
            }

            if (!hasModel) Button(enabled = !busy, onClick = { modelPicker.launch(arrayOf("*/*")) }) { Text("Escolher modelo (.onnx)") }
            else Button(enabled = !busy, onClick = { songPicker.launch(arrayOf("audio/*")) }) { Text("Importar e separar") }
        }
    }
}
