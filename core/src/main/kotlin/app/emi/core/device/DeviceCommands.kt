package app.emi.core.device

import app.emi.core.index.QueryParser

/** Um comando curto para o próprio celular, entendido sem o modelo de linguagem. */
sealed interface DeviceCommand {
    /** on = null: alterna. */
    data class Flashlight(val on: Boolean?) : DeviceCommand
    data class Timer(val seconds: Int) : DeviceCommand
    data class Alarm(val hour: Int, val minute: Int) : DeviceCommand
    data class Media(val action: MediaAction) : DeviceCommand
    data class Volume(val action: VolumeAction, val percent: Int? = null) : DeviceCommand
    data class Ringer(val mode: RingerMode) : DeviceCommand
    /** wantedOn: o que o usuário pediu (ligar/desligar), para explicar que o Android só deixa abrir o painel. */
    data class Panel(val panel: SettingsPanel, val wantedOn: Boolean? = null) : DeviceCommand
    data class OpenApp(val name: String) : DeviceCommand
    data class Camera(val video: Boolean) : DeviceCommand
    /** "toca Coldplay no Spotify": busca e toca no app de música (app = null: o primeiro instalado). */
    data class PlaySearch(val query: String, val app: MusicApp? = null) : DeviceCommand
    data object Time : DeviceCommand
    data object Date : DeviceCommand
    data object Battery : DeviceCommand
}

enum class MediaAction { PLAY, PAUSE, NEXT, PREVIOUS }
enum class MusicApp(val label: String) { SPOTIFY("Spotify"), YOUTUBE_MUSIC("YouTube Music"), DEEZER("Deezer"), AMAZON_MUSIC("Amazon Music"), APPLE_MUSIC("Apple Music"), YOUTUBE("YouTube") }
enum class VolumeAction { UP, DOWN, MUTE, UNMUTE, MAX, SET }
enum class RingerMode { NORMAL, VIBRATE, SILENT }
enum class SettingsPanel(val label: String) {
    WIFI("Wi-Fi"), BLUETOOTH("Bluetooth"), INTERNET("Internet e modo avião"), VOLUME("Volume"), DISPLAY("Tela e brilho"),
    BATTERY("Bateria"), LOCATION("Localização"), DND("Não perturbe"), NFC("NFC"), SETTINGS("Configurações"),
}

/**
 * Entende comandos curtos ("liga a lanterna", "timer de 5 minutos", "pausa a música", "abre o Spotify",
 * "me acorda às 6 e meia", "toca Coldplay no Spotify") de forma previsível e instantânea, sem gastar o
 * modelo. Frases longas e perguntas de "como fazer" ficam para o modelo.
 */
object DeviceCommands {

    private val PREFIXES = listOf(
        "ei emi", "oi emi", "ok emi", "ola emi", "emi", "por favor", "voce pode", "voce poderia", "voce consegue", "pode", "poderia",
        "consegue", "da pra", "tem como", "quero que voce", "eu quero", "quero", "preciso que voce",
    )
    private val SUFFIXES = listOf("por favor", "pra mim", "para mim", "agora", "ai", "emi", "obrigado", "obrigada", "rapidinho", "logo")

    private val ON = setOf("liga", "ligar", "ligue", "acende", "acender", "acenda", "ativa", "ativar", "ative", "habilita", "habilitar", "conecta", "conectar")
    private val OFF = setOf("desliga", "desligar", "desligue", "apaga", "apagar", "apague", "desativa", "desativar", "desative", "desabilita", "desconecta")
    private val OPEN = setOf("abre", "abrir", "abra", "mostra", "mostrar", "mostre", "configura", "configurar", "entra", "entrar", "vai", "inicia", "iniciar", "inicie", "executa", "executar", "roda", "rodar")
    private val FILLER = setOf(
        "o", "a", "os", "as", "um", "uma", "de", "da", "do", "das", "dos", "no", "na", "nos", "nas", "pra", "para", "pro", "em",
        "meu", "minha", "esse", "essa", "este", "esta", "isso", "aqui", "celular", "telefone", "aparelho", "e", "ai", "ja",
    )
    private val QUESTION_START = listOf("como ", "por que ", "porque ", "o que e ", "o que sao ", "pra que ", "para que ", "qual e o melhor", "quando ", "onde ")

