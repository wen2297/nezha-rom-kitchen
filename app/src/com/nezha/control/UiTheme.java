package com.nezha.control;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Unified OLED Obsidian Eclipse Theme & UI Component Factory (NezhaControl v2.8.0).
 * Pure Android SDK components + GradientDrawable (zero external heavy UI dependencies).
 */
public final class UiTheme {

    // OLED Obsidian Eclipse Palette (harmonized with Dark Eclipse boot animation)
    public static final int COLOR_BG_PAGE = Color.parseColor("#06080D");
    public static final int COLOR_BG_SUNKEN = Color.parseColor("#0B0F17");
    public static final int COLOR_BG_CARD = Color.parseColor("#10151F");
    public static final int COLOR_BG_ELEVATED = Color.parseColor("#182030");
    public static final int COLOR_BORDER = Color.parseColor("#243044");
    public static final int COLOR_ACCENT = Color.parseColor("#58A6FF");
    public static final int COLOR_CYAN = Color.parseColor("#38BDF8");
    public static final int COLOR_GREEN = Color.parseColor("#2EA043");
    public static final int COLOR_AMBER = Color.parseColor("#D29922");
    public static final int COLOR_RED = Color.parseColor("#F85149");
    public static final int COLOR_TEXT_PRIMARY = Color.parseColor("#F0F6FC");
    public static final int COLOR_TEXT_SECONDARY = Color.parseColor("#8B98AD");
    public static final int COLOR_DANGER_BG = Color.parseColor("#220F13");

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

