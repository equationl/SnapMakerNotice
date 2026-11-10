package com.equationl.klippernoti;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.HttpUrl;
import okhttp3.Request;
import org.json.JSONObject;

final class QqPairing {
    private static final String PORTAL = "https://q.qq.com";

    static Task create() throws IOException {
        // Wire format follows Tencent's qqbot-agent-sdk onboard.py.
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        JSONObject reply = call("/lite/create_bind_task",
                Network.json("key", Base64.getEncoder().encodeToString(key)));
        String id = reply.optString("task_id");
        if (id.isEmpty()) throw new IOException("腾讯未返回配对任务");
        String url = HttpUrl.get(PORTAL + "/qqbot/openclaw/connect.html").newBuilder()
                .addQueryParameter("task_id", id).addQueryParameter("_wv", "2").build().toString();
        return new Task(id, key, url);
    }

    static Settings.Qq poll(Task task) throws IOException, GeneralSecurityException {
        JSONObject reply = call("/lite/poll_bind_result", Network.json("task_id", task.id));
        int status = reply.optInt("status", -1);
        if (status == 0 || status == 1) return null;
        if (status == 3) throw new IOException("二维码已过期，请重新配对");
        if (status != 2) throw new IOException("腾讯返回未知配对状态");
        Settings.Qq qq = new Settings.Qq(reply.optString("bot_appid"),
                decrypt(reply.optString("bot_encrypt_secret"), task.key), reply.optString("user_openid"));
        if (!qq.configured()) throw new IOException("配对结果缺少机器人或收件人配置");
        return qq;
    }

    static String decrypt(String encoded, byte[] key) throws GeneralSecurityException {
        byte[] packet = Base64.getDecoder().decode(encoded);
        if (packet.length < 29) throw new GeneralSecurityException("配对凭据长度异常");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, Arrays.copyOf(packet, 12)));
        return new String(cipher.doFinal(packet, 12, packet.length - 12), StandardCharsets.UTF_8);
    }

    private static JSONObject call(String path, JSONObject body) throws IOException {
        Network.Reply reply = Network.request(Network.QQ, new Request.Builder().url(PORTAL + path)
                .header("Accept", "application/json")
                .header("User-Agent", "QQBotAdapter/1.2.2 (Android; KlipperNoti/0.1.0)")
                .post(Network.body(body)).build());
        int code = reply.data().optInt("retcode", -1);
        JSONObject data = reply.data().optJSONObject("data");
        if (!reply.ok() || code != 0 || data == null) {
            throw new IOException("腾讯配对接口失败（HTTP " + reply.status() + "，错误码 " + code + "）");
        }
        return data;
    }

    static final class Task {
        private final String id;
        private final byte[] key;
        final String url;

        private Task(String id, byte[] key, String url) {
            this.id = id;
            this.key = key;
            this.url = url;
        }
    }

    private QqPairing() {}
}