    fun parse(text: String): DeviceCommand? {
        val n = normalize(text)
        if (n.isEmpty()) return null
        val ws = n.split(' ')
        // Perguntas sobre o próprio aparelho (respondidas na hora).
        timeOrDate(n)?.let { return it }
        if (battery(n, ws)) return DeviceCommand.Battery
        if (ws.size > 12 || QUESTION_START.any { n.startsWith(it) }) return null
        if (text.trim().endsWith("?") && ws.none { it in ON || it in OFF || it in OPEN || it in PLAY_VERBS }) return null

        flashlight(ws)?.let { return it }
        timer(n, ws)?.let { return it }
        alarm(n, ws)?.let { return it }
        camera(n, ws)?.let { return it }
        ringer(n, ws)?.let { return it }
        volume(n, ws)?.let { return it }
        media(n, ws)?.let { return it }
        playSearch(text, ws)?.let { return it }
        panel(n, ws)?.let { return it }
        openApp(ws)?.let { return it }
        return null
    }

    // ---------- Normalização ----------

    /** Minúsculas sem acento, sem pontuação (mantém ":" e "%"), sem "ei Emi" e "por favor". */
    fun normalize(text: String): String {
        var s = QueryParser.fold(text).replace("-", " ").replace(Regex("[^a-z0-9:%]+"), " ").trim().replace(Regex("\\s+"), " ")
        var changed = true
        while (changed && s.isNotEmpty()) {
            changed = false
            for (p in PREFIXES) if (s == p || s.startsWith("$p ")) { s = s.removePrefix(p).trim(); changed = true }
            for (p in SUFFIXES) if (s.endsWith(" $p")) { s = s.removeSuffix(p).trim(); changed = true }
        }
        return s
    }

    private val UNITS = mapOf(
        "um" to 1, "uma" to 1, "dois" to 2, "duas" to 2, "tres" to 3, "quatro" to 4, "cinco" to 5, "seis" to 6, "sete" to 7,
        "oito" to 8, "nove" to 9,
    )
    private val TEENS_TENS = mapOf(
        "dez" to 10, "onze" to 11, "doze" to 12, "treze" to 13, "quatorze" to 14, "catorze" to 14, "quinze" to 15,
        "dezesseis" to 16, "dezessete" to 17, "dezoito" to 18, "dezenove" to 19, "vinte" to 20, "trinta" to 30,
        "quarenta" to 40, "cinquenta" to 50, "sessenta" to 60, "noventa" to 90, "cem" to 100,
    )

