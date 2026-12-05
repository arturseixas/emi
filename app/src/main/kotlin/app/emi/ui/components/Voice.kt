package app.emi.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.emi.ui.LocalGraph
import app.emi.ui.openAppSettings
import app.emi.ui.safeStart
import app.emi.ui.theme.Emi
import app.emi.ui.theme.EmiType
import app.emi.ui.toast
import app.emi.voice.VoiceController
import app.emi.voice.VoiceEngines
import app.emi.voice.VoiceFix
import app.emi.voice.VoiceOutput
import kotlinx.coroutines.launch

/** Controlador de voz ligado à tela: encerra a escuta e a fala quando a tela sai. */
@Composable
fun rememberVoice(web: () -> Boolean): VoiceController {
    val ctx = LocalContext.current
    val g = LocalGraph.current
    val scope = rememberCoroutineScope()
    val webNow by rememberUpdatedState(web)
    val vc = remember { VoiceController(ctx.applicationContext, g, scope, web = { webNow() }) }
    DisposableEffect(vc) { onDispose { vc.cancel() } }
    return vc
}

/** Inicia a escuta pedindo o microfone na hora (a permissão só é pedida quando a voz é usada). */
@Composable
fun rememberMicStart(vc: VoiceController): () -> Unit {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vc.start() else ctx.toast("Sem o microfone o modo de voz não funciona. Dá para liberar em Sistema › Permissões.")
    }
    return {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vc.start()
        else launcher.launch(Manifest.permission.RECORD_AUDIO)
    }
}

fun VoiceController.Phase.mood(): Mood = when (this) {
    VoiceController.Phase.LISTENING -> Mood.LISTEN
    VoiceController.Phase.SPEAKING -> Mood.SPEAK
    VoiceController.Phase.PREPARING, VoiceController.Phase.THINKING -> Mood.THINK
    VoiceController.Phase.IDLE -> Mood.IDLE
}

fun VoiceController.Phase.label(): String = when (this) {
    VoiceController.Phase.PREPARING -> "preparando o microfone"
    VoiceController.Phase.LISTENING -> "ouvindo · toque para enviar"
    VoiceController.Phase.THINKING -> "pensando"
    VoiceController.Phase.SPEAKING -> "falando · toque para interromper"
    VoiceController.Phase.IDLE -> ""
}

/** Faixa do modo de voz: o símbolo reage à voz, mostra o que foi ouvido e para com um toque. */
@Composable
fun VoiceStrip(vc: VoiceController, modifier: Modifier = Modifier, orb: Dp = 44.dp) {
    val c = Emi.colors
    val st by vc.state.collectAsState()
    val g = LocalGraph.current
    val ttsStatus by g.voiceOut.status.collectAsState()
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(28.dp)).background(c.surface)
                .clickable {
                    when (st.phase) {
                        VoiceController.Phase.LISTENING -> vc.finishListening()
                        VoiceController.Phase.SPEAKING -> vc.interrupt()
                        else -> Unit
                    }
                }
                .padding(start = 12.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DotOrb(st.phase.mood(), size = orb, level = st.level)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Label(st.phase.label(), color = if (st.phase == VoiceController.Phase.LISTENING) c.accent else c.inkDim)
                if (st.heard.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(st.heard, style = EmiType.body, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
            RoundKey(Glyph.STOP, "Encerrar voz", { vc.cancel() }, kind = KeyKind.SECONDARY, size = 44.dp)
        }
        if (ttsStatus == VoiceOutput.Status.NO_VOICE) {
            Spacer(Modifier.height(6.dp))
            NoVoiceNote()
        }
    }
}

@Composable
fun NoVoiceNote() {
    val ctx = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        Text("Sem voz em português instalada para uso offline: as respostas ficam só na tela.", style = EmiType.bodySmall, color = Emi.colors.inkDim, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Key("Instalar voz", { ctx.safeStart(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }, kind = KeyKind.GHOST, compact = true)
    }
}

/** Erro da voz com o botão que resolve (microfone, pacote pt-BR do Android ou modelo Whisper). */
@Composable
fun VoiceProblem(vc: VoiceController, onModels: () -> Unit, modifier: Modifier = Modifier) {
    val st by vc.state.collectAsState()
    val err = st.error ?: return
    val ctx = LocalContext.current
    val g = LocalGraph.current
    val scope = rememberCoroutineScope()
    val mic = rememberMicStart(vc)
    Banner(err, modifier, glyph = Glyph.MIC) {
        Row {
            when (st.fix) {
                VoiceFix.MIC_PERMISSION -> Key("Permitir microfone", {
                    if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_DENIED) ctx.openAppSettings() else mic()
                }, kind = KeyKind.SECONDARY, compact = true)
                VoiceFix.DOWNLOAD_LANGUAGE -> Key("Baixar português", {
                    scope.launch {
                        runCatching { VoiceEngines.downloadLanguage(ctx, g) }
                            .onSuccess { ctx.toast("Pedido enviado ao Android. Quando terminar, toque no microfone de novo.") }
                            .onFailure { ctx.toast("O Android recusou o download: ${it.message}") }
                        vc.clearError()
                    }
                }, kind = KeyKind.SECONDARY, compact = true, glyph = Glyph.DOWNLOAD)
                VoiceFix.WHISPER_MODEL -> Key("Abrir modelos", { vc.clearError(); onModels() }, kind = KeyKind.SECONDARY, compact = true)
                null -> Unit
            }
            Spacer(Modifier.width(8.dp))
            Key("Fechar", { vc.clearError() }, kind = KeyKind.GHOST, compact = true)
        }
    }
}
