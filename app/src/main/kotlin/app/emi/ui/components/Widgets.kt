package app.emi.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.emi.ui.theme.Emi
import app.emi.ui.theme.EmiType

/** Fundo com grade de pontos, como uma tela de matriz de LEDs. */
@Composable
fun DotGrid(modifier: Modifier = Modifier, spacing: Dp = 14.dp, content: @Composable BoxScope.() -> Unit) {
    val c = Emi.colors
    Box(modifier.fillMaxSize().background(c.bg)) {
        Canvas(Modifier.fillMaxSize()) {
            val step = spacing.toPx()
            val r = 1.1.dp.toPx()
            var y = step / 2
            while (y < size.height) {
                var x = step / 2
                while (x < size.width) {
                    drawCircle(c.dot, r, Offset(x, y))
                    x += step
                }
                y += step
            }
        }
        content()
    }
}

enum class KeyKind { PRIMARY, SECONDARY, GHOST, DANGER }

/** Botão em forma de tecla, inspirado nos teclados da Teenage Engineering. */
@Composable
fun Key(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: KeyKind = KeyKind.SECONDARY,
    glyph: Glyph? = null,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val c = Emi.colors
    val (bg, fg, border) = when (kind) {
        KeyKind.PRIMARY -> Triple(c.orange, Color.Black, null)
        KeyKind.SECONDARY -> Triple(c.key, c.keyInk, null)
        KeyKind.GHOST -> Triple(Color.Transparent, c.ink, c.line)
        KeyKind.DANGER -> Triple(Color.Transparent, c.error, c.error.copy(alpha = 0.6f))
    }
    val alpha = if (enabled) 1f else 0.35f
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(bg.copy(alpha = bg.alpha * alpha))
            .then(if (border != null) Modifier.border(1.dp, border.copy(alpha = alpha), RoundedCornerShape(50)) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = if (compact) 34.dp else 44.dp)
            .padding(horizontal = if (compact) 12.dp else 18.dp, vertical = if (compact) 6.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (glyph != null) {
            PixelIcon(glyph, size = if (compact) 12.dp else 14.dp, tint = fg.copy(alpha = alpha))
            Spacer(Modifier.width(8.dp))
        }
        Text(text.uppercase(), style = EmiType.label, color = fg.copy(alpha = alpha), maxLines = 1)
    }
}

/** Botão redondo só com ícone. */
@Composable
fun RoundKey(glyph: Glyph, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: KeyKind = KeyKind.SECONDARY, enabled: Boolean = true, size: Dp = 44.dp) {
    val c = Emi.colors
    val (bg, fg) = when (kind) {
        KeyKind.PRIMARY -> c.orange to Color.Black
        KeyKind.SECONDARY -> c.key to c.keyInk
        KeyKind.GHOST -> c.surfaceHi to c.ink
        KeyKind.DANGER -> c.surfaceHi to c.error
    }
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(if (enabled) bg else bg.copy(alpha = 0.3f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { PixelIcon(glyph, size = size * 0.36f, tint = fg, description = description) }
}

/** Rótulo em mono maiúsculo, como serigrafia num aparelho. */
@Composable
fun Label(text: String, modifier: Modifier = Modifier, color: Color = Emi.colors.inkDim) {
    Text(text.uppercase(), style = EmiType.label, color = color, modifier = modifier, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    title: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    accent: Boolean = false,
    padding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Emi.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = c.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (accent) c.orange.copy(alpha = 0.7f) else c.line),
    ) {
        Column(Modifier.padding(padding)) {
            if (title != null || trailing != null) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    if (title != null) Label(title, Modifier.weight(1f), color = if (accent) c.orange else c.inkDim)
                    trailing?.invoke()
                }
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}

@Composable
fun Led(on: Boolean, modifier: Modifier = Modifier, color: Color = Emi.colors.orange) {
    val c = Emi.colors
    Box(modifier.size(8.dp).clip(CircleShape).background(if (on) color else c.line))
}

/** Barra de progresso em segmentos (estilo Nothing). progress < 0 = indeterminado. */
@Composable
fun DotProgress(progress: Float, modifier: Modifier = Modifier, segments: Int = 24, color: Color = Emi.colors.orange) {
    val c = Emi.colors
    Canvas(modifier.fillMaxWidth().height(8.dp)) {
        val gap = 3.dp.toPx()
        val w = (size.width - gap * (segments - 1)) / segments
        val filled = if (progress < 0) -1 else (progress.coerceIn(0f, 1f) * segments).toInt()
        for (i in 0 until segments) {
            val on = filled >= 0 && i < filled
            drawRoundRect(
                if (on) color else c.line,
                topLeft = Offset(i * (w + gap), 0f),
                size = androidx.compose.ui.geometry.Size(w, size.height),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
            )
        }
    }
}

@Composable
fun Toggle(text: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = Emi.colors
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(if (checked) c.ink else Color.Transparent)
            .border(1.dp, if (checked) c.ink else c.line, RoundedCornerShape(50))
            .clickable(enabled = enabled, role = Role.Switch) { onChange(!checked) }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Led(checked, color = c.orange)
        Spacer(Modifier.width(8.dp))
        Text(text.uppercase(), style = EmiType.label, color = if (checked) c.keyInk else c.inkDim)
    }
}

@Composable
fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val c = Emi.colors
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Switch) { onChange(!checked) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = EmiType.body, color = if (enabled) c.ink else c.inkFaint)
            if (subtitle != null) Text(subtitle, style = EmiType.bodySmall, color = c.inkDim)
        }
        Spacer(Modifier.width(12.dp))
        // Interruptor deslizante desenhado à mão.
        Box(
            Modifier.size(width = 46.dp, height = 26.dp).clip(RoundedCornerShape(50))
                .background(if (checked) c.orange else c.surfaceHi).border(1.dp, c.line, RoundedCornerShape(50)),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(Modifier.padding(3.dp).size(20.dp).clip(CircleShape).background(if (checked) Color.Black else c.inkDim))
        }
    }
}

