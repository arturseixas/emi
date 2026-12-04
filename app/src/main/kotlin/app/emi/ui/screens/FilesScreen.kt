package app.emi.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.emi.core.db.Note
import app.emi.files.EmiFile
import app.emi.files.FileFormat
import app.emi.files.FileStore
import app.emi.ui.LocalGraph
import app.emi.ui.NavState
import app.emi.ui.Tab
import app.emi.ui.components.ConfirmDialog
import app.emi.ui.components.EmptyState
import app.emi.ui.components.Field
import app.emi.ui.components.Glyph
import app.emi.ui.components.Key
import app.emi.ui.components.KeyKind
import app.emi.ui.components.Label
import app.emi.ui.components.Mood
import app.emi.ui.components.PixelIcon
import app.emi.ui.components.RoundKey
import app.emi.ui.components.ScreenHeader
import app.emi.ui.components.Tag
import app.emi.ui.components.Toggle
import app.emi.ui.dbVersion
import app.emi.ui.fmtBytes
import app.emi.ui.fmtDate
import app.emi.ui.openContent
import app.emi.ui.share
import app.emi.ui.theme.Emi
import app.emi.ui.theme.EmiType
import app.emi.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Editor aberto: nota (id null = nova) ou arquivo (file null = novo). */
private sealed interface Editing {
    data class NoteEdit(val id: Long?) : Editing
    data class FileEdit(val file: EmiFile?) : Editing
}

@Composable
fun FilesScreen(nav: NavState) {
    val g = LocalGraph.current
    var tab by rememberSaveable { mutableStateOf(0) }
    var editing by remember { mutableStateOf<Editing?>(null) }

    LaunchedEffect(nav.openNoteId) {
        nav.openNoteId?.let { tab = 0; editing = Editing.NoteEdit(it); nav.openNoteId = null }
    }

    when (val e = editing) {
        is Editing.NoteEdit -> NoteEditor(e.id) { editing = null }
        is Editing.FileEdit -> FileEditor(e.file, g.files) { editing = null }
        null -> Column(Modifier.fillMaxSize()) {
            ScreenHeader("ARQUIVOS", if (tab == 0) "notas locais · indexadas na hora" else "Documentos/Emi no armazenamento", trailing = {
                Key(if (tab == 0) "Nota" else "Arquivo", { editing = if (tab == 0) Editing.NoteEdit(null) else Editing.FileEdit(null) }, kind = KeyKind.PRIMARY, glyph = Glyph.PLUS, compact = true)
            })
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Toggle("Notas", tab == 0, { tab = 0 })
                Toggle("Documentos", tab == 1, { tab = 1 })
            }
            Spacer(Modifier.height(10.dp))
            if (tab == 0) NotesList { editing = Editing.NoteEdit(it) } else FilesList { editing = Editing.FileEdit(it) }
        }
    }
}

