package com.equationl.klippernoti;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

record EventRule(String name, boolean enabled, List<List<EventRule.Condition>> groups,
                 List<EventRule.Action> whenTrue, List<EventRule.Action> otherwise,
                 Set<PrintEvents.Kind> printEvents) {
    EventRule(String name, boolean enabled, List<List<Condition>> groups,
              List<Action> whenTrue, List<Action> otherwise) {
        this(name, enabled, groups, whenTrue, otherwise, null);
    }

    EventRule {
        name = name.trim();
        List<List<Condition>> copy = new ArrayList<>();
        for (List<Condition> group : groups) copy.add(immutable(group));
        groups = immutable(copy);
        whenTrue = immutable(whenTrue);
        otherwise = immutable(otherwise);
        if (printEvents != null) printEvents = Collections.unmodifiableSet(new LinkedHashSet<>(printEvents));
    }

    static EventRule defaultPrintNotifications() {
        return new EventRule("打印状态通知", true, Collections.emptyList(),
                Arrays.asList(new Action(ActionType.QQ_MESSAGE, RuleMessage.PRINT_EVENT_BODY, 0), Action.sound(null)),
                Collections.emptyList(), EnumSet.allOf(PrintEvents.Kind.class));
    }

    boolean eventTriggered() {
        return printEvents != null;
    }

    boolean matches(PrintEvents.Kind kind) {
        return enabled && eventTriggered() && printEvents.contains(kind);
    }

    void validate() {
        if (name.isEmpty()) throw new IllegalArgumentException("请填写规则名称");
        if (eventTriggered()) {
            if (printEvents.isEmpty()) throw new IllegalArgumentException("请选择至少一种打印事件");
            if (!groups.isEmpty() || !otherwise.isEmpty()) throw new IllegalArgumentException("打印事件规则只在选中的事件发生时触发");
        } else if (groups.isEmpty() || groups.stream().anyMatch(List::isEmpty)) {
            throw new IllegalArgumentException("请添加触发条件");
        }
        if (whenTrue.isEmpty() && otherwise.isEmpty()) {
            throw new IllegalArgumentException("请至少添加一个动作");
        }
        if (!eventTriggered()) {
            for (Action action : whenTrue) validateFieldAction(action);
            for (Action action : otherwise) validateFieldAction(action);
        }
    }

    private static void validateFieldAction(Action action) {
        if (action.type() == ActionType.PLAY_SOUND && action.argument().isEmpty()) {
            throw new IllegalArgumentException("请为监测字段规则指定提示音");
        }
        if (action.type() == ActionType.QQ_MESSAGE && RuleMessage.usesPrintEvent(action.argument())) {
            throw new IllegalArgumentException("打印事件变量需要「打印事件」触发");
        }
    }

    EventRule withEnabled(boolean enabled) {
        return new EventRule(name, enabled, groups, whenTrue, otherwise, printEvents);
    }

    // Every group is AND; groups are joined by OR. Missing fields propagate
    // only when the remaining conditions cannot determine the result.
    Branch evaluate(JSONObject status) {
        if (eventTriggered()) return Branch.UNKNOWN;
        boolean unknown = false;
        for (List<Condition> group : groups) {
            Branch result = evaluateGroup(group, status);
            if (result == Branch.MATCHED) return result;
            unknown |= result == Branch.UNKNOWN;
        }
        return unknown ? Branch.UNKNOWN : Branch.OTHERWISE;
    }

    private static Branch evaluateGroup(List<Condition> group, JSONObject status) {
        boolean unknown = false;
        for (Condition condition : group) {
            Branch result = condition.evaluate(status);
            if (result == Branch.OTHERWISE) return result;
            unknown |= result == Branch.UNKNOWN;
        }
        return unknown ? Branch.UNKNOWN : Branch.MATCHED;
    }

    List<Action> actions(Branch branch) {
        return switch (branch) {
            case MATCHED -> whenTrue;
            case OTHERWISE -> otherwise;
            case UNKNOWN -> Collections.emptyList();
        };
    }

    String conditionSummary() {
        if (eventTriggered()) {
            List<String> labels = new ArrayList<>();
            for (PrintEvents.Kind kind : printEvents) labels.add(kind.label);
            return String.join("、", labels);
        }
        List<String> alternatives = new ArrayList<>();
        for (List<Condition> group : groups) {
            List<String> conditions = new ArrayList<>();
            for (Condition condition : group) conditions.add(condition.describe());
            String joined = String.join(" 且 ", conditions);
            alternatives.add(groups.size() > 1 && group.size() > 1 ? "（" + joined + "）" : joined);
        }
        return String.join(" 或 ", alternatives);
    }

    JSONObject json() {
        JSONArray conditions = new JSONArray();
        for (List<Condition> group : groups) {
            JSONArray values = new JSONArray();
            for (Condition condition : group) values.put(condition.json());
            conditions.put(values);
        }
        JSONArray events = eventTriggered() ? new JSONArray() : null;
        if (events != null) {
            for (PrintEvents.Kind kind : printEvents) events.put(kind.name());
        }
        return Network.json("name", name, "enabled", enabled, "groups", conditions,
                "matched", actionsJson(whenTrue), "otherwise", actionsJson(otherwise),
                "print_events", events);
    }

    static EventRule from(JSONObject json) throws JSONException {
        JSONArray groups = json.getJSONArray("groups");
        List<List<Condition>> conditions = new ArrayList<>();
        for (int i = 0; i < groups.length(); i++) {
            JSONArray group = groups.getJSONArray(i);
            List<Condition> values = new ArrayList<>();
            for (int j = 0; j < group.length(); j++) values.add(Condition.from(group.getJSONObject(j)));
            conditions.add(values);
        }
        JSONArray events = json.optJSONArray("print_events");
        Set<PrintEvents.Kind> kinds = null;
        if (events != null) {
            kinds = new LinkedHashSet<>();
            for (int i = 0; i < events.length(); i++) kinds.add(PrintEvents.Kind.valueOf(events.getString(i)));
        }
        return new EventRule(json.getString("name"), json.getBoolean("enabled"), conditions,
                readActions(json.getJSONArray("matched")), readActions(json.getJSONArray("otherwise")), kinds);
    }

    private static JSONArray actionsJson(List<Action> actions) {
        JSONArray json = new JSONArray();
        for (Action action : actions) json.put(action.json());
        return json;
    }

    private static List<Action> readActions(JSONArray json) throws JSONException {
        List<Action> actions = new ArrayList<>();
        for (int i = 0; i < json.length(); i++) actions.add(Action.from(json.getJSONObject(i)));
        return actions;
    }

    private static <T> List<T> immutable(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }

    enum Branch {
        UNKNOWN("待判断"), MATCHED("条件成立"), OTHERWISE("否则");

        final String label;

        Branch(String label) {
            this.label = label;
        }
    }

    enum ValueType {
        NUMBER("数字"), TEXT("文字"), BOOLEAN("开关");

        final String label;

        ValueType(String label) {
            this.label = label;
        }

        boolean accepts(Object value) {
            return switch (this) {
                case NUMBER -> value instanceof Number number && Double.isFinite(number.doubleValue());
                case TEXT -> value instanceof String;
                case BOOLEAN -> value instanceof Boolean;
            };
        }
    }

    enum Comparison {
        EQ("＝"), NE("≠"), GT("＞"), GE("≥"), LT("＜"), LE("≤");

        final String label;

        Comparison(String label) {
            this.label = label;
        }

        static Comparison[] choices(ValueType type) {
            return type == ValueType.NUMBER ? values() : new Comparison[]{EQ, NE};
        }

        boolean compare(Object actual, Object expected) {
            if (actual instanceof Number number && expected instanceof Number threshold) {
                double left = number.doubleValue();
                double right = threshold.doubleValue();
                return switch (this) {
                    case EQ -> left == right;
                    case NE -> left != right;
                    case GT -> left > right;
                    case GE -> left >= right;
                    case LT -> left < right;
                    case LE -> left <= right;
                };
            }
            return this == EQ ? actual.equals(expected) : !actual.equals(expected);
        }
    }

    enum Preset {
        CHAMBER("仓温", U1Accessories.CHAMBER, "temperature", " °C"),
        BED("热床温度", "heater_bed", "temperature", " °C"),
        MAIN_FAN(U1Accessories.Fan.PART_0),
        AUXILIARY_FAN(U1Accessories.Fan.AUXILIARY),
        EXHAUST_FAN(U1Accessories.Fan.EXHAUST),
        INNER_FAN(U1Accessories.Fan.INNER),
        NOZZLE_0("T0 喷头温度", "extruder", "temperature", " °C"),
        NOZZLE_1("T1 喷头温度", "extruder1", "temperature", " °C"),
        NOZZLE_2("T2 喷头温度", "extruder2", "temperature", " °C"),
        NOZZLE_3("T3 喷头温度", "extruder3", "temperature", " °C"),
        PRINT_STATE("打印状态", "print_stats", "state", ValueType.TEXT, ""),
        PROGRESS("打印进度", "virtual_sdcard", "progress", "%"),
        LAYER("当前层数", "print_stats", "info.current_layer", ""),
        DURATION("已打印时长", "print_stats", "print_duration", " 秒"),
        COVER("顶盖组件已连接", U1Accessories.COVER, "power_detected", ValueType.BOOLEAN, "");

        static final List<String> PRINT_STATES = Collections.unmodifiableList(
                Arrays.asList("standby", "printing", "paused", "complete", "cancelled", "error"));
        final String label;
        final String object;
        final String path;
        final ValueType type;
        final String unit;
        final U1Accessories.Fan fan;

        Preset(String label, String object, String path, String unit) {
            this(label, object, path, ValueType.NUMBER, unit);
        }

        Preset(String label, String object, String path, ValueType type, String unit) {
            this(label, object, path, type, unit, null);
        }

        Preset(U1Accessories.Fan fan) {
            this(fan.label, fan.object, fan.outputField(), ValueType.NUMBER, "%", fan);
        }

        Preset(String label, String object, String path, ValueType type, String unit, U1Accessories.Fan fan) {
            this.label = label;
            this.object = object;
            this.path = path;
            this.type = type;
            this.unit = unit;
            this.fan = fan;
        }

        Source source() {
            return source(fan == null ? null : FanMetric.OUTPUT);
        }

        Source source(FanMetric metric) {
            return new Source(this, object, path, metric == null ? type : metric.type, metric);
        }
    }

    enum FanMetric {
        OUTPUT("输出百分比", "%", ValueType.NUMBER),
        RPM("实测转速", " RPM", ValueType.NUMBER),
        STATE("启停状态", "", ValueType.BOOLEAN);

        final String label;
        final String unit;
        final ValueType type;

        FanMetric(String label, String unit, ValueType type) {
            this.label = label;
            this.unit = unit;
            this.type = type;
        }

        Object read(U1Accessories.Reading reading) {
            if (reading == null) return null;
            return switch (this) {
                case OUTPUT -> reading.output() < 0 ? null : reading.output();
                case RPM -> Double.isFinite(reading.rpm()) ? reading.rpm() : null;
                case STATE -> reading.enabled();
            };
        }
    }

    record Source(Preset preset, String object, String path, ValueType type, FanMetric fanMetric) {
        Source(Preset preset, String object, String path, ValueType type) {
            this(preset, object, path, type, null);
        }

        Source {
            object = object.trim();
            path = path.trim();
            if (object.isEmpty() || path.isEmpty() || path.startsWith(".")
                    || path.endsWith(".") || path.contains("..")) {
                throw new IllegalArgumentException("请填写对象名称和有效的字段路径");
            }
            if ((fanMetric != null) != (preset != null && preset.fan != null)) {
                throw new IllegalArgumentException("风扇条件的数据类型无效");
            }
        }

        String label() {
            if (fanMetric != null) return preset.label + " · " + fanMetric.label;
            return preset == null ? object + " · " + path : preset.label;
        }

        String unit() {
            if (fanMetric != null) return fanMetric.unit;
            return preset == null ? "" : preset.unit;
        }

        List<String> topFields() {
            if (fanMetric != null) return preset.fan.telemetryFields();
            int dot = path.indexOf('.');
            return Collections.singletonList(dot < 0 ? path : path.substring(0, dot));
        }

        void requestFields(Map<String, Set<String>> fields) {
            fields.computeIfAbsent(object, key -> new LinkedHashSet<>()).addAll(topFields());
        }

        Object read(JSONObject status) {
            if (fanMetric != null) return fanMetric.read(preset.fan.read(status));
            Object value = readRaw(status);
            if (!type.accepts(value)) return null;
            if (preset == Preset.PROGRESS) return ((Number) value).doubleValue() * 100;
            return value;
        }

        Object readRaw(JSONObject status) {
            Object value = status.optJSONObject(object);
            for (String key : path.split("\\.")) {
                if (value instanceof JSONObject json) {
                    value = json.opt(key);
                } else if (value instanceof JSONArray array) {
                    try {
                        value = array.opt(Integer.parseInt(key));
                    } catch (NumberFormatException e) {
                        return null;
                    }
                } else {
                    return null;
                }
            }
            return value;
        }

        JSONObject json() {
            return preset == null ? Network.json("object", object, "path", path, "type", type.name())
                    : Network.json("preset", preset.name(), "fanMetric", fanMetric == null ? null : fanMetric.name());
        }

        static Source from(JSONObject json) throws JSONException {
            if (json.has("preset")) {
                Preset preset = Preset.valueOf(json.getString("preset"));
                return json.has("fanMetric") ? preset.source(FanMetric.valueOf(json.getString("fanMetric")))
                        : preset.source();
            }
            return new Source(null, json.getString("object"), json.getString("path"),
                    ValueType.valueOf(json.getString("type")));
        }
    }

    record Condition(Source source, Comparison comparison, Object expected) {
        Condition {
            if (!source.type.accepts(expected)) throw new IllegalArgumentException("比较值与字段类型不符");
            if (source.type == ValueType.NUMBER) {
                expected = ((Number) expected).doubleValue();
            } else if (comparison != Comparison.EQ && comparison != Comparison.NE) {
                throw new IllegalArgumentException("此字段只支持等于和不等于");
            }
        }

        Branch evaluate(JSONObject status) {
            Object actual = source.read(status);
            if (actual == null) return Branch.UNKNOWN;
            return comparison.compare(actual, expected) ? Branch.MATCHED : Branch.OTHERWISE;
        }

        String describe() {
            String value = valueText();
            if (source.preset == Preset.PRINT_STATE) value = PrintEvents.label(value);
            else if (expected instanceof String) value = "「" + value + "」";
            if (expected instanceof Boolean state) {
                value = source.fanMetric == FanMetric.STATE ? (state ? "开启" : "关闭") : (state ? "是" : "否");
            }
            return source.label() + " " + comparison.label + " " + value + source.unit();
        }

        String valueText() {
            if (expected instanceof Number number) {
                return BigDecimal.valueOf(number.doubleValue()).stripTrailingZeros().toPlainString();
            }
            return expected.toString();
        }

        JSONObject json() {
            return Network.json("source", source.json(), "compare", comparison.name(), "expected", expected);
        }

        static Condition from(JSONObject json) throws JSONException {
            return new Condition(Source.from(json.getJSONObject("source")),
                    Comparison.valueOf(json.getString("compare")), json.get("expected"));
        }
    }

    enum ActionType {
        FAN("设置风扇转速"), QQ_MESSAGE("发送 QQ 私信通知"), LIGHT_ON("打开仓灯"), LIGHT_OFF("关闭仓灯"),
        PAUSE("暂停当前打印"), RESUME("继续当前打印"), CANCEL("取消当前打印"), GCODE("自定义 G-code / 宏"),
        PLAY_SOUND("播放本机提示音");

        final String label;

        ActionType(String label) {
            this.label = label;
        }
    }

    record Action(ActionType type, String argument, int percent) {
        Action {
            if (type == ActionType.FAN) {
                if (!U1Accessories.Fan.valueOf(argument).adjustable() || percent < 0 || percent > 100) {
                    throw new IllegalArgumentException("请选择可调风扇并填写 0～100 的整数");
                }
            } else if (type == ActionType.GCODE && argument.trim().isEmpty()) {
                throw new IllegalArgumentException("请填写要执行的 G-code 或宏");
            } else if (type == ActionType.QQ_MESSAGE) {
                RuleMessage.validate(argument);
            } else if (type == ActionType.PLAY_SOUND && !argument.isEmpty()) {
                PrintEvents.Kind.valueOf(argument);
            }
        }

        static Action fan(U1Accessories.Fan fan, int percent) {
            return new Action(ActionType.FAN, fan.name(), percent);
        }

        static Action sound(PrintEvents.Kind kind) {
            return new Action(ActionType.PLAY_SOUND, kind == null ? "" : kind.name(), 0);
        }

        PrintEvents.Kind soundKind(PrintEvents.Kind event) {
            return argument.isEmpty() ? event : PrintEvents.Kind.valueOf(argument);
        }

        U1Accessories.Fan fan() {
            return U1Accessories.Fan.valueOf(argument);
        }

        String describe() {
            if (type == ActionType.FAN) return fan().label + " " + percent + "%";
            if (type == ActionType.GCODE) return "G-code · " + argument.trim().split("\\R", 2)[0];
            if (type == ActionType.QQ_MESSAGE) {
                String template = argument.trim();
                return "QQ 私信 · " + (RuleMessage.PRINT_EVENT_BODY.equals(template)
                        ? "打印事件消息" : template.split("\\R", 2)[0]);
            }
            if (type == ActionType.PLAY_SOUND) {
                return type.label + " · " + (argument.isEmpty() ? "跟随打印事件" : soundKind(null).label);
            }
            return type.label;
        }

        JSONObject json() {
            return Network.json("type", type.name(), "arg", argument, "percent", percent);
        }

        static Action from(JSONObject json) throws JSONException {
            return new Action(ActionType.valueOf(json.getString("type")), json.getString("arg"),
                    json.getInt("percent"));
        }
    }
}
