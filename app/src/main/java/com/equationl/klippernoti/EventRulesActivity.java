package com.equationl.klippernoti;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class EventRulesActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private EventRuleViews ui;
    private Settings settings;
    private EventRuleStore store;
    private String scope;
    private TextView monitor;
    private LinearLayout rules;
    private List<EventRuleStore.Entry> shown;
    private Map<String, EventRule.Branch> evaluations;

    private final Runnable refreshTask = new Runnable() {
        @Override public void run() {
            refresh();
            handler.postDelayed(this, 1200);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = new EventRuleViews(this);
        settings = new Settings(this);
        store = new EventRuleStore(this);
        scope = settings.printer().scope();
        LinearLayout page = ui.scroll(ui.screen());
        ui.add(page, ui.button("‹ 返回通知首页", false, this::finish), 0);
        ui.add(page, ui.heading("事件管理", 28), 15);
        ui.add(page, ui.body(scope), 4);
        monitor = ui.body("");
        ui.add(page, monitor, 5);
        ui.add(page, ui.pair(ui.button("新建规则", true, () -> edit(null, false)),
                ui.button("仓温联动示例", false, () -> edit(null, true))), 14);
        rules = ui.column(0);
        ui.add(page, rules, 1);
    }

    @Override protected void onResume() {
        super.onResume();
        refreshTask.run();
    }

    @Override protected void onPause() {
        handler.removeCallbacks(refreshTask);
        super.onPause();
    }

    private void refresh() {
        if (!scope.equals(settings.printer().scope())) {
            recreate();
            return;
        }
        EventRuleRunner.View view = RelayService.ruleStatus();
        boolean running = view != null && scope.equals(view.scope()) && settings.enabled();
        monitor.setText(running ? view.detail() : "在首页启动监听后，规则会在后台运行");
        Map<String, EventRule.Branch> current = running ? view.evaluations() : null;
        try {
            List<EventRuleStore.Entry> entries = store.list(scope);
            if (entries.equals(shown) && Objects.equals(current, evaluations)) return;
            shown = entries;
            evaluations = current;
            rules.removeAllViews();
            if (entries.isEmpty()) ui.add(rules, ui.body("还没有规则，可以新建或从仓温示例开始。"), 14);
            for (EventRuleStore.Entry entry : entries) addRule(entry);
        } catch (IllegalStateException e) {
            monitor.setText(e.getMessage());
        }
    }

    private void addRule(EventRuleStore.Entry entry) {
        EventRule rule = entry.rule();
        LinearLayout card = ui.card();
        ui.add(card, ui.heading(rule.name(), 18), 0);
        ui.add(card, ui.body("如果  " + rule.conditionSummary()), 7);
        addBranch(card, "成立", rule.whenTrue());
        addBranch(card, "否则", rule.otherwise());
        Switch enabled = new Switch(this);
        enabled.setText("启用规则");
        enabled.setContentDescription("启用规则 " + rule.name());
        enabled.setMinHeight(ui.dp(48));
        enabled.setChecked(rule.enabled());
        enabled.setOnCheckedChangeListener((view, checked) -> change(() ->
                store.save(scope, entry, rule.withEnabled(checked))));
        ui.add(card, enabled, 5);
        if (rule.enabled() && evaluations != null) {
            EventRule.Branch current = evaluations.get(entry.version());
            String state = current == null ? "等待有效状态" : switch (current) {
                case UNKNOWN -> "字段缺失或类型不符";
                case MATCHED -> "条件成立";
                case OTHERWISE -> "条件不成立";
            };
            ui.add(card, ui.body("当前 · " + state), 0);
        }
        if (entry.run() != null) {
            EventRuleStore.Run run = entry.run();
            String time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
                    .format(new Date(run.at()));
            ui.add(card, ui.body(time + "  ·  " + run.branch().label + "  ·  " + run.detail()), 6);
        }
        ui.add(card, ui.pair(ui.button("编辑", false, () -> edit(entry, false)),
                ui.button("删除", false, () -> confirmDelete(entry))), 10);
        ui.add(rules, card, 12);
    }

    private void addBranch(LinearLayout card, String label, List<EventRule.Action> actions) {
        if (actions.isEmpty()) return;
        StringBuilder summary = new StringBuilder(label).append("  ");
        for (int i = 0; i < actions.size(); i++) {
            if (i > 0) summary.append(" → ");
            summary.append(actions.get(i).describe());
        }
        ui.add(card, ui.body(summary.toString()), 4);
    }

    private void confirmDelete(EventRuleStore.Entry entry) {
        new AlertDialog.Builder(this).setTitle("删除规则")
                .setMessage("删除「" + entry.rule().name() + "」？")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> change(() -> store.delete(scope, entry))).show();
    }

    private void change(Runnable mutation) {
        try {
            mutation.run();
        } catch (IllegalStateException e) {
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
            shown = null;
        }
        refresh();
    }

    private void edit(EventRuleStore.Entry entry, boolean sample) {
        startActivity(EventRuleEditorActivity.intent(this, scope, entry, sample));
    }
}
