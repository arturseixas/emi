package app.emi.ui.screens

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.work.WorkInfo
import app.emi.BuildConfig
import app.emi.core.db.EgressEntry
import app.emi.core.db.Folder
import app.emi.core.index.Item
import app.emi.core.index.SourceStats
import app.emi.data.AppSettings
import app.emi.data.BackendPref
import app.emi.data.IndexSource
import app.emi.index.IndexProgress
import app.emi.index.IndexScheduler
import app.emi.llm.LlmService
import app.emi.models.ModelCatalog
import app.emi.models.ModelKind
import app.emi.models.ModelSpec
import app.emi.models.ModelState
import app.emi.models.Runtime
import app.emi.ui.LocalGraph
import app.emi.ui.NavState
import app.emi.ui.components.Banner
import app.emi.ui.components.ConfirmDialog
import app.emi.ui.components.Divider
import app.emi.ui.components.DotProgress
import app.emi.ui.components.Field
import app.emi.ui.components.Glyph
import app.emi.ui.components.Key
import app.emi.ui.components.KeyKind
import app.emi.ui.components.Label
import app.emi.ui.components.Led
import app.emi.ui.components.Panel
import app.emi.ui.components.ScreenHeader
import app.emi.ui.components.SwitchRow
import app.emi.ui.components.Tag
import app.emi.ui.components.Toggle
import app.emi.ui.dbVersion
import app.emi.ui.fmtBytes
import app.emi.ui.fmtCount
import app.emi.ui.fmtDate
import app.emi.ui.isCharging
import app.emi.ui.openAppSettings
import app.emi.ui.openUrl
import app.emi.ui.safeStart
import app.emi.ui.theme.Emi
import app.emi.ui.theme.EmiType
import app.emi.ui.toast
import app.emi.quick.QuickAccess
import app.emi.voice.VoiceEngines
import app.emi.voice.NeuralSpeaker
import app.emi.voice.VoiceOutput
import app.emi.whatsapp.WaBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Sec(val key: String, val label: String) {
    MODELS("models", "Modelos"), QUICK("quick", "Voz e atalhos"), MEMORY("memory", "Memória"), INDEX("index", "Indexação"), MAIL("mail", "Email"), PERMS("perms", "Permissões"),
    WEB("web", "Web"), EGRESS("egress", "Registro de saída"), ABOUT("about", "Sobre"),
}

@Composable
fun SystemScreen(nav: NavState) {
    val g = LocalGraph.current
    var sec by rememberSaveable { mutableStateOf(Sec.MODELS) }
    LaunchedEffect(nav.systemSection) {
        nav.systemSection?.let { k -> Sec.entries.firstOrNull { it.key == k }?.let { sec = it }; nav.systemSection = null }
    }
    val settings by g.settings.flow.collectAsState(initial = null)
    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader("SISTEMA", "${Build.MODEL} · ${socName()} · Android ${Build.VERSION.RELEASE}")
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Sec.entries.forEach { s -> Toggle(s.label, sec == s, { sec = s }) }
        }
        Spacer(Modifier.height(10.dp))
        val st = settings ?: return@Column
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (sec) {
                Sec.MODELS -> modelsSection(st)
                Sec.QUICK -> item { QuickSection(st) { sec = Sec.MODELS } }
                Sec.MEMORY -> item { MemorySection(st) }
                Sec.INDEX -> item { IndexSection(st) }
                Sec.MAIL -> item { MailSection(st) }
                Sec.PERMS -> item { PermsSection(st) }
                Sec.WEB -> item { WebSection(st) }
                Sec.EGRESS -> egressSection()
                Sec.ABOUT -> item { AboutSection() }
            }
        }
    }
}

private fun socName(): String = listOf(Build.SOC_MANUFACTURER, Build.SOC_MODEL).filter { it.isNotBlank() && it != Build.UNKNOWN }.joinToString(" ").ifBlank { Build.HARDWARE }

// ---------------------------------------------------------------- Modelos

private fun LazyListScope.modelsSection(st: AppSettings) {
    item { ModelsHeader(st) }
    ModelKind.entries.forEach { kind ->
        item(key = "k-$kind") {
            Panel(title = kind.label) {
                Text(
                    when (kind) {
                        ModelKind.LLM -> "Chat, resumos e sugestões. Escolha um."
                        ModelKind.EMBEDDING -> "Busca por significado e por imagem. Opcional."
                        ModelKind.WHISPER -> "Transcreve áudios. Opcional."
                        ModelKind.VOICE -> "Fala as respostas com voz natural, gerada no aparelho. Opcional."
                    },
                    style = EmiType.bodySmall, color = Emi.colors.inkDim,
                )
                ModelCatalog.of(kind).forEach { spec ->
                    Spacer(Modifier.height(10.dp)); Divider(); Spacer(Modifier.height(10.dp))
                    ModelRow(spec, st)
                }
            }
        }
    }
    item { LlmTestPanel(st) }
}

@Composable
private fun ModelsHeader(st: AppSettings) {
    val g = LocalGraph.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val states by g.models.states.collectAsState()
    var importing by remember { mutableStateOf<Float?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importing = 0f
            val r = g.models.import(uri) { p -> importing = p }
            importing = null
            r.onSuccess { ctx.toast("${it.name} importado e conferido (SHA-256).") }.onFailure { ctx.toast(it.message ?: "Falhou") }
        }
    }
    val used = remember(states) { g.models.storageUsed() }
    val free = remember(states) { g.models.freeSpace() }
    Panel(title = "Downloads") {
        Text("Do Hugging Face, versão fixa, conferida por SHA-256.", style = EmiType.bodySmall, color = Emi.colors.inkDim)
        Spacer(Modifier.height(6.dp))
        Label("Ocupado ${fmtBytes(used)} · livre ${fmtBytes(free)}")
        SwitchRow("Baixar só no Wi-Fi", "De 60 MB a 3,7 GB por modelo", st.wifiOnlyDownloads, { scope.launch { g.settings.setWifiOnly(it) } })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Key("Importar arquivo", { importer.launch(arrayOf("*/*")) }, kind = KeyKind.GHOST, glyph = Glyph.FOLDER, compact = true, enabled = importing == null)
            Spacer(Modifier.width(10.dp))
            Text("Arquivo .litertlm ou .bin com o nome e o hash do catálogo.", style = EmiType.bodySmall, color = Emi.colors.inkFaint, modifier = Modifier.weight(1f))
        }
        importing?.let { Spacer(Modifier.height(6.dp)); DotProgress(it) }
    }
}

