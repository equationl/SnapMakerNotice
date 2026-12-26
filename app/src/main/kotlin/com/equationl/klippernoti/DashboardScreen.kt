package com.equationl.klippernoti

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val HeroInk = Color(0xFFF2F8EB)
private val HeroMuted = Color(0xFFB9CEC0)
private val HeroTrack = Color(0xFF395347)

@Composable
internal fun DashboardScreen(
    model: MonitorViewModel,
    setListening: (Boolean) -> Unit,
    configure: () -> Unit
) {
    val state by model.panel.collectAsStateWithLifecycle()
    val preferences by model.preferences.collectAsStateWithLifecycle()
    val printer = preferences.printer
    val panel = state.panel
    WhileVisible(4000, model::refreshPanel)
    var cancelling by remember(printer) { mutableStateOf<PrinterApi.Panel?>(null) }
    var fanEditing by remember(printer) { mutableStateOf<U1Accessories.Reading?>(null) }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = 680.dp)) {
            PageHeader("Snapmaker U1", printer.addressLabel(), emblem = Glyph.Printer) {
                IconButton(
                    model::refreshPanel,
                    enabled = !state.refreshing && state.command == null
                ) { Icon(Icons.Default.Refresh, "刷新打印机状态") }
            }
        }
        LazyColumn(
            Modifier.widthIn(max = 680.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                PrintSummary(
                    state, configure,
                    onAction = { expected, action ->
                        if (action == PrinterApi.Action.CANCEL) cancelling = expected
                        else model.printAction(printer, expected, action)
                    }
                )
            }
            item { MonitorStrip(preferences, setListening) }
            if (panel != null) {
                item { Temperatures(panel) }
                item {
                    DeviceEnvironment(panel.accessories(), state.canControl) { model.setLight(printer, it) }
                }
                item { Fans(panel.accessories(), state.canControl) { fanEditing = it } }
            }
        }
    }

    cancelling?.let { expected ->
        AlertDialog(
            onDismissRequest = { cancelling = null },
            title = { Text("取消当前打印？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("将结束这次打印任务。")
                    Text(expected.filename(), fontWeight = FontWeight.SemiBold)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        cancelling = null
                        model.printAction(printer, expected, PrinterApi.Action.CANCEL)
                    },
                    enabled = state.canControl,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("确认取消打印") }
            },
            dismissButton = { TextButton({ cancelling = null }) { Text("保留任务") } }
        )
    }
    fanEditing?.let { reading ->
        var speed by rememberSaveable(reading.fan().name) { mutableIntStateOf(reading.output()) }
        FormSheet(
            reading.fan().label,
            onDismiss = { fanEditing = null },
            confirmLabel = "应用",
            confirmEnabled = state.canControl && panel?.accessories()?.allows(reading.fan()) == true,
            onConfirm = {
                fanEditing = null
                model.setFan(printer, reading.fan(), speed)
            }
        ) {
            Text("输出 $speed%", style = MaterialTheme.typography.headlineMedium)
            Slider(
                value = speed.toFloat(),
                onValueChange = { speed = it.roundToInt() },
                valueRange = 0f..100f,
                modifier = Modifier.semantics { contentDescription = "风扇输出百分比" }
            )
        }
    }
}

