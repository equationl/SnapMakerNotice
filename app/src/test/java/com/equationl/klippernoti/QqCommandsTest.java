package com.equationl.klippernoti;

import static org.junit.Assert.*;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class QqCommandsTest {
    private static final Settings.Qq OWNER = new Settings.Qq("fixture", "test-secret", "bound-owner");
    private static final String JOB = "active.gcode";

    @Test public void acceptsOnlyFreshPlainOwnerMessagesAndExecutesAnIdOnce() throws Exception {
        try (MockWebServer qq = new MockWebServer(); MockWebServer printer = new MockWebServer();
             QqCommands commands = receiver(qq, printer)) {
            enqueueReply(qq, true);
            enqueueReply(qq, false);
            enqueueReply(qq, false);
            enqueueReply(qq, false);
            enqueueReply(qq, false);
            history(printer, "1");
            printing(printer);
            history(printer, "1");
            printing(printer);
            history(printer, "1");
            printer.enqueue(json(Network.json("result", "ok")));

            Instant now = Instant.now();
            commands.receive(message("other-owner", "暂停", "someone-else", now));
            commands.receive(message("old", "暂停", OWNER.openId(), now.minusSeconds(180)));
            JSONObject group = message("group", "暂停", OWNER.openId(), now);
            group.put("t", "GROUP_AT_MESSAGE_CREATE");
            commands.receive(group);
            JSONObject quoted = message("quoted", "暂停", OWNER.openId(), now);
            quoted.getJSONObject("d").put("message_type", 103);
            commands.receive(quoted);
            JSONObject bot = message("bot", "未知指令", OWNER.openId(), now);
            bot.getJSONObject("d").getJSONObject("author").put("bot", true);
            commands.receive(bot);
            JSONObject attachment = message("attachment", "未知指令", OWNER.openId(), now);
            attachment.getJSONObject("d").put("attachments", new JSONArray().put(new JSONObject()));
            commands.receive(attachment);
            JSONObject unknown = message("casual", "暂停一下", OWNER.openId(), now);
            commands.receive(unknown);
            commands.receive(unknown);
            commands.receive(message("extra", "暂停 这条打印", OWNER.openId(), now));
            commands.receive(message("multiline", "暂停\n多行内容", OWNER.openId(), now));

            JSONObject valid = message("a", " 暂停 ", OWNER.openId(), now);
            commands.receive(valid);
            commands.receive(valid);
            commands.receive(message("b", "帮助", OWNER.openId(), now));
            assertEquals("/app/getAppAccessToken", request(qq).getPath());
            assertUnsupported(reply(qq, "casual"));
            assertUnsupported(reply(qq, "extra"));
            assertUnsupported(reply(qq, "multiline"));
            assertTrue(reply(qq, "a").contains("暂停打印指令已提交"));
            assertTrue(reply(qq, "b").contains("\n风扇 辅助冷却 50\n"));
            assertEquals(6, printer.getRequestCount());
            for (int i = 0; i < 5; i++) assertEquals("GET", request(printer).getMethod());
            RecordedRequest write = request(printer);
            assertEquals("POST", write.getMethod());
            assertEquals("/printer/print/pause", write.getPath());
        }
    }

    @Test public void statusWorksWithOrWithoutTheLegacyPrefix() throws Exception {
        try (MockWebServer qq = new MockWebServer(); MockWebServer printer = new MockWebServer();
             QqCommands commands = receiver(qq, printer)) {
            enqueueReply(qq, true);
            enqueueReply(qq, false);
            history(printer, "1");
            printing(printer);
            history(printer, "1");
            printing(printer);

            Instant now = Instant.now();
            commands.receive(message("direct", "状态", OWNER.openId(), now));
            commands.receive(message("legacy", " /u1　状态 ", OWNER.openId(), now));
            assertEquals("/app/getAppAccessToken", request(qq).getPath());
            String status = reply(qq, "direct");
            assertTrue(status.contains("打印中"));
            assertTrue(status.contains(JOB));
            assertTrue(status.contains("主散热风扇  开启 · 40% · 7000 RPM"));
            assertTrue(status.contains("顶盖外排风扇  未连接"));
            assertEquals(status, reply(qq, "legacy"));
            assertEquals(4, printer.getRequestCount());
        }
    }

    @Test public void fanQueryReportsEveryFanThroughOneReadOnlyRequest() throws Exception {
        try (MockWebServer qq = new MockWebServer(); MockWebServer printer = new MockWebServer();
             QqCommands commands = receiver(qq, printer)) {
            enqueueReply(qq, true);
            enqueueReply(qq, false);
            JSONObject status = Network.json("webhooks", Network.json("state", "ready"),
                    "fan", Network.json("speed", 0.4, "rpm", 7000),
                    "fan_generic cavity_fan", Network.json("speed", 0, "rpm", 0),
                    "fan_generic e1_fan", Network.json("rpm", 1200),
                    "heater_fan e0_nozzle_fan", Network.json("speed", 1, "rpm", 2100),
                    "heater_fan power_fan", Network.json("speed", 0.5),
                    U1Accessories.COVER, Network.json("power_detected", true,
                            "exhaust_fan", Network.json("speed", 0.6),
                            "inner_fan", Network.json("speed", 0.2), "inner_fan_rpm", 845));
            printer.enqueue(json(Network.json("result", Network.json("status", status))));
            status.put(U1Accessories.COVER, Network.json("power_detected", false));
            printer.enqueue(json(Network.json("result", Network.json("status", status))));

            Instant now = Instant.now();
            commands.receive(message("fans", "风扇", OWNER.openId(), now));
            commands.receive(message("legacy", " /u1　风扇 ", OWNER.openId(), now));
            assertEquals("/app/getAppAccessToken", request(qq).getPath());
            String connected = String.join("\n",
                    "【U1】风扇状态",
                    "辅助散热风扇  关闭 · 0% · 0 RPM",
                    "顶盖外排风扇  开启 · 60% · RPM 未上报",
                    "顶盖内循环风扇  开启 · 20% · 845 RPM",
                    "主散热风扇  开启 · 40% · 7000 RPM",
                    "T1 模型冷却  启停未上报 · 输出未上报 · 1200 RPM",
                    "T2 模型冷却  未上报",
                    "T3 模型冷却  未上报",
                    "T0 热端散热  开启 · 100% · 2100 RPM",
                    "T1 热端散热  未上报",
                    "T2 热端散热  未上报",
                    "T3 热端散热  未上报",
                    "电源风扇  开启 · 50% · RPM 未上报");
            assertEquals(connected, reply(qq, "fans"));
            assertEquals(connected.replace("顶盖外排风扇  开启 · 60% · RPM 未上报", "顶盖外排风扇  未连接")
                    .replace("顶盖内循环风扇  开启 · 20% · 845 RPM", "顶盖内循环风扇  未连接"), reply(qq, "legacy"));

            Set<String> expectedObjects = new HashSet<>();
            expectedObjects.add("webhooks");
            for (U1Accessories.Fan fan : U1Accessories.Fan.values()) expectedObjects.add(fan.object);
            assertEquals(2, printer.getRequestCount());
            for (int i = 0; i < 2; i++) {
                RecordedRequest read = request(printer);
                assertEquals("GET", read.getMethod());
                assertEquals("/printer/objects/query", read.getRequestUrl().encodedPath());
                assertEquals(expectedObjects, read.getRequestUrl().queryParameterNames());
                assertEquals(expectedObjects.size(), read.getRequestUrl().querySize());
            }
        }
    }

    @Test public void readsRecentHistoryAndTheRequestedPageFromBareCommands() throws Exception {
        try (MockWebServer qq = new MockWebServer(); MockWebServer printer = new MockWebServer();
             QqCommands commands = receiver(qq, printer)) {
            enqueueReply(qq, true);
            enqueueReply(qq, false);
            enqueueReply(qq, false);
            JSONArray jobs = new JSONArray();
            for (int i = 0; i < 6; i++) {
                jobs.put(new PrintEvents.Job(Integer.toString(i), 1794181808, "file-" + i + ".gcode",
                        "completed", 600).json());
            }
            printer.enqueue(json(Network.json("result", Network.json("count", 6, "jobs", jobs))));
            printer.enqueue(json(Network.json("result", Network.json("count", 1,
                    "jobs", new JSONArray().put(jobs.getJSONObject(5))))));
            Instant now = Instant.now();
            commands.receive(message("first", "历史", OWNER.openId(), now));
            commands.receive(message("next", "历史 2", OWNER.openId(), now));
            commands.receive(message("bad", "历史 0", OWNER.openId(), now));
            assertEquals("/app/getAppAccessToken", request(qq).getPath());
            String first = reply(qq, "first");
            assertTrue(first.contains("打印历史 · 第 1 页"));
            assertTrue(first.contains("file-4.gcode"));
            assertFalse(first.contains("file-5.gcode"));
            assertTrue(first.contains("发「历史 2」查看下一页"));
            String second = reply(qq, "next");
            assertTrue(second.contains("第 2 页"));
            assertTrue(second.contains("file-5.gcode"));
            assertFalse(second.contains("历史 3"));
            assertTrue(reply(qq, "bad").contains("私聊指令"));
            assertEquals(2, printer.getRequestCount());
            assertEquals("GET", request(printer).getMethod());
            assertEquals("/server/history/list?limit=6&start=5&order=desc", request(printer).getPath());
        }
    }

    @Test public void cancelRequiresCodeAndRejectsAReplacementJobWithTheSameName() throws Exception {
        try (MockWebServer qq = new MockWebServer(); MockWebServer printer = new MockWebServer();
             QqCommands commands = receiver(qq, printer)) {
            enqueueReply(qq, true);
            enqueueReply(qq, false);
            enqueueReply(qq, false);
            history(printer, "1");
            printing(printer);
            commands.receive(message("prepare", "取消", OWNER.openId(), Instant.now()));
            request(qq);
            String confirmation = reply(qq, "prepare");
            assertTrue(confirmation.contains(JOB));
            String code = confirmationCode(confirmation);
            assertEquals(2, printer.getRequestCount());

            history(printer, "2");
            commands.receive(message("confirm", code, OWNER.openId(), Instant.now()));
            assertTrue(reply(qq, "confirm").contains("打印任务已变化"));
            commands.receive(message("reuse", code, OWNER.openId(), Instant.now()));
            assertTrue(reply(qq, "reuse").contains("确认码无效"));
            assertEquals(3, printer.getRequestCount());
            for (int i = 0; i < 3; i++) assertEquals("GET", request(printer).getMethod());
        }
    }

    @Test public void validConfirmationSendsOneCancelPost() throws Exception {
        try (MockWebServer qq = new MockWebServer(); MockWebServer printer = new MockWebServer();
             QqCommands commands = receiver(qq, printer)) {
            enqueueReply(qq, true);
            enqueueReply(qq, false);
            history(printer, "1");
            printing(printer);
            commands.receive(message("prepare", "取消", OWNER.openId(), Instant.now()));
            request(qq);
            String code = confirmationCode(reply(qq, "prepare"));
            history(printer, "1");
            printing(printer);
            history(printer, "1");
            printer.enqueue(json(Network.json("result", "ok")));
            commands.receive(message("confirm", code, OWNER.openId(), Instant.now()));
            assertTrue(reply(qq, "confirm").contains("取消打印指令已提交"));
            for (int i = 0; i < 5; i++) assertEquals("GET", request(printer).getMethod());
            RecordedRequest write = request(printer);
            assertEquals("POST", write.getMethod());
            assertEquals("/printer/print/cancel", write.getPath());
        }
    }

    @Test public void arbitraryGcodeAndOutOfRangeFanSpeedCannotReachThePrinter() throws Exception {
        try (MockWebServer qq = new MockWebServer(); MockWebServer printer = new MockWebServer();
             QqCommands commands = receiver(qq, printer)) {
            enqueueReply(qq, true);
            enqueueReply(qq, false);
            enqueueReply(qq, false);
            enqueueReply(qq, false);
            commands.receive(message("bare-gcode", "G28", OWNER.openId(), Instant.now()));
            commands.receive(message("gcode", "U1 G28", OWNER.openId(), Instant.now()));
            commands.receive(message("speed", "风扇 顶盖外排 101", OWNER.openId(), Instant.now()));
            request(qq);
            assertUnsupported(reply(qq, "bare-gcode"));
            assertUnsupported(reply(qq, "gcode"));
            assertUnsupported(reply(qq, "speed"));
            assertEquals(0, printer.getRequestCount());

            JSONObject cover = Network.json("power_detected", true, "exhaust_fan", Network.json("speed", .6));
            printer.enqueue(json(Network.json("result", Network.json("status",
                    Network.json("print_stats", new JSONObject(), "webhooks", Network.json("state", "ready"),
                            U1Accessories.COVER, cover)))));
            printer.enqueue(json(Network.json("result", Network.json("state", "success"))));
            commands.receive(message("valid", "风扇　顶盖外排 50", OWNER.openId(), Instant.now()));
            assertTrue(reply(qq, "valid").contains("50%"));
            request(printer);
            RecordedRequest write = request(printer);
            assertEquals("/printer/control/purifier", write.getPath());
            assertEquals(50, new JSONObject(write.getBody().readUtf8()).getInt("speed"));
        }
    }

    private static void assertUnsupported(String body) {
        assertTrue(body.startsWith("【U1】指令不支持或参数有误。"));
        assertTrue(body.contains("私聊指令"));
    }

    private static String confirmationCode(String content) {
        Matcher code = Pattern.compile("(?m)^确认取消 [0-9]{6}$").matcher(content);
        assertTrue(code.find());
        return code.group();
    }

    private static QqCommands receiver(MockWebServer qq, MockWebServer printer) {
        QqClient client = new QqClient(OWNER, qq.url("/"), new OkHttpClient());
        Settings.Printer endpoint = new Settings.Printer(printer.url("/"), "");
        return new QqCommands(OWNER.openId(), client, () -> endpoint, () -> true, new HashSet<String>()::add);
    }

    private static JSONObject message(String id, String text, String author, Instant time) {
        return Network.json("op", 0, "t", "C2C_MESSAGE_CREATE", "d", Network.json(
                "id", id, "content", text, "timestamp", OffsetDateTime.ofInstant(time, ZoneOffset.ofHours(8)).toString(),
                "author", Network.json("user_openid", author)));
    }

    private static void history(MockWebServer printer, String id) {
        PrintEvents.Job job = new PrintEvents.Job(id, 123, JOB, "in_progress", 60);
        printer.enqueue(json(Network.json("result", Network.json("jobs", new JSONArray().put(job.json())))));
    }

    private static void printing(MockWebServer printer) {
        JSONObject status = Network.json("print_stats", Network.json("state", "printing", "filename", JOB),
                "webhooks", Network.json("state", "ready"), "pause_resume", Network.json("is_paused", false),
                "fan", Network.json("speed", 0.4, "rpm", 7000),
                "purifier", Network.json("power_detected", false, "exhaust_fan", Network.json("speed", 0)));
        printer.enqueue(json(Network.json("result", Network.json("status", status))));
    }

    private static void enqueueReply(MockWebServer qq, boolean first) {
        if (first) qq.enqueue(json(Network.json("access_token", "fixture-token", "expires_in", 7200)));
        qq.enqueue(json(Network.json("id", "outbound-reply")));
    }

    private static String reply(MockWebServer qq, String id) throws Exception {
        RecordedRequest request = request(qq);
        assertEquals("/v2/users/bound-owner/messages", request.getPath());
        JSONObject body = new JSONObject(request.getBody().readUtf8());
        assertEquals(id, body.getString("msg_id"));
        return body.getString("content");
    }

    private static RecordedRequest request(MockWebServer server) throws InterruptedException {
        RecordedRequest request = server.takeRequest(3, TimeUnit.SECONDS);
        assertNotNull(request);
        return request;
    }

    private static MockResponse json(JSONObject body) {
        return new MockResponse().setHeader("Content-Type", "application/json").setBody(body.toString());
    }
}
