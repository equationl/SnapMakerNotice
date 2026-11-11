package com.equationl.klippernoti

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.launch

@Composable
internal fun ConditionSheet(
    existing: EventRule.Condition?,
    close: () -> Unit,
    save: (EventRule.Condition) -> Unit
) {
    var preset by remember {
        mutableStateOf(if (existing == null) EventRule.Preset.CHAMBER else existing.source().preset())
    }
    var metric by remember {
        mutableStateOf(existing?.source()?.fanMetric() ?: EventRule.FanMetric.OUTPUT)
    }
    var objectName by remember {
        mutableStateOf(existing?.source()?.`object`()?.takeIf { existing.source().preset() == null }.orEmpty())
    }
    var path by remember {
        mutableStateOf(existing?.source()?.path()?.takeIf { existing.source().preset() == null }.orEmpty())
    }
    var customType by remember {
        mutableStateOf(existing?.source()?.type()?.takeIf { existing.source().preset() == null } ?: EventRule.ValueType.NUMBER)
    }
    val source = preset?.source(if (preset?.fan != null) metric else null)
    val type = source?.type() ?: customType
    val comparisons = EventRule.Comparison.choices(type).toList()
    var comparison by remember(preset, metric, type) {
        mutableStateOf(
            existing?.comparison()?.takeIf {
                existing.source().preset() == preset && existing.source().type() == type &&
                    (existing.source().fanMetric() == null || existing.source().fanMetric() == metric)
            } ?: if (type == EventRule.ValueType.NUMBER) EventRule.Comparison.GE else EventRule.Comparison.EQ
        )
    }
    var value by remember(preset, metric, type) {
        mutableStateOf(existing?.valueText()?.takeIf {
            existing.source().preset() == preset && existing.source().type() == type &&
                (existing.source().fanMetric() == null || existing.source().fanMetric() == metric)
        }.orEmpty())
    }
    val isPrintState = preset == EventRule.Preset.PRINT_STATE
    val printState = value.takeIf { it in EventRule.Preset.PRINT_STATES } ?: EventRule.Preset.PRINT_STATES.first()
    val expectedBoolean = value != "false"
    var error by remember { mutableStateOf<String?>(null) }

    FormSheet(
        if (existing == null) "添加触发条件" else "编辑触发条件",
        close, "确定",
        onConfirm = {
            try {
                val field = source ?: EventRule.Source(null, objectName, path, customType)
                val expected = when (type) {
                    EventRule.ValueType.NUMBER -> value.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
                        ?: throw IllegalArgumentException("请填写数字比较值")
                    EventRule.ValueType.BOOLEAN -> expectedBoolean
                    EventRule.ValueType.TEXT -> if (isPrintState) printState else value
                }
                save(EventRule.Condition(field, comparison, expected))
            } catch (e: IllegalArgumentException) {
                error = e.message ?: "条件无效"
            }
        }
    ) {
        ChoiceField(
            "监测字段", preset, EventRule.Preset.entries + listOf(null),
            { it?.label ?: "自定义 Moonraker 字段" }
        ) { preset = it }
        if (preset?.fan != null) {
            ChoiceField("风扇数据", metric, EventRule.FanMetric.entries, { it.label }) { metric = it }
        }
        if (preset == null) {
            RuleTextField("对象名称", objectName, { objectName = it }, "temperature_sensor cavity")
            RuleTextField("字段路径", path, { path = it }, "temperature 或 exhaust_fan.speed")
            ChoiceField("数据类型", customType, EventRule.ValueType.entries, { it.label }) { customType = it }
        }
        ChoiceField("比较方式", comparison, comparisons, { it.label }) { comparison = it }
        when {
            isPrintState -> ChoiceField(
                "打印状态", printState, EventRule.Preset.PRINT_STATES, PrintEvents::label
            ) { value = it }
            type == EventRule.ValueType.BOOLEAN -> ChoiceField("比较值", expectedBoolean, listOf(true, false), {
                if (source?.fanMetric() == EventRule.FanMetric.STATE) {
                    if (it) "开启" else "关闭"
                } else if (it) "是（true）" else "否（false）"
            }) { value = it.toString() }
            else -> {
                val unit = source?.unit()?.trim().orEmpty()
                RuleTextField(
                    if (unit.isEmpty()) "比较值" else "比较值（$unit）", value, { value = it },
                    keyboard = if (type == EventRule.ValueType.NUMBER) KeyboardType.Decimal else KeyboardType.Text
                )
            }
        }
        error?.let { FormError(it) }
    }
}

