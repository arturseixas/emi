package app.emi.websearch

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test

class RateLimiterAndCacheTest {

    @Test
    fun `espera o intervalo minimo entre buscas`() = runTest {
        var now = 0L
        val sleeps = mutableListOf<Long>()
        val limiter = RateLimiter(minIntervalMillis = 4000, clock = { now }, sleeper = { sleeps += it; now += it })
        assertThat(limiter.acquire()).isEqualTo(RateLimiter.Decision.Allowed(0))
        now += 1000
        assertThat(limiter.acquire()).isEqualTo(RateLimiter.Decision.Allowed(3000))
        assertThat(sleeps).containsExactly(3000L)
    }

    @Test
    fun `teto por janela libera depois que a janela passa`() = runTest {
        var now = 0L
        val limiter = RateLimiter(minIntervalMillis = 0, maxPerWindow = 2, windowMillis = 10_000, clock = { now }, sleeper = {})
        limiter.acquire(); limiter.acquire()
        val denied = limiter.acquire()
        assertThat(denied).isInstanceOf(RateLimiter.Decision.Denied::class.java)
        assertThat((denied as RateLimiter.Decision.Denied).retryAfterMillis).isEqualTo(10_000)
        now = 10_001
        assertThat(limiter.acquire()).isInstanceOf(RateLimiter.Decision.Allowed::class.java)
    }

    @Test
    fun `cache expira pelo ttl`() {
        var now = 0L
        val cache = InMemorySearchCache(ttlMillis = 100, clock = { now })
        val r = listOf(SearchResult(1, "t", "https://a.com", "s", "a.com"))
        cache.putResults("k", r)
        assertThat(cache.getResults("k")).isEqualTo(r)
        now = 150
        assertThat(cache.getResults("k")).isNull()
    }

    @Test
    fun `chave do cache normaliza espacos e caixa`() {
        assertThat(cacheKey("  Pão   de Queijo ", "br-pt")).isEqualTo(cacheKey("pão de queijo", "br-pt"))
    }

    @Test
    fun `okhttp fetcher registra a saida de rede`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html>ok</html>").setHeader("Content-Type", "text/html; charset=utf-8"))
        server.start()
        val events = mutableListOf<String>()
        val fetcher = OkHttpFetcher({ host, method, purpose, out, inBytes, status, _ ->
            events += "$host|$method|$purpose|$status|${out > 0}|$inBytes"
        })
        val resp = fetcher.fetch(HttpRequest(server.url("/html/").toString(), "POST", mapOf("q" to "teste"), purpose = "Busca"))
        assertThat(resp.body).isEqualTo("<html>ok</html>")
        val recorded = server.takeRequest()
        assertThat(recorded.body.readUtf8()).isEqualTo("q=teste")
        assertThat(recorded.getHeader("Cookie")).isNull()
        assertThat(events.single()).isEqualTo("${server.hostName}|POST|Busca|200|true|15")
        server.shutdown()
    }
}
