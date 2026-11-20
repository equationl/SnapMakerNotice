package com.equationl.klippernoti;

import android.database.SQLException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.json.JSONObject;

final class EventRuleRunner implements AutoCloseable {
    private static final String TAG = "EventRuleRunner";
    private final Settings settings;
    private final Settings.Printer printer;
    private final String scope;
    private final EventRuleStore store;
    private final Journal journal;
    private final Consumer<PrintEvents.Kind> playSound;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private volatile View view;

    EventRuleRunner(Settings settings, Settings.Printer printer, EventRuleStore store, Journal journal,
                    Consumer<PrintEvents.Kind> playSound) {
        this.settings = settings;
        this.printer = printer;
        scope = printer.scope();
        this.store = store;
        this.journal = journal;
        this.playSound = playSound;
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
            boolean listeningForEvents = false;
            for (EventRuleStore.Entry entry : store.list(scope)) {
                if (!entry.rule().enabled()) continue;
                if (entry.rule().eventTriggered()) listeningForEvents = true;
                else enabled.add(entry);
            }
            if (enabled.isEmpty()) {
                report(listeningForEvents ? "正在监听打印事件" : "没有已启用的规则", Collections.emptyMap());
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
                if (claimed != null) execute(claimed, status);
            }
        } catch (IOException e) {
            if (!"等待 U1 状态".equals(view.detail())) AppLog.w(TAG, "读取自动化所需的打印机状态失败", e);
            report("等待 U1 状态", Collections.emptyMap());
        } catch (IllegalStateException e) {
            AppLog.w(TAG, "自动化规则存储暂不可访问", e);
            report(e.getMessage(), Collections.emptyMap());
        }
    }

    void recordPrintEvents(PrintEvents.Tracking tracking, List<PrintEvents.Notice> notices) {
        List<Journal.EventDelivery> deliveries = new ArrayList<>();
        List<EventRun> runs = new ArrayList<>();
        if (!notices.isEmpty()) {
            List<EventRuleStore.Entry> entries;
            try {
                entries = store.list(scope);
            } catch (IllegalStateException e) {
                AppLog.w(TAG, "读取打印事件规则失败", e);
                entries = Collections.emptyList();
            }
            Set<String> plannedKeys = new LinkedHashSet<>();
            for (PrintEvents.Notice notice : notices) {
                if (!plannedKeys.add(notice.key())) continue;
                long at = System.currentTimeMillis();
                List<String> messages = new ArrayList<>();
                for (EventRuleStore.Entry entry : entries) {
                    if (!entry.rule().matches(notice.kind())) continue;
                    EventRun run = prepareEvent(entry, notice, at);
                    runs.add(run);
                    for (String message : run.queued()) {
                        if (!notice.kind().isConnectionEvent() || !messages.contains(message)) messages.add(message);
                    }
                }
                deliveries.add(new Journal.EventDelivery(notice, messages));
            }
        }
        Set<String> accepted = journal.record(scope, tracking, deliveries);
        for (EventRun run : runs) {
            if (accepted.contains(run.event().key())) startEvent(run);
        }
    }

    private EventRun prepareEvent(EventRuleStore.Entry entry, PrintEvents.Notice event, long at) {
        List<String> messages = new ArrayList<>();
        int prepared = 0;
        // Queue messages before the first printer command in the same transaction as event deduplication.
        for (EventRule.Action action : entry.rule().whenTrue()) {
            if (action.type() == EventRule.ActionType.QQ_MESSAGE) {
                try {
                    messages.add(RuleMessage.renderPrintEvent(action.argument(), entry.rule(), printer, event, at));
                } catch (IllegalArgumentException e) {
                    break;
                }
            } else if (action.type() != EventRule.ActionType.PLAY_SOUND) {
                break;
            }
            prepared++;
        }
        return new EventRun(entry, event, at, prepared, messages);
    }

    private void startEvent(EventRun run) {
        AppLog.i(TAG, "运行打印事件规则 · " + run.event().kind());
        List<EventRule.Action> actions = run.entry().rule().whenTrue();
        for (EventRule.Action action : actions.subList(0, run.prepared())) {
            if (action.type() == EventRule.ActionType.PLAY_SOUND) {
                playSound.accept(action.soundKind(run.event().kind()));
            }
        }
        int queued = run.queued().size();
        if (run.prepared() == actions.size()) {
            finishEvent(run, describeExecution(run.prepared(), queued, null));
        } else {
            try {
                worker.execute(() -> finishEvent(run, executeActions(run.entry(), EventRule.Branch.MATCHED,
                        run.at(), null, run.event(), run.prepared(), queued)));
            } catch (RejectedExecutionException ignored) {
                // The monitor was stopped after saving this event.
            }
        }
    }

    private void finishEvent(EventRun run, String detail) {
        try {
            store.finishEvent(scope, run.entry(), run.at(), run.event().title() + " · " + detail);
        } catch (IllegalStateException e) {
            AppLog.w(TAG, "保存打印事件规则结果失败", e);
        }
    }

    static JSONObject fields(List<EventRuleStore.Entry> entries) {
        Map<String, Set<String>> fields = new LinkedHashMap<>();
        fields.put("webhooks", new LinkedHashSet<>(Collections.singletonList("state")));
        for (EventRuleStore.Entry entry : entries) {
            if (entry.rule().eventTriggered()) continue;
            for (List<EventRule.Condition> group : entry.rule().groups()) {
                for (EventRule.Condition condition : group) {
                    EventRule.Source source = condition.source();
                    source.requestFields(fields);
                }
            }
            for (List<EventRule.Action> actions : Arrays.asList(entry.rule().whenTrue(), entry.rule().otherwise())) {
                for (EventRule.Action action : actions) {
                    if (action.type() == EventRule.ActionType.QQ_MESSAGE) {
                        RuleMessage.requestFields(action.argument(), fields);
                    }
                }
            }
        }
        return new JSONObject(fields);
    }

    private void execute(EventRuleStore.Entry claimed, JSONObject status) {
        if (claimed.rule().actions(claimed.branch()).isEmpty()) return;
        AppLog.i(TAG, "运行条件规则 · " + claimed.branch());
        String detail = executeActions(claimed, claimed.branch(), claimed.run().at(), status, null, 0, 0);
        store.finish(scope, claimed, detail);
    }

    private String executeActions(EventRuleStore.Entry entry, EventRule.Branch branch, long at,
                                  JSONObject status, PrintEvents.Notice event, int completed, int queued) {
        List<EventRule.Action> actions = entry.rule().actions(branch);
        BooleanSupplier permitted = () -> active() && store.isCurrent(scope, entry);
        String error = null;
        try {
            for (; completed < actions.size(); completed++) {
                EventRule.Action action = actions.get(completed);
                if (!permitted.getAsBoolean()) throw new IOException("监听或规则已变化");
                if (action.type() == EventRule.ActionType.QQ_MESSAGE) {
                    queueMessage(entry, branch, at, status, event, action.argument(), completed, permitted);
                    queued++;
                } else if (action.type() == EventRule.ActionType.PLAY_SOUND) {
                    playSound.accept(action.soundKind(event == null ? null : event.kind()));
                } else {
                    perform(printer, action, permitted);
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            AppLog.w(TAG, "自动化动作执行中止", e);
            error = e.getMessage() == null ? "动作执行失败" : e.getMessage();
        } catch (SQLException e) {
            AppLog.w(TAG, "保存自动化通知失败", e);
            error = "QQ 通知保存失败";
        }
        return describeExecution(completed, queued, error);
    }

    private void queueMessage(EventRuleStore.Entry entry, EventRule.Branch branch, long at, JSONObject status,
                              PrintEvents.Notice event, String template, int index, BooleanSupplier permitted)
            throws IOException {
        if (event != null) {
            String body = RuleMessage.renderPrintEvent(template, entry.rule(), printer, event, at);
            if (!permitted.getAsBoolean()) throw new IOException("监听或规则已变化");
            journal.queueEventMessage(scope, event, entry.id() + "|" + index, body, at);
            return;
        }
        Settings.Qq recipient = settings.qq();
        if (!recipient.configured()) throw new IOException("请先在设置中配对 QQ 机器人");
        String body = RuleMessage.render(template, entry.rule(), branch, printer, status, at);
        if (!permitted.getAsBoolean() || !recipient.equals(settings.qq())) {
            throw new IOException("规则或 QQ 配置已变化");
        }
        String key = entry.id() + "|" + entry.version() + "|" + at + "|" + branch.name() + "|" + index;
        journal.queueRuleMessage(scope, key, "规则通知 · " + entry.rule().name(), body, at, recipient);
    }

    private static String describeExecution(int completed, int queued, String error) {
        String detail = error == null ? "已执行 " + completed + " 项动作"
                : "第 " + (completed + 1) + " 项执行中止 · " + error;
        if (queued > 0) detail += " · " + queued + " 条 QQ 通知已入待发队列";
        return detail;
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
            case QQ_MESSAGE, PLAY_SOUND -> throw new IOException("此动作由规则执行器处理");
        }
    }

    private void report(String detail, Map<String, EventRule.Branch> evaluations) {
        view = new View(scope, detail, Collections.unmodifiableMap(evaluations));
    }

    @Override public void close() {
        worker.shutdownNow();
    }

    record View(String scope, String detail, Map<String, EventRule.Branch> evaluations) {}
    private record EventRun(EventRuleStore.Entry entry, PrintEvents.Notice event, long at, int prepared,
                            List<String> queued) {}
}
