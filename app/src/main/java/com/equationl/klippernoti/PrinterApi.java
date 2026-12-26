package com.equationl.klippernoti;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okio.BufferedSink;
import org.json.JSONArray;
import org.json.JSONObject;

final class PrinterApi {
    static final String BED = "heater_bed";
    static final List<String> NOZZLES = Collections.unmodifiableList(
            Arrays.asList("extruder", "extruder1", "extruder2", "extruder3"));
    static final Set<String> MAIN_TEMPERATURES = mainTemperatures();
    private static final String[] PANEL_OBJECTS = panelObjects();

    private static Set<String> mainTemperatures() {
        Set<String> names = new LinkedHashSet<>(Arrays.asList(BED, U1Accessories.CHAMBER));
        names.addAll(NOZZLES);
        return Collections.unmodifiableSet(names);
    }

    private static String[] panelObjects() {
        Set<String> names = new LinkedHashSet<>(Arrays.asList("print_stats", "virtual_sdcard", "webhooks",
                "pause_resume", "toolhead"));
        names.addAll(MAIN_TEMPERATURES);
        names.addAll(U1Accessories.objects());
        return names.toArray(new String[0]);
    }

    static JSONObject get(Settings.Printer printer, HttpUrl url) throws IOException {
        return result(Network.request(Network.LAN, request(printer, url).get().build()));
    }

    private static JSONObject result(Network.Reply response) throws IOException {
        if (!response.ok()) throw new IOException("Moonraker 返回 HTTP " + response.status());
        JSONObject result = response.data().optJSONObject("result");
        if (result == null) throw new IOException("Moonraker 响应缺少 result");
        return result;
    }

    static Request.Builder request(Settings.Printer printer, HttpUrl url) {
        Request.Builder builder = new Request.Builder().url(url);
        if (!printer.apiKey().isEmpty()) builder.header("X-Api-Key", printer.apiKey());
        return builder;
    }

    static Panel readPanel(Settings.Printer printer) throws IOException {
        return readPanel(printer, activeJobIfAvailable(printer));
    }

    static Panel readDashboard(Settings.Printer printer) throws IOException {
        PrintEvents.Job job = activeJobIfAvailable(printer);
        Set<String> names = new LinkedHashSet<>(Arrays.asList(PANEL_OBJECTS));
        names.add("heaters");
        JSONObject status = query(printer, names.toArray(new String[0]));
        return panel(status, job, readTemperatures(printer, status));
    }

    private static PrintEvents.Job activeJobIfAvailable(Settings.Printer printer) {
        try {
            return activeJob(printer);
        } catch (IOException e) {
            // Telemetry can still be displayed while history is unavailable.
            return null;
        }
    }

    static Panel readPanel(Settings.Printer printer, PrintEvents.Job job) throws IOException {
        return panel(query(printer, PANEL_OBJECTS), job);
    }

    static List<Temperature> readTemperatures(Settings.Printer printer) throws IOException {
        Set<String> names = new LinkedHashSet<>(MAIN_TEMPERATURES);
        Collections.addAll(names, "webhooks", "toolhead", "heaters");
        JSONObject status = queryObjects(printer, names.toArray(new String[0]));
        if (status == null || !ready(status.optJSONObject("webhooks"))) {
            throw new IOException("Klipper 暂未就绪");
        }
        return readTemperatures(printer, status);
    }

    private static List<Temperature> readTemperatures(Settings.Printer printer, JSONObject status) {
        if (!ready(status.optJSONObject("webhooks"))) {
            return mainTemperatureReadings(status, Collections.emptySet());
        }
        Set<String> registered = registeredTemperatures(status.optJSONObject("heaters"));
        List<Temperature> readings = mainTemperatureReadings(status, registered);
        registered.removeAll(MAIN_TEMPERATURES);
        if (!registered.isEmpty()) {
            JSONObject extra = null;
            try {
                extra = queryObjects(printer, registered.toArray(new String[0]));
            } catch (IOException ignored) {
                // Preserve the known sensor names if the readings are temporarily unavailable.
            }
            String activeTool = activeTool(status);
            for (String name : registered) addTemperature(readings, extra, name, activeTool, true);
        }
        try {
            JSONObject stats = get(printer, printer.url().resolve("machine/proc_stats"));
            double cpu = stats.optDouble("cpu_temp", Double.NaN);
            if (Double.isFinite(cpu)) {
                readings.add(new Temperature("machine/proc_stats", "主控 CPU", cpu, Double.NaN, false));
            }
        } catch (IOException ignored) {
            // Host temperature is optional on Moonraker installations.
        }
        return Collections.unmodifiableList(readings);
    }

