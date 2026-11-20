package com.equationl.klippernoti

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun RuntimeLogScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf<List<String>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        copied = false
        failed = false
        try {
            entries = withContext(Dispatchers.IO) { AppLog.read() }
        } catch (_: IOException) {
            failed = true
        }
    }

    val logs = entries
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = 680.dp)) { PageHeader("运行日志", onBack = onBack) }
        Row(
            Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton({ refresh++ }) { Text("刷新") }
            TextButton(
                onClick = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    if (logs != null && clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText("运行日志", logs.joinToString("\n")))
                        copied = true
                    }
                },
                enabled = !logs.isNullOrEmpty() && !failed
            ) { Text(if (copied) "已复制" else "复制日志") }
        }
        when {
            failed -> Text("无法读取运行日志，请刷新重试。", modifier = Modifier.padding(16.dp))
            logs == null -> LinearProgressIndicator(Modifier.widthIn(max = 680.dp).fillMaxWidth())
            logs.isEmpty() -> Text("暂无运行日志", modifier = Modifier.padding(16.dp))
            else -> LazyColumn(
                Modifier.widthIn(max = 680.dp).fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(logs.asReversed()) { entry ->
                    Text(entry, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}
