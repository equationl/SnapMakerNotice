package com.equationl.klippernoti;

import java.io.IOException;
import java.net.Proxy;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONException;
import org.json.JSONObject;

final class Network {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final OkHttpClient BASE = new OkHttpClient.Builder()
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build();

    static final OkHttpClient LAN = BASE.newBuilder().proxy(Proxy.NO_PROXY)
            .pingInterval(15, TimeUnit.SECONDS).build();
    static final OkHttpClient CONTROL = LAN.newBuilder().retryOnConnectionFailure(false)
            .callTimeout(15, TimeUnit.SECONDS).build();
    static final OkHttpClient QQ = BASE.newBuilder().retryOnConnectionFailure(false)
            .callTimeout(15, TimeUnit.SECONDS).build();

    static JSONObject json(Object... fields) {
        JSONObject object = new JSONObject();
        try {
            for (int i = 0; i < fields.length; i += 2) object.put((String) fields[i], fields[i + 1]);
        } catch (JSONException e) {
            throw new IllegalArgumentException("无法编码请求数据", e);
        }
        return object;
    }

    static RequestBody body(JSONObject object) {
        return RequestBody.create(object.toString(), JSON);
    }

    static Reply request(OkHttpClient client, Request request) throws IOException {
        try (Response response = client.newCall(request).execute()) {
            JSONObject data = new JSONObject();
            ResponseBody body = response.body();
            if (body != null) {
                try {
                    data = new JSONObject(body.string());
                } catch (JSONException e) {
                    if (response.isSuccessful()) throw new IOException("接口返回的内容不是 JSON");
                }
            }
            return new Reply(response.code(), data);
        }
    }

    record Reply(int status, JSONObject data) {
        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private Network() {}
}
