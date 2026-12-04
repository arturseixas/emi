package app.emi.core.time

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

object DateParsing {

    /** Aceita "2026-12-05T14:00", "2026-12-05 14:00", com segundos, com offset, ou só a data. */
    fun parseLocal(input: String?, zone: ZoneId): ZonedDateTime? {
        val s = input?.trim()?.replace(' ', 'T') ?: return null
        if (s.isEmpty()) return null
        runCatching { return OffsetDateTime.parse(s).atZoneSameInstant(zone) }
        runCatching { return LocalDateTime.parse(s).atZone(zone) }
        runCatching { return LocalDateTime.parse(s + ":00").atZone(zone) }
        runCatching { return LocalDate.parse(s).atStartOfDay(zone) }
        return try {
            LocalDateTime.parse(s, DateTimeFormatter.ofPattern("dd/MM/yyyy'T'HH:mm")).atZone(zone)
        } catch (_: DateTimeParseException) {
            null
        }
    }

    fun human(dt: ZonedDateTime): String =
        dt.format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy 'às' HH:mm", Locale.forLanguageTag("pt-BR")))

    fun humanTime(t: LocalTime): String = "%02d:%02d".format(t.hour, t.minute)

    private val dayCodes = mapOf(
        "dom" to 1, "domingo" to 1, "sun" to 1,
        "seg" to 2, "segunda" to 2, "mon" to 2,
        "ter" to 3, "terça" to 3, "terca" to 3, "tue" to 3,
        "qua" to 4, "quarta" to 4, "wed" to 4,
        "qui" to 5, "quinta" to 5, "thu" to 5,
        "sex" to 6, "sexta" to 6, "fri" to 6,
        "sab" to 7, "sáb" to 7, "sábado" to 7, "sabado" to 7, "sat" to 7,
    )

    /** Converte "seg", "terça"... para java.util.Calendar.SUNDAY..SATURDAY (1..7). */
    fun calendarDays(days: List<String>): List<Int> = days.mapNotNull { d ->
        val key = d.trim().lowercase().removeSuffix("-feira")
        dayCodes[key] ?: dayCodes[key.take(3)]
    }.distinct().sorted()
}
