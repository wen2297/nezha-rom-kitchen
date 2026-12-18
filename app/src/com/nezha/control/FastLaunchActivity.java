package com.nezha.control;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 100% ROM-Native App Fast-Launch & Game Loading Accelerator UI.
 * Zero resident service, zero animation speed trickery.
 */
public class FastLaunchActivity extends Activity {

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final ArtOptimizerHelper.ArtTaskController mController = new ArtOptimizerHelper.ArtTaskController();

    private boolean mSyncingUi = false;
    private boolean mTaskRunning = false;
    private boolean mTunerActive = false;
    private String mCompileMode = ArtOptimizerHelper.MODE_SPEED_PROFILE;
    private String mSearchQuery = "";

    private final List<FastLaunchHelper.SelectableApp> mAllApps = new ArrayList<>();
    private Set<String> mSelectedPkgs = new LinkedHashSet<>();

    private TextView mCachedProcsStatusTv;
    private final Button[] mCachedProcBtns = new Button[3];
    private Switch mSwFastBootApply;

    private TextView mUfsStatusTv;
    private TextView mTunerWarningTv;
    private LinearLayout mOverrideTunerContainer;
    private Switch mSwOverrideTuner;
    private final Button[] mReadAheadBtns = new Button[3];

    private Button mModeProfileBtn, mModeSpeedBtn;
    private Button mBoostBtn, mRestoreBtn, mAbortBtn;
    private TextView mBoostStatusTv;
    private TextView mLogTv;
    private ScrollView mLogScroll;
    private TextView mSelectedCountTv;
    private LinearLayout mAppsListLayout;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        root.addView(UiKit.makeTopBar(this, "真快開 App 與遊戲讀取優化", this::finish));

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = UiKit.dp(this, 14);
        body.setPadding(p, p, p, p);

        // Card 1: Background Hot-Launch Cache Limit
        LinearLayout cacheCard = UiKit.makeCard(this);
        cacheCard.addView(UiKit.makeSectionHeader(this, "系統熱啟動背景快取上限（max_cached_processes）"));

        mCachedProcsStatusTv = new TextView(this);
        mCachedProcsStatusTv.setText("正在讀取目前背景快取行程上限...");
        mCachedProcsStatusTv.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        mCachedProcsStatusTv.setTextSize(12.5f);
        mCachedProcsStatusTv.setPadding(0, 0, 0, UiKit.dp(this, 10));
        cacheCard.addView(mCachedProcsStatusTv);

