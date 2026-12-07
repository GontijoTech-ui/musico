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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.example.bases.cifra.Cifra
import com.example.bases.cifra.CifraConfig
import com.example.bases.cifra.Kind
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

    // ---------- player / mixer / cifra ----------
    @Composable
    private fun PlayerScreen(dir: File, onBack: () -> Unit) {
        val player = remember(dir) { runCatching { MixerPlayer(dir) }.getOrNull() }
        DisposableEffect(player) { onDispose { player?.release() } }
        BackHandler { onBack() }

        if (player == null) {
            Column(Modifier.statusBarsPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
        var tab by remember { mutableStateOf(0) }

        fun applyGains() { for (i in 0..3) player.setGain(i, if (muted[i]) 0f else vols[i]) }
        fun time(frames: Long): String { val s = frames / MixerPlayer.SR; return "%d:%02d".format(s / 60, s % 60) }

        LaunchedEffect(player) {
            while (true) {
                if (!dragging) pos = player.positionFrames()
                playing = player.playing
                delay(200)
            }
        }

        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("←") }
                Text(songTitle(dir), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Button(onClick = { if (playing) player.pause() else player.play(); playing = player.playing }) {
                    Text(if (playing) "Pausar" else "Tocar")
                }
            }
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
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Mixer") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Cifra") })
            }
            if (tab == 0) MixerPanel(labels, vols, muted, { applyGains() }, Modifier.weight(1f))
            else CifraPanel(dir, player, Modifier.weight(1f))
        }
    }

    @Composable
    private fun MixerPanel(
        labels: List<String>, vols: SnapshotStateList<Float>, muted: SnapshotStateList<Boolean>,
        applyGains: () -> Unit, modifier: Modifier
    ) {
        Column(modifier.verticalScroll(rememberScrollState()).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

    @Composable
    private fun CifraPanel(dir: File, player: MixerPlayer, modifier: Modifier) {
        val cifraFile = remember(dir) { File(dir, "cifra.txt") }
        val cfgFile = remember(dir) { File(dir, "cifra.cfg") }
        val cfg = remember(dir) { Cifra.loadConfig(cfgFile) }
        var raw by remember(dir) { mutableStateOf(if (cifraFile.exists()) cifraFile.readText() else "") }
        var editing by remember(dir) { mutableStateOf(false) }
        var draft by remember(dir) { mutableStateOf("") }
        var transpose by remember(dir) { mutableStateOf(cfg.transpose) }
        var font by remember(dir) { mutableStateOf(cfg.font) }
        var offset by remember(dir) { mutableStateOf(cfg.offset) }
        var follow by remember(dir) { mutableStateOf(true) }
        val scroll = rememberScrollState()
        val hScroll = rememberScrollState()
        val clipboard = LocalClipboardManager.current
        val small = PaddingValues(horizontal = 12.dp)

        LaunchedEffect(transpose, font, offset) { Cifra.saveConfig(cfgFile, CifraConfig(transpose, font, offset)) }

        if (editing) {
            Column(modifier) {
                OutlinedTextField(
                    value = draft, onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp),
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                    placeholder = { Text("Cole aqui a cifra (letra com acordes em cima, ou no formato [C]letra)") }
                )
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { cifraFile.writeText(draft); raw = draft; editing = false; follow = true }) { Text("Salvar") }
                    OutlinedButton(onClick = { clipboard.getText()?.text?.let { draft = it } }) { Text("Colar") }
                    TextButton(onClick = { editing = false }) { Text("Cancelar") }
                }
            }
        } else if (raw.isBlank()) {
            Column(modifier.fillMaxWidth().padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Esta música ainda não tem cifra.")
                Button(onClick = { draft = ""; editing = true }) { Text("Adicionar cifra") }
            }
        } else {
            val chordColor = MaterialTheme.colorScheme.primary
            val sectionColor = MaterialTheme.colorScheme.tertiary
            val lines = remember(raw) { Cifra.parse(raw) }
            val annotated = remember(lines, transpose, chordColor, sectionColor) {
                buildAnnotatedString {
                    for (l in Cifra.transposed(lines, transpose)) {
                        when (l.kind) {
                            Kind.CHORD -> withStyle(SpanStyle(color = chordColor, fontWeight = FontWeight.Bold)) { append(l.text) }
                            Kind.SECTION -> withStyle(SpanStyle(color = sectionColor, fontWeight = FontWeight.Bold)) { append(l.text) }
                            else -> append(l.text)
                        }
                        append("\n")
                    }
                }
            }

            // a rolagem acompanha a posição da música
            LaunchedEffect(follow, offset) {
                if (!follow) return@LaunchedEffect
                while (true) {
                    withFrameNanos { }
                    val totalS = player.totalFrames / MixerPlayer.SR.toFloat()
                    val posS = player.positionFrames() / MixerPlayer.SR.toFloat()
                    val frac = ((posS - offset) / (totalS - offset).coerceAtLeast(1f)).coerceIn(0f, 1f)
                    scroll.scrollTo((frac * scroll.maxValue).toInt())
                }
            }

            Column(modifier) {
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { font = (font - 2).coerceAtLeast(10) }, contentPadding = small) { Text("A−") }
                    OutlinedButton(onClick = { font = (font + 2).coerceAtMost(40) }, contentPadding = small) { Text("A+") }
                    Spacer(Modifier.weight(1f))
                    Text("Tom")
                    OutlinedButton(onClick = { transpose = (transpose - 1).coerceAtLeast(-11) }, contentPadding = small) { Text("−") }
                    Text(if (transpose > 0) "+$transpose" else "$transpose")
                    OutlinedButton(onClick = { transpose = (transpose + 1).coerceAtMost(11) }, contentPadding = small) { Text("+") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Início da letra")
                    OutlinedButton(onClick = { offset = (offset - 5).coerceAtLeast(0) }, contentPadding = small) { Text("−5s") }
                    Text("${offset}s")
                    OutlinedButton(onClick = { offset += 5 }, contentPadding = small) { Text("+5s") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { draft = raw; editing = true }) { Text("Editar") }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxSize()
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    follow = false     // tocou na tela: para de seguir a música
                                }
                            }
                            .verticalScroll(scroll)
                    ) {
                        Spacer(Modifier.height(24.dp))
                        Text(
                            annotated, fontFamily = FontFamily.Monospace, fontSize = font.sp,
                            lineHeight = (font * 1.45f).sp, softWrap = false,
                            modifier = Modifier.horizontalScroll(hScroll)
                        )
                        Spacer(Modifier.height(400.dp))
                    }
                    if (!follow) Button(onClick = { follow = true }, modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp)) {
                        Text("Seguir música")
                    }
                }
            }
        }
    }
}
