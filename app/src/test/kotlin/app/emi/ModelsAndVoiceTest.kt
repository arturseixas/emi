package app.emi

import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.emi.models.ModelCatalog
import app.emi.models.ModelDownloadWorker
import app.emi.models.ModelFile
import app.emi.models.ModelKind
import app.emi.models.ModelSpec
import app.emi.models.Runtime
import app.emi.voice.NeuralSpeaker
import app.emi.voice.VoiceOutput
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowTextToSpeech
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/** Download de modelos em várias partes (a voz neural) e a troca para a voz do Android quando ela falha. */
@RunWith(AndroidJUnit4::class)
class ModelsAndVoiceTest {
    private val app = ApplicationProvider.getApplicationContext<TestApp>()
    private lateinit var g: AppGraph
    private val server = MockWebServer()
    private val files = mutableMapOf<String, ByteArray>()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private var corrupt: String? = null

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun sha256(b: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(b))
    private fun gitSha1(b: ByteArray) = hex(MessageDigest.getInstance("SHA-1").apply { update("blob ${b.size}\u0000".toByteArray()) }.digest(b))

    private val big = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private val small = """{"ae":{"sample_rate":44100}}""".toByteArray()
    private val style = """{"style_ttl":{"dims":[1,1,1],"data":[[[0.5]]]}}""".toByteArray()

    private val spec = ModelSpec(
        "test-voice", ModelKind.VOICE, "Voz de teste", "", "test/voice", "rev1", "test-voice",
        (big.size + small.size + style.size).toLong(), "", Runtime.CPU, "MIT",
        parts = listOf(
            ModelFile("onnx/model.onnx", big.size.toLong(), sha256 = sha256(big)),
            ModelFile("onnx/tts.json", small.size.toLong(), gitSha1 = gitSha1(small)),
            ModelFile("voice_styles/F1.json", style.size.toLong(), gitSha1 = gitSha1(style)),
        ),
    )

