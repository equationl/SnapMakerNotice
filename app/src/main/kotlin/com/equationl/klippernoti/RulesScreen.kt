package com.equationl.klippernoti

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun RulesScreen(
    model: MonitorViewModel,
    open: (EventRuleStore.Entry?) -> Unit
) {
    val rules by model.rules.collectAsStateWithLifecycle()
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var updating by remember { mutableStateOf<String?>(null) }
    WhileVisible(1500, model::refreshRules)

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = 680.dp)) {
            PageHeader("自动化", prefs.printer.addressLabel()) {
                FilledTonalButton({ open(null) }, enabled = rules.error == null && updating == null) {
                    Text("新建规则")
                }
            }
        }
        LazyColumn(
            Modifier.widthIn(max = 680.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                SectionCard {
                    ActionRow(
                        if (rules.runtime != null) "规则引擎运行中" else "规则引擎待命",
                        rules.runtime?.detail() ?: "开启后台监听后执行已启用的规则",
                        Glyph.Rule
                    )
                }
            }
            if (!rules.loaded) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            rules.error?.let { message ->
                item {
                    SectionCard {
                        SectionTitle("无法读取规则")
                        Muted(message)
                        TextButton(model::refreshRules) { Text("重试") }
                    }
                }
            }
            items(rules.entries, key = { it.id() }) { entry ->
                val rule = entry.rule()
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            rule.name(), Modifier.weight(1f).clickable(enabled = updating == null) { open(entry) },
                            style = MaterialTheme.typography.titleMedium
                        )
                        Switch(
                            checked = rule.enabled(),
                            enabled = updating == null && rules.error == null,
                            onCheckedChange = { checked ->
                                updating = entry.id()
                                scope.launch {
                                    try {
                                        model.saveRule(prefs.printer.scope(), entry, rule.withEnabled(checked))
                                    } catch (e: IllegalStateException) {
                                        model.showNotice(e.message ?: "无法更新规则")
                                        model.refreshRules()
                                    } finally {
                                        updating = null
                                    }
                                }
                            },
                            modifier = Modifier.semantics { contentDescription = "启用规则 ${rule.name()}" }
                        )
                    }
                    Text(
                        rule.conditionSummary(), maxLines = 3, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    RuleBranchSummary(if (rule.eventTriggered()) "触发时" else "成立", rule.whenTrue())
                    RuleBranchSummary("否则", rule.otherwise())
                    if (!rule.eventTriggered() && rule.enabled() && rules.runtime != null) {
                        val current = rules.runtime?.evaluations()?.get(entry.version())
                        Muted(when (current) {
                            EventRule.Branch.MATCHED -> "当前条件成立"
                            EventRule.Branch.OTHERWISE -> "当前条件不成立"
                            EventRule.Branch.UNKNOWN -> "等待有效字段"
                            null -> "等待判断"
                        })
                    }
                    entry.run()?.let { run ->
                        Muted(DateFormat.format("MM-dd HH:mm", run.at()).toString() + " · " + run.detail())
                    }
                    TextButton({ open(entry) }, enabled = updating == null) { Text("编辑规则") }
                }
            }
            if (rules.loaded && rules.error == null && rules.entries.isEmpty()) {
                item { SectionCard { SectionTitle("暂无自动化规则") } }
            }
        }
    }
}

