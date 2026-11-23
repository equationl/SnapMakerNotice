package com.equationl.klippernoti

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.google.zxing.WriterException
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

@Composable
internal fun SettingsScreen(
    model: MonitorViewModel,
    setListening: (Boolean) -> Unit,
    openConnection: () -> Unit,
    openQq: () -> Unit,
    openLog: () -> Unit
) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showSounds by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = 680.dp)) { PageHeader("设置") }
        LazyColumn(
            Modifier.widthIn(max = 680.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                SectionCard {
                    val state = prefs.relay.printer()
                    ActionRow("后台监听", monitorLabel(prefs), Glyph.Bell) {
                        Switch(
                            checked = if (prefs.monitorPending) prefs.requested else prefs.listening,
                            onCheckedChange = setListening, enabled = !prefs.monitorPending,
                            modifier = Modifier.semantics { contentDescription = "后台监听" }
                        )
                    }
                    if (state != null && state.detail().isNotBlank()) Muted(state.detail())
                    if (state != null && state.synchronizedAt() > 0) {
                        Muted("最近同步 " + DateFormat.format("HH:mm:ss", state.synchronizedAt()))
                    }
                    InsetDivider()
                    ActionRow(
                        "系统后台权限", "设置开机自启动和后台省电策略",
                        onClick = {
                            context.startActivity(Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${context.packageName}")
                            ))
                        }
                    )
                }
            }
            item {
                SectionCard {
                    ActionRow("打印机连接", prefs.printer.url().toString(), Glyph.Link, onClick = openConnection)
                    InsetDivider()
                    ActionRow("QQ 通知", qqLabel(prefs), Glyph.Bell, onClick = openQq)
                    InsetDivider()
                    ActionRow("运行日志", onClick = openLog)
                }
            }
            item {
                SectionCard {
                    ActionRow("本机提示音", glyph = Glyph.Sound) {
                        Switch(
                            checked = prefs.sound, onCheckedChange = model::setSound,
                            modifier = Modifier.semantics { contentDescription = "本机提示音" }
                        )
                    }
                    InsetDivider()
                    ActionRow(
                        "试听提示音", if (prefs.soundPreview) "正在播放…" else "试听时会临时调整媒体音量",
                        onClick = { showSounds = true }
                    )
                }
            }
        }
    }
    if (showSounds) {
        FormSheet("试听提示音", onDismiss = { showSounds = false }) {
            PrintEvents.Kind.entries.forEach { kind ->
                val label = if (kind == PrintEvents.Kind.COMPLETED) "打印完成 · A1 mini 旋律" else kind.label
                ActionRow(label) {
                    IconButton({ model.previewSound(kind) }, enabled = !prefs.soundPreview) {
                        Icon(Icons.Default.PlayArrow, "试听 $label")
                    }
                }
            }
        }
    }
}

