package com.equationl.klippernoti;

import java.io.IOException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

final class QqCommands implements AutoCloseable {
    private static final String TAG = "QqCommands";
    static final String HELP = "私聊指令\n"
            + "状态 · 历史 · 暂停 · 继续\n"
            + "历史 2（查看第 2 页）\n"
            + "取消（按回复输入确认码）\n"
            + "开灯 · 关灯\n"
            + "温度（查询全部温度传感器）\n"
            + "风扇（查询全部风扇）\n"
            + "风扇 辅助冷却 50\n"
            + "风扇可选 辅助冷却、顶盖外排、顶盖内循环、T0～T3，输出 0～100。";
    private static final String UNSUPPORTED_REPLY = "指令不支持或参数有误。\n" + HELP;
    private static final DateTimeFormatter EVENT_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT);
    private static final long MAX_AGE_SECONDS = 120;
    private static final long CANCEL_SECONDS = 60;
    private static final int LOCAL_EVENT_LIMIT = 5;
    private final String owner;
    private final QqClient client;
    private final Supplier<Settings.Printer> selectedPrinter;
    private final BooleanSupplier enabled;
    private final Predicate<String> claim;
    private final QqAi ai;
    private final Function<Settings.Printer, PrinterMonitor.Snapshot> printerSnapshot;
    private final Function<String, List<Journal.LogEntry>> recentEvents;
    private final Function<String, Journal.ConnectionHistory> connections;
    private final Function<String, Journal.SavedHistory> savedHistory;
    private final QqGateway gateway;
    private final SecureRandom random = new SecureRandom();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(12));
    private volatile String lastReply = "";
    private PendingCancel pendingCancel;

    QqCommands(String owner, QqClient client, Supplier<Settings.Printer> selectedPrinter,
               BooleanSupplier enabled, Predicate<String> claim) {
        this(owner, client, selectedPrinter, enabled, claim, null, printer -> null, scope -> Collections.emptyList(),
                scope -> new Journal.ConnectionHistory(0, 0, null), scope -> null);
    }

    QqCommands(String owner, QqClient client, Supplier<Settings.Printer> selectedPrinter,
               BooleanSupplier enabled, Predicate<String> claim, QqAi ai,
               Function<Settings.Printer, PrinterMonitor.Snapshot> printerSnapshot,
               Function<String, List<Journal.LogEntry>> recentEvents,
               Function<String, Journal.ConnectionHistory> connections,
               Function<String, Journal.SavedHistory> savedHistory) {
        this.owner = owner;
        this.client = client;
        this.selectedPrinter = selectedPrinter;
        this.enabled = enabled;
        this.claim = claim;
        this.ai = ai;
        this.printerSnapshot = printerSnapshot;
        this.recentEvents = recentEvents;
        this.connections = connections;
        this.savedHistory = savedHistory;
        gateway = new QqGateway(client, this::receive);
    }

    void start() {
        gateway.start();
    }

    String status() {
        return gateway.status() + lastReply;
    }

    void receive(JSONObject packet) {
        if (worker.isShutdown() || !enabled.getAsBoolean()) return;
        Message message = Message.from(packet, owner, Instant.now());
        if (message == null) return;
        Settings.Printer printer = selectedPrinter.get();
        try {
            worker.execute(() -> process(message, printer));
        } catch (RejectedExecutionException e) {
            AppLog.w(TAG, "QQ 私聊处理任务未入队", e);
        }
    }

    private void process(Message message, Settings.Printer printer) {
        if (!enabled.getAsBoolean() || !message.fresh(Instant.now()) || !claim.test(message.id)) return;
        AppLog.i(TAG, "开始处理 QQ 私聊");
        BooleanSupplier permitted = () -> enabled.getAsBoolean() && !worker.isShutdown()
                && message.fresh(Instant.now()) && printer.equals(selectedPrinter.get());
        if (message.command.kind == Kind.UNSUPPORTED && ai != null
                && permitted.getAsBoolean() && ai.submit(message.text, permitted, query -> readForAi(query, printer),
                answer -> reply(message.id, answer))) return;
        String body;
        try {
            if (!permitted.getAsBoolean()) throw new IOException("指令已过期或打印机地址已变化");
            AppLog.i(TAG, message.command.kind == Kind.UNSUPPORTED ? "回复指令帮助" : "处理指令 · " + message.command.kind);
            body = execute(message.command, printer, permitted);
        } catch (IOException e) {
            AppLog.w(TAG, "QQ 指令处理失败", e);
            body = e.getMessage() == null ? "执行结果待确认，请发送「状态」" : e.getMessage();
        }
        if (!enabled.getAsBoolean() || worker.isShutdown()) return;
        reply(message.id, tag(body));
    }

    static String tag(String body) {
        return "【U1】" + body;
    }

    private void reply(String id, String body) {
        try {
            client.reply(id, body);
            lastReply = " · 最近已回复";
            AppLog.i(TAG, "QQ 私聊已回复");
        } catch (IOException e) {
            lastReply = " · 回复失败，请发送「状态」核对";
            AppLog.w(TAG, "QQ 私聊回复失败", e);
        }
    }

    private String execute(Command command, Settings.Printer printer, BooleanSupplier permitted) throws IOException {
        return switch (command.kind) {
            case HELP -> HELP;
            case UNSUPPORTED -> UNSUPPORTED_REPLY;
            case STATUS -> format(PrinterApi.readPanel(printer));
            case TEMPERATURES -> formatTemperatures(PrinterApi.readTemperatures(printer));
            case FAN_STATUS -> formatFans(PrinterApi.readFans(printer));
            case HISTORY -> formatHistory(PrinterHistory.read(printer, command.value));
            case PAUSE, RESUME -> {
                PrinterApi.Action action = command.kind == Kind.PAUSE ? PrinterApi.Action.PAUSE : PrinterApi.Action.RESUME;
                PrinterApi.execute(printer, action, PrinterApi.readPanel(printer), permitted);
                yield action.label + "指令已提交。";
            }
            case CANCEL -> prepareCancel(printer);
            case CONFIRM -> confirmCancel(printer, command.code, permitted);
            case LIGHT_ON, LIGHT_OFF -> {
                boolean on = command.kind == Kind.LIGHT_ON;
                PrinterApi.setLight(printer, on, permitted);
                yield on ? "开灯指令已提交。" : "关灯指令已提交。";
            }
            case FAN -> {
                PrinterApi.setFan(printer, command.fan, command.value, permitted);
                yield command.fan.label + "已提交 " + command.value + "%。";
            }
        };
    }

    private String readForAi(QqAiReplies.Source source, Settings.Printer printer) throws IOException {
        if (source == QqAiReplies.Source.HISTORY) {
            Journal.SavedHistory history = savedHistory.apply(printer.scope());
            if (history == null) throw new IOException("本地尚无同步的打印任务历史");
            return "保存时间 · " + eventTime(history.savedAt()) + '\n' + historyFacts(history.page());
        }
        PrinterMonitor.Snapshot snapshot = printerSnapshot.apply(printer);
        if (source == QqAiReplies.Source.LOCAL) {
            return readLocalData(printer.scope(), snapshot == null ? null : snapshot.view());
        }
        PrinterMonitor.Reading reading = snapshot == null ? null : snapshot.reading();
        if (reading == null) throw new IOException("本地尚无设备读数");
        String data = source == QqAiReplies.Source.FANS ? fanLines(reading.panel().accessories())
                : format(reading.panel(), false);
        return "采集时间 · " + eventTime(reading.sampledAt()) + '\n' + data;
    }

    private String readLocalData(String scope, PrinterMonitor.View view) {
        StringBuilder data = new StringBuilder(formatConnection(view, connections.apply(scope)));
        if (view != null && view.connected()) {
            data.append("\n连接监控中的打印状态 · ").append(view.state());
            if (view.progress() >= 0) data.append(" · ").append(view.progress()).append('%');
            if (!view.filename().isEmpty()) data.append("\n文件 · ").append(PrintEvents.clean(view.filename(), 100));
            if (!view.detail().isEmpty()) data.append("\n打印机上报 · ").append(PrintEvents.clean(view.detail(), 150));
        }
        List<Journal.LogEntry> events = recentEvents.apply(scope);
        data.append('\n').append(formatLocalEvents(events));
        for (Journal.LogEntry event : events) {
            switch (event.title()) {
                case "打印暂停", "打印失败", "打印异常停止", "打印意外中断" -> {
                    data.append("\n最近保存的任务异常 · ").append(eventTime(event.time())).append(' ')
                            .append(PrintEvents.clean(event.body(), 150));
                    return data.toString();
                }
                default -> { }
            }
        }
        return data.toString();
    }

    private static String formatLocalEvents(List<Journal.LogEntry> events) {
        if (events.isEmpty()) return "本地暂无通知事件。";
        Set<String> lines = new LinkedHashSet<>();
        for (Journal.LogEntry event : events) {
            lines.add("本地通知事件 · " + eventTime(event.time()) + " · " + PrintEvents.clean(event.title(), 65));
            if (lines.size() == LOCAL_EVENT_LIMIT) break;
        }
        return String.join("\n", lines);
    }

    private static String formatConnection(PrinterMonitor.View view, Journal.ConnectionHistory history) {
        StringBuilder result = new StringBuilder();
        if (view == null) {
            result.append("暂时无法获取打印机连接状态。");
        } else if (view.connected()) {
            result.append("打印机当前在线。");
        } else {
            result.append("打印机连接状态 · ").append(view.state());
            String detail = PrintEvents.clean(view.detail(), 220);
            if (!detail.isEmpty() && !detail.equals(view.state())) result.append(" · ").append(detail);
            if ("等待重连".equals(view.state())) result.append("。暂时无法确认离线原因。");
        }
        Journal.ConnectionEvent latest = history.latest();
        if (history.lastOnlineAt() > 0) {
            result.append(" ｜ 最近确认在线 · ").append(eventTime(history.lastOnlineAt()));
        } else if (history.restoredAt() > 0 && (latest == null || history.restoredAt() != latest.time()
                || !PrintEvents.PRINTER_ONLINE_TITLE.equals(latest.title()))) {
            result.append(" ｜ 最近记录的上线 · ").append(eventTime(history.restoredAt()));
        } else if (history.restoredAt() == 0 && (view == null || !view.connected())) {
            result.append(" ｜ App 本地暂无可确认的最后在线时间。");
        }
        if (latest != null) {
            result.append(" ｜ 最近连接记录 · ").append(eventTime(latest.time())).append(" · ").append(latest.title());
        }
        return result.toString();
    }

    private static String eventTime(long at) {
        return EVENT_TIME.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()));
    }

    static boolean isControlHint(String text) {
        Command command = Command.parse(text);
        return command != null && switch (command.kind) {
            case PAUSE, RESUME, CANCEL, LIGHT_ON, LIGHT_OFF, FAN -> true;
            default -> false;
        };
    }

    private String prepareCancel(Settings.Printer printer) throws IOException {
        pendingCancel = null;
        PrinterApi.Panel current = PrinterApi.readPanel(printer);
        if (!current.allows(PrinterApi.Action.CANCEL)) throw new IOException("当前没有可取消的打印任务");
        String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        pendingCancel = new PendingCancel(printer, current, code, Instant.now().plusSeconds(CANCEL_SECONDS));
        return "待取消任务  " + PrintEvents.clean(current.filename(), 100)
                + "\n如确认结束此任务，请在 60 秒内发送\n确认取消 " + code;
    }

    private String confirmCancel(Settings.Printer printer, String code, BooleanSupplier permitted) throws IOException {
        PendingCancel pending = pendingCancel;
        if (pending == null || !Instant.now().isBefore(pending.expiresAt)
                || !pending.printer.equals(printer) || !pending.code.equals(code)) {
            throw new IOException("确认码无效或已过期，请重新发送「取消」");
        }
        pendingCancel = null;
        PrinterApi.execute(printer, PrinterApi.Action.CANCEL, pending.panel,
                () -> permitted.getAsBoolean() && Instant.now().isBefore(pending.expiresAt));
        return "取消打印指令已提交。";
    }

    private static String format(PrinterApi.Panel panel) {
        return format(panel, true);
    }

    private static String format(PrinterApi.Panel panel, boolean includeFans) {
        StringBuilder result = new StringBuilder(panel.label());
        if (panel.progress() >= 0) result.append(" · ").append(panel.progress()).append('%');
        if (!panel.filename().isEmpty()) result.append("\n文件  ").append(PrintEvents.clean(panel.filename(), 100));
        if (panel.layer() >= 0 && panel.layers() > 0) {
            result.append("\n层数  ").append(panel.layer()).append('/').append(panel.layers());
        }
        if (Double.isFinite(panel.duration()) && panel.duration() > 0) {
            result.append("\n打印用时  ").append(Math.round(panel.duration() / 60)).append(" 分钟");
        }
        U1Accessories.Snapshot accessories = panel.accessories();
        if (Double.isFinite(accessories.chamber())) {
            result.append("\n仓温  ").append(degrees(accessories.chamber()));
        }
        for (PrinterApi.Temperature t : panel.temperatures()) {
            if (PrinterApi.BED.equals(t.objectName()) || t.active()) {
                result.append("\n").append(t.name()).append("  ").append(degrees(t.current()));
            }
        }
        if (Boolean.TRUE.equals(accessories.cover().connected())) {
            result.append("\n顶盖  ").append(accessories.cover().modeLabel());
        }
        if (includeFans) result.append('\n').append(accessories.primaryFanLines());
        if (!panel.detail().isEmpty()) result.append("\n").append(PrintEvents.clean(panel.detail(), 140));
        return result.toString();
    }

    private static String degrees(double temp) {
        return String.format(Locale.ROOT, "%.1f°C", temp);
    }

    private static String formatTemperatures(List<PrinterApi.Temperature> temperatures) {
        if (temperatures.isEmpty()) return "暂无温度读数。";
        StringBuilder result = new StringBuilder("温度");
        for (PrinterApi.Temperature reading : temperatures) {
            result.append('\n').append(PrintEvents.clean(reading.name(), 100)).append("  ")
                    .append(Double.isFinite(reading.current()) ? degrees(reading.current()) : "未上报");
            if (Double.isFinite(reading.target()) && reading.target() > 0) {
                result.append(" · 目标 ").append(degrees(reading.target()));
            }
        }
        return result.toString();
    }

    private static String formatFans(U1Accessories.Snapshot accessories) {
        return "风扇状态\n" + fanLines(accessories);
    }

    private static String fanLines(U1Accessories.Snapshot accessories) {
        StringJoiner result = new StringJoiner("\n");
        for (U1Accessories.Fan fan : U1Accessories.Fan.values()) {
            result.add(accessories.fanLine(fan));
        }
        return result.toString();
    }

    private static String formatHistory(PrinterHistory.Page page) {
        StringBuilder result = new StringBuilder("打印历史 · ").append(page.label());
        if (page.entries().isEmpty()) result.append('\n').append(page.emptyMessage());
        for (PrinterHistory.Entry entry : page.entries()) {
            result.append("\n\n").append(formatHistoryEntry(entry, "\n"));
        }
        if (page.hasMore()) {
            result.append("\n\n发「历史 ").append(page.number() + 1).append("」查看下一页");
        }
        return result.toString();
    }

    private static String historyFacts(PrinterHistory.Page page) {
        if (page.entries().isEmpty()) return page.emptyMessage();
        StringJoiner result = new StringJoiner("\n");
        for (PrinterHistory.Entry entry : page.entries()) result.add(formatHistoryEntry(entry, " · "));
        return result.toString();
    }

    private static String formatHistoryEntry(PrinterHistory.Entry entry, String separator) {
        StringBuilder result = new StringBuilder(entry.name(64)).append(separator).append(entry.status());
        String start = entry.startedAt();
        if (!start.isEmpty()) result.append(" · ").append(start);
        String duration = entry.printTime();
        if (!duration.isEmpty()) result.append(separator).append("打印用时  ").append(duration);
        return result.toString();
    }

    @Override public void close() {
        worker.shutdownNow();
        if (ai != null) ai.close();
        gateway.close();
    }

    void unloadAi() {
        if (ai != null) ai.unload();
    }

    private enum Kind {
        HELP, UNSUPPORTED, STATUS, TEMPERATURES, HISTORY, PAUSE, RESUME, CANCEL, CONFIRM,
        LIGHT_ON, LIGHT_OFF, FAN_STATUS, FAN
    }

    private record Command(Kind kind, U1Accessories.Fan fan, int value, String code) {
        private static final Command MENU = new Command(Kind.HELP, null, 0, "");
        private static final Command UNSUPPORTED = new Command(Kind.UNSUPPORTED, null, 0, "");
        private static final Pattern QUERY_FORMATTING = Pattern.compile(
                "\\A[\\s\\p{Z}\\p{Cf}]+|[\\s\\p{Z}\\p{Cf}]+\\z|\\p{Cf}");
        private static final Pattern QUERY_SPACES = Pattern.compile("\\p{Zs}");

        static Command parse(String text) {
            if (text.length() > 160) return UNSUPPORTED;
            Command command = parseLine(text);
            if (command != UNSUPPORTED) return command;

            // Only match read-only commands after removing chat formatting.
            String cleaned = QUERY_FORMATTING.matcher(text).replaceAll("");
            cleaned = QUERY_SPACES.matcher(cleaned).replaceAll(" ");
            if (cleaned.equals(text)) return UNSUPPORTED;

            Command query = parseLine(cleaned);
            if (query == null) return null;
            return switch (query.kind) {
                case HELP, STATUS, TEMPERATURES, HISTORY, FAN_STATUS -> query;
                default -> UNSUPPORTED;
            };
        }

        private static Command parseLine(String text) {
            if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) return UNSUPPORTED;
            String normalized = text.replace('\u3000', ' ').trim();
            if (normalized.isEmpty()) return null;
            String[] words = normalized.split("[ \\t]+");
            boolean prefixed = "u1".equalsIgnoreCase(words[0]) || "/u1".equalsIgnoreCase(words[0]);
            int first = prefixed ? 1 : 0;
            int count = words.length - first;
            if (count == 0) return MENU;
            String verb = words[first];
            if (count == 1) {
                Kind kind = switch (verb) {
                    case "帮助" -> Kind.HELP;
                    case "状态" -> Kind.STATUS;
                    case "温度" -> Kind.TEMPERATURES;
                    case "暂停" -> Kind.PAUSE;
                    case "继续" -> Kind.RESUME;
                    case "取消" -> Kind.CANCEL;
                    case "开灯" -> Kind.LIGHT_ON;
                    case "关灯" -> Kind.LIGHT_OFF;
                    case "风扇" -> Kind.FAN_STATUS;
                    default -> null;
                };
                if (kind != null) return new Command(kind, null, 0, "");
            }
            if ("历史".equals(verb)) {
                if (count == 1) return new Command(Kind.HISTORY, null, 1, "");
                if (count == 2 && words[first + 1].matches("[1-9][0-9]{0,8}")) {
                    return new Command(Kind.HISTORY, null, Integer.parseInt(words[first + 1]), "");
                }
                return UNSUPPORTED;
            }
            if ("确认取消".equals(verb)) {
                if (count == 2 && words[first + 1].matches("[0-9]{6}")) {
                    return new Command(Kind.CONFIRM, null, 0, words[first + 1]);
                }
                return UNSUPPORTED;
            }
            if ("风扇".equals(verb)) {
                if (count == 3 && words[first + 2].matches("[0-9]{1,3}")) {
                    U1Accessories.Fan fan = fan(words[first + 1]);
                    int percent = Integer.parseInt(words[first + 2]);
                    if (fan != null && percent <= 100) return new Command(Kind.FAN, fan, percent, "");
                }
                return UNSUPPORTED;
            }
            return UNSUPPORTED;
        }

        private static U1Accessories.Fan fan(String label) {
            return switch (label.toUpperCase(Locale.ROOT)) {
                case "辅助冷却" -> U1Accessories.Fan.AUXILIARY;
                case "顶盖外排" -> U1Accessories.Fan.EXHAUST;
                case "顶盖内循环" -> U1Accessories.Fan.INNER;
                case "T0" -> U1Accessories.Fan.PART_0;
                case "T1" -> U1Accessories.Fan.PART_1;
                case "T2" -> U1Accessories.Fan.PART_2;
                case "T3" -> U1Accessories.Fan.PART_3;
                default -> null;
            };
        }
    }

    private record PendingCancel(Settings.Printer printer, PrinterApi.Panel panel, String code, Instant expiresAt) {}

    private record Message(String id, Command command, String text, Instant created) {
        boolean fresh(Instant now) {
            return !created.isBefore(now.minusSeconds(MAX_AGE_SECONDS)) && !created.isAfter(now.plusSeconds(30));
        }

        static Message from(JSONObject packet, String owner, Instant now) {
            if (packet.optInt("op", -1) != 0 || !"C2C_MESSAGE_CREATE".equals(packet.optString("t"))) return null;
            JSONObject data = packet.optJSONObject("d");
            if (data == null) return null;
            JSONObject author = data.optJSONObject("author");
            if (author == null || owner.isEmpty() || !owner.equals(author.opt("user_openid")) || author.optBoolean("bot")) {
                return null;
            }
            JSONArray attachments = data.optJSONArray("attachments");
            if (data.optInt("message_type") == 103 || (attachments != null && attachments.length() > 0)) return null;
            if (!(data.opt("id") instanceof String id) || id.isEmpty() || id.length() > 512
                    || !(data.opt("content") instanceof String text)) return null;
            Command command = Command.parse(text);
            if (command == null) return null;
            try {
                Message message = new Message(id, command, text, OffsetDateTime.parse(data.optString("timestamp")).toInstant());
                return message.fresh(now) ? message : null;
            } catch (DateTimeParseException ignored) {
                return null;
            }
        }
    }
}
