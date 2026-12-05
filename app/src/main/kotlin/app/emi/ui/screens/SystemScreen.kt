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
import app.emi.whatsapp.WaBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Sec(val key: String, val label: String) {
    MODELS("models", "Modelos"), INDEX("index", "Indexação"), MAIL("mail", "Email"), PERMS("perms", "Permissões"),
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
                        ModelKind.LLM -> "Responde no chat, resume emails e sugere respostas. Precisa de um destes."
                        ModelKind.EMBEDDING -> "Busca por significado e pelo conteúdo das fotos. Sem ele, a busca é só por palavras."
                        ModelKind.WHISPER -> "Transcreve áudios e gravações para que entrem na busca."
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
        Text("Os modelos são baixados aqui no app, direto do Hugging Face, numa versão fixa conferida por SHA-256. Depois disso tudo roda offline.", style = EmiType.bodySmall, color = Emi.colors.inkDim)
        Spacer(Modifier.height(6.dp))
        Label("Ocupado ${fmtBytes(used)} · livre ${fmtBytes(free)}")
        SwitchRow("Baixar só no Wi-Fi", "Os arquivos têm de 60 MB a 3,7 GB.", st.wifiOnlyDownloads, { scope.launch { g.settings.setWifiOnly(it) } })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Key("Importar arquivo", { importer.launch(arrayOf("*/*")) }, kind = KeyKind.GHOST, glyph = Glyph.FOLDER, compact = true, enabled = importing == null)
            Spacer(Modifier.width(10.dp))
            Text("Já tem o .litertlm ou .bin? O nome e o hash precisam bater com o catálogo.", style = EmiType.bodySmall, color = Emi.colors.inkFaint, modifier = Modifier.weight(1f))
        }
        importing?.let { Spacer(Modifier.height(6.dp)); DotProgress(it) }
    }
}

private fun selectedId(st: AppSettings, kind: ModelKind) = when (kind) {
    ModelKind.LLM -> st.llmModel
    ModelKind.EMBEDDING -> st.embedModel
    ModelKind.WHISPER -> st.whisperModel
}