    private static Set<String> registeredTemperatures(JSONObject registry) {
        Set<String> names = new TreeSet<>();
        if (registry == null) return names;
        for (String field : Arrays.asList("available_heaters", "available_sensors", "available_monitors")) {
            JSONArray entries = registry.optJSONArray(field);
            if (entries == null) continue;
            for (int i = 0; i < entries.length(); i++) {
                if (entries.opt(i) instanceof String name && !name.trim().isEmpty()) names.add(name);
            }
        }
        return names;
    }

    static U1Accessories.Snapshot readFans(Settings.Printer printer) throws IOException {
        Set<String> names = new LinkedHashSet<>();
        names.add("webhooks");
        for (U1Accessories.Fan fan : U1Accessories.Fan.values()) names.add(fan.object);
        JSONObject status = queryObjects(printer, names.toArray(new String[0]));
        if (status == null || !ready(status.optJSONObject("webhooks"))) {
            throw new IOException("Klipper 暂未就绪");
        }
        return U1Accessories.from(status);
    }

    static JSONObject readRuleStatus(Settings.Printer printer, JSONObject fields) throws IOException {
        Request query = request(printer, printer.url().resolve("printer/objects/query"))
                .post(Network.body(Network.json("objects", fields))).build();
        JSONObject status = result(Network.request(Network.LAN, query)).optJSONObject("status");
        if (status == null || !ready(status.optJSONObject("webhooks"))) {
            throw new IOException("Klipper 暂未就绪");
        }
        return status;
    }

    static void execute(Settings.Printer printer, Action action, Panel expected) throws IOException {
        execute(printer, action, expected, () -> true);
    }

    static void execute(Settings.Printer printer, Action action, Panel expected, BooleanSupplier permitted)
            throws IOException {
        if (!expected.allows(action)) throw new IOException("当前状态不支持" + action.label);
        PrintEvents.Job before = activeJob(printer);
        if (!sameJob(expected, before)) throw new IOException("打印任务已变化，请确认面板后重试");
        Panel live = panel(query(printer, "print_stats", "webhooks", "pause_resume"), before);
        if (!live.allows(action)) throw new IOException("打印状态已变化，请确认面板后重试");
        if (!sameJob(expected, activeJob(printer))) {
            throw new IOException("打印任务已变化，请确认面板后重试");
        }

        checkPermission(permitted);
        Object result = postControl(printer, "printer/print/" + action.path, new JSONObject(), action.label);
        requireOk(result, action.label);
    }

    static void setFan(Settings.Printer printer, U1Accessories.Fan fan, int percent) throws IOException {
        setFan(printer, fan, percent, () -> true);
    }

    static void setFan(Settings.Printer printer, U1Accessories.Fan fan, int percent, BooleanSupplier permitted)
            throws IOException {
        if (!fan.adjustable() || percent < 0 || percent > 100) throw new IOException("风扇设置无效");
        String label = "调节" + fan.label;
        if (!accessories(printer, fan.object).allows(fan)) throw new IOException(fan.label + "当前不可调");
        checkPermission(permitted);
        if (fan.onCover()) {
            Object result = postControl(printer, "printer/control/purifier",
                    Network.json("fan", fan.coverName, "speed", percent, "skip_delay", 1), label);
            if (!(result instanceof JSONObject reply) || !"success".equals(reply.optString("state"))) {
                throw new IOException("顶盖组件未接受调速指令");
            }
        } else {
            gcode(printer, fan.gcode(percent), label);
        }
    }

    static void setLight(Settings.Printer printer, boolean enabled) throws IOException {
        setLight(printer, enabled, () -> true);
    }

