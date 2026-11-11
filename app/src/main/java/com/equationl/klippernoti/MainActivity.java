package com.equationl.klippernoti;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import okhttp3.HttpUrl;

public final class MainActivity extends Activity {
    private static final int INK = 0xFF10243C;
    private static final int MUTED = 0xFF52677E;
    private static final int BLUE = 0xFF2458BD;
    private static final int BORDER = 0xFFD9E3F0;
    private static final int SURFACE = 0xFFF1F5FB;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService requests = Executors.newSingleThreadExecutor();
    private Settings settings;
    private Journal journal;
    private SoundAlerts sounds;
    private LinearLayout content;
    private TextView status;
    private TextView statusDetail;
    private TextView address;
    private TextView qqStatus;
    private TextView qqNote;
    private TextView qqCommandStatus;
    private Switch qqCommandSwitch;
    private ProgressBar progress;
    private Button monitorButton;
    private Button printerTest;
    private Button qqTest;
    private Button soundPreview;
    private LinearLayout logs;
    private List<Journal.LogEntry> shownLogs;
    private boolean checkingQq;
    private boolean checkingPrinter;
    private long monitorChangedAt;

    private final Runnable refreshTask = new Runnable() {
        @Override public void run() {
            refresh();
            handler.postDelayed(this, 1200);
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        settings = new Settings(this);
        journal = Journal.get(this);
        sounds = SoundAlerts.get(this);
        createScreen();
    }

    @Override protected void onStart() {
        super.onStart();
        if (settings.enabled() && RelayService.status().printer() == null) {
            try {
                RelayService.start(this);
            } catch (IllegalStateException | SecurityException e) {
                message("启动监听", "系统暂时未允许后台启动，请点「启动监听」。");
            }
        }
        handler.post(refreshTask);
    }

    @Override protected void onStop() {
        handler.removeCallbacks(refreshTask);
        super.onStop();
    }

    @Override protected void onDestroy() {
        requests.shutdownNow();
        super.onDestroy();
    }

    private void createScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(SURFACE);
        scroll.setClipToPadding(false);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets system = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(system.left, system.top, system.right, system.bottom);
            }
            return insets;
        });
        content = column(18);
        scroll.addView(content);
        setContentView(scroll);

        TextView eyebrow = text("KLIPPERNOTI  /  打印监控", 12, BLUE, true);
        content.addView(eyebrow);
        TextView title = text("U1 打印通知", 29, INK, true);
        add(content, title, 4);
        add(content, text("局域网监听 · 腾讯 QQ 私聊", 14, MUTED, false), 3);

        LinearLayout live = card("监听状态");
        status = text("监听已停止", 23, INK, true);
        add(live, status, 8);
        statusDetail = text("", 14, MUTED, false);
        add(live, statusDetail, 4);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(BLUE));
        progress.setVisibility(View.GONE);
        add(live, progress, 8);
        monitorButton = button("启动监听", true, this::toggleMonitor);
        add(live, monitorButton, 12);

        LinearLayout printer = card("打印机");
        address = text("", 15, INK, false);
        add(printer, address, 6);
        LinearLayout printerButtons = row();
        printerTest = button("检查连接", false, this::testPrinter);
        pairButtons(printerButtons, button("配置地址", false, this::editPrinter), printerTest);
        add(printer, printerButtons, 8);
        add(printer, button("打开打印机面板", true, () ->
                startActivity(new Intent(this, PrinterPanelActivity.class))), 8);
        add(printer, button("事件管理", false, () ->
                startActivity(new Intent(this, EventRulesActivity.class))), 8);

        LinearLayout alerts = card("本机提示音");
        Switch enableSound = new Switch(this);
        enableSound.setText("打印事件播放提示音");
        enableSound.setChecked(settings.soundEnabled());
        enableSound.setOnCheckedChangeListener((view, enabled) -> {
            settings.setSoundEnabled(enabled);
            if (!enabled) sounds.stopEvents();
        });
        add(alerts, enableSound, 6);
        add(alerts, text("播放时媒体音量临时设为 80%，结束后恢复。", 13, MUTED, false), 5);
        soundPreview = button("试听提示音", false, this::previewSound);
        add(alerts, soundPreview, 8);

        LinearLayout qq = card("QQ 机器人");
        qqStatus = text("尚未配对", 15, MUTED, false);
        add(qq, qqStatus, 6);
        qqNote = text("", 13, MUTED, false);
        add(qq, qqNote, 4);
        LinearLayout qqButtons = row();
        qqTest = button("测试发送", false, this::testQq);
        pairButtons(qqButtons, button("扫码配对", true, this::pairQq), qqTest);
        add(qq, qqButtons, 10);
        add(qq, button("手动填写凭据", false, this::editQq), 5);
        qqCommandSwitch = new Switch(this);
        qqCommandSwitch.setText("接收 QQ 私聊指令");
        qqCommandSwitch.setMinHeight(dp(48));
        qqCommandSwitch.setChecked(settings.qqCommandsEnabled());
        qqCommandSwitch.setOnCheckedChangeListener((view, enabled) -> {
            settings.setQqCommandsEnabled(enabled);
            reloadQq();
            refresh();
        });
        add(qq, qqCommandSwitch, 7);
        qqCommandStatus = text("", 13, MUTED, false);
        add(qq, qqCommandStatus, 2);
        add(qq, button("查看 QQ 指令", false, () -> message("QQ 私聊指令", QqCommands.HELP)), 7);

        LinearLayout events = card("近期打印事件");
        logs = column(0);
        add(events, logs, 6);

        LinearLayout keepAlive = card("开机与锁屏");
        add(keepAlive, text("开启监听后，开机时会尝试恢复。小米手机可在应用信息里允许自启动，并将后台省电策略设为无限制。",
                14, MUTED, false), 7);
        add(keepAlive, button("打开应用系统设置", false, () ->
                startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())))), 8);
    }

    private void refresh() {
        RelayService.Status relay = RelayService.status();
        PrinterMonitor.View printer = relay.printer();
        boolean running = printer != null;
        boolean enabled = settings.enabled();
        boolean changing = enabled != running && monitorChangedAt != 0
                && SystemClock.elapsedRealtime() - monitorChangedAt < 5000;
        monitorButton.setEnabled(!changing);
        monitorButton.setText(changing ? enabled ? "正在启动…" : "正在停止…"
                : running ? "停止监听" : "启动监听");
        printerTest.setEnabled(!checkingPrinter);
        printerTest.setText(checkingPrinter ? "检查中…" : "检查连接");
        address.setText(settings.printer().url().toString());
        if (printer == null) {
            status.setText("监听已停止");
            statusDetail.setText("启动后持续接收 U1 状态变化");
            progress.setVisibility(View.GONE);
        } else {
            status.setText(printer.state() + (printer.progress() < 0 ? "" : "  ·  " + printer.progress() + "%"));
            String details = printer.filename();
            if (!printer.detail().isEmpty()) details += (details.isEmpty() ? "" : "\n") + printer.detail();
            if (printer.synchronizedAt() > 0) {
                details += (details.isEmpty() ? "" : "\n") + (printer.connected() ? "最近同步 " : "上次同步 ")
                        + DateFormat.format("HH:mm:ss", printer.synchronizedAt());
            }
            statusDetail.setText(details);
            progress.setVisibility(printer.progress() < 0 ? View.GONE : View.VISIBLE);
            if (printer.progress() >= 0) progress.setProgress(printer.progress());
        }
        boolean paired = settings.qq().configured();
        qqStatus.setText(!paired ? "尚未配对" : settings.qqVerified() ? "已通过主动发送测试" : "待测试发送");
        qqStatus.setTextColor(settings.qqVerified() ? 0xFF12624D : MUTED);
        qqTest.setEnabled(paired && !checkingQq);
        qqTest.setText(checkingQq ? "发送中…" : "测试发送");
        qqNote.setText(relay.deliveryNote().isEmpty()
                ? "用日常收件的 QQ 扫码，再点测试发送。" : relay.deliveryNote());
        qqCommandSwitch.setEnabled(paired);
        String commandStatus = !paired ? "配对后可接收指令" : !settings.qqCommandsEnabled() ? "QQ 指令已关闭"
                : !running ? "启动监听后连接 QQ 网关"
                : relay.commandStatus().isEmpty() ? "正在连接 QQ 网关" : relay.commandStatus();
        qqCommandStatus.setText(commandStatus);
        showLogs(journal.recent(settings.printer().scope()));
    }

    private void showLogs(List<Journal.LogEntry> entries) {
        if (entries.equals(shownLogs)) return;
        shownLogs = entries;
        logs.removeAllViews();
        if (entries.isEmpty()) {
            add(logs, text("暂无新事件", 14, MUTED, false), 4);
            return;
        }
        for (Journal.LogEntry entry : entries) {
            String time = DateFormat.format("MM-dd HH:mm", entry.time()).toString();
            TextView item = text(entry.title() + "   ·   " + (entry.sent() ? "已发送" : "待发送")
                    + "\n" + time, 14, INK, false);
            item.setPadding(dp(10), dp(9), dp(10), dp(9));
            item.setBackground(shape(SURFACE, BORDER, 11));
            item.setOnClickListener(view -> message(entry.title(), entry.body()));
            add(logs, item, 7);
        }
    }

    private void toggleMonitor() {
        if (RelayService.status().printer() != null) {
            monitorChangedAt = SystemClock.elapsedRealtime();
            settings.setEnabled(false);
            RelayService.stop(this);
        } else if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        } else {
            startMonitor();
        }
        refresh();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == 1) startMonitor();
    }

    private void startMonitor() {
        monitorChangedAt = SystemClock.elapsedRealtime();
        settings.setEnabled(true);
        try {
            RelayService.start(this);
        } catch (IllegalStateException | SecurityException e) {
            settings.setEnabled(false);
            message("启动监听失败", "请在应用处于前台时重试，并检查系统后台运行设置。");
        }
        refresh();
    }

    private void editPrinter() {
        Settings.Printer current = settings.printer();
        LinearLayout form = column(18);
        EditText url = field(form, "Fluidd 地址", current.url().toString(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText key = field(form, "Moonraker API Key（可选）", current.apiKey(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        add(form, button("自动扫描局域网", true, () -> scanPrinter(url, key, current)), 10);
        AlertDialog dialog = formDialog("配置 U1", form);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                HttpUrl next = Settings.printerUrl(value(url));
                String apiKey = value(key);
                if (!next.equals(current.url()) && apiKey.equals(current.apiKey())) apiKey = "";
                settings.savePrinter(next.toString(), apiKey);
                if (settings.enabled() && !current.equals(settings.printer())) RelayService.start(this);
                dialog.dismiss();
                refresh();
                Toast.makeText(this, "打印机配置已保存", Toast.LENGTH_SHORT).show();
            } catch (IllegalArgumentException e) {
                url.setError(e.getMessage());
            } catch (IllegalStateException | SecurityException e) {
                settings.savePrinter(current.url().toString(), current.apiKey());
                message("切换失败", "系统暂时未允许重连，请重试。");
            }
        });
    }

    private void scanPrinter(EditText url, EditText key, Settings.Printer current) {
        LinearLayout body = column(18);
        TextView label = text("正在检查本机所在的局域网…", 15, MUTED, false);
        body.addView(label);
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        add(body, bar, 8);
        ScrollView list = new ScrollView(this);
        LinearLayout results = column(0);
        list.addView(results);
        body.addView(list, new LinearLayout.LayoutParams(-1, dp(195)));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("查找打印机")
                .setView(body).setNegativeButton("关闭", null).show();
        HttpUrl preferred;
        try {
            preferred = Settings.printerUrl(value(url));
        } catch (IllegalArgumentException ignored) {
            preferred = current.url();
        }
        HttpUrl endpoint = preferred;
        Future<?> task = requests.submit(() -> {
            try {
                LanDiscovery.scan(this, endpoint, (completed, total, candidate) -> runOnUiThread(() -> {
                    if (!dialog.isShowing()) return;
                    bar.setIndeterminate(false);
                    bar.setMax(total);
                    bar.setProgress(completed);
                    if (candidate != null) {
                        String name = candidate.url().toString() + "\nMoonraker " + candidate.version()
                                + (candidate.ready() ? " · 已连接" : "");
                        Button pick = button(name, false, () -> {
                            url.setText(candidate.url().toString());
                            if (!candidate.url().equals(current.url())) key.setText("");
                            dialog.dismiss();
                        });
                        add(results, pick, 6);
                    }
                    int count = results.getChildCount();
                    label.setText(completed < total ? "扫描中 " + completed + " / " + total + " · 已找到 " + count + " 台"
                            : count == 0 ? "未找到可直接访问的打印机，可返回手动输入地址。"
                            : "找到 " + count + " 台打印机，点击地址使用。");
                }));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                runOnUiThread(() -> {
                    if (dialog.isShowing()) {
                        bar.setVisibility(View.GONE);
                        label.setText(e.getMessage());
                    }
                });
            }
        });
        dialog.setOnDismissListener(ignored -> task.cancel(true));
    }

    private void testPrinter() {
        if (checkingPrinter) return;
        checkingPrinter = true;
        refresh();
        Settings.Printer printer = settings.printer();
        requests.execute(() -> {
            String title;
            String content;
            try {
                PrinterMonitor.View view = PrinterMonitor.check(printer);
                String label = view.state() + (view.progress() < 0 ? "" : " · " + view.progress() + "%");
                title = view.connected() ? "打印机连接正常" : "Moonraker 可访问";
                content = view.connected() ? label + "\n" + view.detail() : view.detail();
            } catch (IOException e) {
                title = "连接 U1 失败";
                content = "请检查 Fluidd 地址、Wi-Fi 和 Moonraker 访问权限。";
            }
            String heading = title;
            String note = content;
            runOnUiThread(() -> {
                checkingPrinter = false;
                if (!isDestroyed()) {
                    refresh();
                    message(heading, note);
                }
            });
        });
    }

    private void previewSound() {
        PrintEvents.Kind[] kinds = PrintEvents.Kind.values();
        String[] labels = new String[kinds.length];
        for (int i = 0; i < kinds.length; i++) {
            labels[i] = kinds[i] == PrintEvents.Kind.COMPLETED
                    ? "打印完成 · A1 mini 旋律" : kinds[i].label;
        }
        new AlertDialog.Builder(this).setTitle("试听提示音").setItems(labels, (dialog, which) -> {
            soundPreview.setEnabled(false);
            soundPreview.setText("试听中…");
            sounds.preview(kinds[which], error -> {
                if (isDestroyed()) return;
                soundPreview.setEnabled(true);
                soundPreview.setText("试听提示音");
                Toast.makeText(this, error.isEmpty() ? "试听完成，媒体音量已恢复" : error, Toast.LENGTH_SHORT).show();
            });
        }).setNegativeButton("关闭", null).show();
    }

    private void editQq() {
        Settings.Qq current = settings.qq();
        LinearLayout form = column(18);
        EditText id = field(form, "AppID", current.appId(), InputType.TYPE_CLASS_TEXT);
        EditText secret = field(form, "AppSecret", current.secret(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText recipient = field(form, "收件人 OpenID", current.openId(), InputType.TYPE_CLASS_TEXT);
        AlertDialog dialog = formDialog("配置 QQ 凭据", form);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                settings.saveQq(new Settings.Qq(value(id), value(secret), value(recipient)));
                dialog.dismiss();
                reloadQq();
                refresh();
            } catch (IllegalArgumentException e) {
                recipient.setError(e.getMessage());
            }
        });
    }

    private void pairQq() {
        LinearLayout body = column(18);
        TextView instruction = text("正在向腾讯申请二维码…", 15, MUTED, false);
        body.addView(instruction);
        ImageView qr = new ImageView(this);
        qr.setContentDescription("腾讯 QQ 机器人配对二维码");
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qr.setVisibility(View.GONE);
        LinearLayout.LayoutParams image = new LinearLayout.LayoutParams(-1, dp(238));
        image.topMargin = dp(12);
        body.addView(qr, image);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("配对 QQ 机器人")
                .setView(body).setNegativeButton("关闭", null).show();
        Future<?> task = requests.submit(() -> {
            try {
                QqPairing.Task pairing = QqPairing.create();
                Bitmap code = qrBitmap(pairing.url);
                runOnUiThread(() -> {
                    if (dialog.isShowing()) {
                        instruction.setText("用日常手机的 QQ 扫码，按腾讯页面提示创建或绑定机器人。");
                        qr.setImageBitmap(code);
                        qr.setVisibility(View.VISIBLE);
                    }
                });
                long expires = SystemClock.elapsedRealtime() + 240_000;
                while (!Thread.currentThread().isInterrupted() && SystemClock.elapsedRealtime() < expires) {
                    Settings.Qq qq = QqPairing.poll(pairing);
                    if (qq != null) {
                        runOnUiThread(() -> {
                            if (dialog.isShowing()) {
                                settings.saveQq(qq);
                                dialog.dismiss();
                                reloadQq();
                                refresh();
                                message("QQ 配对完成", "点「测试发送」，确认机器人能主动发消息到你的 QQ。");
                            }
                        });
                        return;
                    }
                    Thread.sleep(2000);
                }
                if (!Thread.currentThread().isInterrupted()) throw new IOException("二维码已过期，请重新配对");
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                showPairingError(dialog, qr, instruction, e.getMessage());
            } catch (GeneralSecurityException | WriterException | IllegalArgumentException e) {
                showPairingError(dialog, qr, instruction, "配对结果格式异常，请重试或手动填写凭据。");
            }
        });
        dialog.setOnDismissListener(ignored -> task.cancel(true));
    }

    private void showPairingError(AlertDialog dialog, ImageView image, TextView label, String error) {
        runOnUiThread(() -> {
            if (dialog.isShowing()) {
                image.setVisibility(View.GONE);
                label.setText(error == null ? "连接腾讯配对服务失败，请重试。" : error);
            }
        });
    }

    private void testQq() {
        Settings.Qq qq = settings.qq();
        if (!qq.configured() || checkingQq) return;
        checkingQq = true;
        refresh();
        requests.execute(() -> {
            String result;
            try {
                new QqClient(qq).send("【U1】QQ 主动通知测试\n来自闲置安卓的打印通知服务。");
                settings.setQqVerified(qq, true);
                result = "腾讯已接收这条测试消息。请在日常 QQ 的机器人会话里确认收到。";
            } catch (QqClient.Failure e) {
                settings.setQqVerified(qq, false);
                result = e.getMessage();
            } catch (IOException e) {
                result = "暂时无法连接腾讯，请检查手机网络后重试。";
            }
            String note = result;
            runOnUiThread(() -> {
                checkingQq = false;
                if (!isDestroyed()) {
                    refresh();
                    message("QQ 主动发送测试", note);
                }
            });
        });
    }

    private void reloadQq() {
        if (!settings.enabled()) return;
        try {
            RelayService.start(this);
        } catch (IllegalStateException | SecurityException e) {
            Toast.makeText(this, "系统暂时未允许重连，请重新打开应用", Toast.LENGTH_SHORT).show();
        }
    }

    private static Bitmap qrBitmap(String url) throws WriterException {
        BitMatrix matrix = new MultiFormatWriter().encode(url, BarcodeFormat.QR_CODE, 600, 600);
        int[] pixels = new int[600 * 600];
        for (int y = 0; y < 600; y++) {
            for (int x = 0; x < 600; x++) pixels[y * 600 + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
        }
        return Bitmap.createBitmap(pixels, 600, 600, Bitmap.Config.ARGB_8888);
    }

    private AlertDialog formDialog(String title, LinearLayout form) {
        return new AlertDialog.Builder(this).setTitle(title).setView(form)
                .setNegativeButton("取消", null).setPositiveButton("保存", null).show();
    }

    private void message(String title, String body) {
        if (!isFinishing() && !isDestroyed()) {
            new AlertDialog.Builder(this).setTitle(title).setMessage(body).setPositiveButton("确定", null).show();
        }
    }

    private EditText field(LinearLayout form, String label, String text, int type) {
        add(form, text(label, 13, MUTED, true), 8);
        EditText input = new EditText(this);
        input.setText(text);
        input.setInputType(type);
        input.setSingleLine(true);
        input.setTextSize(15);
        input.setContentDescription(label);
        form.addView(input, new LinearLayout.LayoutParams(-1, -2));
        return input;
    }

    private static String value(EditText input) {
        return input.getText().toString().trim();
    }

    private LinearLayout card(String heading) {
        LinearLayout card = column(15);
        card.setBackground(shape(Color.WHITE, BORDER, 17));
        card.addView(text(heading, 15, INK, true));
        add(content, card, 13);
        return card;
    }

    private Button button(String label, boolean primary, Runnable click) {
        return Buttons.create(this, label, primary, click);
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private GradientDrawable shape(int fill, int border, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), border);
        return drawable;
    }

    private LinearLayout column(int padding) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pixels = dp(padding);
        layout.setPadding(pixels, pixels, pixels, pixels);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private void pairButtons(LinearLayout row, Button left, Button right) {
        LinearLayout.LayoutParams first = new LinearLayout.LayoutParams(0, -2, 1);
        first.rightMargin = dp(8);
        row.addView(left, first);
        row.addView(right, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