private fun selectedId(st: AppSettings, kind: ModelKind) = when (kind) {
    ModelKind.LLM -> st.llmModel
    ModelKind.EMBEDDING -> st.embedModel
    ModelKind.WHISPER -> st.whisperModel
    ModelKind.VOICE -> if (st.neuralVoice) NeuralSpeaker.MODEL_ID else ""
}

@Composable
private fun ModelRow(spec: ModelSpec, st: AppSettings) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val states by g.models.states.collectAsState()
    val state = states[spec.id] ?: ModelState.Missing
    // A voz natural só está "em uso" depois de baixada; antes, quem fala é a voz do Android.
    val selected = selectedId(st, spec.kind) == spec.id && (spec.kind != ModelKind.VOICE || state is ModelState.Ready)
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmUse by remember { mutableStateOf(false) }
    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    fun startDownload() {
        val free = g.models.freeSpace()
        if (free < spec.sizeBytes + 300_000_000L) { ctx.toast("Espaço insuficiente: precisa de ${fmtBytes(spec.sizeBytes)} + folga; livre ${fmtBytes(free)}."); return }
        if (!g.actions.canNotify()) notif.launch(Manifest.permission.POST_NOTIFICATIONS)
        g.models.download(spec, st.wifiOnlyDownloads)
    }

    fun use() = scope.launch {
        when (spec.kind) {
            ModelKind.LLM -> { g.settings.setLlm(spec.id); g.llm.unload() }
            ModelKind.EMBEDDING -> { g.settings.setEmbed(spec.id); g.embedder.release(); IndexScheduler.heavyNow(ctx) }
            ModelKind.WHISPER -> { g.settings.setWhisper(spec.id); g.transcriber.release(); IndexScheduler.heavyNow(ctx) }
            ModelKind.VOICE -> { g.settings.setNeuralVoice(true); g.voiceOut.neural.reset() }
        }
        ctx.toast("${spec.name} selecionado")
    }

    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(spec.name, style = EmiType.body, color = c.ink, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(8.dp))
            Tag(when (spec.runtime) { Runtime.CPU_GPU -> "GPU/CPU"; Runtime.NPU_TENSOR_G5 -> "NPU G5"; Runtime.CPU -> "CPU" })
            if (spec.recommended) { Spacer(Modifier.width(6.dp)); Tag("recomendado") }
            if (selected) { Spacer(Modifier.width(6.dp)); Tag("em uso", strong = true) }
        }
        Text(spec.description, style = EmiType.bodySmall, color = c.inkDim)
        Label("${fmtBytes(spec.sizeBytes)} · ${spec.license}")
        Spacer(Modifier.height(8.dp))
        when (state) {
            ModelState.Missing -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key("Baixar ${fmtBytes(spec.sizeBytes)}", { startDownload() }, kind = if (spec.recommended) KeyKind.PRIMARY else KeyKind.GHOST, glyph = Glyph.DOWNLOAD, compact = true)
                Key("Página", { ctx.openUrl(spec.pageUrl) }, kind = KeyKind.GHOST, compact = true)
            }
            is ModelState.Downloading -> Column {
                DotProgress(if (state.total > 0) state.done.toFloat() / state.total else -1f)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label(
                        when {
                            state.verifying -> "Conferindo SHA-256…"
                            state.waiting -> if (st.wifiOnlyDownloads) "Aguardando Wi-Fi · ${fmtBytes(state.done)}" else "Aguardando rede · ${fmtBytes(state.done)}"
                            else -> "${fmtBytes(state.done)} de ${fmtBytes(state.total)}"
                        },
                        Modifier.weight(1f),
                    )
                    Key("Cancelar", { g.models.cancel(spec) }, kind = KeyKind.GHOST, compact = true)
                }
            }
            is ModelState.Ready -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!selected) Key("Usar", { if (spec.kind == ModelKind.EMBEDDING) confirmUse = true else use() }, kind = KeyKind.PRIMARY, glyph = Glyph.CHECK, compact = true)
                else Label("Pronto no aparelho", color = c.ink)
                Spacer(Modifier.weight(1f))
                Key("Apagar", { confirmDelete = true }, kind = KeyKind.DANGER, glyph = Glyph.TRASH, compact = true)
            }
            is ModelState.Failed -> Column {
                Text(state.message, style = EmiType.bodySmall, color = c.error)
                Spacer(Modifier.height(6.dp))
                Key("Tentar de novo", { startDownload() }, kind = KeyKind.GHOST, glyph = Glyph.DOWNLOAD, compact = true)
            }
        }
    }
    if (confirmDelete) {
        ConfirmDialog(
            "Apagar ${spec.name}?", "Libera ${fmtBytes(spec.sizeBytes)}. Para usar de novo será preciso baixar outra vez." +
                if (selected) "\n\nEste é o modelo selecionado: as funções que dependem dele ficam indisponíveis." else "",
            "Apagar",
            onConfirm = {
                confirmDelete = false
                when (spec.kind) {
                    ModelKind.LLM -> g.llm.unload(); ModelKind.EMBEDDING -> g.embedder.release(); ModelKind.WHISPER -> g.transcriber.release()
                    ModelKind.VOICE -> g.voiceOut.neural.release()
                }
                g.models.delete(spec)
            },
            onDismiss = { confirmDelete = false }, danger = true,
        )
    }
    if (confirmUse) {
        ConfirmDialog(
            "Trocar o modelo de busca?", "Os vetores do índice serão recalculados com ${spec.name} quando o celular estiver carregando. Enquanto isso, a busca por palavras continua funcionando.",
            "Trocar", onConfirm = { confirmUse = false; use() }, onDismiss = { confirmUse = false },
        )
    }
}

