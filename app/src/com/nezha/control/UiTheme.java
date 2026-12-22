package com.nezha.control;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Unified OLED Dark Modern Theme & UI Component Factory (NezhaControl v2.7.0).
 * Pure Android SDK components + GradientDrawable (zero external dependencies).
 */
public final class UiTheme {

    public static final int COLOR_BG_PAGE = Color.parseColor("#0D1117");
    public static final int COLOR_BG_CARD = Color.parseColor("#161B22");
    public static final int COLOR_BG_ELEVATED = Color.parseColor("#1C222B");
    public static final int COLOR_BORDER = Color.parseColor("#262D38");
    public static final int COLOR_ACCENT = Color.parseColor("#4C9AFF");
    public static final int COLOR_GREEN = Color.parseColor("#2EA043");
    public static final int COLOR_AMBER = Color.parseColor("#D29922");
    public static final int COLOR_RED = Color.parseColor("#F85149");
    public static final int COLOR_TEXT_PRIMARY = Color.parseColor("#F0F6FC");
    public static final int COLOR_TEXT_SECONDARY = Color.parseColor("#8B949E");
    public static final int COLOR_DANGER_BG = Color.parseColor("#261214");

    private UiTheme() {
    }

    public static int dp(Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable roundedRect(Context ctx, int fillColor, int radiusDp, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(ctx, radiusDp));
        if (strokeColor != 0) {
            gd.setStroke(Math.max(1, dp(ctx, 1)), strokeColor);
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
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = dp(ctx, 12);
        card.setLayoutParams(lp);
        return card;
    }

    public static LinearLayout makeDangerCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        card.setBackground(roundedRect(ctx, COLOR_DANGER_BG, 16, COLOR_RED));
        return card;
    }

    public static TextView makeSectionHeader(Context ctx, String title) {
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextColor(COLOR_ACCENT);
        tv.setTextSize(13.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = dp(ctx, 8);
        tv.setLayoutParams(lp);
        return tv;
    }

    public static TextView makePillBadge(Context ctx, String text, int bgColor, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(11f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setBackground(roundedRect(ctx, bgColor, 999, 0));
        tv.setPadding(dp(ctx, 10), dp(ctx, 4), dp(ctx, 10), dp(ctx, 4));
        return tv;
    }

    public static View makeDivider(Context ctx) {
        View v = new View(ctx);
        v.setBackgroundColor(COLOR_BORDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(ctx, 1))
        );
        lp.topMargin = dp(ctx, 8);
        lp.bottomMargin = dp(ctx, 8);
        v.setLayoutParams(lp);
        return v;
    }

    public static Button makePillButton(Context ctx, String text, int fillColor, int textColor) {
        Button btn = new Button(ctx);
        btn.setAllCaps(false);
        btn.setText(text);
        btn.setTextColor(textColor);
        btn.setTextSize(13f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setBackground(roundedRect(ctx, fillColor, 12, fillColor == COLOR_BG_ELEVATED ? COLOR_BORDER : 0));
        btn.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));
        btn.setMinHeight(dp(ctx, 40));
        return btn;
    }

    public static Switch makeSwitchRow(
            Context ctx,
            LinearLayout parent,
            String title,
            String subtitle,
            boolean initialValue
    ) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(ctx, 6), 0, dp(ctx, 6));

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        );
        textLp.rightMargin = dp(ctx, 12);
        textCol.setLayoutParams(textLp);

        TextView titleTv = new TextView(ctx);
        titleTv.setText(title);
        titleTv.setTextColor(COLOR_TEXT_PRIMARY);
        titleTv.setTextSize(14.5f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        textCol.addView(titleTv);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView subTv = new TextView(ctx);
            subTv.setText(subtitle);
            subTv.setTextColor(COLOR_TEXT_SECONDARY);
            subTv.setTextSize(11.5f);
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

    public static LinearLayout makeCollapsibleSection(
            Context ctx,
            LinearLayout parent,
            String title,
            boolean defaultExpanded
    ) {
        LinearLayout wrapper = makeCard(ctx);
        TextView hdr = new TextView(ctx);
        hdr.setText((defaultExpanded ? "▾ " : "▸ ") + title);
        hdr.setTextColor(COLOR_ACCENT);
        hdr.setTextSize(13.5f);
        hdr.setTypeface(Typeface.DEFAULT_BOLD);
        hdr.setPadding(0, dp(ctx, 2), 0, dp(ctx, 4));
        wrapper.addView(hdr);

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setVisibility(defaultExpanded ? View.VISIBLE : View.GONE);
        wrapper.addView(content);

        hdr.setOnClickListener(v -> {
            boolean show = content.getVisibility() != View.VISIBLE;
            content.setVisibility(show ? View.VISIBLE : View.GONE);
            hdr.setText((show ? "▾ " : "▸ ") + title);
        });

        parent.addView(wrapper);
        return content;
    }
}
