package com.example.bases

import android.net.Uri
import android.os.Bundle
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
import com.example.bases.separation.WavWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private val modelFile by lazy { File(filesDir, "htdemucs.onnx") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { Screen() } } }
    }

    @Composable
    private fun Screen() {
        val scope = rememberCoroutineScope()
        var hasModel by remember { mutableStateOf(modelFile.exists() && modelFile.length() > 1_000_000) }
        var status by remember { mutableStateOf(if (hasModel) "Escolha uma música para separar" else "Primeiro, escolha o arquivo do modelo (htdemucs.onnx)") }
        var progress by remember { mutableStateOf(0f) }
        var busy by remember { mutableStateOf(false) }

        // Copia o modelo escolhido para dentro do app (só uma vez)
        val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            busy = true; status = "Copiando modelo…"
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(uri)!!.use { i -> modelFile.outputStream().use { o -> i.copyTo(o) } }
                    }
                    hasModel = true; status = "Modelo pronto. Escolha uma música."
                } catch (e: Throwable) { status = "Erro ao copiar modelo: ${e.message}" }
                busy = false
            }
        }

        val songPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            busy = true; progress = 0f; status = "Lendo áudio…"
            scope.launch {
                try {
                    val songDir = File(filesDir, "songs/${System.currentTimeMillis()}").apply { mkdirs() }
                    withContext(Dispatchers.Default) {
                        val pcm = AudioDecoder.decode(this@MainActivity, uri)
                        status = "Separando faixas…"
                        val stems = SeparationEngine(modelFile).separate(pcm) { p -> progress = p }
                        stems.forEach { (name, ch) -> WavWriter.write(File(songDir, "$name.wav"), ch[0], ch[1]) }
                    }
                    status = "Pronto! Faixas salvas em ${songDir.name}"
                } catch (e: Throwable) { status = "Erro: ${e.message}" }
                busy = false
            }
        }

        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Spacer(Modifier.height(32.dp))
            Text("Bases", style = MaterialTheme.typography.headlineLarge)
            Text(status)
            if (busy) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            if (!hasModel) Button(enabled = !busy, onClick = { modelPicker.launch(arrayOf("*/*")) }) { Text("Escolher modelo (.onnx)") }
            else Button(enabled = !busy, onClick = { songPicker.launch(arrayOf("audio/*")) }) { Text("Importar e separar") }
        }
    }
}
