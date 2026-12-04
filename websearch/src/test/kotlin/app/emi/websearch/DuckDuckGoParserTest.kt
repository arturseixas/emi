package app.emi.websearch

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DuckDuckGoParserTest {

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResource("/ddg/$name")) { "fixture $name" }.readText()

    @Test
    fun `html - extrai resultados organicos e ignora anuncios`() {
        val page = DuckDuckGoParser.parse(fixture("html_results_pao_de_queijo.html"), DdgEndpoint.HTML)
        assertThat(page).isInstanceOf(DdgPage.Results::class.java)
        page as DdgPage.Results
        assertThat(page.results.size).isAtLeast(8)
        val first = page.results.first()
        assertThat(first.title).isEqualTo("Pão de queijo - TudoGostoso")
        assertThat(first.url).isEqualTo("https://www.tudogostoso.com.br/receita/1443-pao-de-queijo.html")
        assertThat(first.snippet).startsWith("Um receita de pão de queijo na hora do lanche")
        assertThat(first.snippet).doesNotContain("<b>")
        assertThat(first.host).isEqualTo("tudogostoso.com.br")
        // Nenhum link de anúncio / redirecionamento de anúncio.
        assertThat(page.results.none { it.url.contains("y.js") || it.url.contains("aclick") }).isTrue()
        assertThat(page.results.map { it.position }).isEqualTo((1..page.results.size).toList())
        assertThat(page.hasNextPage).isTrue()
    }

    @Test
    fun `lite - extrai resultados organicos e ignora patrocinados`() {
        val page = DuckDuckGoParser.parse(fixture("lite_results_pao_de_queijo.html"), DdgEndpoint.LITE)
        assertThat(page).isInstanceOf(DdgPage.Results::class.java)
        page as DdgPage.Results
        assertThat(page.results.size).isAtLeast(8)
        val first = page.results.first()
        assertThat(first.title).isEqualTo("Pão de queijo - TudoGostoso")
        assertThat(first.url).isEqualTo("https://www.tudogostoso.com.br/receita/1443-pao-de-queijo.html")
        assertThat(first.snippet).contains("pão de queijo delicioso e fácil")
        assertThat(first.displayUrl).isEqualTo("www.tudogostoso.com.br/receita/1443-pao-de-queijo.html")
        assertThat(page.results.none { it.title.contains("more info") || it.url.contains("duckduckgo.com") }).isTrue()
        assertThat(page.hasNextPage).isTrue()
    }

    @Test
    fun `html e lite trazem os mesmos primeiros links`() {
        val html = DuckDuckGoParser.parse(fixture("html_results_pao_de_queijo.html"), DdgEndpoint.HTML) as DdgPage.Results
        val lite = DuckDuckGoParser.parse(fixture("lite_results_pao_de_queijo.html"), DdgEndpoint.LITE) as DdgPage.Results
        assertThat(lite.results.take(3).map { it.url }).isEqualTo(html.results.take(3).map { it.url })
    }

    @Test
    fun `detecta desafio anomaly do html como bloqueio`() {
        val page = DuckDuckGoParser.parse(fixture("html_anomaly_challenge.html"), DdgEndpoint.HTML, httpStatus = 202)
        assertThat(page).isInstanceOf(DdgPage.Blocked::class.java)
        assertThat((page as DdgPage.Blocked).reason).contains("CAPTCHA")
    }

    @Test
    fun `detecta desafio anomaly do lite como bloqueio`() {
        val page = DuckDuckGoParser.parse(fixture("lite_anomaly_challenge.html"), DdgEndpoint.LITE, httpStatus = 202)
        assertThat(page).isInstanceOf(DdgPage.Blocked::class.java)
    }

    @Test
    fun `http 403 e 429 sao bloqueio`() {
        assertThat(DuckDuckGoParser.parse("<html></html>", DdgEndpoint.HTML, 403)).isInstanceOf(DdgPage.Blocked::class.java)
        assertThat(DuckDuckGoParser.parse("<html></html>", DdgEndpoint.LITE, 429)).isInstanceOf(DdgPage.Blocked::class.java)
    }

    @Test
    fun `html sem estrutura conhecida nao vira resultado`() {
        val page = DuckDuckGoParser.parse("<html><body><p>oi</p></body></html>", DdgEndpoint.HTML)
        assertThat(page).isInstanceOf(DdgPage.Unrecognized::class.java)
    }

    @Test
    fun `resolve link de redirecionamento uddg`() {
        val raw = "//duckduckgo.com/l/?uddg=https%3A%2F%2Fexemplo.com.br%2Fa%3Fb%3D1&rut=abc"
        assertThat(DuckDuckGoParser.resolveUrl(raw)).isEqualTo("https://exemplo.com.br/a?b=1")
    }

    @Test
    fun `rejeita esquemas perigosos`() {
        assertThat(DuckDuckGoParser.resolveUrl("javascript:alert(1)")).isNull()
        assertThat(DuckDuckGoParser.resolveUrl("file:///etc/passwd")).isNull()
        assertThat(DuckDuckGoParser.resolveUrl("intent://x#Intent;end")).isNull()
    }
}
