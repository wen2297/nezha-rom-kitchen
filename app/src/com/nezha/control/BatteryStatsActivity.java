package com.nezha.control;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * On-demand, zero-background-overhead Detailed Battery Diagnostics screen.
 * Strictly zero timers, zero background services, zero polling.
 */
public class BatteryStatsActivity extends Activity {

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private TextView mHealthTv;
    private TextView mEnduranceTv;
    private LinearLayout mTopAppsContainer;
    private LinearLayout mWakelocksContainer;
    private Button mRefreshBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiTheme.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        root.addView(UiTheme.makeTopBar(this, "🔋 詳細耗電診斷", "隨開隨讀 · 零背景常駐取樣", this::finish));

        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = UiTheme.dp(this, 14);
        body.setPadding(p, p, p, UiTheme.dp(this, 24));

        // 1. Live Battery Health Snapshot
        LinearLayout healthCard = UiTheme.makeCard(this);
        healthCard.addView(UiTheme.makeSectionHeader(this, "1. 電池即時健康快照"));
        mHealthTv = new TextView(this);
        mHealthTv.setText("正在讀取 /sys/class/power_supply/battery/...");
        mHealthTv.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        mHealthTv.setTextSize(12.5f);
        mHealthTv.setLineSpacing(UiTheme.dp(this, 3), 1f);
        healthCard.addView(mHealthTv);
        body.addView(healthCard);

        // 2. Endurance & Deep Sleep Stats
        LinearLayout endCard = UiTheme.makeCard(this);
        endCard.addView(UiTheme.makeSectionHeader(this, "2. 續航與深度休眠統計"));
        mEnduranceTv = new TextView(this);
        mEnduranceTv.setText("正在解析 dumpsys batterystats...");
        mEnduranceTv.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        mEnduranceTv.setTextSize(12.5f);
        mEnduranceTv.setLineSpacing(UiTheme.dp(this, 3), 1f);
        endCard.addView(mEnduranceTv);
        body.addView(endCard);

        // 3. Top 10 Power Apps & Partial Wakelocks
        LinearLayout rankCard = UiTheme.makeCard(this);
        rankCard.addView(UiTheme.makeSectionHeader(this, "3. 耗電 App 排行 (Top 10)"));
        mTopAppsContainer = new LinearLayout(this);
        mTopAppsContainer.setOrientation(LinearLayout.VERTICAL);
        rankCard.addView(mTopAppsContainer);

        rankCard.addView(UiTheme.makeDivider(this));
        rankCard.addView(UiTheme.makeSectionHeader(this, "背景喚醒元兇 (Partial Wakelocks Top 10)"));
        mWakelocksContainer = new LinearLayout(this);
        mWakelocksContainer.setOrientation(LinearLayout.VERTICAL);
        rankCard.addView(mWakelocksContainer);
        body.addView(rankCard);

        // 4. Actions Card
        LinearLayout actCard = UiTheme.makeCard(this);
        actCard.addView(UiTheme.makeSectionHeader(this, "4. 操作"));

        mRefreshBtn = UiTheme.makePillButton(this, "↻ 刷新數據", UiTheme.COLOR_ACCENT, Color.WHITE);
        mRefreshBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        mRefreshBtn.setOnClickListener(v -> loadSnapshotAsync());
        actCard.addView(mRefreshBtn);

        Button resetBtn = UiTheme.makePillButton(this, "重置耗電統計基準", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_AMBER);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        rlp.topMargin = UiTheme.dp(this, 8);
        resetBtn.setLayoutParams(rlp);
        resetBtn.setOnClickListener(v -> confirmResetStats());
        actCard.addView(resetBtn);

        TextView resetNote = new TextView(this);
        resetNote.setText("充飽電或開打遊戲前點一次「重置耗電統計基準」，即可精準測耗電率與背景偷電元兇。");
        resetNote.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        resetNote.setTextSize(11.5f);
        resetNote.setPadding(0, UiTheme.dp(this, 6), 0, 0);
        actCard.addView(resetNote);
        body.addView(actCard);

        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        loadSnapshotAsync();
    }

    @Override
    protected void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void loadSnapshotAsync() {
        if (mRefreshBtn != null) {
            mRefreshBtn.setEnabled(false);
            mRefreshBtn.setText("讀取中...");
        }
        mHealthTv.setText("讀取中...");
        mEnduranceTv.setText("解析中...");
        mExecutor.execute(() -> {
            BatteryStatsHelper.Snapshot snap = BatteryStatsHelper.readSnapshot(getApplicationContext());
            mMain.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                mHealthTv.setText(snap.healthText);
                mEnduranceTv.setText(snap.enduranceText);
                renderRankList(mTopAppsContainer, snap.topApps, "目前無可用 App 耗電資料（建議充飽後使用一段時間再查）。");
                renderRankList(mWakelocksContainer, snap.topWakelocks, "目前無顯著背景 Partial Wakelocks 紀錄。");
                if (mRefreshBtn != null) {
                    mRefreshBtn.setEnabled(true);
                    mRefreshBtn.setText("↻ 刷新數據");
                }
            });
        });
    }

    private void renderRankList(LinearLayout container, List<BatteryStatsHelper.RankEntry> items, String emptyText) {
        container.removeAllViews();
        if (items == null || items.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText(emptyText);
            tv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
            tv.setTextSize(12f);
            container.addView(tv);
            return;
        }
        for (int i = 0; i < items.size(); i++) {
            BatteryStatsHelper.RankEntry e = items.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, UiTheme.dp(this, 4), 0, UiTheme.dp(this, 4));

            TextView title = new TextView(this);
            title.setText((i + 1) + ". " + e.label);
            title.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
            title.setTextSize(12.5f);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(title);

            TextView sub = new TextView(this);
            sub.setText("   " + e.detail);
            sub.setTextColor(UiTheme.COLOR_CYAN);
            sub.setTextSize(11.5f);
            row.addView(sub);

            container.addView(row);
        }
    }

    private void confirmResetStats() {
        new AlertDialog.Builder(this)
                .setTitle("重置耗電統計基準")
                .setMessage("將執行 dumpsys batterystats --reset 清除舊統計帳本，不會影響任何 App 資料。確定執行？")
                .setPositiveButton("確定重置", (d, w) -> mExecutor.execute(() -> {
                    OpResult res = BatteryStatsHelper.resetBatteryStats();
                    mMain.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                        if (res.ok) loadSnapshotAsync();
                    });
                }))
                .setNegativeButton("取消", null)
                .show();
    }
}
