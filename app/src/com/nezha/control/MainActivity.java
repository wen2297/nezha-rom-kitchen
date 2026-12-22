package com.nezha.control;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * NezhaControl v2.7.0 - Streamlined 3-Tab OLED Control Center for Xiaomi 17 Ultra (nezha).
 *
 * Tabs:
 *   1. 總覽 (Overview): status strip, TW Profile one-tap buttons, daily controls & framework toggles
 *   2. App 規則 (App Rules): AppRulesActivity unified hub, hide/spoof/screenshot/debloat/Private DNS
 *   3. 工具 (Tools): ART optimizer (--full launcher), Play Integrity/Keybox, native hidden settings,
 *                   config backup/restore, and emergency Safe Mode Fuse isolation card.
 */
public class MainActivity extends Activity {

    private static final String[] TAB_LABELS = { "總覽", "App 規則", "工具" };
    private static final String[] CHARGE_LIMIT_LABELS = { "關閉", "80%", "85%", "90%" };
    private static final int[] CHARGE_LIMIT_VALUES = { 0, 80, 85, 90 };

    private static final String PROP_FACE_WEAK = "persist.sys.nezha.face_weak_enable";
    private static final String PROP_SKIP_COUNTDOWN = "persist.sys.nezha.skip_countdown";
    private static final String PROP_RO_CTRL_VERSION_CODE = "ro.nezha.control.version_code";

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean mDestroyed = false;

    private boolean mSyncingUi = false;
    private boolean mRootGranted = false;

    private final Button[] mTabButtons = new Button[3];
    private final ScrollView[] mTabPages = new ScrollView[3];

    // Header & banners
    private TextView mRootPillTv;
    private TextView mSafeModePillTv;
    private TextView mIntegrityPillTv;
    private LinearLayout mReadOnlyBanner;
    private LinearLayout mPkgCacheBanner;
    private TextView mPkgCacheMsgTv;

    // Tab 1: Overview
    private Switch mSwBypassCharge;
    private final Button[] mChargeLimitButtons = new Button[4];
    private Button mBtnLtpo, mBtnLock120;
    private TextView mDispStatusTv;
    private boolean mAnimExpanded = false;
    private Button mAnimCollapseBtn;
    private LinearLayout mAnimCollapseBody;
    private Switch mSwSceneAuto;
    private Switch mSwFaceWeak;
    private Switch mSwSkipCountdown;
    private Switch mSwForceMultiWin;
    private Switch mSwForceHighBlur;
    private Switch mSwFreeformLimit;
    private TextView mDiagTv;

    // Tab 2: DNS host input
    private EditText mDnsHostEt;

    // Tab 3: Safe mode fuse
    private Switch mSwSafeMode;

