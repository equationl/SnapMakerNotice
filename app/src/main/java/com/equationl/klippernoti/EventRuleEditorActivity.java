package com.equationl.klippernoti;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.equationl.klippernoti.EventRule.Action;
import com.equationl.klippernoti.EventRule.ActionType;
import com.equationl.klippernoti.EventRule.Comparison;
import com.equationl.klippernoti.EventRule.Condition;
import com.equationl.klippernoti.EventRule.FanMetric;
import com.equationl.klippernoti.EventRule.Preset;
import com.equationl.klippernoti.EventRule.Source;
import com.equationl.klippernoti.EventRule.ValueType;
import com.equationl.klippernoti.U1Accessories.Fan;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import org.json.JSONException;
import org.json.JSONObject;

public final class EventRuleEditorActivity extends Activity {
    private static final int TEXT = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
    private static final int DECIMAL = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
            | InputType.TYPE_NUMBER_FLAG_SIGNED;
    private static final Preset[] PRESETS = Preset.values();
    private static final ValueType[] VALUE_TYPES = ValueType.values();
    private static final FanMetric[] FAN_METRICS = FanMetric.values();
    private static final ActionType[] ACTION_TYPES = ActionType.values();
    private static final Fan[] FANS = Arrays.stream(Fan.values()).filter(Fan::adjustable).toArray(Fan[]::new);

    private final List<List<Condition>> groups = new ArrayList<>();
    private final List<Action> whenTrue = new ArrayList<>();
    private final List<Action> otherwise = new ArrayList<>();
    private final ExecutorService previews = Executors.newSingleThreadExecutor();
    private EventRuleViews ui;
    private EventRuleStore store;
    private Settings settings;
    private String scope;
    private EventRuleStore.Entry original;
    private EditText name;
    private Switch enabled;
    private LinearLayout conditionRows;

    static Intent intent(Context context, String scope, EventRuleStore.Entry entry, boolean sample) {
        Intent intent = new Intent(context, EventRuleEditorActivity.class).putExtra("scope", scope)
                .putExtra("sample", sample);
        if (entry != null) intent.putExtra("id", entry.id()).putExtra("version", entry.version());
        return intent;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = new EventRuleViews(this);
        settings = new Settings(this);
        store = new EventRuleStore(this);
        scope = getIntent().getStringExtra("scope");
        try {
            checkPrinter();
            EventRule draft = initialRule();
            String restored = saved == null ? null : saved.getString("draft");
            if (restored != null) draft = EventRule.from(new JSONObject(restored));
            createScreen(draft);
        } catch (JSONException | IllegalArgumentException | IllegalStateException e) {
            showError(e.getMessage());
            finish();
        }
    }

    private void checkPrinter() {
        if (!settings.printer().scope().equals(scope)) {
            throw new IllegalStateException("打印机地址已变化，请重新打开事件管理");
        }
    }

    private EventRule initialRule() {
        String id = getIntent().getStringExtra("id");
        if (id != null) {
            String version = getIntent().getStringExtra("version");
            for (EventRuleStore.Entry entry : store.list(scope)) {
                if (entry.id().equals(id) && entry.version().equals(version)) {
                    original = entry;
                    return entry.rule();
                }
            }
            throw new IllegalStateException("规则已变化，请重新打开");
        }
        if (getIntent().getBooleanExtra("sample", false)) {
            Condition threshold = new Condition(Preset.CHAMBER.source(), Comparison.GE, 55);
            return new EventRule("仓温联动外排", false,
                    Collections.singletonList(Collections.singletonList(threshold)),
                    Collections.singletonList(Action.fan(Fan.EXHAUST, 50)),
                    Collections.singletonList(Action.fan(Fan.EXHAUST, 0)));
        }
        return new EventRule("", false, Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
    }

    private void createScreen(EventRule draft) {
        for (List<Condition> group : draft.groups()) groups.add(new ArrayList<>(group));
        whenTrue.addAll(draft.whenTrue());
        otherwise.addAll(draft.otherwise());

        LinearLayout root = ui.screen();
        LinearLayout toolbar = ui.column(0);
        toolbar.setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(6));
        ui.add(toolbar, ui.pair(ui.button("‹ 返回规则", false, this::finish),
                ui.button("保存规则", true, this::save)), 0);
        ui.add(root, toolbar, 0);

        LinearLayout page = ui.scroll(root);
        page.setFocusableInTouchMode(true);
        ui.add(page, ui.heading(original == null ? "新建规则" : "编辑规则", 26), 0);
        LinearLayout details = ui.card();
        name = ui.field(details, "规则名称", draft.name(), InputType.TYPE_CLASS_TEXT, false);
        enabled = new Switch(this);
        enabled.setText("启用规则");
        enabled.setChecked(draft.enabled());
        enabled.setMinHeight(ui.dp(48));
        ui.add(details, enabled, 4);
        ui.add(details, ui.body("启用或修改条件、动作后，按首次读到的结果执行，之后在结果切换时执行。"), 0);
        ui.add(page, details, 12);

        LinearLayout conditions = ui.card();
        ui.add(conditions, ui.heading("触发条件", 18), 0);
        ui.add(conditions, ui.body("组内是「且」，组与组之间是「或」。"), 5);
        conditionRows = ui.column(0);
        ui.add(conditions, conditionRows, 4);
        renderConditions();
        ui.add(page, conditions, 12);

        addBranch(page, "条件成立时", "添加成立动作", whenTrue);
        addBranch(page, "否则", "添加否则动作", otherwise);
        page.requestFocus();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (name != null) out.putString("draft", draft().json().toString());
    }

