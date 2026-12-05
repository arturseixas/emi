package app.emi.models

import androidx.annotation.VisibleForTesting

enum class ModelKind(val label: String) { LLM("Modelo de linguagem"), EMBEDDING("Busca semântica"), WHISPER("Transcrição de áudio"), VOICE("Voz neural") }

/** Onde o modelo pode rodar. NPU_ONLY = arquivo compilado para o NPU do Tensor G5. */
enum class Runtime { CPU_GPU, NPU_TENSOR_G5, CPU }

/**
 * Um arquivo de um modelo com várias partes. Arquivos grandes (LFS) são conferidos por SHA-256;
 * os pequenos guardados direto no git, pelo SHA-1 do blob do git (o que a API do Hugging Face informa).
 */
data class ModelFile(val path: String, val sizeBytes: Long, val sha256: String? = null, val gitSha1: String? = null) {
    init { require((sha256 == null) != (gitSha1 == null)) { "um hash por arquivo" } }
}

/**
 * Um modelo baixável. URL fixada num commit do Hugging Face e conferida por SHA-256 depois do download.
 * Tamanhos e hashes vêm da API do Hugging Face (arquivos LFS) nos commits abaixo.
 * Com [parts], o modelo é uma pasta ([file]) com vários arquivos e [sizeBytes] é a soma deles.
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
    val parts: List<ModelFile> = emptyList(),
) {
    init { require(parts.isEmpty() || parts.sumOf { it.sizeBytes } == sizeBytes) { "tamanho total errado em $id" } }

    val isBundle: Boolean get() = parts.isNotEmpty()
    val url: String get() = "${ModelCatalog.host}/$repo/resolve/$revision/$file"
    fun urlOf(part: ModelFile): String = "${ModelCatalog.host}/$repo/resolve/$revision/${part.path}"
    val pageUrl: String get() = "https://huggingface.co/$repo"
    /** O que fica no marcador de conferência: o SHA-256 do arquivo ou, numa pasta, o commit. */
    val verifyTag: String get() = if (isBundle) "bundle:$revision" else sha256
}

object ModelCatalog {
    private const val GEMMA_E4B_REV = "f254b5ba6e36f7d89cc7892e268e9877bc20f0a0"
    private const val GEMMA_E2B_REV = "2e12bfd869b2962984f97a1f2a26807316d534cc"
    private const val EG2_TV_REV = "538e6574db281b4fe17993a3212f10c73bd678c6"
    private const val WHISPER_REV = "5359861c739e955e79d9a303bcbc70fb988958b1"
    private const val SUPERTONIC_REV = "3cadd1ee6394adea1bd021217a0e650ede09a323"

    /** Vozes do Supertonic 3 (arquivos voice_styles/<id>.json). */
    val NEURAL_VOICES = listOf(
        "F1" to "Feminina 1", "F2" to "Feminina 2", "F3" to "Feminina 3", "F4" to "Feminina 4", "F5" to "Feminina 5",
        "M1" to "Masculina 1", "M2" to "Masculina 2", "M3" to "Masculina 3", "M4" to "Masculina 4", "M5" to "Masculina 5",
    )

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
        ModelSpec(
            "supertonic-3", ModelKind.VOICE, "Supertonic 3",
            "Voz natural para as respostas, gerada no aparelho (CPU). 10 vozes, português incluído.",
            "Supertone/supertonic-3", SUPERTONIC_REV, "supertonic-3",
            401_276_744, "", Runtime.CPU, "OpenRAIL-M", recommended = true,
            parts = listOf(
                ModelFile("onnx/duration_predictor.onnx", 3700147, sha256 = "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"),
                ModelFile("onnx/text_encoder.onnx", 36416150, sha256 = "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"),
                ModelFile("onnx/tts.json", 8253, gitSha1 = "28575b0793c92607a0f0a292550df9bd17709a79"),
                ModelFile("onnx/unicode_indexer.json", 277676, gitSha1 = "3aaf4d33024aff0be455633c24b3636b3a810150"),
                ModelFile("onnx/vector_estimator.onnx", 256534781, sha256 = "883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c"),
                ModelFile("onnx/vocoder.onnx", 101424195, sha256 = "085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba"),
                ModelFile("voice_styles/F1.json", 292046, gitSha1 = "421365f307ed1535d8da16845031d0e9fa3e60c5"),
                ModelFile("voice_styles/F2.json", 292423, gitSha1 = "b09a3a433df8a4856d1d7d64736a56ddf37a4ea3"),
                ModelFile("voice_styles/F3.json", 290794, gitSha1 = "a366f94c77c4b440404071f1a52bed3ccf83a5ff"),
                ModelFile("voice_styles/F4.json", 291808, gitSha1 = "39c78a52795320c6101b7eaf984c0e2352fbdc18"),
                ModelFile("voice_styles/F5.json", 291479, gitSha1 = "06983f8816ad00a8eeb7efd37a33d457587e16f8"),
                ModelFile("voice_styles/M1.json", 291748, gitSha1 = "bddfff85a7c4c140c11620bd7005d86681dccdac"),
                ModelFile("voice_styles/M2.json", 292055, gitSha1 = "602ff6c4d6d48cdb71c37461f7c175d71fe8b34b"),
                ModelFile("voice_styles/M3.json", 290198, gitSha1 = "000b60436b77619b933fdc33628ad737595e6794"),
                ModelFile("voice_styles/M4.json", 291522, gitSha1 = "aae253ae81185fa06a6469c3f1cdff04ed121ddf"),
                ModelFile("voice_styles/M5.json", 291469, gitSha1 = "0536b252698830f8536c077edcb94e1ce4768ab6"),
            ),
        ),
    )

    /** Servidor dos downloads. Só os testes trocam (servidor local). */
    @VisibleForTesting internal var host = "https://huggingface.co"
    /** Modelos extras que só existem nos testes (arquivos pequenos). */
    @VisibleForTesting internal val testOnly = mutableListOf<ModelSpec>()

    fun all(): List<ModelSpec> = if (testOnly.isEmpty()) ALL else ALL + testOnly
    fun byId(id: String): ModelSpec? = all().firstOrNull { it.id == id }
    fun of(kind: ModelKind): List<ModelSpec> = ALL.filter { it.kind == kind }
    fun byFileName(name: String): ModelSpec? = ALL.firstOrNull { !it.isBundle && it.file.equals(name, ignoreCase = true) }
}