@Composable
private fun LlmTestPanel(st: AppSettings) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by g.llm.state.collectAsState()
    val agentBusy by g.agent.busy.collectAsState()
    var result by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    Panel(title = "Processador") {
        Text("Auto: NPU para arquivos do Tensor G5; GPU, com CPU de reserva, para os outros.", style = EmiType.bodySmall, color = c.inkDim)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BackendPref.entries.forEach { b ->
                Toggle(b.label, st.backend == b, { scope.launch { g.settings.setBackend(b); g.llm.unload(); g.embedder.release() } })
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Led(state is LlmService.State.Ready, color = c.ink)
            Spacer(Modifier.width(8.dp))
            Text(
                when (val s = state) {
                    LlmService.State.NoModel -> "Nenhum modelo de linguagem pronto"
                    LlmService.State.Idle -> "Modelo descarregado (carrega quando precisar)"
                    is LlmService.State.Loading -> "Carregando ${s.model} em ${s.backend}…"
                    is LlmService.State.Ready -> "${s.model} em ${s.backend} · carregou em ${s.loadMillis / 1000.0}s"
                    is LlmService.State.Error -> "Erro: ${s.message}"
                },
                style = EmiType.mono, color = c.ink, modifier = Modifier.weight(1f),
            )
        }
        g.llm.lastBackendAttempts().takeIf { it.isNotEmpty() }?.let { attempts ->
            Spacer(Modifier.height(4.dp))
            attempts.forEach { Text(it, style = EmiType.bodySmall, color = c.inkFaint, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Key(if (running) "Testando…" else "Testar modelo", {
                scope.launch {
                    if (g.llm.selectedSpec() == null) { ctx.toast("Baixe e selecione um modelo de linguagem acima."); return@launch }
                    if (agentBusy) { ctx.toast("O chat está gerando uma resposta."); return@launch }
                    running = true; result = null
                    val t0 = System.currentTimeMillis()
                    val r = runCatching { g.llm.complete("Você é a Emi.", "Responda em uma frase curta: quem é você?") }
                    val ms = System.currentTimeMillis() - t0
                    result = r.fold({ "\"${it.take(200)}\"\n${ms / 1000.0}s no total (inclui carregar o modelo)" }, { "Falhou: ${it.message}" })
                    running = false
                }
            }, kind = KeyKind.PRIMARY, glyph = Glyph.PLAY, compact = true, enabled = !running)
            if (state is LlmService.State.Ready) Key("Liberar memória", { g.llm.unload(); g.embedder.release() }, kind = KeyKind.GHOST, compact = true)
        }
        result?.let { Spacer(Modifier.height(8.dp)); Text(it, style = EmiType.mono, color = c.inkDim) }
    }
}

// ---------------------------------------------------------------- Indexação

@Composable
private fun IndexSection(st: AppSettings) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val v = dbVersion()
    val progress by g.indexer.progress.collectAsState()
    val heavy by IndexScheduler.heavyWorkFlow(ctx).collectAsState(initial = emptyList())
    var stats by remember { mutableStateOf<List<SourceStats>>(emptyList()) }
    var failures by remember { mutableStateOf<List<Item>>(emptyList()) }
    var folders by remember { mutableStateOf<List<Folder>>(emptyList()) }
    var toEmbed by remember { mutableStateOf(0) }
    var imgPerm by remember { mutableStateOf(g.indexer.hasImagePermission()) }
    var fullImg by remember { mutableStateOf(granted(ctx, Manifest.permission.READ_MEDIA_IMAGES)) }
    var audioPerm by remember { mutableStateOf(g.indexer.hasAudioPermission()) }
    var charging by remember { mutableStateOf(ctx.isCharging()) }
    var removeFolder by remember { mutableStateOf<Folder?>(null) }
    var pendingSource by remember { mutableStateOf<IndexSource?>(null) }
    LifecycleResumeEffect(Unit) {
        imgPerm = g.indexer.hasImagePermission(); fullImg = granted(ctx, Manifest.permission.READ_MEDIA_IMAGES)
        audioPerm = g.indexer.hasAudioPermission(); charging = ctx.isCharging()
        onPauseOrDispose { }
    }
    LaunchedEffect(v) {
        withContext(Dispatchers.IO) {
            stats = g.index.stats(); failures = g.index.failures(20); folders = g.folders.all()
            toEmbed = g.index.countChunksNeedingEmbedding() + g.index.countImagesNeedingEmbedding()
        }
    }
    fun enable(s: IndexSource) = scope.launch { g.settings.setSource(s, true); IndexScheduler.scanNow(ctx) }

    val imagePerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        imgPerm = g.indexer.hasImagePermission(); fullImg = granted(ctx, Manifest.permission.READ_MEDIA_IMAGES)
        val s = pendingSource; pendingSource = null
        if (imgPerm && s != null) enable(s) else if (!imgPerm) ctx.toast("Sem acesso às fotos. Você pode liberar nos ajustes do app.")
    }
    val audioPermL = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        audioPerm = ok
        if (ok) enable(IndexSource.AUDIO) else ctx.toast("Sem acesso aos áudios. Você pode liberar nos ajustes do app.")
    }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val label = androidx.documentfile.provider.DocumentFile.fromTreeUri(ctx, uri)?.name ?: uri.lastPathSegment ?: "Pasta"
            withContext(Dispatchers.IO) { g.folders.add(uri.toString(), label, "tree") }
            enable(IndexSource.FOLDERS)
            ctx.toast("Pasta \"$label\" adicionada")
        }
    }
    val imageRequest = if (Build.VERSION.SDK_INT >= 34) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    else arrayOf(Manifest.permission.READ_MEDIA_IMAGES)

    fun toggle(s: IndexSource, on: Boolean) {
        if (!on) { scope.launch { g.settings.setSource(s, false); IndexScheduler.scanNow(ctx) }; return }
        when (s) {
            IndexSource.PHOTOS, IndexSource.SCREENSHOTS -> if (imgPerm) enable(s) else { pendingSource = s; imagePerms.launch(imageRequest) }
            IndexSource.AUDIO -> if (audioPerm) enable(s) else audioPermL.launch(Manifest.permission.READ_MEDIA_AUDIO)
            IndexSource.FOLDERS -> if (folders.isEmpty()) tree.launch(null) else enable(s)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Panel(title = "Fontes") {
            IndexSource.entries.forEach { s ->
                SwitchRow(
                    s.label,
                    when (s) {
                        IndexSource.PHOTOS -> "Texto e conteúdo visual"
                        IndexSource.SCREENSHOTS -> "Texto das capturas de tela"
                        IndexSource.AUDIO -> "Transcritas com Whisper, sem músicas"
                        IndexSource.FOLDERS -> "PDF, DOCX, TXT, MD, CSV e áudio"
                    },
                    s in st.sources, { toggle(s, it) },
                )
            }
            if (imgPerm && !fullImg && (IndexSource.PHOTOS in st.sources || IndexSource.SCREENSHOTS in st.sources)) {
                Banner("Acesso parcial: o Emi só vê as fotos que você escolheu.", glyph = Glyph.IMAGE, color = c.inkDim) {
                    Key("Escolher mais / liberar todas", { imagePerms.launch(imageRequest) }, compact = true, kind = KeyKind.SECONDARY)
                }
            }
            if (IndexSource.FOLDERS in st.sources || folders.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Label("Pastas")
                folders.forEach { f ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(f.label, style = EmiType.body, color = c.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Key("Remover", { removeFolder = f }, kind = KeyKind.GHOST, compact = true)
                    }
                }
                Key("Adicionar pasta", { tree.launch(null) }, kind = KeyKind.GHOST, glyph = Glyph.FOLDER, compact = true)
            }
        }

        Panel(title = "Leitura", accent = progress.running) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Led(charging, color = c.ink)
                Spacer(Modifier.width(8.dp))
                Text(if (charging) "Carregando · leitura pesada liberada" else "Fora da tomada · leitura pesada espera o carregador", style = EmiType.bodySmall, color = c.inkDim)
            }
            Spacer(Modifier.height(8.dp))
            ProgressBlock(progress, heavy)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key("Procurar novos", { IndexScheduler.scanNow(ctx); ctx.toast("Procurando arquivos novos…") }, kind = KeyKind.GHOST, glyph = Glyph.SEARCH, compact = true)
                Key("Ler pendentes", {
                    IndexScheduler.heavyNow(ctx)
                    ctx.toast(if (ctx.isCharging()) "Leitura iniciada" else "Agendado: começa quando o celular estiver carregando")
                }, kind = KeyKind.PRIMARY, glyph = Glyph.DOWNLOAD, compact = true)
            }
            if (toEmbed > 0) { Spacer(Modifier.height(6.dp)); Label("${fmtCount(toEmbed)} trechos/imagens aguardando vetores") }
            Spacer(Modifier.height(8.dp))
            SwitchRow(
                "Leitura rápida ao perguntar", "Lê até 12 prints ou fotos recentes na hora da pergunta, mesmo fora da tomada",
                st.quickRead, { scope.launch { g.settings.setQuickRead(it) } },
            )
            SwitchRow(
                "Ler prints novos na hora", "Quando você tira um print, o texto dele é lido em segundos (até 6 por vez, só com bateria acima do nível baixo)",
                st.readNewScreenshots, { on ->
                    scope.launch { g.settings.setReadNewScreenshots(on) }
                    if (on) IndexScheduler.watchScreenshots(ctx) else IndexScheduler.stopWatchingScreenshots(ctx)
                },
            )
            Spacer(Modifier.height(6.dp))
            Label(if (g.db.vectorsEnabled) "Vetores: sqlite-vec" else "Vetores: varredura em memória (sqlite-vec indisponível)")
        }

        Panel(title = "Índice") {
            if (stats.isEmpty()) Text("Vazio.", style = EmiType.bodySmall, color = c.inkFaint)
            stats.forEach { s ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    PixelIconFor(s)
                    Spacer(Modifier.width(8.dp))
                    Text(s.source.label, style = EmiType.body, color = c.ink, modifier = Modifier.weight(1f))
                    Text("${fmtCount(s.indexed)}/${fmtCount(s.total)}", style = EmiType.mono, color = c.ink)
                    if (s.pending > 0) { Spacer(Modifier.width(6.dp)); Tag("${s.pending} na fila") }
                    if (s.failed > 0) { Spacer(Modifier.width(6.dp)); Tag("${s.failed} com erro", color = c.error) }
                }
            }
        }

        Panel(title = "Transcrição") {
            Label("Idioma dos áudios")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("pt" to "Português", "en" to "Inglês", "auto" to "Detectar").forEach { (code, label) ->
                    Toggle(label, st.transcribeLanguage == code, { scope.launch { g.settings.setTranscribeLanguage(code) } })
                }
            }
        }

        if (failures.isNotEmpty()) {
            Panel(title = "Falhas", trailing = {
                Key("Tentar de novo", { scope.launch { withContext(Dispatchers.IO) { g.index.retryFailed() }; IndexScheduler.heavyNow(ctx) } }, kind = KeyKind.GHOST, compact = true)
            }) {
                failures.forEach { f ->
                    Text(f.title, style = EmiType.bodySmall, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(f.error ?: "erro", style = EmiType.bodySmall, color = c.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
    removeFolder?.let { f ->
        ConfirmDialog(
            "Remover \"${f.label}\"?", "Os arquivos dessa pasta saem do índice do Emi na próxima varredura. Nada é apagado da pasta.", "Remover",
            onConfirm = {
                removeFolder = null
                scope.launch {
                    withContext(Dispatchers.IO) { g.folders.remove(f.uri) }
                    runCatching { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(f.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    IndexScheduler.scanNow(ctx)
                }
            },
            onDismiss = { removeFolder = null },
        )
    }
}

@Composable
private fun PixelIconFor(s: SourceStats) = app.emi.ui.components.PixelIcon(glyphFor(s.source), tint = Emi.colors.inkDim, size = 14.dp)

@Composable
private fun ProgressBlock(p: IndexProgress, heavy: List<WorkInfo>) {
    val c = Emi.colors
    val work = heavy.firstOrNull { !it.state.isFinished }
    when {
        p.running -> {
            Text(p.phase + (p.current?.let { " · $it" } ?: ""), style = EmiType.mono, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            DotProgress(if (p.total > 0) p.done.toFloat() / p.total else -1f)
            if (p.total > 0) Label("${fmtCount(p.done)} de ${fmtCount(p.total)}")
        }
        work?.state == WorkInfo.State.ENQUEUED -> Text("Leitura agendada: aguardando carregador", style = EmiType.mono, color = c.inkDim)
        work?.state == WorkInfo.State.RUNNING -> Text("Leitura em andamento…", style = EmiType.mono, color = c.accent)
        else -> Text(if (p.lastRun > 0) "Última varredura: ${fmtDate(p.lastRun)}" else "Nenhuma varredura ainda", style = EmiType.mono, color = c.inkDim)
    }
    p.lastMessage?.let { Spacer(Modifier.height(4.dp)); Text(it, style = EmiType.bodySmall, color = c.error) }
}

private fun granted(ctx: android.content.Context, p: String) = ctx.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED

// ---------------------------------------------------------------- Email

@Composable
private fun MailSection(st: AppSettings) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var configured by remember { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf(st.mailAddress) }
    var password by remember { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf(st.userName) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmForget by remember { mutableStateOf(false) }
    LaunchedEffect(st.mailAddress) { configured = g.mail.configured() }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Panel(title = "Gmail (IMAP e SMTP)") {
            if (configured) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Led(true, color = c.ink); Spacer(Modifier.width(8.dp))
                    Text(st.mailAddress, style = EmiType.body, color = c.ink, modifier = Modifier.weight(1f))
                    Key("Remover", { confirmForget = true }, kind = KeyKind.DANGER, compact = true)
                }
                Spacer(Modifier.height(6.dp))
                Text("Senha cifrada no Keystore. A leitura não marca como lido; enviar pede confirmação.", style = EmiType.bodySmall, color = c.inkDim)
            } else {
                Text("1. Ative a verificação em duas etapas na sua conta Google.\n2. Crie uma senha de app (16 letras).\n3. Digite o email e a senha aqui. O Emi testa a conexão antes de guardar.", style = EmiType.bodySmall, color = c.inkDim)
                Spacer(Modifier.height(8.dp))
                Key("Criar senha de app", { ctx.openUrl("https://myaccount.google.com/apppasswords") }, kind = KeyKind.GHOST, glyph = Glyph.OPEN, compact = true)
                Spacer(Modifier.height(10.dp))
                Field(address, { address = it }, "Email", placeholder = "voce@gmail.com", keyboardType = KeyboardType.Email)
                Spacer(Modifier.height(8.dp))
                Field(password, { password = it }, "Senha de app", password = true, placeholder = "xxxx xxxx xxxx xxxx")
                error?.let { Spacer(Modifier.height(6.dp)); Text(it, style = EmiType.bodySmall, color = c.error) }
                Spacer(Modifier.height(10.dp))
                Key(if (busy) "Testando…" else "Testar e salvar", {
                    scope.launch {
                        busy = true; error = null
                        val r = g.mail.saveCredentials(address.trim(), password)
                        busy = false
                        r.onSuccess { n -> password = ""; configured = true; ctx.toast("Conectado. $n emails na caixa de entrada.") }
                            .onFailure { error = "Não conectou: ${it.message}. Confira o email e a senha de app." }
                    }
                }, kind = KeyKind.PRIMARY, glyph = Glyph.LOCK, enabled = !busy && address.contains('@') && password.replace(" ", "").length >= 16)
            }
        }
        Panel(title = "Seu nome") {
            Text("Usado para assinar rascunhos.", style = EmiType.bodySmall, color = c.inkDim)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Field(name, { name = it }, "Nome", Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Key("Salvar", { scope.launch { g.settings.setUserName(name); ctx.toast("Salvo") } }, kind = KeyKind.GHOST, compact = true, enabled = name.trim() != st.userName)
            }
        }
    }
    if (confirmForget) {
        ConfirmDialog(
            "Remover a conta?", "A senha de app é apagada do aparelho. Para revogar de vez, apague-a também em myaccount.google.com/apppasswords.", "Remover",
            onConfirm = { confirmForget = false; scope.launch { g.mail.forget(); configured = false; address = "" } },
            onDismiss = { confirmForget = false }, danger = true,
        )
    }
}

// ---------------------------------------------------------------- Permissões

@Composable
private fun PermsSection(st: AppSettings) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    @Suppress("UNUSED_EXPRESSION") tick
    Panel(title = "Permissões e acessos") {
        PermRow("Notificações", "Lembretes, downloads e bolha", g.actions.canNotify()) { notif.launch(Manifest.permission.POST_NOTIFICATIONS) }
        PermRow("Microfone", "Modo de voz", granted(ctx, Manifest.permission.RECORD_AUDIO)) {
            if (granted(ctx, Manifest.permission.RECORD_AUDIO)) ctx.openAppSettings() else mic.launch(Manifest.permission.RECORD_AUDIO)
        }
        PermRow("Alarmes exatos", "Lembretes na hora certa", g.actions.canExact()) { ctx.safeStart(g.actions.exactAlarmSettings()) }
        PermRow("Fotos e vídeos", "Indexar fotos e prints", g.indexer.hasImagePermission()) { ctx.openAppSettings() }
        PermRow("Músicas e áudio", "Indexar gravações", g.indexer.hasAudioPermission()) { ctx.openAppSettings() }
        PermRow("Acesso às notificações", "Mensagens do WhatsApp" + if (st.whatsappCapture) "" else " · captura pausada", WaBridge.listenerEnabled(ctx)) {
            runCatching { WaBridge.openListenerSettings(ctx) }
        }
        Spacer(Modifier.height(8.dp))
        Key("Ajustes do app no Android", { ctx.openAppSettings() }, kind = KeyKind.GHOST, glyph = Glyph.OPEN, compact = true)
    }
}

@Composable
private fun PermRow(title: String, subtitle: String, ok: Boolean, onFix: () -> Unit) {
    val c = Emi.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Led(ok, color = c.ink)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = EmiType.body, color = c.ink)
            Text(subtitle, style = EmiType.bodySmall, color = c.inkFaint)
        }
        Key(if (ok) "Ajustar" else "Permitir", onFix, kind = if (ok) KeyKind.GHOST else KeyKind.SECONDARY, compact = true)
    }
}

