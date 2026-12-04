package app.emi.core.docs

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/** Bloco de texto simples com estilo mínimo (o suficiente para notas, cartas e relatórios). */
sealed interface Block {
    data class Heading(val level: Int, val text: String) : Block
    data class Paragraph(val text: String) : Block
    data class Bullet(val text: String) : Block
    data class Table(val rows: List<List<String>>) : Block
}

/** Markdown simples → blocos (títulos #, listas - / *, tabelas | a | b |, parágrafos). */
object SimpleMarkdown {
    fun parse(md: String): List<Block> {
        val out = mutableListOf<Block>()
        val para = StringBuilder()
        val table = mutableListOf<List<String>>()
        fun flushPara() { if (para.isNotBlank()) out += Block.Paragraph(para.toString().trim()); para.setLength(0) }
        fun flushTable() { if (table.isNotEmpty()) out += Block.Table(table.toList()); table.clear() }
        for (raw in md.replace("\r\n", "\n").lines()) {
            val line = raw.trimEnd()
            val t = line.trim()
            when {
                t.startsWith("|") && t.endsWith("|") && t.length > 1 -> {
                    flushPara()
                    val cells = t.trim('|').split('|').map { it.trim() }
                    if (cells.all { it.matches(Regex(":?-{2,}:?")) }) continue
                    table += cells
                }
                Regex("^#{1,6}\\s+").containsMatchIn(t) -> {
                    flushPara(); flushTable()
                    val level = t.takeWhile { it == '#' }.length
                    out += Block.Heading(level, t.drop(level).trim())
                }
                Regex("^[-*•]\\s+").containsMatchIn(t) -> {
                    flushPara(); flushTable()
                    out += Block.Bullet(t.drop(1).trim())
                }
                Regex("^\\d+[.)]\\s+").containsMatchIn(t) -> {
                    flushPara(); flushTable()
                    out += Block.Paragraph(t)
                }
                t.isEmpty() -> { flushPara(); flushTable() }
                else -> {
                    flushTable()
                    if (para.isNotEmpty()) para.append(' ')
                    para.append(t)
                }
            }
        }
        flushPara(); flushTable()
        return out
    }

    /** Partes com **negrito** e *itálico*. */
    data class Span(val text: String, val bold: Boolean, val italic: Boolean)

    fun spans(text: String): List<Span> {
        val out = mutableListOf<Span>()
        val re = Regex("\\*\\*(.+?)\\*\\*|\\*(.+?)\\*")
        var last = 0
        for (m in re.findAll(text)) {
            if (m.range.first > last) out += Span(text.substring(last, m.range.first), false, false)
            if (m.groupValues[1].isNotEmpty()) out += Span(m.groupValues[1], true, false)
            else out += Span(m.groupValues[2], false, true)
            last = m.range.last + 1
        }
        if (last < text.length) out += Span(text.substring(last), false, false)
        return out
    }

    fun toPlain(md: String): String = parse(md).joinToString("\n\n") { b ->
        when (b) {
            is Block.Heading -> b.text
            is Block.Paragraph -> stripInline(b.text)
            is Block.Bullet -> "• " + stripInline(b.text)
            is Block.Table -> b.rows.joinToString("\n") { it.joinToString("\t") }
        }
    }

    fun stripInline(s: String) = s.replace(Regex("\\*\\*(.+?)\\*\\*"), "$1").replace(Regex("\\*(.+?)\\*"), "$1")
}

/** Escreve e lê DOCX (Office Open XML) sem dependências pesadas. */
object Docx {

