package app.emi.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

private val Context.dataStore by preferencesDataStore(name = "emi_settings")

enum class BackendPref(val label: String) { AUTO("Auto"), NPU("NPU"), GPU("GPU"), CPU("CPU") }

/** Fontes de indexação que o usuário pode ligar e desligar. */
enum class IndexSource(val key: String, val label: String) {
    PHOTOS("photos", "Fotos"),
    SCREENSHOTS("screenshots", "Prints"),
    AUDIO("audio", "Gravações de áudio"),
    FOLDERS("folders", "Pastas escolhidas"),
}

data class AppSettings(
    val llmModel: String = "gemma4-e4b",
    val embedModel: String = "eg2-tv-440m",
    val whisperModel: String = "whisper-base-q5",
    val backend: BackendPref = BackendPref.AUTO,
    val wifiOnlyDownloads: Boolean = true,
    val webDefault: Boolean = false,
    val sources: Set<IndexSource> = emptySet(),
    /** Guardar mensagens das notificações do WhatsApp. O consentimento é o acesso às notificações do Android; isto só pausa. */
    val whatsappCapture: Boolean = true,
    val mailAddress: String = "",
    val userName: String = "",
    val transcribeLanguage: String = "pt",
    val searchRegion: String = "br-pt",
    /** Ao perguntar, ler na hora (OCR) até 12 imagens recentes ainda não lidas, mesmo fora do carregador. */
    val quickRead: Boolean = true,
    /** Memória do assistente: fatos que o usuário pediu para lembrar entram no prompt de toda conversa. */
    val memory: Boolean = true,
    /** Print novo na galeria: ler o texto dele logo (OCR leve, até 6 por vez), sem esperar o carregador. */
    val readNewScreenshots: Boolean = true,
    /** Modo de voz: falar as respostas. */
    val voiceSpeak: Boolean = true,
    /** Modo de voz: voltar a ouvir depois de responder (conversa contínua). */
    val voiceContinuous: Boolean = true,
    /** Ao chamar pelo botão liga/desliga, bloco ou atalho de voz: já começar ouvindo. */
    val assistListens: Boolean = true,
    /** Bolha flutuante do Emi por cima dos apps. */
    val bubble: Boolean = false,
    /** Falar com a voz neural (Supertonic 3) quando ela estiver baixada. */
    val neuralVoice: Boolean = true,
    /** Voz neural escolhida (F1…F5, M1…M5). */
    val neuralVoiceId: String = "F1",
    /** Velocidade da voz neural (1,05 é a do modelo original). */
    val voiceSpeed: Float = 1.05f,
)

class Settings(private val context: Context) {
    private object K {
        val llm = stringPreferencesKey("llm_model")
        val embed = stringPreferencesKey("embed_model")
        val whisper = stringPreferencesKey("whisper_model")
        val backend = stringPreferencesKey("backend")
        val wifiOnly = booleanPreferencesKey("wifi_only")
        val web = booleanPreferencesKey("web_default")
        val sources = stringSetPreferencesKey("sources")
        val wa = booleanPreferencesKey("wa_capture")
        val mail = stringPreferencesKey("mail_address")
        val name = stringPreferencesKey("user_name")
        val lang = stringPreferencesKey("transcribe_lang")
        val region = stringPreferencesKey("search_region")
        val quickRead = booleanPreferencesKey("quick_read")
        val readNewShots = booleanPreferencesKey("read_new_screenshots")
        val memory = booleanPreferencesKey("memory")
        val voiceSpeak = booleanPreferencesKey("voice_speak")
        val voiceContinuous = booleanPreferencesKey("voice_continuous")
        val assistListens = booleanPreferencesKey("assist_listens")
        val bubble = booleanPreferencesKey("bubble")
        val neuralVoice = booleanPreferencesKey("neural_voice")
        val neuralVoiceId = stringPreferencesKey("neural_voice_id")
        val voiceSpeed = floatPreferencesKey("voice_speed")
    }

    val flow: Flow<AppSettings> = context.dataStore.data.map { it.toSettings() }

    suspend fun current(): AppSettings = flow.first()