@Composable
private fun PrintSummary(
    state: PanelState,
    configure: () -> Unit,
    onAction: (PrinterApi.Panel, PrinterApi.Action) -> Unit
) {
    val panel = state.panel
    val active = panel?.state() in listOf("printing", "paused")
    val available = panel?.ready() == true && state.error == null
    val status = when {
        state.error != null -> "连接中断"
        panel == null -> "正在连接"
        else -> panel.label()
    }
    val tag = when {
        state.error != null || panel?.state() == "error" -> Color(0xFFFFB8A6)
        panel?.paused() == true || !available -> Color(0xFFF8D995)
        else -> LiveAccent
    }
    Column(
        Modifier.fillMaxWidth().clip(PanelShape).background(
            Brush.linearGradient(listOf(Color(0xFF132A21), Color(0xFF214637)))
        ).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                if (active) "当前任务" else if (panel?.filename().isNullOrBlank()) "打印状态" else "最近任务",
                Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = HeroMuted
            )
            StatusTag(status, HeroTrack, tag, dot = true)
        }
        when {
            panel == null -> Text(
                if (state.error == null) "正在读取打印机" else "暂时无法读取打印机",
                color = HeroInk, style = MaterialTheme.typography.titleLarge
            )
            panel.filename().isNotBlank() -> Text(
                panel.filename(), color = HeroInk, style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            else -> Text("暂无打印任务", color = HeroInk, style = MaterialTheme.typography.titleLarge)
        }
        if (panel != null && active) {
            Row(
                Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    if (panel.progress() >= 0) "${panel.progress()}%" else "—",
                    Modifier.weight(1.15f).semantics { contentDescription = "打印进度" },
                    color = LiveAccent, fontSize = 46.sp, lineHeight = 53.sp,
                    fontWeight = FontWeight.SemiBold, letterSpacing = (-2).sp
                )
                Column(
                    Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    val layers = if (panel.layers() > 0) {
                        "${panel.layer().takeIf { it >= 0 } ?: "—"} / ${panel.layers()}"
                    } else "—"
                    HeroMetric(Glyph.Layers, "层数", layers)
                    HeroMetric(Glyph.History, "用时", printDuration(panel.duration()))
                }
            }
            if (panel.progress() >= 0) {
                LinearProgressIndicator(
                    progress = { panel.progress() / 100f },
                    modifier = Modifier.fillMaxWidth(),
                    color = LiveAccent, trackColor = HeroTrack, gapSize = 0.dp, drawStopIndicator = {}
                )
            }
        }
        val detail = state.error ?: panel?.detail()?.takeIf { it.isNotBlank() }
        if (detail != null) {
            Text(detail, color = if (state.error != null) tag else HeroMuted, style = MaterialTheme.typography.bodySmall)
        }
        if (state.error != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(configure, colors = ButtonDefaults.textButtonColors(contentColor = LiveAccent)) {
                    Text("检查连接设置")
                }
                if (state.readAt > 0) Text(
                    "上次同步 " + DateFormat.format("HH:mm:ss", state.readAt),
                    style = MaterialTheme.typography.bodySmall, color = HeroMuted
                )
            }
        } else if (panel != null) {
            val action = if (panel.paused()) PrinterApi.Action.RESUME else PrinterApi.Action.PAUSE
            val showAction = panel.allows(action)
            val showMenu = panel.allows(PrinterApi.Action.CANCEL)
            Row(
                Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showAction) {
                    Button(
                        onClick = { onAction(panel, action) },
                        enabled = state.canControl,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = LiveAccent, contentColor = Color(0xFF1C3218),
                            disabledContainerColor = HeroTrack, disabledContentColor = HeroMuted
                        )
                    ) { Text(if (state.command == action.label) "提交中…" else action.label) }
                }
                if (showMenu) {
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        IconButton(
                            { expanded = true }, enabled = state.canControl,
                            colors = IconButtonDefaults.iconButtonColors(contentColor = HeroInk, disabledContentColor = HeroMuted)
                        ) { Icon(Icons.Default.MoreVert, "更多任务操作") }
                        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                            DropdownMenuItem(
                                text = { Text("取消打印", color = MaterialTheme.colorScheme.error) },
                                onClick = { expanded = false; onAction(panel, PrinterApi.Action.CANCEL) }
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    state.command?.let { "正在提交…" }
                        ?: "同步 " + DateFormat.format("HH:mm:ss", state.readAt),
                    style = MaterialTheme.typography.bodySmall, color = HeroMuted
                )
            }
        }
    }
}

