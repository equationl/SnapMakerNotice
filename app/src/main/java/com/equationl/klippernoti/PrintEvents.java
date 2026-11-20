package com.equationl.klippernoti;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

final class PrintEvents {
    static final String JOB_OFFLINE_TITLE = "打印任务中失联";
    static final String PRINTER_OFFLINE_TITLE = "打印机已离线";
    static final String PRINTER_ONLINE_TITLE = "打印机已重新上线";
    private static final Pattern LINK = Pattern.compile("(?i)https?://\\S+");
    private static final Pattern SPACE = Pattern.compile("[\\p{Cntrl}\\s]+");

    record Job(String id, double started, String filename, String status, double duration) {
        static Job from(JSONObject json) {
            if (json == null) return null;
            String id = json.optString("job_id");
            if (id.isEmpty()) return null;
            double started = json.optDouble("start_time", 0);
            double duration = json.optDouble("print_duration", 0);
            return new Job(id, Double.isFinite(started) ? started : 0, json.optString("filename"),
                    json.optString("status"), Double.isFinite(duration) ? duration : 0);
        }

        String key() {
            return id + "@" + started;
        }

        JSONObject json() {
            return Network.json("job_id", id, "start_time", started, "filename", filename,
                    "status", status, "print_duration", duration);
        }
    }

    record Anchor(String key, double started) {
        static Anchor from(JSONObject json) {
            return json == null ? null : new Anchor(json.optString("key"), json.optDouble("started", 0));
        }

        static Anchor forJob(Job job) {
            return new Anchor(job.key(), job.started);
        }

        JSONObject json() {
            return Network.json("key", key, "started", started);
        }

        boolean reached(Job job) {
            return key.equals(job.key()) || (!key.isEmpty() && job.started < started);
        }
    }

    record Active(Job job, String phase, int pauses) {
        static Active from(JSONObject json) {
            if (json == null) return null;
            Job job = Job.from(json.optJSONObject("job"));
            return job == null ? null : new Active(job, json.optString("phase"), json.optInt("pauses"));
        }

        JSONObject json() {
            return Network.json("job", job.json(), "phase", phase, "pauses", pauses);
        }
    }

    record Tracking(Anchor anchor, Active active, String outageId, long lastOnlineAt) {
        Tracking(Anchor anchor, Active active) {
            this(anchor, active, "", 0);
        }

        static Tracking from(JSONObject json) {
            return new Tracking(Anchor.from(json.optJSONObject("anchor")), Active.from(json.optJSONObject("active")),
                    json.optString("outage_id", ""), json.optLong("last_online_at", 0));
        }

        JSONObject json() {
            return Network.json("anchor", anchor == null ? null : anchor.json(),
                    "active", active == null ? null : active.json(), "outage_id", outageId.isEmpty() ? null : outageId,
                    "last_online_at", lastOnlineAt > 0 ? lastOnlineAt : null);
        }

        Tracking withActive(Job job) {
            if (job == null) return new Tracking(anchor, null, outageId, lastOnlineAt);
            if (active != null && active.job.key().equals(job.key())) return this;
            return new Tracking(anchor, new Active(job, "", 0), outageId, lastOnlineAt);
        }

        Tracking withLastOnlineAt(long at) {
            return at == lastOnlineAt ? this : new Tracking(anchor, active, outageId, at);
        }
    }

    enum Kind {
        COMPLETED("打印完成"), ERROR("失败或异常停止"), PAUSED("打印暂停"),
        RESUMED("打印恢复"), CANCELLED("取消任务"), OFFLINE("任务中失联"),
        PRINTER_OFFLINE("打印机离线"), PRINTER_ONLINE("打印机重新上线");

        final String label;

        Kind(String label) {
            this.label = label;
        }

        boolean isConnectionEvent() {
            return this == OFFLINE || this == PRINTER_OFFLINE || this == PRINTER_ONLINE;
        }
    }

