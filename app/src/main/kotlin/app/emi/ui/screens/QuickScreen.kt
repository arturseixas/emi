package app.emi.ui.screens

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.emi.agent.UiMessage
import app.emi.quick.QuickActivity
import app.emi.ui.LocalGraph
import app.emi.ui.components.DotOrb
import app.emi.ui.components.Glyph
import app.emi.ui.components.KeyKind
import app.emi.ui.components.Label
import app.emi.ui.components.Mood
import app.emi.ui.components.RoundKey
import app.emi.ui.components.VoiceProblem
import app.emi.ui.components.VoiceStrip
import app.emi.ui.components.mood
import app.emi.ui.components.rememberMicStart
import app.emi.ui.components.rememberVoice
import app.emi.ui.openContent
import app.emi.ui.openUrl
import app.emi.ui.theme.Emi
import app.emi.ui.theme.EmiType

/**
 * A folha do Emi por cima de qualquer app: mostra só a conversa desta chamada, ouve ou recebe
 * texto, e os cartões continuam pedindo toque. [bubble]: dentro da bolha (sem fundo escurecido).
 */
@Composable
fun QuickScreen(bubble: Boolean, mode: String, request: Int, onClose: () -> Unit, onOpenApp: (String?) -> Unit) {
    val g = LocalGraph.current
    val c = Emi.colors
    val ctx = LocalContext.current
    val agent = g.agent
    val messages by agent.messages.collectAsState()
    val busy by agent.busy.collectAsState()
    val settings by g.settings.flow.collectAsState(initial = null)
    val startId = remember { agent.messages.value.lastOrNull()?.id ?: 0L }
    val session = messages.filter { it.id > startId && (it.role == UiMessage.USER || it.role == UiMessage.ASSISTANT) }
    val voice = rememberVoice { settings?.webDefault ?: false }
    val micStart = rememberMicStart(voice)
    val vstate by voice.state.collectAsState()
    var input by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    var shown by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { shown = true }
    LaunchedEffect(request) {
        if (request == 0) return@LaunchedEffect
        val listen = mode == QuickActivity.MODE_VOICE || mode == QuickActivity.MODE_ASSIST && g.settings.current().assistListens
        if (listen) micStart()
    }
    // Abriu a câmera, outro app ou um ajuste em tela cheia: a folha sai do caminho.
    LaunchedEffect(vstate.handoff, session.lastOrNull()?.extra?.handoff) {
        if (vstate.handoff || session.lastOrNull()?.let { !it.streaming && it.extra.handoff } == true) onClose()
    }
    LaunchedEffect(session.size, session.lastOrNull()?.text?.length) { if (session.isNotEmpty()) list.animateScrollToItem(session.size - 1) }

    fun openSource(uri: String) = when {
        uri.startsWith("emi://") -> onOpenApp(uri)
        uri.startsWith("http") -> ctx.openUrl(uri)
        else -> ctx.openContent(Uri.parse(uri), g.index.getByUri(uri)?.mime)
    }
    fun send(text: String) {
        if (text.isBlank()) return
        voice.cancel()
        agent.send(text, settings?.webDefault ?: false)
        input = ""
    }

    val outside = remember { MutableInteractionSource() }
    val inside = remember { MutableInteractionSource() }
    Box(
        Modifier.fillMaxSize()
            .then(if (bubble) Modifier.background(c.bg) else Modifier.background(Color.Black.copy(alpha = 0.42f)).clickable(outside, null) { onClose() }),
    ) {
        AnimatedVisibility(
            visible = shown, modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(initialOffsetY = { it / 3 }) + fadeIn(),
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .then(if (bubble) Modifier.fillMaxSize() else Modifier.statusBarsPadding().navigationBarsPadding().imePadding().padding(8.dp).clip(RoundedCornerShape(32.dp)))
                    .background(c.bg)
                    .clickable(inside, null) {}
                    .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DotOrb(if (vstate.active) vstate.phase.mood() else if (busy) Mood.THINK else Mood.IDLE, size = 28.dp, level = vstate.level)
                    Spacer(Modifier.width(10.dp))
                    Text("EMI", style = EmiType.number, color = c.ink, modifier = Modifier.weight(1f))
                    RoundKey(Glyph.EXPAND, "Abrir no app", { onOpenApp(null) }, kind = KeyKind.GHOST, size = 40.dp)
                    if (!bubble) {
                        Spacer(Modifier.width(6.dp))
                        RoundKey(Glyph.CLOSE, "Fechar", onClose, kind = KeyKind.GHOST, size = 40.dp)
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (session.isEmpty() && !vstate.active) {
                    Label("Fale ou digite")
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Liga a lanterna", "Timer de 10 minutos", "O que me mandaram no WhatsApp?", "Último Pix nos meus prints").forEach { s ->
                            Text(
                                s, style = EmiType.bodySmall, color = c.ink,
                                modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(c.surface).clickable { send(s) }.padding(horizontal = 14.dp, vertical = 10.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                } else if (session.isNotEmpty()) {
                    LazyColumn(
                        Modifier.fillMaxWidth().then(if (bubble) Modifier.weight(1f) else Modifier.heightIn(max = 440.dp)),
                        state = list, verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(session, key = { it.id }) { m ->
                            if (m.role == UiMessage.USER) UserBubble(m.text)
                            else AssistantBlock(m, agent, ::openSource) { onOpenApp("emi://models") }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                } else if (bubble) Spacer(Modifier.weight(1f))
                VoiceProblem(voice, onModels = { onOpenApp("emi://models") }, modifier = Modifier.padding(bottom = 8.dp))
                if (vstate.active) {
                    VoiceStrip(voice, orb = 52.dp)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(c.surface).padding(horizontal = 18.dp, vertical = 13.dp)) {
                            if (input.isEmpty()) Text("Pergunte ou peça algo…", style = EmiType.body, color = c.inkFaint)
                            BasicTextField(
                                input, { input = it }, textStyle = EmiType.body.copy(color = c.ink), cursorBrush = SolidColor(c.accent), maxLines = 4,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send(input) }),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        when {
                            busy -> RoundKey(Glyph.STOP, "Parar", { agent.stop() }, kind = KeyKind.SECONDARY, size = 48.dp)
                            input.isBlank() -> RoundKey(Glyph.MIC, "Falar", micStart, kind = KeyKind.SECONDARY, size = 48.dp)
                            else -> RoundKey(Glyph.SEND, "Enviar", { send(input) }, kind = KeyKind.PRIMARY, size = 48.dp)
                        }
                    }
                }
            }
        }
    }
}