    @Before
    fun setUp() {
        g = EmiApp.graphOf(app)
        files["/test/voice/resolve/rev1/onnx/model.onnx"] = big
        files["/test/voice/resolve/rev1/onnx/tts.json"] = small
        files["/test/voice/resolve/rev1/voice_styles/F1.json"] = style
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.url.encodedPath
                var body = files[path] ?: return MockResponse.Builder().code(404).build()
                if (path == corrupt) body = body.copyOf().also { it[0] = (it[0] + 1).toByte() }
                val range = request.headers["Range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toIntOrNull()
                return if (range != null) MockResponse.Builder().code(206).body(Buffer().write(body, range, body.size - range)).build()
                else MockResponse.Builder().code(200).body(Buffer().write(body)).build()
            }
        }
        server.start()
        ModelCatalog.host = server.url("/").toString().trimEnd('/')
        ModelCatalog.testOnly += spec
        g.models.delete(spec)
    }

    @After
    fun tearDown() {
        g.models.delete(spec)
        ModelCatalog.testOnly.clear()
        ModelCatalog.host = "https://huggingface.co"
        server.close()
        ShadowTextToSpeech.reset()
    }

    private fun runWorker(): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<ModelDownloadWorker>(app).setInputData(workDataOf(ModelDownloadWorker.MODEL_ID to spec.id)).build().doWork()
    }

    @Test
    fun `modelo em varias partes baixa tudo, confere cada hash e registra a saida`() {
        assertThat(runWorker()).isEqualTo(ListenableWorker.Result.success())
        assertThat(g.models.isReady(spec)).isTrue()
        assertThat(g.models.fileFor(spec, spec.parts[0]).readBytes()).isEqualTo(big)
        assertThat(File(g.models.fileFor(spec), "voice_styles/F1.json").readText()).isEqualTo(String(style))
        assertThat(g.models.bytesOnDisk(spec)).isEqualTo(spec.sizeBytes)
        val log = g.egress.recent().first()
        assertThat(log.host).isEqualTo("huggingface.co")
        assertThat(log.bytesIn).isEqualTo(spec.sizeBytes)

        // Apagar tira a pasta inteira.
        g.models.delete(spec)
        assertThat(g.models.fileFor(spec).exists()).isFalse()
        assertThat(g.models.isReady(spec)).isFalse()
    }

    @Test
    fun `download parado continua de onde parou`() {
        val dest = g.models.fileFor(spec, spec.parts[0])
        dest.parentFile!!.mkdirs()
        File(dest.path + ".part").writeBytes(big.copyOf(100_000))
        assertThat(g.models.bytesOnDisk(spec)).isEqualTo(100_000)
        assertThat(runWorker()).isEqualTo(ListenableWorker.Result.success())
        val first = requests.first { it.url.encodedPath.endsWith("model.onnx") }
        assertThat(first.headers["Range"]).isEqualTo("bytes=100000-")
        assertThat(dest.readBytes()).isEqualTo(big)
        // De novo: nada a baixar.
        requests.clear()
        assertThat(runWorker()).isEqualTo(ListenableWorker.Result.success())
        assertThat(requests).isEmpty()
    }

    @Test
    fun `arquivo que nao confere e descartado e o modelo nao fica pronto`() {
        corrupt = "/test/voice/resolve/rev1/onnx/tts.json"
        val r = runWorker()
        assertThat(r).isInstanceOf(ListenableWorker.Result.Failure::class.java)
        assertThat(r.outputData.getString(ModelDownloadWorker.ERROR)).contains("tts.json")
        assertThat(g.models.isReady(spec)).isFalse()
        assertThat(File(g.models.fileFor(spec, spec.parts[1]).path + ".part").exists()).isFalse()
        // O arquivo grande, já conferido, fica: a próxima tentativa só baixa o que falta.
        assertThat(g.models.fileFor(spec, spec.parts[0]).length()).isEqualTo(big.size.toLong())
    }

    /** Arquivos com o tamanho certo (esparsos, sem conteúdo) e o marcador: o app acha que a voz está baixada. */
    private fun fakeSupertonicReady() {
        val s = ModelCatalog.byId(NeuralSpeaker.MODEL_ID)!!
        s.parts.forEach { p ->
            val f = g.models.fileFor(s, p)
            f.parentFile!!.mkdirs()
            RandomAccessFile(f, "rw").use { it.setLength(p.sizeBytes) }
        }
        File(g.models.dir, s.file + ".sha256").writeText(s.verifyTag)
        g.models.refresh(s.id)
    }

    private fun waitFor(what: String, timeoutMs: Long = 8_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (cond()) return
            Thread.sleep(10)
        }
        throw AssertionError("Tempo esgotado esperando: $what")
    }

    @Test
    fun `voz natural baixada vira a voz das respostas e, se falhar, a do Android fala no lugar`() {
        val out = g.voiceOut
        assertThat(out.engine.value).isEqualTo(VoiceOutput.Engine.SYSTEM) // sem a voz natural baixada
        fakeSupertonicReady()
        waitFor("voz natural escolhida") { out.engine.value == VoiceOutput.Engine.NEURAL }
        assertThat(out.voiceName).isEqualTo("Supertonic 3 · Feminina 1")
        assertThat(out.status.value).isEqualTo(VoiceOutput.Status.READY)

        ShadowTextToSpeech.addVoice(Voice("pt-br-x-local", Locale("pt", "BR"), Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false, emptySet()))
        out.ensure()
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        // Os arquivos falsos não carregam: a frase passa para a voz do Android e nada se perde.
        assertThat(out.speak("A reunião é às 14:30.")).isTrue()
        waitFor("voz do Android fala a frase") { tts.spokenTextList.contains("A reunião é às 14:30.") }
        assertThat(out.neural.state.value).isEqualTo(NeuralSpeaker.State.FAILED)
        assertThat(out.neural.lastError).isNotNull()
        waitFor("volta para a voz do Android") { out.engine.value == VoiceOutput.Engine.SYSTEM }
        assertThat(out.speak("Outra frase.")).isTrue()
        waitFor("segunda frase") { tts.spokenTextList.contains("Outra frase.") }
        g.models.delete(ModelCatalog.byId(NeuralSpeaker.MODEL_ID)!!)
        out.neural.reset()
    }
}