    record Notice(String key, String title, String body, Kind kind, String filename) {}
    record Change(Tracking tracking, Notice notice) {}
    record CatchUp(Tracking tracking, List<Notice> notices) {}

    interface HistoryPages {
        JSONArray read(int offset) throws IOException;
    }

    static CatchUp catchUp(Tracking tracking, int pageSize, HistoryPages pages,
                           Function<Job, Notice> terminal) throws IOException {
        Anchor baseline = tracking.anchor;
        Anchor newest = null;
        Job active = null;
        List<Notice> missed = new ArrayList<>();
        int offset = 0;
        boolean done = false;
        while (!done) {
            JSONArray jobs = pages.read(offset);
            for (int i = 0; i < jobs.length(); i++) {
                Job job = Job.from(jobs.optJSONObject(i));
                if (job == null) continue;
                if (job.status.equals("in_progress")) {
                    if (active == null) active = job;
                    continue;
                }
                if (baseline != null && baseline.reached(job)) {
                    done = true;
                    break;
                }
                if (newest == null) newest = Anchor.forJob(job);
                if (baseline == null) {
                    // The first history snapshot is a baseline, so old jobs never become alerts.
                    done = true;
                    break;
                }
                Notice notice = terminal.apply(job);
                if (notice != null) missed.add(notice);
            }
            if (jobs.length() < pageSize) done = true;
            offset += jobs.length();
        }
        Collections.reverse(missed);
        Anchor anchor = newest != null ? newest : baseline == null ? new Anchor("", 0) : baseline;
        return new CatchUp(new Tracking(anchor, tracking.active, tracking.outageId, tracking.lastOnlineAt)
                .withActive(active), missed);
    }

    static Change phase(Tracking tracking, JSONObject stats, JSONObject exception) {
        Active active = tracking.active;
        if (active == null || stats == null || !active.job.filename.equals(stats.optString("filename"))) {
            return new Change(tracking, null);
        }
        String state = stats.optString("state");
        if ((!state.equals("printing") && !state.equals("paused")) || state.equals(active.phase)) {
            return new Change(tracking, null);
        }
        int pauses = active.pauses;
        Notice notice = null;
        if (state.equals("paused")) {
            pauses++;
            notice = make("paused:" + active.job.key() + ":" + pauses, "打印暂停", Kind.PAUSED, active.job,
                    reason(stats, exception), false);
        } else if (active.phase.equals("paused")) {
            notice = make("resumed:" + active.job.key() + ":" + pauses, "打印已恢复", Kind.RESUMED,
                    active.job, "", false);
        }
        return new Change(new Tracking(tracking.anchor, new Active(active.job, state, pauses), tracking.outageId,
                tracking.lastOnlineAt), notice);
    }

    static Notice terminal(Job job, String reason) {
        String title = terminalLabel(job.status);
        if (title == null) return null;
        Kind kind = switch (job.status) {
            case "completed" -> Kind.COMPLETED;
            case "cancelled" -> Kind.CANCELLED;
            default -> Kind.ERROR;
        };
        return make("finished:" + job.key(), title, kind, job, kind == Kind.ERROR ? reason : "", true);
    }

    static String terminalLabel(String status) {
        return switch (status) {
            case "completed" -> "打印完成";
            case "cancelled" -> "打印已取消";
            case "error" -> "打印失败";
            case "klippy_shutdown" -> "打印异常停止";
            case "klippy_disconnect", "interrupted", "server_exit" -> "打印意外中断";
            default -> null;
        };
    }

    static Change connectionLost(Tracking tracking) {
        if (!tracking.outageId.isEmpty()) return new Change(tracking, null);
        String outageId = UUID.randomUUID().toString();
        return new Change(new Tracking(tracking.anchor, tracking.active, outageId, tracking.lastOnlineAt),
                offline(outageId, tracking.active));
    }

    static Change connectionRestored(Tracking tracking) {
        if (tracking.outageId.isEmpty()) return new Change(tracking, null);
        return new Change(new Tracking(tracking.anchor, tracking.active, "", tracking.lastOnlineAt),
                online(tracking.outageId));
    }