// ---------------------------------------------------------------- Voz e atalhos

@Composable
private fun QuickSection(st: AppSettings, onModels: () -> Unit) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val isAssistant = remember(tick) { QuickAccess.isAssistant(ctx) }
    var rec by remember { mutableStateOf<VoiceEngines.Status?>(null) }
    LaunchedEffect(tick) { rec = runCatching { VoiceEngines.status(ctx, g, fresh = true) }.getOrNull() }
    LaunchedEffect(Unit) { g.voiceOut.ensure() }
    val tts by g.voiceOut.status.collectAsState()
    val bubbleBlock = remember(tick, st.bubble) { QuickAccess.bubbleBlock(ctx) }
    fun enableBubble() {
        scope.launch { g.settings.setBubble(true) }
        QuickAccess.showBubble(ctx)
        if (QuickAccess.bubbleBlock(ctx) == QuickAccess.BubbleBlock.BUBBLES_OFF) ctx.safeStart(QuickAccess.bubbleSettings(ctx))
        tick++
    }
    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> tick++; if (ok) enableBubble() }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Panel(title = "Assistente do aparelho", accent = isAssistant) {
            Text(if (isAssistant) "O Emi é o assistente do aparelho." else "Outro app é o assistente do aparelho.", style = EmiType.body, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text("Como assistente, o Emi abre por cima de qualquer app quando você segura o botão liga/desliga ou desliza do canto inferior da tela.", style = EmiType.bodySmall, color = c.inkDim)
            if (!isAssistant) {
                Spacer(Modifier.height(6.dp))
                Text("Na tela que abrir, escolha Emi em App assistente digital. Para o botão: Configurações › Sistema › Gestos › Pressionar e segurar o botão liga/desliga › Assistente digital.", style = EmiType.bodySmall, color = c.inkFaint)
            }
            Spacer(Modifier.height(10.dp))
            Key(if (isAssistant) "Ajustar" else "Definir como assistente", {
                QuickAccess.assistantSettings().firstOrNull { it.resolveActivity(ctx.packageManager) != null }?.let { ctx.safeStart(it) } ?: ctx.toast("Abra Configurações › Apps › Apps padrão › App assistente digital.")
            }, kind = if (isAssistant) KeyKind.GHOST else KeyKind.SECONDARY, compact = true)
            Spacer(Modifier.height(6.dp))
            SwitchRow("Começar ouvindo", "Ao chamar pelo botão, pelo canto ou pelo bloco", st.assistListens, { scope.launch { g.settings.setAssistListens(it) } })
        }
        Panel(title = "Atalhos") {
            QuickRow("Bloco nas Configurações rápidas", "Deslize a barra de notificações e toque em Emi", "Adicionar") {
                QuickAccess.requestTile(ctx) { msg -> ctx.toast(msg) }
            }
            QuickRow("Widget em barra", "\"Pergunte ao Emi\" e o microfone", "Pôr na tela") {
                if (!QuickAccess.pinWidget(ctx, voice = false)) ctx.toast("Sua tela inicial não aceita o pedido. Adicione pelo menu de widgets.")
            }
            QuickRow("Widget redondo", "Um toque e o Emi já está ouvindo", "Pôr na tela") {
                if (!QuickAccess.pinWidget(ctx, voice = true)) ctx.toast("Sua tela inicial não aceita o pedido. Adicione pelo menu de widgets.")
            }
            Spacer(Modifier.height(6.dp))
            Text("Toque e segure o ícone do Emi para Falar ou Perguntar.", style = EmiType.bodySmall, color = c.inkFaint)
        }
        Panel(title = "Bolha flutuante") {
            SwitchRow("Bolha do Emi", "Fica por cima dos apps. Toque para perguntar ou falar.", st.bubble, { on ->
                if (!on) { scope.launch { g.settings.setBubble(false) }; QuickAccess.hideBubble(ctx); tick++ }
                else if (!g.actions.canNotify()) notif.launch(Manifest.permission.POST_NOTIFICATIONS)
                else enableBubble()
            })
            if (st.bubble && bubbleBlock != QuickAccess.BubbleBlock.NONE) {
                Spacer(Modifier.height(8.dp))
                Banner(
                    if (bubbleBlock == QuickAccess.BubbleBlock.NOTIFICATIONS) "A bolha usa uma notificação, e as notificações do Emi estão bloqueadas."
                    else "O Android está bloqueando balões do Emi. Escolha \"Todas as conversas podem usar balões\".",
                    glyph = Glyph.BUBBLE, color = c.inkDim,
                ) {
                    Key("Liberar", {
                        ctx.safeStart(if (bubbleBlock == QuickAccess.BubbleBlock.NOTIFICATIONS) android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName) else QuickAccess.bubbleSettings(ctx))
                    }, kind = KeyKind.SECONDARY, compact = true)
                }
            }
        }
        Panel(title = "Voz") {
            StatusLine("Reconhecimento", rec?.label ?: "verificando…", rec?.kind == VoiceEngines.Kind.ANDROID || rec?.kind == VoiceEngines.Kind.WHISPER)
            when (rec?.kind) {
                VoiceEngines.Kind.ANDROID_NEEDS_DOWNLOAD -> Key("Baixar português", {
                    scope.launch {
                        runCatching { VoiceEngines.downloadLanguage(ctx, g) }
                            .onSuccess { ctx.toast("Pedido enviado ao Android. O download roda em segundo plano.") }
                            .onFailure { ctx.toast("O Android recusou: ${it.message}") }
                        tick++
                    }
                }, kind = KeyKind.SECONDARY, compact = true, glyph = Glyph.DOWNLOAD)
                VoiceEngines.Kind.NONE -> Key("Baixar o Whisper em Modelos", onModels, kind = KeyKind.SECONDARY, compact = true)
                else -> Unit
            }
            Spacer(Modifier.height(8.dp))
            VoiceReplyPanel(st, tts, onModels)
            Spacer(Modifier.height(6.dp))
            SwitchRow("Falar as respostas", null, st.voiceSpeak, { scope.launch { g.settings.setVoiceSpeak(it) } })
            SwitchRow("Continuar ouvindo", "Depois de responder, ouve de novo até você ficar em silêncio", st.voiceContinuous, { scope.launch { g.settings.setVoiceContinuous(it) } })
            Spacer(Modifier.height(6.dp))
            Text("A fala é reconhecida no aparelho. O Emi não usa reconhecimento online.", style = EmiType.bodySmall, color = c.inkFaint)
        }
    }
}

