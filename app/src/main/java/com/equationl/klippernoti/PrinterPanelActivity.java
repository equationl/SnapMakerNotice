package com.equationl.klippernoti;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PrinterPanelActivity extends Activity {
    private static final int INK = 0xFF10243C;
    private static final int MUTED = 0xFF52677E;
    private static final int BLUE = 0xFF2458BD;
    private static final String FAN_ACTION = "调节风扇";
    private static final String LIGHT_ACTION = "设置仓灯";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService requests = Executors.newSingleThreadExecutor();
    private final Runnable poll = () -> read(false);
    private Settings settings;
    private PrinterApi.Panel snapshot;
    private boolean visible;
    private boolean reading;
    private boolean manualRead;
    private String command;
    private TextView headline;
    private TextView job;
    private TextView metrics;
    private TextView temperatures;
    private TextView environment;
    private TextView fans;
    private LinearLayout otherAirflow;
    private TextView otherFans;
    private TextView update;
    private TextView notice;
    private ProgressBar progress;
    private Button refresh;
    private Button pause;
    private Button resume;
    private Button cancel;
    private Button light;
    private Button adjustFan;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        settings = new Settings(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0xFFF1F5FB);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            }
            return insets;
        });
        LinearLayout root = column(18);
        scroll.addView(root);
        add(root, Buttons.create(this, "‹ 返回通知首页", false, this::finish), 0);
        add(root, text("打印机面板", 28, INK, true), 14);
        add(root, text(settings.printer().url().toString(), 14, MUTED, false), 4);

        LinearLayout task = card(root, "当前任务");
        headline = text("正在读取…", 23, INK, true);
        add(task, headline, 7);
        job = text("", 14, MUTED, false);
        add(task, job, 4);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(BLUE));
        progress.setVisibility(View.GONE);
        add(task, progress, 8);
        metrics = text("", 15, INK, false);
        add(task, metrics, 7);
        update = text("", 13, MUTED, false);
        add(task, update, 6);

        LinearLayout controls = card(root, "任务操作");
        LinearLayout row = new LinearLayout(this);
        pause = Buttons.create(this, "暂停", true, () -> send(PrinterApi.Action.PAUSE, snapshot));
        resume = Buttons.create(this, "继续", true, () -> send(PrinterApi.Action.RESUME, snapshot));
        cancel = Buttons.create(this, "取消任务", false, this::confirmCancel);
        addButton(row, pause);
        addButton(row, resume);
        addButton(row, cancel);
        add(controls, row, 7);
        notice = text("", 13, MUTED, false);
        notice.setVisibility(View.GONE);
        add(controls, notice, 7);
        refresh = Buttons.create(this, "刷新数据", false, () -> read(true));
        LinearLayout navigation = new LinearLayout(this);
        addButton(navigation, refresh);
        addButton(navigation, Buttons.create(this, "打印历史", false, () ->
                startActivity(new Intent(this, PrinterHistoryActivity.class))));
        add(root, navigation, 10);

        LinearLayout airflow = card(root, "风扇 · 启停 / 输出 / 实测转速");
        fans = text("等待读取", 15, INK, false);
        fans.setLineSpacing(dp(5), 1);
        add(airflow, fans, 7);
        adjustFan = Buttons.create(this, FAN_ACTION, false, this::chooseFan);
        add(airflow, adjustFan, 9);

        LinearLayout chamber = card(root, "仓温与顶盖");
        environment = text("等待读取", 15, INK, false);
        environment.setLineSpacing(dp(5), 1);
        add(chamber, environment, 7);
        light = Buttons.create(this, "切换仓灯", false, this::toggleLight);
        add(chamber, light, 10);

        LinearLayout heat = card(root, "温度 · 实测 / 目标");
        temperatures = text("等待打印机数据", 15, INK, false);
        temperatures.setLineSpacing(dp(5), 1);
        add(heat, temperatures, 7);

        otherAirflow = card(root, "其他风扇");
        otherFans = text("", 15, INK, false);
        otherFans.setLineSpacing(dp(5), 1);
        add(otherAirflow, otherFans, 7);
        otherAirflow.setVisibility(View.GONE);
        setContentView(scroll);
        renderButtons();
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        read(snapshot == null);
    }

    @Override protected void onStop() {
        visible = false;
        handler.removeCallbacks(poll);
        super.onStop();
    }

    @Override protected void onDestroy() {
        requests.shutdownNow();
        super.onDestroy();
    }

    private void read(boolean manual) {
        if (!visible || reading || command != null) return;
        handler.removeCallbacks(poll);
        reading = true;
        manualRead = manual;
        renderButtons();
        Settings.Printer printer = settings.printer();
        requests.execute(() -> {
            PrinterApi.Panel data = null;
            String error = "";
            try {
                data = PrinterApi.readPanel(printer);
            } catch (IOException e) {
                error = e.getMessage();
            }
            PrinterApi.Panel result = data;
            String failure = error;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                reading = false;
                manualRead = false;
                render(result, failure);
                if (visible && command == null) handler.postDelayed(poll, 4000);
            });
        });
    }

    private void render(PrinterApi.Panel panel, String error) {
        snapshot = panel;
        if (panel == null) {
            headline.setText("打印机暂不可用");
            job.setText(error);
            metrics.setText("");
            update.setText("");
            temperatures.setText("等待打印机数据");
            progress.setVisibility(View.GONE);
        } else {
            headline.setText(panel.label() + (panel.progress() < 0 ? "" : "  ·  " + panel.progress() + "%"));
            job.setText(panel.filename() + (panel.detail().isEmpty() ? ""
                    : (panel.filename().isEmpty() ? "" : "\n") + panel.detail()));
            progress.setVisibility(panel.progress() < 0 ? View.GONE : View.VISIBLE);
            if (panel.progress() >= 0) progress.setProgress(panel.progress());
            String layer = panel.layers() > 0 ? (panel.layer() >= 0 ? panel.layer() : "—")
                    + " / " + panel.layers() : "—";
            metrics.setText("打印用时  " + duration(panel.duration()) + "     层数  " + layer);
            update.setText("最近刷新 " + DateFormat.format("HH:mm:ss", System.currentTimeMillis()));
            StringBuilder values = new StringBuilder();
            for (PrinterApi.Temperature temperature : panel.temperatures()) {
                if (values.length() > 0) values.append('\n');
                values.append(temperature.name());
                if (temperature.active()) values.append("（当前）");
                values.append("    ").append(String.format(Locale.getDefault(), "%.1f °C", temperature.current()));
                if (Double.isFinite(temperature.target())) {
                    values.append(String.format(Locale.getDefault(), "  /  %.1f °C", temperature.target()));
                }
            }
            temperatures.setText(values.length() == 0 ? "未返回温度数据" : values);
        }
        renderAccessories(panel == null ? null : panel.accessories());
        renderButtons();
    }

    private void renderAccessories(U1Accessories.Snapshot data) {
        if (data == null) {
            environment.setText("等待打印机数据");
            fans.setText("等待打印机数据");
            otherAirflow.setVisibility(View.GONE);
            return;
        }
        U1Accessories.Cover cover = data.cover();
        StringBuilder status = new StringBuilder("仓温  ").append(degrees(data.chamber()));
        status.append("\n顶盖组件  ").append(state(cover.connected(), "已连接", "未检测到"));
        if (Boolean.TRUE.equals(cover.connected())) {
            status.append(" · ").append(cover.modeLabel());
            if (cover.target() > 0) status.append("\n仓温目标  ").append(degrees(cover.target()));
            if (cover.limit() > 0) status.append("     警戒  ").append(degrees(cover.limit()));
        }
        status.append("\n盖板开合  固件未提供");
        status.append("\n仓灯  ").append(state(data.lightOn(), "开启", "关闭"));
        environment.setText(status);

        fans.setText(data.primaryFanLines());
        StringBuilder readings = new StringBuilder();
        for (U1Accessories.Reading reading : data.fans()) {
            if (U1Accessories.MAIN_FANS.contains(reading.fan())) continue;
            if (readings.length() > 0) readings.append('\n');
            readings.append(data.fanLine(reading.fan()));
        }
        otherFans.setText(readings);
        otherAirflow.setVisibility(readings.length() > 0 ? View.VISIBLE : View.GONE);
    }

    private static String degrees(double value) {
        return Double.isFinite(value) ? String.format(Locale.getDefault(), "%.1f °C", value) : "—";
    }

    private static String state(Boolean value, String on, String off) {
        return value == null ? "未报告" : value ? on : off;
    }

    private void renderButtons() {
        pause.setEnabled(canRun(PrinterApi.Action.PAUSE));
        resume.setEnabled(canRun(PrinterApi.Action.RESUME));
        cancel.setEnabled(canRun(PrinterApi.Action.CANCEL));
        pause.setText(PrinterApi.Action.PAUSE.label.equals(command) ? "暂停中…" : "暂停");
        resume.setText(PrinterApi.Action.RESUME.label.equals(command) ? "继续中…" : "继续");
        cancel.setText(PrinterApi.Action.CANCEL.label.equals(command) ? "提交中…" : "取消任务");
        refresh.setEnabled(!reading && command == null);
        refresh.setText(manualRead ? "读取中…" : "刷新数据");
        boolean ready = command == null && snapshot != null && snapshot.ready();
        Boolean on = snapshot == null ? null : snapshot.accessories().lightOn();
        light.setEnabled(ready && on != null);
        light.setText(LIGHT_ACTION.equals(command) ? "提交中…" : state(on, "关闭仓灯", "打开仓灯"));
        adjustFan.setEnabled(ready && snapshot.accessories().fans().stream()
                .anyMatch(reading -> snapshot.accessories().allows(reading.fan())));
        adjustFan.setText(FAN_ACTION.equals(command) ? "提交中…" : FAN_ACTION);
    }

    private boolean canRun(PrinterApi.Action action) {
        return command == null && snapshot != null && snapshot.allows(action);
    }

    private void confirmCancel() {
        if (!canRun(PrinterApi.Action.CANCEL)) return;
        PrinterApi.Panel expected = snapshot;
        new AlertDialog.Builder(this).setTitle("取消当前打印？")
                .setMessage("将结束这次打印任务。\n\n" + expected.filename())
                .setNegativeButton("保留任务", null)
                .setPositiveButton("确认取消打印", (dialog, which) -> send(PrinterApi.Action.CANCEL, expected)).show();
    }

    private void send(PrinterApi.Action action, PrinterApi.Panel expected) {
        if (expected == null || !expected.allows(action)) return;
        submit(action.label, printer -> PrinterApi.execute(printer, action, expected));
    }

    private void toggleLight() {
        Boolean on = snapshot == null ? null : snapshot.accessories().lightOn();
        if (on != null) submit(LIGHT_ACTION, printer -> PrinterApi.setLight(printer, !on));
    }

    private void chooseFan() {
        if (snapshot == null) return;
        U1Accessories.Snapshot data = snapshot.accessories();
        List<U1Accessories.Reading> adjustable = new ArrayList<>();
        for (U1Accessories.Reading reading : data.fans()) {
            if (data.allows(reading.fan())) adjustable.add(reading);
        }
        CharSequence[] choices = adjustable.stream()
                .map(reading -> reading.fan().label + " · " + reading.output() + "%")
                .toArray(CharSequence[]::new);
        new AlertDialog.Builder(this).setTitle(FAN_ACTION).setItems(choices, (dialog, which) ->
                editFan(adjustable.get(which))).setNegativeButton("关闭", null).show();
    }

    private void editFan(U1Accessories.Reading reading) {
        LinearLayout form = column(20);
        TextView output = text(reading.output() + "%", 20, INK, true);
        add(form, output, 0);
        SeekBar slider = new SeekBar(this);
        slider.setMax(100);
        slider.setProgress(reading.output());
        slider.setContentDescription("风量百分比");
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar view, int value, boolean fromUser) {
                output.setText(value + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar view) {}
            @Override public void onStopTrackingTouch(SeekBar view) {}
        });
        add(form, slider, 8);
        new AlertDialog.Builder(this).setTitle(reading.fan().label).setView(form)
                .setNegativeButton("返回", null)
                .setPositiveButton("应用", (dialog, which) ->
                        submit(FAN_ACTION, printer -> PrinterApi.setFan(printer, reading.fan(), slider.getProgress())))
                .show();
    }

    private void submit(String label, Command request) {
        if (!visible || command != null) return;
        command = label;
        notice.setVisibility(View.VISIBLE);
        notice.setText("正在提交" + label + "…");
        handler.removeCallbacks(poll);
        renderButtons();
        Settings.Printer printer = settings.printer();
        requests.execute(() -> {
            String feedback;
            try {
                request.send(printer);
                feedback = label + "指令已提交";
            } catch (IOException e) {
                feedback = e.getMessage() == null ? "指令未完成，请查看打印机状态" : e.getMessage();
            }
            String result = feedback;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                command = null;
                snapshot = null;
                notice.setText(result);
                Toast.makeText(this, result, Toast.LENGTH_SHORT).show();
                renderButtons();
                read(true);
            });
        });
    }

    private interface Command {
        void send(Settings.Printer printer) throws IOException;
    }

    private static String duration(double seconds) {
        if (!Double.isFinite(seconds) || seconds < 0) return "—";
        long minutes = (long) seconds / 60;
        return minutes >= 60 ? minutes / 60 + " 小时 " + minutes % 60 + " 分钟" : minutes + " 分钟";
    }

    private LinearLayout card(LinearLayout root, String title) {
        LinearLayout card = column(15);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.WHITE);
        background.setCornerRadius(dp(16));
        background.setStroke(dp(1), 0xFFD9E3F0);
        card.setBackground(background);
        add(card, text(title, 15, INK, true), 0);
        add(root, card, 13);
        return card;
    }

    private LinearLayout column(int padding) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        int space = dp(padding);
        column.setPadding(space, space, space, space);
        return column;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private void addButton(LinearLayout row, Button button) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() > 0) params.leftMargin = dp(6);
        row.addView(button, params);
    }

    private int dp(int size) {
        return Math.round(getResources().getDisplayMetrics().density * size);
    }
}
