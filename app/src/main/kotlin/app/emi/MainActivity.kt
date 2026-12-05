package app.emi

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import app.emi.ui.EmiRoot
import app.emi.ui.LocalGraph
import app.emi.ui.SharedPayload
import app.emi.ui.theme.EmiTheme

class MainActivity : ComponentActivity() {
    private var shared by mutableStateOf<SharedPayload?>(null)
    /** Pedido vindo da sobreposição: abrir uma fonte, uma nota, os modelos ou o chat. */
    private var open by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) { shared = parse(intent); open = intent?.getStringExtra(EXTRA_OPEN) }
        val graph = EmiApp.graphOf(this)
        setContent {
            CompositionLocalProvider(LocalGraph provides graph) {
                EmiTheme { EmiRoot(shared, onSharedHandled = { shared = null }, open = open, onOpenHandled = { open = null }) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        parse(intent)?.let { shared = it }
        intent.getStringExtra(EXTRA_OPEN)?.let { open = it }
    }

    companion object {
        const val EXTRA_OPEN = "app.emi.extra.OPEN"
    }

    /** Conteúdo compartilhado por outro app (botão Compartilhar). Nada é processado sem o usuário escolher o que fazer. */
    private fun parse(intent: Intent?): SharedPayload? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        if (uri == null && text == null) return null
        return SharedPayload(if (uri == null) text else null, uri, intent.type)
    }
}
