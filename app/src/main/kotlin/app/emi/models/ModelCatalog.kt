package app.emi.models

enum class ModelKind(val label: String) { LLM("Modelo de linguagem"), EMBEDDING("Busca semântica"), WHISPER("Transcrição de áudio") }

/** Onde o modelo pode rodar. NPU_ONLY = arquivo compilado para o NPU do Tensor G5. */
enum class Runtime { CPU_GPU, NPU_TENSOR_G5, CPU }

/**
 * Um modelo baixável. URL fixada num commit do Hugging Face e conferida por SHA-256 depois do download.
 * Tamanhos e hashes vêm da API do Hugging Face (arquivos LFS) nos commits abaixo.
 */
data class ModelSpec(
    val id: String,
    val kind: ModelKind,
    val name: String,
    val description: String,
    val repo: String,
    val revision: String,
    val file: String,
    val sizeBytes: Long,
    val sha256: String,
    val runtime: Runtime,
    val license: String,
    val recommended: Boolean = false,
) {
    val url: String get() = "https://huggingface.co/$repo/resolve/$revision/$file"
    val pageUrl: String get() = "https://huggingface.co/$repo"
}

object ModelCatalog {
    private const val GEMMA_E4B_REV = "f254b5ba6e36f7d89cc7892e268e9877bc20f0a0"
    private const val GEMMA_E2B_REV = "2e12bfd869b2962984f97a1f2a26807316d534cc"
    private const val EG2_TV_REV = "538e6574db281b4fe17993a3212f10c73bd678c6"
    private const val WHISPER_REV = "5359861c739e955e79d9a303bcbc70fb988958b1"

    val ALL = listOf(
        ModelSpec(
            "gemma4-e4b", ModelKind.LLM, "Gemma 4 E4B",
            "O mais capaz. Roda na GPU do Tensor G5 (CPU como reserva). ~1 GB de RAM na GPU.",
            "litert-community/gemma-4-E4B-it-litert-lm", GEMMA_E4B_REV, "gemma-4-E4B-it.litertlm",
            3_659_530_240, "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0",
            Runtime.CPU_GPU, "Apache-2.0", recommended = true,
        ),
        ModelSpec(
            "gemma4-e2b", ModelKind.LLM, "Gemma 4 E2B",
            "Opção leve e mais rápida. GPU ou CPU.",
            "litert-community/gemma-4-E2B-it-litert-lm", GEMMA_E2B_REV, "gemma-4-E2B-it.litertlm",
            2_588_147_712, "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
            Runtime.CPU_GPU, "Apache-2.0",
        ),
        ModelSpec(
            "gemma4-e2b-g5", ModelKind.LLM, "Gemma 4 E2B · NPU Tensor G5",
            "Compilado para o NPU (TPU) do Tensor G5. Experimental: se o NPU falhar, use outro modelo.",
            "litert-community/gemma-4-E2B-it-litert-lm", GEMMA_E2B_REV, "gemma-4-E2B-it_Google_Tensor_G5.litertlm",
            3_206_299_658, "72d056066f34362adcecf6b76995de67ad899f6f33dfe9079593c1acd2984191",
            Runtime.NPU_TENSOR_G5, "Apache-2.0",
        ),
        ModelSpec(
            "eg2-tv-440m", ModelKind.EMBEDDING, "EmbeddingGemma 2 · texto+imagem 440M",
            "Vetores de 768 dimensões para texto e fotos no mesmo espaço. GPU ou CPU.",
            "litert-community/embeddinggemma-2-text-vision-440m-litert-lm", EG2_TV_REV, "embeddinggemma-2-text-vision-440m.litertlm",
            387_710_976, "92dcbea108899e5d6e30d919b0744f90d9967e80c67a4ab5503ac16d54f62eb0",
            Runtime.CPU_GPU, "Apache-2.0", recommended = true,
        ),
        ModelSpec(
            "eg2-tv-440m-g5", ModelKind.EMBEDDING, "EmbeddingGemma 2 · 440M · NPU Tensor G5",
            "Mesmo modelo compilado para o NPU do Tensor G5 (mais rápido e econômico). Experimental.",
            "litert-community/embeddinggemma-2-text-vision-440m-litert-lm", EG2_TV_REV, "embeddinggemma-2-text-vision-440m_Google_Tensor_G5.litertlm",
            559_418_036, "96cdbae7b3dd6fa0f829fef2d0dd5bafc0179890d9bafbfe972db852e818d758",
            Runtime.NPU_TENSOR_G5, "Apache-2.0",
        ),
        ModelSpec(
            "whisper-base-q5", ModelKind.WHISPER, "Whisper base (q5_1)",
            "Transcrição multilíngue rápida. Boa para notas de voz.",
            "ggerganov/whisper.cpp", WHISPER_REV, "ggml-base-q5_1.bin",
            59_707_625, "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898",
            Runtime.CPU, "MIT", recommended = true,
        ),
        ModelSpec(
            "whisper-small-q5", ModelKind.WHISPER, "Whisper small (q5_1)",
            "Mais preciso em português, cerca de 3× mais lento.",
            "ggerganov/whisper.cpp", WHISPER_REV, "ggml-small-q5_1.bin",
            190_085_487, "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb",
            Runtime.CPU, "MIT",
        ),
    )

    fun byId(id: String): ModelSpec? = ALL.firstOrNull { it.id == id }
    fun of(kind: ModelKind): List<ModelSpec> = ALL.filter { it.kind == kind }
    fun byFileName(name: String): ModelSpec? = ALL.firstOrNull { it.file.equals(name, ignoreCase = true) }
}
