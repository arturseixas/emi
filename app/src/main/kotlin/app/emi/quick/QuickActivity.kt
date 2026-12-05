package app.emi.quick

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.emi.EmiApp
import app.emi.MainActivity
import app.emi.ui.LocalGraph
import app.emi.ui.screens.QuickScreen
import app.emi.ui.theme.EmiTheme

/**
 * O Emi por cima do app aberto: chamado pelo botão liga/desliga ou pelo gesto do canto (quando o
 * Emi é o assistente do aparelho), pelo bloco das Configurações rápidas, pelos widgets e pelos
 * atalhos do ícone. Fecha quando o usuário toca fora ou sai para outro app.
 */
open class QuickActivity : ComponentActivity() {
    protected open val bubble = false
    private var mode by mutableStateOf(MODE_TEXT)
    private var request by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.auto(0, 0), navigationBarStyle = SystemBarStyle.auto(0, 0))
        val g = EmiApp.graphOf(this)
        if (savedInstanceState == null) take(intent)
        setContent {
            CompositionLocalProvider(LocalGraph provides g) {
                EmiTheme {
                    QuickScreen(bubble = bubble, mode = mode, request = request, onClose = ::finish, onOpenApp = ::openApp)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(i: Intent?) {
        mode = modeOf(i)
        request++
    }

    /** Sai da sobreposição para o app completo (opcionalmente abrindo uma fonte, uma nota ou os modelos). */
    private fun openApp(uri: String?) {
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, uri ?: "emi://chat").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    override fun onStop() {
        super.onStop()
        // Como uma folha do sistema: saiu de vista (outro app, tela apagada), fecha.
        if (!bubble && !isChangingConfigurations) finish()
    }

    companion object {
        const val ACTION_VOICE = "app.emi.action.VOICE"
        const val ACTION_ASK = "app.emi.action.ASK"
        const val MODE_TEXT = "text"
        const val MODE_VOICE = "voice"
        /** Botão liga/desliga e gesto do canto: ouve logo se a opção estiver ligada. */
        const val MODE_ASSIST = "assist"

        fun modeOf(i: Intent?): String = when (i?.action) {
            Intent.ACTION_ASSIST -> MODE_ASSIST
            Intent.ACTION_VOICE_COMMAND, ACTION_VOICE -> MODE_VOICE
            else -> MODE_TEXT
        }

        fun voiceIntent(c: Context): Intent = Intent(c, QuickActivity::class.java).setAction(ACTION_VOICE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        fun askIntent(c: Context): Intent = Intent(c, QuickActivity::class.java).setAction(ACTION_ASK).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/** A mesma tela dentro da bolha flutuante (janela do sistema, não fecha ao recolher). */
class BubbleActivity : QuickActivity() {
    override val bubble = true
}
