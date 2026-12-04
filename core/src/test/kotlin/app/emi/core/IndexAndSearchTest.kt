package app.emi.core

import app.emi.core.db.longValue
import app.emi.core.db.queryOne
import app.emi.core.index.ChunkKind
import app.emi.core.index.Discovered
import app.emi.core.index.EmbedInput
import app.emi.core.index.EmbedTask
import app.emi.core.index.IndexRepository
import app.emi.core.index.ItemStatus
import app.emi.core.index.NewChunk
import app.emi.core.index.SearchEngine
import app.emi.core.index.Source
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

class IndexAndSearchTest {

    private val emb = HashingTestEmbedder()

    private fun seed(repo: IndexRepository) = runBlocking {
        val docs = listOf(
            Triple(Discovered(Source.SCREENSHOT, "content://media/1", "Screenshot_pix.png", "image/png", 100, 1000, 1000), "Comprovante Pix enviado para Maria Silva valor R$ 150,00 banco", "comprovante pix banco transferência"),
            Triple(Discovered(Source.PHOTO, "content://media/2", "IMG_praia.jpg", "image/jpeg", 200, 2000, 2000), "", "praia mar areia pôr do sol cachorro correndo"),
            Triple(Discovered(Source.PDF, "content://doc/3", "contrato_aluguel.pdf", "application/pdf", 300, 3000, 3000), "Contrato de locação residencial. O aluguel mensal é de R$ 2.300 com vencimento no dia 10.", null),
            Triple(Discovered(Source.AUDIO, "content://media/4", "reuniao.m4a", "audio/mp4", 400, 4000, 4000), "Na reunião decidimos lançar o aplicativo em março e contratar dois designers.", null),
        )
        for ((d, text, imageScene) in docs) {
            val id = repo.upsertDiscovered(d).id
            val kind = when (d.source) { Source.AUDIO -> ChunkKind.TRANSCRIPT; Source.SCREENSHOT, Source.PHOTO -> ChunkKind.OCR; else -> ChunkKind.TEXT }
            repo.replaceChunks(id, if (text.isBlank()) emptyList() else listOf(NewChunk(kind, text, page = if (d.source == Source.PDF) 1 else null)))
            if (imageScene != null) repo.setImageEmbedding(id, d.source, emb.embedImage(imageScene.toByteArray()))
            repo.markIndexed(id)
        }
        val pending = repo.chunksNeedingEmbedding(100)
        val vecs = emb.embedTexts(pending.map { EmbedInput(it.text, it.title) }, EmbedTask.DOCUMENT)
        repo.setChunkEmbeddings(pending.zip(vecs))
    }

    private fun runSearchSuite(vectors: Boolean) = runBlocking {
        val (db, _) = TestDb.open(vectors)
        val repo = IndexRepository(db)
        seed(repo)
        val engine = SearchEngine(db, repo)

        // Busca por conteúdo visual (vetor de imagem) encontra a foto sem texto.
        val praia = engine.search("cachorro na praia", emb.vec("cachorro na praia"), setOf(Source.PHOTO, Source.SCREENSHOT))
        assertThat(praia.first().item.title).isEqualTo("IMG_praia.jpg")
        assertThat(praia.first().via).contains(SearchEngine.Via.IMAGE_VECTOR)

        // Palavra-chave + vetor encontram o print do Pix, com trecho do OCR.
        val pix = engine.search("comprovante do pix da Maria", emb.vec("comprovante do pix da Maria"))
        assertThat(pix.first().item.title).isEqualTo("Screenshot_pix.png")
        assertThat(pix.first().via).contains(SearchEngine.Via.KEYWORD)
        assertThat(pix.first().snippet).contains("Maria Silva")

        // Busca sem acento acha texto com acento (FTS5 remove_diacritics).
        val loc = engine.search("locacao", null)
        assertThat(loc.single().item.title).isEqualTo("contrato_aluguel.pdf")
        assertThat(loc.single().chunk?.page).isEqualTo(1)

        // Filtro por fonte.
        val onlyAudio = engine.search("aplicativo março designers", emb.vec("aplicativo março designers"), setOf(Source.AUDIO))
        assertThat(onlyAudio.map { it.item.source }.toSet()).containsExactly(Source.AUDIO)

        db.close()
    }

    @Test fun `busca hibrida com sqlite-vec`() = runSearchSuite(vectors = true)

    @Test fun `busca hibrida no modo sem extensao (varredura)`() = runSearchSuite(vectors = false)