/** Voz das respostas: natural (Supertonic 3) ou a do Android, escolha de voz e velocidade. */
@Composable
private fun VoiceReplyPanel(st: AppSettings, tts: VoiceOutput.Status, onModels: () -> Unit) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine by g.voiceOut.engine.collectAsState()
    val neuralState by g.voiceOut.neural.state.collectAsState()
    val modelStates by g.models.states.collectAsState()
    val spec = ModelCatalog.byId(NeuralSpeaker.MODEL_ID)!!
    val neuralReady = modelStates[spec.id] is ModelState.Ready
    val neural = engine == VoiceOutput.Engine.NEURAL
    StatusLine(
        "Voz das respostas",
        when {
            neural -> "Natural · ${g.voiceOut.voiceName?.removePrefix("Supertonic 3 · ")}, gerada no aparelho" +
                (g.voiceOut.neural.lastRtf?.let { " · 1 s de fala em %.1f s".format(it) } ?: "")
            tts == VoiceOutput.Status.READY -> "Voz do Android, no aparelho"
            tts == VoiceOutput.Status.NO_VOICE -> "Nenhuma voz em português offline"
            tts == VoiceOutput.Status.FAILED -> "Leitura em voz alta indisponível"
            else -> "verificando…"
        },
        neural || tts == VoiceOutput.Status.READY,
    )
    if (neuralState == NeuralSpeaker.State.FAILED) {
        Spacer(Modifier.height(6.dp))
        Banner("A voz natural não carregou: ${g.voiceOut.neural.lastError ?: "erro desconhecido"}. Por enquanto fala a voz do Android.", glyph = Glyph.WARN, color = c.inkDim) {
            Key("Tentar de novo", { g.voiceOut.neural.reset(); g.voiceOut.ensure() }, kind = KeyKind.SECONDARY, compact = true)
        }
    }
    if (!neuralReady) {
        Spacer(Modifier.height(6.dp))
        Text(
            "Para uma voz mais realista, baixe a voz natural (Supertonic 3, ${fmtBytes(spec.sizeBytes)}). Ela é gerada no aparelho, sem internet.",
            style = EmiType.bodySmall, color = c.inkDim,
        )
        Spacer(Modifier.height(6.dp))
        Key("Baixar em Modelos", onModels, kind = KeyKind.SECONDARY, compact = true, glyph = Glyph.DOWNLOAD)
    } else {
        SwitchRow("Voz natural", if (st.neuralVoice) "Supertonic 3, gerada no aparelho, sem internet" else "Desligada: fala a voz do Android", st.neuralVoice, { on ->
            scope.launch { g.settings.setNeuralVoice(on); if (on) g.voiceOut.neural.reset() }
        })
        if (st.neuralVoice) {
            listOf("F" to "Feminina", "M" to "Masculina").forEach { (prefix, label) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, style = EmiType.bodySmall, color = c.inkDim, modifier = Modifier.width(78.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (1..5).forEach { n ->
                            val id = "$prefix$n"
                            Toggle("$n", st.neuralVoiceId == id, {
                                scope.launch { g.settings.setNeuralVoiceId(id) }
                                g.voiceOut.preview(id)
                            })
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Ritmo", style = EmiType.bodySmall, color = c.inkDim, modifier = Modifier.width(78.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Calmo" to 0.95f, "Normal" to 1.05f, "Rápido" to 1.2f).forEach { (label, v) ->
                        Toggle(label, kotlin.math.abs(st.voiceSpeed - v) < 0.01f, { scope.launch { g.settings.setVoiceSpeed(v) } })
                    }
                }
            }
            Text("Toque num número para ouvir a voz.", style = EmiType.bodySmall, color = c.inkFaint)
        }
    }
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!neural && tts == VoiceOutput.Status.NO_VOICE) Key("Instalar voz", { ctx.safeStart(android.content.Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }, kind = KeyKind.SECONDARY, compact = true)
        if (neural || tts == VoiceOutput.Status.READY) Key("Testar voz", { g.voiceOut.stop(); g.voiceOut.ensure(); g.voiceOut.speak(VoiceOutput.SAMPLE) }, kind = KeyKind.GHOST, compact = true, glyph = Glyph.PLAY)
    }
}

