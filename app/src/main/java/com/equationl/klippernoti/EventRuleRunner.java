package com.equationl.klippernoti;

import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.json.JSONObject;

final class EventRuleRunner implements AutoCloseable {
    private final Settings settings;
    private final Settings.Printer printer;
    private final String scope;
    private final EventRuleStore store;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private volatile View view;

    EventRuleRunner(Settings settings, Settings.Printer printer, EventRuleStore store) {
        this.settings = settings;
        this.printer = printer;
        scope = printer.scope();
        this.store = store;
        report("正在读取规则", Collections.emptyMap());
    }

    void start() {
        worker.scheduleWithFixedDelay(this::poll, 0, 2, TimeUnit.SECONDS);
    }

    View status() {
        return view;
    }

    private boolean active() {
        return !worker.isShutdown() && settings.enabled() && printer.equals(settings.printer());
    }

    private void poll() {
        if (!active()) return;
        try {
            List<EventRuleStore.Entry> enabled = new ArrayList<>();
            for (EventRuleStore.Entry entry : store.list(scope)) {
                if (entry.rule().enabled()) enabled.add(entry);
            }
            if (enabled.isEmpty()) {
                report("没有已启用的规则", Collections.emptyMap());
                return;
            }

            JSONObject status = PrinterApi.readRuleStatus(printer, fields(enabled));
            if (!active()) return;
            Map<String, EventRule.Branch> evaluations = new LinkedHashMap<>();
            for (EventRuleStore.Entry entry : enabled) {
                evaluations.put(entry.version(), entry.rule().evaluate(status));
            }
            report("后台规则正在监听", evaluations);

            for (EventRuleStore.Entry entry : enabled) {
                if (!active()) return;
                EventRule.Branch branch = evaluations.get(entry.version());
                if (branch == entry.branch()) continue;
                EventRuleStore.Entry claimed = store.claim(scope, entry, branch);
                if (claimed != null) execute(claimed);
            }
        } catch (IOException e) {
            report("等待 U1 状态", Collections.emptyMap());
        } catch (IllegalStateException e) {
            Log.w("KlipperNoti", "Event rule storage unavailable", e);
            report(e.getMessage(), Collections.emptyMap());
        }
    }

    static JSONObject fields(List<EventRuleStore.Entry> entries) {
        Map<String, Set<String>> fields = new LinkedHashMap<>();
        addField(fields, "webhooks", "state");
        for (EventRuleStore.Entry entry : entries) {
            for (List<EventRule.Condition> group : entry.rule().groups()) {
                for (EventRule.Condition condition : group) {
                    EventRule.Source source = condition.source();
                    addField(fields, source.object(), source.topField());
                }
            }
        }
        return new JSONObject(fields);
    }

    private static void addField(Map<String, Set<String>> fields, String object, String field) {
        fields.computeIfAbsent(object, key -> new LinkedHashSet<>()).add(field);
    }

    private void execute(EventRuleStore.Entry claimed) {
        List<EventRule.Action> actions = claimed.rule().actions(claimed.branch());
        if (actions.isEmpty()) return;
        BooleanSupplier permitted = () -> active() && store.isCurrent(scope, claimed);
        int completed = 0;
        String detail;
        try {
            for (EventRule.Action action : actions) {
                if (!permitted.getAsBoolean()) throw new IOException("监听或规则已变化");
                perform(printer, action, permitted);
                completed++;
            }
            detail = "已执行 " + completed + " 项动作";
        } catch (IOException e) {
            detail = "第 " + (completed + 1) + " 项执行中止 · " + e.getMessage();
        }
        store.finish(scope, claimed, detail);
    }

    static void perform(Settings.Printer printer, EventRule.Action action, BooleanSupplier permitted)
            throws IOException {
        switch (action.type()) {
            case FAN -> PrinterApi.setFan(printer, action.fan(), action.percent(), permitted);
            case LIGHT_ON, LIGHT_OFF -> PrinterApi.setLight(printer,
                    action.type() == EventRule.ActionType.LIGHT_ON, permitted);
            case PAUSE, RESUME, CANCEL -> PrinterApi.execute(printer,
                    PrinterApi.Action.valueOf(action.type().name()), PrinterApi.readPanel(printer), permitted);
            case GCODE -> PrinterApi.runScript(printer, action.argument(), permitted);
        }
    }

    private void report(String detail, Map<String, EventRule.Branch> evaluations) {
        view = new View(scope, detail, Collections.unmodifiableMap(evaluations));
    }

    @Override public void close() {
        worker.shutdownNow();
    }

    record View(String scope, String detail, Map<String, EventRule.Branch> evaluations) {}
}