@Composable
private fun ModelRow(spec: ModelSpec, st: AppSettings) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val states by g.models.states.collectAsState()
    val state = states[spec.id] ?: ModelState.Missing
    val selected = selectedId(st, spec.kind) == spec.id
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
        }
        ctx.toast("${spec.name} selecionado")
    }

    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(spec.name, style = EmiType.body, color = c.ink, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(8.dp))
            Tag(
                when (spec.runtime) { Runtime.CPU_GPU -> "GPU/CPU"; Runtime.NPU_TENSOR_G5 -> "NPU G5"; Runtime.CPU -> "CPU" },
                if (spec.runtime == Runtime.NPU_TENSOR_G5) c.blue else c.inkDim,
            )
            if (spec.recommended) { Spacer(Modifier.width(6.dp)); Tag("recomendado", c.orange) }
            if (selected) { Spacer(Modifier.width(6.dp)); Tag("selecionado", c.ok) }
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
                else Label("Pronto no aparelho", color = c.ok)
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
                when (spec.kind) { ModelKind.LLM -> g.llm.unload(); ModelKind.EMBEDDING -> g.embedder.release(); ModelKind.WHISPER -> g.transcriber.release() }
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
        Text("Auto: NPU para arquivos do Tensor G5; GPU com reserva na CPU para os demais. Se um falhar, o Emi tenta o próximo.", style = EmiType.bodySmall, color = c.inkDim)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BackendPref.entries.forEach { b ->
                Toggle(b.label, st.backend == b, { scope.launch { g.settings.setBackend(b); g.llm.unload(); g.embedder.release() } })
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Led(state is LlmService.State.Ready, color = c.ok)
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
            }, kind = KeyKind.PRIMARY, glyph = Glyph.SPARK, compact = true, enabled = !running)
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
            Text("Cada permissão é pedida quando você liga a fonte. Desligar tira a fonte do índice na próxima varredura.", style = EmiType.bodySmall, color = c.inkDim)
            IndexSource.entries.forEach { s ->
                SwitchRow(
                    s.label,
                    when (s) {
                        IndexSource.PHOTOS -> "Fotos da galeria: texto (OCR) e conteúdo visual"
                        IndexSource.SCREENSHOTS -> "Capturas de tela: OCR completo"
                        IndexSource.AUDIO -> "Gravações e áudios (exceto músicas), transcritos com Whisper"
                        IndexSource.FOLDERS -> "PDFs, DOCX, TXT, MD, CSV e áudios das pastas escolhidas"
                    },
                    s in st.sources, { toggle(s, it) },
                )
            }
            if (imgPerm && !fullImg && (IndexSource.PHOTOS in st.sources || IndexSource.SCREENSHOTS in st.sources)) {
                Banner("Acesso parcial: o Emi só vê as fotos que você escolheu.", glyph = Glyph.IMAGE, color = c.warn) {
                    Key("Escolher mais / liberar todas", { imagePerms.launch(imageRequest) }, compact = true, kind = KeyKind.GHOST)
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
                Led(charging, color = c.ok)
                Spacer(Modifier.width(8.dp))
                Text(if (charging) "Carregando: leitura pesada liberada" else "Fora da tomada: OCR, PDFs, áudio e vetores esperam o carregador", style = EmiType.bodySmall, color = c.inkDim)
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
                "Leitura rápida ao perguntar", "Quando você pergunta sobre prints ou fotos, o Emi lê na hora até 12 imagens recentes ainda não lidas, mesmo fora da tomada. O resto espera o carregador.",
                st.quickRead, { scope.launch { g.settings.setQuickRead(it) } },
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
                    if (s.pending > 0) { Spacer(Modifier.width(6.dp)); Tag("${s.pending} fila", c.warn) }
                    if (s.failed > 0) { Spacer(Modifier.width(6.dp)); Tag("${s.failed} erro", c.error) }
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
private fun PixelIconFor(s: SourceStats) = app.emi.ui.components.PixelIcon(glyphFor(s.source), tint = Emi.colors.orange, size = 14.dp)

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
        work?.state == WorkInfo.State.ENQUEUED -> Text("Leitura agendada: aguardando carregador", style = EmiType.mono, color = c.warn)
        work?.state == WorkInfo.State.RUNNING -> Text("Leitura em andamento…", style = EmiType.mono, color = c.orange)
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
                    Led(true, color = c.ok); Spacer(Modifier.width(8.dp))
                    Text(st.mailAddress, style = EmiType.body, color = c.ink, modifier = Modifier.weight(1f))
                    Key("Remover", { confirmForget = true }, kind = KeyKind.DANGER, compact = true)
                }
                Spacer(Modifier.height(6.dp))
                Text("Senha de app guardada cifrada (Android Keystore). A leitura usa modo somente leitura e não marca emails como lidos. Envio só depois da sua confirmação.", style = EmiType.bodySmall, color = c.inkDim)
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
    @Suppress("UNUSED_EXPRESSION") tick
    Panel(title = "Permissões e acessos") {
        Text("Nada é pedido na instalação. Cada acesso é pedido quando a função é usada; aqui você vê e muda tudo.", style = EmiType.bodySmall, color = c.inkDim)
        Spacer(Modifier.height(8.dp))
        PermRow("Notificações", "Lembretes e progresso de downloads", g.actions.canNotify()) { notif.launch(Manifest.permission.POST_NOTIFICATIONS) }
        PermRow("Alarmes exatos", "Lembretes na hora certa", g.actions.canExact()) { ctx.safeStart(g.actions.exactAlarmSettings()) }
        PermRow("Fotos e vídeos", "Indexar fotos e prints", g.indexer.hasImagePermission()) { ctx.openAppSettings() }
        PermRow("Músicas e áudio", "Indexar gravações", g.indexer.hasAudioPermission()) { ctx.openAppSettings() }
        PermRow("Acesso às notificações", "Ler mensagens recebidas do WhatsApp" + if (st.whatsappCapture) "" else " (captura pausada na Caixa)", WaBridge.listenerEnabled(ctx)) {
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
        Led(ok, color = c.ok)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = EmiType.body, color = c.ink)
            Text(subtitle, style = EmiType.bodySmall, color = c.inkFaint)
        }
        Key(if (ok) "Ajustar" else "Permitir", onFix, kind = if (ok) KeyKind.GHOST else KeyKind.PRIMARY, compact = true)
    }
}

// ---------------------------------------------------------------- Web

@Composable
private fun WebSection(st: AppSettings) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmClear by remember { mutableStateOf(false) }
    Panel(title = "Pesquisa na internet") {
        Text(
            "Quando o botão WEB do chat está ligado, o Emi pode buscar no DuckDuckGo (versão HTML), abrir as páginas e citar os links. " +
                "Buscas e páginas ficam em cache e há um intervalo mínimo entre buscas. Se aparecer CAPTCHA ou bloqueio, o Emi não tenta contornar: avisa e oferece abrir a busca no navegador.",
            style = EmiType.bodySmall, color = c.inkDim,
        )
        SwitchRow("Começar com WEB ligado", "Senão, você liga a cada conversa", st.webDefault, { scope.launch { g.settings.setWebDefault(it) } })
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
        "Tudo que saiu do celular: downloads de modelos, buscas e páginas da web, conexões com o Gmail. Indexação e IA não usam a internet.",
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
        if (entries.isEmpty()) Text("Nada saiu do aparelho até agora.", style = EmiType.mono, color = c.ok)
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
            Tag(e.method, if (e.method == "SMTP") c.orange else c.inkDim)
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
            Text("Assistente pessoal com IA local. Indexação e modelos rodam no aparelho.", style = EmiType.body, color = c.ink)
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
                "Fontes Doto, Space Grotesk, Space Mono · SIL OFL 1.1",
            ).forEach { Text("· $it", style = EmiType.bodySmall, color = c.inkDim) }
        }
    }
}
