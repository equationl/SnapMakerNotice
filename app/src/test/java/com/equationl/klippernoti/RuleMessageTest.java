package com.equationl.klippernoti;

import static org.junit.Assert.*;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class RuleMessageTest {
    private static final Settings.Printer PRINTER = new Settings.Printer(Settings.printerUrl("192.168.10.176"), "");
    private static final EventRule RULE = new EventRule("仓温通知", true,
            List.of(List.of(new EventRule.Condition(EventRule.Preset.CHAMBER.source(), EventRule.Comparison.GE, 55))),
            List.of(new EventRule.Action(EventRule.ActionType.QQ_MESSAGE, "{{规则名称}}", 0)), Collections.emptyList());
    private static final long AT = 1794364800000L;

    @Test public void rendersMetadataAndTypedValuesWithUnitsFromOneSnapshot() {
        JSONObject status = Network.json("temperature_sensor cavity", Network.json("temperature", 55.25),
                "print_stats", Network.json("filename", "test.gcode", "state", "printing",
                        "info", Network.json("current_layer", 123)),
                "virtual_sdcard", Network.json("progress", 0.426));
        String actual = render("{{规则名称}} · {{触发分支}}\n{{触发条件}}\n{{打印文件}} {{打印状态}}\n"
                + "{{仓温}} / {{打印进度}} / {{当前层数}}\n{{打印机地址}}", status);
        assertEquals("仓温通知 · 条件成立\n仓温 ≥ 55 °C\ntest.gcode 打印中\n"
                + "55.3 °C / 42.6% / 123\nhttp://192.168.10.176/", actual);
        assertEquals(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(AT)), render("{{时间}}", status));
        assertEquals("否则", RuleMessage.render("{{触发分支}}", RULE, EventRule.Branch.OTHERWISE, PRINTER, status, AT));
    }

    @Test public void printerAddressVariableFollowsTheCurrentEndpoint() {
        Settings.Printer moved = new Settings.Printer(Settings.printerUrl("192.168.10.177"), "", PRINTER.scope());
        assertEquals("http://192.168.10.177/", RuleMessage.render("{{打印机地址}}", RULE,
                EventRule.Branch.MATCHED, moved, new JSONObject(), AT));
    }

    @Test public void fansDistinguishOffMissingRpmAndDisconnected() {
        JSONObject status = Network.json("fan", Network.json("speed", 0, "rpm", 0),
                "purifier", Network.json("power_detected", true, "exhaust_fan", Network.json("speed", 0.5)));
        assertEquals("0% · 0 RPM · 关闭",
                render("{{主散热风扇.输出百分比}} · {{主散热风扇.实测转速}} · {{主散热风扇.启停状态}}", status));
        assertEquals("50% · 未上报", render("{{顶盖外排风扇.输出百分比}} · {{顶盖外排风扇.实测转速}}", status));
        JSONObject disconnected = Network.json("purifier", Network.json("power_detected", false,
                "inner_fan", Network.json("speed", 0), "inner_fan_rpm", 0));
        assertEquals("未连接 / 未连接", render("{{顶盖内循环风扇.输出百分比}} / {{顶盖内循环风扇.实测转速}}", disconnected));
        assertEquals("未上报", render("{{仓温}}", new JSONObject()));
    }

    @Test public void customFieldsTraverseArraysAndSubstitutionDoesNotEvaluateInsertedText() {
        String token = RuleMessage.customToken("toolhead", "position.2");
        JSONObject status = Network.json("toolhead", Network.json("position", new JSONArray().put(1).put(2).put(3)),
                "print_stats", Network.json("filename", "$5\\{{仓温}}.gcode"));
        assertEquals("Z=3", render("Z=" + token, status));
        assertEquals("$5\\{{仓温}}.gcode", render("{{打印文件}}", status));
        assertEquals("未上报", render("{{字段:toolhead|position.8}}", status));
    }

    @Test public void validatesPlaceholdersAndAcceptsLiteralJsonBraces() {
        assertThrows(IllegalArgumentException.class, () -> RuleMessage.validate("  "));
        assertThrows(IllegalArgumentException.class, () -> RuleMessage.validate("{{拼写错误}}"));
        assertThrows(IllegalArgumentException.class, () -> RuleMessage.validate("温度 {{仓温"));
        assertThrows(IllegalArgumentException.class, () -> RuleMessage.validate("{{字段:toolhead}}"));
        assertThrows(IllegalArgumentException.class, () -> RuleMessage.customToken("toolhead", "position..2"));
        String json = "{\"outer\":{\"inner\":123}}";
        assertEquals(json, render(json, new JSONObject()));
        assertEquals("未知字段 未上报", render("未知字段 {{字段:missing|value}}", new JSONObject()));
    }

    @Test public void defaultPrintEventTemplatePreservesTheOriginalMessageForEveryEvent() {
        EventRule rule = EventRule.defaultPrintNotifications();
        String template = rule.whenTrue().get(0).argument();
        for (PrintEvents.Kind kind : PrintEvents.Kind.values()) {
            PrintEvents.Notice notice = PrintEvents.preview(kind);
            assertEquals(kind, notice.kind());
            assertEquals(notice.body(), RuleMessage.renderPrintEvent(template, rule, PRINTER, notice, AT));
            String filename = notice.filename().isEmpty() ? "无" : "示例任务.gcode";
            assertEquals(notice.title() + " / " + filename,
                    RuleMessage.renderPrintEvent("{{打印事件名称}} / {{事件文件}}", rule, PRINTER, notice, AT));
        }
        EventRule field = new EventRule("Incorrect trigger", true, RULE.groups(), rule.whenTrue(), List.of());
        assertThrows(IllegalArgumentException.class, field::validate);
    }

    @Test public void fetchesMessageVariablesFromBothBranchesBeyondTriggerFields() throws Exception {
        EventRule.Action message = new EventRule.Action(EventRule.ActionType.QQ_MESSAGE,
                "{{打印文件}} {{顶盖内循环风扇.实测转速}} {{字段:toolhead|position.2}}", 0);
        EventRule rule = new EventRule("消息", true, RULE.groups(), Collections.emptyList(), List.of(message));
        JSONObject fields = EventRuleRunner.fields(List.of(new EventRuleStore.Entry("id", "version", rule,
                EventRule.Branch.UNKNOWN, null)));
        assertEquals("filename", fields.getJSONArray("print_stats").getString(0));
        assertEquals("position", fields.getJSONArray("toolhead").getString(0));
        assertEquals("inner_fan_rpm", fields.getJSONArray("purifier").getString(2));
        assertEquals("temperature", fields.getJSONArray("temperature_sensor cavity").getString(0));
        assertEquals(rule, EventRule.from(new JSONObject(rule.json().toString())));
        assertEquals("QQ 私信 · {{打印文件}} {{顶盖内循环风扇.实测转速}} {{字段:toolhead|position.2}}", message.describe());
    }

    @Test public void renderedMessageUsesExistingProactiveQqEndpoint() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setBody("{\"access_token\":\"token-a\",\"expires_in\":7200}"));
            server.enqueue(new MockResponse().setBody("{\"id\":\"message-1\"}"));
            QqClient client = new QqClient(new Settings.Qq("fixture", "fixture-secret", "owner"),
                    server.url("/"), new OkHttpClient());
            String content = render("{{规则名称}}\n仓温 {{仓温}}", Network.json(
                    U1Accessories.CHAMBER, Network.json("temperature", 55)));
            client.send(content);
            server.takeRequest(2, TimeUnit.SECONDS);
            RecordedRequest request = server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals("/v2/users/owner/messages", request.getPath());
            JSONObject body = new JSONObject(request.getBody().readUtf8());
            assertEquals("仓温通知\n仓温 55 °C", body.getString("content"));
            assertFalse(body.has("msg_id"));
        }
    }

    @Test public void temporaryQqFailureIsRetryableAndTheCapturedTextCanBeResent() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setBody("{\"access_token\":\"token-a\",\"expires_in\":7200}"));
            server.enqueue(new MockResponse().setResponseCode(503).setBody("{}"));
            server.enqueue(new MockResponse().setBody("{\"id\":\"message-1\"}"));
            QqClient client = new QqClient(new Settings.Qq("fixture", "fixture-secret", "owner"),
                    server.url("/"), new OkHttpClient());
            String captured = render("仓温 {{仓温}}", Network.json(
                    U1Accessories.CHAMBER, Network.json("temperature", 56)));
            assertTrue(assertThrows(QqClient.Failure.class, () -> client.send(captured)).retryable);
            client.send(captured);
            server.takeRequest(2, TimeUnit.SECONDS);
            JSONObject first = new JSONObject(server.takeRequest(2, TimeUnit.SECONDS).getBody().readUtf8());
            JSONObject retry = new JSONObject(server.takeRequest(2, TimeUnit.SECONDS).getBody().readUtf8());
            assertEquals("仓温 56 °C", retry.getString("content"));
            assertEquals(first.toString(), retry.toString());
        }
    }

    private static String render(String template, JSONObject status) {
        return RuleMessage.render(template, RULE, EventRule.Branch.MATCHED, PRINTER, status, AT);
    }
}
