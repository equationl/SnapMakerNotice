package com.equationl.klippernoti;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.json.JSONObject;

final class QqClient {
    private static final HttpUrl OFFICIAL = HttpUrl.get("https://api.bot.qq.com/");
    private final Settings.Qq credentials;
    private final HttpUrl base;
    private final OkHttpClient http;
    private String token = "";
    private long renewAt;

    QqClient(Settings.Qq credentials) {
        this(credentials, OFFICIAL, Network.QQ);
    }

    QqClient(Settings.Qq credentials, HttpUrl base, OkHttpClient http) {
        this.credentials = credentials;
        this.base = base;
        this.http = http;
    }

    void send(String content) throws IOException {
        send(Network.json("msg_type", 0, "content", content), "QQ 发送");
    }

    void reply(String messageId, String content) throws IOException {
        send(Network.json("msg_type", 0, "content", content, "msg_id", messageId, "msg_seq", 1), "QQ 回复");
    }

    private void send(JSONObject body, String action) throws IOException {
        if (!credentials.configured()) throw new Failure("QQ 尚未配对", false);
        HttpUrl url = base.newBuilder().addPathSegments("v2/users").addPathSegment(credentials.openId())
                .addPathSegment("messages").build();
        Network.Reply reply = authorized(new Request.Builder().url(url).post(Network.body(body)).build());
        requireSuccess(reply, action);
        if (reply.data().optString("id").isEmpty()) throw new Failure("QQ 响应缺少消息 ID", true);
    }

    WebSocket openGateway(WebSocketListener listener) throws IOException {
        Network.Reply reply = authorized(new Request.Builder().url(base.resolve("gateway")).build());
        requireSuccess(reply, "QQ 网关");
        String address = reply.data().optString("url");
        try {
            Request request = new Request.Builder().url(address)
                    .header("User-Agent", "KlipperNoti/0.5.0 (Android)").build();
            HttpUrl url = request.url();
            if ((base.isHttps() && !url.isHttps()) || !url.username().isEmpty() || !url.password().isEmpty()) {
                throw new IllegalArgumentException();
            }
            return http.newWebSocket(request, listener);
        } catch (IllegalArgumentException e) {
            throw new Failure("腾讯返回的网关地址无效", false);
        }
    }

    private Network.Reply authorized(Request request) throws IOException {
        String access = accessToken();
        Network.Reply reply = authorized(request, access);
        if (reply.status() == 401) {
            invalidate(access);
            reply = authorized(request, accessToken());
        }
        return reply;
    }

    private Network.Reply authorized(Request request, String access) throws IOException {
        return Network.request(http, request.newBuilder().header("Authorization", "QQBot " + access).build());
    }

    synchronized void invalidate(String expected) {
        if (expected.equals(token)) token = "";
    }

    synchronized String accessToken() throws IOException {
        if (!token.isEmpty() && System.nanoTime() < renewAt) return token;
        Network.Reply reply = Network.request(http, new Request.Builder()
                .url(base.newBuilder().addPathSegments("app/getAppAccessToken").build())
                .post(Network.body(Network.json("appId", credentials.appId(),
                        "clientSecret", credentials.secret()))).build());
        requireSuccess(reply, "QQ 凭据");
        token = reply.data().optString("access_token");
        long ttl = reply.data().optLong("expires_in", 0);
        if (token.isEmpty() || ttl <= 0) throw new Failure("QQ 响应缺少有效访问凭证", false);
        renewAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.max(1, ttl - 60));
        return token;
    }

    private static void requireSuccess(Network.Reply reply, String action) throws Failure {
        JSONObject body = reply.data();
        long code = body.optLong("err_code", body.optLong("code", 0));
        if (reply.ok() && code == 0) return;
        AppLog.w("QqClient", action + "失败（HTTP " + reply.status() + "，错误码 " + code + "）");
        if (code == 40034105 || code == 40034102) {
            throw new Failure("QQ 拒绝主动消息（" + code + "）。请检查机器人权限和「允许主动发送」", false);
        }
        boolean retryable = reply.status() == 429 || reply.status() >= 500
                || code == 40034100 || code == 50055001 || code == 50055002 || code == 50055006;
        throw new Failure(action + "失败（HTTP " + reply.status()
                + (code == 0 ? "" : "，错误码 " + code) + "）", retryable);
    }

    static final class Failure extends IOException {
        final boolean retryable;

        Failure(String message, boolean retryable) {
            super(message);
            this.retryable = retryable;
        }
    }
}