    @Override protected void onDestroy() {
        previews.shutdownNow();
        super.onDestroy();
    }

    private EventRule draft() {
        return new EventRule(name.getText().toString(), enabled.isChecked(), groups, whenTrue, otherwise);
    }

    private void save() {
        try {
            checkPrinter();
            store.save(scope, original, draft());
            finish();
        } catch (IllegalArgumentException | IllegalStateException e) {
            showError(e.getMessage());
        }
    }

    private void renderConditions() {
        conditionRows.removeAllViews();
        for (int i = 0; i < groups.size(); i++) {
            List<Condition> group = groups.get(i);
            if (groups.size() > 1 || group.size() > 1) {
                ui.add(conditionRows, ui.heading(i == 0 ? "全部满足" : "或 · 全部满足", 14), 10);
            }
            for (int j = 0; j < group.size(); j++) {
                int index = j;
                Condition condition = group.get(index);
                ui.add(conditionRows, editRow(condition.describe(), () -> editCondition(condition, value -> {
                    group.set(index, value);
                    renderConditions();
                }), () -> {
                    group.remove(index);
                    if (group.isEmpty()) groups.remove(group);
                    renderConditions();
                }), 6);
            }
            ui.add(conditionRows, ui.button("添加条件", false, () -> editCondition(null, value -> {
                group.add(value);
                renderConditions();
            })), 6);
        }
        String title = groups.isEmpty() ? "添加条件" : "添加「或」条件组";
        ui.add(conditionRows, ui.button(title, false, () -> editCondition(null, value -> {
            groups.add(new ArrayList<>(Collections.singletonList(value)));
            renderConditions();
        })), 6);
    }

    private void addBranch(LinearLayout page, String title, String addLabel, List<Action> actions) {
        EventRule.Branch branch = actions == whenTrue ? EventRule.Branch.MATCHED : EventRule.Branch.OTHERWISE;
        LinearLayout card = ui.card();
        ui.add(card, ui.heading(title, 18), 0);
        LinearLayout rows = ui.column(0);
        ui.add(card, rows, 3);
        renderActions(rows, actions, branch);
        ui.add(card, ui.button(addLabel, false, () -> editAction(null, value -> {
            actions.add(value);
            renderActions(rows, actions, branch);
        }, branch)), 6);
        ui.add(page, card, 12);
    }

    private void renderActions(LinearLayout rows, List<Action> actions, EventRule.Branch branch) {
        rows.removeAllViews();
        for (int i = 0; i < actions.size(); i++) {
            int index = i;
            Action action = actions.get(index);
            ui.add(rows, editRow(action.describe(), () -> editAction(action, value -> {
                actions.set(index, value);
                renderActions(rows, actions, branch);
            }, branch), () -> {
                actions.remove(index);
                renderActions(rows, actions, branch);
            }), 6);
        }
    }