    static void setLight(Settings.Printer printer, boolean enabled, BooleanSupplier permitted) throws IOException {
        if (accessories(printer, U1Accessories.LIGHT).lightOn() == null) throw new IOException("仓灯当前不可用");
        checkPermission(permitted);
        gcode(printer, "SET_LED LED=cavity_led WHITE=" + (enabled ? 1 : 0) + " SYNC=0", "设置仓灯");
    }

    static void runScript(Settings.Printer printer, String script, BooleanSupplier permitted) throws IOException {
        checkPermission(permitted);
        gcode(printer, script, "执行 G-code");
    }

    private static void checkPermission(BooleanSupplier permitted) throws IOException {
        if (!permitted.getAsBoolean()) throw new IOException("指令已过期或闲置手机的控制配置已变化");
    }

    private static U1Accessories.Snapshot accessories(Settings.Printer printer, String object) throws IOException {
        JSONObject status = query(printer, "print_stats", "webhooks", object);
        if (!ready(status.optJSONObject("webhooks"))) throw new IOException("Klipper 暂未就绪");
        return U1Accessories.from(status);
    }

    private static void gcode(Settings.Printer printer, String script, String label) throws IOException {
        requireOk(postControl(printer, "printer/gcode/script", Network.json("script", script), label), label);
    }

    private static void requireOk(Object result, String label) throws IOException {
        if (!"ok".equals(result)) throw new IOException("打印机未确认" + label + "指令");
    }

    private static Object postControl(Settings.Printer printer, String path, JSONObject params, String label)
            throws IOException {
        byte[] contents = params.toString().getBytes(StandardCharsets.UTF_8);
        RequestBody body = new RequestBody() {
            @Override public MediaType contentType() {
                return MediaType.get("application/json");
            }

            @Override public long contentLength() {
                return contents.length;
            }

            @Override public boolean isOneShot() {
                return true;
            }

            @Override public void writeTo(BufferedSink sink) throws IOException {
                sink.write(contents);
            }
        };
        Network.Reply reply;
        try {
            reply = Network.request(Network.CONTROL,
                    request(printer, printer.url().resolve(path)).post(body).build());
        } catch (IOException e) {
            throw new IOException("指令结果待确认，请查看刷新后的打印状态", e);
        }
        if (!reply.ok()) {
            throw new IOException("打印机未接受" + label + "指令（HTTP " + reply.status() + "）");
        }
        return reply.data().opt("result");
    }

    static Panel panel(JSONObject objects, PrintEvents.Job job) {
        return panel(objects, job, mainTemperatureReadings(objects, Collections.emptySet()));
    }

    private static Panel panel(JSONObject objects, PrintEvents.Job job, List<Temperature> temperatures) {
        JSONObject stats = objects.optJSONObject("print_stats");
        JSONObject hooks = objects.optJSONObject("webhooks");
        JSONObject sd = objects.optJSONObject("virtual_sdcard");
        JSONObject pause = objects.optJSONObject("pause_resume");
        JSONObject layers = stats == null ? null : stats.optJSONObject("info");
        String state = stats == null ? "" : stats.optString("state");
        String file = stats == null ? "" : stats.optString("filename");
        boolean ready = ready(hooks);
        boolean paused = pause == null ? "paused".equals(state)
                : pause.optBoolean("is_paused", "paused".equals(state));
        String label = ready ? PrintEvents.label(state)
                : hooks == null ? "等待打印状态" : "Klipper 暂未就绪";
        double fraction = sd == null ? -1 : sd.optDouble("progress", -1);
        boolean active = "printing".equals(state) || "paused".equals(state);
        int percent = fraction >= 0 && Double.isFinite(fraction) && active
                ? (int) Math.round(Math.min(1, fraction) * 100) : -1;
        String reason = PrintEvents.reason(stats, null);
        if (!ready && hooks != null && !hooks.optString("state_message").isEmpty()) {
            reason = hooks.optString("state_message");
        }
        return new Panel(label, state, file, ready, paused,
                job != null && active && file.equals(job.filename()) ? job.key() : "",
                percent, stats == null ? -1 : stats.optDouble("print_duration", -1),
                layers == null ? -1 : layers.optInt("current_layer", -1),
                layers == null ? -1 : layers.optInt("total_layer", -1), reason,
                Collections.unmodifiableList(temperatures), U1Accessories.from(objects));
    }

