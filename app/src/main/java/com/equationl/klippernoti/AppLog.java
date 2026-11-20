package com.equationl.klippernoti;

import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class AppLog {
    private static final int MAX_FILE_BYTES = 128 * 1024;
    private static final int MAX_DETAIL_CHARS = 1000;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS XXX", Locale.ROOT);
    private static volatile AppLog current;

    private final File active;
    private final File previous;
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), task -> new Thread(task, "AppLog"),
            new ThreadPoolExecutor.DiscardOldestPolicy());

    private AppLog(File directory) {
        active = new File(directory, "runtime.log");
        previous = new File(directory, "runtime.log.1");
    }

    static void initialize(File directory) {
        current = new AppLog(directory);
    }

    static void i(String tag, String message) {
        write(Log.INFO, "I", tag, message, null);
    }

    static void w(String tag, String message) {
        write(Log.WARN, "W", tag, message, null);
    }

    static void w(String tag, String message, Throwable error) {
        write(Log.WARN, "W", tag, message, error);
    }

    static void e(String tag, String message, Throwable error) {
        write(Log.ERROR, "E", tag, message, error);
    }

    static List<String> read() throws IOException {
        AppLog log = current;
        return log == null ? Collections.emptyList() : log.readFiles();
    }

    // Callers supply diagnostic descriptions and avoid chat text, credentials and other input data.
    private static void write(int priority, String level, String tag, String message, Throwable error) {
        AppLog log = current;
        if (log == null) return;
        String detail = message.replace('\r', ' ').replace('\n', ' ');
        if (error != null) {
            // Exception messages can contain addresses or payloads. Keep the exception type and origin.
            StackTraceElement[] stack = error.getStackTrace();
            detail += " (" + error.getClass().getSimpleName()
                    + (stack.length == 0 ? "" : " at " + stack[0]) + ')';
        }
        if (detail.length() > MAX_DETAIL_CHARS) detail = detail.substring(0, MAX_DETAIL_CHARS) + "…";
        Log.println(priority, tag, detail);
        byte[] entry = (TIME.format(OffsetDateTime.now()) + " " + level + "/" + tag + " " + detail + '\n')
                .getBytes(StandardCharsets.UTF_8);
        log.writer.execute(() -> {
            try {
                log.append(entry);
            } catch (IOException | SecurityException e) {
                Log.w("AppLog", "Unable to save runtime log (" + e.getClass().getSimpleName() + ")");
            }
        });
    }

    private synchronized void append(byte[] entry) throws IOException {
        if (active.length() + entry.length > MAX_FILE_BYTES) {
            Files.move(active.toPath(), previous.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        Files.write(active.toPath(), entry, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private synchronized List<String> readFiles() throws IOException {
        List<String> entries = new ArrayList<>();
        readFile(previous, entries);
        readFile(active, entries);
        return entries;
    }

    private static void readFile(File file, List<String> entries) throws IOException {
        if (file.length() == 0) return;
        String contents = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        entries.addAll(Arrays.asList(contents.split("\n")));
    }
}
