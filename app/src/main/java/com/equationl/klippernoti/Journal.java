package com.equationl.klippernoti;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONException;
import org.json.JSONObject;

final class Journal extends SQLiteOpenHelper {
    private static Journal instance;

    static synchronized Journal get(Context context) {
        if (instance == null) instance = new Journal(context.getApplicationContext());
        return instance;
    }

    private Journal(Context context) {
        super(context, "print-notifications.db", null, 3);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE tracking (scope TEXT PRIMARY KEY, data TEXT NOT NULL)");
        db.execSQL("CREATE TABLE notices (event_key TEXT PRIMARY KEY, scope TEXT NOT NULL, "
                + "title TEXT NOT NULL, body TEXT NOT NULL, created INTEGER NOT NULL, "
                + "sent INTEGER, retries INTEGER NOT NULL DEFAULT 0, retry_at INTEGER NOT NULL DEFAULT 0, "
                + "qq_bot TEXT, qq_recipient TEXT)");
        db.execSQL("CREATE INDEX notices_by_scope_time ON notices(scope, created)");
        createQqCommands(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) createQqCommands(db);
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE notices ADD COLUMN qq_bot TEXT");
            db.execSQL("ALTER TABLE notices ADD COLUMN qq_recipient TEXT");
        }
    }

    private static void createQqCommands(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE qq_commands (bot TEXT NOT NULL, message TEXT NOT NULL, "
                + "seen INTEGER NOT NULL, PRIMARY KEY (bot, message))");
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

    List<PrintEvents.Kind> record(String scope, PrintEvents.Tracking tracking, List<PrintEvents.Notice> notices) {
        SQLiteDatabase db = getWritableDatabase();
        List<PrintEvents.Kind> inserted = new ArrayList<>();
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            values.put("scope", scope);
            values.put("data", tracking.json().toString());
            db.insertWithOnConflict("tracking", null, values, SQLiteDatabase.CONFLICT_REPLACE);
            for (PrintEvents.Notice notice : notices) {
                ContentValues event = new ContentValues();
                event.put("event_key", scope + "|" + notice.key());
                event.put("scope", scope);
                event.put("title", notice.title());
                event.put("body", notice.body());
                event.put("created", System.currentTimeMillis());
                if (db.insertWithOnConflict("notices", null, event, SQLiteDatabase.CONFLICT_IGNORE) != -1) {
                    inserted.add(notice.kind());
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return inserted;
    }

    void queueRuleMessage(String scope, String key, String title, String body, long at, Settings.Qq qq) {
        getWritableDatabase().execSQL("INSERT OR IGNORE INTO notices "
                        + "(event_key, scope, title, body, created, qq_bot, qq_recipient) VALUES (?, ?, ?, ?, ?, ?, ?)",
                new Object[]{scope + "|rule|" + key, scope, title, body, at, qq.appId(), qq.openId()});
    }

    Pending next(String scope, Settings.Qq qq) {
        try (Cursor cursor = getReadableDatabase().query("notices",
                new String[]{"event_key", "body", "retries"},
                "scope = ? AND sent IS NULL AND retry_at <= ? "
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
                new String[]{"title", "body", "created", "sent"}, "scope = ?", new String[]{scope},
                null, null, "created DESC, rowid DESC", "20")) {
            while (cursor.moveToNext()) {
                events.add(new LogEntry(cursor.getString(0), cursor.getString(1),
                        cursor.getLong(2), !cursor.isNull(3)));
            }
        }
        return events;
    }

    record Pending(String key, String body, int retries) {}
    record LogEntry(String title, String body, long time, boolean sent) {}
}