    private static boolean ready(JSONObject hooks) {
        return hooks != null && "ready".equals(hooks.optString("state"));
    }

    private static String activeTool(JSONObject objects) {
        JSONObject toolhead = objects.optJSONObject("toolhead");
        return toolhead == null ? "" : toolhead.optString("extruder");
    }

    private static List<Temperature> mainTemperatureReadings(JSONObject objects, Set<String> registered) {
        List<Temperature> readings = new ArrayList<>();
        String activeTool = activeTool(objects);
        for (String name : MAIN_TEMPERATURES) {
            addTemperature(readings, objects, name, activeTool, registered.contains(name));
        }
        return readings;
    }

    private static void addTemperature(List<Temperature> temperatures, JSONObject objects,
                                       String objectName, String activeTool, boolean registered) {
        JSONObject sensor = objects == null ? null : objects.optJSONObject(objectName);
        double current = sensor == null ? Double.NaN : sensor.optDouble("temperature", Double.NaN);
        if (!registered && !Double.isFinite(current)) return;
        double target = sensor == null ? Double.NaN : sensor.optDouble("target", Double.NaN);
        int nozzle = NOZZLES.indexOf(objectName);
        String label = switch (objectName) {
            case BED -> "热床";
            case U1Accessories.CHAMBER -> "仓温";
            case "tmc2240 stepper_x" -> "X 轴驱动";
            case "tmc2240 stepper_y" -> "Y 轴驱动";
            default -> nozzle >= 0 ? "喷头 T" + nozzle : objectName;
        };
        temperatures.add(new Temperature(objectName, label, current, target, objectName.equals(activeTool)));
    }

    private static boolean sameJob(Panel expected, PrintEvents.Job job) {
        return job != null && expected.jobKey.equals(job.key()) && expected.filename.equals(job.filename());
    }

    private static PrintEvents.Job activeJob(Settings.Printer printer) throws IOException {
        PrintEvents.Job job = PrintEvents.Job.from(historyJobs(printer, 0, 1).optJSONObject(0));
        return job != null && "in_progress".equals(job.status()) ? job : null;
    }

    static JSONArray historyJobs(Settings.Printer printer, int offset, int limit) throws IOException {
        HttpUrl url = printer.url().resolve("server/history/list").newBuilder()
                .addQueryParameter("limit", Integer.toString(limit))
                .addQueryParameter("start", Integer.toString(offset))
                .addQueryParameter("order", "desc").build();
        JSONArray jobs = get(printer, url).optJSONArray("jobs");
        if (jobs == null) throw new IOException("Moonraker 未返回任务历史");
        return jobs;
    }

    private static JSONObject query(Settings.Printer printer, String... names) throws IOException {
        JSONObject objects = queryObjects(printer, names);
        if (objects == null || objects.optJSONObject("print_stats") == null) {
            throw new IOException("Moonraker 未返回打印状态");
        }
        return objects;
    }

    private static JSONObject queryObjects(Settings.Printer printer, String... names) throws IOException {
        HttpUrl.Builder url = printer.url().resolve("printer/objects/query").newBuilder();
        for (String name : names) url.addQueryParameter(name, null);
        return get(printer, url.build()).optJSONObject("status");
    }

    enum Action {
        PAUSE("pause", "暂停打印"), RESUME("resume", "继续打印"), CANCEL("cancel", "取消打印");

        final String path;
        final String label;

        Action(String path, String label) {
            this.path = path;
            this.label = label;
        }
    }

    record Temperature(String objectName, String name, double current, double target, boolean active) {}

    record Panel(String label, String state, String filename, boolean ready, boolean paused,
                 String jobKey, int progress, double duration, int layer, int layers,
                 String detail, List<Temperature> temperatures, U1Accessories.Snapshot accessories) {
        boolean allows(Action action) {
            if (!ready || jobKey.isEmpty()) return false;
            return switch (action) {
                case PAUSE -> "printing".equals(state) && !paused;
                case RESUME -> "paused".equals(state) && paused;
                case CANCEL -> "printing".equals(state) || "paused".equals(state);
            };
        }
    }

    private PrinterApi() {}
}
