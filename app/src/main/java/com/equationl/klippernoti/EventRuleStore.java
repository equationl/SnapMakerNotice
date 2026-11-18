package com.equationl.klippernoti;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class EventRuleStore {
    private static final String DEFAULTS_SEEDED = "print_notification_rule_seeded:";
    private static final String CONNECTION_EVENTS_MIGRATED = "print_connection_events_migrated:";
    private final SharedPreferences prefs;

    EventRuleStore(Context context) {
        prefs = context.getSharedPreferences("event_rules", Context.MODE_PRIVATE);
    }

    List<Entry> list(String scope) {
        synchronized (prefs) {
            return read(scope);
        }
    }

    void save(String scope, Entry expected, EventRule rule) {
        rule.validate();
        synchronized (prefs) {
            List<Entry> entries = read(scope);
            String version = UUID.randomUUID().toString();
            if (expected == null) {
                entries.add(new Entry(UUID.randomUUID().toString(), version, rule, EventRule.Branch.UNKNOWN, null));
            } else {
                int index = requireCurrent(entries, expected);
                Entry current = entries.get(index);
                EventRule old = current.rule;
                if (old.equals(rule)) return;
                boolean sameLogic = Objects.equals(old.printEvents(), rule.printEvents())
                        && old.groups().equals(rule.groups())
                        && old.whenTrue().equals(rule.whenTrue()) && old.otherwise().equals(rule.otherwise());
                EventRule.Branch branch = sameLogic && old.enabled() == rule.enabled()
                        ? current.branch : EventRule.Branch.UNKNOWN;
                entries.set(index, new Entry(current.id, version, rule, branch, sameLogic ? current.run : null));
            }
            write(scope, entries);
        }
    }

    void delete(String scope, Entry expected) {
        synchronized (prefs) {
            List<Entry> entries = read(scope);
            entries.remove(requireCurrent(entries, expected));
            write(scope, entries);
        }
    }

    boolean isCurrent(String scope, Entry expected) {
        synchronized (prefs) {
            return indexOf(read(scope), expected) >= 0;
        }
    }

    // Persist the branch before sending any commands so reconnecting or restarting
    // cannot replay a script whose response was lost.
    Entry claim(String scope, Entry expected, EventRule.Branch branch) {
        if (!expected.rule.enabled() || branch == EventRule.Branch.UNKNOWN) return null;
        synchronized (prefs) {
            List<Entry> entries = read(scope);
            int index = indexOf(entries, expected);
            if (index < 0) return null;
            Entry current = entries.get(index);
            if (current.branch == branch) return null;
            Run run = current.rule.actions(branch).isEmpty() ? current.run
                    : new Run(System.currentTimeMillis(), branch, "执行结果待确认");
            Entry claimed = new Entry(current.id, current.version, current.rule, branch, run);
            entries.set(index, claimed);
            write(scope, entries);
            return claimed;
        }
    }

    void finish(String scope, Entry claimed, String detail) {
        synchronized (prefs) {
            List<Entry> entries = read(scope);
            int index = indexOf(entries, claimed);
            if (index < 0) return;
            Entry current = entries.get(index);
            if (!claimed.run.equals(current.run)) return;
            Run result = new Run(claimed.run.at, claimed.run.branch, detail);
            entries.set(index, new Entry(current.id, current.version, current.rule, current.branch, result));
            write(scope, entries);
        }
    }

    void finishEvent(String scope, Entry expected, long at, String detail) {
        synchronized (prefs) {
            List<Entry> entries = read(scope);
            int index = indexOf(entries, expected);
            if (index < 0) return;
            Entry current = entries.get(index);
            if (current.run != null && current.run.at > at) return;
            Run result = new Run(at, EventRule.Branch.MATCHED, detail);
            entries.set(index, new Entry(current.id, current.version, current.rule, current.branch, result));
            write(scope, entries);
        }
    }

    private List<Entry> read(String scope) {
        List<Entry> entries = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(prefs.getString(scope, "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject json = array.getJSONObject(i);
                EventRule rule = EventRule.from(json.getJSONObject("rule"));
                rule.validate();
                JSONObject run = json.optJSONObject("run");
                entries.add(new Entry(json.getString("id"), json.getString("version"), rule,
                        EventRule.Branch.valueOf(json.getString("branch")),
                        run == null ? null : new Run(run.getLong("at"),
                                EventRule.Branch.valueOf(run.getString("branch")), run.getString("detail"))));
            }
        } catch (JSONException | IllegalArgumentException e) {
            Log.e("KlipperNoti", "Unable to read event rules", e);
            throw new IllegalStateException("事件规则数据无法读取", e);
        }
        if (!prefs.getBoolean(DEFAULTS_SEEDED + scope, false)) {
            EventRule rule = EventRule.defaultPrintNotifications();
            entries.add(0, new Entry(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                    rule, EventRule.Branch.UNKNOWN, null));
            write(scope, entries);
        } else if (!prefs.getBoolean(CONNECTION_EVENTS_MIGRATED + scope, false)) {
            upgradeDefaultNotifications(entries);
            write(scope, entries);
        }
        return entries;
    }

    static void upgradeDefaultNotifications(List<Entry> entries) {
        EventRule defaults = EventRule.defaultPrintNotifications();
        EnumSet<PrintEvents.Kind> previousKinds = EnumSet.allOf(PrintEvents.Kind.class);
        previousKinds.remove(PrintEvents.Kind.PRINTER_OFFLINE);
        previousKinds.remove(PrintEvents.Kind.PRINTER_ONLINE);
        // Older presets used random IDs. Extend rules with the original triggers and notification actions.
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            EventRule rule = entry.rule;
            if (!rule.name().equals(defaults.name()) || !previousKinds.equals(rule.printEvents())) continue;
            if (rule.whenTrue().stream().anyMatch(action -> action.type() != EventRule.ActionType.QQ_MESSAGE
                    && action.type() != EventRule.ActionType.PLAY_SOUND)) continue;
            EventRule upgraded = new EventRule(rule.name(), rule.enabled(), rule.groups(),
                    rule.whenTrue(), rule.otherwise(), defaults.printEvents());
            entries.set(i, new Entry(entry.id, UUID.randomUUID().toString(), upgraded, entry.branch, entry.run));
            return;
        }
    }

    private void write(String scope, List<Entry> entries) {
        JSONArray array = new JSONArray();
        for (Entry entry : entries) {
            Run run = entry.run;
            array.put(Network.json("id", entry.id, "version", entry.version, "rule", entry.rule.json(),
                    "branch", entry.branch.name(), "run", run == null ? null
                            : Network.json("at", run.at, "branch", run.branch.name(), "detail", run.detail)));
        }
        if (!prefs.edit().putString(scope, array.toString()).putBoolean(DEFAULTS_SEEDED + scope, true)
                .putBoolean(CONNECTION_EVENTS_MIGRATED + scope, true).commit()) {
            throw new IllegalStateException("事件规则保存失败");
        }
    }

    private static int requireCurrent(List<Entry> entries, Entry expected) {
        int index = indexOf(entries, expected);
        if (index < 0) throw new IllegalStateException("规则已变化，请重新打开");
        return index;
    }

    private static int indexOf(List<Entry> entries, Entry expected) {
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.id.equals(expected.id) && entry.version.equals(expected.version)) return i;
        }
        return -1;
    }

    record Entry(String id, String version, EventRule rule, EventRule.Branch branch, Run run) {}
    record Run(long at, EventRule.Branch branch, String detail) {}
}
