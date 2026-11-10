package com.equationl.klippernoti;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.Button;

final class Buttons {
    private static final int BLUE = 0xFF2458BD;
    private static final int BORDER = 0xFFD9E3F0;
    private static final int[] DISABLED = {-android.R.attr.state_enabled};

    static Button create(Context context, String label, boolean primary, Runnable click) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTextColor(new ColorStateList(new int[][]{DISABLED, new int[]{}},
                new int[]{0xFF68788B, primary ? Color.WHITE : BLUE}));
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setMinHeight(dp(context, 46));
        button.setStateListAnimator(null);
        StateListDrawable fill = new StateListDrawable();
        fill.addState(DISABLED, shape(context, 0xFFEEF2F6, BORDER));
        fill.addState(new int[]{}, shape(context, primary ? BLUE : 0xFFEAF0FC, primary ? BLUE : BORDER));
        button.setBackground(new RippleDrawable(
                ColorStateList.valueOf(primary ? 0x55FFFFFF : 0x332458BD), fill,
                shape(context, Color.WHITE, Color.WHITE)));
        button.setOnClickListener(view -> click.run());
        return button;
    }

    private static GradientDrawable shape(Context context, int color, int border) {
        GradientDrawable result = new GradientDrawable();
        result.setColor(color);
        result.setCornerRadius(dp(context, 11));
        result.setStroke(dp(context, 1), border);
        return result;
    }

    private static int dp(Context context, int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    private Buttons() {}
}
