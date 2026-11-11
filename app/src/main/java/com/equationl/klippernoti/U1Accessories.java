package com.equationl.klippernoti;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

final class U1Accessories {
    static final String CHAMBER = "temperature_sensor cavity";
    static final String COVER = "purifier";
    static final String LIGHT = "led cavity_led";
    static final List<Fan> MAIN_FANS = Collections.unmodifiableList(
            Arrays.asList(Fan.PART_0, Fan.AUXILIARY, Fan.EXHAUST, Fan.INNER));

    static List<String> objects() {
        List<String> names = new ArrayList<>(Arrays.asList(CHAMBER, COVER, LIGHT));
        for (Fan fan : Fan.values()) {
            if (!fan.onCover()) names.add(fan.object);
        }
        return names;
    }

    static Snapshot from(JSONObject objects) {
        JSONObject chamber = objects.optJSONObject(CHAMBER);
        JSONObject purifier = objects.optJSONObject(COVER);
        Object power = purifier == null ? null : purifier.opt("power_detected");
        Cover cover = new Cover(power instanceof Boolean connected ? connected : null,
                purifier == null ? -1 : purifier.optInt("mode", -1),
                purifier == null ? Double.NaN : purifier.optDouble("desired_chamber_temp", Double.NaN),
                purifier == null ? Double.NaN : purifier.optDouble("critical_chamber_temp", Double.NaN));
        List<Reading> fans = new ArrayList<>();
        for (Fan fan : Fan.values()) {
            Reading reading = fan.read(objects);
            if (reading != null) fans.add(reading);
        }
        JSONObject light = objects.optJSONObject(LIGHT);
        JSONArray colors = light == null ? null : light.optJSONArray("color_data");
        JSONArray channels = colors == null ? null : colors.optJSONArray(0);
        double white = channels == null ? Double.NaN : channels.optDouble(3, Double.NaN);
        return new Snapshot(chamber == null ? Double.NaN : chamber.optDouble("temperature", Double.NaN),
                cover, Double.isFinite(white) ? white > 0 : null, Collections.unmodifiableList(fans));
    }

    enum Fan {
        AUXILIARY("fan_generic cavity_fan", "辅助散热风扇", "cavity_fan", null),
        EXHAUST(COVER, "顶盖外排风扇", null, "exhaust"),
        INNER(COVER, "顶盖内循环风扇", null, "inner"),
        PART_0("fan", "主散热风扇", null, null),
        PART_1("fan_generic e1_fan", "T1 模型冷却", "e1_fan", null),
        PART_2("fan_generic e2_fan", "T2 模型冷却", "e2_fan", null),
        PART_3("fan_generic e3_fan", "T3 模型冷却", "e3_fan", null),
        HOTEND_0("heater_fan e0_nozzle_fan", "T0 热端散热", null, null),
        HOTEND_1("heater_fan e1_nozzle_fan", "T1 热端散热", null, null),
        HOTEND_2("heater_fan e2_nozzle_fan", "T2 热端散热", null, null),
        HOTEND_3("heater_fan e3_nozzle_fan", "T3 热端散热", null, null),
        POWER("heater_fan power_fan", "电源风扇", null, null);

        final String object;
        final String label;
        final String coverName;
        private final String genericName;

        Fan(String object, String label, String genericName, String coverName) {
            this.object = object;
            this.label = label;
            this.genericName = genericName;
            this.coverName = coverName;
        }

        boolean onCover() {
            return coverName != null;
        }

        boolean adjustable() {
            return onCover() || genericName != null || this == PART_0;
        }

        String gcode(int percent) {
            if (this == PART_0) return "M106 S" + Math.round(percent * 255f / 100);
            return "SET_FAN_SPEED FAN=" + genericName + " SPEED=" + percent / 100.0;
        }

        String outputField() {
            return onCover() ? coverName + "_fan" : "speed";
        }

        List<String> telemetryFields() {
            if (this == INNER) return Arrays.asList("power_detected", outputField(), "inner_fan_rpm");
            return onCover() ? Arrays.asList("power_detected", outputField()) : Arrays.asList("speed", "rpm");
        }

        Reading read(JSONObject objects) {
            JSONObject device = objects.optJSONObject(object);
            if (device == null || (onCover() && Boolean.FALSE.equals(device.opt("power_detected")))) return null;
            JSONObject values = onCover() ? device.optJSONObject(outputField()) : device;
            double speed = values == null ? Double.NaN : values.optDouble("speed", Double.NaN);
            double rpm = values == null ? Double.NaN : values.optDouble("rpm", Double.NaN);
            if (this == INNER) rpm = device.optDouble("inner_fan_rpm", rpm);
            if (rpm < 0 || !Double.isFinite(rpm)) rpm = Double.NaN;
            boolean hasOutput = speed >= 0 && speed <= 1;
            if (!hasOutput && !Double.isFinite(rpm)) return null;
            int output = hasOutput ? (int) Math.round(speed * 100) : -1;
            return new Reading(this, output, rpm, hasOutput ? speed > 0 : null);
        }
    }

    record Reading(Fan fan, int output, double rpm, Boolean enabled) {}

    record Cover(Boolean connected, int mode, double target, double limit) {
        String modeLabel() {
            return switch (mode) {
                case 0 -> "待机";
                case 1 -> "外循环散热";
                case 2 -> "内循环预热";
                case 3 -> "内循环保温";
                default -> "未报告";
            };
        }
    }

    record Snapshot(double chamber, Cover cover, Boolean lightOn, List<Reading> fans) {
        Reading reading(Fan fan) {
            for (Reading reading : fans) {
                if (reading.fan == fan) return reading;
            }
            return null;
        }

        String fanLine(Fan fan) {
            String name = fan.label + "  ";
            if (fan.onCover() && Boolean.FALSE.equals(cover.connected)) return name + "未连接";
            Reading reading = reading(fan);
            if (reading == null) return name + "未上报";
            String state = reading.enabled == null ? "启停未上报" : reading.enabled ? "开启" : "关闭";
            String output = reading.output < 0 ? "输出未上报" : reading.output + "%";
            String rpm = Double.isFinite(reading.rpm) ? Math.round(reading.rpm) + " RPM" : "RPM 未上报";
            return name + state + " · " + output + " · " + rpm;
        }

        String primaryFanLines() {
            List<String> lines = new ArrayList<>();
            for (Fan fan : MAIN_FANS) lines.add(fanLine(fan));
            return String.join("\n", lines);
        }

        boolean allows(Fan fan) {
            Reading reading = reading(fan);
            return fan.adjustable() && (!fan.onCover() || Boolean.TRUE.equals(cover.connected))
                    && reading != null && reading.output >= 0;
        }
    }

    private U1Accessories() {}
}
