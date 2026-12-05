package app.emi.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.emi.core.text.Markdown
import app.emi.core.text.Markdown.Block
import app.emi.core.text.Markdown.Inline
import app.emi.ui.theme.Emi
import app.emi.ui.theme.EmiFonts
import app.emi.ui.theme.EmiType

/**
 * Resposta do modelo em Markdown, no visual do Emi. Citações [n] das fontes do turno ficam
 * discretas (mono, cinza) e tocáveis ([onCite]); números sem fonte não aparecem.
 */
@Composable
fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    validCitations: Set<Int> = emptySet(),
    onCite: (Int) -> Unit = {},
    streaming: Boolean = false,
) {
    val c = Emi.colors
    val blocks = remember(text, validCitations) { Markdown.parse(text, validCitations) }
    val cursor = if (streaming) buildAnnotatedString { withStyle(SpanStyle(color = c.accent)) { append(" ▮") } } else null
    val styles = InlineStyles(
        accent = c.accent, codeBg = c.surfaceHi, link = TextLinkStyles(SpanStyle(color = c.ink, textDecoration = TextDecoration.Underline)),
        cite = TextLinkStyles(SpanStyle(color = c.inkDim, fontFamily = EmiFonts.mono, fontWeight = FontWeight.Medium, fontSize = 12.sp)), onCite = onCite,
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEachIndexed { i, b ->
            val tail = if (i == blocks.lastIndex) cursor else null
            when (b) {
                is Block.Paragraph -> Text(annotated(b.inlines, styles, tail), style = EmiType.body, color = c.ink)
                is Block.Heading -> Text(
                    annotated(b.inlines, styles, tail),
                    style = if (b.level <= 2) EmiType.heading else EmiType.body.copy(fontWeight = FontWeight.Bold),
                    color = c.ink, modifier = Modifier.padding(top = if (i == 0) 0.dp else 4.dp),
                )
                is Block.ListItem -> Row(Modifier.padding(start = (b.level * 14).dp)) {
                    if (b.ordered) Text(b.marker, style = EmiType.body.copy(fontFamily = EmiFonts.mono), color = c.inkDim, modifier = Modifier.widthIn(min = 22.dp))
                    else Box(Modifier.width(22.dp).height(21.dp), contentAlignment = Alignment.CenterStart) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(if (b.level == 0) c.ink else c.inkDim))
                    }
                    Text(annotated(b.inlines, styles, tail), style = EmiType.body, color = c.ink)
                }
                is Block.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(Modifier.width(2.dp).fillMaxHeight().background(c.inkFaint))
                    Spacer(Modifier.width(10.dp))
                    Text(annotated(b.inlines, styles, tail), style = EmiType.body, color = c.inkDim)
                }
                is Block.Code -> Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface)
                        .horizontalScroll(rememberScrollState()).padding(10.dp),
                ) { Text(b.text, style = EmiType.mono, color = c.ink, softWrap = false) }
                is Block.Table -> MdTable(b, styles)
                Block.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(c.line))
            }
        }
        if (cursor != null && (blocks.isEmpty() || blocks.last() is Block.Code || blocks.last() is Block.Table || blocks.last() == Block.Rule)) {
            Text(cursor, style = EmiType.body)
        }
    }
}

@Composable
private fun MdTable(t: Block.Table, styles: InlineStyles) {
    val c = Emi.colors
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface)) {
        Row(Modifier.fillMaxWidth().background(c.surfaceHi).padding(horizontal = 10.dp, vertical = 6.dp)) {
            t.header.forEach { cell -> Text(annotated(cell, styles, null), style = EmiType.bodySmall.copy(fontWeight = FontWeight.Bold), color = c.ink, modifier = Modifier.weight(1f)) }
        }
        t.rows.forEach { row ->
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
                for (i in t.header.indices) {
                    Text(annotated(row.getOrElse(i) { emptyList() }, styles, null), style = EmiType.bodySmall, color = c.ink, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

private class InlineStyles(val accent: Color, val codeBg: Color, val link: TextLinkStyles, val cite: TextLinkStyles, val onCite: (Int) -> Unit)

private fun annotated(inlines: List<Inline>, s: InlineStyles, tail: AnnotatedString?): AnnotatedString = buildAnnotatedString {
    appendInlines(inlines, s)
    tail?.let { append(it) }
}

private fun AnnotatedString.Builder.appendInlines(inlines: List<Inline>, s: InlineStyles) {
    for (x in inlines) when (x) {
        is Inline.Text -> append(x.text)
        is Inline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { appendInlines(x.children, s) }
        is Inline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { appendInlines(x.children, s) }
        is Inline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { appendInlines(x.children, s) }
        is Inline.Code -> withStyle(SpanStyle(fontFamily = EmiFonts.mono, background = s.codeBg)) { append("\u2009"); append(x.text); append("\u2009") }
        is Inline.Link -> withLink(LinkAnnotation.Url(x.url, s.link)) { appendInlines(x.children, s) }
        is Inline.Citation -> withLink(LinkAnnotation.Clickable("cite:${x.number}", s.cite) { s.onCite(x.number) }) { append("[${x.number}]") }
    }
}