    private boolean isUiAlive() {
        return !mDestroyed && !isFinishing() && !isDestroyed();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiTheme.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        root.addView(buildTopHeader());
        root.addView(buildReadOnlyBanner());
        root.addView(buildPkgCacheBanner());

        FrameLayout tabHost = new FrameLayout(this);
        tabHost.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        mTabPages[0] = wrapInScroll(buildTab1Overview());
        mTabPages[1] = wrapInScroll(buildTab2AppRules());
        mTabPages[2] = wrapInScroll(buildTab3Tools());

        for (int i = 0; i < 3; i++) {
            mTabPages[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            tabHost.addView(mTabPages[i]);
        }
        root.addView(tabHost);
        root.addView(buildBottomTabBar());

        setContentView(root);
        selectTab(0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshAllStatesAsync();
    }

    @Override
    protected void onDestroy() {
        mDestroyed = true;
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private ScrollView wrapInScroll(LinearLayout content) {
        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));
        int p = UiTheme.dp(this, 14);
        content.setPadding(p, p, p, p);
        sv.addView(content);
        return sv;
    }

    private Button makeFullBtn(String label, int bg, int fg) {
        Button b = UiTheme.makePillButton(this, label, bg, fg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.topMargin = UiTheme.dp(this, 8);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout buildTopHeader() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(UiTheme.COLOR_BG_CARD);
        int p = UiTheme.dp(this, 14);
        bar.setPadding(p, UiTheme.dp(this, 12), p, UiTheme.dp(this, 10));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("NezhaControl v2.7");
        title.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        title.setTextSize(19f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topRow.addView(title);

        Button refreshBtn = UiTheme.makePillButton(this, "重新整理", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        refreshBtn.setMinHeight(UiTheme.dp(this, 34));
        refreshBtn.setOnClickListener(v -> refreshAllStatesAsync());
        topRow.addView(refreshBtn);
        bar.addView(topRow);

        TextView sub = new TextView(this);
        sub.setText(Build.MODEL + " (" + Build.DEVICE + ") · ROM 原生控制中心");
        sub.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        sub.setTextSize(11.5f);
        sub.setPadding(0, UiTheme.dp(this, 2), 0, UiTheme.dp(this, 8));
        bar.addView(sub);

        LinearLayout pillRow = new LinearLayout(this);
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        mRootPillTv = UiTheme.makePillBadge(this, "檢查 Root...", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY);
        mSafeModePillTv = UiTheme.makePillBadge(this, "正常模式", UiTheme.COLOR_GREEN, Color.WHITE);
        mIntegrityPillTv = UiTheme.makePillBadge(this, "認證檢查中", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY);

        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        mp.leftMargin = UiTheme.dp(this, 6);
        mSafeModePillTv.setLayoutParams(mp);
        LinearLayout.LayoutParams mp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        mp2.leftMargin = UiTheme.dp(this, 6);
        mIntegrityPillTv.setLayoutParams(mp2);

        pillRow.addView(mRootPillTv);
        pillRow.addView(mSafeModePillTv);
        pillRow.addView(mIntegrityPillTv);
        bar.addView(pillRow);
        return bar;
    }

    private LinearLayout buildReadOnlyBanner() {
        mReadOnlyBanner = new LinearLayout(this);
        mReadOnlyBanner.setOrientation(LinearLayout.VERTICAL);
        mReadOnlyBanner.setBackgroundColor(UiTheme.COLOR_DANGER_BG);
        int p = UiTheme.dp(this, 12);
        mReadOnlyBanner.setPadding(p, UiTheme.dp(this, 8), p, UiTheme.dp(this, 8));
        mReadOnlyBanner.setVisibility(View.GONE);
        TextView tv = new TextView(this);
        tv.setText("尚未取得 KernelSU Root 授權：目前為唯讀模式，請先授權後按「重新整理」。");
        tv.setTextColor(UiTheme.COLOR_RED);
        tv.setTextSize(12f);
        mReadOnlyBanner.addView(tv);
        return mReadOnlyBanner;
    }

    private LinearLayout buildPkgCacheBanner() {
        mPkgCacheBanner = new LinearLayout(this);
        mPkgCacheBanner.setOrientation(LinearLayout.VERTICAL);
        mPkgCacheBanner.setBackgroundColor(Color.parseColor("#2B2310"));
        int p = UiTheme.dp(this, 12);
        mPkgCacheBanner.setPadding(p, UiTheme.dp(this, 8), p, UiTheme.dp(this, 8));
        mPkgCacheBanner.setVisibility(View.GONE);

        mPkgCacheMsgTv = new TextView(this);
        mPkgCacheMsgTv.setText("偵測到 NezhaControl 版本與 ROM 標記不符，可能為 package_cache 殘留。");
        mPkgCacheMsgTv.setTextColor(UiTheme.COLOR_AMBER);
        mPkgCacheMsgTv.setTextSize(12f);
        mPkgCacheBanner.addView(mPkgCacheMsgTv);

        Button fixBtn = makeFullBtn("一鍵清除 package_cache 並重啟", UiTheme.COLOR_AMBER, Color.BLACK);
        fixBtn.setOnClickListener(v -> confirmClearPackageCacheAndReboot());
        mPkgCacheBanner.addView(fixBtn);
        return mPkgCacheBanner;
    }

    private LinearLayout buildBottomTabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(UiTheme.COLOR_BG_CARD);
        bar.setPadding(UiTheme.dp(this, 10), UiTheme.dp(this, 8), UiTheme.dp(this, 10), UiTheme.dp(this, 8));

        for (int i = 0; i < 3; i++) {
            final int idx = i;
            Button btn = UiTheme.makePillButton(this, TAB_LABELS[i], UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = UiTheme.dp(this, 8);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> selectTab(idx));
            mTabButtons[i] = btn;
            bar.addView(btn);
        }
        return bar;
    }

    private void selectTab(int index) {
        for (int i = 0; i < 3; i++) {
            boolean active = (i == index);
            mTabPages[i].setVisibility(active ? View.VISIBLE : View.GONE);
            mTabButtons[i].setBackground(UiTheme.roundedRect(
                    this, active ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_BG_ELEVATED, 12,
                    active ? 0 : UiTheme.COLOR_BORDER
            ));
            mTabButtons[i].setTextColor(active ? Color.WHITE : UiTheme.COLOR_TEXT_SECONDARY);
        }
    }

    private boolean requireRootOrWarn() {
        if (mRootGranted) return true;
        Toast.makeText(this, "目前為唯讀模式：請先在 KernelSU 授權 Root", Toast.LENGTH_SHORT).show();
        return false;
    }

    // =========================================================================
    // TAB 1: 總覽 (TW Profile + Daily Controls + Framework Switches)
    // =========================================================================
    private LinearLayout buildTab1Overview() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // Taiwan Profile Card
        LinearLayout twCard = UiTheme.makeCard(this);
        twCard.addView(UiTheme.makeSectionHeader(this, "台灣版一鍵優化（TW Profile）"));
        TextView twSub = new TextView(this);
        twSub.setText("自動偵測本機實際已安裝之台灣常用 App；嚴格不動 Doze 白名單以維持待機續航。");
        twSub.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        twSub.setTextSize(12f);
        twCard.addView(twSub);

        Button btnTwKeep = makeFullBtn("一鍵套用通訊／外送／交通保活", UiTheme.COLOR_ACCENT, Color.WHITE);
        btnTwKeep.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            previewAndRunTwKeepAlive();
        });
        twCard.addView(btnTwKeep);

        Button btnTwBank = makeFullBtn("一鍵套用台灣銀行／支付隱藏防護", UiTheme.COLOR_GREEN, Color.WHITE);
        btnTwBank.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            previewAndRunTwFinance();
        });
        twCard.addView(btnTwBank);
        page.addView(twCard);

        // Daily Controls: Battery & Refresh Rate
        LinearLayout dailyCard = UiTheme.makeCard(this);
        dailyCard.addView(UiTheme.makeSectionHeader(this, "電池與顯示高頻控制"));
        mSwBypassCharge = UiTheme.makeSwitchRow(this, dailyCard, "旁路供電保護", "插電遊玩時減少電池發熱與老化", false);
        mSwBypassCharge.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                BatteryChargeHelper.setBypassCharging(checked);
                BatteryWatchdogService.syncServiceState(this);
            });
        });

        TextView limLabel = new TextView(this);
        limLabel.setText("充電上限");
        limLabel.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        limLabel.setTextSize(12f);
        limLabel.setPadding(0, UiTheme.dp(this, 6), 0, UiTheme.dp(this, 4));
        dailyCard.addView(limLabel);

        LinearLayout limRow = new LinearLayout(this);
        limRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 4; i++) {
            final int val = CHARGE_LIMIT_VALUES[i];
            Button lb = UiTheme.makePillButton(this, CHARGE_LIMIT_LABELS[i], UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = UiTheme.dp(this, 6);
            lb.setLayoutParams(lp);
            lb.setOnClickListener(v -> {
                if (!requireRootOrWarn()) return;
                mExecutor.execute(() -> {
                    BatteryChargeHelper.setChargeLimit(val);
                    BatteryWatchdogService.syncServiceState(this);
                    mMainHandler.post(() -> {
                        if (!isUiAlive()) return;
                        highlightChargeLimit(val);
                    });
                });
            });
            mChargeLimitButtons[i] = lb;
            limRow.addView(lb);
        }
        dailyCard.addView(limRow);

        dailyCard.addView(UiTheme.makeDivider(this));
        LinearLayout hzRow = new LinearLayout(this);
        hzRow.setOrientation(LinearLayout.HORIZONTAL);
        mBtnLtpo = UiTheme.makePillButton(this, "LTPO 自適應", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        mBtnLock120 = UiTheme.makePillButton(this, "鎖定 120Hz", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        LinearLayout.LayoutParams hzLp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams hzLp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hzLp2.leftMargin = UiTheme.dp(this, 8);
        mBtnLtpo.setLayoutParams(hzLp1);
        mBtnLock120.setLayoutParams(hzLp2);
        mBtnLtpo.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                DisplayRefreshHelper.setRefreshMode(this, false);
                mMainHandler.post(() -> { if (isUiAlive()) highlightHz(false); });
            });
        });
        mBtnLock120.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                DisplayRefreshHelper.setRefreshMode(this, true);
                mMainHandler.post(() -> { if (isUiAlive()) highlightHz(true); });
            });
        });
        hzRow.addView(mBtnLtpo);
        hzRow.addView(mBtnLock120);
        dailyCard.addView(hzRow);

        mDispStatusTv = new TextView(this);
        mDispStatusTv.setText(DisplayRefreshHelper.LOW_BRIGHTNESS_NOTICE);
        mDispStatusTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        mDispStatusTv.setTextSize(11f);
        mDispStatusTv.setPadding(0, UiTheme.dp(this, 6), 0, 0);
        dailyCard.addView(mDispStatusTv);

        mSwSceneAuto = UiTheme.makeSwitchRow(this, dailyCard, "遊戲／相機自動場景檔位", "離開自動還原 LTPO 1Hz 與 standard（零輪詢）", false);
        mSwSceneAuto.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> SceneRulesHelper.setSceneAutoEnabled(checked));
        });
        page.addView(dailyCard);

        // System & Framework Enhancements Card
        LinearLayout fwCard = UiTheme.makeCard(this);
        fwCard.addView(UiTheme.makeSectionHeader(this, "系統強化開關"));
        mSwFaceWeak = UiTheme.makeSwitchRow(
                this, fwCard,
                "臉部辨識提權至 Class 2（需重開機）",
                "⚠ 安全提醒：2D 臉部強度低於指紋，僅提升至 BIOMETRIC_WEAK，絕不動指紋 Class 3",
                false
        );
        mSwFaceWeak.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                PrivilegedHelper.setProp(PROP_FACE_WEAK, checked ? "1" : "0");
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, "已更新臉部 Class 2 開關，重開機後生效", Toast.LENGTH_LONG).show();
                });
            });
        });

        mSwSkipCountdown = UiTheme.makeSwitchRow(
                this, fwCard,
                "免等安全警告 10 秒倒數",
                "僅將手機管家 4~15 秒警告倒數縮短至 0.1 秒",
                true
        );
        mSwSkipCountdown.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> PrivilegedHelper.setProp(PROP_SKIP_COUNTDOWN, checked ? "1" : "0"));
        });

        mSwForceMultiWin = UiTheme.makeSwitchRow(
                this, fwCard,
                "強制所有 App 支援自由小窗／分屏",
                "透過 Android 原生全域旗標解除不可縮放限制",
                false
        );
        mSwForceMultiWin.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            final String v = checked ? "1" : "0";
            mExecutor.execute(() -> SuExecutor.execBatch(java.util.Arrays.asList(
                    "settings put global force_resizable_activities " + v,
                    "settings put global enable_freeform_support " + v,
                    "settings put global enable_non_resizable_multi_window " + v
            ), SuExecutor.DEFAULT_TIMEOUT_MS));
        });

        mSwFreeformLimit = UiTheme.makeSwitchRow(this, fwCard, "解除同時開啟小窗數量上限", "HyperOS 自由小窗 2 → 8 個", false);
        mSwFreeformLimit.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> PrivilegedHelper.setProp(NezhaProps.PROP_FREEFORM_UNLIMITED, checked ? "1" : "0"));
        });

        mSwForceHighBlur = UiTheme.makeSwitchRow(this, fwCard, "強制開啟高階即時模糊", "跨視窗即時毛玻璃效果", false);
        mSwForceHighBlur.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> PrivilegedHelper.setProp(NezhaProps.PROP_FORCE_HIGH_BLUR, checked ? "1" : "0"));
        });
        page.addView(fwCard);

        // Collapsible animation speed presets card (default collapsed)
        LinearLayout animCard = UiTheme.makeCard(this);
        animCard.addView(UiTheme.makeSectionHeader(this, "動畫倍速微調（選配）"));
        mAnimCollapseBtn = makeFullBtn("展開進階動畫微調（預設不改動畫倍速） ▼", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY);
        mAnimCollapseBtn.setOnClickListener(v -> {
            mAnimExpanded = !mAnimExpanded;
            mAnimCollapseBody.setVisibility(mAnimExpanded ? View.VISIBLE : View.GONE);
            mAnimCollapseBtn.setText(mAnimExpanded
                    ? "收合進階動畫微調 ▲"
                    : "展開進階動畫微調（預設不改動畫倍速） ▼");
        });
        animCard.addView(mAnimCollapseBtn);

        mAnimCollapseBody = new LinearLayout(this);
        mAnimCollapseBody.setOrientation(LinearLayout.VERTICAL);
        mAnimCollapseBody.setPadding(0, UiTheme.dp(this, 8), 0, 0);
        mAnimCollapseBody.setVisibility(View.GONE);

        LinearLayout animRow = new LinearLayout(this);
        animRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnCrisp = UiTheme.makePillButton(this, "類原生 0.75x", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        Button btnFast = UiTheme.makePillButton(this, "極速 0.5x", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        Button btnStock = UiTheme.makePillButton(this, "原廠均衡 1.0x", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        btnCrisp.setTextSize(11.5f);
        btnFast.setTextSize(11.5f);
        btnStock.setTextSize(11.5f);
        LinearLayout.LayoutParams a1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams a2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams a3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        a2.leftMargin = UiTheme.dp(this, 6);
        a3.leftMargin = UiTheme.dp(this, 6);
        btnCrisp.setLayoutParams(a1);
        btnFast.setLayoutParams(a2);
        btnStock.setLayoutParams(a3);
        btnCrisp.setOnClickListener(v -> applyAnimPresetAsync(AnimationHelper.PRESET_AOSP_CRISP, "類原生微調 0.75x"));
        btnFast.setOnClickListener(v -> applyAnimPresetAsync(AnimationHelper.PRESET_FAST, "極速微調 0.5x"));
        btnStock.setOnClickListener(v -> applyAnimPresetAsync(AnimationHelper.PRESET_STOCK, "原廠均衡 1.0x"));
        animRow.addView(btnCrisp);
        animRow.addView(btnFast);
        animRow.addView(btnStock);
        mAnimCollapseBody.addView(animRow);
        animCard.addView(mAnimCollapseBody);
        page.addView(animCard);

        // Collapsible low-level diagnostics
        LinearLayout diagContent = UiTheme.makeCollapsibleSection(this, page, "底層診斷資訊（點擊展開）", false);
        mDiagTv = new TextView(this);
        mDiagTv.setText("重新整理後顯示核心模式與關鍵旗標...");
        mDiagTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        mDiagTv.setTextSize(11.5f);
        diagContent.addView(mDiagTv);

        return page;
    }

    // =========================================================================
    // TAB 2: App 規則
    // =========================================================================
    private LinearLayout buildTab2AppRules() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout hero = UiTheme.makeCard(this);
        hero.addView(UiTheme.makeSectionHeader(this, "統一 App 規則中心"));
        TextView desc = new TextView(this);
        desc.setText("支援橫向快速篩選（全部／遊戲／台灣金融／已隱藏／已斷網／已改語系／已改圖形）與 4 組折疊卡片細管。");
        desc.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        desc.setTextSize(12.5f);
        hero.addView(desc);
        Button openRules = makeFullBtn("開啟單一 App 規則管理清單", UiTheme.COLOR_ACCENT, Color.WHITE);
        openRules.setOnClickListener(v -> startActivity(new Intent(this, AppRulesActivity.class)));
        hero.addView(openRules);
        page.addView(hero);

        LinearLayout quickCard = UiTheme.makeCard(this);
        quickCard.addView(UiTheme.makeSectionHeader(this, "專項管理捷徑"));
        Button bHide = makeFullBtn("隱藏應用空間（選擇性隱藏）", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bHide.setOnClickListener(v -> startActivity(new Intent(this, HiddenAppsActivity.class)));
        quickCard.addView(bHide);

        Button bSpoof = makeFullBtn("機型模擬管理（Google 相簿 Pixel XL 等）", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bSpoof.setOnClickListener(v -> startActivity(new Intent(this, SpoofManagerActivity.class)));
        quickCard.addView(bSpoof);

        Button bSs = makeFullBtn("截圖白／黑名單管理", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bSs.setOnClickListener(v -> startActivity(new Intent(this, AppListActivity.class)));
        quickCard.addView(bSs);

        Button bDebloat = makeFullBtn("系統應用管理（凍結箱／移除）", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bDebloat.setOnClickListener(v -> startActivity(new Intent(this, DebloatManagerActivity.class)));
        quickCard.addView(bDebloat);

        Button bFast = makeFullBtn("遊戲讀取與 Page Cache 加速", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bFast.setOnClickListener(v -> startActivity(new Intent(this, FastLaunchActivity.class)));
        quickCard.addView(bFast);
        page.addView(quickCard);

        LinearLayout dnsCard = UiTheme.makeCard(this);
        dnsCard.addView(UiTheme.makeSectionHeader(this, "私人 DNS 快速磚設定"));
        TextView dnsNote = new TextView(this);
        dnsNote.setText("下拉控制中心「私人 DNS」磁貼將循環：自動 → 加密 DNS → 關閉。");
        dnsNote.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        dnsNote.setTextSize(12f);
        dnsCard.addView(dnsNote);

        mDnsHostEt = new EditText(this);
        mDnsHostEt.setSingleLine(true);
        mDnsHostEt.setHint(PrivateDnsTileService.DEFAULT_HOSTNAME);
        mDnsHostEt.setText(PrivateDnsTileService.getSavedHostname(this));
        mDnsHostEt.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        mDnsHostEt.setHintTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        dnsCard.addView(mDnsHostEt);

        Button saveDnsBtn = makeFullBtn("儲存加密 DNS 主機名稱", UiTheme.COLOR_ACCENT, Color.WHITE);
        saveDnsBtn.setOnClickListener(v -> {
            String host = mDnsHostEt.getText() != null ? mDnsHostEt.getText().toString().trim() : "";
            if (PrivateDnsTileService.saveHostname(this, host)) {
                Toast.makeText(this, "已儲存私人 DNS：" + host, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "主機名稱格式不合法（例：dns.adguard-dns.com）", Toast.LENGTH_LONG).show();
            }
        });
        dnsCard.addView(saveDnsBtn);
        page.addView(dnsCard);

        return page;
    }

    // =========================================================================
    // TAB 3: 工具 (ART, Play Integrity, Hidden Settings, Backup, Safe Mode)
    // =========================================================================
    private LinearLayout buildTab3Tools() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // ART Card
        LinearLayout artCard = UiTheme.makeCard(this);
        artCard.addView(UiTheme.makeSectionHeader(this, "ART 效能加速"));
        TextView artDesc = new TextView(this);
        artDesc.setText("一鍵使用 --full 強制編譯系統桌面／SystemUI／設定，並執行增量背景最佳化。");
        artDesc.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        artDesc.setTextSize(12f);
        artCard.addView(artDesc);
        Button btnArt = makeFullBtn("開啟 ART 效能整理", UiTheme.COLOR_ACCENT, Color.WHITE);
        btnArt.setOnClickListener(v -> startActivity(new Intent(this, ArtOptimizerActivity.class)));
        artCard.addView(btnArt);
        page.addView(artCard);

        // Play Integrity / Keybox Card
        LinearLayout kbCard = UiTheme.makeCard(this);
        kbCard.addView(UiTheme.makeSectionHeader(this, "Play Integrity / Keybox"));
        Button btnKb = makeFullBtn("開啟單軌 Keybox 與認證管理", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        btnKb.setOnClickListener(v -> startActivity(new Intent(this, IntegrityManagerActivity.class)));
        kbCard.addView(btnKb);
        page.addView(kbCard);

        // Hidden Native Settings Shortcuts
        LinearLayout hsCard = UiTheme.makeCard(this);
        hsCard.addView(UiTheme.makeSectionHeader(this, "原生隱藏設定直達車"));
        Button bNotif = makeFullBtn("通知歷程", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bNotif.setOnClickListener(v -> {
            if (!HiddenSettingsHelper.openNotificationHistory(this)) {
                Toast.makeText(this, "系統未開放通知歷程頁面", Toast.LENGTH_SHORT).show();
            }
        });
        hsCard.addView(bNotif);

        Button bRadio = makeFullBtn("工程網路資訊 (*#*#4636#*#*)", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bRadio.setOnClickListener(v -> HiddenSettingsHelper.openRadioInfo(this));
        hsCard.addView(bRadio);

        Button bBatt = makeFullBtn("原生電池詳情", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bBatt.setOnClickListener(v -> {
            if (!HiddenSettingsHelper.openBatteryUsage(this)) {
                Toast.makeText(this, "系統未開放原生電池頁面", Toast.LENGTH_SHORT).show();
            }
        });
        hsCard.addView(bBatt);

        Button bDev = makeFullBtn("開發者選項／圖形驅動", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bDev.setOnClickListener(v -> {
            if (!HiddenSettingsHelper.openDeveloperOptions(this)) {
                Toast.makeText(this, "請先開啟開發者選項", Toast.LENGTH_SHORT).show();
            }
        });
        hsCard.addView(bDev);
        page.addView(hsCard);

        // Backup & Restore Card
        LinearLayout bkCard = UiTheme.makeCard(this);
        bkCard.addView(UiTheme.makeSectionHeader(this, "設定備份與還原（不含 Keybox 私鑰）"));
        Button bExp = makeFullBtn("匯出 JSON 設定備份", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_ACCENT);
        bExp.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                ConfigBackupHelper.ExportResult er = ConfigBackupHelper.exportTimestampedBackup(this);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, er.message, Toast.LENGTH_LONG).show();
                });
            });
        });
        bkCard.addView(bExp);

        Button bImp = makeFullBtn("從最新備份檔還原（差異預覽）", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bImp.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            promptImportBackup();
        });
        bkCard.addView(bImp);
        page.addView(bkCard);

        // Danger / Safe Mode Fuse Card
        LinearLayout dangerCard = UiTheme.makeDangerCard(this);
        TextView dHdr = UiTheme.makeSectionHeader(this, "緊急安全模式（Safe Mode 熔斷）");
        dHdr.setTextColor(UiTheme.COLOR_RED);
        dangerCard.addView(dHdr);

        mSwSafeMode = UiTheme.makeSwitchRow(
                this, dangerCard,
                "全域安全熔斷 (safe_mode)",
                "開啟後所有 Nezha 框架 Hook 立即退回系統原廠行為",
                false
        );
        mSwSafeMode.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> PrivilegedHelper.setProp(NezhaProps.PROP_SAFE_MODE, checked ? "1" : "0"));
        });

        TextView cmdTv = new TextView(this);
        final String rescueCmd = "su -c \"setprop persist.sys.nezha.safe_mode 1 && reboot\"";
        cmdTv.setText("終端緊急指令：" + rescueCmd);
        cmdTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        cmdTv.setTextSize(11f);
        dangerCard.addView(cmdTv);

        Button copyCmdBtn = makeFullBtn("複製緊急恢復指令", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_RED);
        copyCmdBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("nezha_safe_mode", rescueCmd));
                Toast.makeText(this, "已複製緊急指令", Toast.LENGTH_SHORT).show();
            }
        });
        dangerCard.addView(copyCmdBtn);

        Button resetOverridesBtn = makeFullBtn("還原所有 ANGLE 與防火牆覆寫", UiTheme.COLOR_RED, Color.WHITE);
        resetOverridesBtn.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            new AlertDialog.Builder(this)
                    .setTitle("還原所有覆寫")
                    .setMessage("將清除全域 ANGLE 覆寫並清空 NEZHA_FW 斷網規則。確定執行？")
                    .setPositiveButton("確定還原", (d, w) -> mExecutor.execute(() -> {
                        AppVulkanHelper.OpResult ar = AppVulkanHelper.resetAllAngleGlobalOverrides();
                        AppFirewallHelper.OpResult fr = AppFirewallHelper.flushAllRules(this);
                        mMainHandler.post(() -> {
                            if (!isUiAlive()) return;
                            Toast.makeText(this, ar.message + "\n" + fr.message, Toast.LENGTH_LONG).show();
                        });
                    }))
                    .setNegativeButton("取消", null)
                    .show();
        });
        dangerCard.addView(resetOverridesBtn);
        page.addView(dangerCard);

        return page;
    }

    // =========================================================================
    // Actions & State Sync
    // =========================================================================
    private void previewAndRunTwKeepAlive() {
        mExecutor.execute(() -> {
            Set<String> installed = TwProfileHelper.queryInstalledPackages();
            List<String> matched = TwProfileHelper.filterInstalled(TwProfileHelper.TW_KEEPALIVE_PKGS, installed);
            mMainHandler.post(() -> {
                if (!isUiAlive()) return;
                new AlertDialog.Builder(this)
                        .setTitle("台灣版通訊／外送／交通保活")
                        .setMessage("本機偵測到 " + matched.size() + " / " + TwProfileHelper.TW_KEEPALIVE_PKGS.size()
                                + " 款預設清單 App。\n將套用 RUN_ANY_IN_BACKGROUND=allow（不加入 Doze 白名單）。確定執行？")
                        .setPositiveButton("套用", (d, w) -> mExecutor.execute(() -> {
                            TwProfileHelper.ApplyResult r = TwProfileHelper.applyTwKeepAlive();
                            mMainHandler.post(() -> {
                                if (!isUiAlive()) return;
                                Toast.makeText(this, r.summary, Toast.LENGTH_LONG).show();
                            });
                        }))
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    private void previewAndRunTwFinance() {
        mExecutor.execute(() -> {
            Set<String> installed = TwProfileHelper.queryInstalledPackages();
            List<String> matched = TwProfileHelper.filterInstalled(TwProfileHelper.TW_FINANCE_PKGS, installed);
            mMainHandler.post(() -> {
                if (!isUiAlive()) return;
                new AlertDialog.Builder(this)
                        .setTitle("台灣銀行／行動支付隱藏防護")
                        .setMessage("本機偵測到 " + matched.size() + " / " + TwProfileHelper.TW_FINANCE_PKGS.size()
                                + " 款金融支付 App。\n將加入選擇性隱藏＋Keybox 目標並排除 ANGLE。確定執行？")
                        .setPositiveButton("套用", (d, w) -> mExecutor.execute(() -> {
                            TwProfileHelper.ApplyResult r = TwProfileHelper.applyTwFinanceProtection(this);
                            mMainHandler.post(() -> {
                                if (!isUiAlive()) return;
                                Toast.makeText(this, r.summary, Toast.LENGTH_LONG).show();
                            });
                        }))
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    private void promptImportBackup() {
        mExecutor.execute(() -> {
            String latest = ConfigBackupHelper.findLatestBackupPath();
            String raw = ConfigBackupHelper.readFileUtf8(latest);
            ConfigBackupHelper.ValidationResult vr = ConfigBackupHelper.validateImportJson(raw);
            if (!vr.valid) {
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, vr.message, Toast.LENGTH_LONG).show();
                });
                return;
            }
            JSONObject current = ConfigBackupHelper.buildCurrentConfigJson(this);
            String preview = ConfigBackupHelper.buildDiffPreview(current, vr.json);
            mMainHandler.post(() -> {
                if (!isUiAlive()) return;
                new AlertDialog.Builder(this)
                        .setTitle("確認還原設定（" + vr.message + "）")
                        .setMessage(preview)
                        .setPositiveButton("確定套用", (d2, w2) -> mExecutor.execute(() -> {
                            ConfigBackupHelper.ApplyResult ar = ConfigBackupHelper.applyValidatedConfigDetailed(this, vr.json);
                            mMainHandler.post(() -> {
                                if (!isUiAlive()) return;
                                Toast.makeText(this, ar.message, Toast.LENGTH_LONG).show();
                                refreshAllStatesAsync();
                            });
                        }))
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    private void confirmClearPackageCacheAndReboot() {
        new AlertDialog.Builder(this)
                .setTitle("清除 package_cache 並重啟")
                .setMessage("將清除 /data/system/package_cache/* 並立即重啟以載入最新系統 App 版本，不會清除 App 資料。")
                .setPositiveButton("執行並重啟", (d, w) -> mExecutor.execute(() ->
                        SuExecutor.execRoot("rm -rf /data/system/package_cache/* && reboot")
                ))
                .setNegativeButton("取消", null)
                .show();
    }

    private void highlightChargeLimit(int val) {
        for (int i = 0; i < 4; i++) {
            boolean on = CHARGE_LIMIT_VALUES[i] == val;
            mChargeLimitButtons[i].setBackground(UiTheme.roundedRect(
                    this, on ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_BG_ELEVATED, 10,
                    on ? 0 : UiTheme.COLOR_BORDER
            ));
            mChargeLimitButtons[i].setTextColor(on ? Color.WHITE : UiTheme.COLOR_TEXT_SECONDARY);
        }
    }

    private void highlightHz(boolean locked120) {
        mBtnLtpo.setBackground(UiTheme.roundedRect(this, !locked120 ? UiTheme.COLOR_GREEN : UiTheme.COLOR_BG_ELEVATED, 10, !locked120 ? 0 : UiTheme.COLOR_BORDER));
        mBtnLtpo.setTextColor(!locked120 ? Color.WHITE : UiTheme.COLOR_TEXT_SECONDARY);
        mBtnLock120.setBackground(UiTheme.roundedRect(this, locked120 ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_BG_ELEVATED, 10, locked120 ? 0 : UiTheme.COLOR_BORDER));
        mBtnLock120.setTextColor(locked120 ? Color.WHITE : UiTheme.COLOR_TEXT_SECONDARY);
    }

    private void applyAnimPresetAsync(AnimationHelper.AnimConfig cfg, String label) {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            final boolean ok = AnimationHelper.applyConfig(this, cfg);
            mMainHandler.post(() -> {
                if (!isUiAlive()) return;
                Toast.makeText(this, ok ? ("已套用：" + label) : ("套用失敗：" + label), Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void refreshAllStatesAsync() {
        mExecutor.execute(() -> {
            final boolean rootOk = PrivilegedHelper.isRootAvailable();
            final boolean safeMode = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_SAFE_MODE, "0"));
            final boolean bypass = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_BYPASS_CHARGE, "0"));
            final int chargeLim = PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0);
            final boolean lock120 = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_LOCK_120HZ, "0"));
            final DisplayRefreshHelper.DisplayRefreshStatus dispStatus = DisplayRefreshHelper.inspectStatus(this);
            final boolean sceneAuto = SceneRulesHelper.isSceneAutoEnabled();
            final boolean faceWeak = "1".equals(PrivilegedHelper.getProp(PROP_FACE_WEAK, "0"));
            final boolean skipCd = !"0".equals(PrivilegedHelper.getProp(PROP_SKIP_COUNTDOWN, "1"));
            final boolean freeform = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_FREEFORM_UNLIMITED, "0"));
            final boolean blur = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_FORCE_HIGH_BLUR, "0"));
            final boolean multiWin = "1".equals(PrivilegedHelper.getSetting(this, "global", "force_resizable_activities", "0"));
            final boolean kbOn = "1".equals(PrivilegedHelper.getProp(IntegrityHelper.PROP_KEYBOX_ENABLE, "0"));
            final String romVer = PrivilegedHelper.getProp("ro.nezha.rom.version", "2.7.0");
            final String romCtrlCode = PrivilegedHelper.getProp(PROP_RO_CTRL_VERSION_CODE, "");
            final String buildTs = PrivilegedHelper.getProp("ro.nezha.rom.build_ts", "");

            String localVcode = "";
            try {
                PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                localVcode = String.valueOf(pi.getLongVersionCode());
            } catch (Throwable ignored) {
            }
            final boolean cacheMismatch = !romCtrlCode.isEmpty() && !localVcode.isEmpty() && !romCtrlCode.equals(localVcode);
            final String dispSummary = "目前 min=" + dispStatus.minRefreshRate
                    + "Hz / peak=" + dispStatus.peakRefreshRate
                    + "Hz / dynamic_fps=" + (dispStatus.dynamicFps == null || dispStatus.dynamicFps.isEmpty() ? "-" : dispStatus.dynamicFps);
            final String diag = "ROM v" + romVer + " | build_ts=" + (buildTs.isEmpty() ? "-" : buildTs)
                    + "\nprop control_code=" + (romCtrlCode.isEmpty() ? "-" : romCtrlCode)
                    + " | apk=" + localVcode
                    + "\n" + dispSummary
                    + "\nface_weak_enable=" + (faceWeak ? "1" : "0")
                    + " | skip_countdown=" + (skipCd ? "1" : "0")
                    + " | safe_mode=" + (safeMode ? "1" : "0");

            mMainHandler.post(() -> {
                if (!isUiAlive()) return;
                mRootGranted = rootOk;
                mReadOnlyBanner.setVisibility(rootOk ? View.GONE : View.VISIBLE);
                mRootPillTv.setText(rootOk ? "Root 已授權" : "唯讀模式");
                mRootPillTv.setBackground(UiTheme.roundedRect(this, rootOk ? UiTheme.COLOR_GREEN : UiTheme.COLOR_RED, 999, 0));
                mRootPillTv.setTextColor(Color.WHITE);

                mSafeModePillTv.setText(safeMode ? "安全熔斷 ON" : "正常模式");
                mSafeModePillTv.setBackground(UiTheme.roundedRect(this, safeMode ? UiTheme.COLOR_RED : UiTheme.COLOR_BG_ELEVATED, 999, 0));
                mSafeModePillTv.setTextColor(safeMode ? Color.WHITE : UiTheme.COLOR_TEXT_SECONDARY);

                mIntegrityPillTv.setText(kbOn ? "Keybox 啟用" : "Keybox 關閉");
                mIntegrityPillTv.setBackground(UiTheme.roundedRect(this, kbOn ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_BG_ELEVATED, 999, 0));
                mIntegrityPillTv.setTextColor(kbOn ? Color.WHITE : UiTheme.COLOR_TEXT_SECONDARY);

                mPkgCacheBanner.setVisibility(cacheMismatch ? View.VISIBLE : View.GONE);
                if (cacheMismatch) {
                    mPkgCacheMsgTv.setText("偵測到 NezhaControl 版本不符（ROM=" + romCtrlCode + ", App 實際執行），建議清除 package_cache。");
                }

                mSyncingUi = true;
                mSwBypassCharge.setChecked(bypass);
                highlightChargeLimit(chargeLim);
                highlightHz(lock120);
                mDispStatusTv.setText(dispSummary + "\n" + DisplayRefreshHelper.LOW_BRIGHTNESS_NOTICE);
                mSwSceneAuto.setChecked(sceneAuto);
                mSwFaceWeak.setChecked(faceWeak);
                mSwSkipCountdown.setChecked(skipCd);
                mSwForceMultiWin.setChecked(multiWin);
                mSwFreeformLimit.setChecked(freeform);
                mSwForceHighBlur.setChecked(blur);
                mSwSafeMode.setChecked(safeMode);
                mSyncingUi = false;

                mDiagTv.setText(diag);
            });
        });
    }
}
