package app.emi.websearch

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException

class DuckDuckGoClientTest {

    private fun fixture(name: String) = javaClass.getResource("/ddg/$name")!!.readText()

    private class FakeHttp(val handler: (HttpRequest) -> HttpResponse) : HttpFetcher {
        val requests = mutableListOf<HttpRequest>()
        override suspend fun fetch(request: HttpRequest): HttpResponse {
            requests += request
            return handler(request)
        }
    }

    private fun noWaitLimiter(max: Int = 30) = RateLimiter(minIntervalMillis = 0, maxPerWindow = max, sleeper = {})

    @Test
    fun `busca usa html via POST e guarda no cache`() = runTest {
        val http = FakeHttp { HttpResponse(200, fixture("html_results_pao_de_queijo.html"), it.url, "text/html") }
        val cache = InMemorySearchCache()
        val client = DuckDuckGoClient(http, cache, noWaitLimiter())

        val first = client.search("Receita de  pão de queijo")
        assertThat(first).isInstanceOf(SearchOutcome.Success::class.java)
        first as SearchOutcome.Success
        assertThat(first.fromCache).isFalse()
        assertThat(first.results.size).isAtMost(8)
        assertThat(http.requests.single().method).isEqualTo("POST")
        assertThat(http.requests.single().form["q"]).isEqualTo("Receita de  pão de queijo")
        assertThat(http.requests.single().url).isEqualTo(DdgEndpoint.HTML.baseUrl)

        val second = client.search("receita de pão de queijo")
        assertThat((second as SearchOutcome.Success).fromCache).isTrue()
        assertThat(http.requests).hasSize(1)
    }

    @Test
    fun `captcha devolve Blocked sem tentar o lite nem repetir`() = runTest {
        val http = FakeHttp { HttpResponse(202, fixture("html_anomaly_challenge.html"), it.url, "text/html") }
        val client = DuckDuckGoClient(http, InMemorySearchCache(), noWaitLimiter())
        val outcome = client.search("kotlin coroutines")
        assertThat(outcome).isInstanceOf(SearchOutcome.Blocked::class.java)
        assertThat(outcome.browserUrl).isEqualTo("https://duckduckgo.com/?q=kotlin+coroutines")
        assertThat(http.requests).hasSize(1)
    }

    @Test
    fun `falha de rede no html tenta o lite`() = runTest {
        val http = FakeHttp {
            if (it.url == DdgEndpoint.HTML.baseUrl) throw IOException("reset")
            HttpResponse(200, fixture("lite_results_pao_de_queijo.html"), it.url, "text/html")
        }
        val outcome = DuckDuckGoClient(http, InMemorySearchCache(), noWaitLimiter()).search("pão de queijo")
        assertThat(outcome).isInstanceOf(SearchOutcome.Success::class.java)
        assertThat((outcome as SearchOutcome.Success).endpoint).isEqualTo(DdgEndpoint.LITE)
    }

    @Test
    fun `limite por janela recusa sem fazer requisicao`() = runTest {
        val http = FakeHttp { HttpResponse(200, fixture("html_results_pao_de_queijo.html"), it.url, "text/html") }
        val client = DuckDuckGoClient(http, InMemorySearchCache(), noWaitLimiter(max = 2))
        client.search("a")
        client.search("b")
        val third = client.search("c")
        assertThat(third).isInstanceOf(SearchOutcome.RateLimited::class.java)
        assertThat(http.requests).hasSize(2)
    }

    @Test
    fun `leitor de pagina extrai texto e respeita cache`() = runTest {
        val html = """
            <html><head><title>Guia do pão</title><script>var x=1;</script></head>
            <body><nav><a href="/">Início</a></nav>
            <article><h1>Pão de queijo</h1><p>Misture o polvilho com leite morno.</p>
            <ul><li>Polvilho azedo</li><li>Queijo meia cura</li></ul></article>
            <footer>Copyright</footer></body></html>
        """.trimIndent()
        val http = FakeHttp { HttpResponse(200, html, it.url, "text/html; charset=utf-8") }
        val reader = WebPageReader(http, InMemorySearchCache())
        val out = reader.read("https://exemplo.com/pao")
        assertThat(out).isInstanceOf(WebPageReader.Outcome.Ok::class.java)
        val page = (out as WebPageReader.Outcome.Ok).page
        assertThat(page.title).isEqualTo("Guia do pão")
        assertThat(page.text).contains("## Pão de queijo")
        assertThat(page.text).contains("- Polvilho azedo")
        assertThat(page.text).doesNotContain("Copyright")
        assertThat(page.text).doesNotContain("var x")
        assertThat(page.text).doesNotContain("Início")
        assertThat((reader.read("https://exemplo.com/pao") as WebPageReader.Outcome.Ok).fromCache).isTrue()
        assertThat(http.requests).hasSize(1)
    }

    @Test
    fun `pagina com desafio cloudflare vira Blocked`() = runTest {
        val http = FakeHttp { HttpResponse(403, "<html><title>Just a moment...</title><div id='cf-challenge'></div></html>", it.url, "text/html") }
        val out = WebPageReader(http, InMemorySearchCache()).read("https://exemplo.com/x")
        assertThat(out).isInstanceOf(WebPageReader.Outcome.Blocked::class.java)
    }
}