@Composable
private fun QuickRow(title: String, subtitle: String, button: String, onClick: () -> Unit) {
    val c = Emi.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = EmiType.body, color = c.ink)
            Text(subtitle, style = EmiType.bodySmall, color = c.inkFaint)
        }
        Spacer(Modifier.width(10.dp))
        Key(button, onClick, kind = KeyKind.SECONDARY, compact = true)
    }
}

@Composable
private fun StatusLine(title: String, value: String, ok: Boolean) {
    val c = Emi.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Led(ok, color = c.ink)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = EmiType.body, color = c.ink)
            Text(value, style = EmiType.bodySmall, color = c.inkDim)
        }
    }
}

// ---------------------------------------------------------------- Web

/** Memória do assistente: o que o Emi guardou, com chave para desligar e confirmação para apagar. */
@Composable
private fun MemorySection(st: AppSettings) {
    val g = LocalGraph.current
    val c = Emi.colors
    val scope = rememberCoroutineScope()
    var facts by remember { mutableStateOf(g.memory.list()) }
    var draft by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var forgetId by remember { mutableStateOf<Long?>(null) }
    var forgetAll by remember { mutableStateOf(false) }
    fun reload() { facts = g.memory.list() }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Panel(title = "Memória") {
            Text(
                "O que você pede para o Emi lembrar (\"lembra que minha filha se chama Ana\", \"meu nome é…\") fica aqui, só neste celular, e vai para o modelo no começo de cada conversa. Senhas, códigos, CPF e cartões nunca são guardados.",
                style = EmiType.bodySmall, color = c.inkDim,
            )
            SwitchRow("Usar a memória", if (st.memory) "Ligada" else "Desligada: o Emi não guarda nem usa o que está aqui", st.memory, { scope.launch { g.settings.setMemory(it) } })
        }
        Panel(title = "Guardado · ${facts.size}/${app.emi.core.memory.MemoryText.MAX_FACTS}") {
            if (facts.isEmpty()) Text("Nada ainda. Diga no chat: \"lembra que eu moro em Recife\".", style = EmiType.bodySmall, color = c.inkDim)
            facts.forEach { f ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(f.text, style = EmiType.body, color = c.ink, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Key("Esquecer", { forgetId = f.id }, kind = KeyKind.GHOST, glyph = Glyph.TRASH, compact = true)
                }
            }
            Spacer(Modifier.height(10.dp))
            Field(draft, { draft = it; problem = null }, "Adicionar", placeholder = "Ex.: Sou alérgico a dipirona")
            problem?.let { Spacer(Modifier.height(4.dp)); Text(it, style = EmiType.bodySmall, color = c.error) }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key("Guardar", {
                    when (val r = g.memory.add(draft, "manual")) {
                        is app.emi.core.db.MemoryRepo.Added.New -> { draft = ""; reload() }
                        is app.emi.core.db.MemoryRepo.Added.Already -> problem = "Isso já está guardado."
                        is app.emi.core.db.MemoryRepo.Added.Rejected -> problem = r.reason
                    }
                }, kind = KeyKind.SECONDARY, compact = true, glyph = Glyph.PLUS)
                if (facts.isNotEmpty()) Key("Apagar tudo", { forgetAll = true }, kind = KeyKind.DANGER, glyph = Glyph.TRASH, compact = true)
            }
        }
    }
    forgetId?.let { id ->
        ConfirmDialog(
            "Esquecer isto?", facts.firstOrNull { it.id == id }?.text.orEmpty(), "Esquecer",
            onConfirm = { g.memory.delete(id); forgetId = null; reload() }, onDismiss = { forgetId = null }, danger = true,
        )
    }
    if (forgetAll) {
        ConfirmDialog(
            "Apagar toda a memória?", "${facts.size} itens serão apagados. Não dá para desfazer.", "Apagar tudo",
            onConfirm = { g.memory.clear(); forgetAll = false; reload() }, onDismiss = { forgetAll = false }, danger = true,
        )
    }
}

