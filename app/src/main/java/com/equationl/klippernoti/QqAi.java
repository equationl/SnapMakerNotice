package com.equationl.klippernoti;

import java.io.IOException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;

final class QqAi implements AutoCloseable {
    private static final String TAG = "QqAi";
    interface Model extends QqAiReplies.Generator, AutoCloseable {
        void unload();
        @Override void close();
    }

    private static final int MAX_MESSAGE_LENGTH = 160;
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}]+");
    private static final String MODEL_UNAVAILABLE = QqCommands.tag("端侧模型暂未就绪，请检查应用中的端侧 AI 设置。");

    private final BooleanSupplier enabled;
    private final BooleanSupplier ready;
    private final Model model;
    private final AtomicBoolean busy = new AtomicBoolean();
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1);
    private ScheduledFuture<?> release;

    QqAi(BooleanSupplier enabled, BooleanSupplier ready, Model model) {
        this.enabled = enabled;
        this.ready = ready;
        this.model = model;
        worker.setRemoveOnCancelPolicy(true);
        worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    boolean submit(String text, BooleanSupplier permitted, QqAiReplies.ReadOnly reader, Consumer<String> reply) {
        if (!enabled.getAsBoolean()) {
            AppLog.i(TAG, "端侧 AI 回复已关闭");
            return false;
        }
        // Normalize only the model input, after the original text has been checked for exact commands.
        String message = WHITESPACE.matcher(text).replaceAll(" ").trim();
        if (message.isEmpty()) return false;
        if (!permitted.getAsBoolean()) return true;
        if (message.length() > MAX_MESSAGE_LENGTH) {
            reply.accept(QqCommands.tag("消息过长，请把问题拆成几条短消息。"));
            return true;
        }
        if (!ready.getAsBoolean()) {
            AppLog.w(TAG, "端侧模型暂未就绪");
            reply.accept(MODEL_UNAVAILABLE);
            return true;
        }
        if (!busy.compareAndSet(false, true)) {
            AppLog.i(TAG, "端侧模型忙碌");
            reply.accept(QqCommands.tag("端侧 AI 正在回复上一条消息，请稍后再试。"));
            return true;
        }
        try {
            worker.execute(() -> run(message, permitted, reader, reply));
        } catch (RejectedExecutionException e) {
            busy.set(false);
            AppLog.w(TAG, "端侧推理任务未入队", e);
            if (permitted.getAsBoolean()) reply.accept(MODEL_UNAVAILABLE);
        }
        return true;
    }

    private boolean available() {
        return enabled.getAsBoolean() && ready.getAsBoolean();
    }

    private void run(String message, BooleanSupplier permitted, QqAiReplies.ReadOnly reader, Consumer<String> reply) {
        if (release != null) release.cancel(false);
        try {
            if (!permitted.getAsBoolean()) return;
            String answer = MODEL_UNAVAILABLE;
            if (available()) {
                AppLog.i(TAG, "端侧推理开始");
                try {
                    answer = QqAiReplies.reply(model, message, () -> permitted.getAsBoolean() && available(), reader);
                    AppLog.i(TAG, "端侧推理完成");
                } catch (IOException | RuntimeException e) {
                    AppLog.w(TAG, "端侧回复处理失败", e);
                    answer = QqCommands.tag("端侧模型暂时无法回复。\n" + QqCommands.HELP);
                }
            }
            if (permitted.getAsBoolean()) {
                if (available()) reply.accept(answer);
                else {
                    AppLog.w(TAG, "发送回复时端侧模型不可用");
                    reply.accept(MODEL_UNAVAILABLE);
                }
            }
        } finally {
            try {
                release = worker.schedule(model::unload, 90, TimeUnit.SECONDS);
            } catch (RejectedExecutionException ignored) {
                // close() takes care of the model when the worker is stopped.
            }
            busy.set(false);
        }
    }

    void unload() {
        model.unload();
    }

    @Override public void close() {
        worker.shutdownNow();
        model.close();
    }
}