    /** "vinte e cinco minutos" → "25 minutos". "um/uma" só vira número antes de unidade de tempo ou "e meia". */
    fun numbersToDigits(ws: List<String>): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < ws.size) {
            val w = ws[i]
            val tens = TEENS_TENS[w]
            if (tens != null) {
                val unit = if (tens in listOf(20, 30, 40, 50) && ws.getOrNull(i + 1) == "e") UNITS[ws.getOrNull(i + 2)] else null
                if (unit != null) { out += (tens + unit).toString(); i += 3; continue }
                out += tens.toString(); i++; continue
            }
            val unit = UNITS[w]
            if (unit != null && (w != "um" && w != "uma" || isTimeWord(ws.getOrNull(i + 1)) || ws.getOrNull(i + 1) == "e" && ws.getOrNull(i + 2) in setOf("meia", "meio", "15", "quinze"))) {
                out += unit.toString(); i++; continue
            }
            out += w; i++
        }
        return out
    }

    private fun isTimeWord(w: String?) = w != null && (w.startsWith("hora") || w.startsWith("minuto") || w.startsWith("segundo") || w in setOf("h", "min", "seg", "s", "da", "de", "e"))

    // ---------- Hora, data, bateria ----------

    private fun timeOrDate(n: String): DeviceCommand? {
        val time = listOf("que horas sao", "que hora e", "que horas e", "que horas tem", "me diz as horas", "me diz a hora", "me fala a hora", "me fala as horas",
            "me diga as horas", "hora certa", "horas sao", "qual a hora", "qual e a hora")
        if (n == "horas" || n == "que horas" || time.any { n.contains(it) } && n.split(' ').size <= 6) return DeviceCommand.Time
        val date = listOf("que dia e hoje", "que dia e hj", "qual a data de hoje", "qual e a data de hoje", "qual e a data", "qual a data", "data de hoje",
            "hoje e que dia", "em que dia estamos", "que dia estamos", "que dia da semana e hoje", "hoje e dia")
        if (date.any { n.contains(it) } && n.split(' ').size <= 8) return DeviceCommand.Date
        return null
    }

    private fun battery(n: String, ws: List<String>): Boolean {
        if ("bateria" !in ws || ws.any { it in OPEN || it in ON || it in OFF } || n.contains("economia")) return false
        if (n == "bateria") return true
        return ws.size <= 9 && listOf("quanto", "quanta", "nivel", "como esta", "como ta", "porcentagem", "%", "tem de", "carga", "falta").any { n.contains(it) }
    }

    // ---------- Lanterna ----------

    private fun flashlight(ws: List<String>): DeviceCommand? {
        if (ws.none { it == "lanterna" || it == "lanternas" }) return null
        if (ws.any { it in OFF }) return DeviceCommand.Flashlight(false)
        if (ws.any { it in ON || it == "abre" || it == "abrir" || it == "abra" }) return DeviceCommand.Flashlight(true)
        return if (ws.count { it !in FILLER } <= 1) DeviceCommand.Flashlight(null) else null
    }

    // ---------- Timer e alarme ----------

    private fun timer(n: String, ws: List<String>): DeviceCommand? {
        val keyword = ws.any { it in setOf("timer", "temporizador", "cronometro", "timers") } || n.contains("contagem regressiva")
        val remind = listOf("me avisa em", "me avise em", "me chama em", "me chame em", "me avisa daqui", "me avise daqui", "me chama daqui",
            "me chame daqui", "me acorda daqui", "me acorde daqui", "me acorda em", "me acorde em", "alarme daqui", "alarme em", "desperta daqui",
            "desperte daqui", "despertador daqui", "despertador em").any { n.contains(it) }
        if (!keyword && !remind) return null
        if (ws.any { it in setOf("cancela", "cancelar", "cancele", "desliga", "desligar", "desligue", "apaga", "remove", "tira", "pausa", "pausar") } ||
            ws.first() in setOf("para", "parar", "pare")) return null
        val seconds = parseDuration(ws) ?: return null
        return DeviceCommand.Timer(seconds)
    }

    private val WEEKDAYS = setOf("segunda", "terca", "quarta", "quinta", "sexta", "sabado", "domingo", "semana", "mes", "dias", "todo", "toda", "todos")

    private fun alarm(n: String, ws: List<String>): DeviceCommand? {
        val keyword = ws.any { it in setOf("alarme", "despertador", "desperta", "desperte", "despertar") } ||
            n.contains("me acorda") || n.contains("me acorde") || n.contains("me levanta")
        if (!keyword) return null
        if (ws.any { it in setOf("cancela", "cancelar", "cancele", "desliga", "desligar", "desligue", "apaga", "apagar", "remove", "remover", "tira", "muda", "mudar", "adia", "soneca") }) return null
        if (ws.any { it in WEEKDAYS } || Regex("\\d{1,2}/\\d{1,2}").containsMatchIn(n)) return null
        val (h, m) = parseClock(ws) ?: return null
        return DeviceCommand.Alarm(h, m)
    }

    /** Duração em segundos: "5 minutos", "1 hora e meia", "meia hora", "90s", "1h30", "vinte e cinco minutos". */
    fun parseDuration(words: List<String>): Int? {
        val ws = numbersToDigits(words)
        var total = 0
        var found = false
        var i = 0
        while (i < ws.size) {
            val w = ws[i]
            val compact = Regex("^(\\d+)(h|hr|hrs|min|m|s|seg)(\\d+)?(min|m)?$").matchEntire(w)
            when {
                compact != null -> {
                    val v = compact.groupValues[1].toInt()
                    total += when (compact.groupValues[2]) { "h", "hr", "hrs" -> v * 3600; "min", "m" -> v * 60; else -> v }
                    compact.groupValues[3].toIntOrNull()?.let { total += it * 60 }
                    found = true
                }
                w == "meia" && ws.getOrNull(i + 1)?.startsWith("hora") == true -> { total += 1800; found = true; i++ }
                w == "meio" && ws.getOrNull(i + 1)?.startsWith("minuto") == true -> { total += 30; found = true; i++ }
                w.toIntOrNull() != null -> {
                    val v = w.toInt()
                    val unit = ws.getOrNull(i + 1)
                    val mult = when {
                        unit == null -> 0
                        unit.startsWith("hora") || unit == "h" || unit == "hr" || unit == "hrs" -> 3600
                        unit.startsWith("minuto") || unit == "min" || unit == "m" -> 60
                        unit.startsWith("segundo") || unit == "seg" || unit == "s" -> 1
                        else -> 0
                    }
                    if (mult > 0) {
                        total += v * mult; found = true; i++
                        if (ws.getOrNull(i + 1) == "e" && ws.getOrNull(i + 2) in setOf("meia", "meio")) { total += mult / 2; i += 2 }
                    }
                }
            }
            i++
        }
        return if (found && total in 1..24 * 3600) total else null
    }

    private val TIME_PREP = setOf("as", "a", "para", "pra", "ate", "de", "alarme", "despertador", "acorda", "acorde", "desperta", "desperte", "levanta", "pras", "das")

    /** Hora do relógio: "7h", "7h30", "7:30", "às 7 e meia", "19 horas", "7 da noite", "meio dia", "meia noite". */
    fun parseClock(words: List<String>): Pair<Int, Int>? {
        val ws = numbersToDigits(words)
        val joined = ws.joinToString(" ")
        if (joined.contains("meio dia")) return 12 to (if (joined.contains("meio dia e meia")) 30 else 0)
        if (joined.contains("meia noite")) return 0 to (if (joined.contains("meia noite e meia")) 30 else 0)
        for (i in ws.indices) {
            val w = ws[i]
            var h: Int
            var m = 0
            var next = i + 1
            val compact = Regex("^(\\d{1,2})(?::|h)(\\d{2})?$").matchEntire(w)
            if (compact != null) {
                h = compact.groupValues[1].toInt(); m = compact.groupValues[2].toIntOrNull() ?: 0
            } else {
                h = w.toIntOrNull() ?: continue
                if (i > 0 && ws[i - 1] !in TIME_PREP) continue
                val unit = ws.getOrNull(next)
                if (unit != null && (unit.startsWith("minuto") || unit.startsWith("segundo") || unit == "min")) continue
                if (unit != null && (unit.startsWith("hora") || unit == "h" || unit == "hrs")) next++
                if (ws.getOrNull(next) == "e") {
                    val mm = ws.getOrNull(next + 1)
                    when {
                        mm == "meia" -> { m = 30; next += 2 }
                        mm?.toIntOrNull() != null -> { m = mm.toInt(); next += 2; if (ws.getOrNull(next)?.startsWith("minuto") == true) next++ }
                    }
                } else ws.getOrNull(next)?.toIntOrNull()?.takeIf { it in 0..59 && (unit?.startsWith("hora") == true) }?.let { m = it; next++ }
            }
            if (compact != null && ws.getOrNull(next) == "e" && ws.getOrNull(next + 1) == "meia" && m == 0) { m = 30; next += 2 }
            val period = ws.drop(next).take(3).joinToString(" ")
            when {
                period.startsWith("da tarde") || period.startsWith("de tarde") || period.startsWith("da noite") || period.startsWith("de noite") ->
                    if (h in 1..11) h += 12 else if (h == 12 && period.contains("noite")) h = 0
                period.startsWith("da manha") || period.startsWith("de manha") || period.startsWith("da madrugada") -> if (h == 12) h = 0
            }
            if (h in 0..23 && m in 0..59) return h to m
        }
        return null
    }

    // ---------- Câmera ----------

    private fun camera(n: String, ws: List<String>): DeviceCommand? {
        val shoot = setOf("tira", "tirar", "tire", "bate", "bater", "bata")
        if (ws.any { it in shoot } && ws.any { it in setOf("foto", "selfie", "fotografia", "retrato") } && ws.size <= 6) return DeviceCommand.Camera(false)
        if (ws.any { it in setOf("grava", "gravar", "grave", "filma", "filmar", "filme") } && ws.any { it == "video" } && ws.size <= 6) return DeviceCommand.Camera(true)
        if (ws.any { it in OPEN || it in ON } && ws.any { it == "camera" || it == "cameras" } && ws.size <= 5) return DeviceCommand.Camera(false)
        return null
    }

    // ---------- Som ----------

    private fun ringer(n: String, ws: List<String>): DeviceCommand? {
        val normal = listOf("tira do silencioso", "tirar do silencioso", "tira do vibrar", "tira do vibra", "modo normal", "som normal", "volta o toque", "liga o toque",
            "ativa o toque", "desliga o silencioso", "desativa o silencioso", "sai do silencioso")
        if (normal.any { n.contains(it) }) return DeviceCommand.Ringer(RingerMode.NORMAL)
        if (n.contains("vibrar") || n.contains("vibracao") || n.contains("no vibra") || n.contains("modo vibra") || n == "vibra") return DeviceCommand.Ringer(RingerMode.VIBRATE)
        val silent = listOf("silencioso", "silencia o celular", "silenciar o celular", "silencia o telefone", "silenciar o telefone", "deixa no mudo", "coloca no mudo", "poe no mudo")
        if (silent.any { n.contains(it) } || n == "silencia" || n == "silenciar") return DeviceCommand.Ringer(RingerMode.SILENT)
        return null
    }

    private fun volume(n: String, ws: List<String>): DeviceCommand? {
        val about = "volume" in ws || "som" in ws
        if (!about && ws.none { it in setOf("muta", "mutar", "desmuta", "desmutar") }) return null
        if (ws.any { it in setOf("desmuta", "desmutar") } || n.contains("volta o som") || n.contains("ativa o som") || n.contains("liga o som") || n.contains("tira do mudo")) return DeviceCommand.Volume(VolumeAction.UNMUTE)
        if (ws.any { it in setOf("muta", "mutar") } || n.contains("tira o som") || n.contains("sem som") || n.contains("desliga o som") || n.contains("corta o som")) return DeviceCommand.Volume(VolumeAction.MUTE)
        if (!about) return null
        Regex("(\\d{1,3}) ?(%|por cento)").find(n)?.let { m -> m.groupValues[1].toInt().takeIf { it in 0..100 }?.let { return DeviceCommand.Volume(VolumeAction.SET, it) } }
        if (n.contains("maximo") || n.contains("no talo") || n.contains("tudo")) return DeviceCommand.Volume(VolumeAction.MAX)
        val up = setOf("aumenta", "aumentar", "aumente", "sobe", "subir", "suba", "levanta")
        val down = setOf("abaixa", "abaixar", "abaixe", "baixa", "baixar", "baixe", "diminui", "diminuir", "diminua", "reduz", "reduzir", "reduza")
        if (ws.any { it in up } || n.contains("mais alto")) return DeviceCommand.Volume(VolumeAction.UP)
        if (ws.any { it in down } || n.contains("mais baixo")) return DeviceCommand.Volume(VolumeAction.DOWN)
        return null
    }

    private val MEDIA_CONTEXT = setOf("musica", "musicas", "som", "faixa", "video", "podcast", "audio", "cancao", "player", "spotify", "youtube", "playlist")

    private fun media(n: String, ws: List<String>): DeviceCommand? {
        val rest = ws.filter { it !in FILLER && it !in MEDIA_CONTEXT && it != "volta" && it != "tocar" }
        val hasContext = ws.any { it in MEDIA_CONTEXT }
        fun only(vararg verbs: String) = rest.all { it in verbs }
        val pause = setOf("pausa", "pausar", "pause", "pausa", "stop")
        val stop = setOf("para", "parar", "pare")
        val play = setOf("toca", "tocar", "play", "despausa", "despausar", "retoma", "retomar", "continua", "continuar", "solta")
        val next = setOf("proxima", "proximo", "pula", "pular", "pule", "avanca", "avancar", "passa", "passar")
        val prev = setOf("anterior", "volta", "voltar", "volte")
        return when {
            ws.any { it in pause } && only(*pause.toTypedArray()) -> DeviceCommand.Media(MediaAction.PAUSE)
            ws.firstOrNull() in stop && hasContext && rest.all { it in stop } -> DeviceCommand.Media(MediaAction.PAUSE)
            ws.any { it in next } && (hasContext || ws.size <= 2) && only(*next.toTypedArray()) -> DeviceCommand.Media(MediaAction.NEXT)
            (ws.contains("anterior") || ws.firstOrNull() in prev && hasContext) && rest.all { it in prev } -> DeviceCommand.Media(MediaAction.PREVIOUS)
            n.contains("volta a tocar") || ws.any { it in play } && (hasContext || ws.size == 1 && ws[0] != "continua") && only(*play.toTypedArray()) -> DeviceCommand.Media(MediaAction.PLAY)
            else -> null
        }
    }

    // ---------- Tocar por busca ----------

    private val PLAY_VERBS = setOf("toca", "tocar", "toque", "reproduz", "reproduzir", "reproduza", "play", "ouvir", "escutar", "ouve", "escuta")
    private val PUT_VERBS = setOf("coloca", "colocar", "coloque", "bota", "botar", "bote", "poe", "por", "ponha", "manda", "solta")
    private val MUSIC_HINTS = setOf("musica", "musicas", "cancao", "album", "playlist", "podcast", "som", "faixa", "banda", "cantor", "cantora", "artista")
    private val NOT_MUSIC = setOf("alarme", "despertador", "celular", "telefone", "toque", "campainha", "timer", "lembrete", "vibrar", "silencioso", "volume", "lanterna",
        "audio", "audios", "mensagem", "mensagens", "gravacao", "recado", "nota", "proxima", "proximo", "anterior", "isso", "isto")

    /** App de música citado: (app, posição, quantas palavras). */
    private fun musicApp(ws: List<String>): Triple<MusicApp, Int, Int>? {
        for (i in ws.indices) {
            val w = ws[i]; val next = ws.getOrNull(i + 1)
            when {
                w == "spotify" -> return Triple(MusicApp.SPOTIFY, i, 1)
                (w == "youtube" || w == "yt") && next == "music" -> return Triple(MusicApp.YOUTUBE_MUSIC, i, 2)
                w == "deezer" -> return Triple(MusicApp.DEEZER, i, 1)
                w == "amazon" && next == "music" -> return Triple(MusicApp.AMAZON_MUSIC, i, 2)
                w == "apple" && next == "music" -> return Triple(MusicApp.APPLE_MUSIC, i, 2)
                w == "youtube" -> return Triple(MusicApp.YOUTUBE, i, 1)
            }
        }
        return null
    }

    /**
     * "toca Coldplay", "coloca Anitta no Spotify", "quero ouvir a playlist de treino no YouTube Music".
     * "coloca/bota/põe" só contam com app de música ou palavra de música (senão é "coloca no vibrar", "coloca um lembrete"...).
     */
    private fun playSearch(original: String, ws: List<String>): DeviceCommand? {
        val vi = ws.indexOfFirst { it in PLAY_VERBS || it in PUT_VERBS }
        if (vi < 0 || vi > 1) return null
        val verb = ws[vi]
        val appHit = musicApp(ws)
        if (verb in PUT_VERBS && appHit == null && ws.none { it in MUSIC_HINTS } && !ws.joinToString(" ").contains("pra tocar")) return null
        var rest = ws.drop(vi + 1)
        // Tira o app ("no Spotify", "pelo YouTube Music") e enfeites ("pra tocar", "pra mim").
        musicApp(rest)?.let { (_, at, len) ->
            var cut = at
            while (cut > 0 && rest[cut - 1] in setOf("no", "na", "pelo", "pela", "do", "da", "em", "o", "a", "app")) cut--
            rest = rest.subList(0, cut) + rest.subList(at + len, rest.size)
        }
        rest = rest.dropLastWhile { it in setOf("pra", "para", "tocar", "ouvir", "mim", "ai", "agora", "ja") }
        rest = rest.dropWhile { it in setOf("a", "o", "as", "os", "um", "uma", "ai", "pra", "mim", "musica", "musicas", "cancao", "som", "de", "do", "da", "dos", "das") }
        if (rest.isEmpty() || rest.size > 9 || rest.any { it in NOT_MUSIC }) return null
        if (rest.all { it in FILLER || it in MUSIC_HINTS }) return null
        return DeviceCommand.PlaySearch(originalWords(original, rest), appHit?.first)
    }

    /** Recupera as palavras como o usuário escreveu (com acento e maiúsculas) a partir das normalizadas. */
    private fun originalWords(original: String, wanted: List<String>): String {
        val orig = Regex("[\\p{L}\\p{N}]+").findAll(original).map { it.value }.toList()
        val folded = orig.map { QueryParser.fold(it) }
        for (i in 0..folded.size - wanted.size) {
            if (folded.subList(i, i + wanted.size) == wanted) return orig.subList(i, i + wanted.size).joinToString(" ")
        }
        return wanted.joinToString(" ")
    }

    // ---------- Painéis de ajustes ----------

    private fun panelOf(n: String, ws: List<String>): SettingsPanel? = when {
        "wifi" in ws || n.contains("wi fi") || "wireless" in ws -> SettingsPanel.WIFI
        "bluetooth" in ws || "blutu" in ws || "bluetooh" in ws -> SettingsPanel.BLUETOOTH
        n.contains("dados moveis") || n.contains("modo aviao") || "aviao" in ws || "internet" in ws || "4g" in ws || "5g" in ws || "roteador" in ws || "hotspot" in ws -> SettingsPanel.INTERNET
        "brilho" in ws -> SettingsPanel.DISPLAY
        "bateria" in ws -> SettingsPanel.BATTERY
        "localizacao" in ws || "gps" in ws -> SettingsPanel.LOCATION
        n.contains("nao perturbe") || n.contains("nao perturbar") -> SettingsPanel.DND
        "nfc" in ws -> SettingsPanel.NFC
        ws.any { it in setOf("configuracoes", "configuracao", "ajustes", "definicoes") } -> SettingsPanel.SETTINGS
        else -> null
    }

    private fun panel(n: String, ws: List<String>): DeviceCommand? {
        val panel = panelOf(n, ws) ?: return null
        val brightness = panel == SettingsPanel.DISPLAY && ws.any { it in setOf("aumenta", "aumentar", "aumente", "diminui", "diminuir", "diminua", "abaixa", "abaixar", "baixa", "sobe") }
        val verb = ws.firstOrNull { it in ON || it in OFF || it in OPEN }
        if (verb == null && !brightness && ws.size > 3) return null
        if (ws.size > 8) return null
        val wanted = when {
            ws.any { it in OFF } -> false
            ws.any { it in ON } -> true
            else -> null
        }
        return DeviceCommand.Panel(panel, wanted)
    }

    // ---------- Abrir app ----------

    private val NOT_APPS = setOf(
        "arquivo", "arquivos", "pdf", "foto", "fotos", "print", "prints", "documento", "documentos", "nota", "notas", "email", "emails",
        "mensagem", "mensagens", "conversa", "site", "link", "pagina", "contrato", "planilha", "imagem", "audio", "gravacao", "lembrete",
        "lembretes", "evento", "agenda", "porta", "janela", "conta", "boleto",
    )

    private fun openApp(ws: List<String>): DeviceCommand? {
        val first = ws.firstOrNull() ?: return null
        if (first !in setOf("abre", "abrir", "abra", "inicia", "iniciar", "inicie", "executa", "executar", "entra", "entrar", "vai")) return null
        var rest = ws.drop(1)
        if (first == "vai" || first == "entra" || first == "entrar") rest = rest.dropWhile { it in setOf("no", "na", "em", "pro", "pra", "para", "o", "a") }
        rest = rest.dropWhile { it in setOf("o", "a", "os", "as", "um", "uma", "app", "aplicativo", "do", "da", "de", "meu", "minha") }
        if (rest.isEmpty() || rest.size > 4 || rest.any { it in NOT_APPS }) return null
        return DeviceCommand.OpenApp(rest.joinToString(" "))
    }
}
