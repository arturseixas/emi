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

/** Fundo liso. A matriz de pontos fica nos títulos, ícones e no símbolo, não atrás do texto. */
@Composable
fun Backdrop(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxSize().background(Emi.colors.bg), content = content)
}

enum class KeyKind { PRIMARY, SECONDARY, GHOST, DANGER }

/**
 * Botão em pílula. PRIMARY (vermelho) é a ação principal da tela; SECONDARY é preenchido com a
 * cor do texto; GHOST é um bloco discreto. Sem contornos.
 */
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
    val (bg, fg) = when (kind) {
        KeyKind.PRIMARY -> c.accent to c.onAccent
        KeyKind.SECONDARY -> c.ink to c.bg
        KeyKind.GHOST -> c.surfaceHi to c.ink
        KeyKind.DANGER -> c.surfaceHi to c.error
    }
    // Desabilitado: bloco neutro e texto apagado, em qualquer tipo (vermelho transparente fica sujo).
    val alpha = if (enabled) 1f else 0.45f
    val fill = if (enabled) bg else c.surfaceHi
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(fill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = if (compact) 36.dp else 46.dp)
            .padding(horizontal = if (compact) 14.dp else 20.dp, vertical = if (compact) 7.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (glyph != null) {
            PixelIcon(glyph, size = if (compact) 12.dp else 14.dp, tint = if (enabled) fg else c.inkFaint)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = EmiType.button, color = if (enabled) fg else c.inkFaint.copy(alpha = alpha + 0.3f), maxLines = 1)
    }
}

/** Botão redondo só com ícone. */
@Composable
fun RoundKey(glyph: Glyph, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: KeyKind = KeyKind.SECONDARY, enabled: Boolean = true, size: Dp = 44.dp) {
    val c = Emi.colors
    val (bg, fg) = when (kind) {
        KeyKind.PRIMARY -> c.accent to c.onAccent
        KeyKind.SECONDARY -> c.ink to c.bg
        KeyKind.GHOST -> c.surfaceHi to c.ink
        KeyKind.DANGER -> c.surfaceHi to c.error
    }
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(if (enabled) bg else c.surfaceHi)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { PixelIcon(glyph, size = size * 0.36f, tint = if (enabled) fg else c.inkFaint, description = description) }
}

/** Rótulo de seção e metadados: mono maiúsculo. */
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
    padding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Emi.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = c.surface,
        shape = RoundedCornerShape(22.dp),
    ) {
        Column(Modifier.padding(padding)) {
            if (title != null || trailing != null) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    if (accent) { Led(true); Spacer(Modifier.width(8.dp)) }
                    if (title != null) Label(title, Modifier.weight(1f))
                    trailing?.invoke()
                }
                Spacer(Modifier.height(12.dp))
            }
            content()
        }
    }
}

@Composable
fun Led(on: Boolean, modifier: Modifier = Modifier, color: Color = Emi.colors.accent) {
    val c = Emi.colors
    Box(modifier.size(7.dp).clip(CircleShape).background(if (on) color else c.inkFaint))
}

/** Barra de progresso em pontos. progress < 0 = indeterminado. */
@Composable
fun DotProgress(progress: Float, modifier: Modifier = Modifier, segments: Int = 32, color: Color = Emi.colors.ink) {
    val c = Emi.colors
    Canvas(modifier.fillMaxWidth().height(6.dp)) {
        val step = size.width / segments
        val r = minOf(size.height / 2, step * 0.32f)
        val filled = if (progress < 0) -1 else (progress.coerceIn(0f, 1f) * segments).toInt()
        for (i in 0 until segments) {
            val on = filled >= 0 && i < filled
            drawCircle(if (on) color else c.surfaceHi, r, Offset(i * step + step / 2, size.height / 2))
        }
    }
}

@Composable
fun Toggle(text: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = Emi.colors
    // Selecionado = preenchido com a cor do texto; sem bolinha nem contorno.
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(if (checked) c.ink else c.surface)
            .clickable(enabled = enabled, role = Role.Switch) { onChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = EmiType.button, color = if (checked) c.bg else c.inkDim)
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
        // Interruptor monocromático: ligado = trilho na cor do texto.
        Box(
            Modifier.size(width = 46.dp, height = 26.dp).clip(RoundedCornerShape(50))
                .background(if (checked) c.ink else c.surfaceHi),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(Modifier.padding(3.dp).size(20.dp).clip(CircleShape).background(if (checked) c.bg else c.inkFaint))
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
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceHi)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, style = style, color = c.inkFaint)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = singleLine,
                minLines = minLines,
                textStyle = style.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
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
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = EmiType.title, color = c.ink)
            if (subtitle != null) {
                Spacer(Modifier.height(4.dp))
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
        shape = RoundedCornerShape(24.dp),
        title = { Text(title, style = EmiType.heading, color = c.ink) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (warning != null) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceHi).padding(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        PixelIcon(Glyph.WARN, tint = c.accent, size = 14.dp)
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
        DotOrb(mood, size = 64.dp)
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

/** Aviso (bloqueio, erro, permissão faltando): bloco liso, o ícone leva a cor. */
@Composable
fun Banner(text: String, modifier: Modifier = Modifier, glyph: Glyph = Glyph.WARN, color: Color = Emi.colors.accent, action: (@Composable () -> Unit)? = null) {
    val c = Emi.colors
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.surfaceHi).padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            PixelIcon(glyph, tint = color, size = 14.dp, modifier = Modifier.padding(top = 3.dp))
            Spacer(Modifier.width(10.dp))
            Text(text, style = EmiType.bodySmall, color = c.ink, modifier = Modifier.weight(1f))
        }
        if (action != null) {
            Spacer(Modifier.height(12.dp))
            action()
        }
    }
}

/** Etiqueta pequena. [strong] = preenchida com a cor do texto (ex.: o modelo em uso). */
@Composable
fun Tag(text: String, modifier: Modifier = Modifier, strong: Boolean = false, color: Color = Emi.colors.inkDim) {
    val c = Emi.colors
    Text(
        text.uppercase(), style = EmiType.label, color = if (strong) c.bg else color, maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(50)).background(if (strong) c.ink else c.surfaceHi).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
fun Divider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Emi.colors.line))
}