@Composable
internal fun ConnectionScreen(model: MonitorViewModel, onBack: () -> Unit) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val current = prefs.printer
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var savedAddress by rememberSaveable(current.scope()) { mutableStateOf(current.url().toString()) }
    var address by rememberSaveable(current.scope()) { mutableStateOf(savedAddress) }
    var key by remember(current.scope(), current.apiKey()) { mutableStateOf(current.apiKey()) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var scanStatus by remember { mutableStateOf<String?>(null) }
    var scanProgress by remember { mutableStateOf<Float?>(null) }
    var candidates by remember { mutableStateOf(emptyList<LanDiscovery.Candidate>()) }

    LaunchedEffect(current.url()) {
        if (address == savedAddress) {
            address = current.url().toString()
            error = null
            result = null
        }
        savedAddress = current.url().toString()
    }

    fun candidate(): Settings.Printer? {
        return try {
            val url = Settings.printerUrl(address)
            val credential = if (url != current.url() && key.trim() == current.apiKey()) "" else key.trim()
            Settings.Printer(url, credential)
        } catch (e: IllegalArgumentException) {
            error = e.message ?: "打印机地址无效"
            null
        }
    }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = 680.dp)) { PageHeader("打印机连接", onBack = onBack) }
        Column(
            Modifier.widthIn(max = 680.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionCard {
                OutlinedTextField(
                    address, onValueChange = { address = it; error = null; result = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Fluidd 地址") },
                    placeholder = { Text("http://192.168.1.100") },
                    singleLine = true, enabled = !checking, isError = error != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                )
                OutlinedTextField(
                    key, onValueChange = { key = it; result = null; error = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Moonraker API Key（选填）") }, singleLine = true, enabled = !checking,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation()
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                result?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium) }
                if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            val endpoint = candidate()
                            if (endpoint != null) {
                                checking = true
                                error = null
                                result = null
                                scope.launch {
                                    try {
                                        val info = runInterruptible(Dispatchers.IO) { PrinterMonitor.check(endpoint) }
                                        if (info.connected()) {
                                            val progress = if (info.progress() >= 0) " · ${info.progress()}%" else ""
                                            result = "连接正常 · ${info.state()}$progress\n${info.detail()}"
                                        } else error = info.detail()
                                    } catch (e: IOException) {
                                        error = e.message ?: "无法读取打印机，请检查地址和 Wi-Fi"
                                    } catch (_: IllegalArgumentException) {
                                        error = "连接参数无效，请检查地址和 API Key"
                                    } finally {
                                        checking = false
                                    }
                                }
                            }
                        },
                        modifier = Modifier.weight(1f), enabled = !checking
                    ) { Text("检查连接") }
                    Button(
                        onClick = {
                            val endpoint = candidate()
                            if (endpoint != null) {
                                error = model.savePrinter(endpoint)
                                if (error == null) onBack()
                            }
                        },
                        modifier = Modifier.weight(1f), enabled = !checking
                    ) { Text("保存") }
                }
            }
            SectionCard {
                SectionTitle("局域网扫描", Glyph.Printer)
                if (scanStatus != null) Muted(scanStatus.orEmpty())
                else Muted("手机和打印机需连接同一个局域网。")
                scanProgress?.let { progress ->
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
                candidates.forEach { printer ->
                    InsetDivider()
                    ActionRow(
                        printer.url().toString(),
                        "Moonraker ${printer.version()}" + if (printer.ready()) " · 已连接" else "",
                        onClick = if (checking) null else ({
                            address = printer.url().toString()
                            if (printer.url() != current.url()) key = ""
                            error = null
                            result = null
                        })
                    )
                }
                if (scanJob?.isActive == true) {
                    TextButton({
                        scanJob?.cancel()
                        scanJob = null
                        scanProgress = null
                        scanStatus = "扫描已停止"
                    }) { Text("停止扫描") }
                } else {
                    FilledTonalButton({
                        val preferred = runCatching { Settings.printerUrl(address) }.getOrDefault(current.url())
                        candidates = emptyList()
                        scanProgress = 0f
                        scanStatus = "正在查找打印机…"
                        scanJob = scope.launch {
                            try {
                                channelFlow {
                                    runInterruptible(Dispatchers.IO) {
                                        LanDiscovery.scan(context, preferred) { done, total, printer ->
                                            trySend(ScanUpdate(done, total, printer))
                                        }
                                    }
                                }.collect { update ->
                                    update.printer?.let { candidates = candidates + it }
                                    scanProgress = update.done.toFloat() / update.total
                                    scanStatus = "已检查 ${update.done} / ${update.total} · 找到 ${candidates.size} 台"
                                }
                                scanStatus = if (candidates.isEmpty()) "未找到打印机，可手动填写地址"
                                else "点击地址填入连接配置"
                            } catch (e: IOException) {
                                scanStatus = e.message ?: "扫描失败"
                            } finally {
                                scanProgress = null
                            }
                        }
                    }) { Text("扫描局域网") }
                }
            }
        }
    }
}

private data class ScanUpdate(val done: Int, val total: Int, val printer: LanDiscovery.Candidate?)

@Composable
internal fun QqScreen(model: MonitorViewModel, onBack: () -> Unit) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val testing by model.testingQq.collectAsStateWithLifecycle()
    val importing by model.importingQqAi.collectAsStateWithLifecycle()
    val openModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importQqAiModel(uri)
    }
    var pairing by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var help by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = 680.dp)) { PageHeader("QQ 通知", onBack = onBack) }
        Column(
            Modifier.widthIn(max = 680.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionCard {
                SectionTitle("QQ 机器人", Glyph.Bell)
                StatusTag(qqLabel(prefs), dot = true)
                val note = prefs.relay.deliveryNote().takeIf { it.isNotBlank() } ?: when {
                    !prefs.qqConfigured -> "用收通知的 QQ 扫码创建或绑定机器人。"
                    !prefs.qqVerified -> "发送测试通知，确认机器人已开通主动消息权限。"
                    else -> "开启后台监听后，打印事件将发送到已绑定的 QQ。"
                }
                Muted(note)
                if (prefs.qqConfigured) {
                    Button(model::testQq, modifier = Modifier.fillMaxWidth(), enabled = !testing) {
                        Text(if (testing) "发送中…" else "发送测试通知")
                    }
                } else {
                    Button({ pairing = true }, modifier = Modifier.fillMaxWidth()) { Text("扫码配对") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ editing = true }, enabled = !testing) { Text("手动填写凭据") }
                    if (prefs.qqConfigured) {
                        TextButton({ pairing = true }, enabled = !testing) { Text("重新配对") }
                    }
                }
            }
            SectionCard {
                val status = when {
                    !prefs.qqConfigured -> "配对后可接收指令"
                    !prefs.qqCommands -> "已关闭"
                    !prefs.listening -> "等待后台监听"
                    else -> prefs.relay.commandStatus().ifEmpty { "正在连接 QQ 网关" }
                }
                ActionRow("接收 QQ 私聊指令", status) {
                    Switch(
                        prefs.qqCommands, model::setQqCommands, enabled = prefs.qqConfigured,
                        modifier = Modifier.semantics { contentDescription = "接收 QQ 私聊指令" }
                    )
                }
                InsetDivider()
                ActionRow("查看 QQ 指令", onClick = { help = true })
            }
            SectionCard {
                val status = when {
                    !model.qqAiSupported -> "此设备不支持端侧推理"
                    prefs.qqAiInstalled -> "Qwen3.5-2B · 已导入"
                    else -> "等待导入 Qwen3.5-2B Q4_K_M · 约 1.4 GB"
                }
                ActionRow("端侧 AI 回复", status) {
                    Switch(
                        checked = prefs.qqAi && prefs.qqAiInstalled && model.qqAiSupported,
                        onCheckedChange = model::setQqAi,
                        enabled = model.qqAiSupported && prefs.qqAiInstalled && importing == null,
                        modifier = Modifier.semantics { contentDescription = "端侧 AI 回复" }
                    )
                }
                if (model.qqAiSupported) {
                    Muted("模型可回复问候。查询读取真实数据，控制请求回复指令格式。")
                    val progress = importing
                    if (progress == null) {
                        FilledTonalButton({ openModel.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (prefs.qqAiInstalled) "重新导入模型" else "导入 GGUF 模型")
                        }
                    } else {
                        LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                        Muted(if (progress < 100) "正在导入模型 $progress%" else "正在校验并保存模型")
                    }
                }
            }
        }
    }
    if (editing) QqCredentialsSheet(model.qqCredentials(), { editing = false }) { credentials ->
        model.saveQq(credentials)
        editing = false
    }
    if (pairing) QqPairingSheet({ pairing = false }) { credentials ->
        model.saveQq(credentials)
        pairing = false
    }
    if (help) FormSheet("QQ 私聊指令", onDismiss = { help = false }) { Text(QqCommands.HELP) }
}

