package com.equationl.klippernoti;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class PrinterApiTest {
    private static final PrintEvents.Job CURRENT = new PrintEvents.Job("000007", 100,
            "same.gcode", "in_progress", 0);

    @Test public void readsU1LayerAndFourNozzlesAndExposesOnlyValidActions() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(history(CURRENT));
            server.enqueue(status("printing", false));
            PrinterApi.Panel panel = PrinterApi.readPanel(config(server));
            assertEquals(43, panel.progress());
            assertEquals(142, panel.layer());
            assertEquals(485, panel.layers());
            assertEquals(12016, panel.duration(), 0);
            assertEquals(5, panel.temperatures().size());
            assertTrue(panel.temperatures().get(1).active());
            assertTrue(panel.allows(PrinterApi.Action.PAUSE));
            assertTrue(panel.allows(PrinterApi.Action.CANCEL));
            assertFalse(panel.allows(PrinterApi.Action.RESUME));
        }
    }

    @Test public void dashboardDiscoversRegisteredTemperaturesAndReadsHostCpu() throws Exception {
        String customHeater = "heater_generic heated_chamber";
        String customSensor = "temperature_sensor electronics";
        String driverX = "tmc2240 stepper_x";
        String driverY = "tmc2240 stepper_y";
        JSONObject base = objects("printing", false)
                .put(U1Accessories.CHAMBER, Network.json("temperature", 31.5))
                .put("heaters", Network.json(
                        "available_heaters", new JSONArray().put("extruder").put(customHeater),
                        "available_sensors", new JSONArray().put(customHeater).put(customSensor).put(U1Accessories.CHAMBER),
                        "available_monitors", new JSONArray().put(driverX).put(driverY)));
        JSONObject extra = Network.json(
                customHeater, Network.json("temperature", 38, "target", 45),
                customSensor, Network.json("temperature", 0),
                driverX, Network.json("temperature", 49),
                driverY, Network.json("temperature", JSONObject.NULL));
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(history(CURRENT));
            server.enqueue(response(Network.json("result", Network.json("status", base))));
            server.enqueue(response(Network.json("result", Network.json("status", extra))));
            server.enqueue(response(Network.json("result", Network.json("cpu_temp", 60.25))));

            PrinterApi.Panel panel = PrinterApi.readDashboard(config(server));
            Map<String, PrinterApi.Temperature> readings = panel.temperatures().stream().collect(
                    Collectors.toMap(PrinterApi.Temperature::objectName, reading -> reading));
            assertEquals(11, readings.size());
            assertEquals(31.5, readings.get(U1Accessories.CHAMBER).current(), 0);
            assertEquals(45, readings.get(customHeater).target(), 0);
            assertEquals(0, readings.get(customSensor).current(), 0);
            assertEquals("X 轴驱动", readings.get(driverX).name());
            assertTrue(Double.isNaN(readings.get(driverY).current()));
            assertEquals(60.25, readings.get("machine/proc_stats").current(), 0);
            assertTrue(readings.get("extruder").active());
            assertTrue(panel.allows(PrinterApi.Action.PAUSE));

            assertEquals("/server/history/list", server.takeRequest(2, TimeUnit.SECONDS).getRequestUrl().encodedPath());
            assertTrue(server.takeRequest(2, TimeUnit.SECONDS).getRequestUrl().queryParameterNames().contains("heaters"));
            RecordedRequest extraQuery = server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals(Set.of(customHeater, customSensor, driverX, driverY), extraQuery.getRequestUrl().queryParameterNames());
            assertEquals(4, extraQuery.getRequestUrl().querySize());
            RecordedRequest cpuQuery = server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals("/machine/proc_stats", cpuQuery.getPath());
            assertEquals("fixture-key", cpuQuery.getHeader("X-Api-Key"));
        }
    }

    @Test public void dashboardKeepsCoreReadingsWhenOptionalTemperatureEndpointsFail() throws Exception {
        String monitor = "tmc2240 stepper_x";
        JSONObject base = objects("printing", false).put("heaters", Network.json(
                "available_monitors", new JSONArray().put(monitor)));
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(history(CURRENT));
            server.enqueue(response(Network.json("result", Network.json("status", base))));
            server.enqueue(new MockResponse().setResponseCode(503));
            server.enqueue(new MockResponse().setResponseCode(404));

            Map<String, PrinterApi.Temperature> readings = PrinterApi.readDashboard(config(server))
                    .temperatures().stream().collect(Collectors.toMap(PrinterApi.Temperature::objectName, reading -> reading));
            assertEquals(6, readings.size());
            assertEquals(80, readings.get(PrinterApi.BED).current(), 0);
            assertTrue(Double.isNaN(readings.get(monitor).current()));
        }
    }

    @Test public void pausedJobAcceptsResumeViaDocumentedPost() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(history(CURRENT));
            server.enqueue(status("paused", true));
            server.enqueue(history(CURRENT));
            server.enqueue(response(Network.json("result", "ok")));
            PrinterApi.execute(config(server), PrinterApi.Action.RESUME,
                    PrinterApi.panel(objects("paused", true), CURRENT));
            for (int i = 0; i < 3; i++) {
                assertEquals("GET", server.takeRequest(2, TimeUnit.SECONDS).getMethod());
            }
            RecordedRequest command = server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals("POST", command.getMethod());
            assertEquals("/printer/print/resume", command.getPath());
            assertEquals("fixture-key", command.getHeader("X-Api-Key"));
        }
    }

    @Test public void cancelsNeitherOldNorReplacementJobWhenTheFileNameIsTheSame() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(history(CURRENT));
            server.enqueue(status("printing", false));
            server.enqueue(history(new PrintEvents.Job("000008", 101, CURRENT.filename(), "in_progress", 0)));
            IOException e = assertThrows(IOException.class, () -> PrinterApi.execute(config(server),
                    PrinterApi.Action.CANCEL, PrinterApi.panel(objects("printing", false), CURRENT)));
            assertTrue(e.getMessage().contains("任务已变化"));
            assertEquals(3, server.getRequestCount());
            for (int i = 0; i < 3; i++) assertEquals("GET", server.takeRequest(2, TimeUnit.SECONDS).getMethod());
        }
    }

    @Test public void aFailedCommandIsNeverReplayedEvenWhenServerRequestsImmediateRetry() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(history(CURRENT));
            server.enqueue(status("printing", false));
            server.enqueue(history(CURRENT));
            server.enqueue(response(Network.json("error", "busy")).setResponseCode(503).addHeader("Retry-After", "0"));
            server.enqueue(response(Network.json("result", "ok")));
            assertThrows(IOException.class, () -> PrinterApi.execute(config(server), PrinterApi.Action.PAUSE,
                    PrinterApi.panel(objects("printing", false), CURRENT)));
            assertEquals(4, server.getRequestCount());
        }
    }

    @Test public void readsChamberCoverAndFanTelemetryWithoutTreatingMissingRpmAsZero() throws JSONException {
        JSONObject status = objects("printing", false);
        status.put(U1Accessories.CHAMBER, Network.json("temperature", 29.5));
        status.put(U1Accessories.COVER, cover(true));
        status.put(U1Accessories.LIGHT, Network.json("color_data",
                new JSONArray().put(new JSONArray().put(0).put(0).put(0).put(1))));
        status.put("fan", Network.json("speed", 0.4, "rpm", 6953.0));
        status.put("fan_generic cavity_fan", Network.json("speed", 0, "rpm", 0));
        U1Accessories.Snapshot data = PrinterApi.panel(status, CURRENT).accessories();

        assertEquals(29.5, data.chamber(), 0);
        assertEquals(Boolean.TRUE, data.cover().connected());
        assertEquals("外循环散热", data.cover().modeLabel());
        assertEquals(45.0, data.cover().target(), 0);
        assertEquals(Boolean.TRUE, data.lightOn());
        assertEquals(4, data.fans().size());
        assertEquals("主散热风扇  开启 · 40% · 6953 RPM\n"
                + "辅助散热风扇  关闭 · 0% · 0 RPM\n"
                + "顶盖外排风扇  开启 · 60% · RPM 未上报\n"
                + "顶盖内循环风扇  开启 · 20% · 1500 RPM", data.primaryFanLines());
    }

    @Test public void missingTopCoverTelemetryIsDistinctFromDisconnected() {
        U1Accessories.Snapshot unavailable = U1Accessories.from(Network.json(U1Accessories.COVER, new JSONObject()));
        assertNull(unavailable.cover().connected());
        assertNull(unavailable.lightOn());
        assertTrue(unavailable.fans().isEmpty());
        assertEquals("顶盖内循环风扇  未上报", unavailable.fanLine(U1Accessories.Fan.INNER));
        U1Accessories.Snapshot disconnected = U1Accessories.from(Network.json(U1Accessories.COVER, cover(false)));
        assertEquals(Boolean.FALSE, disconnected.cover().connected());
        assertEquals("顶盖外排风扇  未连接", disconnected.fanLine(U1Accessories.Fan.EXHAUST));
        assertNull(disconnected.reading(U1Accessories.Fan.INNER));
        assertFalse(disconnected.allows(U1Accessories.Fan.EXHAUST));
    }

    @Test public void coverSpeedUsesFirmwareEndpointAndZeroTurnsOffWithoutChangingDelay() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(accessories(U1Accessories.COVER, cover(true)));
            server.enqueue(response(Network.json("result", Network.json("state", "success"))));
            PrinterApi.setFan(config(server), U1Accessories.Fan.EXHAUST, 0);
            assertEquals("GET", server.takeRequest(2, TimeUnit.SECONDS).getMethod());
            RecordedRequest command = server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals("POST", command.getMethod());
            assertEquals("/printer/control/purifier", command.getPath());
            JSONObject params = new JSONObject(command.getBody().readUtf8());
            assertEquals("exhaust", params.getString("fan"));
            assertEquals(0, params.getInt("speed"));
            assertEquals(1, params.getInt("skip_delay"));
            assertEquals(3, params.length());
        }
    }

    @Test public void coverDisconnectDuringConfirmationPreventsCommand() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(accessories(U1Accessories.COVER, cover(false)));
            assertThrows(IOException.class, () ->
                    PrinterApi.setFan(config(server), U1Accessories.Fan.INNER, 60));
            assertEquals(1, server.getRequestCount());
        }
    }

    @Test public void chamberLightUsesWhiteChannelOfU1Led() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(accessories(U1Accessories.LIGHT, Network.json("color_data",
                    new JSONArray().put(new JSONArray().put(0).put(0).put(0).put(0)))));
            server.enqueue(response(Network.json("result", "ok")));
            PrinterApi.setLight(config(server), true);
            assertEquals("GET", server.takeRequest(2, TimeUnit.SECONDS).getMethod());
            RecordedRequest command = server.takeRequest(2, TimeUnit.SECONDS);
            assertEquals("/printer/gcode/script", command.getPath());
            assertEquals("SET_LED LED=cavity_led WHITE=1 SYNC=0",
                    new JSONObject(command.getBody().readUtf8()).getString("script"));
        }
    }

    private static JSONObject cover(boolean connected) {
        return Network.json("power_detected", connected, "mode", 1, "desired_chamber_temp", 45,
                "critical_chamber_temp", 51, "exhaust_fan", Network.json("speed", 0.6),
                "inner_fan", Network.json("speed", 0.2), "inner_fan_rpm", 1500);
    }

    private static MockResponse accessories(String name, JSONObject accessory) throws JSONException {
        JSONObject status = objects("printing", false).put(name, accessory);
        return response(Network.json("result", Network.json("status", status)));
    }

    private static Settings.Printer config(MockWebServer server) {
        return new Settings.Printer(server.url("/"), "fixture-key");
    }

    private static MockResponse history(PrintEvents.Job job) {
        return response(Network.json("result", Network.json("jobs", new JSONArray().put(job.json()))));
    }

    private static MockResponse status(String state, boolean paused) {
        return response(Network.json("result", Network.json("status", objects(state, paused))));
    }

    private static JSONObject objects(String state, boolean paused) {
        return Network.json("print_stats", Network.json("state", state, "filename", CURRENT.filename(),
                        "print_duration", 12016, "info", Network.json("current_layer", 142, "total_layer", 485)),
                "pause_resume", Network.json("is_paused", paused), "webhooks", Network.json("state", "ready"),
                "virtual_sdcard", Network.json("progress", 0.426), "toolhead", Network.json("extruder", "extruder"),
                "heater_bed", Network.json("temperature", 80, "target", 80),
                "extruder", Network.json("temperature", 255, "target", 255),
                "extruder1", Network.json("temperature", 36, "target", 0),
                "extruder2", Network.json("temperature", 37, "target", 0),
                "extruder3", Network.json("temperature", 38, "target", 0));
    }

    private static MockResponse response(JSONObject value) {
        return new MockResponse().addHeader("Content-Type", "application/json").setBody(value.toString());
    }
}