@Composable
private fun HeroMetric(icon: Glyph, label: String, value: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        GlyphIcon(icon, Modifier.size(16.dp), HeroMuted)
        Text(label, color = HeroMuted, style = MaterialTheme.typography.bodySmall)
        Text(value, color = HeroInk, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun MonitorStrip(preferences: MonitorSettings, setListening: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(TileShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .heightIn(min = 48.dp).padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        GlyphIcon(Glyph.Bell, Modifier.size(18.dp))
        Text("后台监听", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        Text(
            monitorLabel(preferences),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!preferences.listening) {
            TextButton({ setListening(true) }, enabled = !preferences.monitorPending) { Text("开启") }
        }
    }
}

internal fun monitorLabel(prefs: MonitorSettings): String = when {
    prefs.monitorPending -> if (prefs.requested) "启动中…" else "停止中…"
    prefs.relay.printer()?.connected() == true -> "运行中"
    prefs.listening -> "等待连接"
    else -> "未开启"
}

@Composable
private fun Temperatures(panel: PrinterApi.Panel) {
    val data = panel.temperatures()
    val byObject = data.associateBy { it.objectName() }
    val bed = byObject[PrinterApi.BED]
    val chamber = byObject[U1Accessories.CHAMBER]
    SectionCard {
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionTitle("温度", Glyph.Temperature)
            Text("°C", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TemperatureTile("热床", bed?.current(), bed?.target(), Modifier.weight(1f).fillMaxHeight())
            TemperatureTile("仓温", chamber?.current(), chamber?.target(), Modifier.weight(1f).fillMaxHeight())
        }
        BoxWithConstraints {
            val fontScale = LocalDensity.current.fontScale
            val columns = if (maxWidth >= 286.dp * fontScale) 4 else 2
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PrinterApi.NOZZLES.indices.chunked(columns).forEach { row ->
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { index ->
                            val t = byObject[PrinterApi.NOZZLES[index]]
                            TemperatureTile(
                                "T$index", t?.current(), t?.target(),
                                Modifier.weight(1f).fillMaxHeight(), active = t?.active() == true
                            )
                        }
                    }
                }
            }
        }
        data.filterNot { it.objectName() in PrinterApi.MAIN_TEMPERATURES }.forEach { reading ->
            InsetDivider()
            val target = reading.target().takeIf { it.isFinite() && it > 0 }
            ActionRow(reading.name(), target?.let { "目标 ${degrees(it)}" }) {
                Text(
                    if (reading.current().isFinite()) degrees(reading.current()) else "未上报",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}

@Composable
private fun TemperatureTile(
    name: String,
    current: Double?,
    target: Double?,
    modifier: Modifier,
    active: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val muted = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant
    Column(
        modifier.background(if (active) colors.primaryContainer else colors.surfaceContainer, TileShape)
            .padding(horizontal = 8.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (active) {
                Box(Modifier.size(5.dp).background(muted, CircleShape).semantics { contentDescription = "当前喷头" })
            }
            Text(name, color = muted, style = MaterialTheme.typography.labelMedium)
        }
        Text(
            temperatureNumber(current), color = if (active) colors.onPrimaryContainer else colors.onSurface,
            style = MaterialTheme.typography.titleLarge, maxLines = 1, softWrap = false
        )
        val detail = when {
            current?.isFinite() != true -> "未上报"
            target?.isFinite() == true -> if (target > 0) "目标 " + temperatureNumber(target, decimals = 0) else "未加热"
            else -> null
        }
        if (detail != null) Text(detail, color = muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun DeviceEnvironment(
    data: U1Accessories.Snapshot,
    canControl: Boolean,
    setLight: (Boolean) -> Unit
) {
    val cover = data.cover()
    val light = data.lightOn()
    SectionCard {
        SectionTitle("设备", Glyph.Printer)
        ActionRow("仓灯", if (light == null) "未上报" else null, Glyph.Light) {
            Switch(
                checked = light == true,
                onCheckedChange = setLight,
                enabled = canControl && light != null,
                modifier = Modifier.semantics { contentDescription = "仓灯" }
            )
        }
        InsetDivider()
        ActionRow(
            "顶盖净化组件",
            when (cover.connected()) {
                true -> "已连接 · ${cover.modeLabel()}"
                false -> "未连接"
                null -> "未上报"
            },
            Glyph.Fan
        )
        if (cover.connected() == true && (cover.target() > 0 || cover.limit() > 0)) {
            Muted(listOfNotNull(
                "目标 ${degrees(cover.target())}".takeIf { cover.target() > 0 },
                "警戒 ${degrees(cover.limit())}".takeIf { cover.limit() > 0 }
            ).joinToString("   ·   "))
        }
    }
}

@Composable
private fun Fans(data: U1Accessories.Snapshot, canControl: Boolean, edit: (U1Accessories.Reading) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val other = data.fans().map { it.fan() }.filterNot { it in U1Accessories.MAIN_FANS }
    SectionCard {
        SectionTitle("风扇", Glyph.Fan)
        Column {
            val visible = U1Accessories.MAIN_FANS + if (expanded) other else emptyList()
            visible.forEachIndexed { index, fan ->
                if (index != 0) InsetDivider()
                val reading = data.reading(fan)
                val rpm = reading?.rpm()
                val subtitle = when {
                    fan.onCover() && data.cover().connected() == false -> "未连接"
                    reading == null -> "未上报"
                    else -> listOfNotNull(
                        reading.enabled()?.let { if (it) "运行中" else "已停止" },
                        if (rpm?.isFinite() == true) "${rpm.roundToLong()} RPM" else "RPM 未上报"
                    ).joinToString(" · ")
                }
                val adjustable = canControl && reading != null && data.allows(fan)
                ActionRow(
                    fan.label, subtitle,
                    onClick = if (adjustable) ({ edit(reading) }) else null
                ) {
                    reading?.output()?.takeIf { it >= 0 }?.let {
                        Text("$it%", style = MaterialTheme.typography.titleMedium)
                    }
                    if (adjustable) GlyphIcon(Glyph.Chevron, Modifier.size(16.dp), MaterialTheme.colorScheme.primary)
                }
            }
        }
        if (other.isNotEmpty()) {
            TextButton({ expanded = !expanded }) { Text(if (expanded) "收起其他风扇" else "查看其他风扇") }
        }
    }
}

internal fun Settings.Printer.addressLabel(): String = url().toString().substringAfter("://").trimEnd('/')

private fun temperatureNumber(value: Double?, decimals: Int = 1): String =
    if (value?.isFinite() == true) String.format(Locale.getDefault(), "%.${decimals}f", value)
    else "—"

private fun degrees(value: Double): String = temperatureNumber(value) + " °C"

private fun printDuration(seconds: Double): String {
    if (!seconds.isFinite() || seconds < 0) return "—"
    val minutes = seconds.toLong() / 60
    return if (minutes >= 60) "${minutes / 60} 时 ${minutes % 60} 分" else "$minutes 分"
}
