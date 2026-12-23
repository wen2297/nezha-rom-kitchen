package com.nezha.control;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Compatibility delegate pointing 100% to {@link UiTheme} so all 11 NezhaControl
 * activities share one unified OLED Obsidian Eclipse palette, tinted Switch, and TopBar.
 */
public final class UiKit {

    public static final int COLOR_BG_PAGE = UiTheme.COLOR_BG_PAGE;
    public static final int COLOR_BG_CARD = UiTheme.COLOR_BG_CARD;
    public static final int COLOR_BG_ELEVATED = UiTheme.COLOR_BG_ELEVATED;
    public static final int COLOR_BORDER = UiTheme.COLOR_BORDER;
    public static final int COLOR_TEXT_PRIMARY = UiTheme.COLOR_TEXT_PRIMARY;
    public static final int COLOR_TEXT_SECONDARY = UiTheme.COLOR_TEXT_SECONDARY;
    public static final int COLOR_BLUE = UiTheme.COLOR_ACCENT;
    public static final int COLOR_CYAN = UiTheme.COLOR_ACCENT;
    public static final int COLOR_GREEN = UiTheme.COLOR_GREEN;
    public static final int COLOR_AMBER = UiTheme.COLOR_AMBER;
    public static final int COLOR_RED = UiTheme.COLOR_RED;
    public static final int COLOR_PILL_OFF = UiTheme.COLOR_BG_ELEVATED;

    private UiKit() {
    }

    public static int dp(Context ctx, int dp) {
        return UiTheme.dp(ctx, dp);
    }

    public static GradientDrawable roundedRect(Context ctx, int fillColor, int radiusDp, int strokeColor) {
        return UiTheme.roundedRect(ctx, fillColor, radiusDp, strokeColor);
    }

    public static LinearLayout makeCard(Context ctx) {
        return UiTheme.makeCard(ctx);
    }

    public static TextView makeSectionHeader(Context ctx, String title) {
        return UiTheme.makeSectionHeader(ctx, title);
    }

    public static View makeDivider(Context ctx) {
        return UiTheme.makeDivider(ctx);
    }

    public static Switch addSwitchRow(
            Context ctx,
            LinearLayout parent,
            String title,
            String subtitle,
            boolean initialValue
    ) {
        return UiTheme.makeSwitchRow(ctx, parent, title, subtitle, initialValue);
    }

    public static Button makePillButton(Context ctx, String label, int bgColor, int textColor) {
        return UiTheme.makePillButton(ctx, label, bgColor, textColor);
    }

    public static LinearLayout makeTopBar(Context ctx, String title, Runnable onBack) {
        return UiTheme.makeTopBar(ctx, title, onBack);
    }
}
