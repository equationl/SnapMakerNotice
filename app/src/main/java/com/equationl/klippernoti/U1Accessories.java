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
            Reading reading = fan.read(objects, purifier);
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
        AUXILIARY("fan_generic cavity_fan", "辅助冷却", "cavity_fan", null),
        EXHAUST(COVER, "顶盖外排", null, "exhaust"),
        INNER(COVER, "顶盖内循环", null, "inner"),
        PART_0("fan", "T0 模型冷却", null, null),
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

        private Reading read(JSONObject objects, JSONObject purifier) {
            JSONObject values = onCover()
                    ? purifier == null ? null : purifier.optJSONObject(coverName + "_fan")
                    : objects.optJSONObject(object);
            if (values == null) return null;
            double speed = values.optDouble("speed", Double.NaN);
            double rpm = this == INNER ? purifier.optDouble("inner_fan_rpm", Double.NaN)
                    : values.optDouble("rpm", Double.NaN);
            int output = speed >= 0 && speed <= 1 ? (int) Math.round(speed * 100) : -1;
            return output < 0 && !Double.isFinite(rpm) ? null : new Reading(this, output, rpm);
        }
    }

    record Reading(Fan fan, int output, double rpm) {}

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
        boolean allows(Fan fan) {
            return fan.adjustable() && (!fan.onCover() || Boolean.TRUE.equals(cover.connected))
                    && fans.stream().anyMatch(reading -> reading.fan == fan && reading.output >= 0);
        }
    }

    private U1Accessories() {}
}