    private LinearLayout editRow(String summary, Runnable edit, Runnable remove) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Button change = ui.button(summary, false, edit);
        change.setContentDescription("编辑 " + summary);
        change.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        change.setMaxLines(3);
        change.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(0, -2, 1);
        wide.setMarginEnd(ui.dp(6));
        row.addView(change, wide);
        Button delete = ui.button("删除", false, remove);
        delete.setContentDescription("删除 " + summary);
        row.addView(delete, new LinearLayout.LayoutParams(ui.dp(64), -2));
        return row;
    }

    private void editCondition(Condition existing, Consumer<Condition> accept) {
        ConditionForm form = new ConditionForm(existing);
        showForm(existing == null ? "添加触发条件" : "编辑触发条件", form.body,
                () -> accept.accept(form.read()));
    }

    private void editAction(Action existing, Consumer<Action> accept, EventRule.Branch branch) {
        LinearLayout form = ui.column(20);
        ActionType initial = existing == null ? ActionType.FAN : existing.type();
        Spinner action = ui.picker(form, "操作", Arrays.stream(ACTION_TYPES).map(type -> type.label)
                .toArray(String[]::new));
        action.setSelection(initial.ordinal());

        LinearLayout fanFields = ui.column(0);
        ui.add(form, fanFields, 0);
        Spinner fan = ui.picker(fanFields, "风扇", Arrays.stream(FANS).map(value -> value.label)
                .toArray(String[]::new));
        if (initial == ActionType.FAN && existing != null) {
            fan.setSelection(Arrays.asList(FANS).indexOf(existing.fan()));
        }
        EditText percent = ui.field(fanFields, "转速（0～100%）",
                initial == ActionType.FAN && existing != null ? Integer.toString(existing.percent()) : "",
                InputType.TYPE_CLASS_NUMBER, false);

        LinearLayout scriptFields = ui.column(0);
        ui.add(form, scriptFields, 0);
        EditText script = ui.field(scriptFields, "G-code 或宏",
                initial == ActionType.GCODE ? existing.argument() : "", TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE,
                true);
        script.setTypeface(Typeface.MONOSPACE);
        script.setMinLines(3);
        script.setMaxLines(7);
        script.setGravity(Gravity.TOP | Gravity.START);

        LinearLayout messageFields = ui.column(0);
        ui.add(form, messageFields, 0);
        EditText message = ui.field(messageFields, "通知内容",
                initial == ActionType.QQ_MESSAGE ? existing.argument()
                        : "{{规则名称}} · {{触发分支}}\n仓温 {{仓温}}\n时间 {{时间}}",
                TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, true);
        message.setMinLines(4);
        message.setMaxLines(8);
        message.setGravity(Gravity.TOP | Gravity.START);
        message.setSelection(message.length());
        ui.add(messageFields, ui.body("发送给首页配对的 QQ，预设读数自带单位，取触发时的值。"), 4);
        TextView preview = ui.body("");
        preview.setVisibility(View.GONE);
        Button previewButton = ui.button("预览消息", false, () -> previewMessage(message, branch, preview));
        ui.add(messageFields, ui.pair(ui.button("插入变量", false, () -> chooseVariable(message)),
                previewButton), 8);
        ui.add(messageFields, preview, 8);

        Runnable update = () -> {
            ActionType type = ACTION_TYPES[action.getSelectedItemPosition()];
            fanFields.setVisibility(type == ActionType.FAN ? View.VISIBLE : View.GONE);
            scriptFields.setVisibility(type == ActionType.GCODE ? View.VISIBLE : View.GONE);
            messageFields.setVisibility(type == ActionType.QQ_MESSAGE ? View.VISIBLE : View.GONE);
        };
        update.run();
        ui.onSelection(action, update);
        showForm(existing == null ? "添加动作" : "编辑动作", form, () -> {
            ActionType type = ACTION_TYPES[action.getSelectedItemPosition()];
            if (type == ActionType.FAN) {
                int speed;
                try {
                    speed = Integer.parseInt(percent.getText().toString().trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("请填写 0～100 的整数");
                }
                accept.accept(Action.fan(FANS[fan.getSelectedItemPosition()], speed));
            } else {
                String argument = switch (type) {
                    case GCODE -> script.getText().toString();
                    case QQ_MESSAGE -> message.getText().toString();
                    default -> "";
                };
                accept.accept(new Action(type, argument, 0));
            }
        });
    }

    private void chooseVariable(EditText message) {
        List<String> groups = new ArrayList<>();
        for (RuleMessage.Variable variable : RuleMessage.VARIABLES) {
            if (!groups.contains(variable.group())) groups.add(variable.group());
        }
        groups.add("自定义字段");
        new AlertDialog.Builder(this).setTitle("插入变量")
                .setItems(groups.toArray(new String[0]), (dialog, which) -> {
                    String group = groups.get(which);
                    if (group.equals("自定义字段")) {
                        customVariable(message);
                        return;
                    }
                    List<RuleMessage.Variable> variables = new ArrayList<>();
                    for (RuleMessage.Variable variable : RuleMessage.VARIABLES) {
                        if (group.equals(variable.group())) variables.add(variable);
                    }
                    String[] labels = variables.stream().map(RuleMessage.Variable::name).toArray(String[]::new);
                    new AlertDialog.Builder(this).setTitle(group).setItems(labels, (picker, index) ->
                            insertVariable(message, variables.get(index).token())).setNegativeButton("取消", null).show();
                }).setNegativeButton("取消", null).show();
    }

    private void customVariable(EditText message) {
        LinearLayout form = ui.column(20);
        EditText object = ui.field(form, "对象名称", "", TEXT, false);
        object.setHint("temperature_sensor cavity");
        EditText path = ui.field(form, "字段路径", "", TEXT, false);
        path.setHint("temperature 或 exhaust_fan.speed");
        showForm("插入自定义字段", form,
                () -> insertVariable(message, RuleMessage.customToken(object.getText().toString(),
                        path.getText().toString())));
    }

    private static void insertVariable(EditText message, String token) {
        int anchor = Math.max(0, message.getSelectionStart());
        int focus = Math.max(0, message.getSelectionEnd());
        int start = Math.min(anchor, focus);
        int end = Math.max(anchor, focus);
        message.getText().replace(start, end, token);
        message.setSelection(start + token.length());
    }

    private void previewMessage(EditText message, EventRule.Branch branch, TextView preview) {
        String template = message.getText().toString();
        try {
            checkPrinter();
            RuleMessage.validate(template);
        } catch (IllegalArgumentException | IllegalStateException e) {
            showError(e.getMessage());
            return;
        }
        EventRule rule = draft();
        Settings.Printer printer = settings.printer();
        preview.setText("正在读取预览数据…");
        preview.setVisibility(View.VISIBLE);
        previews.execute(() -> {
            String text;
            try {
                JSONObject status = PrinterApi.readRuleStatus(printer, RuleMessage.previewFields(template));
                text = RuleMessage.render(template, rule, branch, printer, status, System.currentTimeMillis());
            } catch (IOException e) {
                text = "读取预览数据失败，请检查打印机连接";
            } catch (IllegalArgumentException e) {
                text = e.getMessage();
            }
            String result = text;
            runOnUiThread(() -> {
                if (!isDestroyed() && preview.isAttachedToWindow()) preview.setText(result);
            });
        });
    }

    private void showForm(String title, LinearLayout body, Runnable confirm) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        body.setFocusableInTouchMode(true);
        body.requestFocus();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(scroll)
                .setNegativeButton("取消", null).setPositiveButton("确定", null).create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                confirm.run();
                dialog.dismiss();
            } catch (IllegalArgumentException e) {
                showError(e.getMessage());
            }
        });
    }

    private void showError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private final class ConditionForm {
        final LinearLayout body = ui.column(20);
        final Spinner sourcePicker;
        final LinearLayout fanFields = ui.column(0);
        final Spinner fanMetricPicker;
        final LinearLayout customFields = ui.column(0);
        final EditText object;
        final EditText path;
        final Spinner typePicker;
        final LinearLayout comparisonFields = ui.column(0);
        final Condition existing;
        int shownSource = -1;
        ValueType shownType;
        FanMetric shownMetric;
        Comparison[] comparisons;
        Spinner comparison;
        Spinner choice;
        EditText value;

        ConditionForm(Condition existing) {
            this.existing = existing;
            Preset preset = existing == null ? Preset.CHAMBER : existing.source().preset();
            String[] labels = Arrays.copyOf(Arrays.stream(PRESETS).map(source -> source.label)
                    .toArray(String[]::new), PRESETS.length + 1);
            labels[PRESETS.length] = "自定义 Moonraker 字段";
            sourcePicker = ui.picker(body, "监测字段", labels);
            sourcePicker.setSelection(preset == null ? PRESETS.length : preset.ordinal());
            ui.add(body, fanFields, 0);
            fanMetricPicker = ui.picker(fanFields, "风扇数据",
                    Arrays.stream(FAN_METRICS).map(metric -> metric.label).toArray(String[]::new));
            if (existing != null && existing.source().fanMetric() != null) {
                fanMetricPicker.setSelection(existing.source().fanMetric().ordinal());
            }
            ui.add(body, customFields, 0);
            object = ui.field(customFields, "对象名称", preset == null ? existing.source().object() : "",
                    TEXT, false);
            object.setHint("temperature_sensor cavity");
            path = ui.field(customFields, "字段路径", preset == null ? existing.source().path() : "",
                    TEXT, false);
            path.setHint("temperature 或 exhaust_fan.speed");
            typePicker = ui.picker(customFields, "数据类型",
                    Arrays.stream(VALUE_TYPES).map(type -> type.label).toArray(String[]::new));
            if (preset == null) typePicker.setSelection(existing.source().type().ordinal());
            ui.add(body, comparisonFields, 0);
            render();
            ui.onSelection(sourcePicker, this::render);
            ui.onSelection(typePicker, this::render);
            ui.onSelection(fanMetricPicker, this::render);
        }

        void render() {
            int selected = sourcePicker.getSelectedItemPosition();
            Preset preset = selected == PRESETS.length ? null : PRESETS[selected];
            customFields.setVisibility(preset == null ? View.VISIBLE : View.GONE);
            FanMetric metric = preset != null && preset.fan != null
                    ? FAN_METRICS[fanMetricPicker.getSelectedItemPosition()] : null;
            fanFields.setVisibility(metric == null ? View.GONE : View.VISIBLE);
            Source selectedPreset = preset == null ? null : preset.source(metric);
            ValueType type = selectedPreset == null ? VALUE_TYPES[typePicker.getSelectedItemPosition()]
                    : selectedPreset.type();
            if (shownSource == selected && shownType == type && shownMetric == metric) return;
            Condition initial = shownSource < 0 ? existing : null;
            shownSource = selected;
            shownType = type;
            shownMetric = metric;
            comparisonFields.removeAllViews();
            comparisons = Comparison.choices(type);
            comparison = ui.picker(comparisonFields, "比较方式", Arrays.stream(comparisons)
                    .map(operator -> operator.label).toArray(String[]::new));
            Comparison operator = initial != null ? initial.comparison()
                    : type == ValueType.NUMBER ? Comparison.GE : Comparison.EQ;
            comparison.setSelection(Arrays.asList(comparisons).indexOf(operator));

            if (preset == Preset.PRINT_STATE) {
                choice = ui.picker(comparisonFields, "状态", Preset.PRINT_STATES.stream()
                        .map(PrintEvents::label).toArray(String[]::new));
                if (initial != null) choice.setSelection(Preset.PRINT_STATES.indexOf(initial.expected()));
            } else if (type == ValueType.BOOLEAN) {
                String[] labels = metric == FanMetric.STATE ? new String[]{"开启", "关闭"}
                        : new String[]{"是（true）", "否（false）"};
                choice = ui.picker(comparisonFields, "比较值", labels);
                if (initial != null && Boolean.FALSE.equals(initial.expected())) choice.setSelection(1);
            } else {
                String unit = selectedPreset == null ? "" : selectedPreset.unit().trim();
                String label = unit.isEmpty() ? "比较值" : "比较值（" + unit + "）";
                value = ui.field(comparisonFields, label, initial == null ? "" : initial.valueText(),
                        type == ValueType.NUMBER ? DECIMAL : TEXT, false);
            }
        }

        Condition read() {
            render();
            Preset preset = shownSource == PRESETS.length ? null : PRESETS[shownSource];
            Source source = preset == null
                    ? new Source(null, object.getText().toString(), path.getText().toString(), shownType)
                    : preset.source(shownMetric);
            Object expected = switch (shownType) {
                case NUMBER -> number(value.getText().toString());
                case BOOLEAN -> choice.getSelectedItemPosition() == 0;
                case TEXT -> preset == Preset.PRINT_STATE
                        ? Preset.PRINT_STATES.get(choice.getSelectedItemPosition()) : value.getText().toString();
            };
            return new Condition(source, comparisons[comparison.getSelectedItemPosition()], expected);
        }
    }

    private static double number(String text) {
        try {
            return Double.parseDouble(text.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("请填写数字比较值");
        }
    }
}
