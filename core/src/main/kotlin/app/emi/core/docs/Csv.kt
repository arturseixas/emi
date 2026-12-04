package app.emi.core.docs

/** CSV (RFC 4180): aspas, vírgulas e quebras de linha dentro de campos. Detecta ; como separador. */
object Csv {

    fun detectSeparator(text: String): Char {
        val firstLine = text.lineSequence().firstOrNull().orEmpty()
        val semi = firstLine.count { it == ';' }
        val comma = firstLine.count { it == ',' }
        val tab = firstLine.count { it == '\t' }
        return when {
            tab > semi && tab > comma -> '\t'
            semi > comma -> ';'
            else -> ','
        }
    }

    fun parse(text: String, sep: Char = detectSeparator(text)): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        val s = text.removePrefix("﻿")
        while (i < s.length) {
            val c = s[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < s.length && s[i + 1] == '"') { field.append('"'); i++ } else inQuotes = false
                } else field.append(c)
            } else {
                when (c) {
                    '"' -> inQuotes = true
                    sep -> { row.add(field.toString()); field.setLength(0) }
                    '\r' -> Unit
                    '\n' -> { row.add(field.toString()); field.setLength(0); rows.add(row); row = mutableListOf() }
                    else -> field.append(c)
                }
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) { row.add(field.toString()); rows.add(row) }
        return rows
    }

    fun write(rows: List<List<String>>, sep: Char = ','): String = rows.joinToString("\r\n") { r ->
        r.joinToString(sep.toString()) { f ->
            if (f.any { it == sep || it == '"' || it == '\n' || it == '\r' } || f.startsWith(' ') || f.endsWith(' ')) {
                "\"" + f.replace("\"", "\"\"") + "\""
            } else f
        }
    } + "\r\n"

    /** Texto legível para indexação/LLM. */
    fun toReadable(rows: List<List<String>>, maxRows: Int = 500): String {
        if (rows.isEmpty()) return ""
        val header = rows.first()
        return buildString {
            append(header.joinToString(" | ")).append('\n')
            for (r in rows.drop(1).take(maxRows)) append(r.joinToString(" | ")).append('\n')
            if (rows.size - 1 > maxRows) append("… (${rows.size - 1 - maxRows} linhas a mais)\n")
        }.trim()
    }
}
