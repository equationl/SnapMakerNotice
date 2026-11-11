package com.equationl.klippernoti

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val LightColors = lightColorScheme(
    primary = Color(0xFF265846),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCECD7),
    onPrimaryContainer = Color(0xFF173B2D),
    secondary = Color(0xFF496459),
    secondaryContainer = Color(0xFFE1EBE2),
    onSecondaryContainer = Color(0xFF233C33),
    background = Color(0xFFF4F5EF),
    onBackground = Color(0xFF182822),
    surface = Color(0xFFFFFEFA),
    onSurface = Color(0xFF192923),
    surfaceVariant = Color(0xFFE9EDE6),
    onSurfaceVariant = Color(0xFF53645C),
    surfaceContainer = Color(0xFFF0F2EB),
    surfaceContainerHigh = Color(0xFFE6EBE3),
    outline = Color(0xFF78877F),
    outlineVariant = Color(0xFFDCE3DA),
    error = Color(0xFFAD3631),
    errorContainer = Color(0xFFFBE7E0),
    onErrorContainer = Color(0xFF842822)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB6E0C8),
    onPrimary = Color(0xFF183C2E),
    primaryContainer = Color(0xFF2B4537),
    onPrimaryContainer = Color(0xFFC6EBD3),
    secondary = Color(0xFFB8C9BE),
    secondaryContainer = Color(0xFF304138),
    onSecondaryContainer = Color(0xFFDCE9DE),
    background = Color(0xFF111A16),
    onBackground = Color(0xFFE9F0E7),
    surface = Color(0xFF19241E),
    onSurface = Color(0xFFE9F0E7),
    surfaceVariant = Color(0xFF2C3B33),
    onSurfaceVariant = Color(0xFFAFBFB4),
    surfaceContainer = Color(0xFF1B2821),
    surfaceContainerHigh = Color(0xFF26362D),
    outline = Color(0xFF8A9A90),
    outlineVariant = Color(0xFF35453B),
    error = Color(0xFFFFB4AB),
    errorContainer = Color(0xFF632C28),
    onErrorContainer = Color(0xFFFFDAD4)
)

private val MonitorTypography = Typography(
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 27.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 21.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium)
)

@Composable
internal fun MonitorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = MonitorTypography,
        content = content
    )
}

internal val PanelShape = RoundedCornerShape(20.dp)
internal val TileShape = RoundedCornerShape(13.dp)
internal val LiveAccent = Color(0xFFD6F68C)

internal enum class Glyph {
    Printer, History, Rule, Settings, Temperature, Fan, Light, Link, Bell, Sound, Chevron, Layers
}