/** Campo de texto minimalista com rótulo mono. */
@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    password: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    minLines: Int = 1,
    style: TextStyle = EmiType.body,
) {
    val c = Emi.colors
    Column(modifier) {
        Label(label)
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.bg).border(1.dp, c.line, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 11.dp),
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, style = style, color = c.inkFaint)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = singleLine,
                minLines = minLines,
                textStyle = style.copy(color = c.ink),
                cursorBrush = SolidColor(c.orange),
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboardType),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Cabeçalho de tela: título em matriz de pontos e um subtítulo mono. */
@Composable
fun ScreenHeader(title: String, subtitle: String? = null, trailing: (@Composable () -> Unit)? = null) {
    val c = Emi.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = EmiType.title, color = c.ink)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Label(subtitle)
            }
        }
        trailing?.invoke()
    }
}

/**
 * Diálogo de confirmação. Enviar, apagar ou sobrescrever passam sempre por aqui,
 * mostrando exatamente o que vai acontecer.
 */
@Composable
fun ConfirmDialog(
    title: String,
    details: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    danger: Boolean = false,
    warning: String? = null,
) {
    val c = Emi.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        shape = RoundedCornerShape(18.dp),
        title = { Text(title, style = EmiType.heading, color = c.ink) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (warning != null) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.orangeDim.copy(alpha = 0.35f)).padding(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        PixelIcon(Glyph.WARN, tint = c.orange, size = 14.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(warning, style = EmiType.bodySmall, color = c.ink)
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Text(details, style = EmiType.mono, color = c.inkDim)
            }
        },
        confirmButton = { Key(confirmText, onConfirm, kind = if (danger) KeyKind.DANGER else KeyKind.PRIMARY, compact = true) },
        dismissButton = { Key("Cancelar", onDismiss, kind = KeyKind.GHOST, compact = true) },
    )
}

@Composable
fun EmptyState(mood: Mood, title: String, body: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    val c = Emi.colors
    Column(modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        EmiMascot(mood, size = 72.dp)
        Spacer(Modifier.height(14.dp))
        Text(title, style = EmiType.heading, color = c.ink)
        Spacer(Modifier.height(6.dp))
        Text(body, style = EmiType.bodySmall, color = c.inkDim, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(14.dp))
            action()
        }
    }
}

/** Faixa de aviso (bloqueio, erro, permissão faltando). */
@Composable
fun Banner(text: String, modifier: Modifier = Modifier, glyph: Glyph = Glyph.WARN, color: Color = Emi.colors.orange, action: (@Composable () -> Unit)? = null) {
    val c = Emi.colors
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(12.dp)).padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            PixelIcon(glyph, tint = color, size = 14.dp)
            Spacer(Modifier.width(10.dp))
            Text(text, style = EmiType.bodySmall, color = c.ink, modifier = Modifier.weight(1f))
        }
        if (action != null) {
            Spacer(Modifier.height(10.dp))
            action()
        }
    }
}

@Composable
fun Tag(text: String, color: Color = Emi.colors.inkDim, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), style = EmiType.label, color = color, maxLines = 1,
        modifier = modifier.border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
fun Divider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Emi.colors.line))
}