private fun qqLabel(prefs: MonitorSettings): String = when {
    !prefs.qqConfigured -> "尚未配对"
    !prefs.qqVerified -> "已配对 · 待验证"
    else -> "已验证"
}

@Composable
private fun QqCredentialsSheet(current: Settings.Qq, close: () -> Unit, save: (Settings.Qq) -> Unit) {
    var id by remember { mutableStateOf(current.appId()) }
    var secret by remember { mutableStateOf(current.secret()) }
    var recipient by remember { mutableStateOf(current.openId()) }
    val qq = Settings.Qq(id.trim(), secret.trim(), recipient.trim())
    FormSheet("QQ 机器人凭据", close, "保存", { save(qq) }, confirmEnabled = qq.configured()) {
        OutlinedTextField(id, { id = it }, Modifier.fillMaxWidth(), label = { Text("AppID") }, singleLine = true)
        OutlinedTextField(
            secret, { secret = it }, Modifier.fillMaxWidth(), label = { Text("AppSecret") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation()
        )
        OutlinedTextField(
            recipient, { recipient = it }, Modifier.fillMaxWidth(),
            label = { Text("收件人 OpenID") }, singleLine = true
        )
    }
}

@Composable
private fun QqPairingSheet(close: () -> Unit, save: (Settings.Qq) -> Unit) {
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt) {
        bitmap = null
        error = null
        try {
            val task = runInterruptible(Dispatchers.IO) { QqPairing.create() }
            bitmap = runInterruptible(Dispatchers.Default) { pairingQr(task.url) }
            val expiry = SystemClock.elapsedRealtime() + 240_000
            while (SystemClock.elapsedRealtime() < expiry) {
                val qq = runInterruptible(Dispatchers.IO) { QqPairing.poll(task) }
                if (qq != null) {
                    save(qq)
                    return@LaunchedEffect
                }
                delay(2000)
            }
            error = "二维码已过期，请重试"
        } catch (e: IOException) {
            error = e.message ?: "无法连接腾讯配对服务"
        } catch (_: GeneralSecurityException) {
            error = "无法解密配对结果，请重试"
        } catch (_: WriterException) {
            error = "无法生成配对二维码，请重试"
        } catch (_: IllegalArgumentException) {
            error = "配对结果格式异常，请重试"
        }
    }

    FormSheet("扫码配对", close) {
        val code = bitmap
        when {
            error != null -> {
                Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                Button({ attempt++ }) { Text("重新获取二维码") }
            }
            code == null -> Row(
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Muted("正在获取二维码…")
            }
            else -> {
                Muted("用收通知的手机打开 QQ 扫码，按腾讯页面提示完成绑定。")
                Image(
                    code.asImageBitmap(), "QQ 机器人配对二维码",
                    Modifier.size(220.dp).align(Alignment.CenterHorizontally)
                )
                Muted("等待扫码确认…")
            }
        }
        TextButton(close, Modifier.align(Alignment.End)) { Text("关闭") }
    }
}

private fun pairingQr(url: String): Bitmap {
    val size = 600
    val matrix = MultiFormatWriter().encode(url, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) 0xFF000000.toInt() else -1 }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}
