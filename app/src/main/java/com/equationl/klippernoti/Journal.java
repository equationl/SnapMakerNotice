package com.equationl.klippernoti;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;

import org.json.JSONException;
import org.json.JSONObject;

final class Journal extends SQLiteOpenHelper {
    private static Journal instance;

    static synchronized Journal get(Context context) {
        if (instance == null) instance = new Journal(context.getApplicationContext());
        return instance;
    }

    private Journal(Context context) {
        super(context, "print-notifications.db", null, 5);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE tracking (scope TEXT PRIMARY KEY, data TEXT NOT NULL)");
        db.execSQL("CREATE TABLE notices (event_key TEXT PRIMARY KEY, scope TEXT NOT NULL, "
                + "title TEXT NOT NULL, body TEXT NOT NULL, created INTEGER NOT NULL, "
                + "sent INTEGER, retries INTEGER NOT NULL DEFAULT 0, retry_at INTEGER NOT NULL DEFAULT 0, "
                + "qq_bot TEXT, qq_recipient TEXT, send_qq INTEGER NOT NULL DEFAULT 1)");
        db.execSQL("CREATE INDEX notices_by_scope_time ON notices(scope, created)");
        createQqCommands(db);
        createPrinterHistoryCache(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) createQqCommands(db);
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE notices ADD COLUMN qq_bot TEXT");
            db.execSQL("ALTER TABLE notices ADD COLUMN qq_recipient TEXT");
        }
        if (oldVersion < 4) db.execSQL("ALTER TABLE notices ADD COLUMN send_qq INTEGER NOT NULL DEFAULT 1");
        if (oldVersion < 5) createPrinterHistoryCache(db);
    }

    private static void createQqCommands(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE qq_commands (bot TEXT NOT NULL, message TEXT NOT NULL, "
                + "seen INTEGER NOT NULL, PRIMARY KEY (bot, message))");
    }

    private static void createPrinterHistoryCache(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE printer_history_cache (scope TEXT PRIMARY KEY, jobs TEXT NOT NULL, saved INTEGER NOT NULL)");
    }

    boolean claimQqCommand(String bot, String message) {
        long now = System.currentTimeMillis();
        SQLiteDatabase db = getWritableDatabase();
        db.delete("qq_commands", "seen < ?", new String[]{Long.toString(now - 86_400_000L)});
        ContentValues values = new ContentValues();
        values.put("bot", bot);
        values.put("message", message);
        values.put("seen", now);
        return db.insertWithOnConflict("qq_commands", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1;
    }

    PrintEvents.Tracking tracking(String scope) {
        try (Cursor cursor = getReadableDatabase().query("tracking", new String[]{"data"},
                "scope = ?", new String[]{scope}, null, null, null)) {
            return cursor.moveToFirst()
                    ? PrintEvents.Tracking.from(new JSONObject(cursor.getString(0)))
                    : new PrintEvents.Tracking(null, null);
        } catch (JSONException e) {
            throw new IllegalStateException("通知记录损坏", e);
        }
    }

    Set<String> record(String scope, PrintEvents.Tracking tracking, List<EventDelivery> deliveries) {
        SQLiteDatabase db = getWritableDatabase();
        Set<String> inserted = new HashSet<>();
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            values.put("scope", scope);
            values.put("data", tracking.json().toString());
            db.insertWithOnConflict("tracking", null, values, SQLiteDatabase.CONFLICT_REPLACE);
            for (EventDelivery delivery : deliveries) {
                PrintEvents.Notice notice = delivery.event();
                String key = scope + "|" + notice.key();
                List<String> messages = delivery.messages();
                boolean send = !messages.isEmpty();
                long at = System.currentTimeMillis();
                // Preserve the event key across upgrades and deduplicate even with all actions disabled.
                if (insertNotice(db, key, scope, notice.title(), send ? messages.get(0) : notice.body(),
                        at, send, null) == -1) continue;
                inserted.add(notice.key());
                for (int i = 1; i < messages.size(); i++) {
                    insertNotice(db, key + "|qq|" + i, scope, notice.title(), messages.get(i), at, true, null);
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return inserted;
    }

    void queueRuleMessage(String scope, String key, String title, String body, long at, Settings.Qq qq) {
        insertNotice(getWritableDatabase(), scope + "|rule|" + key, scope, title, body, at, true, qq);
    }

    void queueEventMessage(String scope, PrintEvents.Notice event, String actionKey, String body, long at) {
        insertNotice(getWritableDatabase(), scope + "|" + event.key() + "|rule|" + actionKey,
                scope, event.title(), body, at, true, null);
    }

    private static long insertNotice(SQLiteDatabase db, String key, String scope, String title, String body,
                                     long at, boolean sendQq, Settings.Qq qq) {
        ContentValues values = new ContentValues();
        values.put("event_key", key);
        values.put("scope", scope);
        values.put("title", title);
        values.put("body", body);
        values.put("created", at);
        values.put("send_qq", sendQq ? 1 : 0);
        if (qq != null) {
            values.put("qq_bot", qq.appId());
            values.put("qq_recipient", qq.openId());
        }
        return db.insertWithOnConflict("notices", null, values, SQLiteDatabase.CONFLICT_IGNORE);
    }

    Pending next(String scope, Settings.Qq qq) {
        try (Cursor cursor = getReadableDatabase().query("notices",
                new String[]{"event_key", "body", "retries"},
                "scope = ? AND send_qq = 1 AND sent IS NULL AND retry_at <= ? "
                        + "AND (qq_bot IS NULL OR (qq_bot = ? AND qq_recipient = ?))",
                new String[]{scope, Long.toString(System.currentTimeMillis()), qq.appId(), qq.openId()},
                null, null, "created, rowid", "1")) {
            return cursor.moveToFirst() ? new Pending(cursor.getString(0), cursor.getString(1),
                    cursor.getInt(2)) : null;
        }
    }

    void sent(Pending pending) {
        ContentValues values = new ContentValues();
        values.put("sent", System.currentTimeMillis());
        getWritableDatabase().update("notices", values, "event_key = ?", new String[]{pending.key});
    }

    void delay(Pending pending) {
        int retries = Math.min(pending.retries + 1, 8);
        ContentValues values = new ContentValues();
        values.put("retries", retries);
        values.put("retry_at", System.currentTimeMillis() + Math.min(300_000L, 2000L << retries));
        getWritableDatabase().update("notices", values, "event_key = ?", new String[]{pending.key});
    }

    List<LogEntry> recent(String scope) {
        List<LogEntry> events = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("notices",
                new String[]{"title", "body", "created", "sent", "send_qq"}, "scope = ?", new String[]{scope},
                null, null, "created DESC, rowid DESC", "20")) {
            while (cursor.moveToNext()) {
                events.add(new LogEntry(cursor.getString(0), cursor.getString(1),
                        cursor.getLong(2), !cursor.isNull(3), cursor.getInt(4) != 0));
            }
        }
        return events;
    }

    ConnectionHistory connectionHistory(String scope) {
        long lastOnlineAt = tracking(scope).lastOnlineAt();
        ConnectionEvent latest = lastConnectionEvent("scope = ? AND title IN (?, ?, ?)", new String[]{scope,
                PrintEvents.PRINTER_OFFLINE_TITLE, PrintEvents.JOB_OFFLINE_TITLE, PrintEvents.PRINTER_ONLINE_TITLE});
        long restoredAt = 0;
        if (lastOnlineAt == 0) {
            ConnectionEvent restored = latest != null && PrintEvents.PRINTER_ONLINE_TITLE.equals(latest.title())
                    ? latest : lastConnectionEvent("scope = ? AND title = ?",
                    new String[]{scope, PrintEvents.PRINTER_ONLINE_TITLE});
            if (restored != null) restoredAt = restored.time();
        }
        return new ConnectionHistory(lastOnlineAt, restoredAt, latest);
    }

    void savePrinterHistory(String scope, String jobs, long at) {
        ContentValues values = new ContentValues();
        values.put("scope", scope);
        values.put("jobs", jobs);
        values.put("saved", at);
        getWritableDatabase().insertWithOnConflict("printer_history_cache", null, values, SQLiteDatabase.CONFLICT_REPLACE);
    }

    SavedHistory printerHistory(String scope) {
        try (Cursor rows = getReadableDatabase().query("printer_history_cache", new String[]{"jobs", "saved"},
                "scope = ?", new String[]{scope}, null, null, null)) {
            return rows.moveToFirst() ? new SavedHistory(PrinterHistory.fromJobs(1, new JSONArray(rows.getString(0))),
                    rows.getLong(1)) : null;
        } catch (JSONException e) {
            AppLog.w("Journal", "本地打印任务记录无法读取", e);
            return null;
        }
    }

    private ConnectionEvent lastConnectionEvent(String where, String[] args) {
        try (Cursor cursor = getReadableDatabase().query("notices", new String[]{"title", "created"},
                where, args, null, null, "created DESC, rowid DESC", "1")) {
            return cursor.moveToFirst() ? new ConnectionEvent(cursor.getString(0), cursor.getLong(1)) : null;
        }
    }

    record Pending(String key, String body, int retries) {}
    record EventDelivery(PrintEvents.Notice event, List<String> messages) {}
    record LogEntry(String title, String body, long time, boolean sent, boolean sendQq) {}
    record ConnectionEvent(String title, long time) {}
    record ConnectionHistory(long lastOnlineAt, long restoredAt, ConnectionEvent latest) {}
    record SavedHistory(PrinterHistory.Page page, long savedAt) {}
}
