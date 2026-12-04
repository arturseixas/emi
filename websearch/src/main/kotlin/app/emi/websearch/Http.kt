package app.emi.websearch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

data class HttpRequest(
    val url: String,
    val method: String = "GET",
    val form: Map<String, String> = emptyMap(),
    /** Por que o app está indo à internet (fica no registro de rede). */
    val purpose: String,
)

data class HttpResponse(
    val status: Int,
    val body: String,
    val finalUrl: String,
    val contentType: String?,
)

/** Abstração de rede (facilita testes). */
fun interface HttpFetcher {
    @Throws(IOException::class)
    suspend fun fetch(request: HttpRequest): HttpResponse
}

/** Registro do que saiu do aparelho. Implementado pelo app (tabela `egress_log`). */
fun interface EgressListener {
    fun onEgress(host: String, method: String, purpose: String, bytesOut: Long, bytesIn: Long, status: Int, detail: String)
}

/**
 * Implementação OkHttp. Envia somente o necessário: sem cookies persistentes, sem
 * cabeçalhos de identificação além de um User-Agent de navegador móvel genérico.
 */
class OkHttpFetcher(
    private val egress: EgressListener,
    private val maxBodyBytes: Long = 3L * 1024 * 1024,
    client: OkHttpClient? = null,
) : HttpFetcher {

    private val client = client ?: OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    override suspend fun fetch(request: HttpRequest): HttpResponse = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(request.url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.6")
        var bytesOut = request.url.length.toLong()
        if (request.method == "POST") {
            val form = FormBody.Builder().apply { request.form.forEach { (k, v) -> add(k, v) } }.build()
            bytesOut += form.contentLength()
            builder.post(form)
        }
        val host = runCatching { java.net.URI(request.url).host }.getOrNull().orEmpty()
        try {
            client.newCall(builder.build()).execute().use { resp ->
                val source = resp.body.source()
                source.request(maxBodyBytes)
                val bytes = source.buffer.let { buf -> buf.readByteArray(minOf(buf.size, maxBodyBytes)) }
                val charset = resp.body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                egress.onEgress(host, request.method, request.purpose, bytesOut, bytes.size.toLong(), resp.code, request.url.take(300))
                HttpResponse(resp.code, String(bytes, charset), resp.request.url.toString(), resp.header("Content-Type"))
            }
        } catch (e: IOException) {
            egress.onEgress(host, request.method, request.purpose, bytesOut, 0, -1, "falhou: ${e.message}")
            throw e
        }
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 16; Pixel 10 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36"
    }
}