        LinearLayout cacheRow = new LinearLayout(this);
        cacheRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] cLabels = {"32 (原廠)", "48 (均衡)", "64 (旗艦滿血)"};
        for (int i = 0; i < 3; i++) {
            final int val = FastLaunchHelper.CACHED_PROC_OPTIONS[i];
            Button btn = UiKit.makePillButton(this, cLabels[i], UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = UiKit.dp(this, 6);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> applyMaxCachedProcsAsync(val));
            mCachedProcBtns[i] = btn;
            cacheRow.addView(btn);
        }
        cacheCard.addView(cacheRow);

        Button resetCacheBtn = UiKit.makePillButton(this, "一鍵還原系統預設", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_SECONDARY);
        LinearLayout.LayoutParams rcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        rcLp.topMargin = UiKit.dp(this, 8);
        resetCacheBtn.setLayoutParams(rcLp);
        resetCacheBtn.setOnClickListener(v -> resetMaxCachedProcsAsync());
        cacheCard.addView(resetCacheBtn);

        cacheCard.addView(UiKit.makeDivider(this));
        mSwFastBootApply = UiKit.addSwitchRow(
                this, cacheCard,
                "開機自動單次套用快開設定",
                "僅於開機完成時執行一次並釋放（zero resident service）",
                false
        );
        mSwFastBootApply.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleFastBootApplyAsync(checked);
        });
        body.addView(cacheCard);

        // Card 2: UFS Storage Read-Ahead with nezha_tuner guard
        LinearLayout ufsCard = UiKit.makeCard(this);
        ufsCard.addView(UiKit.makeSectionHeader(this, "儲存預讀調校（UFS read_ahead_kb）"));

        mUfsStatusTv = new TextView(this);
        mUfsStatusTv.setText("正在讀取 UFS read_ahead_kb 與模組環境...");
        mUfsStatusTv.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        mUfsStatusTv.setTextSize(12.5f);
        mUfsStatusTv.setPadding(0, 0, 0, UiKit.dp(this, 8));
        ufsCard.addView(mUfsStatusTv);

        mTunerWarningTv = new TextView(this);
        mTunerWarningTv.setText("偵測到 NezhaTuner 內核調校模組，建議由內核接管以避免重複寫入");
        mTunerWarningTv.setTextColor(UiKit.COLOR_AMBER);
        mTunerWarningTv.setTextSize(12f);
        mTunerWarningTv.setVisibility(View.GONE);
        mTunerWarningTv.setPadding(0, 0, 0, UiKit.dp(this, 8));
        ufsCard.addView(mTunerWarningTv);

        mOverrideTunerContainer = new LinearLayout(this);
        mOverrideTunerContainer.setOrientation(LinearLayout.VERTICAL);
        mOverrideTunerContainer.setVisibility(View.GONE);
        mSwOverrideTuner = UiKit.addSwitchRow(
                this, mOverrideTunerContainer,
                "手動強制覆寫（已偵測到 NezhaTuner）",
                "預設鎖定避免衝突；確認要由本介面單次寫入再開啟",
                false
        );
        mSwOverrideTuner.setOnCheckedChangeListener((b, checked) -> updateReadAheadButtonsEnabled());
        ufsCard.addView(mOverrideTunerContainer);

        LinearLayout ufsRow = new LinearLayout(this);
        ufsRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 3; i++) {
            final int kb = FastLaunchHelper.READ_AHEAD_OPTIONS[i];
            Button btn = UiKit.makePillButton(this, kb + " KB", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = UiKit.dp(this, 6);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> applyReadAheadAsync(kb));
            mReadAheadBtns[i] = btn;
            ufsRow.addView(btn);
        }
        ufsCard.addView(ufsRow);
        body.addView(ufsCard);

        // Card 3: Priority Apps & Games Full Boost List
        LinearLayout boostCard = UiKit.makeCard(this);
        boostCard.addView(UiKit.makeSectionHeader(this, "常用 App 與遊戲「滿血快開清單」"));

        TextView bDesc = new TextView(this);
        bDesc.setText("勾選後一鍵執行：1) pm compile 預編譯（減少首次進場與資源讀取延遲）；2) deviceidle 白名單 ＋ appops 背景保活，防止切換訊息後遊戲遭系統殺背景重開。");
        bDesc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        bDesc.setTextSize(12f);
        bDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        boostCard.addView(bDesc);

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        mModeProfileBtn = UiKit.makePillButton(this, "speed-profile\n(推薦省空間)", UiKit.COLOR_BLUE, Color.WHITE);
        mModeProfileBtn.setTextSize(11.5f);
        LinearLayout.LayoutParams mpLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mpLp.rightMargin = UiKit.dp(this, 6);
        mModeProfileBtn.setLayoutParams(mpLp);
        mModeProfileBtn.setOnClickListener(v -> {
            mCompileMode = ArtOptimizerHelper.MODE_SPEED_PROFILE;
            updateCompileModeButtons();
        });
        modeRow.addView(mModeProfileBtn);

        mModeSpeedBtn = UiKit.makePillButton(this, "speed\n(極速全編譯)", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_SECONDARY);
        mModeSpeedBtn.setTextSize(11.5f);
        mModeSpeedBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mModeSpeedBtn.setOnClickListener(v -> {
            mCompileMode = ArtOptimizerHelper.MODE_SPEED;
            updateCompileModeButtons();
        });
        modeRow.addView(mModeSpeedBtn);
        boostCard.addView(modeRow);

        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        actRowLp.topMargin = UiKit.dp(this, 10);
        actRow.setLayoutParams(actRowLp);

        mBoostBtn = UiKit.makePillButton(this, "執行滿血加速", UiKit.COLOR_GREEN, Color.WHITE);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f);
        bLp.rightMargin = UiKit.dp(this, 6);
        mBoostBtn.setLayoutParams(bLp);
        mBoostBtn.setOnClickListener(v -> startBoostSelectedAsync());
        actRow.addView(mBoostBtn);

        mRestoreBtn = UiKit.makePillButton(this, "移除豁免還原", UiKit.COLOR_AMBER, Color.BLACK);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f);
        rLp.rightMargin = UiKit.dp(this, 6);
        mRestoreBtn.setLayoutParams(rLp);
        mRestoreBtn.setOnClickListener(v -> restoreExemptionsAsync());
        actRow.addView(mRestoreBtn);

        mAbortBtn = UiKit.makePillButton(this, "中止", UiKit.COLOR_RED, Color.WHITE);
        mAbortBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));
        mAbortBtn.setEnabled(false);
        mAbortBtn.setOnClickListener(v -> mController.cancel());
        actRow.addView(mAbortBtn);
        boostCard.addView(actRow);

        mBoostStatusTv = new TextView(this);
        mBoostStatusTv.setText("狀態：待命");
        mBoostStatusTv.setTextColor(UiKit.COLOR_CYAN);
        mBoostStatusTv.setTextSize(12f);
        mBoostStatusTv.setTypeface(Typeface.DEFAULT_BOLD);
        mBoostStatusTv.setPadding(0, UiKit.dp(this, 8), 0, UiKit.dp(this, 6));
        boostCard.addView(mBoostStatusTv);

        mLogScroll = new ScrollView(this);
        mLogScroll.setBackground(UiKit.roundedRect(this, UiKit.COLOR_BG_ELEVATED, 10, UiKit.COLOR_BORDER));
        mLogScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 120)
        ));
        mLogTv = new TextView(this);
        int lPad = UiKit.dp(this, 8);
        mLogTv.setPadding(lPad, lPad, lPad, lPad);
        mLogTv.setText("等待執行日誌...\n");
        mLogTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        mLogTv.setTextSize(11f);
        mLogTv.setTypeface(Typeface.MONOSPACE);
        mLogScroll.addView(mLogTv);
        boostCard.addView(mLogScroll);

        boostCard.addView(UiKit.makeDivider(this));

        EditText searchEt = new EditText(this);
        searchEt.setHint("搜尋 App / 遊戲名稱或套件名...");
        searchEt.setHintTextColor(UiKit.COLOR_TEXT_SECONDARY);
        searchEt.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        searchEt.setSingleLine(true);
        searchEt.setBackground(UiKit.roundedRect(this, UiKit.COLOR_BG_ELEVATED, 10, UiKit.COLOR_BORDER));
        searchEt.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 8), UiKit.dp(this, 12), UiKit.dp(this, 8));
        searchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                mSearchQuery = s != null ? s.toString().trim().toLowerCase(Locale.US) : "";
                renderAppsList();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        boostCard.addView(searchEt);

        mSelectedCountTv = new TextView(this);
        mSelectedCountTv.setText("已勾選 0 個套件");
        mSelectedCountTv.setTextColor(UiKit.COLOR_CYAN);
        mSelectedCountTv.setTextSize(12f);
        mSelectedCountTv.setPadding(0, UiKit.dp(this, 8), 0, UiKit.dp(this, 6));
        boostCard.addView(mSelectedCountTv);

        mAppsListLayout = new LinearLayout(this);
        mAppsListLayout.setOrientation(LinearLayout.VERTICAL);
        boostCard.addView(mAppsListLayout);

        body.addView(boostCard);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        loadStateAsync();
    }

    @Override
    protected void onDestroy() {
        if (mTaskRunning) {
            mController.cancel();
        }
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void runUi(Runnable action) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) {
                action.run();
            }
        });
    }

    private void setBusyUi(boolean busy) {
        mTaskRunning = busy;
        mBoostBtn.setEnabled(!busy);
        mRestoreBtn.setEnabled(!busy);
        mAbortBtn.setEnabled(busy);
    }

    private void updateCompileModeButtons() {
        boolean isProfile = ArtOptimizerHelper.MODE_SPEED_PROFILE.equals(mCompileMode);
        mModeProfileBtn.setBackground(UiKit.roundedRect(this, isProfile ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0));
        mModeProfileBtn.setTextColor(isProfile ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
        mModeSpeedBtn.setBackground(UiKit.roundedRect(this, !isProfile ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0));
        mModeSpeedBtn.setTextColor(!isProfile ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
    }

    private void updateCachedProcButtons(int current) {
        for (int i = 0; i < 3; i++) {
            boolean sel = FastLaunchHelper.CACHED_PROC_OPTIONS[i] == current;
            mCachedProcBtns[i].setBackground(UiKit.roundedRect(this, sel ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0));
            mCachedProcBtns[i].setTextColor(sel ? Color.WHITE : UiKit.COLOR_TEXT_PRIMARY);
        }
    }

    private void updateReadAheadButtonsEnabled() {
        boolean allowed = !mTunerActive || mSwOverrideTuner.isChecked();
        for (Button btn : mReadAheadBtns) {
            btn.setEnabled(allowed);
            btn.setAlpha(allowed ? 1.0f : 0.45f);
        }
    }

    private void updateReadAheadButtonsActive(int currentKb) {
        for (int i = 0; i < 3; i++) {
            boolean sel = FastLaunchHelper.READ_AHEAD_OPTIONS[i] == currentKb;
            mReadAheadBtns[i].setBackground(UiKit.roundedRect(this, sel ? UiKit.COLOR_GREEN : UiKit.COLOR_PILL_OFF, 10, 0));
            mReadAheadBtns[i].setTextColor(sel ? Color.WHITE : UiKit.COLOR_TEXT_PRIMARY);
        }
    }

    private void loadStateAsync() {
        mExecutor.execute(() -> {
            final int cachedProcs = FastLaunchHelper.readCurrentMaxCachedProcesses();
            final boolean bootApply = FastLaunchHelper.isFastBootApplyEnabled();
            final boolean tuner = FastLaunchHelper.isNezhaTunerModuleActive();
            final int ufsKb = FastLaunchHelper.readCurrentUfsReadAheadKb();
            final Set<String> savedList = FastLaunchHelper.readBoostList(this);
            final List<FastLaunchHelper.SelectableApp> apps = FastLaunchHelper.listLaunchableApps(this);

            Collections.sort(apps, (a, b) -> {
                boolean ac = savedList.contains(a.packageName);
                boolean bc = savedList.contains(b.packageName);
                if (ac != bc) return ac ? -1 : 1;
                if (a.systemApp != b.systemApp) return a.systemApp ? 1 : -1;
                return a.label.compareToIgnoreCase(b.label);
            });

            runUi(() -> {
                mSyncingUi = true;
                try {
                    mCachedProcsStatusTv.setText(
                            cachedProcs > 0
                                    ? ("目前上限：max_cached_processes = " + cachedProcs)
                                    : "目前上限：系統預設（尚未覆寫）"
                    );
                    updateCachedProcButtons(cachedProcs);
                    mSwFastBootApply.setChecked(bootApply);

                    mTunerActive = tuner;
                    mUfsStatusTv.setText(
                            ufsKb > 0
                                    ? ("目前預讀值：read_ahead_kb = " + ufsKb + " KB")
                                    : "目前預讀值：未讀取（需要 Root）"
                    );
                    updateReadAheadButtonsActive(ufsKb);
                    if (tuner) {
                        mTunerWarningTv.setVisibility(View.VISIBLE);
                        mOverrideTunerContainer.setVisibility(View.VISIBLE);
                    } else {
                        mTunerWarningTv.setVisibility(View.GONE);
                        mOverrideTunerContainer.setVisibility(View.GONE);
                    }
                    updateReadAheadButtonsEnabled();

                    mSelectedPkgs = savedList;
                    mAllApps.clear();
                    mAllApps.addAll(apps);
                    renderAppsList();
                } finally {
                    mSyncingUi = false;
                }
            });
        });
    }

    private void renderAppsList() {
        mAppsListLayout.removeAllViews();
        mSelectedCountTv.setText("已勾選 " + mSelectedPkgs.size() + " 個快開／遊戲套件");
        int shown = 0;
        for (FastLaunchHelper.SelectableApp item : mAllApps) {
            if (!mSearchQuery.isEmpty()
                    && !item.label.toLowerCase(Locale.US).contains(mSearchQuery)
                    && !item.packageName.toLowerCase(Locale.US).contains(mSearchQuery)) {
                continue;
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, UiKit.dp(this, 6), 0, UiKit.dp(this, 6));

            CheckBox cb = new CheckBox(this);
            cb.setChecked(mSelectedPkgs.contains(item.packageName));
            cb.setOnCheckedChangeListener((btn, checked) -> {
                if (checked) mSelectedPkgs.add(item.packageName);
                else mSelectedPkgs.remove(item.packageName);
                mSelectedCountTv.setText("已勾選 " + mSelectedPkgs.size() + " 個快開／遊戲套件");
                final Set<String> snapshot = new LinkedHashSet<>(mSelectedPkgs);
                mExecutor.execute(() -> FastLaunchHelper.saveBoostList(this, snapshot));
            });
            row.addView(cb);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView titleTv = new TextView(this);
            titleTv.setText(item.label + (item.systemApp ? " [系統]" : ""));
            titleTv.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
            titleTv.setTextSize(13.5f);
            col.addView(titleTv);

            TextView pkgTv = new TextView(this);
            pkgTv.setText(item.packageName);
            pkgTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
            pkgTv.setTextSize(11f);
            col.addView(pkgTv);

            row.addView(col);
            mAppsListLayout.addView(row);
            if (++shown >= 120) break;
        }
    }

    private void applyMaxCachedProcsAsync(int val) {
        mExecutor.execute(() -> {
            boolean ok = FastLaunchHelper.applyMaxCachedProcesses(val);
            runUi(() -> {
                if (ok) {
                    mCachedProcsStatusTv.setText("目前上限：max_cached_processes = " + val);
                    updateCachedProcButtons(val);
                }
                Toast.makeText(this, ok ? ("已設定熱啟動快取上限為 " + val) : "設定失敗", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void resetMaxCachedProcsAsync() {
        mExecutor.execute(() -> {
            boolean ok = FastLaunchHelper.resetMaxCachedProcesses();
            runUi(() -> {
                if (ok) {
                    mCachedProcsStatusTv.setText("目前上限：系統預設（已還原）");
                    updateCachedProcButtons(-1);
                }
                Toast.makeText(this, ok ? "已還原系統預設快取上限" : "還原失敗", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void toggleFastBootApplyAsync(boolean enable) {
        mExecutor.execute(() -> {
            boolean ok = FastLaunchHelper.setFastBootApplyEnabled(enable);
            runUi(() -> Toast.makeText(this, ok ? (enable ? "已開啟開機一次套用快開設定" : "已關閉開機套用") : "設定失敗", Toast.LENGTH_SHORT).show());
        });
    }

    private void applyReadAheadAsync(int kb) {
        final boolean force = mSwOverrideTuner.isChecked();
        mExecutor.execute(() -> {
            IntegrityHelper.OpResult res = FastLaunchHelper.applyUfsReadAheadKb(kb, force);
            runUi(() -> {
                if (res.ok) {
                    mUfsStatusTv.setText("目前預讀值：read_ahead_kb = " + kb + " KB");
                    updateReadAheadButtonsActive(kb);
                }
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
            });
        });
    }

    private void startBoostSelectedAsync() {
        if (mTaskRunning) return;
        final Set<String> snapshot = new LinkedHashSet<>(mSelectedPkgs);
        if (snapshot.isEmpty()) {
            Toast.makeText(this, "請先勾選至少一個 App 或遊戲", Toast.LENGTH_SHORT).show();
            return;
        }
        setBusyUi(true);
        mLogTv.setText("");
        mBoostStatusTv.setText("狀態：正在套用滿血快開加速...");
        mExecutor.execute(() -> {
            FastLaunchHelper.saveBoostList(this, snapshot);
            ArtOptimizerHelper.OptimizeResult res = FastLaunchHelper.boostSelectedPackages(
                    snapshot,
                    mCompileMode,
                    mController,
                    new ArtOptimizerHelper.ProgressListener() {
                        @Override
                        public void onStep(String stageTitle) {
                            runUi(() -> mBoostStatusTv.setText("進行中：" + stageTitle));
                        }

                        @Override
                        public void onLog(String line) {
                            runUi(() -> {
                                mLogTv.append(line + "\n");
                                mLogScroll.post(() -> mLogScroll.fullScroll(ScrollView.FOCUS_DOWN));
                            });
                        }
                    }
            );
            runUi(() -> {
                setBusyUi(false);
                mBoostStatusTv.setText("狀態：" + res.summary);
                Toast.makeText(this, res.summary, Toast.LENGTH_LONG).show();
            });
        });
    }

    private void restoreExemptionsAsync() {
        if (mTaskRunning) return;
        final Set<String> snapshot = new LinkedHashSet<>(mSelectedPkgs);
        mExecutor.execute(() -> {
            IntegrityHelper.OpResult res = FastLaunchHelper.restoreExemptions(snapshot);
            runUi(() -> {
                mBoostStatusTv.setText("狀態：" + res.message);
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
            });
        });
    }
}