@Composable
private fun WebSection(st: AppSettings) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmClear by remember { mutableStateOf(false) }
    Panel(title = "Pesquisa na internet") {
        Text(
            "Com Web ligado no chat, o Emi busca no DuckDuckGo e cita os links. Com CAPTCHA, ele para e oferece abrir no navegador.",
            style = EmiType.bodySmall, color = c.inkDim,
        )
        SwitchRow("Começar com Web ligado", null, st.webDefault, { scope.launch { g.settings.setWebDefault(it) } })
        Spacer(Modifier.height(6.dp))
        Key("Limpar cache da web", { confirmClear = true }, kind = KeyKind.GHOST, glyph = Glyph.TRASH, compact = true)
    }
    if (confirmClear) {
        ConfirmDialog("Limpar cache?", "Resultados de busca e páginas guardados serão apagados.", "Limpar",
            onConfirm = { confirmClear = false; scope.launch(Dispatchers.IO) { g.webCache.clear(); withContext(Dispatchers.Main) { ctx.toast("Cache limpo") } } },
            onDismiss = { confirmClear = false })
    }
}

// ---------------------------------------------------------------- Registro de saída

private fun LazyListScope.egressSection() {
    item { EgressHeader() }
    item { EgressList() }
}

@Composable
private fun EgressHeader() {
    val c = Emi.colors
    Text(
        "Cada conexão que saiu do celular: modelos, web e Gmail.",
        style = EmiType.bodySmall, color = c.inkDim,
    )
}