    private static Notice offline(String outageId, Active active) {
        String key = "printer-offline:" + outageId;
        if (active == null) {
            return make(key, PRINTER_OFFLINE_TITLE, Kind.PRINTER_OFFLINE, null, "暂时无法读取打印机状态。", false);
        }
        return make(key, JOB_OFFLINE_TITLE, Kind.OFFLINE, active.job,
                "暂时无法连接打印机，上次检查时任务仍在进行。", false);
    }

    private static Notice online(String outageId) {
        return make("printer-online:" + outageId, PRINTER_ONLINE_TITLE, Kind.PRINTER_ONLINE, null,
                "已恢复读取打印机状态。", false);
    }

    static Notice preview(Kind kind) {
        String status = switch (kind) {
            case COMPLETED -> "completed";
            case CANCELLED -> "cancelled";
            case ERROR -> "error";
            default -> "in_progress";
        };
        Job job = new Job("preview", 0, "示例任务.gcode", status, 1800);
        return switch (kind) {
            case COMPLETED, CANCELLED, ERROR -> terminal(job, kind == Kind.ERROR ? "示例异常信息" : "");
            case OFFLINE -> offline("preview", new Active(job, "printing", 0));
            case PRINTER_OFFLINE -> offline("preview", null);
            case PRINTER_ONLINE -> online("preview");
            case PAUSED, RESUMED -> {
                boolean pausing = kind == Kind.PAUSED;
                Tracking tracking = new Tracking(null, new Active(job, pausing ? "printing" : "paused", 1));
                yield phase(tracking, Network.json("state", pausing ? "paused" : "printing",
                        "filename", job.filename()), null).notice();
            }
        };
    }

    static String reason(JSONObject stats, JSONObject latestException) {
        JSONObject exception = stats == null ? null : stats.optJSONObject("exception");
        if (exception == null || exception.length() == 0) exception = latestException;
        String message = stats == null ? "" : clean(stats.optString("message"), 220);
        if (exception == null) return message;
        if (message.isEmpty()) message = clean(exception.optString("message"), 220);
        int level = exception.optInt("level", -1);
        int id = exception.optInt("id", -1);
        int index = exception.optInt("index", -1);
        int code = exception.optInt("code", -1);
        if (level < 0 || id < 0 || index < 0 || code < 0) return message;
        String number = String.format(Locale.ROOT, "%04d-%04d-%04d-%04d", level, id, index, code);
        return message.isEmpty() ? number : number + " · " + message;
    }

    static String label(String state) {
        return switch (state) {
            case "printing" -> "打印中";
            case "paused" -> "已暂停";
            case "complete" -> "打印完成";
            case "cancelled" -> "已取消";
            case "error" -> "打印失败";
            case "standby" -> "空闲";
            default -> "等待状态";
        };
    }

    private static Notice make(String key, String title, Kind kind, Job job, String detail, boolean terminal) {
        StringBuilder body = new StringBuilder("【U1】").append(title);
        String filename = job == null ? "" : clean(job.filename, 160);
        if (!filename.isEmpty()) body.append("\n文件  ").append(filename);
        if (terminal && job != null && Double.isFinite(job.duration) && job.duration >= 60) {
            long minutes = (long) (job.duration / 60);
            body.append("\n用时  ");
            if (minutes >= 60) body.append(minutes / 60).append(" 小时 ");
            body.append(minutes % 60).append(" 分钟");
        }
        if (!detail.isEmpty()) body.append("\n").append(clean(detail, 280));
        return new Notice(key, title, body.toString(), kind, filename);
    }

    static String clean(String value, int length) {
        String text = SPACE.matcher(LINK.matcher(value).replaceAll("［链接］")).replaceAll(" ").trim();
        return text.codePointCount(0, text.length()) <= length ? text
                : text.substring(0, text.offsetByCodePoints(0, length)) + "…";
    }

    private PrintEvents() {}
}