@Composable
internal fun RuleActionSheet(
    existing: EventRule.Action?,
    eventTriggered: Boolean,
    close: () -> Unit,
    save: (EventRule.Action) -> Unit,
    preview: suspend (String) -> String
) {
    val adjustable = U1Accessories.Fan.entries.filter { it.adjustable() }
    var type by remember { mutableStateOf(existing?.type() ?: EventRule.ActionType.FAN) }
    var fan by remember {
        mutableStateOf(if (existing?.type() == EventRule.ActionType.FAN) existing.fan() else adjustable.first())
    }
    var percent by remember {
        mutableStateOf(if (existing?.type() == EventRule.ActionType.FAN) existing.percent().toString() else "")
    }
    var script by remember {
        mutableStateOf(existing?.argument()?.takeIf { existing.type() == EventRule.ActionType.GCODE }.orEmpty())
    }
    var sound by remember {
        val existingSound = existing?.takeIf { it.type() == EventRule.ActionType.PLAY_SOUND }?.soundKind(null)
        mutableStateOf(if (eventTriggered) existingSound else existingSound ?: PrintEvents.Kind.COMPLETED)
    }
    var message by remember {
        val template = existing?.argument()?.takeIf { existing.type() == EventRule.ActionType.QQ_MESSAGE }
            ?: if (eventTriggered) RuleMessage.PRINT_EVENT_BODY
            else "{{规则名称}} · {{触发分支}}\n仓温 {{仓温}}\n时间 {{时间}}"
        mutableStateOf(TextFieldValue(template, TextRange(template.length)))
    }
    val variables = remember(eventTriggered) {
        RuleMessage.VARIABLES.filter {
            if (eventTriggered) it.source() == null else it.group() != RuleMessage.PRINT_EVENT_GROUP
        }
    }
    var variablePicker by remember { mutableStateOf(false) }
    var variableGroup by remember {
        mutableStateOf(if (eventTriggered) RuleMessage.PRINT_EVENT_GROUP else variables.first().group())
    }
    var selectedVariable by remember(variableGroup) {
        mutableStateOf(variables.firstOrNull { it.group() == variableGroup })
    }
    var customObject by remember { mutableStateOf("") }
    var customPath by remember { mutableStateOf("") }
    var previewText by remember { mutableStateOf<String?>(null) }
    var previewing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun insert(token: String) {
        val start = message.selection.min
        val end = message.selection.max
        message = TextFieldValue(message.text.replaceRange(start, end, token), TextRange(start + token.length))
        previewText = null
        variablePicker = false
        error = null
    }

    FormSheet(
        if (existing == null) "添加动作" else "编辑动作",
        close, "确定",
        onConfirm = {
            try {
                val action = when (type) {
                    EventRule.ActionType.FAN -> EventRule.Action.fan(fan, percent.trim().toIntOrNull()
                        ?: throw IllegalArgumentException("请填写 0～100 的整数"))
                    EventRule.ActionType.GCODE -> EventRule.Action(type, script, 0)
                    EventRule.ActionType.QQ_MESSAGE -> {
                        require(eventTriggered || !RuleMessage.usesPrintEvent(message.text)) {
                            "打印事件变量需要「打印事件」触发"
                        }
                        EventRule.Action(type, message.text, 0)
                    }
                    EventRule.ActionType.PLAY_SOUND -> EventRule.Action.sound(sound)
                    else -> EventRule.Action(type, "", 0)
                }
                save(action)
            } catch (e: IllegalArgumentException) {
                error = e.message ?: "动作无效"
            }
        }
    ) {
        ChoiceField("操作", type, EventRule.ActionType.entries, { it.label }) {
            type = it
            error = null
        }
        when (type) {
            EventRule.ActionType.FAN -> {
                ChoiceField("风扇", fan, adjustable, { it.label }) { fan = it }
                RuleTextField("输出百分比（0～100）", percent, { percent = it }, keyboard = KeyboardType.Number)
            }
            EventRule.ActionType.GCODE -> RuleTextField("G-code 或宏", script, { script = it }, multiline = true)
            EventRule.ActionType.PLAY_SOUND -> {
                val options: List<PrintEvents.Kind?> =
                    if (eventTriggered) listOf(null) + PrintEvents.Kind.entries else PrintEvents.Kind.entries
                ChoiceField("提示音", sound, options, { it?.label ?: "跟随打印事件" }) { sound = it }
                Muted("播放受「设置 → 本机提示音」控制。")
            }
            EventRule.ActionType.QQ_MESSAGE -> {
                OutlinedTextField(
                    message, { message = it; previewText = null },
                    Modifier.fillMaxWidth(), label = { Text("通知内容") }, minLines = 3, maxLines = 7
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton({ variablePicker = !variablePicker }) {
                        Text(if (variablePicker) "收起变量" else "插入变量")
                    }
                    TextButton(
                        onClick = {
                            val template = message.text
                            previewing = true
                            error = null
                            scope.launch {
                                try {
                                    val rendered = preview(template)
                                    if (message.text == template) previewText = rendered
                                } catch (e: IllegalArgumentException) {
                                    error = e.message ?: "通知内容无效"
                                } catch (e: IllegalStateException) {
                                    error = e.message ?: "无法预览消息"
                                } catch (_: IOException) {
                                    error = "无法读取预览数据，请检查打印机连接"
                                } finally {
                                    previewing = false
                                }
                            }
                        },
                        enabled = !previewing
                    ) { Text(if (previewing) "读取中…" else "预览消息") }
                }
                if (variablePicker) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val groups = variables.map { it.group() }.distinct() +
                            if (eventTriggered) emptyList() else listOf("自定义字段")
                        ChoiceField("变量类别", variableGroup, groups, { it }) { variableGroup = it }
                        val variable = selectedVariable
                        if (variable == null) {
                            RuleTextField("对象名称", customObject, { customObject = it })
                            RuleTextField("字段路径", customPath, { customPath = it })
                        } else {
                            val options = variables.filter { it.group() == variableGroup }
                            ChoiceField("变量", variable, options, { it.name() }) { selectedVariable = it }
                        }
                        FilledTonalButton({
                            try {
                                insert(variable?.token() ?: RuleMessage.customToken(customObject, customPath))
                            } catch (e: IllegalArgumentException) {
                                error = e.message ?: "字段路径无效"
                            }
                        }) { Text("插入到消息") }
                    }
                }
                previewText?.let {
                    InsetDivider()
                    SectionTitle(if (eventTriggered) "示例事件预览" else "消息预览")
                    Text(it)
                }
            }
            else -> Unit
        }
        error?.let { FormError(it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ChoiceField(
    caption: String,
    value: T,
    options: List<T>,
    label: (T) -> String,
    select: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }) {
        OutlinedTextField(
            value = label(value), onValueChange = {},
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
            readOnly = true, label = { Text(caption) }, singleLine = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) }
        )
        ExposedDropdownMenu(open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 300.dp)) {
            options.forEach { item ->
                DropdownMenuItem({ Text(label(item)) }, { select(item); open = false })
            }
        }
    }
}

@Composable
private fun RuleTextField(
    caption: String,
    text: String,
    change: (String) -> Unit,
    hint: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    multiline: Boolean = false
) {
    OutlinedTextField(
        text, change, Modifier.fillMaxWidth(), label = { Text(caption) },
        placeholder = if (hint == null) null else ({ Text(hint) }),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        singleLine = !multiline, minLines = if (multiline) 3 else 1, maxLines = if (multiline) 7 else 1
    )
}

@Composable
private fun FormError(message: String) {
    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}
