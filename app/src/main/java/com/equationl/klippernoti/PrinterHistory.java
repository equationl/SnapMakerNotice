package com.equationl.klippernoti;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import org.json.JSONArray;
import org.json.JSONObject;

final class PrinterHistory {
    private static final int PAGE_SIZE = 5;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT);

    static Page read(Settings.Printer printer, int page) throws IOException {
        long offset = (page - 1L) * PAGE_SIZE;
        if (offset < 0 || offset > Integer.MAX_VALUE - PAGE_SIZE) throw new IOException("历史页码超出范围");
        JSONArray jobs = PrinterApi.historyJobs(printer, (int) offset, PAGE_SIZE + 1);
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < Math.min(PAGE_SIZE, jobs.length()); i++) {
            JSONObject data = jobs.optJSONObject(i);
            PrintEvents.Job job = PrintEvents.Job.from(data);
            if (job != null) {
                entries.add(new Entry(job, data.optDouble("end_time", Double.NaN),
                        data.optDouble("print_duration", Double.NaN),
                        data.optDouble("filament_used", Double.NaN)));
            }
        }
        return new Page(page, Collections.unmodifiableList(entries), jobs.length() > PAGE_SIZE);
    }

    private static String time(double seconds) {
        return Double.isFinite(seconds) && seconds > 0
                ? DATE.format(Instant.ofEpochMilli((long) (seconds * 1000)).atZone(ZoneId.systemDefault())) : "";
    }

    record Page(int number, List<Entry> entries, boolean hasMore) {
        String label() {
            return "第 " + number + " 页";
        }

        String emptyMessage() {
            return number == 1 ? "暂无打印任务记录" : "本页没有打印任务记录";
        }
    }

    record Entry(PrintEvents.Job job, double ended, double printed, double filamentMm) {
        String name(int maxLength) {
            String name = PrintEvents.clean(job.filename(), maxLength);
            return name.isEmpty() ? "任务 " + PrintEvents.clean(job.id(), 24) : name;
        }

        String status() {
            if ("in_progress".equals(job.status())) return "进行中";
            String label = PrintEvents.terminalLabel(job.status());
            return label == null ? "状态未知" : label;
        }

        String startedAt() {
            return time(job.started());
        }

        String endedAt() {
            return time(ended);
        }

        String printTime() {
            if (!Double.isFinite(printed) || printed < 0) return "";
            long seconds = (long) printed;
            if (seconds >= 3600) return seconds / 3600 + " 小时 " + seconds / 60 % 60 + " 分钟";
            if (seconds >= 60) return seconds / 60 + " 分钟";
            return seconds + " 秒";
        }

        String filamentLength() {
            return Double.isFinite(filamentMm) && filamentMm >= 0
                    ? String.format(Locale.ROOT, "%.2f 米", filamentMm / 1000) : "";
        }
    }

    private PrinterHistory() {}
}
