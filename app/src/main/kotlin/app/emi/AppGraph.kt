package app.emi

import android.content.Context
import app.emi.core.db.ChatRepo
import app.emi.core.db.Db
import app.emi.core.db.EgressLog
import app.emi.core.db.FoldersRepo
import app.emi.core.db.KvStore
import app.emi.core.db.NotesRepo
import app.emi.core.db.ReminderRepo
import app.emi.core.db.WebCacheRepo
import app.emi.core.index.IndexRepository
import app.emi.core.index.SearchEngine
import app.emi.core.whatsapp.WhatsAppRepo
import app.emi.actions.Actions
import app.emi.agent.Agent
import app.emi.audio.Transcriber
import app.emi.data.AppDb
import app.emi.files.FileStore
import app.emi.index.IndexScheduler
import app.emi.index.Indexer
import app.emi.index.PdfExtractor
import app.emi.mail.MailService
import app.emi.data.SecretStore
import app.emi.data.Settings
import app.emi.llm.EmbeddingService
import app.emi.llm.LlmService
import app.emi.models.ModelManager
import app.emi.websearch.DuckDuckGoClient
import app.emi.websearch.OkHttpFetcher
import app.emi.websearch.PageTextExtractor
import app.emi.websearch.RateLimiter
import app.emi.websearch.WebPageReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Dependências do app (sem framework de injeção: poucas peças, criadas sob demanda). */
class AppGraph(val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = Settings(context)
    val secrets = SecretStore(context)

    val db: Db by lazy { AppDb.open(context) }
    val kv by lazy { KvStore(db) }
    val egress by lazy { EgressLog(db) }
    val webCache by lazy { WebCacheRepo(db) }
    val notes by lazy { NotesRepo(db) }
    val chats by lazy { ChatRepo(db) }
    val memory by lazy { app.emi.core.db.MemoryRepo(db) }
    val folders by lazy { FoldersRepo(db) }
    val reminders by lazy { ReminderRepo(db) }
    val whatsapp by lazy { WhatsAppRepo(db) }
    val index by lazy { IndexRepository(db) }
    val search by lazy { SearchEngine(db, index) }

    val http by lazy { OkHttpFetcher(egress) }
    val rateLimiter by lazy { RateLimiter() }
    val ddg by lazy { DuckDuckGoClient(http, webCache, rateLimiter, region = settings.blocking().searchRegion) }
    val pages by lazy { WebPageReader(http, webCache, PageTextExtractor()) }

    val models by lazy { ModelManager(context) }
    val llm by lazy { LlmService(context, models, settings) }
    val embedder by lazy { EmbeddingService(context, models, settings) }
    val transcriber by lazy { Transcriber(context, models, settings) }
    val indexer by lazy { Indexer(context, this) }
    val pdf by lazy { PdfExtractor(context, indexer.ocr) }
    val files by lazy { FileStore(context, { indexer }, { pdf }) }
    val mail by lazy { MailService(settings, secrets, egress) }
    val actions by lazy { Actions(context) }
    val device by lazy { app.emi.device.DeviceControl(context, actions) }
    val voiceOut by lazy { app.emi.voice.VoiceOutput(context, models, settings, scope) }
    val agent by lazy { Agent(context, this).also { it.load() } }
    val assist by lazy { app.emi.agent.Assist(this) }

    fun onStart() {
        IndexScheduler.ensurePeriodic(context)
        if (!app.emi.whatsapp.WaNotificationListener.connected) app.emi.whatsapp.WaBridge.rebind(context)
        // Bolha ligada: volta a aparecer quando o app abre (o usuário pode tê-la arrastado para fora).
        scope.launch {
            val st = settings.current()
            if (st.readNewScreenshots) IndexScheduler.watchScreenshots(context)
            if (st.bubble && !app.emi.quick.QuickAccess.bubbleShowing(context)) runCatching { app.emi.quick.QuickAccess.showBubble(context) }
        }
    }
}
