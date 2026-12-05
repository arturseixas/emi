package app.emi.core

import app.emi.core.agent.PromptBuilder
import app.emi.core.agent.ToolCatalog
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.ZonedDateTime

/**
 * Os modelos NPU do Tensor G5 têm contexto fixo (~4096 tokens). Instruções + ferramentas precisam
 * deixar espaço para histórico, fontes e resposta: este teste impede que cresçam sem querer.
 */
class PrefaceSizeTest {
    private fun size(web: Boolean, email: Boolean): Int {
        val sys = PromptBuilder.systemInstruction(ZonedDateTime.now(), "Fulano", web, email)
        val tools = ToolCatalog.available(web, email, true).joinToString("\n") { it.openApiJson() }
        return sys.length + tools.length
    }

    @Test
    fun `instrucoes e ferramentas cabem no contexto do NPU`() {
        assertThat(size(web = false, email = false)).isLessThan(6_200)
        assertThat(size(web = true, email = true)).isLessThan(7_400)
    }
}
