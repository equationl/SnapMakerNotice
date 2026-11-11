package com.equationl.klippernoti;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

final class EventRuleViews {
    private static final int INK = 0xFF10243C;
    private static final int MUTED = 0xFF52677E;
    private static final int SURFACE = 0xFFF1F5FB;
    private static final int BORDER = 0xFFD9E3F0;
    private final Activity activity;

    EventRuleViews(Activity activity) {
        this.activity = activity;
    }

    LinearLayout screen() {
        LinearLayout root = column(0);
        root.setBackgroundColor(SURFACE);
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        activity.setContentView(root);
        return root;
    }

    LinearLayout scroll(LinearLayout root) {
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        LinearLayout content = column(18);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        return content;
    }

    LinearLayout column(int padding) {
        LinearLayout view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        int px = dp(padding);
        view.setPadding(px, px, px, px);
        return view;
    }

    LinearLayout card() {
        LinearLayout card = column(14);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.WHITE);
        background.setCornerRadius(dp(16));
        background.setStroke(dp(1), BORDER);
        card.setBackground(background);
        return card;
    }

    TextView heading(String value, int size) {
        TextView view = body(value);
        view.setTextSize(size);
        view.setTextColor(INK);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        return view;
    }

    TextView body(String value) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(14);
        view.setTextColor(MUTED);
        return view;
    }

    EditText field(LinearLayout form, String label, String value, int type, boolean multiline) {
        TextView caption = heading(label, 13);
        add(form, caption, 8);
        EditText input = new EditText(activity);
        input.setId(View.generateViewId());
        caption.setLabelFor(input.getId());
        input.setInputType(type);
        input.setSingleLine(!multiline);
        input.setText(value);
        input.setTextSize(16);
        add(form, input, 0);
        return input;
    }

    Spinner picker(LinearLayout form, String label, String[] choices) {
        TextView caption = heading(label, 13);
        add(form, caption, 8);
        Spinner input = new Spinner(activity, Spinner.MODE_DROPDOWN);
        input.setId(View.generateViewId());
        caption.setLabelFor(input.getId());
        input.setMinimumHeight(dp(48));
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, choices);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        input.setAdapter(adapter);
        add(form, input, 0);
        return input;
    }

    void onSelection(Spinner picker, Runnable changed) {
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int index, long id) {
                changed.run();
            }

            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
    }

    Button button(String label, boolean primary, Runnable click) {
        return Buttons.create(activity, label, primary, click);
    }

    LinearLayout pair(View left, View right) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams first = new LinearLayout.LayoutParams(0, -2, 1);
        first.setMarginEnd(dp(8));
        row.addView(left, first);
        row.addView(right, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }

    void add(LinearLayout parent, View view, int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(gap);
        parent.addView(view, params);
    }

    int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
