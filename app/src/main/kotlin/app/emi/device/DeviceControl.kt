package app.emi.device

import android.app.NotificationManager
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import app.emi.actions.Actions
import app.emi.core.device.DeviceCommand
import app.emi.core.device.MediaAction
import app.emi.core.device.MusicApp
import app.emi.core.device.RingerMode
import app.emi.core.device.SettingsPanel
import app.emi.core.device.VolumeAction
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Executa os comandos do aparelho com as APIs públicas do Android. Onde o Android não deixa
 * um app mudar sozinho (Wi-Fi, Bluetooth, brilho), abre o painel do sistema e diz isso.
 */
class DeviceControl(private val context: Context, private val actions: Actions) {

    /**
     * text: o que foi feito (dito em voz alta no modo de voz). leftApp: abriu outro app (a sobreposição fecha).
     * fix: ajuste do sistema que o usuário pode liberar para o comando funcionar.
     */
    data class Result(val text: String, val ok: Boolean = true, val leftApp: Boolean = false, val fix: Fix? = null)
    data class Fix(val title: String, val details: String, val settingsAction: String)

    private val camera by lazy { context.getSystemService(CameraManager::class.java) }
    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    @Volatile private var torchOn: Boolean? = null
    private var torchWatching = false

    private fun watchTorch() {
        if (torchWatching) return
        torchWatching = true
        runCatching {
            camera.registerTorchCallback(object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { if (cameraId == torchId()) torchOn = enabled }
            }, Handler(Looper.getMainLooper()))
        }
    }

    private fun torchId(): String? = runCatching {
        val ids = camera.cameraIdList.filter { camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
        ids.firstOrNull { camera.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } ?: ids.firstOrNull()
    }.getOrNull()

    /** null: comando que não dá para cumprir aqui (ex.: app não encontrado) e deve seguir para o chat normal. */
    fun run(cmd: DeviceCommand): Result? = when (cmd) {
        is DeviceCommand.Flashlight -> flashlight(cmd.on)
        is DeviceCommand.Timer -> timer(cmd.seconds)
        is DeviceCommand.Alarm -> alarm(cmd.hour, cmd.minute)
        is DeviceCommand.Media -> media(cmd.action)
        is DeviceCommand.Volume -> volume(cmd.action, cmd.percent)
        is DeviceCommand.Ringer -> ringer(cmd.mode)
        is DeviceCommand.Panel -> panel(cmd.panel, cmd.wantedOn)
        is DeviceCommand.OpenApp -> actions.findApp(cmd.name)?.let { app ->
            if (actions.openApp(app)) Result("Abrindo ${app.label}.", leftApp = true) else Result("O ${app.label} não pode ser aberto.", ok = false)
        }
        is DeviceCommand.Camera -> start(Intent(if (cmd.video) MediaStore.INTENT_ACTION_VIDEO_CAMERA else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            ?.let { Result(if (cmd.video) "Abrindo a câmera de vídeo." else "Abrindo a câmera.", leftApp = true) }
            ?: Result("Não achei um app de câmera.", ok = false)
        DeviceCommand.Time -> LocalTime.now().let { t -> Result((if (t.hour == 1) "É " else "São ") + "%d:%02d.".format(t.hour, t.minute)) }
        DeviceCommand.Date -> Result("Hoje é " + ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM 'de' yyyy", PT)) + ".")
        DeviceCommand.Battery -> battery()
        is DeviceCommand.PlaySearch -> playSearch(cmd.query, cmd.app)
    }

    private fun flashlight(on: Boolean?): Result {
        watchTorch()
        val id = torchId() ?: return Result("Este aparelho não tem lanterna disponível.", ok = false)
        val target = on ?: !(torchOn ?: false)
        return try {
            camera.setTorchMode(id, target)
            torchOn = target
            Result(if (target) "Lanterna ligada." else "Lanterna desligada.")
        } catch (e: CameraAccessException) {
            Result("Não deu para mexer na lanterna: a câmera está em uso por outro app.", ok = false)
        } catch (e: IllegalArgumentException) {
            Result("Este aparelho não tem lanterna disponível.", ok = false)
        }
    }

    private fun timer(seconds: Int): Result {
        val i = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return if (start(i) != null) Result("Timer de ${duration(seconds)} começou.") else Result("Nenhum app de relógio aceitou o timer.", ok = false)
    }

    private fun alarm(hour: Int, minute: Int): Result {
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (start(i) == null) return Result("Nenhum app de relógio aceitou o alarme.", ok = false)
        val now = LocalTime.now()
        val day = if (LocalTime.of(hour, minute) <= now) "amanhã" else "hoje"
        return Result("Alarme criado para $day às %d:%02d.".format(hour, minute))
    }

    private fun media(action: MediaAction): Result {
        val code = when (action) {
            MediaAction.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        if (action == MediaAction.PAUSE && !audio.isMusicActive) return Result("Nada está tocando agora.")
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return Result(when (action) {
            MediaAction.PLAY -> "Tocando."
            MediaAction.PAUSE -> "Pausado."
            MediaAction.NEXT -> "Próxima faixa."
            MediaAction.PREVIOUS -> "Faixa anterior."
        })
    }

    private fun volume(action: VolumeAction, percent: Int?): Result {
        val s = AudioManager.STREAM_MUSIC
        val max = audio.getStreamMaxVolume(s).coerceAtLeast(1)
        return try {
            when (action) {
                VolumeAction.UP -> repeat(2) { audio.adjustStreamVolume(s, AudioManager.ADJUST_RAISE, if (it == 1) AudioManager.FLAG_SHOW_UI else 0) }
                VolumeAction.DOWN -> repeat(2) { audio.adjustStreamVolume(s, AudioManager.ADJUST_LOWER, if (it == 1) AudioManager.FLAG_SHOW_UI else 0) }
                VolumeAction.MUTE -> audio.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                VolumeAction.UNMUTE -> audio.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                VolumeAction.MAX -> audio.setStreamVolume(s, max, AudioManager.FLAG_SHOW_UI)
                VolumeAction.SET -> audio.setStreamVolume(s, ((percent ?: 50) * max + 50) / 100, AudioManager.FLAG_SHOW_UI)
            }
            if (action == VolumeAction.MUTE) Result("Som de mídia sem volume.")
            else Result("Volume da mídia em ${audio.getStreamVolume(s) * 100 / max}%.")
        } catch (e: SecurityException) {
            start(Intent(Settings.Panel.ACTION_VOLUME))
            Result("O Android não deixou mudar o volume agora. Abri o painel de volume.", ok = false)
        }
    }

    private fun ringer(mode: RingerMode): Result {
        val target = when (mode) {
            RingerMode.NORMAL -> AudioManager.RINGER_MODE_NORMAL
            RingerMode.VIBRATE -> AudioManager.RINGER_MODE_VIBRATE
            RingerMode.SILENT -> AudioManager.RINGER_MODE_SILENT
        }
        return try {
            audio.ringerMode = target
            Result(when (mode) {
                RingerMode.NORMAL -> "Toque ligado."
                RingerMode.VIBRATE -> "Celular no modo vibrar."
                RingerMode.SILENT -> "Celular no silencioso."
            })
        } catch (e: SecurityException) {
            val granted = context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
            Result(
                "O Android só deixa um app mudar isso com acesso ao Não perturbe" + if (granted) "." else ". Toque em Permitir para liberar.",
                ok = false,
                fix = if (granted) null else Fix("Permitir controle do Não perturbe", "Liga o Emi na lista \"Acesso ao Não perturbe\" para ele mudar silencioso e vibrar.", Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
            )
        }
    }

    private fun panel(p: SettingsPanel, wantedOn: Boolean?): Result {
        val action = when (p) {
            SettingsPanel.WIFI -> Settings.Panel.ACTION_WIFI
            SettingsPanel.INTERNET -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
            SettingsPanel.VOLUME -> Settings.Panel.ACTION_VOLUME
            SettingsPanel.NFC -> Settings.Panel.ACTION_NFC
            SettingsPanel.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
            SettingsPanel.DISPLAY -> Settings.ACTION_DISPLAY_SETTINGS
            SettingsPanel.BATTERY -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            SettingsPanel.LOCATION -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            SettingsPanel.DND -> Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS
            SettingsPanel.SETTINGS -> Settings.ACTION_SETTINGS
        }
        val opened = start(Intent(action)) ?: start(Intent(Settings.ACTION_SETTINGS))
        if (opened == null) return Result("Não consegui abrir as configurações.", ok = false)
        val blocked = p in setOf(SettingsPanel.WIFI, SettingsPanel.BLUETOOTH, SettingsPanel.INTERNET, SettingsPanel.NFC, SettingsPanel.LOCATION)
        val text = when {
            p == SettingsPanel.DISPLAY && wantedOn == null -> "O Android não deixa apps mudarem o brilho sem permissão especial. Abri Tela e brilho."
            blocked && wantedOn != null -> "O Android não deixa apps ${if (wantedOn) "ligarem" else "desligarem"} ${artigo(p)} sozinhos. Abri o painel: é só tocar."
            else -> "Abri ${p.label}."
        }
        return Result(text, leftApp = p !in setOf(SettingsPanel.WIFI, SettingsPanel.INTERNET, SettingsPanel.VOLUME, SettingsPanel.NFC))
    }

    private fun artigo(p: SettingsPanel) = when (p) {
        SettingsPanel.WIFI -> "o Wi-Fi"; SettingsPanel.BLUETOOTH -> "o Bluetooth"; SettingsPanel.INTERNET -> "os dados e o modo avião"
        SettingsPanel.NFC -> "o NFC"; SettingsPanel.LOCATION -> "a localização"; else -> p.label
    }

    private fun pkg(app: MusicApp) = when (app) {
        MusicApp.SPOTIFY -> "com.spotify.music"
        MusicApp.YOUTUBE_MUSIC -> "com.google.android.apps.youtube.music"
        MusicApp.DEEZER -> "deezer.android.app"
        MusicApp.AMAZON_MUSIC -> "com.amazon.mp3"
        MusicApp.APPLE_MUSIC -> "com.apple.android.music"
        MusicApp.YOUTUBE -> "com.google.android.youtube"
    }

    private fun installed(pkg: String) = runCatching { context.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    private fun playFromSearch(query: String) = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
        .putExtra(SearchManager.QUERY, query)
        .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")

    private fun resolves(i: Intent) = i.resolveActivity(context.packageManager) != null

    /**
     * Pede ao app de música para buscar e tocar (MEDIA_PLAY_FROM_SEARCH, o mesmo pedido que os
     * assistentes usam). O Emi não tem como saber se a música começou: a resposta diz o que foi pedido.
     */
    private fun playSearch(query: String, app: MusicApp?): Result {
        val candidates = (if (app != null) listOf(app) else listOf(MusicApp.SPOTIFY, MusicApp.YOUTUBE_MUSIC, MusicApp.DEEZER, MusicApp.AMAZON_MUSIC, MusicApp.APPLE_MUSIC))
            .filter { installed(pkg(it)) }
        if (app != null && candidates.isEmpty()) return Result("O ${app.label} não está instalado neste celular.", ok = false)
        for (a in candidates) {
            val i = playFromSearch(query).setPackage(pkg(a))
            if (resolves(i) && start(i) != null) return Result("Pedi ao ${a.label} para tocar “$query”.", leftApp = true)
        }
        // Sem suporte ao pedido de busca: abre a busca do app (falta um toque para tocar).
        for (a in candidates) {
            val i = when (a) {
                MusicApp.SPOTIFY -> Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:" + Uri.encode(query)))
                MusicApp.YOUTUBE_MUSIC -> Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/search?q=" + Uri.encode(query)))
                MusicApp.YOUTUBE -> Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query)))
                else -> null
            }?.setPackage(pkg(a)) ?: continue
            if (start(i) != null) return Result("Abri a busca do ${a.label} por “$query”. Toque no resultado para tocar: esse app não aceita tocar direto por pedido.", leftApp = true)
        }
        if (app == null) {
            val any = playFromSearch(query)
            if (resolves(any) && start(any) != null) return Result("Pedi ao app de música para tocar “$query”.", leftApp = true)
        }
        return Result("Não achei um app de música que aceite pedidos. Instale o Spotify ou o YouTube Music e peça de novo.", ok = false)
    }

    private fun battery(): Result {
        val bm = context.getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (pct !in 0..100) return Result("Não consegui ler a bateria.", ok = false)
        val charging = bm.isCharging
        val remain = if (charging) bm.computeChargeTimeRemaining() else -1L
        return Result(buildString {
            append("Bateria em $pct%")
            if (charging) append(", carregando")
            if (remain > 60_000) append(". Cheia em cerca de ${duration((remain / 1000).toInt())}")
            append('.')
        })
    }

    /** Abre a tela; null se nenhum app atende. */
    private fun start(i: Intent): Intent? = try {
        context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); i
    } catch (e: ActivityNotFoundException) {
        null
    } catch (e: SecurityException) {
        null
    }

    companion object {
        private val PT = Locale.forLanguageTag("pt-BR")

        fun duration(seconds: Int): String {
            val h = seconds / 3600; val m = seconds % 3600 / 60; val s = seconds % 60
            val parts = buildList {
                if (h > 0) add(if (h == 1) "1 hora" else "$h horas")
                if (m > 0) add(if (m == 1) "1 minuto" else "$m minutos")
                if (s > 0 && h == 0) add(if (s == 1) "1 segundo" else "$s segundos")
            }
            return parts.joinToString(" e ").ifEmpty { "0 segundos" }
        }
    }
}