@Composable
internal fun GlyphIcon(
    glyph: Glyph,
    modifier: Modifier = Modifier.size(22.dp),
    color: Color = MaterialTheme.colorScheme.primary,
    description: String? = null
) {
    Canvas(
        if (description == null) modifier else modifier.semantics { contentDescription = description }
    ) {
        scale(size.width / 24, size.height / 24, pivot = Offset.Zero) {
            val stroke = Stroke(width = 1.65f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun line(vararg points: Float) {
                val path = Path().apply {
                    moveTo(points[0], points[1])
                    for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
                }
                drawPath(path, color, style = stroke)
            }
            fun circle(x: Float, y: Float, r: Float) {
                drawCircle(color, r, Offset(x, y), style = stroke)
            }
            fun rect(x: Float, y: Float, w: Float, h: Float, r: Float) {
                drawRoundRect(color, Offset(x, y), Size(w, h), CornerRadius(r), style = stroke)
            }
            when (glyph) {
                Glyph.Printer -> {
                    rect(3f, 3f, 18f, 18f, 3f)
                    line(3f, 7f, 21f, 7f)
                    line(10f, 7f, 10f, 10f, 12f, 12f, 14f, 10f, 14f, 7f)
                    line(7f, 17f, 17f, 17f)
                }
                Glyph.History -> {
                    drawArc(color, -145f, 300f, false, Offset(4f, 4f), Size(16f, 16f), style = stroke)
                    line(3.5f, 4.5f, 3.5f, 9f, 8f, 9f)
                    line(12f, 8f, 12f, 12f, 15f, 14f)
                }
                Glyph.Rule -> {
                    line(12f, 7f, 12f, 12f, 6f, 12f, 6f, 16f)
                    line(12f, 12f, 18f, 12f, 18f, 16f)
                    rect(9.5f, 2f, 5f, 5f, 1.2f)
                    rect(3.5f, 16f, 5f, 5f, 1.2f)
                    rect(15.5f, 16f, 5f, 5f, 1.2f)
                }
                Glyph.Settings -> {
                    line(4f, 6f, 12f, 6f)
                    line(16f, 6f, 20f, 6f)
                    circle(14f, 6f, 2f)
                    line(4f, 12f, 7f, 12f)
                    line(11f, 12f, 20f, 12f)
                    circle(9f, 12f, 2f)
                    line(4f, 18f, 14f, 18f)
                    line(18f, 18f, 20f, 18f)
                    circle(16f, 18f, 2f)
                }
                Glyph.Temperature -> {
                    val path = Path().apply {
                        moveTo(9f, 14f)
                        lineTo(9f, 5.5f)
                        quadraticTo(9f, 2.5f, 12f, 2.5f)
                        quadraticTo(15f, 2.5f, 15f, 5.5f)
                        lineTo(15f, 14f)
                        cubicTo(19f, 17f, 16f, 22f, 12f, 22f)
                        cubicTo(8f, 22f, 5f, 17f, 9f, 14f)
                    }
                    drawPath(path, color, style = stroke)
                    line(12f, 9f, 12f, 17.5f)
                    drawCircle(color, 1.75f, Offset(12f, 17.5f))
                }
                Glyph.Fan -> {
                    circle(12f, 12f, 9f)
                    drawCircle(color, 1.5f, Offset(12f, 12f))
                    repeat(3) { index ->
                        rotate(index * 120f, pivot = Offset(12f, 12f)) {
                            val blade = Path().apply {
                                moveTo(12f, 10f)
                                cubicTo(10.5f, 7.7f, 12.7f, 4.7f, 15f, 6.3f)
                                cubicTo(16.7f, 7.6f, 15f, 10.1f, 13.6f, 11f)
                            }
                            drawPath(blade, color, style = stroke)
                        }
                    }
                }
                Glyph.Light -> {
                    val path = Path().apply {
                        moveTo(9f, 17f)
                        cubicTo(9f, 14f, 6f, 13f, 6f, 9f)
                        cubicTo(6f, 1f, 18f, 1f, 18f, 9f)
                        cubicTo(18f, 13f, 15f, 14f, 15f, 17f)
                        close()
                    }
                    drawPath(path, color, style = stroke)
                    line(10f, 21f, 14f, 21f)
                }
                Glyph.Link -> {
                    drawArc(color, 145f, 250f, false, Offset(4f, 9f), Size(11f, 11f), style = stroke)
                    drawArc(color, -35f, 250f, false, Offset(9f, 4f), Size(11f, 11f), style = stroke)
                    line(10f, 14f, 14f, 10f)
                }
                Glyph.Bell -> {
                    val path = Path().apply {
                        moveTo(4f, 17f)
                        quadraticTo(7f, 14f, 7f, 9f)
                        cubicTo(7f, 2f, 17f, 2f, 17f, 9f)
                        quadraticTo(17f, 14f, 20f, 17f)
                        close()
                    }
                    drawPath(path, color, style = stroke)
                    line(10f, 21f, 14f, 21f)
                }
                Glyph.Sound -> {
                    line(4f, 9f, 8f, 9f, 13f, 5f, 13f, 19f, 8f, 15f, 4f, 15f, 4f, 9f)
                    drawArc(color, -55f, 110f, false, Offset(11f, 6f), Size(10f, 12f), style = stroke)
                }
                Glyph.Chevron -> line(9f, 6f, 15f, 12f, 9f, 18f)
                Glyph.Layers -> {
                    line(3f, 8f, 12f, 3f, 21f, 8f, 12f, 13f, 3f, 8f)
                    line(3f, 12f, 12f, 17f, 21f, 12f)
                    line(3f, 16f, 12f, 21f, 21f, 16f)
                }
            }
        }
    }
}

@Composable
internal fun PageHeader(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    emblem: Glyph? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 66.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        if (onBack != null) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        } else if (emblem != null) {
            Box(
                Modifier.size(42.dp).background(MaterialTheme.colorScheme.primaryContainer, TileShape),
                contentAlignment = Alignment.Center
            ) {
                GlyphIcon(emblem, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                title, Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        actions()
    }
}

@Composable
internal fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier.fillMaxWidth(), shape = PanelShape, color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun SectionTitle(title: String, glyph: Glyph? = null) {
    Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        if (glyph != null) GlyphIcon(glyph, Modifier.size(20.dp))
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
internal fun StatusTag(
    label: String,
    background: Color = MaterialTheme.colorScheme.secondaryContainer,
    foreground: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    dot: Boolean = false
) {
    Row(
        Modifier.background(background, CircleShape).padding(horizontal = 9.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        if (dot) Box(Modifier.size(6.dp).background(foreground, CircleShape))
        Text(label, color = foreground, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium
    )
}

@Composable
internal fun InsetDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun ActionRow(
    title: String,
    subtitle: String? = null,
    glyph: Glyph? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val interaction = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Row(
        Modifier.fillMaxWidth().then(interaction).heightIn(min = 48.dp).padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (glyph != null) GlyphIcon(glyph)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Muted(subtitle)
        }
        if (trailing != null) trailing()
        else if (onClick != null) GlyphIcon(Glyph.Chevron, Modifier.size(17.dp), MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun AddButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    TextButton(onClick, enabled = enabled) {
        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
        Spacer(Modifier.size(5.dp))
        Text(text)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FormSheet(
    title: String,
    onDismiss: () -> Unit,
    confirmLabel: String? = null,
    onConfirm: () -> Unit = {},
    confirmEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Column(
                Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content
            )
            if (confirmLabel != null) {
                Row(
                    Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onDismiss) { Text("取消") }
                    Button(onConfirm, enabled = confirmEnabled) { Text(confirmLabel) }
                }
            }
        }
    }
}
