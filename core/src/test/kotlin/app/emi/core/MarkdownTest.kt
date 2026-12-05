package app.emi.core

import app.emi.core.agent.PromptBuilder
import app.emi.core.text.Markdown
import app.emi.core.text.Markdown.Block
import app.emi.core.text.Markdown.Inline
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MarkdownTest {

    @Test
    fun `lista com negrito e citacoes invalidas como o Gemma escreve`() {
        val text = """
            Olá! Eu sou a Emi. Posso ajudar com:

            *   **Pesquisar informações** na internet [2].
            *   **Organizar arquivos** (criar, ler) [5].
            1. primeiro
            2. segundo

            O que você gostaria de fazer primeiro?
        """.trimIndent()
        val blocks = Markdown.parse(text, validCitations = emptySet())
        assertThat(blocks[0]).isInstanceOf(Block.Paragraph::class.java)
        val item = blocks[1] as Block.ListItem
        assertThat(item.ordered).isFalse()
        assertThat(item.inlines.first()).isEqualTo(Inline.Bold(listOf(Inline.Text("Pesquisar informações"))))
        // Sem fonte 2 nesta resposta: a citação some (e o espaço antes dela também).
        assertThat(Markdown.plain(item.inlines)).isEqualTo("Pesquisar informações na internet.")
        assertThat((blocks[3] as Block.ListItem).let { it.ordered to it.marker }).isEqualTo(true to "1.")
        assertThat(blocks.last()).isInstanceOf(Block.Paragraph::class.java)
    }

    @Test
    fun `citacoes validas viram fonte, links e codigo nao sao interpretados por dentro`() {
        val inl = Markdown.inline("O aluguel é **R$ 2.300** [1][3], veja [o site](https://ex.com/a_b) e `x*y*z` em https://ex.org/p.", setOf(1))
        assertThat(inl).contains(Inline.Citation(1))
        assertThat(inl).doesNotContain(Inline.Citation(3))
        assertThat(inl).contains(Inline.Link(listOf(Inline.Text("o site")), "https://ex.com/a_b"))
        assertThat(inl).contains(Inline.Code("x*y*z"))
        assertThat(inl).contains(Inline.Link(listOf(Inline.Text("https://ex.org/p")), "https://ex.org/p"))
        assertThat(Markdown.plain(inl)).isEqualTo("O aluguel é R$ 2.300 [1], veja o site e x*y*z em https://ex.org/p.")
    }

    @Test
    fun `titulos, codigo, tabela, citacao e italico sem pegar nomes_com_sublinhado`() {
        val text = """
            ## Resumo
            > nota importante
            ```kotlin
            val a = 1 * 2
            ```
            | Item | Valor |
            |---|---:|
            | Luz | R$ 120 |
            ---
            arquivo_final_v2.pdf é *ótimo* e _bom_ e ~~velho~~
        """.trimIndent()
        val b = Markdown.parse(text)
        assertThat(b[0]).isEqualTo(Block.Heading(2, listOf(Inline.Text("Resumo"))))
        assertThat(b[1]).isEqualTo(Block.Quote(listOf(Inline.Text("nota importante"))))
        assertThat(b[2]).isEqualTo(Block.Code("kotlin", "val a = 1 * 2"))
        val t = b[3] as Block.Table
        assertThat(t.header.map { Markdown.plain(it) }).containsExactly("Item", "Valor").inOrder()
        assertThat(t.rows.single().map { Markdown.plain(it) }).containsExactly("Luz", "R$ 120").inOrder()
        assertThat(b[4]).isEqualTo(Block.Rule)
        val p = (b[5] as Block.Paragraph).inlines
        assertThat(p.first()).isEqualTo(Inline.Text("arquivo_final_v2.pdf é "))
        assertThat(p).contains(Inline.Italic(listOf(Inline.Text("ótimo"))))
        assertThat(p).contains(Inline.Italic(listOf(Inline.Text("bom"))))
        assertThat(p).contains(Inline.Strike(listOf(Inline.Text("velho"))))
    }

    @Test
    fun `texto ainda chegando nao quebra (negrito e codigo abertos)`() {
        val b = Markdown.parse("Começo **parcial\n```py\nprint(1)")
        assertThat(Markdown.plain((b[0] as Block.Paragraph).inlines)).isEqualTo("Começo **parcial")
        assertThat(b[1]).isEqualTo(Block.Code("py", "print(1)"))
    }

    @Test
    fun `limpeza de citacoes que nao existem`() {
        assertThat(PromptBuilder.cleanCitations("Posso pesquisar [2]. Organizar arquivos [5].", emptySet()))
            .isEqualTo("Posso pesquisar. Organizar arquivos.")
        assertThat(PromptBuilder.cleanCitations("Valor R$ 50 [1] e [2][7]; link [3](https://a.b)", setOf(1, 2)))
            .isEqualTo("Valor R$ 50 [1] e [2]; link [3](https://a.b)")
    }
}