    @Test
    fun `sqlite-vec carregou e fts5 existe`() {
        val (db, _) = TestDb.open(true)
        val version = db.read { c -> c.queryOne("SELECT vec_version()") { it.getText(0) } }
        assertThat(version).isEqualTo("v0.1.9")
        val fts = db.read { c -> c.longValue("SELECT COUNT(*) FROM sqlite_master WHERE name='chunks_fts'") }
        assertThat(fts).isEqualTo(1)
        db.close()
    }

    @Test
    fun `item alterado volta para a fila e perde trechos antigos`() = runBlocking {
        val (db, _) = TestDb.open(true)
        val repo = IndexRepository(db)
        val d = Discovered(Source.DOCUMENT, "content://x/1", "a.txt", "text/plain", 10, 1, 1)
        val id = repo.upsertDiscovered(d).id
        repo.replaceChunks(id, listOf(NewChunk(ChunkKind.TEXT, "texto antigo sobre bananas")))
        repo.setChunkEmbeddings(repo.chunksNeedingEmbedding(10).map { it to emb.vec(it.text) })
        repo.markIndexed(id)
        assertThat(repo.upsertDiscovered(d).needsIndexing).isFalse()

        val changed = repo.upsertDiscovered(d.copy(modifiedAt = 2, sizeBytes = 11))
        assertThat(changed.needsIndexing).isTrue()
        assertThat(repo.get(id)!!.status).isEqualTo(ItemStatus.PENDING)
        assertThat(repo.chunks(id)).isEmpty()
        assertThat(SearchEngine(db, repo).search("bananas", emb.vec("bananas"))).isEmpty()
        val vecRows = db.read { c -> c.longValue("SELECT COUNT(*) FROM vec_chunks") }
        assertThat(vecRows).isEqualTo(0)
        db.close()
    }

    @Test
    fun `remove do indice o que foi apagado do aparelho`() {
        val (db, _) = TestDb.open(true)
        val repo = IndexRepository(db)
        repo.upsertDiscovered(Discovered(Source.PHOTO, "content://m/1", "1.jpg", "image/jpeg", 1, 1, 1))
        repo.upsertDiscovered(Discovered(Source.PHOTO, "content://m/2", "2.jpg", "image/jpeg", 1, 1, 1))
        assertThat(repo.removeMissing(Source.PHOTO, setOf("content://m/2"))).isEqualTo(1)
        assertThat(repo.getByUri("content://m/1")).isNull()
        assertThat(repo.stats().first { it.source == Source.PHOTO }.total).isEqualTo(1)
        db.close()
    }

    @Test
    fun `mudanca de dimensao do embedding recria tabelas e marca para re-embutir`() = runBlocking {
        val (db, dir) = TestDb.open(true, dim = 768)
        val repo = IndexRepository(db)
        val id = repo.upsertDiscovered(Discovered(Source.NOTE, "emi://note/1", "n", null, 1, 1, 1)).id
        repo.replaceChunks(id, listOf(NewChunk(ChunkKind.TEXT, "abc")))
        repo.setChunkEmbeddings(repo.chunksNeedingEmbedding(10).map { it to emb.vec(it.text) })
        assertThat(repo.countChunksNeedingEmbedding()).isEqualTo(0)
        db.close()
        val driver = androidx.sqlite.driver.bundled.BundledSQLiteDriver().apply { addExtension(TestDb.vecPath, "sqlite3_vec_init") }
        val db2 = app.emi.core.db.Db(driver, java.io.File(dir, "emi.db").absolutePath, vectorsEnabled = true, embeddingDim = 256)
        assertThat(IndexRepository(db2).countChunksNeedingEmbedding()).isEqualTo(1)
        db2.close()
    }

    @Test
    fun `trocar modelo de embedding zera vetores mas mantem busca por palavra`() = kotlinx.coroutines.runBlocking {
        val (db, _) = TestDb.open(vectors = true)
        val repo = app.emi.core.index.IndexRepository(db)
        val emb = HashingTestEmbedder()
        val id = repo.upsertDiscovered(app.emi.core.index.Discovered(app.emi.core.index.Source.NOTE, "emi://note/1", "Lista", "text/plain", 10, 1, 1)).id
        repo.replaceChunks(id, listOf(app.emi.core.index.NewChunk(app.emi.core.index.ChunkKind.TEXT, "comprar abacaxi e leite")))
        repo.setChunkEmbeddings(repo.chunksNeedingEmbedding(10).map { it to emb.vec(it.text) })
        repo.markIndexed(id)
        assertThat(repo.countChunksNeedingEmbedding()).isEqualTo(0)
        repo.resetEmbeddings()
        assertThat(repo.countChunksNeedingEmbedding()).isEqualTo(1)
        val hits = app.emi.core.index.SearchEngine(db, repo).search("abacaxi", null)
        assertThat(hits.single().item.id).isEqualTo(id)
        db.close()
    }
}
