package app.emi.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.emi.core.index.Chunk
import app.emi.core.index.Item
import app.emi.core.index.SearchEngine
import app.emi.core.index.Source
import app.emi.core.audio.formatTimestamp
import app.emi.ui.LocalGraph
import app.emi.ui.NavState
import app.emi.ui.Tab
import app.emi.ui.components.Banner
import app.emi.ui.components.EmptyState
import app.emi.ui.components.Glyph
import app.emi.ui.components.Key
import app.emi.ui.components.KeyKind
import app.emi.ui.components.Label
import app.emi.ui.components.Mood
import app.emi.ui.components.PixelIcon
import app.emi.ui.components.ScreenHeader
import app.emi.ui.components.Tag
import app.emi.ui.components.Toggle
import app.emi.ui.dbVersion
import app.emi.ui.fmtCount
import app.emi.ui.fmtDate
import app.emi.ui.theme.Emi
import app.emi.ui.theme.EmiType
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun glyphFor(s: Source) = when (s) {
    Source.PHOTO, Source.SCREENSHOT -> Glyph.IMAGE
    Source.PDF -> Glyph.PDF
    Source.DOCUMENT, Source.FILE -> Glyph.FILES
    Source.AUDIO -> Glyph.AUDIO
    Source.NOTE -> Glyph.NOTE
    Source.WHATSAPP -> Glyph.BUBBLE
}

private data class Row0(val item: Item, val snippet: String, val via: Set<SearchEngine.Via>, val chunk: Chunk?)

@Composable
fun SearchScreen(nav: NavState, openSource: (String) -> Unit) {
    val g = LocalGraph.current
    val c = Emi.colors
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<Row0>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var semantic by remember { mutableStateOf(false) }
    var stats by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Row0?>(null) }
    val version = dbVersion()

    LaunchedEffect(submitted, filter, version) {
        loading = true
        val sources = filter?.let { id -> Source.entries.filter { it.id == id }.toSet() } ?: Source.entries.toSet()
        val (rows, sem, st) = withContext(Dispatchers.IO) {
            val totals = g.index.totals()
            val total = totals.values.sum()
            val pending = totals[app.emi.core.index.ItemStatus.PENDING] ?: 0
            val st = "${fmtCount(total)} itens · ${fmtCount(pending)} na fila"
            if (submitted.isBlank()) {
                Triple(g.index.recent(sources, 90).map { Row0(it, "", emptySet(), null) }, false, st)
            } else {
                // Pedidos com estrutura ("último print do pix", "fotos de ontem") usam o intérprete; texto livre usa a busca híbrida.
                val q = app.emi.core.index.QueryParser.parse(submitted, java.time.ZonedDateTime.now(), forced = if (filter != null) sources else emptySet())
                val structured = q.sources.isNotEmpty() && filter == null || q.newestFirst || q.from != null || q.app != null
                runCatching { g.indexer.freshen(q.effectiveSources) }
                val hasEmb = g.embedder.available()
                val vec = if (hasEmb && !(structured && q.listOnly)) g.embedder.embedQuery(submitted) else null
                val hits = if (structured) g.search.find(q, vec, limit = 60) else g.search.search(submitted, vec, sources, limit = 60)
                Triple(hits.map { Row0(it.item, it.snippet, it.via, it.chunk) }, vec != null, st)
            }
        }
        results = rows; semantic = sem; stats = st; loading = false
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("BUSCA", stats)
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.weight(1f).heightIn(min = 46.dp).clip(RoundedCornerShape(23.dp)).background(c.surface).border(1.dp, c.line, RoundedCornerShape(23.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                if (query.isEmpty()) Text("print do pix, contrato de aluguel, praia…", style = EmiType.body, color = c.inkFaint)
                BasicTextField(
                    query, { query = it }, singleLine = true, textStyle = EmiType.body.copy(color = c.ink), cursorBrush = SolidColor(c.orange),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { submitted = query.trim() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.width(8.dp))
            app.emi.ui.components.RoundKey(Glyph.SEARCH, "Buscar", { submitted = query.trim() }, kind = KeyKind.PRIMARY, size = 46.dp)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Toggle("Tudo", filter == null, { filter = null })
            listOf(Source.PHOTO, Source.SCREENSHOT, Source.PDF, Source.DOCUMENT, Source.AUDIO, Source.NOTE, Source.WHATSAPP).forEach { s ->
                Toggle(s.label, filter == s.id, { filter = if (it) s.id else null })
            }
        }
        if (submitted.isNotBlank() && !semantic && !loading) {
            Banner("Busca só por palavras. Baixe o EmbeddingGemma 2 em Sistema › Modelos para buscar por significado e pelo conteúdo das fotos.", Modifier.padding(horizontal = 16.dp), glyph = Glyph.SPARK) {
                Key("Modelos", { nav.systemSection = "models"; nav.tab = Tab.SYSTEM }, compact = true, kind = KeyKind.GHOST)
            }
            Spacer(Modifier.height(8.dp))
        }
        if (results.isEmpty() && !loading) {
            EmptyState(
                if (submitted.isBlank()) Mood.SLEEP else Mood.THINK,
                if (submitted.isBlank()) "Índice vazio" else "Nada encontrado",
                if (submitted.isBlank()) "Ligue as fontes (fotos, prints, pastas, áudios) em Sistema › Indexação. A leitura pesada acontece com o celular carregando."
                else "Tente outras palavras. Itens ainda na fila de indexação só aparecem depois de lidos.",
                action = if (submitted.isBlank()) ({ Key("Indexação", { nav.systemSection = "index"; nav.tab = Tab.SYSTEM }, kind = KeyKind.PRIMARY) }) else null,
            )
        }
        val images = results.filter { it.item.source.isImage }
        val others = results.filter { !it.item.source.isImage }
        LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (images.isNotEmpty()) {
                item(span = { GridItemSpan(3) }) { Label("Imagens · ${images.size}", Modifier.padding(4.dp, 6.dp)) }
                items(images, key = { "i" + it.item.id }) { r ->
                    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(c.surfaceHi).clickable { selected = r }) {
                        AsyncImage(model = Uri.parse(r.item.uri), contentDescription = r.item.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        if (r.item.status != app.emi.core.index.ItemStatus.INDEXED) Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) { Tag("fila", c.warn) }
                    }
                }
            }
            if (others.isNotEmpty()) {
                item(span = { GridItemSpan(3) }) { Label("Documentos, áudios e notas · ${others.size}", Modifier.padding(4.dp, 12.dp, 4.dp, 6.dp)) }
                items(others, key = { "o" + it.item.id }, span = { GridItemSpan(3) }) { r -> ResultRow(r) { selected = r } }
            }
            item(span = { GridItemSpan(3) }) { Spacer(Modifier.height(24.dp)) }
        }
    }

    selected?.let { r ->
        ModalBottomSheet(onDismissRequest = { selected = null }, containerColor = c.surface) {
            ItemDetail(r, onOpen = { openSource(r.item.uri) }, onAsk = {
                nav.chatDraft = "Sobre \"${r.item.title}\": "
                nav.tab = Tab.CHAT
                selected = null
            })
        }
    }
}

