package app.emi.core

import app.emi.core.device.DeviceCommand
import app.emi.core.device.DeviceCommand.Alarm
import app.emi.core.device.DeviceCommand.Flashlight
import app.emi.core.device.DeviceCommand.Media
import app.emi.core.device.DeviceCommand.OpenApp
import app.emi.core.device.DeviceCommand.Panel
import app.emi.core.device.DeviceCommand.Ringer
import app.emi.core.device.DeviceCommand.Timer
import app.emi.core.device.DeviceCommand.Volume
import app.emi.core.device.DeviceCommands
import app.emi.core.device.MediaAction
import app.emi.core.device.MusicApp
import app.emi.core.device.RingerMode
import app.emi.core.device.SettingsPanel
import app.emi.core.device.VolumeAction
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DeviceCommandsTest {
    private fun p(s: String) = DeviceCommands.parse(s)

    @Test
    fun `lanterna`() {
        assertThat(p("Liga a lanterna")).isEqualTo(Flashlight(true))
        assertThat(p("Ei Emi, acende a lanterna por favor")).isEqualTo(Flashlight(true))
        assertThat(p("você pode ligar a lanterna?")).isEqualTo(Flashlight(true))
        assertThat(p("desliga a lanterna")).isEqualTo(Flashlight(false))
        assertThat(p("apaga a lanterna")).isEqualTo(Flashlight(false))
        assertThat(p("Lanterna")).isEqualTo(Flashlight(null))
        assertThat(p("como ligar a lanterna no iPhone?")).isNull()
        assertThat(p("a lanterna está ligada?")).isNull()
    }

    @Test
    fun `timer com duracoes faladas`() {
        assertThat(p("timer de 5 minutos")).isEqualTo(Timer(300))
        assertThat(p("Coloca um timer para 10 minutos")).isEqualTo(Timer(600))
        assertThat(p("timer de um minuto")).isEqualTo(Timer(60))
        assertThat(p("temporizador de uma hora e meia")).isEqualTo(Timer(5400))
        assertThat(p("timer de meia hora")).isEqualTo(Timer(1800))
        assertThat(p("timer de vinte e cinco minutos")).isEqualTo(Timer(1500))
        assertThat(p("timer 1h30")).isEqualTo(Timer(5400))
        assertThat(p("cronômetro de 2 minutos e 30 segundos")).isEqualTo(Timer(150))
        assertThat(p("me avisa em 15 minutos")).isEqualTo(Timer(900))
        assertThat(p("me acorda daqui a 20 minutos")).isEqualTo(Timer(1200))
        assertThat(p("timer")).isNull()
        assertThat(p("cancela o timer")).isNull()
    }

    @Test
    fun `alarme com hora do relogio`() {
        assertThat(p("alarme às 7")).isEqualTo(Alarm(7, 0))
        assertThat(p("Me acorda às 6:30")).isEqualTo(Alarm(6, 30))
        assertThat(p("coloca um alarme para as 7 e meia")).isEqualTo(Alarm(7, 30))
        assertThat(p("alarme para as sete da noite")).isEqualTo(Alarm(19, 0))
        assertThat(p("despertador 19h")).isEqualTo(Alarm(19, 0))
        assertThat(p("me acorda às 6 horas e 15 minutos")).isEqualTo(Alarm(6, 15))
        assertThat(p("alarme às 5h45 da manhã")).isEqualTo(Alarm(5, 45))
        assertThat(p("alarme ao meio-dia")).isEqualTo(Alarm(12, 0))
        assertThat(p("alarme à meia-noite")).isEqualTo(Alarm(0, 0))
        assertThat(p("alarme às 2 da tarde")).isEqualTo(Alarm(14, 0))
        // Dia da semana, cancelamento ou sem hora: fica para o modelo.
        assertThat(p("alarme segunda às 7")).isNull()
        assertThat(p("desliga o alarme")).isNull()
        assertThat(p("alarme")).isNull()
    }

    @Test
    fun `musica e volume`() {
        assertThat(p("pausa a música")).isEqualTo(Media(MediaAction.PAUSE))
        assertThat(p("Pausa")).isEqualTo(Media(MediaAction.PAUSE))
        assertThat(p("para a música")).isEqualTo(Media(MediaAction.PAUSE))
        assertThat(p("toca a música")).isEqualTo(Media(MediaAction.PLAY))
        assertThat(p("volta a tocar")).isEqualTo(Media(MediaAction.PLAY))
        assertThat(p("próxima música")).isEqualTo(Media(MediaAction.NEXT))
        assertThat(p("pula")).isEqualTo(Media(MediaAction.NEXT))
        assertThat(p("música anterior")).isEqualTo(Media(MediaAction.PREVIOUS))
        assertThat(p("toca Coldplay no Spotify")).isEqualTo(DeviceCommand.PlaySearch("Coldplay", MusicApp.SPOTIFY))
        assertThat(p("Ei Emi, toca Yellow do Coldplay")).isEqualTo(DeviceCommand.PlaySearch("Yellow do Coldplay"))
        assertThat(p("quero ouvir a playlist de treino no YouTube Music")).isEqualTo(DeviceCommand.PlaySearch("playlist de treino", MusicApp.YOUTUBE_MUSIC))
        assertThat(p("coloca Anitta no Spotify pra tocar")).isEqualTo(DeviceCommand.PlaySearch("Anitta", MusicApp.SPOTIFY))
        assertThat(p("bota uma música do Djavan")).isEqualTo(DeviceCommand.PlaySearch("Djavan"))
        assertThat(p("toca Águas de Março")).isEqualTo(DeviceCommand.PlaySearch("Águas de Março"))
        assertThat(p("coloca um lembrete para amanhã")).isNull()
        assertThat(p("coloca na agenda reunião amanhã")).isNull()
        assertThat(p("toca o alarme")).isNull()
        assertThat(p("quero escutar o áudio da Ana")).isNull()
        assertThat(p("pode tocar Coldplay?")).isEqualTo(DeviceCommand.PlaySearch("Coldplay"))
        assertThat(p("próxima reunião")).isNull()
        assertThat(p("aumenta o volume")).isEqualTo(Volume(VolumeAction.UP))
        assertThat(p("abaixa o som")).isEqualTo(Volume(VolumeAction.DOWN))
        assertThat(p("volume no máximo")).isEqualTo(Volume(VolumeAction.MAX))
        assertThat(p("volume em 40%")).isEqualTo(Volume(VolumeAction.SET, 40))
        assertThat(p("volume em 40 por cento")).isEqualTo(Volume(VolumeAction.SET, 40))
        assertThat(p("tira o som")).isEqualTo(Volume(VolumeAction.MUTE))
        assertThat(p("modo silencioso")).isEqualTo(Ringer(RingerMode.SILENT))
        assertThat(p("coloca no vibrar")).isEqualTo(Ringer(RingerMode.VIBRATE))
        assertThat(p("tira do silencioso")).isEqualTo(Ringer(RingerMode.NORMAL))
    }

    @Test
    fun `paineis, camera, apps e perguntas sobre o aparelho`() {
        assertThat(p("liga o wifi")).isEqualTo(Panel(SettingsPanel.WIFI, true))
        assertThat(p("Desliga o Bluetooth")).isEqualTo(Panel(SettingsPanel.BLUETOOTH, false))
        assertThat(p("ativa o modo avião")).isEqualTo(Panel(SettingsPanel.INTERNET, true))
        assertThat(p("aumenta o brilho")).isEqualTo(Panel(SettingsPanel.DISPLAY, null))
        assertThat(p("abre as configurações")).isEqualTo(Panel(SettingsPanel.SETTINGS, null))
        assertThat(p("meu wifi está muito lento hoje")).isNull()
        assertThat(p("tira uma foto")).isEqualTo(DeviceCommand.Camera(false))
        assertThat(p("grava um vídeo")).isEqualTo(DeviceCommand.Camera(true))
        assertThat(p("abre a câmera")).isEqualTo(DeviceCommand.Camera(false))
        assertThat(p("abre o Spotify")).isEqualTo(OpenApp("spotify"))
        assertThat(p("abrir o app do Nubank")).isEqualTo(OpenApp("nubank"))
        assertThat(p("vai no YouTube")).isEqualTo(OpenApp("youtube"))
        assertThat(p("abre o arquivo do contrato")).isNull()
        assertThat(p("abre meus prints de ontem")).isNull()
        assertThat(p("Que horas são?")).isEqualTo(DeviceCommand.Time)
        assertThat(p("que dia é hoje")).isEqualTo(DeviceCommand.Date)
        assertThat(p("quanto de bateria eu tenho?")).isEqualTo(DeviceCommand.Battery)
        assertThat(p("abre a economia de bateria")).isEqualTo(Panel(SettingsPanel.BATTERY, null))
    }

    @Test
    fun `pedidos comuns do chat nao viram comando`() {
        listOf(
            "Qual o valor do último Pix que aparece nos meus prints?",
            "O que a Ana me mandou no WhatsApp hoje?",
            "Me lembre amanhã às 9h de pagar a conta de luz",
            "Crie uma lista de compras em PDF",
            "Qual foi a última mensagem que me mandaram?",
            "resume o email do banco",
            "o que é volume morto de uma represa?",
        ).forEach { assertThat(p(it)).isNull() }
    }
}