    /** Para chamadas fora de corrotina (ex.: receptores). Evite na thread principal. */
    fun blocking(): AppSettings = runBlocking { current() }

    private fun Preferences.toSettings() = AppSettings(
        llmModel = this[K.llm] ?: "gemma4-e4b",
        embedModel = this[K.embed] ?: "eg2-tv-440m",
        whisperModel = this[K.whisper] ?: "whisper-base-q5",
        backend = this[K.backend]?.let { runCatching { BackendPref.valueOf(it) }.getOrNull() } ?: BackendPref.AUTO,
        wifiOnlyDownloads = this[K.wifiOnly] ?: true,
        webDefault = this[K.web] ?: false,
        sources = this[K.sources]?.mapNotNull { k -> IndexSource.entries.firstOrNull { it.key == k } }?.toSet() ?: emptySet(),
        whatsappCapture = this[K.wa] ?: true,
        mailAddress = this[K.mail] ?: "",
        userName = this[K.name] ?: "",
        transcribeLanguage = this[K.lang] ?: "pt",
        searchRegion = this[K.region] ?: "br-pt",
        quickRead = this[K.quickRead] ?: true,
        readNewScreenshots = this[K.readNewShots] ?: true,
        memory = this[K.memory] ?: true,
        voiceSpeak = this[K.voiceSpeak] ?: true,
        voiceContinuous = this[K.voiceContinuous] ?: true,
        assistListens = this[K.assistListens] ?: true,
        bubble = this[K.bubble] ?: false,
        neuralVoice = this[K.neuralVoice] ?: true,
        neuralVoiceId = this[K.neuralVoiceId] ?: "F1",
        voiceSpeed = this[K.voiceSpeed] ?: 1.05f,
    )

    suspend fun setLlm(id: String) = context.dataStore.edit { it[K.llm] = id }
    suspend fun setEmbed(id: String) = context.dataStore.edit { it[K.embed] = id }
    suspend fun setWhisper(id: String) = context.dataStore.edit { it[K.whisper] = id }
    suspend fun setBackend(b: BackendPref) = context.dataStore.edit { it[K.backend] = b.name }
    suspend fun setWifiOnly(v: Boolean) = context.dataStore.edit { it[K.wifiOnly] = v }
    suspend fun setWebDefault(v: Boolean) = context.dataStore.edit { it[K.web] = v }
    suspend fun setSource(s: IndexSource, on: Boolean) = context.dataStore.edit { p ->
        val cur = p[K.sources].orEmpty().toMutableSet()
        if (on) cur += s.key else cur -= s.key
        p[K.sources] = cur
    }
    suspend fun setWhatsappCapture(v: Boolean) = context.dataStore.edit { it[K.wa] = v }
    suspend fun setMailAddress(v: String) = context.dataStore.edit { it[K.mail] = v.trim() }
    suspend fun setUserName(v: String) = context.dataStore.edit { it[K.name] = v.trim() }
    suspend fun setTranscribeLanguage(v: String) = context.dataStore.edit { it[K.lang] = v }
    suspend fun setQuickRead(v: Boolean) = context.dataStore.edit { it[K.quickRead] = v }
    suspend fun setReadNewScreenshots(v: Boolean) = context.dataStore.edit { it[K.readNewShots] = v }
    suspend fun setMemory(v: Boolean) = context.dataStore.edit { it[K.memory] = v }
    suspend fun setVoiceSpeak(v: Boolean) = context.dataStore.edit { it[K.voiceSpeak] = v }
    suspend fun setVoiceContinuous(v: Boolean) = context.dataStore.edit { it[K.voiceContinuous] = v }
    suspend fun setAssistListens(v: Boolean) = context.dataStore.edit { it[K.assistListens] = v }
    suspend fun setBubble(v: Boolean) = context.dataStore.edit { it[K.bubble] = v }
    suspend fun setNeuralVoice(v: Boolean) = context.dataStore.edit { it[K.neuralVoice] = v }
    suspend fun setNeuralVoiceId(v: String) = context.dataStore.edit { it[K.neuralVoiceId] = v }
    suspend fun setVoiceSpeed(v: Float) = context.dataStore.edit { it[K.voiceSpeed] = v }
}
