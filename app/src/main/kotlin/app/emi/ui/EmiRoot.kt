package app.emi.ui

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.emi.core.index.Discovered
import app.emi.index.FolderScanner
import app.emi.index.IndexScheduler
import app.emi.ui.components.ConfirmDialog
import app.emi.ui.components.Backdrop
import app.emi.ui.components.Glyph
import app.emi.ui.components.PixelIcon
import app.emi.ui.screens.ChatScreen
import app.emi.ui.screens.FilesScreen
import app.emi.ui.screens.InboxScreen
import app.emi.ui.screens.SearchScreen
import app.emi.ui.screens.SystemScreen
import app.emi.ui.theme.Emi
import app.emi.ui.theme.EmiType
import app.emi.whatsapp.WaImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class Tab(val label: String, val glyph: Glyph) {
    CHAT("Emi", Glyph.CHAT), SEARCH("Busca", Glyph.SEARCH), FILES("Arquivos", Glyph.FILES), INBOX("Caixa", Glyph.INBOX), SYSTEM("Sistema", Glyph.SYSTEM)
}

sealed interface InboxTarget {
    data class Mail(val uid: Long) : InboxTarget
    data class WhatsApp(val chat: String) : InboxTarget
}

class NavState {
    var tab by mutableStateOf(Tab.CHAT)
    var openNoteId by mutableStateOf<Long?>(null)
    var inboxTarget by mutableStateOf<InboxTarget?>(null)
    var chatDraft by mutableStateOf<String?>(null)
    var systemSection by mutableStateOf<String?>(null)
}

/** Algo compartilhado com o Emi por outro app. */
data class SharedPayload(val text: String?, val uri: Uri?, val mime: String?)

@Composable
fun EmiRoot(shared: SharedPayload?, onSharedHandled: () -> Unit, open: String? = null, onOpenHandled: () -> Unit = {}) {
    val g = LocalGraph.current
    val ctx = LocalContext.current
    val nav = remember { NavState() }
    val scope = rememberCoroutineScope()

    fun openSource(uri: String) {
        when {
            uri.startsWith("emi://note/") -> { nav.openNoteId = uri.removePrefix("emi://note/").toLongOrNull(); nav.tab = Tab.FILES }
            uri.startsWith("emi://wa/") -> {
                val chat = java.net.URLDecoder.decode(uri.removePrefix("emi://wa/"), "UTF-8")
                nav.inboxTarget = if (chat.isNotBlank()) InboxTarget.WhatsApp(chat) else null
                nav.tab = Tab.INBOX
            }
            uri.startsWith("emi://mail/") -> { uri.removePrefix("emi://mail/").toLongOrNull()?.let { nav.inboxTarget = InboxTarget.Mail(it) }; nav.tab = Tab.INBOX }
            uri.startsWith("http") -> ctx.openUrl(uri)
            else -> {
                val item = g.index.getByUri(uri)
                ctx.openContent(Uri.parse(uri), item?.mime)
            }
        }
    }

    LaunchedEffect(open) {
        val target = open ?: return@LaunchedEffect
        when (target) {
            "emi://chat" -> nav.tab = Tab.CHAT
            "emi://models" -> { nav.systemSection = "models"; nav.tab = Tab.SYSTEM }
            "emi://quick" -> { nav.systemSection = "quick"; nav.tab = Tab.SYSTEM }
            else -> openSource(target)
        }
        onOpenHandled()
    }

    BackHandler(enabled = nav.tab != Tab.CHAT) { nav.tab = Tab.CHAT }

    Backdrop {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Box(Modifier.weight(1f)) {
                when (nav.tab) {
                    Tab.CHAT -> ChatScreen(nav, ::openSource)
                    Tab.SEARCH -> SearchScreen(nav, ::openSource)
                    Tab.FILES -> FilesScreen(nav)
                    Tab.INBOX -> InboxScreen(nav)
                    Tab.SYSTEM -> SystemScreen(nav)
                }
            }
            BottomBar(nav.tab) { nav.tab = it }
        }
    }

    if (shared != null) {
        SharedDialog(shared, onDismiss = onSharedHandled, onNote = { text ->
            scope.launch(Dispatchers.IO) {
                val note = g.notes.create(text.lineSequence().first().take(60), text)
                g.indexer.indexNote(note)
                withContext(Dispatchers.Main) { ctx.toast("Nota salva"); nav.openNoteId = note.id; nav.tab = Tab.FILES }
            }
            onSharedHandled()
        }, onAsk = { text ->
            nav.chatDraft = text; nav.tab = Tab.CHAT; onSharedHandled()
        }, onIndexFile = { uri, mime ->
            scope.launch(Dispatchers.IO) {
                val r = runCatching { importShared(ctx, uri, mime) }
                withContext(Dispatchers.Main) { ctx.toast(r.fold({ it }, { "Não consegui importar: ${it.message}" })) }
            }
            onSharedHandled()
        }, onImportWa = { uri ->
            scope.launch(Dispatchers.IO) {
                val r = runCatching { WaImporter.import(ctx, uri) }
                withContext(Dispatchers.Main) {
                    ctx.toast(r.fold({ "Conversa \"${it.chat}\": ${it.added} mensagens novas de ${it.total}" }, { it.message ?: "Falhou" }))
                    if (r.isSuccess) { nav.inboxTarget = InboxTarget.WhatsApp(r.getOrThrow().chat); nav.tab = Tab.INBOX }
                }
            }
            onSharedHandled()
        })
    }
}

