package com.equationl.klippernoti

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal data class MonitorSettings(
    val printer: Settings.Printer,
    val relay: RelayService.Status,
    val monitorPending: Boolean,
    val requested: Boolean,
    val qqConfigured: Boolean,
    val qqVerified: Boolean,
    val qqCommands: Boolean,
    val qqAi: Boolean,
    val qqAiInstalled: Boolean,
    val sound: Boolean,
    val soundPreview: Boolean
) {
    val listening get() = relay.printer() != null
}

internal data class PanelState(
    val panel: PrinterApi.Panel? = null,
    val readAt: Long = 0,
    val refreshing: Boolean = false,
    val error: String? = null,
    val command: String? = null
) {
    val canControl get() = panel?.ready() == true && error == null && command == null
}

internal data class HistoryState(
    val entries: List<PrinterHistory.Entry> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val retryFromFirstPage: Boolean = false
)

internal data class RulesState(
    val entries: List<EventRuleStore.Entry> = emptyList(),
    val runtime: EventRuleRunner.View? = null,
    val loaded: Boolean = false,
    val error: String? = null
)

internal class MonitorViewModel(private val app: Application) : AndroidViewModel(app) {
    private val settings = Settings(app)
    private val recovery = PrinterRecovery.get(app)
    private val ruleStore = EventRuleStore(app)
    private val journal by lazy { Journal.get(app) }
    private val sounds = SoundAlerts.get(app)
    private var monitorChangedAt = 0L
    private var previewing = false

