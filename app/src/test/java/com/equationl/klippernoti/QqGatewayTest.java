package com.equationl.klippernoti;

import static org.junit.Assert.*;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.json.JSONObject;
import org.junit.Test;

public class QqGatewayTest {
    @Test public void subscribesToPrivateEventsAndResumesAfterServerReconnect() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            BlockingQueue<JSONObject> sent = new LinkedBlockingQueue<>();
            BlockingQueue<JSONObject> received = new LinkedBlockingQueue<>();
            String ws = server.url("/ws").toString();
            JSONObject gatewayAddress = Network.json("url", ws);
            server.enqueue(json(Network.json("access_token", "fixture-token", "expires_in", 7200)));
            server.enqueue(json(gatewayAddress));
            server.enqueue(new MockResponse().withWebSocketUpgrade(new Peer(sent, false)));
            server.enqueue(json(gatewayAddress));
            server.enqueue(new MockResponse().withWebSocketUpgrade(new Peer(sent, true)));

            Settings.Qq credentials = new Settings.Qq("fixture", "secret", "owner");
            QqClient client = new QqClient(credentials, server.url("/"), new OkHttpClient());
            try (QqGateway gateway = new QqGateway(client, received::add)) {
                gateway.start();
                assertEquals("/app/getAppAccessToken", request(server).getPath());
                RecordedRequest lookup = request(server);
                assertEquals("/gateway", lookup.getPath());
                assertEquals("QQBot fixture-token", lookup.getHeader("Authorization"));
                assertEquals("/ws", request(server).getPath());

                JSONObject identify = take(sent);
                assertEquals(2, identify.getInt("op"));
                assertEquals(1 << 25, identify.getJSONObject("d").getInt("intents"));
                assertEquals("QQBot fixture-token", identify.getJSONObject("d").getString("token"));
                assertEquals("first", take(received).getJSONObject("d").getString("id"));
                JSONObject heartbeat = take(sent);
                assertEquals(1, heartbeat.getInt("op"));
                assertEquals(3, heartbeat.getInt("d"));

                assertEquals("/gateway", request(server).getPath());
                assertEquals("/ws", request(server).getPath());
                JSONObject resume = take(sent);
                assertEquals(6, resume.getInt("op"));
                assertEquals("session", resume.getJSONObject("d").getString("session_id"));
                assertEquals(3, resume.getJSONObject("d").getInt("seq"));
                assertEquals("resumed", take(received).getJSONObject("d").getString("id"));
                assertEquals("QQ 指令已连接", gateway.status());
            }
        }
    }

    private static final class Peer extends WebSocketListener {
        private final BlockingQueue<JSONObject> sent;
        private final boolean resumed;

        Peer(BlockingQueue<JSONObject> sent, boolean resumed) {
            this.sent = sent;
            this.resumed = resumed;
        }

        @Override public void onOpen(WebSocket socket, Response response) {
            send(socket, Network.json("op", 10, "d", Network.json("heartbeat_interval", 2000)));
        }

        @Override public void onMessage(WebSocket socket, String text) {
            JSONObject packet;
            try {
                packet = new JSONObject(text);
            } catch (org.json.JSONException e) {
                throw new AssertionError(e);
            }
            sent.add(packet);
            switch (packet.optInt("op")) {
                case 2 -> {
                    send(socket, event("READY", 1, Network.json("session_id", "session")));
                    send(socket, event("GROUP_AT_MESSAGE_CREATE", 2, Network.json("id", "group")));
                    send(socket, event("C2C_MESSAGE_CREATE", 3, Network.json("id", "first")));
                }
                case 1 -> {
                    send(socket, Network.json("op", 11));
                    if (!resumed) send(socket, Network.json("op", 7));
                }
                case 6 -> {
                    send(socket, event("RESUMED", 4, new JSONObject()));
                    send(socket, event("C2C_MESSAGE_CREATE", 5, Network.json("id", "resumed")));
                }
            }
        }

        private static void send(WebSocket socket, JSONObject packet) {
            socket.send(packet.toString());
        }
    }

    private static JSONObject event(String name, int sequence, JSONObject data) {
        return Network.json("op", 0, "t", name, "s", sequence, "d", data);
    }

    private static MockResponse json(JSONObject body) {
        return new MockResponse().setHeader("Content-Type", "application/json").setBody(body.toString());
    }

    private static JSONObject take(BlockingQueue<JSONObject> queue) throws InterruptedException {
        JSONObject packet = queue.poll(6, TimeUnit.SECONDS);
        assertNotNull(packet);
        return packet;
    }

    private static RecordedRequest request(MockWebServer server) throws InterruptedException {
        RecordedRequest request = server.takeRequest(6, TimeUnit.SECONDS);
        assertNotNull(request);
        return request;
    }
}
