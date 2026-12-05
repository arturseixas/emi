package app.emi.core

import app.emi.core.db.exec
import app.emi.core.db.longValue
import app.emi.core.index.ChunkKind
import app.emi.core.index.Discovered
import app.emi.core.index.ImageTiles
import app.emi.core.index.IndexRepository
import app.emi.core.index.NewChunk
import app.emi.core.index.QueryParser
import app.emi.core.index.SearchEngine
import app.emi.core.index.SearchText
import app.emi.core.index.Source
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.emi.core.db.Db
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/** Busca em prints como as pessoas perguntam: valores, contas por apelido e texto que o OCR grudou. */
class PrintSearchTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val now = ZonedDateTime.of(2026, 12, 5, 21, 0, 0, 0, zone)
    private fun at(d: Int) = ZonedDateTime.of(2026, 12, d, 10, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun add(repo: IndexRepository, uri: String, day: Int, text: String) {
        val id = repo.upsertDiscovered(Discovered(Source.SCREENSHOT, uri, "Screenshot_$day.png", "image/png", 10, at(day), at(day))).id
        repo.replaceChunks(id, listOf(NewChunk(ChunkKind.META, "Print de $day/12"), NewChunk(ChunkKind.OCR, text)))
        repo.markIndexed(id)
    }

    private fun find(engine: SearchEngine, q: String) = engine.find(QueryParser.parse(q, now), null).map { it.item.uri }

    @Test
    fun `numeros do texto e do pedido`() {
        assertThat(SearchText.numberTokens("Valor R$ 1.250,00 · Tel (11) 98765-4321 · CPF 123.456.789-00"))
            .containsAtLeast("1250", "11987654321", "987654321", "12345678900")
        assertThat(SearchText.numberTokens("Total US$ 2,499.90")).contains("2499")
        assertThat(SearchText.numberTokens("Sala 3, às 10h")).isEmpty()
        assertThat(SearchText.queryNumbers("pix de 1.250 reais")).containsExactly("1250")
        assertThat(SearchText.queryNumbers("print do pix de R$ 80")).containsExactly("80")
        assertThat(SearchText.queryNumbers("quanto deu o pix de 50")).containsExactly("50")
        assertThat(SearchText.queryNumbers("boleto de 2 mil")).containsExactly("2000")
        assertThat(SearchText.queryNumbers("meus últimos 3 prints de 05/12 às 14:30")).isEmpty()
        assertThat(SearchText.queryNumbers("código 482913")).containsExactly("482913")
        assertThat(QueryParser.parse("pix de 1.250 reais", now).terms).containsExactly("pix", "1250").inOrder()
    }

    @Test
    fun `sinonimos e faixas de OCR`() {
        assertThat(SearchText.expand(QueryParser.stem("luz"))).containsAtLeast("luz", "enel", "energi")
        assertThat(SearchText.expand(QueryParser.stem("boleto"))).contains("linha digitavel")
        assertThat(SearchText.expand("cachorr")).containsExactly("cachorr")
        val joined = SearchText.joinOcrTiles(listOf("Banco X\nPix enviado\nValor R$ 50,00", "Pix enviado\nValor R$ 50,00\nPara Ana", "Para Ana\nObrigado"))
        assertThat(joined).isEqualTo("Banco X\nPix enviado\nValor R$ 50,00\nPara Ana\nObrigado")
    }

    @Test
    fun `OCR le print normal inteiro e print longo em faixas`() {
        // Print do Pixel 10 Pro: resolução cheia, uma faixa.
        val normal = ImageTiles.plan(1280, 2856)
        assertThat(normal.bands).containsExactly(ImageTiles.Band(0, 2856))
        assertThat(normal.scale).isEqualTo(1f)
        // Foto de 50 MP: reduzida para ~6 MP, decodificada com amostragem.
        val photo = ImageTiles.plan(8160, 6144)
        assertThat(photo.bands).hasSize(1)
        assertThat(8160 * photo.scale * 6144 * photo.scale).isAtMost(6_000_001f)
        assertThat(photo.sampleSize).isEqualTo(2)
        // Print de rolagem: faixas com sobreposição cobrindo tudo, sem retalho no fim.
        val long = ImageTiles.plan(1280, 12000)
        assertThat(long.tiled).isTrue()
        assertThat(long.truncated).isFalse()
        assertThat(long.bands.first().top).isEqualTo(0)
        assertThat(long.bands.last().bottom).isEqualTo(12000)
        long.bands.zipWithNext().forEach { (a, b) -> assertThat(a.bottom - b.top).isEqualTo(ImageTiles.OVERLAP) }
        assertThat(long.bands.dropLast(1).all { it.bottom - it.top == ImageTiles.TILE_HEIGHT }).isTrue()
        // Muito longo: para em 20 faixas e avisa.
        val huge = ImageTiles.plan(1080, 100_000)
        assertThat(huge.bands).hasSize(ImageTiles.MAX_TILES)
        assertThat(huge.truncated).isTrue()
        // Largo demais (1440 px de largura no máximo por faixa).
        assertThat(ImageTiles.plan(2160, 9000).scale).isEqualTo(1440f / 2160)
    }

    @Test
    fun `valor escrito de outro jeito, conta pelo apelido e palavras grudadas`() {
        val (db, _) = TestDb.open(true)
        val repo = IndexRepository(db)
        add(repo, "content://media/pix80", 1, "Pix enviado Valor R$ 80,00 para João Lima")
        add(repo, "content://media/pix1250", 2, "Comprovante de transferência Pix Valor R$ 1.250,00 Maria")
        add(repo, "content://media/enel", 3, "ENEL Distribuição São Paulo Fatura de energia elétrica Vencimento 10/12 Total a pagar R$ 187,40")
        add(repo, "content://media/ifood", 4, "Seupedidofoientregue! Avalie o restaurante")
        add(repo, "content://media/zap", 5, "Ana: me liga no (11) 98765-4321 depois")
        val engine = SearchEngine(db, repo)

        assertWithMessage("1250 sem ponto").that(find(engine, "print do pix de 1250 reais")).containsExactly("content://media/pix1250")
        assertWithMessage("1.250 com ponto").that(find(engine, "pix de R$ 1.250")).containsExactly("content://media/pix1250")
        assertWithMessage("80 não acha 800").that(find(engine, "pix de 80 reais").first()).isEqualTo("content://media/pix80")
        assertWithMessage("conta de luz acha a fatura da Enel").that(find(engine, "print da conta de luz").first()).isEqualTo("content://media/enel")
        assertWithMessage("palavras grudadas").that(find(engine, "print do pedido entregue").first()).isEqualTo("content://media/ifood")
        assertWithMessage("telefone sem DDD").that(find(engine, "print com o número 98765-4321").first()).isEqualTo("content://media/zap")
        // Valor que não existe: o que vier é só parecido, e o agente avisa que nenhum print tem 999.
        val none = engine.find(QueryParser.parse("pix de 999 reais", now), null)
        assertWithMessage("valor que não existe").that(none.none { it.exact }).isTrue()
        assertThat(engine.find(QueryParser.parse("pix de 80 reais", now), null).first().exact).isTrue()
        db.close()
    }

    @Test
    fun `banco antigo ganha trigramas e numeros ao abrir`() {
        val (db, dir) = TestDb.open(false)
        val repo = IndexRepository(db)
        add(repo, "content://media/old", 1, "Comprovante Valor R$ 2.300,00 Seupedidofoientregue")
        // Volta o banco para o formato v1: sem trigramas e com o texto cru no índice de palavras.
        db.write { c ->
            c.exec("DROP TABLE chunks_tri")
            val id = c.longValue("SELECT id FROM chunks WHERE kind='ocr'")
            c.exec("DELETE FROM chunks_fts WHERE rowid=?", id)
            c.exec("INSERT INTO chunks_fts(rowid, text, title) VALUES(?,?,?)", id, "Comprovante Valor R$ 2.300,00 Seupedidofoientregue", "Screenshot_1.png")
            c.exec("PRAGMA user_version = 1")
        }
        db.close()
        val reopened = Db(BundledSQLiteDriver(), File(dir, "emi.db").absolutePath, vectorsEnabled = false)
        val engine = SearchEngine(reopened, IndexRepository(reopened))
        assertThat(reopened.read { it.longValue("PRAGMA user_version") }).isEqualTo(3)
        assertThat(find(engine, "comprovante de 2300 reais")).containsExactly("content://media/old")
        assertThat(find(engine, "print do pedido entregue")).containsExactly("content://media/old")
        reopened.close()
    }
}