    private val _preferences = MutableStateFlow(readSettings())
    val preferences = _preferences.asStateFlow()
    private val _panel = MutableStateFlow(PanelState())
    val panel = _panel.asStateFlow()
    private val _history = MutableStateFlow(HistoryState())
    val history = _history.asStateFlow()
    private val _logs = MutableStateFlow<List<Journal.LogEntry>?>(null)
    val logs = _logs.asStateFlow()
    private val _rules = MutableStateFlow(RulesState())
    val rules = _rules.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)
    val notice = _notice.asStateFlow()
    private val _testingQq = MutableStateFlow(false)
    val testingQq = _testingQq.asStateFlow()
    private val _importingQqAi = MutableStateFlow<Int?>(null)
    val importingQqAi = _importingQqAi.asStateFlow()
    val qqAiSupported = QqLlama.supported()

    private var panelRequest: Job? = null
    private var historyRequest: Job? = null
    private var logsRequest: Job? = null
    private var rulesRequest: Job? = null

    fun restoreMonitor() {
        // Recover a requested listener after an OS background start restriction.
        if (settings.enabled() && RelayService.status().printer() == null) {
            try {
                monitorChangedAt = SystemClock.elapsedRealtime()
                RelayService.start(app)
            } catch (_: IllegalStateException) {
                monitorChangedAt = 0
            } catch (_: SecurityException) {
                monitorChangedAt = 0
            }
        }
        refreshSettings()
        if (!_rules.value.loaded) refreshRules()
    }

    fun refreshSettings() {
        val previous = _preferences.value.printer
        val current = readSettings()
        val changedScope = previous.scope() != current.printer.scope()
        if (previous != current.printer) {
            panelRequest?.cancel()
            historyRequest?.cancel()
            _panel.value = PanelState(command = _panel.value.command)
            _history.value = HistoryState()
        }
        if (changedScope) {
            logsRequest?.cancel()
            rulesRequest?.cancel()
            rulesRequest = null
            _logs.value = null
            _rules.value = RulesState()
        }
        _preferences.value = current
        if (changedScope) refreshRules()
    }

    private fun readSettings(): MonitorSettings {
        val relay = RelayService.status()
        val requested = settings.enabled()
        val changing = requested != (relay.printer() != null) && monitorChangedAt != 0L &&
            SystemClock.elapsedRealtime() - monitorChangedAt < 5000
        return MonitorSettings(
            settings.printer(), relay, changing, requested, settings.qq().configured(),
            settings.qqVerified(), settings.qqCommandsEnabled(), settings.qqAiEnabled(),
            QqAiModel.installed(QqAiModel.file(app)), settings.soundEnabled(), previewing
        )
    }

    fun setListening(enabled: Boolean) {
        if (_preferences.value.monitorPending) return
        monitorChangedAt = SystemClock.elapsedRealtime()
        settings.setEnabled(enabled)
        if (!enabled) {
            RelayService.stop(app)
        } else if (!restartMonitor()) {
            settings.setEnabled(false)
            showNotice("启动监听失败，请检查应用的后台运行权限后重试")
        }
        refreshSettings()
    }

    private fun restartMonitor(): Boolean = try {
        RelayService.start(app)
        true
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }

    fun savePrinter(next: Settings.Printer): String? {
        val previous = settings.printerConnection()
        val saved = previous.manualSelection(next)
        if (previous == saved) return null
        if (_panel.value.command != null) return "请等待正在提交的指令完成"
        if (!settings.replacePrinter(previous, saved)) {
            refreshSettings()
            return "打印机连接刚更新，请确认后重新保存"
        }
        if (settings.enabled() && !restartMonitor()) {
            settings.replacePrinter(saved, previous)
            refreshSettings()
            return "系统暂时无法切换后台监听，请重试"
        }
        refreshSettings()
        showNotice("已保存打印机连接")
        return null
    }

    fun refreshPanel() {
        val printer = settings.printer()
        if (printer != _preferences.value.printer) refreshSettings()
        val before = _panel.value
        if (before.refreshing || before.command != null) return
        _panel.value = before.copy(refreshing = true)
        panelRequest = viewModelScope.launch {
            var failed = false
            val after = try {
                val data = runInterruptible(Dispatchers.IO) {
                    val panel = PrinterApi.readDashboard(printer)
                    if (before.panel == null || before.error != null) recovery.verifyDevice(printer)
                    panel
                }
                PanelState(panel = data, readAt = System.currentTimeMillis())
            } catch (e: IOException) {
                failed = true
                before.copy(refreshing = false, error = e.message ?: "无法读取打印机")
            } catch (_: IllegalArgumentException) {
                before.copy(refreshing = false, error = "打印机连接参数无效，请检查地址和 API Key")
            }
            if (printer != settings.printer()) {
                refreshSettings()
                return@launch
            }
            _panel.value = after
            if (failed && RelayService.status().printer() == null) {
                recovery.retry(printer) {
                    viewModelScope.isActive && _panel.value.error != null && RelayService.status().printer() == null
                }
            }
        }
    }

    fun printAction(
        printer: Settings.Printer,
        expected: PrinterApi.Panel,
        action: PrinterApi.Action
    ) {
        val live = _panel.value.panel
        if (live == null || printer != settings.printer() || expected.jobKey() != live.jobKey() ||
            !expected.allows(action) || !live.allows(action)
        ) {
            showNotice("当前任务或状态已变化，请刷新后重试")
            return
        }
        control(printer, action.label) { permitted -> PrinterApi.execute(printer, action, expected, permitted) }
    }

    fun setLight(printer: Settings.Printer, on: Boolean) {
        control(printer, if (on) "打开仓灯" else "关闭仓灯") { permitted ->
            PrinterApi.setLight(printer, on, permitted)
        }
    }

    fun setFan(printer: Settings.Printer, fan: U1Accessories.Fan, percent: Int) {
        control(printer, "设置" + fan.label) { permitted ->
            PrinterApi.setFan(printer, fan, percent, permitted)
        }
    }

    private fun control(
        printer: Settings.Printer,
        label: String,
        send: (() -> Boolean) -> Unit
    ) {
        val state = _panel.value
        if (!state.canControl || printer != settings.printer()) {
            showNotice("请确认打印机已连接并等待当前操作完成")
            return
        }
        panelRequest?.cancel()
        _panel.value = state.copy(refreshing = false, command = label)
        viewModelScope.launch {
            try {
                // Never retry a write with an ambiguous response. The next read shows its effect.
                runInterruptible(Dispatchers.IO) { send { printer == settings.printer() } }
                showNotice(label + "指令已提交")
            } catch (e: IOException) {
                showNotice(e.message ?: "指令结果待确认，请查看刷新后的状态")
            } catch (_: IllegalArgumentException) {
                showNotice("指令参数或打印机配置无效")
            } finally {
                // Require a new sample before another write, including when the first write times out.
                _panel.value = PanelState()
            }
            refreshPanel()
        }
    }

    fun loadHistory(reset: Boolean = false) {
        val current = _history.value
        if (current.loading || (!reset && current.page > 0 && !current.hasMore)) return
        val printer = settings.printer()
        val page = if (reset) 1 else current.page + 1
        _history.value = current.copy(loading = true, error = null)
        historyRequest = viewModelScope.launch {
            _history.value = try {
                val batch = runInterruptible(Dispatchers.IO) { PrinterHistory.read(printer, page) }
                val entries = if (reset) batch.entries() else current.entries + batch.entries()
                HistoryState(entries.distinctBy { it.job().key() }, page, batch.hasMore())
            } catch (e: IOException) {
                current.copy(loading = false, error = e.message ?: "无法读取打印记录", retryFromFirstPage = reset)
            } catch (_: IllegalArgumentException) {
                current.copy(
                    loading = false, error = "打印机连接参数无效，请检查地址和 API Key",
                    retryFromFirstPage = reset
                )
            }
        }
    }

    fun refreshLogs() {
        if (logsRequest?.isActive == true) return
        val scope = settings.printer().scope()
        logsRequest = viewModelScope.launch {
            _logs.value = runInterruptible(Dispatchers.IO) { journal.recent(scope) }
        }
    }

    fun refreshRules() {
        if (rulesRequest?.isActive == true) return
        val scope = settings.printer().scope()
        rulesRequest = viewModelScope.launch {
            _rules.value = try {
                val list = runInterruptible(Dispatchers.IO) { ruleStore.list(scope) }
                val runtime = RelayService.ruleStatus()?.takeIf { it.scope() == scope }
                RulesState(list, runtime, loaded = true)
            } catch (e: IllegalStateException) {
                _rules.value.copy(loaded = true, error = e.message ?: "无法读取事件规则")
            }
        }
    }

    suspend fun openRule(scope: String, id: String, version: String): EventRuleStore.Entry {
        checkScope(scope)
        return runInterruptible(Dispatchers.IO) { ruleStore.list(scope) }
            .firstOrNull { it.id() == id && it.version() == version }
            ?: error("规则已变化，请返回列表重新打开")
    }

    suspend fun saveRule(scope: String, original: EventRuleStore.Entry?, draft: EventRule) {
        checkScope(scope)
        runInterruptible(Dispatchers.IO) { ruleStore.save(scope, original, draft) }
        reloadRules()
    }

    suspend fun deleteRule(scope: String, original: EventRuleStore.Entry) {
        checkScope(scope)
        runInterruptible(Dispatchers.IO) { ruleStore.delete(scope, original) }
        reloadRules()
    }

    private fun reloadRules() {
        rulesRequest?.cancel()
        rulesRequest = null
        refreshRules()
    }

    suspend fun previewRuleMessage(
        scope: String,
        template: String,
        draft: EventRule,
        branch: EventRule.Branch
    ): String {
        checkScope(scope)
        val printer = settings.printer()
        if (draft.eventTriggered()) {
            val kind = draft.printEvents().firstOrNull()
                ?: throw IllegalArgumentException("请先选择要预览的打印事件")
            return RuleMessage.renderPrintEvent(template, draft, printer, PrintEvents.preview(kind), System.currentTimeMillis())
        }
        require(!RuleMessage.usesPrintEvent(template)) { "打印事件变量需要「打印事件」触发" }
        return runInterruptible(Dispatchers.IO) {
            val fields = RuleMessage.previewFields(template)
            val status = try {
                PrinterApi.readRuleStatus(printer, fields)
            } catch (_: IllegalArgumentException) {
                throw IOException("打印机连接参数无效")
            }
            RuleMessage.render(template, draft, branch, printer, status, System.currentTimeMillis())
        }
    }

    private fun checkScope(scope: String) {
        check(settings.printer().scope() == scope) { "打印机地址已变化，请返回规则列表" }
    }

    fun qqCredentials(): Settings.Qq = settings.qq()

    fun saveQq(qq: Settings.Qq) {
        settings.saveQq(qq)
        reloadQq()
        showNotice("QQ 已配对，发送测试通知即可验证")
    }

    fun setQqCommands(enabled: Boolean) {
        settings.setQqCommandsEnabled(enabled)
        reloadQq()
    }

    fun setQqAi(enabled: Boolean) {
        if (enabled && (!qqAiSupported || !QqAiModel.installed(QqAiModel.file(app)))) return
        settings.setQqAiEnabled(enabled)
        AppLog.i("QqAi", if (enabled) "端侧 AI 回复已开启" else "端侧 AI 回复已关闭")
        if (!enabled) RelayService.unloadQqModel()
        refreshSettings()
    }

    fun importQqAiModel(uri: Uri) {
        if (!qqAiSupported || _importingQqAi.value != null) return
        _importingQqAi.value = 0
        AppLog.i("QqAiModel", "开始导入端侧模型")
        viewModelScope.launch {
            try {
                runInterruptible(Dispatchers.IO) {
                    QqAiModel.importFile(app, uri) { _importingQqAi.value = it }
                }
                AppLog.i("QqAiModel", "端侧模型已校验并保存")
                showNotice("已导入 Qwen3.5-2B")
            } catch (e: IOException) {
                AppLog.w("QqAiModel", "端侧模型导入失败", e)
                showNotice(e.message ?: "导入模型失败")
            } catch (e: SecurityException) {
                AppLog.w("QqAiModel", "无法读取所选模型", e)
                showNotice("无法读取所选模型，请重新选择文件")
            } finally {
                _importingQqAi.value = null
                refreshSettings()
            }
        }
    }

    private fun reloadQq() {
        if (settings.enabled() && !restartMonitor()) {
            showNotice("后台监听暂时无法重连，请重新打开应用")
        }
        refreshSettings()
    }

    fun testQq() {
        val qq = settings.qq()
        if (!qq.configured() || _testingQq.value) return
        _testingQq.value = true
        viewModelScope.launch {
            try {
                runInterruptible(Dispatchers.IO) {
                    QqClient(qq).send("【U1】QQ 主动通知测试\n来自闲置安卓的打印通知服务。")
                }
                settings.setQqVerified(qq, true)
                showNotice("腾讯已接收测试通知，请在 QQ 机器人会话里确认")
            } catch (e: QqClient.Failure) {
                settings.setQqVerified(qq, false)
                showNotice(e.message ?: "腾讯未接受测试通知")
            } catch (_: IOException) {
                showNotice("暂时无法连接腾讯，请检查手机网络")
            } finally {
                _testingQq.value = false
                refreshSettings()
            }
        }
    }

    fun setSound(enabled: Boolean) {
        settings.setSoundEnabled(enabled)
        if (!enabled) sounds.stopEvents()
        refreshSettings()
    }

    fun previewSound(kind: PrintEvents.Kind) {
        if (previewing) return
        previewing = true
        refreshSettings()
        sounds.preview(kind) { error ->
            previewing = false
            refreshSettings()
            if (error.isNotEmpty()) showNotice(error)
        }
    }

    fun showNotice(text: String) {
        _notice.value = text
    }

    fun dismissNotice(text: String) {
        _notice.compareAndSet(text, null)
    }
}