/** Copia o arquivo compartilhado para a área do app (a permissão do outro app é temporária) e agenda a leitura. */
private fun importShared(ctx: android.content.Context, uri: Uri, mime: String?): String {
    val g = app.emi.EmiApp.graphOf(ctx)
    val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "arquivo"
    val type = mime ?: ctx.contentResolver.getType(uri)
    val source = when {
        type?.startsWith("image/") == true -> app.emi.core.index.Source.PHOTO
        else -> FolderScanner.sourceFor(name, type) ?: error("Tipo de arquivo não suportado: $name")
    }
    val dir = File(ctx.filesDir, "imported").apply { mkdirs() }
    val dest = File(dir, "${System.currentTimeMillis()}_${name.replace('/', '_')}")
    ctx.contentResolver.openInputStream(uri)!!.use { input -> dest.outputStream().use { input.copyTo(it) } }
    val local = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", dest)
    val now = System.currentTimeMillis()
    g.indexer.addPending(Discovered(source, local.toString(), name, type, dest.length(), now, now, mapOf("shared" to "1")))
    IndexScheduler.heavyNow(ctx)
    return "\"$name\" entrou na fila. Será lido quando o celular estiver carregando."
}

@Composable
private fun SharedDialog(
    p: SharedPayload,
    onDismiss: () -> Unit,
    onNote: (String) -> Unit,
    onAsk: (String) -> Unit,
    onIndexFile: (Uri, String?) -> Unit,
    onImportWa: (Uri) -> Unit,
) {
    val isWa = p.uri != null && (p.mime == "application/zip" || p.mime?.startsWith("text/") == true)
    if (p.uri == null && p.text != null) {
        val c = Emi.colors
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = c.surface,
            title = { Text("Recebido de outro app", style = EmiType.heading, color = c.ink) },
            text = { Text(p.text.take(600), style = EmiType.mono, color = c.inkDim) },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    app.emi.ui.components.Key("Perguntar", { onAsk(p.text) }, kind = app.emi.ui.components.KeyKind.GHOST, compact = true)
                    app.emi.ui.components.Key("Salvar nota", { onNote(p.text) }, kind = app.emi.ui.components.KeyKind.PRIMARY, compact = true)
                }
            },
            dismissButton = { app.emi.ui.components.Key("Cancelar", onDismiss, kind = app.emi.ui.components.KeyKind.GHOST, compact = true) },
        )
        return
    }
    val uri = p.uri ?: return onDismiss()
    ConfirmDialog(
        title = if (isWa) "Importar conversa ou indexar?" else "Adicionar ao índice do Emi?",
        details = "Tipo: ${p.mime ?: "desconhecido"}\n" + if (isWa) "Se for uma exportação do WhatsApp, toque em Importar. Se não, Cancelar." else "O arquivo será copiado para o Emi e lido quando o celular estiver carregando.",
        confirmText = if (isWa) "Importar WhatsApp" else "Adicionar",
        onConfirm = { if (isWa) onImportWa(uri) else onIndexFile(uri, p.mime) },
        onDismiss = onDismiss,
    )
}

@Composable
private fun BottomBar(current: Tab, onSelect: (Tab) -> Unit) {
    val c = Emi.colors
    Column(Modifier.fillMaxWidth().background(c.bg).navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceAround) {
            for (t in Tab.entries) {
                val active = t == current
                Column(
                    Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                        .clickable(role = Role.Tab) { onSelect(t) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(5.dp).clip(CircleShape).background(if (active) c.accent else androidx.compose.ui.graphics.Color.Transparent))
                    Spacer(Modifier.height(4.dp))
                    PixelIcon(t.glyph, size = 18.dp, tint = if (active) c.ink else c.inkFaint, description = t.label)
                    Spacer(Modifier.height(4.dp))
                    Text(t.label.uppercase(), style = EmiType.label.copy(fontSize = androidx.compose.ui.unit.TextUnit(9f, androidx.compose.ui.unit.TextUnitType.Sp)), color = if (active) c.ink else c.inkFaint)
                }
            }
        }
    }
}
