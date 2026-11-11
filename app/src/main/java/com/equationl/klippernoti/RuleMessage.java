package com.equationl.klippernoti;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONObject;

final class RuleMessage {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(.*?)\\}\\}", Pattern.DOTALL);
    private static final String CUSTOM_PREFIX = "字段:";
    static final String PRINT_EVENT_GROUP = "打印事件";
    static final String PRINT_EVENT_BODY = "{{打印事件消息}}";
    static final List<Variable> VARIABLES = variables();

    static void validate(String template) {
        slots(template);
    }

    static boolean usesPrintEvent(String template) {
        for (Slot slot : slots(template)) {
            if (PRINT_EVENT_GROUP.equals(slot.variable.group)) return true;
        }
        return false;
    }

    static String customToken(String object, String path) {
        EventRule.Source source = new EventRule.Source(null, object, path, EventRule.ValueType.TEXT);
        if (source.object().contains("|") || source.object().contains("{") || source.object().contains("}")
                || source.path().contains("{") || source.path().contains("}")) {
            throw new IllegalArgumentException("对象和字段路径中不能包含变量分隔符");
        }
        return "{{" + CUSTOM_PREFIX + source.object() + "|" + source.path() + "}}";
    }

    static String render(String template, EventRule rule, EventRule.Branch branch, Settings.Printer printer,
                         JSONObject status, long at) {
        return render(template, rule, branch, printer, status, at, null);
    }

    static String renderPrintEvent(String template, EventRule rule, Settings.Printer printer,
                                   PrintEvents.Notice event, long at) {
        return render(template, rule, EventRule.Branch.MATCHED, printer, new JSONObject(), at, event);
    }

    private static String render(String template, EventRule rule, EventRule.Branch branch, Settings.Printer printer,
                                 JSONObject status, long at, PrintEvents.Notice event) {
        StringBuilder result = new StringBuilder();
        int end = 0;
        for (Slot slot : slots(template)) {
            result.append(template, end, slot.start);
            result.append(value(slot.variable, rule, branch, printer, status, at, event));
            end = slot.end;
        }
        result.append(template, end, template.length());
        if (result.toString().trim().isEmpty()) throw new IllegalArgumentException("通知消息不能为空");
        return result.toString();
    }

    static void requestFields(String template, Map<String, Set<String>> fields) {
        for (Slot slot : slots(template)) {
            if (slot.variable.source != null) slot.variable.source.requestFields(fields);
        }
    }

    static JSONObject previewFields(String template) {
        Map<String, Set<String>> fields = new LinkedHashMap<>();
        fields.put("webhooks", new LinkedHashSet<>(Collections.singletonList("state")));
        requestFields(template, fields);
        return new JSONObject(fields);
    }

    private static List<Slot> slots(String template) {
        if (template.trim().isEmpty()) throw new IllegalArgumentException("请填写 QQ 通知内容");
        List<Slot> slots = new ArrayList<>();
        Matcher matcher = PLACEHOLDER.matcher(template);
        int end = 0;
        while (matcher.find()) {
            checkLiteral(template.substring(end, matcher.start()));
            String name = matcher.group(1).trim();
            Variable variable = find(name);
            slots.add(new Slot(matcher.start(), matcher.end(), variable));
            end = matcher.end();
        }
        checkLiteral(template.substring(end));
        return slots;
    }

    private static void checkLiteral(String text) {
        if (text.contains("{{")) {
            throw new IllegalArgumentException("变量格式应为 {{变量名}}");
        }
    }

    private static Variable find(String name) {
        for (Variable variable : VARIABLES) {
            if (variable.name.equals(name)) return variable;
        }
        if (name.startsWith(CUSTOM_PREFIX)) {
            String[] path = name.substring(CUSTOM_PREFIX.length()).split("\\|", 2);
            if (path.length != 2) throw new IllegalArgumentException("自定义变量需要对象名称和字段路径");
            customToken(path[0], path[1]);
            return new Variable(name, "自定义字段",
                    new EventRule.Source(null, path[0], path[1], EventRule.ValueType.TEXT), true);
        }
        throw new IllegalArgumentException("未知消息变量「" + name + "」");
    }

    private static String value(Variable variable, EventRule rule, EventRule.Branch branch, Settings.Printer printer,
                                JSONObject status, long at, PrintEvents.Notice event) {
        if (PRINT_EVENT_GROUP.equals(variable.group) && event == null) return "未上报";
        if (event != null && ("打印文件".equals(variable.name) || "事件文件".equals(variable.name))) {
            String filename = PrintEvents.clean(event.job().filename(), 160);
            return filename.isEmpty() ? "无" : filename;
        }
        if (variable.source == null) {
            return switch (variable.name) {
                case "规则名称" -> rule.name().isEmpty() ? "未命名规则" : rule.name();
                case "触发分支" -> branch.label;
                case "触发条件" -> rule.conditionSummary();
                case "打印机地址" -> printer.scope();
                case "时间" -> DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                        .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(at));
                case "打印事件名称" -> event.title();
                case "打印事件消息" -> event.body();
                default -> throw new IllegalArgumentException("未知消息变量");
            };
        }

        EventRule.Source source = variable.source;
        Object value = variable.raw ? source.readRaw(status) : source.read(status);
        if (value == null || value == JSONObject.NULL || (value instanceof Number number
                && !Double.isFinite(number.doubleValue()))) {
            JSONObject cover = status.optJSONObject(U1Accessories.COVER);
            if (source.fanMetric() != null && source.preset().fan.onCover() && cover != null
                    && Boolean.FALSE.equals(cover.opt("power_detected"))) return "未连接";
            return "未上报";
        }
        if (variable.raw) return value.toString();
        if (source.preset() == EventRule.Preset.PRINT_STATE) return PrintEvents.label(value.toString());
        if (source.preset() == EventRule.Preset.COVER) return Boolean.TRUE.equals(value) ? "已连接" : "未连接";
        if (value instanceof Boolean state) {
            return source.fanMetric() == EventRule.FanMetric.STATE ? (state ? "开启" : "关闭") : (state ? "是" : "否");
        }
        if (value instanceof Number number) {
            String formatted = source.fanMetric() == EventRule.FanMetric.RPM
                    ? Long.toString(Math.round(number.doubleValue()))
                    : BigDecimal.valueOf(number.doubleValue()).setScale(1, RoundingMode.HALF_UP)
                            .stripTrailingZeros().toPlainString();
            return formatted + source.unit();
        }
        return value.toString().isEmpty() ? "无" : value.toString();
    }

    private static List<Variable> variables() {
        List<Variable> values = new ArrayList<>();
        for (String name : Arrays.asList("规则名称", "触发分支", "触发条件", "时间", "打印机地址")) {
            values.add(new Variable(name, "规则与时间", null, false));
        }
        for (String name : Arrays.asList("打印事件名称", "打印事件消息", "事件文件")) {
            values.add(new Variable(name, PRINT_EVENT_GROUP, null, false));
        }
        values.add(new Variable("打印文件", "打印任务",
                new EventRule.Source(null, "print_stats", "filename", EventRule.ValueType.TEXT), false));
        for (EventRule.Preset preset : EventRule.Preset.values()) {
            if (preset.fan != null) {
                for (EventRule.FanMetric metric : EventRule.FanMetric.values()) {
                    values.add(new Variable(preset.label + "." + metric.label, "风扇", preset.source(metric), false));
                }
            } else {
                String group = preset == EventRule.Preset.COVER ? "风扇"
                        : preset.unit.contains("°C") ? "温度" : "打印任务";
                values.add(new Variable(preset.label, group, preset.source(), false));
            }
        }
        return Collections.unmodifiableList(values);
    }

    record Variable(String name, String group, EventRule.Source source, boolean raw) {
        String token() {
            return "{{" + name + "}}";
        }
    }

    private record Slot(int start, int end, Variable variable) {}

    private RuleMessage() {}
}
