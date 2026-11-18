package com.equationl.klippernoti;

import static com.equationl.klippernoti.EventRule.Branch.MATCHED;
import static com.equationl.klippernoti.EventRule.Branch.OTHERWISE;
import static com.equationl.klippernoti.EventRule.Branch.UNKNOWN;
import static com.equationl.klippernoti.EventRule.Comparison.EQ;
import static com.equationl.klippernoti.EventRule.Comparison.GE;
import static com.equationl.klippernoti.EventRule.Comparison.NE;
import static com.equationl.klippernoti.EventRule.FanMetric.OUTPUT;
import static com.equationl.klippernoti.EventRule.FanMetric.RPM;
import static com.equationl.klippernoti.EventRule.FanMetric.STATE;
import static com.equationl.klippernoti.EventRule.Preset.AUXILIARY_FAN;
import static com.equationl.klippernoti.EventRule.Preset.EXHAUST_FAN;
import static com.equationl.klippernoti.EventRule.Preset.INNER_FAN;
import static com.equationl.klippernoti.EventRule.Preset.MAIN_FAN;
import static org.junit.Assert.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class EventRuleTest {
    private static final EventRule.Condition CHAMBER =
            new EventRule.Condition(EventRule.Preset.CHAMBER.source(), GE, 55);
    private static final EventRule.Condition PRINTING =
            new EventRule.Condition(EventRule.Preset.PRINT_STATE.source(), EQ, "printing");
    private static final EventRule.Action FAN_ON = EventRule.Action.fan(U1Accessories.Fan.EXHAUST, 50);
    private static final EventRule.Action FAN_OFF = EventRule.Action.fan(U1Accessories.Fan.EXHAUST, 0);

    @Test public void thresholdIncludesExactlyFiftyFiveAndUsesElseBelowIt() {
        EventRule rule = rule(List.of(List.of(CHAMBER)));
        assertEquals(OTHERWISE, rule.evaluate(chamber(54.99)));
        assertEquals(MATCHED, rule.evaluate(chamber(55)));
        assertEquals(MATCHED, rule.evaluate(chamber(55.01)));
        assertEquals(List.of(FAN_ON), rule.actions(MATCHED));
        assertEquals(List.of(FAN_OFF), rule.actions(OTHERWISE));
    }

    @Test public void missingReadingCannotTurnOffFanThroughOtherwise() {
        EventRule rule = rule(List.of(List.of(CHAMBER)));
        assertEquals(UNKNOWN, rule.evaluate(new JSONObject()));
        assertEquals(UNKNOWN, rule.evaluate(chamber(JSONObject.NULL)));
        assertEquals(UNKNOWN, rule.evaluate(chamber("55")));
        assertTrue(rule.actions(UNKNOWN).isEmpty());
    }

    @Test public void groupsUseAndWithinOrAndResolveUnknownOnlyWhenPossible() throws JSONException {
        EventRule.Condition cover = new EventRule.Condition(EventRule.Preset.COVER.source(), EQ, true);
        EventRule rule = rule(List.of(List.of(CHAMBER, PRINTING), List.of(cover)));
        JSONObject data = chamber(56);
        assertEquals(UNKNOWN, rule.evaluate(data));
        data.put("print_stats", Network.json("state", "printing"));
        assertEquals(MATCHED, rule.evaluate(data));
        data.put("print_stats", Network.json("state", "paused"));
        data.put(U1Accessories.COVER, Network.json("power_detected", false));
        assertEquals(OTHERWISE, rule.evaluate(data));
        data.remove(U1Accessories.CHAMBER);
        assertEquals(OTHERWISE, rule.evaluate(data));
        data.put(U1Accessories.COVER, Network.json("power_detected", true));
        assertEquals(MATCHED, rule.evaluate(data));
    }

    @Test public void customTypedFieldsCanTraverseObjectsAndArrays() throws JSONException {
        EventRule.Source source = new EventRule.Source(null, "toolhead", "position.2", EventRule.ValueType.NUMBER);
        EventRule.Condition height = new EventRule.Condition(source, GE, 12.5);
        JSONObject data = Network.json("toolhead", Network.json("position", new JSONArray().put(0).put(0).put(12.5)));
        assertEquals(MATCHED, height.evaluate(data));
        EventRule.Condition message = new EventRule.Condition(
                new EventRule.Source(null, "display_status", "message", EventRule.ValueType.TEXT), NE, "42");
        assertEquals(UNKNOWN, message.evaluate(Network.json("display_status", Network.json("message", 42))));
        assertEquals(OTHERWISE, message.evaluate(Network.json("display_status", Network.json("message", "42"))));
        assertEquals(MATCHED, message.evaluate(Network.json("display_status", Network.json("message", "Ready"))));
    }

    @Test public void fanConditionsUseReportedOutputRpmAndState() throws JSONException {
        JSONObject purifier = Network.json("power_detected", true,
                "exhaust_fan", Network.json("speed", 0.5),
                "inner_fan", Network.json("speed", 0.25), "inner_fan_rpm", 1387);
        JSONObject data = Network.json("fan", Network.json("speed", 0.4, "rpm", 7002.5),
                "fan_generic cavity_fan", Network.json("speed", 0, "rpm", 0),
                "purifier", purifier);

        assertEquals(MATCHED, new EventRule.Condition(MAIN_FAN.source(OUTPUT), EQ, 40).evaluate(data));
        assertEquals(MATCHED, new EventRule.Condition(MAIN_FAN.source(RPM), GE, 7000).evaluate(data));
        assertEquals(MATCHED, new EventRule.Condition(AUXILIARY_FAN.source(RPM), EQ, 0).evaluate(data));
        assertEquals(MATCHED, new EventRule.Condition(AUXILIARY_FAN.source(STATE), EQ, false).evaluate(data));
        assertEquals(MATCHED, new EventRule.Condition(EXHAUST_FAN.source(OUTPUT), EQ, 50).evaluate(data));
        assertEquals(UNKNOWN, new EventRule.Condition(EXHAUST_FAN.source(RPM), EQ, 0).evaluate(data));
        assertEquals(MATCHED, new EventRule.Condition(INNER_FAN.source(RPM), EQ, 1387).evaluate(data));
        assertEquals(MATCHED, new EventRule.Condition(INNER_FAN.source(STATE), EQ, true).evaluate(data));

        purifier.put("power_detected", false);
        purifier.put("exhaust_fan", Network.json("speed", 0));
        purifier.put("inner_fan", Network.json("speed", 0));
        purifier.put("inner_fan_rpm", 0);
        assertEquals(UNKNOWN, new EventRule.Condition(EXHAUST_FAN.source(STATE), EQ, false).evaluate(data));
        assertEquals(UNKNOWN, new EventRule.Condition(INNER_FAN.source(RPM), EQ, 0).evaluate(data));
    }

    @Test public void fanMetricsRoundTripAndRequestTheCoverConnectionAndRpmFields() throws JSONException {
        EventRule.Condition output = new EventRule.Condition(EXHAUST_FAN.source(OUTPUT), GE, 30);
        EventRule.Condition rpm = new EventRule.Condition(INNER_FAN.source(RPM), GE, 1000);
        EventRule.Condition state = new EventRule.Condition(MAIN_FAN.source(STATE), EQ, true);
        EventRule rule = rule(List.of(List.of(CHAMBER, output, rpm, state)));
        assertEquals(rule, EventRule.from(new JSONObject(rule.json().toString())));
        assertEquals("主散热风扇 · 启停状态 ＝ 开启", state.describe());
        assertEquals("顶盖内循环风扇 · 实测转速 ≥ 1000 RPM", rpm.describe());

        JSONObject fields = EventRuleRunner.fields(List.of(new EventRuleStore.Entry("id", "version", rule, UNKNOWN, null)));
        JSONArray cover = fields.getJSONArray("purifier");
        assertEquals(4, cover.length());
        assertEquals("power_detected", cover.getString(0));
        assertEquals("exhaust_fan", cover.getString(1));
        assertEquals("inner_fan", cover.getString(2));
        assertEquals("inner_fan_rpm", cover.getString(3));
        assertEquals("speed", fields.getJSONArray("fan").getString(0));
    }

    @Test public void storesTypedConditionsAndOrderedActionsWithoutChangingScript() throws Exception {
        EventRule.Action macro = new EventRule.Action(EventRule.ActionType.GCODE, "M117 Hot\nRESPOND MSG=\"Ready\"", 0);
        EventRule.Condition custom = new EventRule.Condition(
                new EventRule.Source(null, "gcode_macro TEST", "enabled", EventRule.ValueType.BOOLEAN), EQ, true);
        EventRule rule = new EventRule("Test", false, List.of(List.of(CHAMBER, custom), List.of(PRINTING)),
                List.of(FAN_ON, macro), List.of(FAN_OFF));
        rule.validate();
        assertEquals(rule, EventRule.from(new JSONObject(rule.json().toString())));
        assertEquals("G-code · M117 Hot", macro.describe());
    }

    @Test public void defaultNotificationsUseTheSameEventTriggerAndActionsAsUserRules() throws Exception {
        EventRule rule = EventRule.defaultPrintNotifications();
        rule.validate();
        assertTrue(rule.enabled());
        assertEquals(EnumSet.allOf(PrintEvents.Kind.class), rule.printEvents());
        assertEquals(List.of(EventRule.ActionType.QQ_MESSAGE, EventRule.ActionType.PLAY_SOUND),
                rule.whenTrue().stream().map(EventRule.Action::type).toList());
        assertEquals(rule, EventRule.from(new JSONObject(rule.json().toString())));
        for (PrintEvents.Kind kind : PrintEvents.Kind.values()) {
            assertTrue(rule.matches(kind));
            assertFalse(rule.withEnabled(false).matches(kind));
            assertEquals(kind, rule.whenTrue().get(1).soundKind(kind));
        }
        EventRule.Action light = new EventRule.Action(EventRule.ActionType.LIGHT_ON, "", 0);
        EventRule.Action fixedSound = EventRule.Action.sound(PrintEvents.Kind.COMPLETED);
        EventRule custom = new EventRule("Custom", true, List.of(), List.of(light, fixedSound), List.of(),
                Set.of(PrintEvents.Kind.ERROR));
        custom.validate();
        assertEquals(custom, EventRule.from(custom.json()));
        assertEquals(UNKNOWN, custom.evaluate(chamber(56)));
        assertTrue(custom.matches(PrintEvents.Kind.ERROR));
        assertFalse(custom.matches(PrintEvents.Kind.COMPLETED));
        assertEquals(PrintEvents.Kind.COMPLETED, fixedSound.soundKind(PrintEvents.Kind.ERROR));
    }

    @Test public void legacyFieldRulesStillLoadAndCanSelectAFixedSound() throws Exception {
        JSONObject saved = rule(List.of(List.of(CHAMBER))).json();
        saved.remove("print_events");
        EventRule restored = EventRule.from(saved);
        restored.validate();
        assertFalse(restored.eventTriggered());
        assertEquals(MATCHED, restored.evaluate(chamber(60)));
        EventRule withSound = new EventRule("Fixed sound", true, restored.groups(),
                List.of(EventRule.Action.sound(PrintEvents.Kind.ERROR)), List.of());
        withSound.validate();
        assertEquals(withSound, EventRule.from(withSound.json()));
        EventRule invalid = new EventRule("Event sound", true, restored.groups(),
                List.of(EventRule.Action.sound(null)), List.of());
        assertThrows(IllegalArgumentException.class, invalid::validate);
    }

    @Test public void upgradingTheOriginalNotificationRulePreservesItsActionsAndEnabledState() {
        EventRule defaults = EventRule.defaultPrintNotifications();
        Set<PrintEvents.Kind> oldKinds = EnumSet.copyOf(defaults.printEvents());
        oldKinds.remove(PrintEvents.Kind.PRINTER_ONLINE);
        oldKinds.remove(PrintEvents.Kind.PRINTER_OFFLINE);
        EventRule old = new EventRule(defaults.name(), false, List.of(), List.of(defaults.whenTrue().get(0)),
                List.of(), oldKinds);
        EventRule narrowed = new EventRule(defaults.name(), true, List.of(), defaults.whenTrue(),
                List.of(), Set.of(PrintEvents.Kind.COMPLETED));
        EventRuleStore.Entry changed = new EventRuleStore.Entry("narrowed", "v1", narrowed, UNKNOWN, null);
        EventRule withControl = new EventRule(defaults.name(), true, List.of(), List.of(FAN_ON), List.of(), oldKinds);
        EventRuleStore.Entry control = new EventRuleStore.Entry("control", "v1", withControl, UNKNOWN, null);
        EventRuleStore.Run run = new EventRuleStore.Run(100, MATCHED, "上次通知");
        List<EventRuleStore.Entry> rules = new ArrayList<>(List.of(changed, control,
                new EventRuleStore.Entry("original", "v1", old, UNKNOWN, run)));

        EventRuleStore.upgradeDefaultNotifications(rules);
        assertSame(changed, rules.get(0));
        assertSame(control, rules.get(1));
        EventRuleStore.Entry upgraded = rules.get(2);
        assertEquals("original", upgraded.id());
        assertNotEquals("v1", upgraded.version());
        assertFalse(upgraded.rule().enabled());
        assertEquals(old.whenTrue(), upgraded.rule().whenTrue());
        assertEquals(defaults.printEvents(), upgraded.rule().printEvents());
        assertEquals(run, upgraded.run());
        EventRuleStore.upgradeDefaultNotifications(rules);
        assertSame(upgraded, rules.get(2));

        rules.remove(2);
        EventRuleStore.upgradeDefaultNotifications(rules);
        assertEquals(List.of(changed, control), rules);
    }

    @Test public void eventRulesDoNotAddTelemetryPollingFields() {
        EventRule rule = EventRule.defaultPrintNotifications();
        JSONObject fields = EventRuleRunner.fields(List.of(new EventRuleStore.Entry("id", "version", rule, UNKNOWN, null)));
        assertEquals(1, fields.length());
        assertTrue(fields.has("webhooks"));
    }

    @Test public void rejectsIncompleteOrIllTypedRules() {
        EventRule incomplete = rule(Collections.emptyList());
        assertThrows(IllegalArgumentException.class, incomplete::validate);
        assertThrows(IllegalArgumentException.class,
                () -> new EventRule.Condition(EventRule.Preset.COVER.source(), GE, true));
        assertThrows(IllegalArgumentException.class,
                () -> new EventRule.Condition(EventRule.Preset.CHAMBER.source(), GE, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> EventRule.Action.fan(U1Accessories.Fan.EXHAUST, 101));
        assertThrows(IllegalArgumentException.class, () -> EventRule.Action.fan(U1Accessories.Fan.POWER, 50));
    }

    @Test public void pollsOnlyRequestedFieldsAndRejectsNonReadyStatus() throws Exception {
        EventRule.Condition position = new EventRule.Condition(
                new EventRule.Source(null, "toolhead", "position.2", EventRule.ValueType.NUMBER), GE, 55);
        EventRule rule = rule(List.of(List.of(CHAMBER, position), List.of(CHAMBER)));
        JSONObject fields = EventRuleRunner.fields(List.of(new EventRuleStore.Entry("id", "version", rule, UNKNOWN, null)));
        assertEquals("state", fields.getJSONArray("webhooks").getString(0));
        assertEquals(1, fields.getJSONArray(U1Accessories.CHAMBER).length());
        assertEquals("temperature", fields.getJSONArray(U1Accessories.CHAMBER).getString(0));
        assertEquals("position", fields.getJSONArray("toolhead").getString(0));

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(reply(Network.json("status", Network.json("webhooks", Network.json("state", "shutdown")))));
            Settings.Printer printer = new Settings.Printer(server.url("/"), "fixture-key");
            assertThrows(IOException.class, () -> PrinterApi.readRuleStatus(printer, fields));
            RecordedRequest query = server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals("POST", query.getMethod());
            assertEquals("/printer/objects/query", query.getPath());
            assertEquals("fixture-key", query.getHeader("X-Api-Key"));
            assertEquals(3, new JSONObject(query.getBody().readUtf8()).getJSONObject("objects").length());
        }
    }

    @Test public void customScriptChecksCurrentRuleBeforeUsingControlEndpoint() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            Settings.Printer printer = new Settings.Printer(server.url("/"), "");
            EventRule.Action action = new EventRule.Action(EventRule.ActionType.GCODE, "M117 Test\nM400", 0);
            assertThrows(IOException.class, () -> EventRuleRunner.perform(printer, action, () -> false));
            assertEquals(0, server.getRequestCount());
            server.enqueue(reply("ok"));
            EventRuleRunner.perform(printer, action, () -> true);
            RecordedRequest command = server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals("POST", command.getMethod());
            assertEquals("/printer/gcode/script", command.getPath());
            assertEquals(action.argument(), new JSONObject(command.getBody().readUtf8()).getString("script"));
        }
    }

    private static JSONObject chamber(Object temperature) {
        return Network.json(U1Accessories.CHAMBER, Network.json("temperature", temperature));
    }

    private static EventRule rule(List<List<EventRule.Condition>> groups) {
        return new EventRule("Exhaust", true, groups, List.of(FAN_ON), List.of(FAN_OFF));
    }

    private static MockResponse reply(Object result) {
        return new MockResponse().addHeader("Content-Type", "application/json")
                .setBody(Network.json("result", result).toString());
    }
}
