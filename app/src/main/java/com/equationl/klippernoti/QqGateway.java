package com.equationl.klippernoti;

import java.io.IOException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class QqGateway implements AutoCloseable {
    private static final String TAG = "QqGateway";
    private static final int PRIVATE_AND_GROUP_MESSAGES = 1 << 25;
    private final QqClient client;
    private final Consumer<JSONObject> dispatch;
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1);
    private volatile boolean closed;
    private volatile String status = "正在连接腾讯";
    private volatile WebSocket socket;
    private ScheduledFuture<?> handshake;
    private ScheduledFuture<?> heartbeat;
    private boolean waitingForAck;
    private boolean ready;
    private String session = "";
    private String token = "";
    private long sequence = -1;
    private int retrySeconds = 2;

    QqGateway(QqClient client, Consumer<JSONObject> dispatch) {
        this.client = client;
        this.dispatch = dispatch;
        worker.setRemoveOnCancelPolicy(true);
    }

    void start() {
        post(this::connect);
    }

    String status() {
        return status;
    }

    private void connect() {
        if (closed) return;
        try {
            WebSocket opening = client.openGateway(new WebSocketListener() {
                @Override public void onMessage(WebSocket ws, String text) {
                    post(() -> receive(ws, text));
                }

                @Override public void onClosing(WebSocket ws, int code, String reason) {
                    post(() -> serverClosed(ws, code));
                }

                @Override public void onFailure(WebSocket ws, Throwable error, Response response) {
                    post(() -> serverClosed(ws, response == null ? 0 : response.code()));
                }
            });
            socket = opening;
            if (closed) {
                opening.cancel();
                return;
            }
            handshake = worker.schedule(() -> reconnect(opening, "QQ 网关握手超时", 0), 25, TimeUnit.SECONDS);
        } catch (QqClient.Failure e) {
            retry(e.getMessage(), e.retryable ? 0 : 60);
        } catch (IOException e) {
            retry("暂时无法连接 QQ 网关", 0);
        }
    }

    private void receive(WebSocket ws, String text) {
        if (closed || ws != socket) return;
        try {
            JSONObject packet = new JSONObject(text);
            switch (packet.optInt("op", -1)) {
                case 0 -> onDispatch(ws, packet);
                case 1 -> heartbeat(ws, false);
                case 7 -> reconnect(ws, "腾讯请求重连", 0);
                case 9 -> {
                    if (!packet.optBoolean("d")) forgetSession();
                    reconnect(ws, "QQ 会话需要恢复", 0);
                }
                case 10 -> hello(ws, packet.optJSONObject("d"));
                case 11 -> waitingForAck = false;
            }
        } catch (JSONException e) {
            AppLog.w(TAG, "QQ 网关消息解析失败", e);
        }
    }

    private void hello(WebSocket ws, JSONObject data) {
        if (heartbeat != null) return;
        long interval = data == null ? 0 : data.optLong("heartbeat_interval");
        if (interval < 1000 || interval > 300_000) {
            reconnect(ws, "QQ 网关返回的心跳周期无效", 0);
            return;
        }
        try {
            token = client.accessToken();
            boolean resume = !session.isEmpty() && sequence >= 0;
            JSONObject auth = resume
                    ? Network.json("token", "QQBot " + token, "session_id", session, "seq", sequence)
                    : Network.json("token", "QQBot " + token, "intents", PRIVATE_AND_GROUP_MESSAGES,
                            "shard", new JSONArray().put(0).put(1),
                            "properties", Network.json("$os", "android", "$browser", "KlipperNoti",
                                    "$device", "KlipperNoti"));
            if (!ws.send(Network.json("op", resume ? 6 : 2, "d", auth).toString())) {
                reconnect(ws, "QQ 网关鉴权未发送", 0);
                return;
            }
            long period = interval * 4 / 5;
            heartbeat = worker.scheduleWithFixedDelay(() -> heartbeat(ws, true), period, period,
                    TimeUnit.MILLISECONDS);
        } catch (IOException e) {
            reconnect(ws, "无法获取 QQ 网关凭据", 0);
        }
    }

    private void onDispatch(WebSocket ws, JSONObject packet) {
        String type = packet.optString("t");
        long received = packet.optLong("s", -1);
        if ("READY".equals(type)) {
            JSONObject data = packet.optJSONObject("d");
            session = data == null ? "" : data.optString("session_id");
            if (session.isEmpty()) {
                reconnect(ws, "QQ 网关返回的会话无效", 0);
                return;
            }
            sequence = received;
            markReady();
        } else {
            sequence = Math.max(sequence, received);
            if ("RESUMED".equals(type)) markReady();
            else if (ready && "C2C_MESSAGE_CREATE".equals(type)) dispatch.accept(packet);
        }
    }

    private void markReady() {
        ready = true;
        retrySeconds = 2;
        if (handshake != null) handshake.cancel(false);
        status = "QQ 指令已连接";
        AppLog.i(TAG, status);
    }

    private void heartbeat(WebSocket ws, boolean checkAck) {
        if (closed || ws != socket) return;
        Object lastSequence = sequence < 0 ? JSONObject.NULL : sequence;
        if ((checkAck && waitingForAck)
                || !ws.send(Network.json("op", 1, "d", lastSequence).toString())) {
            reconnect(ws, "QQ 心跳超时", 0);
            return;
        }
        waitingForAck = true;
    }

    private void serverClosed(WebSocket ws, int code) {
        if (ws != socket) return;
        if (code == 401 || code == 4004) {
            client.invalidate(token);
            forgetSession();
        } else if (code == 4006 || code == 4007 || (code >= 4900 && code <= 4913)) {
            forgetSession();
        }
        if (code == 4001 || code == 4002 || (code >= 4010 && code <= 4014)
                || code == 4914 || code == 4915) {
            disconnect(ws);
            status = "QQ 指令连接被拒（" + code + "），请检查机器人权限";
            AppLog.w(TAG, status);
            return;
        }
        String reason = code == 0 ? "QQ 网关暂时断开" : "QQ 网关断开（" + code + "）";
        reconnect(ws, reason, code == 4008 || code == 429 ? 60 : 0);
    }

    private void forgetSession() {
        session = "";
        sequence = -1;
    }

    private void reconnect(WebSocket ws, String reason, int delay) {
        if (ws != socket) return;
        disconnect(ws);
        retry(reason, delay);
    }

    private void disconnect(WebSocket ws) {
        socket = null;
        ws.cancel();
        if (handshake != null) handshake.cancel(false);
        if (heartbeat != null) heartbeat.cancel(false);
        heartbeat = null;
        ready = false;
        waitingForAck = false;
    }

    private void retry(String reason, int delay) {
        if (closed) return;
        String nextStatus = reason + "，等待重连";
        if (!nextStatus.equals(status)) AppLog.w(TAG, nextStatus);
        status = nextStatus;
        int seconds = Math.max(retrySeconds, delay);
        retrySeconds = Math.min(60, retrySeconds * 2);
        worker.schedule(this::connect, seconds, TimeUnit.SECONDS);
    }

    private void post(Runnable task) {
        try {
            worker.execute(task);
        } catch (RejectedExecutionException ignored) {
            // The relay was disabled while the callback was arriving.
        }
    }

    @Override public void close() {
        closed = true;
        worker.shutdownNow();
        WebSocket active = socket;
        if (active != null) active.cancel();
    }
}