@Composable
private fun EgressList() {
    val g = LocalGraph.current
    val c = Emi.colors
    val scope = rememberCoroutineScope()
    val v = dbVersion()
    var entries by remember { mutableStateOf<List<EgressEntry>>(emptyList()) }
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(v) { entries = withContext(Dispatchers.IO) { g.egress.recent(300) } }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("${entries.size} registros", Modifier.weight(1f))
            if (entries.isNotEmpty()) Key("Limpar", { confirmClear = true }, kind = KeyKind.GHOST, compact = true)
        }
        if (entries.isEmpty()) Text("Nada saiu do aparelho até agora.", style = EmiType.mono, color = c.ink)
        entries.forEach { e -> EgressRow(e) }
    }
    if (confirmClear) {
        ConfirmDialog("Limpar o registro?", "Apaga o histórico de conexões. As próximas continuam sendo registradas.", "Limpar",
            onConfirm = { confirmClear = false; scope.launch(Dispatchers.IO) { g.egress.clear() } }, onDismiss = { confirmClear = false })
    }
}

@Composable
private fun EgressRow(e: EgressEntry) {
    val c = Emi.colors
    Panel(padding = PaddingValues(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Tag(e.method, strong = e.method == "SMTP")
            Spacer(Modifier.width(8.dp))
            Text(e.host, style = EmiType.mono, color = c.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Label(fmtDate(e.ts))
        }
        Text(e.purpose, style = EmiType.bodySmall, color = c.inkDim)
        val bytes = listOfNotNull(e.bytesOut.takeIf { it > 0 }?.let { "↑ ${fmtBytes(it)}" }, e.bytesIn.takeIf { it > 0 }?.let { "↓ ${fmtBytes(it)}" }).joinToString("  ")
        Label(listOf(bytes, if (e.status != 0) "status ${e.status}" else "", e.detail.take(120)).filter { it.isNotBlank() }.joinToString(" · "),
            color = if (e.status >= 400 || e.status < 0) c.error else c.inkFaint)
    }
}

// ---------------------------------------------------------------- Sobre

@Composable
private fun AboutSection() {
    val c = Emi.colors
    val ctx = LocalContext.current
    val ram = remember {
        val mi = ActivityManager.MemoryInfo(); ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(mi); mi.totalMem
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Panel(title = "Emi ${BuildConfig.VERSION_NAME}") {
            Text("Assistente com IA local.", style = EmiType.body, color = c.ink)
            Spacer(Modifier.height(6.dp))
            Label("${Build.MANUFACTURER} ${Build.MODEL} · ${socName()} · RAM ${fmtBytes(ram)} · API ${Build.VERSION.SDK_INT}")
        }
        Panel(title = "Componentes e licenças") {
            listOf(
                "LiteRT-LM (Google) · Apache 2.0",
                "Gemma 4 e EmbeddingGemma 2 (LiteRT) · Apache 2.0",
                "whisper.cpp e modelos Whisper · MIT",
                "sqlite-vec · MIT / Apache 2.0",
                "ML Kit Text Recognition · termos do Google ML Kit",
                "PdfBox-Android · Apache 2.0",
                "OkHttp e Coil · Apache 2.0",
                "JavaMail para Android · EPL 2.0 / GPL 2.0 com Classpath Exception",
                "Fontes Doto, Geist e Geist Mono · SIL OFL 1.1",
            ).forEach { Text("· $it", style = EmiType.bodySmall, color = c.inkDim) }
        }
    }
}
