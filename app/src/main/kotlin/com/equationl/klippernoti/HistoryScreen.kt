package com.equationl.klippernoti

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun HistoryScreen(model: MonitorViewModel) {
    val history by model.history.collectAsStateWithLifecycle()
    val logs by model.logs.collectAsStateWithLifecycle()
    val preferences by model.preferences.collectAsStateWithLifecycle()
    var showNotices by rememberSaveable { mutableStateOf(false) }
    var selectedJob by remember { mutableStateOf<PrinterHistory.Entry?>(null) }
    var selectedLog by remember { mutableStateOf<Journal.LogEntry?>(null) }

    LaunchedEffect(preferences.printer, showNotices) {
        if (!showNotices && history.page == 0) model.loadHistory()
    }
    if (showNotices) WhileVisible(2000, model::refreshLogs)

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = 680.dp)) {
            PageHeader("打印记录", preferences.printer.addressLabel()) {
                IconButton(
                    onClick = {
                        if (showNotices) model.refreshLogs()
                        else model.loadHistory(reset = true)
                    },
                    enabled = showNotices || !history.loading
                ) { Icon(Icons.Default.Refresh, "刷新打印记录") }
            }
        }
        SingleChoiceSegmentedButtonRow(
            Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)
        ) {
            listOf("打印任务", "通知事件").forEachIndexed { index, label ->
                SegmentedButton(
                    selected = (index == 1) == showNotices,
                    onClick = { showNotices = index == 1 },
                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                    label = { Text(label) }
                )
            }
        }
        LazyColumn(
            Modifier.widthIn(max = 680.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (showNotices) {
                val recent = logs
                if (recent == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else if (recent.isEmpty()) item {
                    SectionCard {
                        SectionTitle("暂无通知事件", Glyph.Bell)
                        Muted("后台监听记录的打印事件和规则通知会显示在这里。")
                    }
                } else items(recent) { entry ->
                    SectionCard {
                        ActionRow(
                            entry.title(), DateFormat.format("MM-dd HH:mm", entry.time()).toString(),
                            Glyph.Bell, onClick = { selectedLog = entry }
                        ) {
                            StatusTag(when {
                                entry.sent() -> "已发送"
                                entry.sendQq() -> "待发送"
                                else -> "已记录"
                            })
                        }
                    }
                }
            } else {
                if (history.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                history.error?.let { error ->
                    item {
                        SectionCard {
                            SectionTitle("读取记录失败")
                            Muted(error)
                            TextButton({ model.loadHistory(reset = history.retryFromFirstPage) }) { Text("重试") }
                        }
                    }
                }
                if (history.page > 0 && history.entries.isEmpty() && history.error == null) {
                    item { SectionCard { SectionTitle("暂无打印任务记录", Glyph.History) } }
                }
                items(history.entries, key = { it.job().key() }) { job ->
                    HistoryJobCard(job, open = { selectedJob = job })
                }
                if (history.hasMore && history.error == null) {
                    item {
                        FilledTonalButton(
                            onClick = { model.loadHistory() },
                            enabled = !history.loading,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (history.loading) "读取中…" else "加载更多") }
                    }
                }
            }
        }
    }

    selectedJob?.let { entry ->
        FormSheet("任务详情", onDismiss = { selectedJob = null }) {
            Text(entry.name(Int.MAX_VALUE), style = MaterialTheme.typography.titleMedium)
            JobStatus(entry)
            DetailLine("开始时间", entry.startedAt())
            DetailLine("结束时间", entry.endedAt())
            DetailLine("打印用时", entry.printTime())
            DetailLine("耗材长度", entry.filamentLength())
        }
    }
    selectedLog?.let { entry ->
        FormSheet(entry.title(), onDismiss = { selectedLog = null }) {
            Text(entry.body())
            Muted(DateFormat.format("yyyy-MM-dd HH:mm:ss", entry.time()).toString())
        }
    }
}

@Composable
private fun HistoryJobCard(entry: PrinterHistory.Entry, open: () -> Unit) {
    SectionCard(Modifier.clickable(onClick = open)) {
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            JobStatus(entry)
            val started = entry.startedAt()
            if (started.isNotBlank()) Text(
                started, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall
            )
        }
        Text(
            entry.name(160), maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium
        )
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Muted(
                listOf(entry.printTime(), entry.filamentLength()).filter { it.isNotBlank() }.joinToString("  ·  "),
                Modifier.weight(1f)
            )
            GlyphIcon(Glyph.Chevron, Modifier.size(17.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun JobStatus(entry: PrinterHistory.Entry) {
    val colors = MaterialTheme.colorScheme
    when (entry.job().status()) {
        "error" -> StatusTag(entry.status(), colors.errorContainer, colors.onErrorContainer, dot = true)
        "completed", "in_progress" -> StatusTag(entry.status(), colors.primaryContainer, colors.onPrimaryContainer, dot = true)
        else -> StatusTag(entry.status())
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    if (value.isEmpty()) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted(label, Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
