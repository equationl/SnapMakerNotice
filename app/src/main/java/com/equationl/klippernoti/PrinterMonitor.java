package com.equationl.klippernoti;

import static com.equationl.klippernoti.PrinterApi.get;
import static com.equationl.klippernoti.PrinterApi.request;

import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class PrinterMonitor implements AutoCloseable {
    private static final String TAG = "KlipperNoti";
    private static final int PAGE_SIZE = 50;
    private static final int OFFLINE_GRACE_SECONDS = 30;
    private final Settings.Printer printer;
    private final Journal journal;
    private final BiConsumer<PrintEvents.Tracking, List<PrintEvents.Notice>> events;
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1);
    private volatile WebSocket socket;
    private volatile View status = new View(false, "正在连接 U1", "", -1, "", 0);
    private PrintEvents.Tracking tracking;
    private JSONObject objects = new JSONObject();
    private JSONObject recentException;
    private long exceptionAt;
    private ScheduledFuture<?> offlineCheck;
    private boolean subscribed;
    private int retrySeconds = 1;

    PrinterMonitor(Settings.Printer printer, Journal journal,
                   BiConsumer<PrintEvents.Tracking, List<PrintEvents.Notice>> events) {
        this.printer = printer;
        this.journal = journal;
        this.events = events;
        worker.setRemoveOnCancelPolicy(true);
    }

    void start() {
        worker.execute(() -> {
            tracking = journal.tracking(printer.scope());
            connect();
        });
        worker.scheduleWithFixedDelay(() -> {
            if (subscribed) {
                reconcileSafely();
                observe();
            }
        }, 20, 20, TimeUnit.SECONDS);
    }

    View status() {
        return status;
    }

    static View check(Settings.Printer printer) throws IOException {
        JSONObject server = get(printer, printer.url().resolve("server/info"));
        if (!server.optBoolean("klippy_connected")) {
            return new View(false, "Moonraker 可访问", "", -1, "Klipper 尚未连接", 0);
        }
        HttpUrl url = printer.url().resolve("printer/objects/query").newBuilder()
                .addQueryParameter("print_stats", null).addQueryParameter("virtual_sdcard", null)
                .addQueryParameter("webhooks", null).build();
        JSONObject objects = get(printer, url).optJSONObject("status");
        if (objects == null || objects.optJSONObject("print_stats") == null) {
            throw new IOException("Moonraker 未返回打印状态");
        }
        View view = view(objects);
        if (!view.connected()) return view;
        String version = server.optString("moonraker_version");
        return new View(true, view.state(), view.filename(), view.progress(),
                version.isEmpty() ? "Moonraker 可访问" : "Moonraker " + version, view.synchronizedAt());
    }

    private synchronized void connect() {
        if (worker.isShutdown()) return;
        Request request = request(printer, printer.url().resolve("websocket")).build();
        socket = Network.LAN.newWebSocket(request, new WebSocketListener() {
            @Override public void onOpen(WebSocket ws, Response response) {
                dispatch(() -> open(ws));
            }

            @Override public void onMessage(WebSocket ws, String text) {
                dispatch(() -> receive(ws, text));
            }

            @Override public void onClosing(WebSocket ws, int code, String reason) {
                dispatch(() -> disconnected(ws, "连接已关闭"));
            }

            @Override public void onFailure(WebSocket ws, Throwable error, Response response) {
                dispatch(() -> disconnected(ws, response == null ? "暂时无法连接 U1"
                        : "连接失败 · HTTP " + response.code()));
            }
        });
    }

    private void open(WebSocket ws) {
        if (ws != socket) return;
        subscribed = false;
        objects = new JSONObject();
        recentException = null;
        status = new View(false, "正在订阅 U1", status.filename(), -1, "", status.synchronizedAt());
        JSONObject fields = Network.json("print_stats", new JSONArray()
                        .put("state").put("filename").put("message").put("exception"),
                "webhooks", new JSONArray().put("state").put("state_message"),
                "virtual_sdcard", new JSONArray().put("progress"));
        if (!ws.send(Network.json("jsonrpc", "2.0", "id", 1, "method", "printer.objects.subscribe",
                "params", Network.json("objects", fields)).toString())) {
            disconnected(ws, "无法发送状态订阅");
            return;
        }
        worker.schedule(() -> {
            if (ws == socket && !subscribed) disconnected(ws, "状态订阅超时");
        }, 12, TimeUnit.SECONDS);
    }

    private void receive(WebSocket ws, String text) {
        if (ws != socket) return;
        try {
            JSONObject packet = new JSONObject(text);
            if (packet.optInt("id") == 1) {
                if (subscribed) return;
                JSONObject result = packet.optJSONObject("result");
                JSONObject snapshot = result == null ? null : result.optJSONObject("status");
                if (snapshot == null || snapshot.optJSONObject("print_stats") == null) {
                    disconnected(ws, "Klipper 状态暂不可订阅");
                    return;
                }
                objects = snapshot;
                subscribed = true;
                Log.i(TAG, "Moonraker WebSocket subscribed");
                refreshConnection();
                reconcileSafely();
                observePrint();
                return;
            }
            JSONArray params = packet.optJSONArray("params");
            JSONObject data = params == null ? null : params.optJSONObject(0);
            switch (packet.optString("method")) {
                case "notify_status_update" -> {
                    if (subscribed && data != null) {
                        merge(data);
                        observe();
                    }
                }
                case "notify_history_changed" -> {
                    if (data != null && tracking.anchor() != null) handleHistoryEvent(data);
                }
                case "notify_exception_notification" -> {
                    if (data != null && tracking.active() != null) {
                        recentException = data;
                        exceptionAt = SystemClock.elapsedRealtime();
                    }
                }
                case "notify_klippy_shutdown", "notify_klippy_disconnected" -> {
                    subscribed = false;
                    status = new View(false, "Klipper 已中断", status.filename(), -1,
                            "正在等待打印服务恢复", status.synchronizedAt());
                    scheduleOfflineCheck();
                    worker.schedule(() -> {
                        if (ws == socket && !subscribed) {
                            reconcileSafely();
                            disconnected(ws, "等待 Klipper 恢复");
                        }
                    }, 500, TimeUnit.MILLISECONDS);
                }
                case "notify_klippy_ready" -> {
                    if (subscribed) disconnected(ws, "正在恢复状态订阅");
                }
            }
        } catch (JSONException e) {
            Log.w(TAG, "Invalid Moonraker message");
        }
    }

    private void merge(JSONObject changes) throws JSONException {
        Iterator<String> names = changes.keys();
        while (names.hasNext()) {
            String name = names.next();
            JSONObject incoming = changes.optJSONObject(name);
            if (incoming == null) continue;
            JSONObject existing = objects.optJSONObject(name);
            if (existing == null) {
                objects.put(name, incoming);
                continue;
            }
            Iterator<String> fields = incoming.keys();
            while (fields.hasNext()) {
                String field = fields.next();
                existing.put(field, incoming.get(field));
            }
        }
    }

    private boolean refreshConnection() {
        if (worker.isShutdown()) return false;
        status = view(objects);
        if (!status.connected()) {
            scheduleOfflineCheck();
            return false;
        }
        retrySeconds = 1;
        if (offlineCheck != null) {
            offlineCheck.cancel(false);
            offlineCheck = null;
        }
        saveConnectionChange(PrintEvents.connectionRestored(tracking));
        return true;
    }

    private void observe() {
        if (refreshConnection()) observePrint();
    }

    private void observePrint() {
        if (worker.isShutdown() || !status.connected()) return;
        JSONObject stats = objects.optJSONObject("print_stats");
        PrintEvents.Change change = PrintEvents.phase(tracking, stats, liveException());
        if (!change.tracking().equals(tracking)) {
            save(change.tracking(), change.notice() == null
                    ? Collections.emptyList() : Collections.singletonList(change.notice()));
            if (change.tracking().active().phase().equals("printing")) recentException = null;
        }
    }

    private void handleHistoryEvent(JSONObject event) {
        PrintEvents.Job job = PrintEvents.Job.from(event.optJSONObject("job"));
        if (job == null) return;
        switch (event.optString("action")) {
            case "added" -> {
                updateActive(job);
                if (subscribed) observe();
            }
            case "finished" -> {
                PrintEvents.Notice notice = terminal(job);
                if (notice == null) return;
                PrintEvents.Tracking next = isActive(job) ? tracking.withActive(null) : tracking;
                save(next, Collections.singletonList(notice));
                if (next.active() == null) recentException = null;
            }
        }
    }

    private void reconcileSafely() {
        if (worker.isShutdown()) return;
        try {
            reconcile();
        } catch (IOException e) {
            Log.w(TAG, "Moonraker history temporarily unavailable");
        }
    }

    private void reconcile() throws IOException {
        PrintEvents.CatchUp update = PrintEvents.catchUp(tracking, PAGE_SIZE,
                offset -> PrinterApi.historyJobs(printer, offset, PAGE_SIZE), this::terminal);
        if (!update.tracking().equals(tracking) || !update.notices().isEmpty()) {
            if (!Objects.equals(tracking.active(), update.tracking().active())) recentException = null;
            save(update.tracking(), update.notices());
        }
    }

    private void updateActive(PrintEvents.Job job) {
        PrintEvents.Tracking next = tracking.withActive(job);
        if (!next.equals(tracking)) {
            recentException = null;
            save(next, Collections.emptyList());
        }
    }

    private boolean isActive(PrintEvents.Job job) {
        return tracking.active() != null && tracking.active().job().key().equals(job.key());
    }

    private PrintEvents.Notice terminal(PrintEvents.Job job) {
        String reason = "";
        if (isActive(job)) {
            JSONObject stats = objects.optJSONObject("print_stats");
            if (stats != null && !job.filename().equals(stats.optString("filename"))) stats = null;
            reason = PrintEvents.reason(stats, liveException());
            JSONObject webhooks = objects.optJSONObject("webhooks");
            if (reason.isEmpty() && webhooks != null && !webhooks.optString("state").equals("ready")) {
                reason = webhooks.optString("state_message");
            }
        }
        return PrintEvents.terminal(job, reason);
    }

    private JSONObject liveException() {
        return SystemClock.elapsedRealtime() - exceptionAt < 10_000 ? recentException : null;
    }

    private void disconnected(WebSocket ws, String reason) {
        if (ws != socket) return;
        socket = null;
        ws.cancel();
        subscribed = false;
        status = new View(false, "等待重连", status.filename(), -1, reason, status.synchronizedAt());
        scheduleOfflineCheck();
        int delay = retrySeconds;
        retrySeconds = Math.min(15, retrySeconds * 2);
        worker.schedule(this::connect, delay, TimeUnit.SECONDS);
    }

    private void scheduleOfflineCheck() {
        if (offlineCheck != null || !tracking.outageId().isEmpty()) return;
        offlineCheck = worker.schedule(() -> {
            offlineCheck = null;
            if (!status.connected()) saveConnectionChange(PrintEvents.connectionLost(tracking));
        }, OFFLINE_GRACE_SECONDS, TimeUnit.SECONDS);
    }

    private void saveConnectionChange(PrintEvents.Change change) {
        if (change.notice() != null) save(change.tracking(), Collections.singletonList(change.notice()));
    }

    private synchronized void save(PrintEvents.Tracking next, List<PrintEvents.Notice> notices) {
        if (worker.isShutdown()) return;
        events.accept(next, notices);
        tracking = next;
    }

    private static View view(JSONObject objects) {
        JSONObject stats = objects.optJSONObject("print_stats");
        JSONObject webhooks = objects.optJSONObject("webhooks");
        JSONObject sd = objects.optJSONObject("virtual_sdcard");
        String state = stats == null ? "" : stats.optString("state");
        String filename = stats == null ? "" : stats.optString("filename");
        double progress = sd == null ? -1 : sd.optDouble("progress", -1);
        int percent = progress >= 0 && (state.equals("printing") || state.equals("paused"))
                ? (int) Math.round(Math.min(1, progress) * 100) : -1;
        String klipper = webhooks == null ? "" : webhooks.optString("state");
        if (!"ready".equals(klipper)) {
            String label = "shutdown".equals(klipper) ? "Klipper 已关停" : "Klipper 暂未就绪";
            String detail = webhooks == null ? label : webhooks.optString("state_message", label);
            return new View(false, label, filename, -1, detail, System.currentTimeMillis());
        }
        return new View(true, PrintEvents.label(state), filename, percent, PrintEvents.reason(stats, null),
                System.currentTimeMillis());
    }

    private void dispatch(Runnable action) {
        try {
            worker.execute(action);
        } catch (RejectedExecutionException ignored) {
            // The service was stopped while OkHttp was dispatching a callback.
        }
    }

    @Override public synchronized void close() {
        worker.shutdownNow();
        WebSocket ws = socket;
        if (ws != null) ws.cancel();
    }

    record View(boolean connected, String state, String filename, int progress, String detail, long synchronizedAt) {}
}