@Composable
private fun RuleBranchSummary(label: String, actions: List<EventRule.Action>) {
    if (actions.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        StatusTag(label)
        Text(
            actions.joinToString(" → ") { it.describe() }, color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
    }
}

private data class RuleDraft(
    val name: String,
    val enabled: Boolean,
    val groups: List<List<EventRule.Condition>>,
    val matched: List<EventRule.Action>,
    val otherwise: List<EventRule.Action>,
    val printEvents: Set<PrintEvents.Kind>?
) {
    constructor(rule: EventRule) : this(
        rule.name(), rule.enabled(), rule.groups(), rule.whenTrue(), rule.otherwise(), rule.printEvents()
    )

    fun toRule() = if (printEvents == null) EventRule(name, enabled, groups, matched, otherwise)
        else EventRule(name, enabled, emptyList(), matched, emptyList(), printEvents)

    fun actions(branch: EventRule.Branch) = if (branch == EventRule.Branch.MATCHED) matched else otherwise

    fun withActions(branch: EventRule.Branch, actions: List<EventRule.Action>) =
        if (branch == EventRule.Branch.MATCHED) copy(matched = actions) else copy(otherwise = actions)
}

private val DraftSaver = Saver<RuleDraft, String>(
    save = { EventRule(it.name, it.enabled, it.groups, it.matched, it.otherwise, it.printEvents).json().toString() },
    restore = { RuleDraft(EventRule.from(JSONObject(it))) }
)

private data class ConditionEdit(val group: Int?, val index: Int?)
private data class ActionEdit(val branch: EventRule.Branch, val index: Int?)

@Composable
internal fun RuleEditorScreen(
    model: MonitorViewModel,
    id: String?,
    version: String?,
    onBack: () -> Unit
) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val printerScope = rememberSaveable { prefs.printer.scope() }
    var original by remember { mutableStateOf<EventRuleStore.Entry?>(null) }
    var loaded by remember { mutableStateOf(id == null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id, version, printerScope) {
        if (id != null && version != null) {
            try {
                original = model.openRule(printerScope, id, version)
            } catch (e: IllegalStateException) {
                error = e.message ?: "无法打开规则"
            }
            loaded = true
        }
    }
    if (loaded && error == null) {
        val startingRule = original?.rule() ?: EventRule("", false, emptyList(), emptyList(), emptyList())
        RuleEditorForm(model, printerScope, original, startingRule, onBack)
    } else {
        Column(Modifier.fillMaxSize()) {
            PageHeader("编辑规则", onBack = onBack)
            if (loaded) Muted(error.orEmpty(), Modifier.padding(16.dp))
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun RuleEditorForm(
    model: MonitorViewModel,
    printerScope: String,
    original: EventRuleStore.Entry?,
    startingRule: EventRule,
    onBack: () -> Unit
) {
    val initial = remember(startingRule) { RuleDraft(startingRule) }
    var draft by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf(initial) }
    var conditionEdit by remember { mutableStateOf<ConditionEdit?>(null) }
    var actionEdit by remember { mutableStateOf<ActionEdit?>(null) }
    var discard by rememberSaveable { mutableStateOf(false) }
    var delete by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun leave() {
        if (busy) return
        if (draft != initial) discard = true else onBack()
    }
    BackHandler(enabled = busy || draft != initial) { leave() }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = 680.dp)) {
            PageHeader(if (original == null) "新建规则" else "编辑规则", onBack = ::leave) {
                Button(
                    onClick = {
                        error = null
                        busy = true
                        val rule = draft.toRule()
                        scope.launch {
                            try {
                                model.saveRule(printerScope, original, rule)
                                model.showNotice("规则已保存")
                                onBack()
                            } catch (e: IllegalArgumentException) {
                                error = e.message ?: "规则内容无效"
                            } catch (e: IllegalStateException) {
                                error = e.message ?: "无法保存规则"
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = !busy
                ) { Text(if (busy) "保存中…" else "保存") }
            }
        }
        if (error != null) Text(
            error.orEmpty(), Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium
        )
        Column(
            Modifier.widthIn(max = 680.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionCard {
                OutlinedTextField(
                    draft.name, { draft = draft.copy(name = it) },
                    Modifier.fillMaxWidth(), label = { Text("规则名称") }, singleLine = true
                )
                ActionRow("启用规则") {
                    Switch(
                        draft.enabled, { draft = draft.copy(enabled = it) },
                        modifier = Modifier.semantics { contentDescription = "启用规则" }
                    )
                }
                if (draft.enabled && draft.printEvents == null) {
                    Muted("规则首次启用或修改条件、动作后，会按当时的条件结果执行。")
                }
            }
            RuleTriggerPicker(draft.printEvents) { draft = draft.copy(printEvents = it) }
            if (draft.printEvents == null) SectionCard {
                SectionTitle("触发条件", Glyph.Rule)
                if (draft.groups.isNotEmpty()) Muted("组内全部满足，任一组满足即可触发。")
                draft.groups.forEachIndexed { groupIndex, group ->
                    if (groupIndex != 0) {
                        InsetDivider()
                        StatusTag("或")
                    }
                    group.forEachIndexed { index, condition ->
                        EditableRuleRow(
                            condition.describe(),
                            edit = { conditionEdit = ConditionEdit(groupIndex, index) },
                            remove = {
                                draft = draft.copy(groups = draft.groups.mapIndexed { i, list ->
                                    if (i == groupIndex) list.filterIndexed { j, _ -> j != index } else list
                                }.filter { it.isNotEmpty() })
                            }
                        )
                    }
                    AddButton("在本组添加条件", { conditionEdit = ConditionEdit(groupIndex, null) })
                }
                if (draft.groups.isEmpty()) {
                    AddButton("添加条件", { conditionEdit = ConditionEdit(null, null) })
                } else {
                    FilledTonalButton({ conditionEdit = ConditionEdit(null, null) }) { Text("添加「或」条件组") }
                }
            }
            val branches = if (draft.printEvents == null) listOf(EventRule.Branch.MATCHED, EventRule.Branch.OTHERWISE)
                else listOf(EventRule.Branch.MATCHED)
            branches.forEach { branch ->
                val actions = draft.actions(branch)
                SectionCard {
                    SectionTitle(when {
                        draft.printEvents != null -> "事件触发时"
                        branch == EventRule.Branch.MATCHED -> "条件成立时"
                        else -> "否则"
                    })
                    actions.forEachIndexed { index, action ->
                        EditableRuleRow(
                            action.describe(),
                            edit = { actionEdit = ActionEdit(branch, index) },
                            remove = { draft = draft.withActions(branch, actions.filterIndexed { i, _ -> i != index }) }
                        )
                    }
                    AddButton("添加动作", { actionEdit = ActionEdit(branch, null) })
                }
            }
            if (original != null) TextButton({ delete = true }, enabled = !busy) {
                Text("删除规则", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    conditionEdit?.let { target ->
        val group = target.group?.let { draft.groups[it] }
        ConditionSheet(
            existing = target.index?.let { group?.get(it) },
            close = { conditionEdit = null },
            save = { value ->
                val next = if (group == null) draft.groups + listOf(listOf(value))
                else draft.groups.mapIndexed { i, list ->
                    if (i == target.group) list.withItem(target.index, value) else list
                }
                draft = draft.copy(groups = next)
                conditionEdit = null
            }
        )
    }
    actionEdit?.let { target ->
        val actions = draft.actions(target.branch)
        RuleActionSheet(
            existing = target.index?.let { actions[it] },
            eventTriggered = draft.printEvents != null,
            close = { actionEdit = null },
            save = { action ->
                draft = draft.withActions(target.branch, actions.withItem(target.index, action))
                actionEdit = null
            },
            preview = { template -> model.previewRuleMessage(printerScope, template, draft.toRule(), target.branch) }
        )
    }
    if (discard) {
        AlertDialog(
            onDismissRequest = { discard = false },
            title = { Text("放弃未保存的修改？") },
            confirmButton = { TextButton(onBack) { Text("放弃修改") } },
            dismissButton = { TextButton({ discard = false }) { Text("继续编辑") } }
        )
    }
    if (delete && original != null) {
        AlertDialog(
            onDismissRequest = { delete = false },
            title = { Text("删除规则？") },
            text = { Text(original.rule().name()) },
            confirmButton = {
                TextButton({
                    delete = false
                    busy = true
                    scope.launch {
                        try {
                            model.deleteRule(printerScope, original)
                            model.showNotice("规则已删除")
                            onBack()
                        } catch (e: IllegalStateException) {
                            error = e.message ?: "无法删除规则"
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ delete = false }) { Text("取消") } }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleTriggerPicker(kinds: Set<PrintEvents.Kind>?, change: (Set<PrintEvents.Kind>?) -> Unit) {
    SectionCard {
        SectionTitle("触发方式", Glyph.Rule)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = kinds == null, onClick = { change(null) },
                shape = SegmentedButtonDefaults.itemShape(0, 2), label = { Text("监测字段") }
            )
            SegmentedButton(
                selected = kinds != null, onClick = { if (kinds == null) change(emptySet()) },
                shape = SegmentedButtonDefaults.itemShape(1, 2), label = { Text("打印事件") }
            )
        }
        if (kinds != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrintEvents.Kind.entries.forEach { kind ->
                    val selected = kind in kinds
                    FilterChip(
                        selected, onClick = { change(if (selected) kinds - kind else kinds + kind) },
                        label = { Text(kind.label) }
                    )
                }
            }
        }
    }
}

@Composable
private fun EditableRuleRow(summary: String, edit: () -> Unit, remove: () -> Unit) {
    ActionRow(summary, onClick = edit) {
        IconButton(remove) { Icon(Icons.Default.Delete, "移除 $summary", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

private fun <T> List<T>.withItem(index: Int?, value: T): List<T> =
    if (index == null) this + value else mapIndexed { i, item -> if (i == index) value else item }
