package com.nezha.control;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.nezha.control.tiles.TileHelper;

/**
 * Dedicated Quick Settings Tile Manager page (keeps MainActivity Tab 1 airy and clean).
 * Uses MainActivity.QS_TILE_* as Single Source of Truth.
 */
public class TileManagerActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(UiTheme.COLOR_BG_PAGE);
        getWindow().setNavigationBarColor(UiTheme.COLOR_BG_SUNKEN);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(UiTheme.COLOR_BG_PAGE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = UiTheme.dp(this, 16);
        root.setPadding(p, p, p, p);

        TextView title = new TextView(this);
        title.setText("控制中心快捷磁磚");
        title.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        title.setTextSize(20f);
        title.setPadding(0, 0, 0, UiTheme.dp(this, 4));
        root.addView(title);

        TextView desc = new TextView(this);
        desc.setText("點擊任一磁磚即可透過系統原生對話框釘選至下拉控制中心（共 16 顆，零常駐耗電）。");
        desc.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        desc.setTextSize(12f);
        desc.setPadding(0, 0, 0, UiTheme.dp(this, 14));
        root.addView(desc);

        Class<?>[] classes = MainActivity.QS_TILE_CLASSES;
        String[] labels = MainActivity.QS_TILE_LABELS;
        int[] icons = MainActivity.QS_TILE_ICONS;

        for (int i = 0; i < classes.length; i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            rlp.bottomMargin = UiTheme.dp(this, 10);
            row.setLayoutParams(rlp);

            row.addView(makeTileCell(classes[i], labels[i], icons[i], true));
            if (i + 1 < classes.length) {
                row.addView(makeTileCell(classes[i + 1], labels[i + 1], icons[i + 1], false));
            }
            root.addView(row);
        }

        scroll.addView(root);
        setContentView(scroll);
    }

    private LinearLayout makeTileCell(Class<?> cls, String label, int iconRes, boolean hasEndMargin) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_VERTICAL);
        cell.setBackground(UiTheme.roundedRect(this, UiTheme.COLOR_BG_CARD, 16, UiTheme.COLOR_BORDER));
        int cp = UiTheme.dp(this, 14);
        cell.setPadding(cp, cp, cp, cp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (hasEndMargin) {
            lp.rightMargin = UiTheme.dp(this, 10);
        }
        cell.setLayoutParams(lp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setColorFilter(UiTheme.COLOR_CYAN);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(UiTheme.dp(this, 22), UiTheme.dp(this, 22));
        iv.setLayoutParams(ilp);
        top.addView(iv);

        TextView plus = new TextView(this);
        plus.setText("  + 釘選");
        plus.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        plus.setTextSize(11f);
        plus.setGravity(Gravity.END);
        plus.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(plus);
        cell.addView(top);

        TextView name = new TextView(this);
        name.setText(label);
        name.setTextColor(Color.WHITE);
        name.setTextSize(13.5f);
        name.setPadding(0, UiTheme.dp(this, 10), 0, 0);
        cell.addView(name);

        cell.setClickable(true);
        cell.setFocusable(true);
        cell.setOnClickListener(v -> TileHelper.requestPinTile(this, cls, label, iconRes));
        return cell;
    }
}
