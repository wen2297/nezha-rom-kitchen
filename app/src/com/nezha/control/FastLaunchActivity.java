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
 * Zero-standby-drain ROM-Native Game Loading & Page Cache Accelerator UI.
 * Uses Android native Game Mode (`cmd game mode performance`) + Page Cache +
 * UFS `read_ahead_kb` + 120Hz per-game launch split (zero resident polling).
 */
public class FastLaunchActivity extends Activity {

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final ArtOptimizerHelper.ArtTaskController mController = new ArtOptimizerHelper.ArtTaskController();

    private boolean mSyncingUi = false;
    private boolean mTaskRunning = false;
    private boolean mTunerActive = false;
    private boolean mAdvancedExpanded = false;
    private String mSearchQuery = "";
    private int mCurrentCachedProcs = -1;
    private int mCurrentVfsPressure = -1;
    private int mCurrentUfsKb = -1;

    private final List<GameBoostHelper.SelectableApp> mAllApps = new ArrayList<>();
    private Set<String> mSelectedPkgs = new LinkedHashSet<>();

    private TextView mPresetStatusTv;
    private final Button[] mPresetBtns = new Button[3];
    private Button mAdvancedToggleBtn;
    private LinearLayout mAdvancedContainer;

    private TextView mCachedProcsStatusTv;
    private final Button[] mCachedProcBtns = new Button[3];
    private Switch mSwFastBootApply;

    private TextView mPageCacheUfsStatusTv;
    private TextView mTunerWarningTv;
    private LinearLayout mOverrideTunerContainer;
    private Switch mSwOverrideTuner;
    private final Button[] mVfsPressureBtns = new Button[2];
    private final Button[] mReadAheadBtns = new Button[3];

    private TextView mMemExtStatusTv;

