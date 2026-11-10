package com.equationl.klippernoti;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PrinterHistoryActivity extends Activity {
    private static final int INK = 0xFF10243C;
    private static final int MUTED = 0xFF52677E;
    private final ExecutorService requests = Executors.newSingleThreadExecutor();
    private Settings.Printer printer;
    private int page = 1;
    private boolean hasMore;
    private boolean busy;
    private Button previous;
    private Button refresh;
    private Button next;
    private TextView summary;
    private ScrollView scroll;
    private LinearLayout entries;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        printer = new Settings(this).printer();
        if (saved != null) page = saved.getInt("page", 1);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFF1F5FB);
        int margin = dp(18);
        root.setPadding(margin, margin, margin, margin);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(margin + bars.left, margin + bars.top, margin + bars.right, margin + bars.bottom);
            }
            return insets;
        });
        add(root, Buttons.create(this, "‹ 返回打印机面板", false, this::finish), 0);
        add(root, text("打印历史", 28, INK, true), 13);
        summary = text("", 14, MUTED, false);
        add(root, summary, 5);
        LinearLayout controls = new LinearLayout(this);
        previous = Buttons.create(this, "上一页", false, () -> load(page - 1));
        refresh = Buttons.create(this, "刷新", false, () -> load(page));
        next = Buttons.create(this, "下一页", true, () -> load(page + 1));
        for (Button button : new Button[]{previous, refresh, next}) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (controls.getChildCount() > 0) params.leftMargin = dp(6);
            controls.addView(button, params);
        }
        add(root, controls, 10);

        scroll = new ScrollView(this);
        entries = new LinearLayout(this);
        entries.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(entries);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        load(page);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", page);
    }

    @Override protected void onDestroy() {
        requests.shutdownNow();
        super.onDestroy();
    }

    private void load(int requested) {
        if (busy) return;
        busy = true;
        updateButtons();
        summary.setText("正在读取第 " + requested + " 页…");
        requests.execute(() -> {
            try {
                PrinterHistory.Page result = PrinterHistory.read(printer, requested);
                runOnUiThread(() -> showResult(result, ""));
            } catch (IOException e) {
                String error = e.getMessage();
                runOnUiThread(() -> showResult(null, error));
            }
        });
    }

    private void showResult(PrinterHistory.Page result, String error) {
        if (isFinishing() || isDestroyed()) return;
        busy = false;
        if (result == null) {
            summary.setText(error == null ? "读取失败，请刷新重试" : "读取失败 · " + error);
        } else {
            page = result.number();
            hasMore = result.hasMore();
            summary.setText(result.label() + " · " + result.entries().size() + " 条 · 最新在前");
            entries.removeAllViews();
            for (PrinterHistory.Entry entry : result.entries()) addEntry(entry);
            if (result.entries().isEmpty()) add(entries, text(result.emptyMessage(), 16, MUTED, false), 18);
            scroll.scrollTo(0, 0);
        }
        updateButtons();
    }

    private void updateButtons() {
        previous.setEnabled(!busy && page > 1);
        refresh.setEnabled(!busy);
        refresh.setText(busy ? "读取中…" : "刷新");
        next.setEnabled(!busy && hasMore);
    }

    private void addEntry(PrinterHistory.Entry entry) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(14);
        card.setPadding(padding, padding, padding, padding);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.WHITE);
        background.setCornerRadius(dp(16));
        background.setStroke(dp(1), 0xFFD9E3F0);
        card.setBackground(background);

        add(card, text(entry.name(180), 16, INK, true), 0);
        add(card, text(entry.status(), 14, INK, true), 6);
        StringBuilder detail = new StringBuilder();
        detailLine(detail, "开始", entry.startedAt());
        detailLine(detail, "结束", entry.endedAt());
        detailLine(detail, "打印用时", entry.printTime());
        detailLine(detail, "耗材长度", entry.filamentLength());
        if (detail.length() > 0) add(card, text(detail.toString(), 14, MUTED, false), 4);
        add(entries, card, 10);
    }

    private static void detailLine(StringBuilder text, String label, String value) {
        if (value.isEmpty()) return;
        if (text.length() > 0) text.append('\n');
        text.append(label).append("  ").append(value);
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

    private int dp(int size) {
        return Math.round(getResources().getDisplayMetrics().density * size);
    }
}