@Composable
private fun NotesList(onOpen: (Long) -> Unit) {
    val g = LocalGraph.current
    val c = Emi.colors
    val v = dbVersion()
    var notes by remember { mutableStateOf<List<Note>?>(null) }
    LaunchedEffect(v) { notes = withContext(Dispatchers.IO) { g.notes.all() } }
    val list = notes ?: return
    if (list.isEmpty()) {
        EmptyState(Mood.IDLE, "Nenhuma nota", "Crie aqui ou peça no chat: \"anota que a senha do wi-fi do escritório fica com a Ana\".")
        return
    }
    LazyColumn(contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(list, key = { it.id }) { n ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface).border(1.dp, c.line, RoundedCornerShape(12.dp)).clickable { onOpen(n.id) }.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PixelIcon(Glyph.NOTE, tint = c.orange, size = 14.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(n.title.ifBlank { "Sem título" }, style = EmiType.body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Label(fmtDate(n.updatedAt))
                }
                if (n.body.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(n.body, style = EmiType.bodySmall, color = c.inkDim, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun NoteEditor(id: Long?, onClose: () -> Unit) {
    val g = LocalGraph.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var noteId by remember { mutableStateOf(id) }
    var title by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var loaded by remember { mutableStateOf(id == null) }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(id) {
        if (id != null) {
            val n = withContext(Dispatchers.IO) { g.notes.get(id) }
            if (n == null) { ctx.toast("Nota não encontrada"); onClose(); return@LaunchedEffect }
            title = n.title; body = n.body; loaded = true
        }
    }
    fun save(close: Boolean) = scope.launch {
        if (title.isBlank() && body.isBlank()) { if (close) onClose(); return@launch }
        val t = title.ifBlank { body.lineSequence().first().take(60) }
        val saved = withContext(Dispatchers.IO) {
            val n = noteId?.let { g.notes.update(it, t, body) } ?: g.notes.create(t, body)
            g.indexer.indexNote(n); n
        }
        noteId = saved.id
        ctx.toast("Nota salva")
        if (close) onClose()
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(if (noteId == null) "NOVA NOTA" else "NOTA", "salva no celular e indexada", trailing = {
            RoundKey(Glyph.CLOSE, "Fechar", onClose, kind = KeyKind.GHOST, size = 38.dp)
        })
        if (!loaded) return@Column
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Field(title, { title = it }, "Título", placeholder = "Sem título")
            Spacer(Modifier.height(12.dp))
            Field(body, { body = it }, "Texto", singleLine = false, minLines = 12, placeholder = "Escreva…")
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (noteId != null) Key("Apagar", { confirmDelete = true }, kind = KeyKind.DANGER, glyph = Glyph.TRASH, compact = true)
            Spacer(Modifier.weight(1f))
            Key("Salvar", { save(true) }, kind = KeyKind.PRIMARY, glyph = Glyph.CHECK, enabled = title.isNotBlank() || body.isNotBlank())
        }
    }
    if (confirmDelete) {
        ConfirmDialog(
            "Apagar nota?", "\"${title.ifBlank { "Sem título" }}\" será apagada do Emi e do índice. Não dá para desfazer.", "Apagar",
            onConfirm = {
                confirmDelete = false
                val nid = noteId ?: return@ConfirmDialog
                scope.launch {
                    withContext(Dispatchers.IO) { g.notes.delete(nid); g.indexer.removeNote(nid) }
                    ctx.toast("Nota apagada"); onClose()
                }
            },
            onDismiss = { confirmDelete = false }, danger = true,
        )
    }
}

@Composable
private fun FilesList(onOpen: (EmiFile?) -> Unit) {
    val g = LocalGraph.current
    val c = Emi.colors
    val v = dbVersion()
    var files by remember { mutableStateOf<List<EmiFile>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(v) { runCatching { g.files.list() }.onSuccess { files = it }.onFailure { error = it.message } }
    error?.let { Text("Erro ao listar: $it", color = c.error, modifier = Modifier.padding(16.dp)); return }
    val list = files ?: return
    if (list.isEmpty()) {
        EmptyState(Mood.IDLE, "Nenhum arquivo do Emi", "Crie TXT, MD, CSV, DOCX ou PDF aqui ou pelo chat. Eles ficam em Documentos/Emi e aparecem em qualquer gerenciador de arquivos.")
        return
    }
    LazyColumn(contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(list, key = { it.uri.toString() }) { f ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface).border(1.dp, c.line, RoundedCornerShape(12.dp)).clickable { onOpen(f) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                PixelIcon(if (f.format == FileFormat.PDF) Glyph.PDF else Glyph.FILES, tint = c.orange, size = 16.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = EmiType.body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Label("${fmtBytes(f.size)} · ${fmtDate(f.modified)}")
                }
                Tag(f.format.label)
            }
        }
    }
}

@Composable
private fun FileEditor(file: EmiFile?, store: FileStore, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val c = Emi.colors
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf(file) }
    var name by rememberSaveable { mutableStateOf(file?.name?.substringBeforeLast('.') ?: "") }
    var format by remember { mutableStateOf(file?.format ?: FileFormat.MD) }
    var content by rememberSaveable { mutableStateOf("") }
    var loaded by remember { mutableStateOf(file == null) }
    var busy by remember { mutableStateOf(false) }
    var confirmOverwrite by remember { mutableStateOf<EmiFile?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(file) {
        if (file != null) {
            runCatching { store.readText(file) }
                .onSuccess { content = it; loaded = true }
                .onFailure { ctx.toast("Não consegui ler: ${it.message}"); onClose() }
        }
    }

    fun create() = scope.launch {
        busy = true
        runCatching { store.create(name, format, content) }.onSuccess { r ->
            when (r) {
                is FileStore.CreateResult.Created -> { current = r.file; ctx.toast("Criado: ${r.file.name}") }
                is FileStore.CreateResult.Exists -> confirmOverwrite = r.existing
            }
        }.onFailure { ctx.toast("Falhou: ${it.message}") }
        busy = false
    }

    fun overwrite(target: EmiFile) = scope.launch {
        busy = true
        runCatching { store.overwriteConfirmed(target, content) }
            .onSuccess { current = it; ctx.toast("Salvo: ${it.name}") }
            .onFailure { ctx.toast("Falhou: ${it.message}") }
        busy = false
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(current?.name ?: "NOVO ARQUIVO", current?.let { "${it.format.label} · Documentos/Emi" } ?: "escolha o formato", trailing = {
            RoundKey(Glyph.CLOSE, "Fechar", onClose, kind = KeyKind.GHOST, size = 38.dp)
        })
        if (!loaded) return@Column
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            if (current == null) {
                Field(name, { name = it }, "Nome", placeholder = "relatorio-marco")
                Spacer(Modifier.height(10.dp))
                Label("Formato")
                Spacer(Modifier.height(6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FileFormat.entries.forEach { f -> Toggle(f.label, format == f, { format = f }) }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    when (format) {
                        FileFormat.MD, FileFormat.DOCX, FileFormat.PDF -> "Use Markdown: # título, - lista, **negrito**, tabelas com |. DOCX e PDF são gerados a partir dele."
                        FileFormat.CSV -> "Uma linha por registro, valores separados por vírgula."
                        FileFormat.TXT -> "Texto puro."
                    },
                    style = EmiType.bodySmall, color = c.inkFaint,
                )
                Spacer(Modifier.height(12.dp))
            } else if (current!!.format == FileFormat.PDF || current!!.format == FileFormat.DOCX) {
                Text("Ao salvar, o ${current!!.format.label} é gerado de novo a partir deste texto (a formatação original não é preservada).", style = EmiType.bodySmall, color = c.warn)
                Spacer(Modifier.height(10.dp))
            }
            Field(content, { content = it }, "Conteúdo", singleLine = false, minLines = 14, style = EmiType.mono)
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val f = current
            if (f != null) {
                RoundKey(Glyph.TRASH, "Apagar", { confirmDelete = true }, kind = KeyKind.DANGER, size = 40.dp)
                RoundKey(Glyph.OPEN, "Abrir em outro app", { ctx.openContent(f.uri, f.format.mime) }, kind = KeyKind.GHOST, size = 40.dp)
                RoundKey(Glyph.SEND, "Compartilhar", { ctx.share(f.uri, f.format.mime) }, kind = KeyKind.GHOST, size = 40.dp)
            }
            Spacer(Modifier.weight(1f))
            if (f == null) Key("Criar", { create() }, kind = KeyKind.PRIMARY, glyph = Glyph.CHECK, enabled = !busy && name.isNotBlank())
            else Key("Salvar", { confirmOverwrite = f }, kind = KeyKind.PRIMARY, glyph = Glyph.CHECK, enabled = !busy)
        }
    }

    confirmOverwrite?.let { target ->
        ConfirmDialog(
            "Sobrescrever ${target.name}?", "O conteúdo atual do arquivo será substituído (${fmtBytes(target.size)}, modificado ${fmtDate(target.modified)}).", "Sobrescrever",
            onConfirm = { confirmOverwrite = null; overwrite(target) }, onDismiss = { confirmOverwrite = null }, danger = true,
        )
    }
    if (confirmDelete) {
        val f = current
        ConfirmDialog(
            "Apagar ${f?.name}?", "O arquivo será apagado de Documentos/Emi e do índice. Não dá para desfazer.", "Apagar",
            onConfirm = {
                confirmDelete = false
                if (f != null) scope.launch {
                    runCatching { store.deleteConfirmed(f) }.onSuccess { ctx.toast("Apagado"); onClose() }.onFailure { ctx.toast("Falhou: ${it.message}") }
                }
            },
            onDismiss = { confirmDelete = false }, danger = true,
        )
    }
}
