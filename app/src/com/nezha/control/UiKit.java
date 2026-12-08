package com.nezha.control;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Shared dark HyperOS-styled UI factory helpers for NezhaControl activities.
 */
public final class UiKit {

    public static final int COLOR_BG_PAGE = Color.parseColor("#0E1117");
    public static final int COLOR_BG_CARD = Color.parseColor("#171C26");
    public static final int COLOR_BG_ELEVATED = Color.parseColor("#1F2634");
    public static final int COLOR_BORDER = Color.parseColor("#2A3346");
    public static final int COLOR_TEXT_PRIMARY = Color.parseColor("#F2F5FA");
    public static final int COLOR_TEXT_SECONDARY = Color.parseColor("#99A6BE");
    public static final int COLOR_BLUE = Color.parseColor("#3B82F6");
    public static final int COLOR_CYAN = Color.parseColor("#22D3EE");
    public static final int COLOR_GREEN = Color.parseColor("#22C55E");
    public static final int COLOR_AMBER = Color.parseColor("#F59E0B");
    public static final int COLOR_RED = Color.parseColor("#EF4444");
    public static final int COLOR_PILL_OFF = Color.parseColor("#242C3D");

    private UiKit() {
    }

    public static int dp(Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable roundedRect(Context ctx, int fillColor, int radiusDp, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(ctx, radiusDp));
        if (strokeColor != 0) {
            gd.setStroke(dp(ctx, 1), strokeColor);
        }
        return gd;
    }

    public static LinearLayout makeCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedRect(ctx, COLOR_BG_CARD, 16, COLOR_BORDER));
        int p = dp(ctx, 16);
        card.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = dp(ctx, 14);
        card.setLayoutParams(lp);
        return card;
    }

    public static TextView makeSectionHeader(Context ctx, String title) {
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextColor(COLOR_CYAN);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = dp(ctx, 10);
        tv.setLayoutParams(lp);
        return tv;
    }

    public static View makeDivider(Context ctx) {
        View v = new View(ctx);
        v.setBackgroundColor(COLOR_BORDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(ctx, 1))
        );
        lp.topMargin = dp(ctx, 10);
        lp.bottomMargin = dp(ctx, 10);
        v.setLayoutParams(lp);
        return v;
    }

    public static Switch addSwitchRow(
            Context ctx,
            LinearLayout parent,
            String title,
            String subtitle,
            boolean initialValue
    ) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(ctx, 4), 0, dp(ctx, 4));

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        );
        textLp.rightMargin = dp(ctx, 12);
        textCol.setLayoutParams(textLp);

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextColor(COLOR_TEXT_PRIMARY);
        titleTv.setTextSize(15f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        textCol.addView(titleTv);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView subTv = new TextView(ctx);
            subTv.setText(subtitle);
            subTv.setTextColor(COLOR_TEXT_SECONDARY);
            subTv.setTextSize(12f);
            subTv.setPadding(0, dp(ctx, 2), 0, 0);
            textCol.addView(subTv);
        }

        Switch sw = new Switch(ctx);
        sw.setChecked(initialValue);

        row.addView(textCol);
        row.addView(sw);
        parent.addView(row);
        return sw;
    }

    public static Button makePillButton(Context ctx, String label, int bgColor, int textColor) {
        Button btn = new Button(ctx);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(13f);
        btn.setTextColor(textColor);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setBackground(roundedRect(ctx, bgColor, 10, 0));
        btn.setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8));
        btn.setMinHeight(dp(ctx, 38));
        btn.setMinimumHeight(dp(ctx, 38));
        return btn;
    }

    public static LinearLayout makeTopBar(Context ctx, String title, Runnable onBack) {
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(COLOR_BG_CARD);
        bar.setPadding(dp(ctx, 12), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14));

        Button backBtn = makePillButton(ctx, "← 返回", COLOR_PILL_OFF, COLOR_TEXT_PRIMARY);
        backBtn.setOnClickListener(v -> onBack.run());
        bar.addView(backBtn);

        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextColor(COLOR_TEXT_PRIMARY);
        tv.setTextSize(17f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(ctx, 12), 0, 0, 0);
        bar.addView(tv);
        return bar;
    }
}
