package com.equationl.klippernoti;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class RelayService extends Service {
    private static final String TAG = "RelayService";
    private static final String CHANNEL = "u1_monitor";
    private static final int NOTIFICATION_ID = 1001;
    private static final Object DELIVERY_LOCK = new Object();
    private static volatile RelayService current;

    private Settings settings;
    private volatile Settings.Printer printer;
    private Journal journal;
    private SoundAlerts sounds;
    private volatile PrinterMonitor monitor;
    private volatile EventRuleRunner rules;
    private ScheduledExecutorService delivery;
    private PowerManager.WakeLock wakeLock;
    private volatile QqLink qq;
    private volatile QqCommands commands;
    private volatile String deliveryNote = "";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences.OnSharedPreferenceChangeListener printerChanged = (prefs, key) -> {
        if (Settings.PRINTER_ADDRESS.equals(key)) main.post(() -> {
            if (current == this && settings.enabled()) reloadPrinter();
        });
    };

    static void start(Context context) {
        context.startForegroundService(new Intent(context, RelayService.class));
    }

    static void stop(Context context) {
        context.stopService(new Intent(context, RelayService.class));
    }

    static Status status() {
        RelayService service = current;
        return service == null ? new Status(null, "", "")
                : new Status(service.monitor.status(), service.deliveryNote, service.commandStatus());
    }

    static EventRuleRunner.View ruleStatus() {
        RelayService service = current;
        EventRuleRunner running = service == null ? null : service.rules;
        return running == null ? null : running.status();
    }

    static void unloadQqModel() {
        RelayService service = current;
        QqCommands running = service == null ? null : service.commands;
        if (running != null) running.unloadAi();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (monitor != null) {
            if (!settings.enabled()) {
                stopSelf();
                return START_NOT_STICKY;
            }
            reloadPrinter();
            configureQq();
            return START_STICKY;
        }
        settings = new Settings(this);
        if (!settings.enabled()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification notification = notification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        journal = Journal.get(this);
        sounds = SoundAlerts.get(this);
        settings.registerListener(printerChanged);
        watch(settings.printer());
        current = this;
        configureQq();
        PowerManager power = getSystemService(PowerManager.class);
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KlipperNoti:monitor");
        wakeLock.acquire();
        delivery = Executors.newSingleThreadScheduledExecutor();
        delivery.scheduleWithFixedDelay(this::deliver, 0, 2, TimeUnit.SECONDS);
        AppLog.i(TAG, "后台监听已启动");
        return START_STICKY;
    }

    private void reloadPrinter() {
        Settings.Printer next = settings.printer();
        if (!next.equals(printer)) watch(next);
    }

    private void watch(Settings.Printer next) {
        if (rules != null) rules.close();
        if (monitor != null) monitor.close();
        printer = next;
        rules = new EventRuleRunner(settings, next, new EventRuleStore(this), journal, sounds::playEvent);
        monitor = new PrinterMonitor(next, journal, PrinterRecovery.get(this), rules::recordPrintEvents,
                () -> settings.qqAiEnabled() && settings.qqCommandsEnabled());
        AppLog.i(TAG, "开始监听打印机和自动化规则");
        monitor.start();
        rules.start();
    }

    private void configureQq() {
        Settings.Qq credentials = settings.qq();
        QqLink link = qq;
        if (link == null || !link.credentials.equals(credentials)) {
            stopCommands();
            link = credentials.configured() ? new QqLink(credentials, new QqClient(credentials)) : null;
            qq = link;
        }
        if (link == null || !settings.qqCommandsEnabled()) {
            stopCommands();
        } else if (commands == null) {
            File weights = QqAiModel.file(this);
            QqAi ai = new QqAi(settings::qqAiEnabled, () -> QqLlama.supported() && QqAiModel.installed(weights),
                    new QqLlama(weights));
            commands = new QqCommands(credentials.openId(), link.client, settings::printer,
                    () -> current == this && settings.enabled() && settings.qqCommandsEnabled()
                            && credentials.equals(settings.qq()),
                    id -> journal.claimQqCommand(credentials.appId(), id), ai, this::printerSnapshot, journal::recent,
                    journal::connectionHistory, journal::printerHistory);
            commands.start();
        }
    }

    private void stopCommands() {
        QqCommands previous = commands;
        commands = null;
        if (previous != null) previous.close();
    }

    private PrinterMonitor.Snapshot printerSnapshot(Settings.Printer expected) {
        PrinterMonitor running = monitor;
        return running == null ? null : running.snapshot(expected);
    }

    private String commandStatus() {
        QqCommands running = commands;
        return running == null ? "" : running.status();
    }

    private void deliver() {
        synchronized (DELIVERY_LOCK) {
            if (current != this) return;
            Settings.Qq qq = settings.verifiedQq();
            QqLink link = this.qq;
            if (qq == null || link == null || !link.credentials.equals(qq)) return;
            Settings.Printer selectedPrinter = printer;
            Journal.Pending pending = journal.next(selectedPrinter.scope(), qq);
            if (pending == null) return;
            if (current != this || !settings.enabled() || !selectedPrinter.equals(printer)
                    || !qq.equals(settings.verifiedQq())) return;
            try {
                link.client.send(pending.body());
                journal.sent(pending);
                deliveryNote = "最近一条通知已由 QQ 接收";
                AppLog.i(TAG, "QQ 通知已发送");
            } catch (QqClient.Failure e) {
                AppLog.w(TAG, e.retryable ? "QQ 通知投递失败，等待重试" : "QQ 通知投递被拒，已保留待发消息", e);
                if (e.retryable) {
                    journal.delay(pending);
                    deliveryNote = e.getMessage() + "，稍后重试";
                } else {
                    settings.setQqVerified(qq, false);
                    deliveryNote = e.getMessage() + "。待发消息已保存";
                }
            } catch (IOException e) {
                journal.delay(pending);
                deliveryNote = "QQ 暂时无法连接，待发消息已保存";
                AppLog.w(TAG, "QQ 通知发送失败，等待重试", e);
            }
        }
    }

    private Notification notification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "打印状态监听",
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent launch = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_monitor)
                .setContentTitle("U1 打印通知").setContentText("正在监听局域网打印机")
                .setContentIntent(launch).setOngoing(true).setOnlyAlertOnce(true).build();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW && level != TRIM_MEMORY_UI_HIDDEN) {
            QqCommands running = commands;
            if (running != null) {
                AppLog.i(TAG, "收到内存回收通知，释放端侧模型");
                running.unloadAi();
            }
        }
    }

    @Override public void onDestroy() {
        if (current == this) current = null;
        if (settings != null) settings.unregisterListener(printerChanged);
        stopCommands();
        if (rules != null) rules.close();
        if (monitor != null) monitor.close();
        if (sounds != null) sounds.stopEvents();
        if (delivery != null) delivery.shutdownNow();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        AppLog.i(TAG, "后台监听已停止");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        PrinterMonitor running = monitor;
        if (running != null) {
            PrinterMonitor.View view = running.status();
            writer.println("Moonraker connected=" + view.connected() + " synchronizedAt=" + view.synchronizedAt());
        }
        writer.println("QQ commands " + commandStatus());
    }

    private record QqLink(Settings.Qq credentials, QqClient client) {}
    record Status(PrinterMonitor.View printer, String deliveryNote, String commandStatus) {}
}