    public static void styleSwitch(Switch sw) {
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{-android.R.attr.state_checked}
        };
        sw.setThumbTintList(new ColorStateList(states, new int[]{
                Color.WHITE,
                Color.parseColor("#94A3B8")
        }));
        sw.setTrackTintList(new ColorStateList(states, new int[]{
                COLOR_ACCENT,
                Color.parseColor("#293548")
        }));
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
        tv.setLetterSpacing(0.02f);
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
        tv.setBackground(roundedRect(ctx, bgColor, 999, bgColor == COLOR_BG_ELEVATED ? COLOR_BORDER : 0));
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
        lp.topMargin = dp(ctx, 10);
        lp.bottomMargin = dp(ctx, 10);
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
        int border = (fillColor == COLOR_BG_ELEVATED || fillColor == COLOR_BG_SUNKEN) ? COLOR_BORDER : 0;
        btn.setBackground(roundedRect(ctx, fillColor, 12, border));
        btn.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));
        btn.setMinHeight(dp(ctx, 40));
        btn.setMinimumHeight(dp(ctx, 40));
        btn.setStateListAnimator(null);
        return btn;
    }

    public static EditText makeStyledInput(Context ctx, String hint) {
        EditText et = new EditText(ctx);
        et.setSingleLine(true);
        et.setHint(hint);
        et.setTextColor(COLOR_TEXT_PRIMARY);
        et.setHintTextColor(COLOR_TEXT_SECONDARY);
        et.setTextSize(13.5f);
        et.setBackground(roundedRect(ctx, COLOR_BG_SUNKEN, 12, COLOR_BORDER));
        int ph = dp(ctx, 12);
        int pv = dp(ctx, 10);
        et.setPadding(ph, pv, ph, pv);
        return et;
    }

    public static LinearLayout makeTopBar(Context ctx, String title, Runnable onBack) {
        return makeTopBar(ctx, title, null, onBack);
    }

    public static LinearLayout makeTopBar(Context ctx, String title, String subtitle, Runnable onBack) {
        LinearLayout wrapper = new LinearLayout(ctx);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setBackgroundColor(COLOR_BG_CARD);

        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(ctx, 12), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));

        if (onBack != null) {
            Button backBtn = makePillButton(ctx, "← 返回", COLOR_BG_ELEVATED, COLOR_TEXT_PRIMARY);
            backBtn.setMinHeight(dp(ctx, 34));
            backBtn.setMinimumHeight(dp(ctx, 34));
            backBtn.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));
            backBtn.setOnClickListener(v -> onBack.run());
            bar.addView(backBtn);
        }

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setPadding(dp(ctx, onBack != null ? 12 : 2), 0, 0, 0);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextColor(COLOR_TEXT_PRIMARY);
        tv.setTextSize(16.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        titleCol.addView(tv);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = new TextView(ctx);
            sub.setText(subtitle);
            sub.setTextColor(COLOR_TEXT_SECONDARY);
            sub.setTextSize(11.5f);
            titleCol.addView(sub);
        }

        bar.addView(titleCol);
        wrapper.addView(bar);

        View hairline = new View(ctx);
        hairline.setBackgroundColor(COLOR_BORDER);
        hairline.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(ctx, 1))
        ));
        wrapper.addView(hairline);
        return wrapper;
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
        styleSwitch(sw);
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
        hdr.setText((defaultExpanded ? "▾  " : "▸  ") + title);
        hdr.setTextColor(COLOR_ACCENT);
        hdr.setTextSize(13.5f);
        hdr.setTypeface(Typeface.DEFAULT_BOLD);
        hdr.setPadding(0, dp(ctx, 2), 0, dp(ctx, 4));
        wrapper.addView(hdr);

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(ctx, 6), 0, 0);
        content.setVisibility(defaultExpanded ? View.VISIBLE : View.GONE);
        wrapper.addView(content);

        hdr.setOnClickListener(v -> {
            boolean show = content.getVisibility() != View.VISIBLE;
            content.setVisibility(show ? View.VISIBLE : View.GONE);
            hdr.setText((show ? "▾  " : "▸  ") + title);
        });

        parent.addView(wrapper);
        return content;
    }

    /**
     * Recessed capsule segmented selector (replaces repetitive rows of loose pill buttons
     * and eliminates duplicate highlight*() loops).
     */
    public static final class SegmentedGroup {
        public interface OnSegmentSelectedListener {
            void onSelected(int index);
        }

        public final LinearLayout container;
        private final Context mCtx;
        private final Button[] mButtons;
        private final int mActiveColor;

        public SegmentedGroup(
                Context ctx,
                String[] labels,
                int activeColor,
                OnSegmentSelectedListener listener
        ) {
            mCtx = ctx;
            mActiveColor = activeColor;
            container = new LinearLayout(ctx);
            container.setOrientation(LinearLayout.HORIZONTAL);
            container.setBackground(roundedRect(ctx, COLOR_BG_SUNKEN, 12, COLOR_BORDER));
            int pad = dp(ctx, 3);
            container.setPadding(pad, pad, pad, pad);

            mButtons = new Button[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                Button b = new Button(ctx);
                b.setAllCaps(false);
                b.setText(labels[i]);
                b.setTextSize(labels.length >= 4 ? 11.5f : 12.5f);
                b.setTypeface(Typeface.DEFAULT_BOLD);
                b.setMinHeight(dp(ctx, 34));
                b.setMinimumHeight(dp(ctx, 34));
                b.setPadding(dp(ctx, 6), dp(ctx, 5), dp(ctx, 6), dp(ctx, 5));
                b.setStateListAnimator(null);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                );
                if (i > 0) lp.leftMargin = dp(ctx, 3);
                b.setLayoutParams(lp);
                b.setOnClickListener(v -> {
                    if (listener != null) listener.onSelected(idx);
                });
                mButtons[i] = b;
                container.addView(b);
            }
            selectIndex(0);
        }

        public void selectIndex(int activeIndex) {
            for (int i = 0; i < mButtons.length; i++) {
                boolean on = (i == activeIndex);
                mButtons[i].setBackground(roundedRect(
                        mCtx,
                        on ? mActiveColor : Color.TRANSPARENT,
                        9,
                        0
                ));
                mButtons[i].setTextColor(on ? Color.WHITE : COLOR_TEXT_SECONDARY);
            }
        }
    }

    public static LinearLayout makeNavRowCard(
            Context ctx,
            int iconRes,
            int iconTint,
            String title,
            String subtitle,
            View.OnClickListener onClick
    ) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(roundedRect(ctx, COLOR_BG_CARD, 16, COLOR_BORDER));
        int p = dp(ctx, 14);
        row.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = dp(ctx, 10);
        row.setLayoutParams(lp);

        android.widget.ImageView iv = new android.widget.ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setColorFilter(iconTint);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(ctx, 22), dp(ctx, 22));
        ilp.rightMargin = dp(ctx, 12);
        iv.setLayoutParams(ilp);
        row.addView(iv);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextColor(COLOR_TEXT_PRIMARY);
        t.setTextSize(14f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = new TextView(ctx);
            s.setText(subtitle);
            s.setTextColor(COLOR_TEXT_SECONDARY);
            s.setTextSize(11.5f);
            s.setPadding(0, dp(ctx, 2), 0, 0);
            col.addView(s);
        }
        row.addView(col);

        TextView chev = new TextView(ctx);
        chev.setText("›");
        chev.setTextColor(COLOR_TEXT_SECONDARY);
        chev.setTextSize(20f);
        chev.setPadding(dp(ctx, 6), 0, dp(ctx, 2), 0);
        row.addView(chev);

        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(onClick);
        return row;
    }

    public static final class QuickToggleTile {
        public final LinearLayout view;
        private final Context mCtx;
        private final android.widget.ImageView mIcon;
        private final View mDot;
        private final TextView mSub;
        private final int mActiveColor;

        public QuickToggleTile(Context ctx, int iconRes, String title, String offSub, int activeColor, View.OnClickListener onClick) {
            mCtx = ctx;
            mActiveColor = activeColor;
            view = new LinearLayout(ctx);
            view.setOrientation(LinearLayout.VERTICAL);
            view.setBackground(roundedRect(ctx, COLOR_BG_CARD, 18, COLOR_BORDER));
            int p = dp(ctx, 14);
            view.setPadding(p, p, p, p);

            LinearLayout top = new LinearLayout(ctx);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            mIcon = new android.widget.ImageView(ctx);
            mIcon.setImageResource(iconRes);
            mIcon.setColorFilter(COLOR_TEXT_SECONDARY);
            mIcon.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, 22), dp(ctx, 22)));
            top.addView(mIcon);

            View spacer = new View(ctx);
            spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
            top.addView(spacer);

            mDot = new View(ctx);
            mDot.setBackground(roundedRect(ctx, COLOR_BORDER, 999, 0));
            mDot.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, 8), dp(ctx, 8)));
            top.addView(mDot);
            view.addView(top);

            TextView tvTitle = new TextView(ctx);
            tvTitle.setText(title);
            tvTitle.setTextColor(COLOR_TEXT_PRIMARY);
            tvTitle.setTextSize(14f);
            tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
            tvTitle.setPadding(0, dp(ctx, 12), 0, dp(ctx, 2));
            view.addView(tvTitle);

            mSub = new TextView(ctx);
            mSub.setText(offSub);
            mSub.setTextColor(COLOR_TEXT_SECONDARY);
            mSub.setTextSize(11.5f);
            view.addView(mSub);

            view.setClickable(true);
            view.setFocusable(true);
            view.setOnClickListener(onClick);
        }

        public void setActive(boolean active, String subtitle) {
            int tint = active ? mActiveColor : COLOR_TEXT_SECONDARY;
            view.setBackground(roundedRect(mCtx, active ? COLOR_BG_ELEVATED : COLOR_BG_CARD, 18, active ? mActiveColor : COLOR_BORDER));
            mIcon.setColorFilter(tint);
            mDot.setBackground(roundedRect(mCtx, active ? mActiveColor : Color.TRANSPARENT, 999, 0));
            mSub.setText(subtitle);
            mSub.setTextColor(active ? tint : COLOR_TEXT_SECONDARY);
        }
    }
}
