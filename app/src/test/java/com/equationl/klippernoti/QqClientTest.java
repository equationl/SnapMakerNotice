package com.equationl.klippernoti;

import static org.junit.Assert.*;

import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.json.JSONObject;
import org.junit.Test;

public class QqClientTest {
    private static final Settings.Qq CONFIG = new Settings.Qq("test-app", "test-secret", "recipient");

    @Test public void sendsTrueProactiveC2cAndReusesTheToken() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(token("token-a"));
            server.enqueue(json("{\"id\":\"message-1\"}"));
            server.enqueue(json("{\"id\":\"message-2\"}"));
            QqClient client = client(server);
            client.send("打印完成");
            client.send("打印暂停");
            assertEquals("/app/getAppAccessToken", server.takeRequest(2, TimeUnit.SECONDS).getPath());
            RecordedRequest message = server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals("/v2/users/recipient/messages", message.getPath());
            assertEquals("QQBot token-a", message.getHeader("Authorization"));
            JSONObject body = new JSONObject(message.getBody().readUtf8());
            assertEquals(2, body.length());
            assertEquals(0, body.getInt("msg_type"));
            assertEquals("打印完成", body.getString("content"));
            assertEquals("/v2/users/recipient/messages", server.takeRequest(2, TimeUnit.SECONDS).getPath());
        }
    }

    @Test public void renewsExpiredTokenOnceAndSurfacesPermissionDenial() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(token("expired"));
            server.enqueue(json("{}").setResponseCode(401));
            server.enqueue(token("renewed"));
            server.enqueue(json("{\"err_code\":40034105}").setResponseCode(400));
            QqClient.Failure failure = assertThrows(QqClient.Failure.class, () -> client(server).send("测试"));
            assertFalse(failure.retryable);
            assertTrue(failure.getMessage().contains("40034105"));
            assertEquals(4, server.getRequestCount());
            for (int i = 0; i < 3; i++) server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals("QQBot renewed", server.takeRequest(2, TimeUnit.SECONDS).getHeader("Authorization"));
        }
    }

    @Test public void repliesPassivelyToTheOriginalC2cMessage() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(token("token-a"));
            server.enqueue(json("{\"id\":\"reply-1\"}"));
            client(server).reply("original-1", "打印中");
            server.takeRequest(2, TimeUnit.SECONDS);
            RecordedRequest reply = server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals("/v2/users/recipient/messages", reply.getPath());
            JSONObject body = new JSONObject(reply.getBody().readUtf8());
            assertEquals("original-1", body.getString("msg_id"));
            assertEquals(1, body.getInt("msg_seq"));
            assertEquals("打印中", body.getString("content"));
        }
    }

    @Test public void rejectsTokenApiBusinessErrorEvenWithHttp200() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(json("{\"code\":100016,\"message\":\"bad secret\"}"));
            QqClient.Failure failure = assertThrows(QqClient.Failure.class, () -> client(server).send("测试"));
            assertFalse(failure.retryable);
            assertTrue(failure.getMessage().contains("100016"));
            assertFalse(failure.getMessage().contains("test-secret"));
            assertEquals(1, server.getRequestCount());
        }
    }

    private static QqClient client(MockWebServer server) {
        return new QqClient(CONFIG, server.url("/"), new OkHttpClient());
    }

    private static MockResponse token(String token) {
        return json("{\"access_token\":\"" + token + "\",\"expires_in\":\"7200\"}");
    }

    private static MockResponse json(String value) {
        return new MockResponse().addHeader("Content-Type", "application/json").setBody(value);
    }
}
