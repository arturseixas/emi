package app.emi.agent

import kotlinx.serialization.Serializable

@Serializable
data class UiSource(
    val n: Int,
    val itemId: Long? = null,
    val title: String,
    val kind: String,
    val uri: String,
    val location: String? = null,
    val snippet: String = "",
)

/** Cartão de ação: nada acontece até o usuário tocar (e confirmar, quando for envio/apagar/sobrescrever). */
@Serializable
data class UiAction(
    val id: String,
    val tool: String,
    val args: String,
    val title: String,
    val details: String,
    val confirm: Boolean,
    val buttonText: String,
    val warning: String? = null,
    val state: String = STATE_WAITING,
    val result: String? = null,
) {
    companion object {
        const val STATE_WAITING = "waiting"
        const val STATE_DONE = "done"
        const val STATE_CANCELLED = "cancelled"
        const val STATE_FAILED = "failed"
    }
}

@Serializable
data class UiWebResult(val title: String, val url: String, val snippet: String)

@Serializable
data class UiWeb(val query: String, val results: List<UiWebResult> = emptyList(), val blocked: String? = null, val browserUrl: String)

@Serializable
data class UiExtra(
    val sources: List<UiSource> = emptyList(),
    val actions: List<UiAction> = emptyList(),
    val trace: List<String> = emptyList(),
    val web: List<UiWeb> = emptyList(),
    val error: String? = null,
    val notice: String? = null,
    /** O pedido abriu outro app (câmera, Spotify, ajustes): a sobreposição pode fechar. */
    val handoff: Boolean = false,
)

data class UiMessage(val id: Long, val role: String, val text: String, val extra: UiExtra = UiExtra(), val streaming: Boolean = false, val ts: Long = 0) {
    companion object {
        const val USER = "user"
        const val ASSISTANT = "assistant"
        const val NOTE = "note"
    }
}