@Composable
private fun ResultRow(r: Row0, onClick: () -> Unit) {
    val c = Emi.colors
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface).border(1.dp, c.line, RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(12.dp)) {
        PixelIcon(glyphFor(r.item.source), tint = c.orange, size = 16.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(r.item.title, style = EmiType.body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (r.snippet.isNotBlank()) Text(r.snippet, style = EmiType.bodySmall, color = c.inkDim, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Label("${r.item.source.label} · ${fmtDate(r.item.modifiedAt)}")
                r.chunk?.page?.let { Tag("p. $it") }
                r.chunk?.startMs?.let { Tag(formatTimestamp(it)) }
                if (r.item.status != app.emi.core.index.ItemStatus.INDEXED) Tag(r.item.status.id, c.warn)
            }
        }
    }
}

@Composable
private fun ItemDetail(r: Row0, onOpen: () -> Unit, onAsk: () -> Unit) {
    val c = Emi.colors
    val g = LocalGraph.current
    var chunks by remember { mutableStateOf<List<Chunk>>(emptyList()) }
    LaunchedEffect(r.item.id) { chunks = withContext(Dispatchers.IO) { g.index.chunks(r.item.id) } }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 28.dp)) {
        if (r.item.source.isImage) {
            AsyncImage(Uri.parse(r.item.uri), r.item.title, Modifier.fillMaxWidth().heightIn(max = 360.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Fit)
            Spacer(Modifier.height(12.dp))
        }
        Text(r.item.title, style = EmiType.heading, color = c.ink)
        Label("${r.item.source.label} · ${fmtDate(r.item.createdAt)} · ${r.item.status.id}")
        r.item.error?.let { Spacer(Modifier.height(6.dp)); Text(it, style = EmiType.bodySmall, color = c.error) }
        if (r.via.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                r.via.forEach { Tag(when (it) { SearchEngine.Via.TEXT_VECTOR -> "significado"; SearchEngine.Via.IMAGE_VECTOR -> "imagem"; SearchEngine.Via.KEYWORD -> "palavra" }, c.orange) }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Key("Abrir", onOpen, kind = KeyKind.PRIMARY, compact = true, glyph = Glyph.OPEN)
            Key("Perguntar ao Emi", onAsk, kind = KeyKind.GHOST, compact = true, glyph = Glyph.CHAT)
        }
        Spacer(Modifier.height(14.dp))
        Label("Texto extraído · ${chunks.size} trecho(s)")
        Spacer(Modifier.height(6.dp))
        val text = chunks.joinToString("\n\n") { ch ->
            val loc = ch.page?.let { "[p. $it] " } ?: ch.startMs?.let { "[${formatTimestamp(it)}] " } ?: ""
            loc + ch.text
        }.ifBlank { if (r.item.status == app.emi.core.index.ItemStatus.PENDING) "Ainda na fila. Será lido com o celular carregando." else "Sem texto." }
        androidx.compose.foundation.text.selection.SelectionContainer { Text(text.take(8000), style = EmiType.mono, color = c.inkDim) }
    }
}