    fun write(blocks: List<Block>, out: OutputStream, title: String = "") {
        ZipOutputStream(out).use { zip ->
            fun put(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            put("[Content_Types].xml", CONTENT_TYPES)
            put("_rels/.rels", RELS)
            put("word/_rels/document.xml.rels", DOC_RELS)
            put("word/styles.xml", STYLES)
            put("docProps/core.xml", core(title))
            put("word/document.xml", document(blocks))
        }
    }

    fun writeMarkdown(md: String, title: String = ""): ByteArray =
        ByteArrayOutputStream().also { write(SimpleMarkdown.parse(md), it, title) }.toByteArray()

    /** Extrai o texto (parágrafos, títulos, listas e tabelas) de um .docx. */
    fun readText(input: InputStream): String {
        val xml = ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            var found: ByteArray? = null
            while (entry != null) {
                if (entry.name == "word/document.xml") { found = zip.readBytes(); break }
                entry = zip.nextEntry
            }
            found
        } ?: throw IllegalArgumentException("Arquivo DOCX sem word/document.xml")
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isExpandEntityReferences = false
        }
        val doc = factory.newDocumentBuilder().parse(xml.inputStream())
        val body = doc.getElementsByTagNameNS(W, "body").item(0) ?: return ""
        val sb = StringBuilder()
        for (child in body.childNodes.elements()) {
            when (child.localName) {
                "p" -> sb.append(paragraphText(child)).append('\n')
                "tbl" -> {
                    for (tr in child.getElementsByTagNameNS(W, "tr").elements()) {
                        val cells = tr.getElementsByTagNameNS(W, "tc").elements().map { tc ->
                            tc.getElementsByTagNameNS(W, "p").elements().joinToString(" ") { paragraphText(it) }.trim()
                        }
                        sb.append(cells.joinToString("\t")).append('\n')
                    }
                }
            }
        }
        return sb.toString().replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    private fun paragraphText(p: Element): String {
        val sb = StringBuilder()
        fun walk(n: Node) {
            for (c in n.childNodes.nodes()) {
                if (c.nodeType != Node.ELEMENT_NODE) continue
                when (c.localName) {
                    "t" -> sb.append(c.textContent)
                    "tab" -> sb.append('\t')
                    "br", "cr" -> sb.append('\n')
                    "pPr", "rPr" -> Unit
                    else -> walk(c)
                }
            }
        }
        walk(p)
        val style = p.getElementsByTagNameNS(W, "pStyle").item(0)?.let { (it as Element).getAttributeNS(W, "val") }.orEmpty()
        val isList = p.getElementsByTagNameNS(W, "numPr").length > 0 || style.contains("List", true)
        return when {
            style.startsWith("Heading", true) || style.startsWith("Ttulo", true) -> "# " + sb.toString().trim()
            isList -> "- " + sb.toString().trim()
            else -> sb.toString()
        }
    }

    private fun org.w3c.dom.NodeList.nodes(): List<Node> = (0 until length).map { item(it) }
    private fun org.w3c.dom.NodeList.elements(): List<Element> = nodes().filterIsInstance<Element>()

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .replace(Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]"), "")

    private fun runs(text: String): String = SimpleMarkdown.spans(text).joinToString("") { s ->
        val rpr = buildString {
            if (s.bold || s.italic) {
                append("<w:rPr>"); if (s.bold) append("<w:b/>"); if (s.italic) append("<w:i/>"); append("</w:rPr>")
            }
        }
        "<w:r>$rpr<w:t xml:space=\"preserve\">${esc(s.text)}</w:t></w:r>"
    }

    private fun document(blocks: List<Block>): String {
        val body = StringBuilder()
        for (b in blocks) {
            when (b) {
                is Block.Heading -> body.append("<w:p><w:pPr><w:pStyle w:val=\"Heading${b.level.coerceIn(1, 3)}\"/></w:pPr>${runs(b.text)}</w:p>")
                is Block.Paragraph -> body.append("<w:p>${runs(b.text)}</w:p>")
                is Block.Bullet -> body.append("<w:p><w:pPr><w:pStyle w:val=\"ListBullet\"/></w:pPr><w:r><w:t xml:space=\"preserve\">• </w:t></w:r>${runs(b.text)}</w:p>")
                is Block.Table -> {
                    body.append("<w:tbl><w:tblPr><w:tblStyle w:val=\"TableGrid\"/><w:tblW w:w=\"0\" w:type=\"auto\"/></w:tblPr>")
                    for (row in b.rows) {
                        body.append("<w:tr>")
                        for (cell in row) body.append("<w:tc><w:p>${runs(cell)}</w:p></w:tc>")
                        body.append("</w:tr>")
                    }
                    body.append("</w:tbl><w:p/>")
                }
            }
        }
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="$W"><w:body>$body<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440" w:header="708" w:footer="708" w:gutter="0"/></w:sectPr></w:body></w:document>"""
    }

    private fun core(title: String) = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>${esc(title)}</dc:title><dc:creator>Emi</dc:creator></cp:coreProperties>"""

    const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    private const val CONTENT_TYPES = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/><Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/></Types>"""

    private const val RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/></Relationships>"""

    private const val DOC_RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>"""

    private const val STYLES = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Calibri"/><w:sz w:val="22"/><w:lang w:val="pt-BR"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="160" w:line="259" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style><w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="240" w:after="120"/><w:outlineLvl w:val="0"/></w:pPr><w:rPr><w:b/><w:sz w:val="36"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="200" w:after="80"/><w:outlineLvl w:val="1"/></w:pPr><w:rPr><w:b/><w:sz w:val="30"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading3"><w:name w:val="heading 3"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:pPr><w:keepNext/><w:outlineLvl w:val="2"/></w:pPr><w:rPr><w:b/><w:sz w:val="26"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="ListBullet"><w:name w:val="List Bullet"/><w:basedOn w:val="Normal"/><w:pPr><w:ind w:left="360"/></w:pPr></w:style><w:style w:type="table" w:styleId="TableGrid"><w:name w:val="Table Grid"/><w:tblPr><w:tblBorders><w:top w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:left w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:bottom w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:right w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:insideH w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:insideV w:val="single" w:sz="4" w:space="0" w:color="auto"/></w:tblBorders></w:tblPr></w:style></w:styles>"""
}