    private Switch mSwFps120, mSwSpeedProfile;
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
        root.setBackgroundColor(UiTheme.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        root.addView(UiTheme.makeTopBar(this, "記憶體與讀取快取", this::finish));

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = UiTheme.dp(this, 14);
        body.setPadding(p, p, p, p);

        // Card 1: One-Tap Preset Mode Selection
        LinearLayout presetCard = UiTheme.makeCard(this);
        presetCard.addView(UiTheme.makeSectionHeader(this, "一鍵模式選擇"));

        TextView presetDesc = new TextView(this);
        presetDesc.setText("調整記憶體與讀取快取，不是拉高 CPU 的耗電效能模式，選好後放著即可");
        presetDesc.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        presetDesc.setTextSize(12.5f);
        presetDesc.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        presetCard.addView(presetDesc);

        mPresetStatusTv = new TextView(this);
        mPresetStatusTv.setText("目前模式：讀取中...");
        mPresetStatusTv.setTextColor(UiTheme.COLOR_ACCENT);
        mPresetStatusTv.setTextSize(13f);
        mPresetStatusTv.setTypeface(Typeface.DEFAULT_BOLD);
        mPresetStatusTv.setPadding(0, 0, 0, UiTheme.dp(this, 10));
        presetCard.addView(mPresetStatusTv);

        final String[] presetLabels = {
                "🔋 原廠省電",
                "⚖️ 日常平衡（推薦）",
                "🎮 重度多工／遊戲載入"
        };
        final String[] presetNames = {
                "原廠省電",
                "日常平衡（推薦）",
                "重度多工／遊戲載入"
        };
        final int[] presetCached = {32, 48, 64};
        final int[] presetVfs = {100, 60, 60};
        final int[] presetUfs = {256, 512, 1024};

        for (int i = 0; i < 3; i++) {
            final int idx = i;
            Button btn = UiTheme.makePillButton(this, presetLabels[i], UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
            btn.setTextSize(14f);
            btn.setPadding(UiTheme.dp(this, 14), UiTheme.dp(this, 12), UiTheme.dp(this, 14), UiTheme.dp(this, 12));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            if (i > 0) lp.topMargin = UiTheme.dp(this, 8);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> applyPresetAsync(
                    idx, presetNames[idx], presetCached[idx], presetVfs[idx], presetUfs[idx]
            ));
            mPresetBtns[i] = btn;
            presetCard.addView(btn);
        }

        presetCard.addView(UiTheme.makeDivider(this));
        mSwFastBootApply = UiTheme.makeSwitchRow(
                this, presetCard,
                "開機自動套用所選模式",
                "僅於開機完成時執行一次並釋放（zero resident service；偵測 NezhaTuner 時自動避讓內核參數）",
                false
        );
        mSwFastBootApply.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleFastBootApplyAsync(checked);
        });
        body.addView(presetCard);

        // Card 2: HyperOS Memory Extension Check
        LinearLayout memExtCard = UiTheme.makeCard(this);
        memExtCard.addView(UiTheme.makeSectionHeader(this, "HyperOS「記憶體擴展」檢查提醒"));

        mMemExtStatusTv = new TextView(this);
        mMemExtStatusTv.setText("正在檢查記憶體擴展狀態...");
        mMemExtStatusTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        mMemExtStatusTv.setTextSize(12.5f);
        mMemExtStatusTv.setPadding(0, 0, 0, UiTheme.dp(this, 10));
        memExtCard.addView(mMemExtStatusTv);

        Button memExtBtn = UiTheme.makePillButton(this, "前往系統設定檢查「記憶體擴展」", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_ACCENT);
        memExtBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        memExtBtn.setOnClickListener(v -> {
            if (!GameBoostHelper.openMemoryExtensionSettings(this)) {
                Toast.makeText(this, "無法開啟系統設定，請手動至設定 → 更多設定 → 記憶體擴展關閉", Toast.LENGTH_LONG).show();
            }
        });
        memExtCard.addView(memExtBtn);
        body.addView(memExtCard);

        // Collapsible Advanced Numeric Knobs (hidden by default)
        mAdvancedToggleBtn = UiTheme.makePillButton(
                this, "▸ 展開進階數值微調（一般免動）", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY
        );
        LinearLayout.LayoutParams advToggleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        advToggleLp.bottomMargin = UiTheme.dp(this, 12);
        mAdvancedToggleBtn.setLayoutParams(advToggleLp);
        mAdvancedToggleBtn.setOnClickListener(v -> {
            mAdvancedExpanded = !mAdvancedExpanded;
            mAdvancedContainer.setVisibility(mAdvancedExpanded ? View.VISIBLE : View.GONE);
            mAdvancedToggleBtn.setText(mAdvancedExpanded
                    ? "▾ 收合進階數值微調（一般免動）"
                    : "▸ 展開進階數值微調（一般免動）");
        });
        body.addView(mAdvancedToggleBtn);

        mAdvancedContainer = new LinearLayout(this);
        mAdvancedContainer.setOrientation(LinearLayout.VERTICAL);
        mAdvancedContainer.setVisibility(View.GONE);

        // Advanced Card A: System Hot-Launch Background Cache Limit
        LinearLayout cacheCard = UiTheme.makeCard(this);
        cacheCard.addView(UiTheme.makeSectionHeader(this, "系統熱啟動背景快取上限（max_cached_processes）"));

        TextView cDesc = new TextView(this);
        cDesc.setText("提高實體記憶體背景熱行程保留數與 Page Cache 命中率；背景行程仍正常交由系統 Doze 凍結省電，絕不強制喚醒。");
        cDesc.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        cDesc.setTextSize(12f);
        cDesc.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        cacheCard.addView(cDesc);

        mCachedProcsStatusTv = new TextView(this);
        mCachedProcsStatusTv.setText("正在讀取目前背景快取行程上限...");
        mCachedProcsStatusTv.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        mCachedProcsStatusTv.setTextSize(12.5f);
        mCachedProcsStatusTv.setPadding(0, 0, 0, UiTheme.dp(this, 10));
        cacheCard.addView(mCachedProcsStatusTv);

        LinearLayout cacheRow = new LinearLayout(this);
        cacheRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] cLabels = {"32 (原廠)", "48 (均衡)", "64 (旗艦滿血)"};
        for (int i = 0; i < 3; i++) {
            final int val = GameBoostHelper.CACHED_PROC_OPTIONS[i];
            Button btn = UiTheme.makePillButton(this, cLabels[i], UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = UiTheme.dp(this, 6);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> applyMaxCachedProcsAsync(val));
            mCachedProcBtns[i] = btn;
            cacheRow.addView(btn);
        }
        cacheCard.addView(cacheRow);

        Button resetCacheBtn = UiTheme.makePillButton(this, "一鍵還原系統預設", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY);
        LinearLayout.LayoutParams rcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        rcLp.topMargin = UiTheme.dp(this, 8);
        resetCacheBtn.setLayoutParams(rcLp);
        resetCacheBtn.setOnClickListener(v -> resetMaxCachedProcsAsync());
        cacheCard.addView(resetCacheBtn);
        mAdvancedContainer.addView(cacheCard);

        // Advanced Card B: Page Cache & UFS Read-Ahead Tuning (with nezha_tuner guard)
        LinearLayout ioCard = UiTheme.makeCard(this);
        ioCard.addView(UiTheme.makeSectionHeader(this, "Page Cache 與 UFS 讀取調校（自動避讓 NezhaTuner）"));

        mPageCacheUfsStatusTv = new TextView(this);
        mPageCacheUfsStatusTv.setText("正在讀取 Page Cache 與 UFS read_ahead_kb 狀態...");
        mPageCacheUfsStatusTv.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        mPageCacheUfsStatusTv.setTextSize(12.5f);
        mPageCacheUfsStatusTv.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        ioCard.addView(mPageCacheUfsStatusTv);

        mTunerWarningTv = new TextView(this);
        mTunerWarningTv.setText("偵測到 NezhaTuner 模組啟用中，建議由內核接管以避免雙邊搶寫");
        mTunerWarningTv.setTextColor(UiTheme.COLOR_AMBER);
        mTunerWarningTv.setTextSize(12f);
        mTunerWarningTv.setVisibility(View.GONE);
        mTunerWarningTv.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        ioCard.addView(mTunerWarningTv);

        mOverrideTunerContainer = new LinearLayout(this);
        mOverrideTunerContainer.setOrientation(LinearLayout.VERTICAL);
        mOverrideTunerContainer.setVisibility(View.GONE);
        mSwOverrideTuner = UiTheme.makeSwitchRow(
                this, mOverrideTunerContainer,
                "手動解鎖覆寫（已偵測到 NezhaTuner）",
                "預設鎖定避讓避免搶寫；確認要由本介面單次寫入再開啟",
                false
        );
        mSwOverrideTuner.setOnCheckedChangeListener((b, checked) -> updateIoButtonsEnabled());
        ioCard.addView(mOverrideTunerContainer);

        TextView vfsTitle = new TextView(this);
        vfsTitle.setText("Page Cache 保留傾向（sysctl vm.vfs_cache_pressure）：");
        vfsTitle.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        vfsTitle.setTextSize(12f);
        vfsTitle.setPadding(0, 0, 0, UiTheme.dp(this, 6));
        ioCard.addView(vfsTitle);

        LinearLayout vfsRow = new LinearLayout(this);
        vfsRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] vfsLabels = {"60 (保留遊戲素材推薦)", "100 (系統原廠預設)"};
        for (int i = 0; i < 2; i++) {
            final int pVal = GameBoostHelper.VFS_CACHE_PRESSURE_OPTIONS[i];
            Button btn = UiTheme.makePillButton(this, vfsLabels[i], UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = UiTheme.dp(this, 6);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> applyVfsCachePressureAsync(pVal));
            mVfsPressureBtns[i] = btn;
            vfsRow.addView(btn);
        }
        ioCard.addView(vfsRow);

        TextView ufsTitle = new TextView(this);
        ufsTitle.setText("UFS 區塊設備預讀值（read_ahead_kb）：");
        ufsTitle.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        ufsTitle.setTextSize(12f);
        ufsTitle.setPadding(0, UiTheme.dp(this, 10), 0, UiTheme.dp(this, 6));
        ioCard.addView(ufsTitle);

        LinearLayout ufsRow = new LinearLayout(this);
        ufsRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 3; i++) {
            final int kb = GameBoostHelper.READ_AHEAD_OPTIONS[i];
            Button btn = UiTheme.makePillButton(this, kb + " KB", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = UiTheme.dp(this, 6);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> applyReadAheadAsync(kb));
            mReadAheadBtns[i] = btn;
            ufsRow.addView(btn);
        }
        ioCard.addView(ufsRow);
        mAdvancedContainer.addView(ioCard);

        body.addView(mAdvancedContainer);

        // Card 4: Native Game Mode + Per-Game 120Hz Launcher
        LinearLayout boostCard = UiTheme.makeCard(this);
        boostCard.addView(UiTheme.makeSectionHeader(this, "原生遊戲效能模式 ＋ 120Hz 啟動分流（待機零耗電）"));

        TextView bDesc = new TextView(this);
        bDesc.setText(
                "使用 Android 原生 cmd game mode performance（可搭配 --fps 120 與 pm compile -m speed-profile -f），"
                        + "退出遊戲即恢復、絕不破坏 Doze 待機省電。點擊右側「120Hz 啟動」立即高刷進場，遊玩結束下拉控制中心「LTPO / 120Hz」一點即回 1Hz。"
        );
        bDesc.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        bDesc.setTextSize(12f);
        bDesc.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        boostCard.addView(bDesc);

        mSwFps120 = UiTheme.makeSwitchRow(
                this, boostCard,
                "支援時搭配 cmd game set --fps 120",
                "告訴 GameManager 優先給予 120 FPS 目標幀率",
                true
        );
        mSwSpeedProfile = UiTheme.makeSwitchRow(
                this, boostCard,
                "套用時同時執行 pm compile -m speed-profile -f",
                "單獨對勾選的遊戲進行 PGO 預編譯，減少場景讀條延遲",
                true
        );

        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        actRowLp.topMargin = UiTheme.dp(this, 10);
        actRow.setLayoutParams(actRowLp);

        mBoostBtn = UiTheme.makePillButton(this, "套用效能模式", UiTheme.COLOR_GREEN, Color.WHITE);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f);
        bLp.rightMargin = UiTheme.dp(this, 6);
        mBoostBtn.setLayoutParams(bLp);
        mBoostBtn.setOnClickListener(v -> startBoostSelectedAsync());
        actRow.addView(mBoostBtn);

        mRestoreBtn = UiTheme.makePillButton(this, "還原 standard", UiTheme.COLOR_AMBER, Color.BLACK);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f);
        rLp.rightMargin = UiTheme.dp(this, 6);
        mRestoreBtn.setLayoutParams(rLp);
        mRestoreBtn.setOnClickListener(v -> restoreGamesToStandardAsync());
        actRow.addView(mRestoreBtn);

        mAbortBtn = UiTheme.makePillButton(this, "中止", UiTheme.COLOR_RED, Color.WHITE);
        mAbortBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));
        mAbortBtn.setEnabled(false);
        mAbortBtn.setOnClickListener(v -> mController.cancel());
        actRow.addView(mAbortBtn);
        boostCard.addView(actRow);

        mBoostStatusTv = new TextView(this);
        mBoostStatusTv.setText("狀態：待命");
        mBoostStatusTv.setTextColor(UiTheme.COLOR_ACCENT);
        mBoostStatusTv.setTextSize(12f);
        mBoostStatusTv.setTypeface(Typeface.DEFAULT_BOLD);
        mBoostStatusTv.setPadding(0, UiTheme.dp(this, 8), 0, UiTheme.dp(this, 6));
        boostCard.addView(mBoostStatusTv);

        mLogScroll = new ScrollView(this);
        mLogScroll.setBackground(UiTheme.roundedRect(this, UiTheme.COLOR_BG_ELEVATED, 10, UiTheme.COLOR_BORDER));
        mLogScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(this, 120)
        ));
        mLogTv = new TextView(this);
        int lPad = UiTheme.dp(this, 8);
        mLogTv.setPadding(lPad, lPad, lPad, lPad);
        mLogTv.setText("等待執行日誌...\n");
        mLogTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        mLogTv.setTextSize(11f);
        mLogTv.setTypeface(Typeface.MONOSPACE);
        mLogScroll.addView(mLogTv);
        boostCard.addView(mLogScroll);

        boostCard.addView(UiTheme.makeDivider(this));

        EditText searchEt = new EditText(this);
        searchEt.setHint("搜尋遊戲或常用 App 名稱／套件名...");
        searchEt.setHintTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        searchEt.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        searchEt.setSingleLine(true);
        searchEt.setBackground(UiTheme.roundedRect(this, UiTheme.COLOR_BG_ELEVATED, 10, UiTheme.COLOR_BORDER));
        searchEt.setPadding(UiTheme.dp(this, 12), UiTheme.dp(this, 8), UiTheme.dp(this, 12), UiTheme.dp(this, 8));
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
        mSelectedCountTv.setText("已勾選 0 個遊戲／App");
        mSelectedCountTv.setTextColor(UiTheme.COLOR_ACCENT);
        mSelectedCountTv.setTextSize(12f);
        mSelectedCountTv.setPadding(0, UiTheme.dp(this, 8), 0, UiTheme.dp(this, 6));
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

    private static int detectPresetIndex(int cachedProcs, int vfsPressure, int ufsKb) {
        if ((cachedProcs == 32 || cachedProcs <= 0) && vfsPressure == 100 && ufsKb == 256) {
            return 0;
        }
        if (cachedProcs == 48 && vfsPressure == 60 && ufsKb == 512) {
            return 1;
        }
        if (cachedProcs == 64 && vfsPressure == 60 && ufsKb == 1024) {
            return 2;
        }
        return -1;
    }

    private void updatePresetStatusUi() {
        int idx = detectPresetIndex(mCurrentCachedProcs, mCurrentVfsPressure, mCurrentUfsKb);
        String modeName;
        if (idx == 0) {
            modeName = "原廠省電";
        } else if (idx == 1) {
            modeName = "日常平衡（推薦）";
        } else if (idx == 2) {
            modeName = "重度多工／遊戲載入";
        } else {
            modeName = "自訂數值";
        }
        mPresetStatusTv.setText("目前模式：" + modeName);
        for (int i = 0; i < 3; i++) {
            boolean sel = (i == idx);
            mPresetBtns[i].setBackground(UiTheme.roundedRect(this, sel ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_BG_ELEVATED, 10, 0));
            mPresetBtns[i].setTextColor(sel ? Color.WHITE : UiTheme.COLOR_TEXT_PRIMARY);
        }
    }

    private void applyPresetAsync(int presetIdx, String label, int cachedProcs, int vfsPressure, int ufsKb) {
        final boolean force = mSwOverrideTuner.isChecked();
        mExecutor.execute(() -> {
            final boolean okCache = GameBoostHelper.applyMaxCachedProcesses(cachedProcs);
            final OpResult vfsRes = GameBoostHelper.applyVfsCachePressure(vfsPressure, force);
            final OpResult ufsRes = GameBoostHelper.applyUfsReadAheadKb(ufsKb, force);
            runUi(() -> {
                if (okCache) {
                    mCurrentCachedProcs = cachedProcs;
                    mCachedProcsStatusTv.setText("目前上限：max_cached_processes = " + cachedProcs);
                    updateCachedProcButtons(cachedProcs);
                }
                if (vfsRes.ok) {
                    mCurrentVfsPressure = vfsPressure;
                }
                if (ufsRes.ok) {
                    mCurrentUfsKb = ufsKb;
                }
                updateVfsAndUfsStatusUi();
                updatePresetStatusUi();
                if (okCache && vfsRes.ok && ufsRes.ok) {
                    Toast.makeText(this, "已切換為「" + label + "」", Toast.LENGTH_SHORT).show();
                } else {
                    String detail = !okCache ? "快取上限設定失敗"
                            : (!vfsRes.ok ? vfsRes.message : ufsRes.message);
                    Toast.makeText(this, "部分套用未完成：" + detail, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void updateCachedProcButtons(int current) {
        for (int i = 0; i < 3; i++) {
            boolean sel = GameBoostHelper.CACHED_PROC_OPTIONS[i] == current;
            mCachedProcBtns[i].setBackground(UiTheme.roundedRect(this, sel ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_BG_ELEVATED, 10, 0));
            mCachedProcBtns[i].setTextColor(sel ? Color.WHITE : UiTheme.COLOR_TEXT_PRIMARY);
        }
    }

    private void updateIoButtonsEnabled() {
        boolean allowed = !mTunerActive || mSwOverrideTuner.isChecked();
        for (Button btn : mVfsPressureBtns) {
            btn.setEnabled(allowed);
            btn.setAlpha(allowed ? 1.0f : 0.45f);
        }
        for (Button btn : mReadAheadBtns) {
            btn.setEnabled(allowed);
            btn.setAlpha(allowed ? 1.0f : 0.45f);
        }
    }

    private void updateVfsAndUfsStatusUi() {
        String vfsStr = mCurrentVfsPressure > 0 ? String.valueOf(mCurrentVfsPressure) : "未讀取";
        String ufsStr = mCurrentUfsKb > 0 ? (mCurrentUfsKb + " KB") : "未讀取";
        mPageCacheUfsStatusTv.setText(
                "• vm.vfs_cache_pressure：" + vfsStr + "\n"
                        + "• UFS read_ahead_kb：" + ufsStr
        );
        for (int i = 0; i < 2; i++) {
            boolean sel = GameBoostHelper.VFS_CACHE_PRESSURE_OPTIONS[i] == mCurrentVfsPressure;
            mVfsPressureBtns[i].setBackground(UiTheme.roundedRect(this, sel ? UiTheme.COLOR_GREEN : UiTheme.COLOR_BG_ELEVATED, 10, 0));
            mVfsPressureBtns[i].setTextColor(sel ? Color.WHITE : UiTheme.COLOR_TEXT_PRIMARY);
        }
        for (int i = 0; i < 3; i++) {
            boolean sel = GameBoostHelper.READ_AHEAD_OPTIONS[i] == mCurrentUfsKb;
            mReadAheadBtns[i].setBackground(UiTheme.roundedRect(this, sel ? UiTheme.COLOR_GREEN : UiTheme.COLOR_BG_ELEVATED, 10, 0));
            mReadAheadBtns[i].setTextColor(sel ? Color.WHITE : UiTheme.COLOR_TEXT_PRIMARY);
        }
    }

    private void loadStateAsync() {
        mExecutor.execute(() -> {
            final int cachedProcs = GameBoostHelper.readCurrentMaxCachedProcesses();
            final boolean bootApply = GameBoostHelper.isFastBootApplyEnabled();
            final boolean tuner = GameBoostHelper.isNezhaTunerModuleActive();
            final int vfsPressure = GameBoostHelper.readCurrentVfsCachePressure();
            final int ufsKb = GameBoostHelper.readCurrentUfsReadAheadKb();
            final GameBoostHelper.MemoryExtStatus memExt = GameBoostHelper.inspectMemoryExtensionStatus();
            final Set<String> savedList = GameBoostHelper.readGameList(this);
            final List<GameBoostHelper.SelectableApp> apps = GameBoostHelper.listLaunchableApps(this);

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
                    mCurrentCachedProcs = cachedProcs;
                    mCachedProcsStatusTv.setText(
                            cachedProcs > 0
                                    ? ("目前上限：max_cached_processes = " + cachedProcs)
                                    : "目前上限：系統預設（尚未覆寫）"
                    );
                    updateCachedProcButtons(cachedProcs);
                    mSwFastBootApply.setChecked(bootApply);

                    mTunerActive = tuner;
                    mCurrentVfsPressure = vfsPressure;
                    mCurrentUfsKb = ufsKb;
                    updateVfsAndUfsStatusUi();
                    updatePresetStatusUi();
                    if (tuner) {
                        mTunerWarningTv.setVisibility(View.VISIBLE);
                        mOverrideTunerContainer.setVisibility(View.VISIBLE);
                    } else {
                        mTunerWarningTv.setVisibility(View.GONE);
                        mOverrideTunerContainer.setVisibility(View.GONE);
                    }
                    updateIoButtonsEnabled();

                    mMemExtStatusTv.setText(memExt.summary);
                    if (memExt.enabled) {
                        mMemExtStatusTv.setTextColor(UiTheme.COLOR_AMBER);
                    } else if (memExt.known) {
                        mMemExtStatusTv.setTextColor(UiTheme.COLOR_GREEN);
                    } else {
                        mMemExtStatusTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
                    }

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
        mSelectedCountTv.setText("已勾選 " + mSelectedPkgs.size() + " 個遊戲／常用 App");
        int shown = 0;
        for (GameBoostHelper.SelectableApp item : mAllApps) {
            if (!mSearchQuery.isEmpty()
                    && !item.label.toLowerCase(Locale.US).contains(mSearchQuery)
                    && !item.packageName.toLowerCase(Locale.US).contains(mSearchQuery)) {
                continue;
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, UiTheme.dp(this, 6), 0, UiTheme.dp(this, 6));

            CheckBox cb = new CheckBox(this);
            cb.setChecked(mSelectedPkgs.contains(item.packageName));
            cb.setOnCheckedChangeListener((btn, checked) -> {
                if (checked) mSelectedPkgs.add(item.packageName);
                else mSelectedPkgs.remove(item.packageName);
                mSelectedCountTv.setText("已勾選 " + mSelectedPkgs.size() + " 個遊戲／常用 App");
                final Set<String> snapshot = new LinkedHashSet<>(mSelectedPkgs);
                mExecutor.execute(() -> GameBoostHelper.saveGameList(this, snapshot));
            });
            row.addView(cb);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView titleTv = new TextView(this);
            titleTv.setText(item.label + (item.systemApp ? " [系統]" : ""));
            titleTv.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
            titleTv.setTextSize(13.5f);
            col.addView(titleTv);

            TextView pkgTv = new TextView(this);
            pkgTv.setText(item.packageName);
            pkgTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
            pkgTv.setTextSize(11f);
            col.addView(pkgTv);
            row.addView(col);

            Button launch120Btn = UiTheme.makePillButton(this, "120Hz 啟動", UiTheme.COLOR_ACCENT, Color.WHITE);
            launch120Btn.setTextSize(11.5f);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            lLp.leftMargin = UiTheme.dp(this, 8);
            launch120Btn.setLayoutParams(lLp);
            launch120Btn.setOnClickListener(v -> launchGame120HzAsync(item.packageName, item.label));
            row.addView(launch120Btn);

            mAppsListLayout.addView(row);
            if (++shown >= 120) break;
        }
    }

    private void launchGame120HzAsync(String pkg, String label) {
        mExecutor.execute(() -> {
            OpResult res = GameBoostHelper.launchGameWithHighRefresh(this, pkg);
            runUi(() -> Toast.makeText(this, res.ok ? ("[" + label + "] " + res.message) : res.message, Toast.LENGTH_LONG).show());
        });
    }

    private void applyMaxCachedProcsAsync(int val) {
        mExecutor.execute(() -> {
            boolean ok = GameBoostHelper.applyMaxCachedProcesses(val);
            runUi(() -> {
                if (ok) {
                    mCurrentCachedProcs = val;
                    mCachedProcsStatusTv.setText("目前上限：max_cached_processes = " + val);
                    updateCachedProcButtons(val);
                    updatePresetStatusUi();
                }
                Toast.makeText(this, ok ? ("已設定熱啟動快取上限為 " + val) : "設定失敗", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void resetMaxCachedProcsAsync() {
        mExecutor.execute(() -> {
            boolean ok = GameBoostHelper.resetMaxCachedProcesses();
            runUi(() -> {
                if (ok) {
                    mCurrentCachedProcs = -1;
                    mCachedProcsStatusTv.setText("目前上限：系統預設（已還原）");
                    updateCachedProcButtons(-1);
                    updatePresetStatusUi();
                }
                Toast.makeText(this, ok ? "已還原系統預設快取上限" : "還原失敗", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void toggleFastBootApplyAsync(boolean enable) {
        mExecutor.execute(() -> {
            boolean ok = GameBoostHelper.setFastBootApplyEnabled(enable);
            runUi(() -> Toast.makeText(this, ok ? (enable ? "已開啟開機一次套用設定" : "已關閉開機套用") : "設定失敗", Toast.LENGTH_SHORT).show());
        });
    }

    private void applyVfsCachePressureAsync(int pressure) {
        final boolean force = mSwOverrideTuner.isChecked();
        mExecutor.execute(() -> {
            OpResult res = GameBoostHelper.applyVfsCachePressure(pressure, force);
            runUi(() -> {
                if (res.ok) {
                    mCurrentVfsPressure = pressure;
                    updateVfsAndUfsStatusUi();
                    updatePresetStatusUi();
                }
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
            });
        });
    }

    private void applyReadAheadAsync(int kb) {
        final boolean force = mSwOverrideTuner.isChecked();
        mExecutor.execute(() -> {
            OpResult res = GameBoostHelper.applyUfsReadAheadKb(kb, force);
            runUi(() -> {
                if (res.ok) {
                    mCurrentUfsKb = kb;
                    updateVfsAndUfsStatusUi();
                    updatePresetStatusUi();
                }
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
            });
        });
    }

    private void startBoostSelectedAsync() {
        if (mTaskRunning) return;
        final Set<String> snapshot = new LinkedHashSet<>(mSelectedPkgs);
        if (snapshot.isEmpty()) {
            Toast.makeText(this, "請先勾選至少一個遊戲或常用 App", Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean fps120 = mSwFps120.isChecked();
        final boolean doCompile = mSwSpeedProfile.isChecked();
        setBusyUi(true);
        mLogTv.setText("");
        mBoostStatusTv.setText("狀態：正在套用原生遊戲效能模式...");
        mExecutor.execute(() -> {
            GameBoostHelper.saveGameList(this, snapshot);
            ArtOptimizerHelper.OptimizeResult res = GameBoostHelper.applyGameBoostToPackages(
                    snapshot,
                    fps120,
                    doCompile,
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

    private void restoreGamesToStandardAsync() {
        if (mTaskRunning) return;
        final Set<String> snapshot = new LinkedHashSet<>(mSelectedPkgs);
        mExecutor.execute(() -> {
            OpResult res = GameBoostHelper.restoreGamesToStandard(snapshot);
            runUi(() -> {
                mBoostStatusTv.setText("狀態：" + res.message);
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
            });
        });
    }
}
