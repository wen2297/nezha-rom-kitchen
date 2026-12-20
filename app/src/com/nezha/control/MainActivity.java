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
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * NezhaControl v2.4 - 100% ROM-Native 4-Tab Control Center for Xiaomi 17 Ultra (nezha).
 *
 * Zero LSPosed, zero Zygisk, zero TrickyStore/PIF modules, zero third-party installer app,
 * zero background polling. Installed as a normal system app at
 * /system_ext/app/NezhaControl/NezhaControl.apk (zero privapp-permissions dependency).
 */
public class MainActivity extends Activity {

    private static final String[] TAB_LABELS = {
            "系統框架",
            "三綠Keybox",
            "電池應用",
            "重啟救援"
    };

    private static final String[] SS_MODE_LABELS = {"關閉", "全域", "白名單", "黑名單"};
    private static final String[] CHARGE_LIMIT_LABELS = {"關閉", "80%", "85%", "90%"};
    private static final int[] CHARGE_LIMIT_VALUES = {0, 80, 85, 90};

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private boolean mSyncingUi = false;
    private boolean mRootGranted = false;

    // Header, Root read-only banner & package_cache version mismatch banner
    private TextView mHeaderSubTv;
    private TextView mRootBadgeTv;
    private LinearLayout mReadOnlyBanner;
    private LinearLayout mPkgCacheBanner;
    private TextView mPkgCacheMsgTv;

    // 4-Tab navigation
    private final Button[] mTabButtons = new Button[4];
    private final ScrollView[] mTabPages = new ScrollView[4];

    // Tab 1: Safe Mode Fuse, System, Framework, Hidden Space, Per-App Spoof, Native Install Bypass, Timed Sig Bypass
    private Switch mSwSafeMode;
    private TextView mTimedSigTv;
    private Switch mSwDowngrade, mSwDisableSig, mSwSigMismatch;
    private final Button[] mSsModeButtons = new Button[4];
    private Button mManageSsAppsBtn;
    private Switch mSwFreeformLimit, mSwForceHighBlur;
    private Button mHiddenAppsBtn;
    private Switch mSwPhotosPixelXl;
    private Button mManageSpoofBtn;
    private Switch mSwSkipInstallScan, mSwUseNativeInstaller;
    private TextView mNativeInstallerNoteTv;

    // Tab 2: ROM-Native Keybox (Zero TrickyStore/Zygisk)
    private TextView mKeyboxDashTv;
    private Switch mSwKeyboxEnable;
    private Button mRestoreKbBtn;

    // Tab 3: Battery, Display, DC Dashboard, Creative Mode, Hardware Probe, Fast Launch, ART Optimizer
    private TextView mBatteryStatsTv;
    private LinearLayout mHardwareChargeCard;
    private TextView mChargeNodeTv;
    private Switch mSwBypassCharge;
    private final Button[] mChargeLimitButtons = new Button[4];
    private Button mBtnLtpo, mBtnLock120;
    private Switch mSwHzOverlay;
    private TextView mDisplayDiagTv;
    private TextView mDimmingDashTv;
    private String mLastDimmingReport = "";
    private Switch mSwCreativeMode;
    private TextView mHwProbeTv;
    private Switch mSwTouch300Hz;

    private Button mFastLaunchBtn;
    private boolean mAnimExpanded = false;
    private Button mAnimCollapseBtn;
    private LinearLayout mAnimCollapseBody;
    private AnimationHelper.AnimConfig mAnimConfig = AnimationHelper.PRESET_STOCK;
    private Button mAnimPresetCrispBtn, mAnimPresetFastBtn, mAnimPresetStockBtn;
    private Button mBtnWindowScale, mBtnTransitionScale, mBtnAnimatorScale;
    private final Button[] mMiuiRateBtns = new Button[3];
    private Switch mSwAnimBootApply;
    private TextView mBlurPerfNoticeTv;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        root.addView(buildTopHeader());
        root.addView(buildReadOnlyBanner());
        root.addView(buildPkgCacheBanner());

        FrameLayout tabHost = new FrameLayout(this);
        tabHost.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        mTabPages[0] = wrapInScroll(buildTab1Framework());
        mTabPages[1] = wrapInScroll(buildTab2Keybox());
        mTabPages[2] = wrapInScroll(buildTab3BatteryApps());
        mTabPages[3] = wrapInScroll(buildTab4Rescue());

        for (int i = 0; i < 4; i++) {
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
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private ScrollView wrapInScroll(LinearLayout content) {
        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));
        int p = UiKit.dp(this, 14);
        content.setPadding(p, p, p, p);
        sv.addView(content);
        return sv;
    }

    private LinearLayout buildTopHeader() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(UiKit.COLOR_BG_CARD);
        int p = UiKit.dp(this, 14);
        bar.setPadding(p, UiKit.dp(this, 12), p, UiKit.dp(this, 10));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("NezhaControl v2.7");
        title.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(19f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topRow.addView(title);

        Button refreshBtn = UiKit.makePillButton(this, "重新整理", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        refreshBtn.setOnClickListener(v -> refreshAllStatesAsync());
        topRow.addView(refreshBtn);
        bar.addView(topRow);

        mHeaderSubTv = new TextView(this);
        mHeaderSubTv.setText(Build.MODEL + " (" + Build.DEVICE + ") · ROM 原生零外掛版");
        mHeaderSubTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        mHeaderSubTv.setTextSize(11.5f);
        mHeaderSubTv.setPadding(0, UiKit.dp(this, 2), 0, UiKit.dp(this, 4));
        bar.addView(mHeaderSubTv);

        mRootBadgeTv = new TextView(this);
        mRootBadgeTv.setText("正在檢查 KernelSU Root 狀態...");
        mRootBadgeTv.setTextColor(UiKit.COLOR_CYAN);
        mRootBadgeTv.setTextSize(12f);
        mRootBadgeTv.setTypeface(Typeface.DEFAULT_BOLD);
        bar.addView(mRootBadgeTv);

        return bar;
    }

    private LinearLayout buildReadOnlyBanner() {
        mReadOnlyBanner = new LinearLayout(this);
        mReadOnlyBanner.setOrientation(LinearLayout.VERTICAL);
        mReadOnlyBanner.setBackgroundColor(Color.parseColor("#3B1D1D"));
        int p = UiKit.dp(this, 12);
        mReadOnlyBanner.setPadding(p, UiKit.dp(this, 8), p, UiKit.dp(this, 8));
        mReadOnlyBanner.setVisibility(View.GONE);

        TextView tv = new TextView(this);
        tv.setText("⚠ 尚未取得 KernelSU Root 授權：目前為安全唯讀模式，請先於 KernelSU 管理器授權 NezhaControl 後點擊「重新整理」。");
        tv.setTextColor(Color.parseColor("#FCA5A5"));
        tv.setTextSize(12f);
        mReadOnlyBanner.addView(tv);
        return mReadOnlyBanner;
    }

    private LinearLayout buildPkgCacheBanner() {
        mPkgCacheBanner = new LinearLayout(this);
        mPkgCacheBanner.setOrientation(LinearLayout.VERTICAL);
        mPkgCacheBanner.setBackgroundColor(Color.parseColor("#3B2E12"));
        int p = UiKit.dp(this, 12);
        mPkgCacheBanner.setPadding(p, UiKit.dp(this, 8), p, UiKit.dp(this, 8));
        mPkgCacheBanner.setVisibility(View.GONE);

        mPkgCacheMsgTv = new TextView(this);
        mPkgCacheMsgTv.setText("⚠ 偵測到 NezhaControl 版本與 ROM 內建標記不符，可能為系統 package_cache 殘留。");
        mPkgCacheMsgTv.setTextColor(Color.parseColor("#FDE68A"));
        mPkgCacheMsgTv.setTextSize(12f);
        mPkgCacheBanner.addView(mPkgCacheMsgTv);

        Button fixCacheBtn = UiKit.makePillButton(this, "一鍵清除 package_cache 並重啟", UiKit.COLOR_AMBER, Color.BLACK);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.topMargin = UiKit.dp(this, 6);
        fixCacheBtn.setLayoutParams(lp);
        fixCacheBtn.setOnClickListener(v -> confirmClearPackageCacheAndReboot());
        mPkgCacheBanner.addView(fixCacheBtn);
        return mPkgCacheBanner;
    }

    private LinearLayout buildBottomTabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(UiKit.COLOR_BG_CARD);
        int padV = UiKit.dp(this, 8);
        int padH = UiKit.dp(this, 6);
        bar.setPadding(padH, padV, padH, padV);

        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button btn = UiKit.makePillButton(this, TAB_LABELS[i], UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_SECONDARY);
            btn.setTextSize(12f);
            btn.setPadding(UiKit.dp(this, 4), UiKit.dp(this, 8), UiKit.dp(this, 4), UiKit.dp(this, 8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            );
            if (i > 0) lp.leftMargin = UiKit.dp(this, 5);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> selectTab(idx));
            mTabButtons[i] = btn;
            bar.addView(btn);
        }
        return bar;
    }

    private void selectTab(int index) {
        for (int i = 0; i < 4; i++) {
            boolean active = (i == index);
            mTabPages[i].setVisibility(active ? View.VISIBLE : View.GONE);
            mTabButtons[i].setBackground(UiKit.roundedRect(
                    this, active ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0
            ));
            mTabButtons[i].setTextColor(active ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
        }
    }

    private boolean requireRootOrWarn() {
        if (mRootGranted) return true;
        Toast.makeText(this, "目前為唯讀模式：請先在 KernelSU 管理器授權 Root", Toast.LENGTH_SHORT).show();
        return false;
    }

    // =========================================================================
    // TAB 1: 系統框架 · Per-App 機型模擬 · 免安全掃描安裝
    // =========================================================================
    private LinearLayout buildTab1Framework() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // Safe Mode Fuse Card (global bypass for all Nezha framework hooks)
        LinearLayout fuseCard = UiKit.makeCard(this);
        fuseCard.addView(UiKit.makeSectionHeader(this, "全域安全熔斷開關 (Safe Mode Fuse)"));

        mSwSafeMode = UiKit.addSwitchRow(
                this, fuseCard,
                "啟用全域安全熔斷 (persist.sys.nezha.safe_mode)",
                "開啟後立刻旁路所有框架 Hook（簽章繞過、降級、截圖、隱藏應用、機型模擬、Keybox、毛玻璃）並回傳原廠行為",
                false
        );
        mSwSafeMode.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleSafeModeAsync(checked);
        });

        TextView fuseHint = new TextView(this);
        fuseHint.setText("緊急一行恢復指令 (Termux / KSU)：\nsu -c \"setprop persist.sys.nezha.safe_mode 1 && reboot\"");
        fuseHint.setTextColor(UiKit.COLOR_AMBER);
        fuseHint.setTextSize(11.5f);
        fuseHint.setPadding(0, UiKit.dp(this, 6), 0, 0);
        fuseHint.setTextIsSelectable(true);
        fuseCard.addView(fuseHint);
        page.addView(fuseCard);

        // Unified Single-App Rule Manager entry
        LinearLayout rulesCard = UiKit.makeCard(this);
        rulesCard.addView(UiKit.makeSectionHeader(this, "統一單一 App 規則管理（隱藏／截圖／遊戲／模擬／ART）"));
        Button rulesBtn = UiKit.makePillButton(this, "開啟單一 App 規則管理頁", UiKit.COLOR_BLUE, Color.WHITE);
        rulesBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        rulesBtn.setOnClickListener(v -> startActivity(new Intent(this, AppRulesActivity.class)));
        rulesCard.addView(rulesBtn);
        page.addView(rulesCard);

        // Card 0: ROM-Native Hidden App Space (Zero LSPosed)
        LinearLayout hideCard = UiKit.makeCard(this);
        hideCard.addView(UiKit.makeSectionHeader(this, "ROM 原生隱藏應用空間（防 Play 商店與系統偵測 · 零外掛）"));

        TextView hideDesc = new TextView(this);
        hideDesc.setText(
                "於 services.jar 原生過濾套件可見性（核心系統與自查永不攔截）：可自由隱藏已下載的第三方 App，"
                        + "令桌面／Play 商店／系統掃描與其他第三方 App 均偵測不到，並支援從空間內直接啟動。"
        );
        hideDesc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        hideDesc.setTextSize(12f);
        hideDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        hideCard.addView(hideDesc);

        mHiddenAppsBtn = UiKit.makePillButton(this, "開啟隱藏應用空間", UiKit.COLOR_BLUE, Color.WHITE);
        mHiddenAppsBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        mHiddenAppsBtn.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            startActivity(new Intent(this, HiddenAppsActivity.class));
        });
        hideCard.addView(mHiddenAppsBtn);
        page.addView(hideCard);

        // Card 1: Per-App Device Spoofing (ROM-Native, zero LSPosed)
        LinearLayout spoofCard = UiKit.makeCard(this);
        spoofCard.addView(UiKit.makeSectionHeader(this, "Per-App 機型模擬（ROM 原生 · 零 LSPosed）"));

        mSwPhotosPixelXl = UiKit.addSwitchRow(
                this, spoofCard,
                "Google 相簿 → Pixel XL 無限原始畫質",
                "模擬 marlin 並自動放行 NEXUS_PRELOAD／隱藏 PIXEL_2017..2026_EXPERIENCE",
                false
        );
        mSwPhotosPixelXl.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) togglePhotosPixelXlAsync(checked);
        });

        LinearLayout spoofBtnRow = new LinearLayout(this);
        spoofBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams sbrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        sbrLp.topMargin = UiKit.dp(this, 10);
        spoofBtnRow.setLayoutParams(sbrLp);

        mManageSpoofBtn = UiKit.makePillButton(this, "自訂 App 模擬清單", UiKit.COLOR_BLUE, Color.WHITE);
        LinearLayout.LayoutParams msLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        msLp.rightMargin = UiKit.dp(this, 8);
        mManageSpoofBtn.setLayoutParams(msLp);
        mManageSpoofBtn.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            startActivity(new Intent(this, SpoofManagerActivity.class));
        });
        spoofBtnRow.addView(mManageSpoofBtn);

        Button stopPhotosBtn = UiKit.makePillButton(this, "強停相簿生效", UiKit.COLOR_PILL_OFF, UiKit.COLOR_CYAN);
        stopPhotosBtn.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                boolean ok = SpoofHelper.forceStopPackage(SpoofHelper.PHOTOS_PKG);
                mMainHandler.post(() -> Toast.makeText(this, ok ? "已強制停止 Google 相簿" : "操作失敗", Toast.LENGTH_SHORT).show());
            });
        });
        spoofBtnRow.addView(stopPhotosBtn);
        spoofCard.addView(spoofBtnRow);
        page.addView(spoofCard);

        // Card 2: Native APK Install Security Scan Bypass (Zero InstallerX)
        LinearLayout instCard = UiKit.makeCard(this);
        instCard.addView(UiKit.makeSectionHeader(this, "免安全檢查安裝 APK（ROM 原生 · 零外掛）"));

        mSwSkipInstallScan = UiKit.addSwitchRow(
                this, instCard,
                "停用安裝 APK 安全檢查提醒",
                "寫入 persist.sys.nezha.skip_install_scan 與系統驗證器設定（開機一次套用，零常駐）",
                true
        );
        mSwSkipInstallScan.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleSkipInstallScanAsync(checked);
        });

        instCard.addView(UiKit.makeDivider(this));

        mSwUseNativeInstaller = UiKit.addSwitchRow(
                this, instCard,
                "切換為系統原生無倒數安裝器",
                "僅在偵測到已啟用的原生 Google/AOSP 安裝器時才開放切換，絕不鎖死安裝功能",
                false
        );
        mSwUseNativeInstaller.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleUseNativeInstallerAsync(checked);
        });

        mNativeInstallerNoteTv = new TextView(this);
        mNativeInstallerNoteTv.setText("正在偵測備用系統原生安裝器...");
        mNativeInstallerNoteTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        mNativeInstallerNoteTv.setTextSize(11.5f);
        mNativeInstallerNoteTv.setPadding(0, UiKit.dp(this, 4), 0, 0);
        instCard.addView(mNativeInstallerNoteTv);
        page.addView(instCard);

        // Card 2.5: Timed / On-Demand Signature Bypass (non-persistent sys.nezha.sig_bypass_until)
        LinearLayout timedCard = UiKit.makeCard(this);
        timedCard.addView(UiKit.makeSectionHeader(this, "簽章繞過「限時／按需授權」（重開機自動歸零）"));

        mTimedSigTv = new TextView(this);
        mTimedSigTv.setText("目前狀態：安全模式（預設關閉常駐繞過）");
        mTimedSigTv.setTextColor(UiKit.COLOR_GREEN);
        mTimedSigTv.setTextSize(12f);
        mTimedSigTv.setPadding(0, 0, 0, UiKit.dp(this, 8));
        timedCard.addView(mTimedSigTv);

        LinearLayout timedRow = new LinearLayout(this);
        timedRow.setOrientation(LinearLayout.HORIZONTAL);
        Button timed30Btn = UiKit.makePillButton(this, "臨時安裝模式 30 分鐘", UiKit.COLOR_AMBER, Color.BLACK);
        LinearLayout.LayoutParams t30Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        t30Lp.rightMargin = UiKit.dp(this, 8);
        timed30Btn.setLayoutParams(t30Lp);
        timed30Btn.setOnClickListener(v -> enableTimedSigBypass30mAsync());
        timedRow.addView(timed30Btn);

        Button lockSafeBtn = UiKit.makePillButton(this, "立即鎖回安全模式", UiKit.COLOR_RED, Color.WHITE);
        lockSafeBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        lockSafeBtn.setOnClickListener(v -> lockSigBypassNowAsync());
        timedRow.addView(lockSafeBtn);
        timedCard.addView(timedRow);
        page.addView(timedCard);

        // Card 3: Core Patches (Manual Persistent)
        LinearLayout coreCard = UiKit.makeCard(this);
        coreCard.addView(UiKit.makeSectionHeader(this, "進階手動常駐破解（⚠ 常駐放行有安全風險，建議改用上方 30 分鐘限時模式）"));

        mSwDowngrade = UiKit.addSwitchRow(
                this, coreCard,
                "允許降級安裝 (Allow Downgrade)",
                "略過 PackageManagerService checkDowngrade 版本檢查",
                false
        );
        mSwDowngrade.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) setNezhaPropAsync(NezhaProps.PROP_ALLOW_DOWNGRADE, checked ? "1" : "0", "允許降級安裝");
        });

        coreCard.addView(UiKit.makeDivider(this));

        mSwDisableSig = UiKit.addSwitchRow(
                this, coreCard,
                "停用 APK 簽名驗證 (Disable Signature Verify)",
                "跳過 ApkSignatureVerifier 完整雜湊校驗",
                false
        );
        mSwDisableSig.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) setNezhaPropAsync(NezhaProps.PROP_DISABLE_SIG_VERIFY, checked ? "1" : "0", "停用簽名驗證");
        });

        coreCard.addView(UiKit.makeDivider(this));

        mSwSigMismatch = UiKit.addSwitchRow(
                this, coreCard,
                "允許不同簽名覆蓋 (Allow Signature Mismatch)",
                "跳過 compareSignatures 與 SigningDetails 憑證比對",
                false
        );
        mSwSigMismatch.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) setNezhaPropAsync(NezhaProps.PROP_ALLOW_SIG_MISMATCH, checked ? "1" : "0", "允許不同簽名覆蓋");
        });

        Button disableAllBtn = UiKit.makePillButton(this, "一鍵全部關閉核心破解", UiKit.COLOR_RED, Color.WHITE);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        dLp.topMargin = UiKit.dp(this, 10);
        disableAllBtn.setLayoutParams(dLp);
        disableAllBtn.setOnClickListener(v -> disableAllCorePatchesAsync());
        coreCard.addView(disableAllBtn);
        page.addView(coreCard);

        // Card 4: FLAG_SECURE Screenshot Bypass + HyperOS Freeform / Blur
        LinearLayout ssCard = UiKit.makeCard(this);
        ssCard.addView(UiKit.makeSectionHeader(this, "截圖解除 · 小窗上限 · 高階毛玻璃"));

        LinearLayout ssRow = new LinearLayout(this);
        ssRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 4; i++) {
            final int mode = i;
            Button btn = UiKit.makePillButton(this, SS_MODE_LABELS[i], UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = UiKit.dp(this, 6);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> setScreenshotModeAsync(mode));
            mSsModeButtons[i] = btn;
            ssRow.addView(btn);
        }
        ssCard.addView(ssRow);

        mManageSsAppsBtn = UiKit.makePillButton(this, "管理截圖白名單 / 黑名單 App", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_CYAN);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        mLp.topMargin = UiKit.dp(this, 8);
        mManageSsAppsBtn.setLayoutParams(mLp);
        mManageSsAppsBtn.setOnClickListener(v -> startActivity(new Intent(this, AppListActivity.class)));
        ssCard.addView(mManageSsAppsBtn);

        ssCard.addView(UiKit.makeDivider(this));

        mSwFreeformLimit = UiKit.addSwitchRow(
                this, ssCard,
                "解除小窗同開數量上限 (2 → 8)",
                "persist.sys.nezha.freeform_unlimited",
                false
        );
        mSwFreeformLimit.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) setNezhaPropAsync(NezhaProps.PROP_FREEFORM_UNLIMITED, checked ? "1" : "0", "解除小窗上限");
        });

        ssCard.addView(UiKit.makeDivider(this));

        mSwForceHighBlur = UiKit.addSwitchRow(
                this, ssCard,
                "強制開啟高階即時毛玻璃模糊",
                "persist.sys.nezha.force_high_blur",
                false
        );
        mSwForceHighBlur.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) setNezhaPropAsync(NezhaProps.PROP_FORCE_HIGH_BLUR, checked ? "1" : "0", "強制高階毛玻璃");
        });

        page.addView(ssCard);
        return page;
    }

    // =========================================================================
    // TAB 2: 三綠 Keybox 管理（100% ROM 原生 · 零 TrickyStore / 零 Zygisk）
    // =========================================================================
    private LinearLayout buildTab2Keybox() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // Status & Live Toggle Card
        LinearLayout dashCard = UiKit.makeCard(this);
        dashCard.addView(UiKit.makeSectionHeader(this, "ROM 原生 Keybox 引擎（零 TrickyStore / 零 Zygisk）"));

        mSwKeyboxEnable = UiKit.addSwitchRow(
                this, dashCard,
                "啟用 ROM 原生 Keybox 憑證鏈攔截",
                "關閉後立即退回原廠硬體證書鏈（免重開機），僅對目標套件生效",
                false
        );
        mSwKeyboxEnable.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleKeyboxEnableAsync(checked);
        });

        dashCard.addView(UiKit.makeDivider(this));

        mKeyboxDashTv = new TextView(this);
        mKeyboxDashTv.setText("正在檢查 /data/system/nezha_keybox.xml 狀態...");
        mKeyboxDashTv.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        mKeyboxDashTv.setTextSize(12.5f);
        mKeyboxDashTv.setLineSpacing(UiKit.dp(this, 3), 1f);
        dashCard.addView(mKeyboxDashTv);
        page.addView(dashCard);

        // Import & Validation Card
        LinearLayout kbCard = UiKit.makeCard(this);
        kbCard.addView(UiKit.makeSectionHeader(this, "Keybox 匯入與自動驗證（支援純 XML / 多層 Base64）"));

        TextView kbDesc = new TextView(this);
        kbDesc.setText("寫入前強制驗證 XML 結構與 PEM 私鑰/憑證鏈可解析，覆蓋前自動備份為 nezha_keybox.xml.bak，寫入後自動重啟 gms.unstable 立即生效。");
        kbDesc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        kbDesc.setTextSize(12f);
        kbDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        kbCard.addView(kbDesc);

        LinearLayout kbRow = new LinearLayout(this);
        kbRow.setOrientation(LinearLayout.HORIZONTAL);
        Button urlBtn = UiKit.makePillButton(this, "貼上 URL 匯入", UiKit.COLOR_BLUE, Color.WHITE);
        urlBtn.setOnClickListener(v -> showImportKeyboxUrlDialog());
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        uLp.rightMargin = UiKit.dp(this, 8);
        urlBtn.setLayoutParams(uLp);
        kbRow.addView(urlBtn);

        Button fileBtn = UiKit.makePillButton(this, "本機檔案匯入", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        fileBtn.setOnClickListener(v -> showImportKeyboxFileDialog());
        fileBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        kbRow.addView(fileBtn);
        kbCard.addView(kbRow);

        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        aLp.topMargin = UiKit.dp(this, 8);
        actRow.setLayoutParams(aLp);

        mRestoreKbBtn = UiKit.makePillButton(this, "還原上次備份", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_CYAN);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rLp.rightMargin = UiKit.dp(this, 8);
        mRestoreKbBtn.setLayoutParams(rLp);
        mRestoreKbBtn.setOnClickListener(v -> restoreKeyboxAsync());
        actRow.addView(mRestoreKbBtn);

        Button clearBtn = UiKit.makePillButton(this, "清除並復原原廠", UiKit.COLOR_RED, Color.WHITE);
        clearBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        clearBtn.setOnClickListener(v -> clearKeyboxAsync());
        actRow.addView(clearBtn);
        kbCard.addView(actRow);

        Button targetBtn = UiKit.makePillButton(this, "管理 Keybox 目標套件清單 (gms / vending / gsf)", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_CYAN);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        tLp.topMargin = UiKit.dp(this, 10);
        targetBtn.setLayoutParams(tLp);
        targetBtn.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            startActivity(new Intent(this, TargetListActivity.class));
        });
        kbCard.addView(targetBtn);
        page.addView(kbCard);

        // Play Store / Wallet Fix Card
        LinearLayout fixCard = UiKit.makeCard(this);
        fixCard.addView(UiKit.makeSectionHeader(this, "Play 商店與 Google 錢包快取修復"));

        Button fixBtn = UiKit.makePillButton(this, "一鍵修復 Play 商店 / Google 錢包（停止並清快取）", UiKit.COLOR_GREEN, Color.WHITE);
        fixBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        fixBtn.setOnClickListener(v -> fixPlayWalletAsync());
        fixCard.addView(fixBtn);
        page.addView(fixCard);

        LinearLayout singleTrackCard = UiKit.makeCard(this);
        singleTrackCard.addView(UiKit.makeSectionHeader(this, "認證衝突偵測與單軌 Keybox 管理"));
        Button mgrBtn = UiKit.makePillButton(this, "開啟單軌 Keybox 與模組衝突管理頁", UiKit.COLOR_BLUE, Color.WHITE);
        mgrBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        mgrBtn.setOnClickListener(v -> startActivity(new Intent(this, IntegrityManagerActivity.class)));
        singleTrackCard.addView(mgrBtn);
        page.addView(singleTrackCard);

        return page;
    }

    // =========================================================================
    // TAB 3: 電池保養 · 螢幕更新率 · 系統應用管理（凍結箱／移除）
    // =========================================================================
    private LinearLayout buildTab3BatteryApps() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // Card 1: System App Safe Manager (Requirement 2)
        LinearLayout freezeCard = UiKit.makeCard(this);
        freezeCard.addView(UiKit.makeSectionHeader(this, "系統應用管理（凍結箱／安全移除 · 防卡米版）"));

        TextView fDesc = new TextView(this);
        fDesc.setText("絕不刪除 /system 唯讀分區實體檔；提供安全凍結 (pm disable-user) 與移除 (pm uninstall -k --user 0) 並保留一鍵還原 (install-existing)，內建 17 項核心防卡米鎖定清單。");
        fDesc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        fDesc.setTextSize(12f);
        fDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        freezeCard.addView(fDesc);

        Button freezeBtn = UiKit.makePillButton(this, "開啟系統應用管理（凍結／移除／已移除還原）", UiKit.COLOR_BLUE, Color.WHITE);
        freezeBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        freezeBtn.setOnClickListener(v -> startActivity(new Intent(this, DebloatManagerActivity.class)));
        freezeCard.addView(freezeBtn);
        page.addView(freezeCard);

        // Card 2: Real Battery Telemetry
        LinearLayout telCard = UiKit.makeCard(this);
        telCard.addView(UiKit.makeSectionHeader(this, "電池健康與即時狀態（Root sysfs 讀取）"));

        mBatteryStatsTv = new TextView(this);
        mBatteryStatsTv.setText("正在讀取電池循環次數、電流與溫度...");
        mBatteryStatsTv.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        mBatteryStatsTv.setTextSize(13f);
        mBatteryStatsTv.setLineSpacing(UiKit.dp(this, 3), 1f);
        telCard.addView(mBatteryStatsTv);
        page.addView(telCard);

        // Card 3: Xiaomi 17 Surge MCA Hardware Bypass & Charge Limit
        mHardwareChargeCard = UiKit.makeCard(this);
        mHardwareChargeCard.addView(UiKit.makeSectionHeader(this, "小米 17 Surge MCA 硬體旁路供電與充電上限"));

        mChargeNodeTv = new TextView(this);
        mChargeNodeTv.setText("正在探測硬體旁路節點...");
        mChargeNodeTv.setTextColor(UiKit.COLOR_CYAN);
        mChargeNodeTv.setTextSize(12f);
        mChargeNodeTv.setPadding(0, 0, 0, UiKit.dp(this, 8));
        mHardwareChargeCard.addView(mChargeNodeTv);

        mSwBypassCharge = UiKit.addSwitchRow(
                this, mHardwareChargeCard,
                "純硬體旁路供電 (0 mA 停充直供)",
                "寫入 bypass all 0（拔除 USB 線將自動釋放鎖回 bypass all 1）",
                false
        );
        mSwBypassCharge.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleBypassChargeAsync(checked);
        });

        mHardwareChargeCard.addView(UiKit.makeDivider(this));

        TextView limTitle = new TextView(this);
        limTitle.setText("電池保護充電上限（內建 2% 遲滯回差，例如 80% 停充 / 78% 復充）");
        limTitle.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        limTitle.setTextSize(12f);
        limTitle.setPadding(0, 0, 0, UiKit.dp(this, 8));
        mHardwareChargeCard.addView(limTitle);

        LinearLayout limRow = new LinearLayout(this);
        limRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 4; i++) {
            final int pct = CHARGE_LIMIT_VALUES[i];
            Button btn = UiKit.makePillButton(this, CHARGE_LIMIT_LABELS[i], UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = UiKit.dp(this, 6);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> setChargeLimitAsync(pct));
            mChargeLimitButtons[i] = btn;
            limRow.addView(btn);
        }
        mHardwareChargeCard.addView(limRow);
        page.addView(mHardwareChargeCard);

        // Card 4: Display Refresh Rate Split (LTPO 1Hz Standby / Game 120Hz + Manual Diagnostics)
        LinearLayout dispCard = UiKit.makeCard(this);
        dispCard.addView(UiKit.makeSectionHeader(this, "LTPO 1Hz 待機省電 ／ 遊戲高刷分流（零輪詢）"));

        LinearLayout hzRow = new LinearLayout(this);
        hzRow.setOrientation(LinearLayout.HORIZONTAL);

        mBtnLtpo = UiKit.makePillButton(this, "LTPO 1Hz 待機省電", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        LinearLayout.LayoutParams ltpoLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ltpoLp.rightMargin = UiKit.dp(this, 8);
        mBtnLtpo.setLayoutParams(ltpoLp);
        mBtnLtpo.setOnClickListener(v -> setRefreshRateModeAsync(false));
        hzRow.addView(mBtnLtpo);

        mBtnLock120 = UiKit.makePillButton(this, "遊戲防降幀 120Hz", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        mBtnLock120.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mBtnLock120.setOnClickListener(v -> setRefreshRateModeAsync(true));
        hzRow.addView(mBtnLock120);
        dispCard.addView(hzRow);

        mDisplayDiagTv = new TextView(this);
        mDisplayDiagTv.setText("LTPO 診斷：點擊下方按鈕手動讀取（零背景輪詢）");
        mDisplayDiagTv.setTextColor(UiKit.COLOR_CYAN);
        mDisplayDiagTv.setTextSize(11.5f);
        mDisplayDiagTv.setPadding(0, UiKit.dp(this, 10), 0, UiKit.dp(this, 8));
        dispCard.addView(mDisplayDiagTv);

        Button diagRefreshBtn = UiKit.makePillButton(this, "手動刷新 LTPO 診斷狀態", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        diagRefreshBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        diagRefreshBtn.setOnClickListener(v -> refreshDisplayDiagAsync());
        dispCard.addView(diagRefreshBtn);

        TextView dispNoticeTv = new TextView(this);
        dispNoticeTv.setText(DisplayRefreshHelper.LOW_BRIGHTNESS_NOTICE
                + "\n快速切換：於控制中心新增「LTPO / 120Hz」方塊，遊戲結束一點即切回 1Hz 待機省電。");
        dispNoticeTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        dispNoticeTv.setTextSize(11.5f);
        dispNoticeTv.setPadding(0, UiKit.dp(this, 8), 0, 0);
        dispCard.addView(dispNoticeTv);

        dispCard.addView(UiKit.makeDivider(this));

        mSwHzOverlay = UiKit.addSwitchRow(
                this, dispCard,
                "即時更新率 Hz 懸浮疊層",
                "息屏自動暫停回呼；測完建議關閉以免影響 LTPO 降至 1Hz 待機（需懸浮視窗權限）",
                false
        );
        mSwHzOverlay.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleHzOverlay(checked);
        });
        page.addView(dispCard);

        // Card 4.5: Display / DC Dimming Read-Only Dashboard & Creative Mode (zero polling, zero fake DC)
        LinearLayout dimmingCard = UiKit.makeCard(this);
        dimmingCard.addView(UiKit.makeSectionHeader(this, "影像與顯示唯讀儀表板 · DC 調光偵測 · 創作模式"));

        mDimmingDashTv = new TextView(this);
        mDimmingDashTv.setText("點擊下方「手動刷新顯示儀表板」讀取 dynamic_fps、DBV 亮度、boledalgo DC 與溫度（絕不輪詢／絕無假黑遮罩）。");
        mDimmingDashTv.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        mDimmingDashTv.setTextSize(12f);
        mDimmingDashTv.setLineSpacing(UiKit.dp(this, 3), 1f);
        mDimmingDashTv.setPadding(0, 0, 0, UiKit.dp(this, 8));
        dimmingCard.addView(mDimmingDashTv);

        LinearLayout dimBtnRow = new LinearLayout(this);
        dimBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button dimRefreshBtn = UiKit.makePillButton(this, "手動刷新顯示儀表板", UiKit.COLOR_BLUE, Color.WHITE);
        LinearLayout.LayoutParams drLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        drLp.rightMargin = UiKit.dp(this, 6);
        dimRefreshBtn.setLayoutParams(drLp);
        dimRefreshBtn.setOnClickListener(v -> refreshDimmingDashboardAsync());
        dimBtnRow.addView(dimRefreshBtn);

        Button dimCopyBtn = UiKit.makePillButton(this, "複製診斷結果", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_CYAN);
        LinearLayout.LayoutParams dcLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dcLp.rightMargin = UiKit.dp(this, 6);
        dimCopyBtn.setLayoutParams(dcLp);
        dimCopyBtn.setOnClickListener(v -> copyDimmingReport());
        dimBtnRow.addView(dimCopyBtn);

        Button dimCustomBtn = UiKit.makePillButton(this, "DC 自訂指令", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        dimCustomBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dimCustomBtn.setOnClickListener(v -> showCustomDcCommandDialog());
        dimBtnRow.addView(dimCustomBtn);
        dimmingCard.addView(dimBtnRow);

        dimmingCard.addView(UiKit.makeDivider(this));

        mSwCreativeMode = UiKit.addSwitchRow(
                this, dimmingCard,
                "創作拍攝模式（勿擾＋螢幕常亮 10 分鐘）",
                "適合 RAW / MotionCam 錄影；關閉時完整還原原本勿擾與逾時設定",
                false
        );
        mSwCreativeMode.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleCreativeModeAsync(checked);
        });
        page.addView(dimmingCard);

        // Card 4.6: Xiaomi 17 Ultra Hardware Probe & Safe Control
        LinearLayout hwCard = UiKit.makeCard(this);
        hwCard.addView(UiKit.makeSectionHeader(this, "小米 17 Ultra 硬體探測（300Hz 觸控／變焦環映射）"));

        mHwProbeTv = new TextView(this);
        mHwProbeTv.setText("正在探測觸控取樣與攝影輸入節點（若無可寫節點絕不盲寫 /sys/）...");
        mHwProbeTv.setTextColor(UiKit.COLOR_CYAN);
        mHwProbeTv.setTextSize(11.5f);
        mHwProbeTv.setPadding(0, 0, 0, UiKit.dp(this, 6));
        hwCard.addView(mHwProbeTv);

        mSwTouch300Hz = UiKit.addSwitchRow(
                this, hwCard,
                "300Hz 高頻觸控取樣偏好",
                "僅在實機偵測到可寫節點時寫入，否則僅保留設定",
                false
        );
        mSwTouch300Hz.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleTouch300HzAsync(checked);
        });
        page.addView(hwCard);

        // Card 5: Zero-Standby-Drain Game Loading & Page Cache Accelerator
        LinearLayout fastCard = UiKit.makeCard(this);
        fastCard.addView(UiKit.makeSectionHeader(this, "遊戲讀取與 Page Cache 加速（零待機耗電）"));

        TextView fastDesc = new TextView(this);
        fastDesc.setText(
                "提供系統熱啟動快取上限 (max_cached_processes)、Android 原生 cmd game mode performance"
                        + "（退出即恢復、絕不加 deviceidle 白名單）、Page Cache / UFS 調校（自動避讓 NezhaTuner）與 120Hz 遊戲分流啟動。"
        );
        fastDesc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        fastDesc.setTextSize(12f);
        fastDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        fastCard.addView(fastDesc);

        mFastLaunchBtn = UiKit.makePillButton(this, "開啟遊戲讀取與 Page Cache 加速頁面", UiKit.COLOR_GREEN, Color.WHITE);
        mFastLaunchBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        mFastLaunchBtn.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            startActivity(new Intent(this, FastLaunchActivity.class));
        });
        fastCard.addView(mFastLaunchBtn);
        page.addView(fastCard);

        // Card 6: ROM-Native ART Optimizer (Android 17, Zero Background Service)
        LinearLayout artCard = UiKit.makeCard(this);
        artCard.addView(UiKit.makeSectionHeader(this, "ART 效能整理（Android 17 原生 · 零常駐）"));

        TextView artDesc = new TextView(this);
        artDesc.setText(
                "補回刷寫修補框架後清除舊 ART 快取的啟動與滑動流暢度，支援檢視核心介面編譯狀態、"
                        + "一鍵全機增量 bg-dexopt（支援隨時中止）及單一 App 編譯，執行完立即釋放資源。"
        );
        artDesc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        artDesc.setTextSize(12f);
        artDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        artCard.addView(artDesc);

        Button artBtn = UiKit.makePillButton(this, "開啟 ART 效能整理頁面", UiKit.COLOR_BLUE, Color.WHITE);
        artBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        artBtn.setOnClickListener(v -> startActivity(new Intent(this, ArtOptimizerActivity.class)));
        artCard.addView(artBtn);
        page.addView(artCard);

        // Card 7: Optional Collapsed Animation Scale Tweaker (Defaults to 1.0x Stock)
        LinearLayout animCard = UiKit.makeCard(this);
        animCard.addView(UiKit.makeSectionHeader(this, "進階選配：動畫縮放微調（預設維持原廠 1.0x）"));

        mAnimCollapseBtn = UiKit.makePillButton(
                this,
                "展開進階動畫微調（預設不改動畫倍速） ▼",
                UiKit.COLOR_PILL_OFF,
                UiKit.COLOR_TEXT_SECONDARY
        );
        mAnimCollapseBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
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
        mAnimCollapseBody.setPadding(0, UiKit.dp(this, 10), 0, 0);
        mAnimCollapseBody.setVisibility(View.GONE);

        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);

        mAnimPresetCrispBtn = UiKit.makePillButton(this, "類原生微調\n(0.75 / 快)", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        mAnimPresetCrispBtn.setTextSize(11.5f);
        LinearLayout.LayoutParams p1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p1Lp.rightMargin = UiKit.dp(this, 6);
        mAnimPresetCrispBtn.setLayoutParams(p1Lp);
        mAnimPresetCrispBtn.setOnClickListener(v -> applyAnimationPresetAsync(AnimationHelper.PRESET_AOSP_CRISP, "類原生微調 0.75x"));
        presetRow.addView(mAnimPresetCrispBtn);

        mAnimPresetFastBtn = UiKit.makePillButton(this, "極速微調\n(0.5 / 快)", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        mAnimPresetFastBtn.setTextSize(11.5f);
        LinearLayout.LayoutParams p2Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p2Lp.rightMargin = UiKit.dp(this, 6);
        mAnimPresetFastBtn.setLayoutParams(p2Lp);
        mAnimPresetFastBtn.setOnClickListener(v -> applyAnimationPresetAsync(AnimationHelper.PRESET_FAST, "極速微調 0.5x"));
        presetRow.addView(mAnimPresetFastBtn);

        mAnimPresetStockBtn = UiKit.makePillButton(this, "原廠均衡 1.0x\n(預設推薦)", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        mAnimPresetStockBtn.setTextSize(11.5f);
        mAnimPresetStockBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mAnimPresetStockBtn.setOnClickListener(v -> applyAnimationPresetAsync(AnimationHelper.PRESET_STOCK, "原廠均衡 1.0x"));
        presetRow.addView(mAnimPresetStockBtn);
        mAnimCollapseBody.addView(presetRow);

        mAnimCollapseBody.addView(UiKit.makeDivider(this));

        TextView scaleTitle = new TextView(this);
        scaleTitle.setText("獨立微調系統動畫縮放（點擊自訂 0.0 / 0.5 / 0.75 / 0.85 / 1.0 / 1.25）：");
        scaleTitle.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        scaleTitle.setTextSize(11.5f);
        scaleTitle.setPadding(0, 0, 0, UiKit.dp(this, 6));
        mAnimCollapseBody.addView(scaleTitle);

        LinearLayout scaleRow = new LinearLayout(this);
        scaleRow.setOrientation(LinearLayout.HORIZONTAL);

        mBtnWindowScale = UiKit.makePillButton(this, "視窗: 1.0", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        mBtnWindowScale.setTextSize(11.5f);
        LinearLayout.LayoutParams s1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        s1Lp.rightMargin = UiKit.dp(this, 6);
        mBtnWindowScale.setLayoutParams(s1Lp);
        mBtnWindowScale.setOnClickListener(v -> showScalePickerDialog(0, "視窗動畫縮放 (window_animation_scale)"));
        scaleRow.addView(mBtnWindowScale);

        mBtnTransitionScale = UiKit.makePillButton(this, "轉場: 1.0", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        mBtnTransitionScale.setTextSize(11.5f);
        LinearLayout.LayoutParams s2Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        s2Lp.rightMargin = UiKit.dp(this, 6);
        mBtnTransitionScale.setLayoutParams(s2Lp);
        mBtnTransitionScale.setOnClickListener(v -> showScalePickerDialog(1, "轉場動畫縮放 (transition_animation_scale)"));
        scaleRow.addView(mBtnTransitionScale);

        mBtnAnimatorScale = UiKit.makePillButton(this, "長度: 1.0", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        mBtnAnimatorScale.setTextSize(11.5f);
        mBtnAnimatorScale.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mBtnAnimatorScale.setOnClickListener(v -> showScalePickerDialog(2, "動畫程式長度 (animator_duration_scale)"));
        scaleRow.addView(mBtnAnimatorScale);
        mAnimCollapseBody.addView(scaleRow);

        TextView rateTitle = new TextView(this);
        rateTitle.setText("HyperOS 桌面動畫速率（miui_home_animation_rate）：");
        rateTitle.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        rateTitle.setTextSize(11.5f);
        rateTitle.setPadding(0, UiKit.dp(this, 10), 0, UiKit.dp(this, 6));
        mAnimCollapseBody.addView(rateTitle);

        LinearLayout rateRow = new LinearLayout(this);
        rateRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 3; i++) {
            final int rateVal = AnimationHelper.MIUI_RATE_VALUES[i];
            Button rBtn = UiKit.makePillButton(this, AnimationHelper.MIUI_RATE_LABELS[i], UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
            rBtn.setTextSize(12f);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) rLp.leftMargin = UiKit.dp(this, 6);
            rBtn.setLayoutParams(rLp);
            rBtn.setOnClickListener(v -> {
                AnimationHelper.AnimConfig next = new AnimationHelper.AnimConfig(
                        mAnimConfig.windowScale,
                        mAnimConfig.transitionScale,
                        mAnimConfig.animatorScale,
                        rateVal
                );
                applyAnimationPresetAsync(next, "桌面速率 " + AnimationHelper.MIUI_RATE_LABELS[rateVal]);
            });
            mMiuiRateBtns[i] = rBtn;
            rateRow.addView(rBtn);
        }
        mAnimCollapseBody.addView(rateRow);

        mAnimCollapseBody.addView(UiKit.makeDivider(this));

        mSwAnimBootApply = UiKit.addSwitchRow(
                this, mAnimCollapseBody,
                "開機自動套用動畫設定",
                "僅於開機完成後一次性套用目前偏好（zero background service）",
                false
        );
        mSwAnimBootApply.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleAnimBootApplyAsync(checked);
        });

        Button refreshLauncherBtn = UiKit.makePillButton(
                this,
                "套用並重整桌面 (am force-stop com.miui.home)",
                UiKit.COLOR_PILL_OFF,
                UiKit.COLOR_CYAN
        );
        LinearLayout.LayoutParams rlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        rlLp.topMargin = UiKit.dp(this, 8);
        refreshLauncherBtn.setLayoutParams(rlLp);
        refreshLauncherBtn.setOnClickListener(v -> applyAndRefreshLauncherAsync());
        mAnimCollapseBody.addView(refreshLauncherBtn);

        mBlurPerfNoticeTv = new TextView(this);
        mBlurPerfNoticeTv.setText("正在讀取高階毛玻璃狀態...");
        mBlurPerfNoticeTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        mBlurPerfNoticeTv.setTextSize(11.5f);
        mBlurPerfNoticeTv.setPadding(0, UiKit.dp(this, 10), 0, 0);
        mAnimCollapseBody.addView(mBlurPerfNoticeTv);

        animCard.addView(mAnimCollapseBody);
        page.addView(animCard);

        return page;
    }

    // =========================================================================
    // TAB 4: 進階重啟與一鍵救援
    // =========================================================================
    private LinearLayout buildTab4Rescue() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout pwrCard = UiKit.makeCard(this);
        pwrCard.addView(UiKit.makeSectionHeader(this, "進階重啟選單"));

        Button fbBtn = UiKit.makePillButton(this, "重啟至 Fastboot 模式（線刷 / 救磚）", UiKit.COLOR_AMBER, Color.BLACK);
        fbBtn.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        fbBtn.setOnClickListener(v -> confirmAndRun("重啟至 Fastboot", "確定立即重啟至 Fastboot 模式？",
                RescueHelper::rebootFastboot));
        pwrCard.addView(fbBtn);

        Button recBtn = UiKit.makePillButton(this, "重啟至 Recovery 模式", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = UiKit.dp(this, 8);
        recBtn.setLayoutParams(rLp);
        recBtn.setOnClickListener(v -> confirmAndRun("重啟至 Recovery", "確定立即重啟至 Recovery 模式？",
                RescueHelper::rebootRecovery));
        pwrCard.addView(recBtn);

        Button uiBtn = UiKit.makePillButton(this, "僅重啟 SystemUI（套用介面設定免重開機）", UiKit.COLOR_BLUE, Color.WHITE);
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        uLp.topMargin = UiKit.dp(this, 8);
        uiBtn.setLayoutParams(uLp);
        uiBtn.setOnClickListener(v -> confirmAndRun("重啟 SystemUI", "確定重新啟動系統介面？畫面會短暫黑屏 1-2 秒。",
                RescueHelper::restartSystemUi));
        pwrCard.addView(uiBtn);
        page.addView(pwrCard);

        LinearLayout logCard = UiKit.makeCard(this);
        logCard.addView(UiKit.makeSectionHeader(this, "一鍵匯出脫敏除錯包 (ZIP)"));

        TextView logDesc = new TextView(this);
        logDesc.setText("打包 summary.txt、logs.txt 與 display_snapshot.txt 至 /sdcard/Download/nezha_debug_<時間>.zip（失敗回退 .txt），"
                + "並自動將 Keybox XML、PEM 私鑰/憑證、敏感設定 Base64、信箱與帳號 ID 替換為 [REDACTED]。");
        logDesc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        logDesc.setTextSize(12f);
        logDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        logCard.addView(logDesc);

        Button exportBtn = UiKit.makePillButton(this, "立即匯出脫敏除錯包", UiKit.COLOR_GREEN, Color.WHITE);
        exportBtn.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        exportBtn.setOnClickListener(v -> exportDebugLogAsync());
        logCard.addView(exportBtn);
        page.addView(logCard);

        LinearLayout backupCard = UiKit.makeCard(this);
        backupCard.addView(UiKit.makeSectionHeader(this, "設定備份與還原（JSON · 強制排除私鑰）"));

        TextView bkDesc = new TextView(this);
        bkDesc.setText("匯出隱藏名單、截圖白名單、遊戲清單、模擬規則、顯示偏好與硬體選項至：\n"
                + ConfigBackupHelper.DOWNLOAD_DIR + "/nezha_config_<時間>.json\n"
                + "（強制排除 Keybox XML、私鑰、憑證；匯入前執行格式檢核與差異預覽）");
        bkDesc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        bkDesc.setTextSize(12f);
        bkDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        backupCard.addView(bkDesc);

        LinearLayout bkRow = new LinearLayout(this);
        bkRow.setOrientation(LinearLayout.HORIZONTAL);

        Button bkExportBtn = UiKit.makePillButton(this, "匯出設定備份", UiKit.COLOR_BLUE, Color.WHITE);
        LinearLayout.LayoutParams beLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        beLp.rightMargin = UiKit.dp(this, 8);
        bkExportBtn.setLayoutParams(beLp);
        bkExportBtn.setOnClickListener(v -> exportSettingsBackupAsync());
        bkRow.addView(bkExportBtn);

        Button bkImportBtn = UiKit.makePillButton(this, "從備份還原", UiKit.COLOR_GREEN, Color.WHITE);
        bkImportBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bkImportBtn.setOnClickListener(v -> confirmImportSettingsBackup());
        bkRow.addView(bkImportBtn);

        backupCard.addView(bkRow);
        page.addView(backupCard);

        LinearLayout safeCard = UiKit.makeCard(this);
        safeCard.addView(UiKit.makeSectionHeader(this, "緊急安全模式（一鍵停用全部 KSU 模組）"));

        Button safeBtn = UiKit.makePillButton(this, "⚠ 啟動緊急安全模式並重啟", UiKit.COLOR_RED, Color.WHITE);
        safeBtn.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        safeBtn.setOnClickListener(v -> confirmAndRun(
                "啟動緊急安全模式",
                "這將停用所有 /data/adb/modules/* 內的 KernelSU 模組並立即重啟手機，確定繼續？",
                RescueHelper::triggerEmergencySafeMode
        ));
        safeCard.addView(safeBtn);
        page.addView(safeCard);

        return page;
    }

    // =========================================================================
    // Async State Synchronization
    // =========================================================================
    private void refreshAllStatesAsync() {
        mExecutor.execute(() -> {
            final boolean rootOk = PrivilegedHelper.isRootAvailable();
            final String slot = PrivilegedHelper.getProp("ro.boot.slot_suffix", "");
            final boolean safeMode = PrivilegedHelper.getPropBool(NezhaProps.PROP_SAFE_MODE, false);
            final String timedUntilRaw = PrivilegedHelper.getProp(NezhaProps.PROP_SIG_BYPASS_UNTIL, "");
            final boolean creativeOn = CreativeModeHelper.isActive(this);
            final boolean touch300Pref = PrivilegedHelper.getPropBool(NezhaProps.PROP_HW_TOUCH_300HZ, false);
            final HardwareControlHelper.HardwareProbeResult hwProbe = rootOk
                    ? HardwareControlHelper.probeHardwareNodes()
                    : null;
            final int expectedCtrlCode = PrivilegedHelper.getPropInt(NezhaProps.PROP_RO_CTRL_VERSION_CODE, 0);
            final String expectedCtrlName = PrivilegedHelper.getProp(NezhaProps.PROP_RO_CTRL_VERSION_NAME, "");
            long tmpActualCode = 0L;
            String tmpActualName = "";
            try {
                PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                tmpActualCode = pi.getLongVersionCode();
                tmpActualName = pi.versionName == null ? "" : pi.versionName;
            } catch (Throwable ignored) {
            }
            final long actualCtrlCode = tmpActualCode;
            final String actualCtrlName = tmpActualName;

            // Tab 1 state
            final boolean downgrade = PrivilegedHelper.getPropBool(NezhaProps.PROP_ALLOW_DOWNGRADE, false);
            final boolean disableSig = PrivilegedHelper.getPropBool(NezhaProps.PROP_DISABLE_SIG_VERIFY, false);
            final boolean sigMismatch = PrivilegedHelper.getPropBool(NezhaProps.PROP_ALLOW_SIG_MISMATCH, false);
            final int ssMode = PrivilegedHelper.getPropInt(NezhaProps.PROP_SCREENSHOT_MODE, 0);
            final Set<String> ssPkgs = NezhaProps.readScreenshotPackageList();
            final boolean freeform = PrivilegedHelper.getPropBool(NezhaProps.PROP_FREEFORM_UNLIMITED, false);
            final boolean highBlur = PrivilegedHelper.getPropBool(NezhaProps.PROP_FORCE_HIGH_BLUR, false);
            final boolean photosPixelXl = rootOk && SpoofHelper.isGooglePhotosPixelXlEnabled();
            final int spoofCnt = rootOk ? SpoofHelper.getActiveSpoofCount() : 0;
            final InstallerHelper.NativeInstallerStatus instStatus = InstallerHelper.inspectStatus(this);
            final boolean hideEnabled = HiddenAppsHelper.isHideEnabled();
            final int hiddenCnt = rootOk ? HiddenAppsHelper.readConfig(this).hiddenPkgs.size() : 0;

            // Tab 2 state
            final IntegrityHelper.IntegrityStatus integrity = IntegrityHelper.inspectStatus();

            // Tab 3 state
            final BatteryChargeHelper.BatteryStats bat = BatteryChargeHelper.readStats(this);
            final BatteryChargeHelper.ChargeNodeKind nodeKind = rootOk
                    ? BatteryChargeHelper.probeChargeNode()
                    : BatteryChargeHelper.ChargeNodeKind.NONE;
            final boolean bypassOn = PrivilegedHelper.getPropBool(NezhaProps.PROP_BYPASS_CHARGE, false);
            final int chargeLim = PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0);
            final boolean lock120 = DisplayRefreshHelper.isGameHighRefreshEnabled();
            final DisplayRefreshHelper.DisplayRefreshStatus dispStatus = DisplayRefreshHelper.inspectStatus(this);
            final int cachedProcs = rootOk ? GameBoostHelper.readCurrentMaxCachedProcesses() : 0;
            final int boostCnt = rootOk ? GameBoostHelper.readGameList(this).size() : 0;
            final AnimationHelper.AnimConfig animCfg = AnimationHelper.readCurrentConfig(this);
            final boolean animBootApply = AnimationHelper.isBootApplyEnabled();

            mMainHandler.post(() -> {
                mSyncingUi = true;
                mRootGranted = rootOk;
                try {
                    String slotTxt = slot.isEmpty() ? "" : (" · Slot " + slot.replace("_", "").toUpperCase(Locale.US));
                    if (mHeaderSubTv != null) {
                        mHeaderSubTv.setText(Build.MODEL + " (" + Build.DEVICE + ")" + slotTxt + " · ROM 原生零外掛版");
                    }

                    if (rootOk) {
                        mRootBadgeTv.setText("● KernelSU Root 已授權（ROM 原生一般系統 App 模式）");
                        mRootBadgeTv.setTextColor(UiKit.COLOR_GREEN);
                        mReadOnlyBanner.setVisibility(View.GONE);
                    } else {
                        mRootBadgeTv.setText("● 未授權 Root（唯讀降級模式）");
                        mRootBadgeTv.setTextColor(UiKit.COLOR_AMBER);
                        mReadOnlyBanner.setVisibility(View.VISIBLE);
                    }

                    if (mPkgCacheBanner != null && mPkgCacheMsgTv != null) {
                        if (expectedCtrlCode > 0 && actualCtrlCode > 0 && actualCtrlCode != expectedCtrlCode) {
                            mPkgCacheMsgTv.setText(
                                    "⚠ 偵測到 NezhaControl 版本不符：ROM 內建 "
                                            + expectedCtrlName + " (code=" + expectedCtrlCode + ")，目前載入 "
                                            + actualCtrlName + " (code=" + actualCtrlCode + ")。"
                                            + "可能是升級後 /data/system/package_cache 殘留舊版資訊。"
                            );
                            mPkgCacheBanner.setVisibility(View.VISIBLE);
                        } else {
                            mPkgCacheBanner.setVisibility(View.GONE);
                        }
                    }

                    // Tab 1 UI
                    if (mSwSafeMode != null) {
                        mSwSafeMode.setChecked(safeMode);
                    }
                    updateTimedSigStatusUi(timedUntilRaw);
                    if (mSwCreativeMode != null) {
                        mSwCreativeMode.setChecked(creativeOn);
                    }
                    if (mSwTouch300Hz != null) {
                        mSwTouch300Hz.setChecked(touch300Pref);
                    }
                    if (mHwProbeTv != null) {
                        if (hwProbe == null) {
                            mHwProbeTv.setText("未授權 Root，暫無法探測觸控與攝影輸入節點。");
                            mHwProbeTv.setTextColor(UiKit.COLOR_AMBER);
                        } else {
                            String touchStr = hwProbe.touch300Writable
                                    ? ("✓ 可寫節點：" + hwProbe.touchNodePath)
                                    : "未偵測到支援節點（保留設定）";
                            String camStr = hwProbe.detectedInputHints.isEmpty()
                                    ? "未偵測到變焦環／攝影按鍵映射節點（保留設定）"
                                    : ("偵測到 " + hwProbe.detectedInputHints.size() + " 個相關輸入節點");
                            mHwProbeTv.setText("• 300Hz 觸控：" + touchStr + "\n• 變焦環／攝影鍵：" + camStr);
                            mHwProbeTv.setTextColor(hwProbe.touch300Writable ? UiKit.COLOR_GREEN : UiKit.COLOR_CYAN);
                        }
                    }
                    mHiddenAppsBtn.setText("開啟隱藏應用空間（已隱藏 " + hiddenCnt + " 個 · 引擎：" + (hideEnabled ? "啟用" : "暫停") + "）");
                    mSwPhotosPixelXl.setChecked(photosPixelXl);
                    mManageSpoofBtn.setText("自訂 App 模擬清單 (" + spoofCnt + ")");
                    mSwSkipInstallScan.setChecked(instStatus.skipScanEnabled);
                    if (instStatus.canSafelySwitchToNative()) {
                        mSwUseNativeInstaller.setEnabled(true);
                        mSwUseNativeInstaller.setChecked(!instStatus.miuiInstallerEnabled);
                        mNativeInstallerNoteTv.setText("✓ 已驗證備用原生安裝器：" + instStatus.verifiedFallbackPkg + "（可安全切換）");
                        mNativeInstallerNoteTv.setTextColor(UiKit.COLOR_GREEN);
                    } else {
                        mSwUseNativeInstaller.setChecked(false);
                        mSwUseNativeInstaller.setEnabled(false);
                        mNativeInstallerNoteTv.setText("🔒 未偵測到可解析 APK 的備用原生安裝器，已自動鎖定此開關防止無法安裝 APK。");
                        mNativeInstallerNoteTv.setTextColor(UiKit.COLOR_AMBER);
                    }

                    mSwDowngrade.setChecked(downgrade);
                    mSwDisableSig.setChecked(disableSig);
                    mSwSigMismatch.setChecked(sigMismatch);
                    updateSsModeButtons(ssMode);
                    mManageSsAppsBtn.setText("管理截圖白名單 / 黑名單 App（目前 " + ssPkgs.size() + " 個）");
                    mSwFreeformLimit.setChecked(freeform);
                    mSwForceHighBlur.setChecked(highBlur);

                    // Tab 2 UI
                    mSwKeyboxEnable.setChecked(integrity.keyboxEnabled);
                    mRestoreKbBtn.setEnabled(integrity.hasBackup);
                    StringBuilder dsb = new StringBuilder();
                    dsb.append("• 引擎架構：100% ROM 原生 framework.jar（零 TrickyStore / 零 Zygisk）\n");
                    dsb.append("• SELinux 狀態：").append(integrity.selinuxMode)
                            .append(integrity.selinuxEnforcing ? " ✓" : " ⚠（需 Enforcing）").append('\n');
                    dsb.append("• Keybox 檔案：").append(integrity.hasKeybox ? ("已就緒 (" + integrity.keyboxMtime + ")") : "尚未匯入").append('\n');
                    dsb.append("• 舊檔備份：").append(integrity.hasBackup ? "已保留 (nezha_keybox.xml.bak)" : "無").append('\n');
                    dsb.append("• 目標套件數：").append(integrity.targetCount).append(" 個 (預設 gms / vending / gsf)\n");
                    dsb.append("• GMS 專用 PIF：").append(integrity.hasPifConfig ? "已設定 (/data/system/nezha_pif.json)" : "未啟用（預設關閉）");
                    mKeyboxDashTv.setText(dsb.toString());

                    // Tab 3 UI
                    String cycStr = bat.cycleCount >= 0 ? (bat.cycleCount + " 次") : "系統未提供";
                    String curStr = String.format(Locale.US, "%.0f mA (%s)", bat.currentMa, BatteryChargeHelper.formatWatts(bat.watts));
                    mBatteryStatsTv.setText(
                            "• 電量與狀態：" + bat.level + "%（" + bat.statusText + "）\n"
                                    + "• 電池循環次數：" + cycStr + "\n"
                                    + "• 即時電流 / 功率：" + curStr + "\n"
                                    + "• 電池溫度：" + String.format(Locale.US, "%.1f °C", bat.tempC)
                    );

                    if (nodeKind == BatteryChargeHelper.ChargeNodeKind.NONE) {
                        mHardwareChargeCard.setVisibility(View.GONE);
                    } else {
                        mHardwareChargeCard.setVisibility(View.VISIBLE);
                        mChargeNodeTv.setText("已啟用節點：" + BatteryChargeHelper.describeNode(nodeKind));
                        mSwBypassCharge.setChecked(bypassOn);
                        updateChargeLimitButtons(chargeLim);
                    }

                    String cachedStr = cachedProcs > 0 ? String.valueOf(cachedProcs) : "預設";
                    mFastLaunchBtn.setText("開啟遊戲讀取與 Page Cache 加速（快取：" + cachedStr + " · 遊戲清單：" + boostCnt + " 個）");
                    updateRefreshRateButtons(lock120);
                    renderDisplayDiagUi(dispStatus);
                    mSwHzOverlay.setChecked(RefreshRateOverlayService.isRunning());
                    updateAnimationUi(animCfg, animBootApply, highBlur);
                } finally {
                    mSyncingUi = false;
                }
            });
        });
    }

    private void updateSsModeButtons(int activeMode) {
        for (int i = 0; i < 4; i++) {
            boolean sel = (i == activeMode);
            mSsModeButtons[i].setBackground(UiKit.roundedRect(this, sel ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0));
            mSsModeButtons[i].setTextColor(sel ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
        }
    }

    private void updateChargeLimitButtons(int activeLimit) {
        for (int i = 0; i < 4; i++) {
            boolean sel = (CHARGE_LIMIT_VALUES[i] == activeLimit);
            mChargeLimitButtons[i].setBackground(UiKit.roundedRect(this, sel ? UiKit.COLOR_GREEN : UiKit.COLOR_PILL_OFF, 10, 0));
            mChargeLimitButtons[i].setTextColor(sel ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
        }
    }

    private void updateRefreshRateButtons(boolean lock120) {
        mBtnLtpo.setBackground(UiKit.roundedRect(this, !lock120 ? UiKit.COLOR_GREEN : UiKit.COLOR_PILL_OFF, 10, 0));
        mBtnLtpo.setTextColor(!lock120 ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
        mBtnLock120.setBackground(UiKit.roundedRect(this, lock120 ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0));
        mBtnLock120.setTextColor(lock120 ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
    }

    private static boolean sameAnimPreset(AnimationHelper.AnimConfig a, AnimationHelper.AnimConfig b) {
        return a.windowScale.equals(b.windowScale)
                && a.transitionScale.equals(b.transitionScale)
                && a.animatorScale.equals(b.animatorScale)
                && a.miuiHomeRate == b.miuiHomeRate;
    }

    private void updateAnimationUi(AnimationHelper.AnimConfig cfg, boolean bootApply, boolean highBlur) {
        mAnimConfig = cfg;
        boolean isCrisp = sameAnimPreset(cfg, AnimationHelper.PRESET_AOSP_CRISP);
        boolean isFast = sameAnimPreset(cfg, AnimationHelper.PRESET_FAST);
        boolean isStock = sameAnimPreset(cfg, AnimationHelper.PRESET_STOCK);

        mAnimPresetCrispBtn.setBackground(UiKit.roundedRect(this, isCrisp ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0));
        mAnimPresetCrispBtn.setTextColor(isCrisp ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);

        mAnimPresetFastBtn.setBackground(UiKit.roundedRect(this, isFast ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0));
        mAnimPresetFastBtn.setTextColor(isFast ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);

        mAnimPresetStockBtn.setBackground(UiKit.roundedRect(this, isStock ? UiKit.COLOR_GREEN : UiKit.COLOR_PILL_OFF, 10, 0));
        mAnimPresetStockBtn.setTextColor(isStock ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);

        mBtnWindowScale.setText("視窗: " + cfg.windowScale);
        mBtnTransitionScale.setText("轉場: " + cfg.transitionScale);
        mBtnAnimatorScale.setText("長度: " + cfg.animatorScale);

        for (int i = 0; i < 3; i++) {
            boolean sel = (AnimationHelper.MIUI_RATE_VALUES[i] == cfg.miuiHomeRate);
            mMiuiRateBtns[i].setBackground(UiKit.roundedRect(this, sel ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0));
            mMiuiRateBtns[i].setTextColor(sel ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
        }

        mSwAnimBootApply.setChecked(bootApply);

        if (highBlur) {
            mBlurPerfNoticeTv.setText(
                    "目前高階毛玻璃 (persist.sys.nezha.force_high_blur)：已開啟 — "
                            + "重度多工切換時可能增加 GPU 負載與耗電；若追求極致穩定幀率建議於「系統框架」分頁關閉。"
            );
            mBlurPerfNoticeTv.setTextColor(UiKit.COLOR_AMBER);
        } else {
            mBlurPerfNoticeTv.setText(
                    "目前高階毛玻璃 (persist.sys.nezha.force_high_blur)：已關閉（省電優先）— "
                            + "可降低多工與動畫合成 GPU 負載；維持 com.miui.home 原生啟用，全面屏手勢 100% 正常。"
            );
            mBlurPerfNoticeTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        }
    }

    // =========================================================================
    // Tab 1 Actions
    // =========================================================================
    private void toggleSafeModeAsync(boolean enable) {
        if (!requireRootOrWarn()) {
            refreshAllStatesAsync();
            return;
        }
        mExecutor.execute(() -> {
            boolean ok = PrivilegedHelper.setProp(NezhaProps.PROP_SAFE_MODE, enable ? "1" : "0");
            mMainHandler.post(() -> {
                Toast.makeText(
                        this,
                        ok ? (enable ? "已開啟全域安全熔斷：所有框架 Hook 已旁路" : "已關閉全域安全熔斷：恢復框架 Hook") : "切換失敗",
                        Toast.LENGTH_LONG
                ).show();
                refreshAllStatesAsync();
            });
        });
    }

    private void confirmClearPackageCacheAndReboot() {
        if (!requireRootOrWarn()) return;
        new AlertDialog.Builder(this)
                .setTitle("清除 package_cache 並重啟")
                .setMessage("將刪除 /data/system/package_cache/* 並立即重啟系統重建套件快取（不會清除使用者資料），確定繼續？")
                .setPositiveButton("確定清除並重啟", (d, w) -> mExecutor.execute(() -> {
                    boolean ok = RescueHelper.clearPackageCacheAndReboot();
                    if (!ok) {
                        mMainHandler.post(() -> Toast.makeText(this, "清除 package_cache 失敗", Toast.LENGTH_LONG).show());
                    }
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private void togglePhotosPixelXlAsync(boolean enable) {
        if (!requireRootOrWarn()) {
            refreshAllStatesAsync();
            return;
        }
        mExecutor.execute(() -> {
            IntegrityHelper.OpResult res = SpoofHelper.setAppProfile(
                    SpoofHelper.PHOTOS_PKG, SpoofHelper.PRESET_PIXEL_XL, enable
            );
            if (res.ok) {
                SpoofHelper.forceStopPackage(SpoofHelper.PHOTOS_PKG);
            }
            mMainHandler.post(() -> {
                Toast.makeText(this,
                        res.ok ? (enable ? "已啟用 Google 相簿 Pixel XL 無限原始畫質並重啟相簿" : "已關閉 Google 相簿機型模擬") : res.message,
                        Toast.LENGTH_LONG).show();
                refreshAllStatesAsync();
            });
        });
    }

    private void toggleSkipInstallScanAsync(boolean enable) {
        if (!requireRootOrWarn()) {
            refreshAllStatesAsync();
            return;
        }
        mExecutor.execute(() -> {
            boolean ok = InstallerHelper.applySkipInstallScan(enable);
            mMainHandler.post(() -> {
                Toast.makeText(this,
                        ok ? (enable ? "已停用安裝 APK 安全檢查提醒" : "已恢復安裝 APK 安全檢查") : "設定失敗",
                        Toast.LENGTH_SHORT).show();
                if (!ok) refreshAllStatesAsync();
            });
        });
    }

    private void toggleUseNativeInstallerAsync(boolean useNative) {
        if (!requireRootOrWarn()) {
            refreshAllStatesAsync();
            return;
        }
        mExecutor.execute(() -> {
            IntegrityHelper.OpResult res = InstallerHelper.setUseNativeInstaller(this, useNative);
            mMainHandler.post(() -> {
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                refreshAllStatesAsync();
            });
        });
    }

    private void setNezhaPropAsync(String key, String value, String label) {
        if (!requireRootOrWarn()) {
            refreshAllStatesAsync();
            return;
        }
        mExecutor.execute(() -> {
            boolean ok = PrivilegedHelper.setProp(key, value);
            mMainHandler.post(() -> {
                Toast.makeText(this, ok ? (label + " 已套用") : (label + " 套用失敗"), Toast.LENGTH_SHORT).show();
                if (!ok || NezhaProps.PROP_FORCE_HIGH_BLUR.equals(key)) {
                    refreshAllStatesAsync();
                }
            });
        });
    }

    private void disableAllCorePatchesAsync() {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            boolean ok = PrivilegedHelper.execRoot(
                    "setprop " + NezhaProps.PROP_ALLOW_DOWNGRADE + " 0\n"
                            + "setprop " + NezhaProps.PROP_DISABLE_SIG_VERIFY + " 0\n"
                            + "setprop " + NezhaProps.PROP_ALLOW_SIG_MISMATCH + " 0\n"
            ).ok;
            mMainHandler.post(() -> {
                Toast.makeText(this, ok ? "已關閉全部核心破解" : "操作失敗", Toast.LENGTH_SHORT).show();
                refreshAllStatesAsync();
            });
        });
    }

    private void setScreenshotModeAsync(int mode) {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            boolean ok = PrivilegedHelper.setProp(NezhaProps.PROP_SCREENSHOT_MODE, String.valueOf(mode));
            mMainHandler.post(() -> {
                if (ok) updateSsModeButtons(mode);
                Toast.makeText(this, ok ? ("截圖模式：" + SS_MODE_LABELS[mode]) : "切換失敗", Toast.LENGTH_SHORT).show();
            });
        });
    }

    // =========================================================================
    // Tab 2 Actions (ROM-Native Keybox)
    // =========================================================================
    private void toggleKeyboxEnableAsync(boolean enable) {
        if (!requireRootOrWarn()) {
            refreshAllStatesAsync();
            return;
        }
        mExecutor.execute(() -> {
            boolean ok = IntegrityHelper.setKeyboxEnabled(enable);
            mMainHandler.post(() -> {
                Toast.makeText(this,
                        ok ? (enable ? "已啟用 ROM 原生 Keybox" : "已關閉 Keybox，立即恢復原廠硬體證書鏈") : "切換失敗",
                        Toast.LENGTH_SHORT).show();
                refreshAllStatesAsync();
            });
        });
    }

    private void showImportKeyboxUrlDialog() {
        if (!requireRootOrWarn()) return;
        EditText et = new EditText(this);
        et.setHint("https://raw.githubusercontent.com/.../keybox.xml");
        et.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle("從網址匯入 Keybox（支援純 XML / Base64）")
                .setMessage("下載解碼後會驗證 XML 與 PEM 私鑰/憑證鏈合法，覆蓋前自動備份為 nezha_keybox.xml.bak。")
                .setView(et)
                .setPositiveButton("下載驗證並匯入", (d, w) -> {
                    String url = et.getText().toString().trim();
                    Toast.makeText(this, "正在下載並驗證 Keybox...", Toast.LENGTH_SHORT).show();
                    mExecutor.execute(() -> {
                        IntegrityHelper.OpResult res = IntegrityHelper.importKeyboxFromUrl(url);
                        mMainHandler.post(() -> {
                            Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                            refreshAllStatesAsync();
                        });
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showImportKeyboxFileDialog() {
        if (!requireRootOrWarn()) return;
        EditText et = new EditText(this);
        et.setText("/sdcard/Download/keybox.xml");
        et.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle("從本機檔案匯入 Keybox")
                .setMessage("讀取後會驗證 XML 結構與 PEM 金鑰合法，並自動備份既有檔案。")
                .setView(et)
                .setPositiveButton("驗證並匯入", (d, w) -> {
                    String path = et.getText().toString().trim();
                    mExecutor.execute(() -> {
                        IntegrityHelper.OpResult res = IntegrityHelper.importKeyboxFromLocalFile(path);
                        mMainHandler.post(() -> {
                            Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                            refreshAllStatesAsync();
                        });
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void restoreKeyboxAsync() {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            IntegrityHelper.OpResult res = IntegrityHelper.restoreKeyboxBackup();
            mMainHandler.post(() -> {
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                refreshAllStatesAsync();
            });
        });
    }

    private void clearKeyboxAsync() {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            IntegrityHelper.OpResult res = IntegrityHelper.clearKeybox();
            mMainHandler.post(() -> {
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                refreshAllStatesAsync();
            });
        });
    }

    private void fixPlayWalletAsync() {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            IntegrityHelper.OpResult res = IntegrityHelper.fixPlayAndWalletCache();
            mMainHandler.post(() -> Toast.makeText(this, res.message, Toast.LENGTH_LONG).show());
        });
    }

    // =========================================================================
    // Tab 3 Actions
    // =========================================================================
    private void toggleBypassChargeAsync(boolean enable) {
        if (!requireRootOrWarn()) {
            refreshAllStatesAsync();
            return;
        }
        mExecutor.execute(() -> {
            boolean ok = BatteryChargeHelper.setBypassCharging(enable);
            BatteryWatchdogService.syncServiceState(this);
            mMainHandler.post(() -> {
                Toast.makeText(this,
                        ok ? (enable ? "已開啟硬體旁路供電 (0 mA)" : "已恢復正常快充") : "切換硬體旁路失敗",
                        Toast.LENGTH_SHORT).show();
                refreshAllStatesAsync();
            });
        });
    }

    private void setChargeLimitAsync(int pct) {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            boolean ok = BatteryChargeHelper.setChargeLimit(pct);
            BatteryWatchdogService.syncServiceState(this);
            mMainHandler.post(() -> {
                if (ok) updateChargeLimitButtons(pct);
                Toast.makeText(this,
                        ok ? (pct > 0 ? ("已設定充電上限 " + pct + "%（" + (pct - 2) + "% 復充）") : "已關閉充電上限") : "設定失敗",
                        Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void renderDisplayDiagUi(DisplayRefreshHelper.DisplayRefreshStatus st) {
        if (mDisplayDiagTv == null || st == null) return;
        String modeStr = st.lock120Hz ? "遊戲防降幀 120Hz (lock_120hz=1)" : "LTPO 1Hz 待機省電 (lock_120hz=0)";
        mDisplayDiagTv.setText(
                "• 目前分流模式：" + modeStr + "\n"
                        + "• min_refresh_rate=" + st.minRefreshRate + " / peak_refresh_rate=" + st.peakRefreshRate + "\n"
                        + "• 面板 dynamic_fps：" + st.dynamicFps
        );
    }

    private void refreshDisplayDiagAsync() {
        mExecutor.execute(() -> {
            final DisplayRefreshHelper.DisplayRefreshStatus st = DisplayRefreshHelper.inspectStatus(this);
            mMainHandler.post(() -> {
                updateRefreshRateButtons(st.lock120Hz);
                renderDisplayDiagUi(st);
                Toast.makeText(this, "已手動刷新 LTPO 診斷狀態", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void setRefreshRateModeAsync(boolean lock120) {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            boolean ok = DisplayRefreshHelper.setRefreshMode(this, lock120);
            final DisplayRefreshHelper.DisplayRefreshStatus st = DisplayRefreshHelper.inspectStatus(this);
            mMainHandler.post(() -> {
                if (ok) {
                    updateRefreshRateButtons(lock120);
                    renderDisplayDiagUi(st);
                }
                Toast.makeText(this,
                        ok ? (lock120 ? "已切換為遊戲防降幀 120Hz" : "已恢復 LTPO 1Hz 待機省電") : "切換失敗",
                        Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void toggleHzOverlay(boolean enable) {
        if (enable && !Settings.canDrawOverlays(this)) {
            mSyncingUi = true;
            mSwHzOverlay.setChecked(false);
            mSyncingUi = false;
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
            Toast.makeText(this, "請先授予「顯示在其他應用程式上層」權限", Toast.LENGTH_LONG).show();
            return;
        }
        Intent svc = new Intent(this, RefreshRateOverlayService.class);
        if (enable) startForegroundService(svc);
        else stopService(svc);
    }

    private void applyAnimationPresetAsync(AnimationHelper.AnimConfig cfg, String label) {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            boolean ok = AnimationHelper.applyConfig(this, cfg);
            boolean bootApply = AnimationHelper.isBootApplyEnabled();
            boolean highBlur = PrivilegedHelper.getPropBool(NezhaProps.PROP_FORCE_HIGH_BLUR, false);
            mMainHandler.post(() -> {
                if (ok) {
                    mSyncingUi = true;
                    try {
                        updateAnimationUi(cfg, bootApply, highBlur);
                    } finally {
                        mSyncingUi = false;
                    }
                }
                Toast.makeText(this,
                        ok ? ("已套用「" + label + "」(" + cfg.windowScale + " / 速率 " + cfg.miuiHomeRate + ")") : "動畫設定套用失敗",
                        Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void showScalePickerDialog(int which, String title) {
        if (!requireRootOrWarn()) return;
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(AnimationHelper.SCALE_OPTIONS, (d, idx) -> {
                    String val = AnimationHelper.SCALE_OPTIONS[idx];
                    String w = (which == 0) ? val : mAnimConfig.windowScale;
                    String t = (which == 1) ? val : mAnimConfig.transitionScale;
                    String a = (which == 2) ? val : mAnimConfig.animatorScale;
                    AnimationHelper.AnimConfig next = new AnimationHelper.AnimConfig(w, t, a, mAnimConfig.miuiHomeRate);
                    applyAnimationPresetAsync(next, "自訂動畫縮放 " + val);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void toggleAnimBootApplyAsync(boolean enable) {
        if (!requireRootOrWarn()) {
            refreshAllStatesAsync();
            return;
        }
        final AnimationHelper.AnimConfig snapshot = mAnimConfig;
        mExecutor.execute(() -> {
            boolean ok = AnimationHelper.setBootApplyEnabled(this, enable, snapshot);
            mMainHandler.post(() -> {
                Toast.makeText(this,
                        ok ? (enable ? "已開啟開機一次套用動畫設定" : "已關閉開機自動套用動畫") : "設定失敗",
                        Toast.LENGTH_SHORT).show();
                if (!ok) refreshAllStatesAsync();
            });
        });
    }

    private void applyAndRefreshLauncherAsync() {
        if (!requireRootOrWarn()) return;
        final AnimationHelper.AnimConfig snapshot = mAnimConfig;
        mExecutor.execute(() -> {
            boolean cfgOk = AnimationHelper.applyConfig(this, snapshot);
            boolean refOk = AnimationHelper.refreshLauncher();
            mMainHandler.post(() -> Toast.makeText(this,
                    (cfgOk && refOk) ? "已寫入動畫設定並重整 HyperOS 桌面" : "桌面重整指令回傳異常",
                    Toast.LENGTH_SHORT).show());
        });
    }

    // =========================================================================
    // Tab 4 Actions
    // =========================================================================
    private void confirmAndRun(String title, String message, Runnable rootAction) {
        if (!requireRootOrWarn()) return;
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("確定執行", (d, w) -> mExecutor.execute(rootAction))
                .setNegativeButton("取消", null)
                .show();
    }

    private void exportDebugLogAsync() {
        if (!requireRootOrWarn()) return;
        Toast.makeText(this, "正在打包脫敏除錯 ZIP（自動遮罩金鑰與個資）...", Toast.LENGTH_SHORT).show();
        mExecutor.execute(() -> {
            IntegrityHelper.OpResult res = RescueHelper.exportDebugLog(this);
            mMainHandler.post(() -> Toast.makeText(this, res.message, Toast.LENGTH_LONG).show());
        });
    }

    private void updateTimedSigStatusUi(String untilRaw) {
        if (mTimedSigTv == null) return;
        long until = 0L;
        if (untilRaw != null && !untilRaw.trim().isEmpty()) {
            try {
                until = Long.parseLong(untilRaw.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        long now = System.currentTimeMillis();
        if (until > now) {
            long remSec = (until - now) / 1000L;
            long mins = remSec / 60L;
            long secs = remSec % 60L;
            mTimedSigTv.setText("目前狀態：臨時安裝模式啟用中（剩餘 " + mins + " 分 " + secs + " 秒，到期／重開機自動鎖回）");
            mTimedSigTv.setTextColor(UiKit.COLOR_AMBER);
        } else {
            mTimedSigTv.setText("目前狀態：安全模式（預設關閉常駐繞過；開啟 App 時才計算倒數，零背景計時器）");
            mTimedSigTv.setTextColor(UiKit.COLOR_GREEN);
        }
    }

    private void enableTimedSigBypass30mAsync() {
        if (!requireRootOrWarn()) return;
        long untilMs = System.currentTimeMillis() + (30L * 60L * 1000L);
        mExecutor.execute(() -> {
            boolean ok = SuExecutor.execRoot("setprop " + NezhaProps.PROP_SIG_BYPASS_UNTIL + " " + untilMs).ok;
            mMainHandler.post(() -> {
                Toast.makeText(
                        this,
                        ok ? "已開啟臨時安裝模式 30 分鐘（重開機／到期自動恢復原廠校驗）" : "設定失敗",
                        Toast.LENGTH_LONG
                ).show();
                refreshAllStatesAsync();
            });
        });
    }

    private void lockSigBypassNowAsync() {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            boolean ok = SuExecutor.execBatch(java.util.Arrays.asList(
                    "setprop " + NezhaProps.PROP_SIG_BYPASS_UNTIL + " 0",
                    "setprop " + NezhaProps.PROP_ALLOW_DOWNGRADE + " 0",
                    "setprop " + NezhaProps.PROP_DISABLE_SIG_VERIFY + " 0",
                    "setprop " + NezhaProps.PROP_ALLOW_SIG_MISMATCH + " 0",
                    "setprop " + InstallerHelper.PROP_SKIP_INSTALL_SCAN + " 0"
            ), SuExecutor.DEFAULT_TIMEOUT_MS).ok;
            mMainHandler.post(() -> {
                Toast.makeText(
                        this,
                        ok ? "已立即鎖回安全模式（所有簽章／降級繞過已關閉）" : "操作失敗",
                        Toast.LENGTH_LONG
                ).show();
                refreshAllStatesAsync();
            });
        });
    }

    private void refreshDimmingDashboardAsync() {
        if (!requireRootOrWarn()) return;
        Toast.makeText(this, "正在讀取顯示與 DC 調光唯讀狀態...", Toast.LENGTH_SHORT).show();
        mExecutor.execute(() -> {
            DisplayDimmingHelper.DisplayDashboard dash = DisplayDimmingHelper.readDashboard(this);
            String report = dash.toCopyableReport();
            mMainHandler.post(() -> {
                mLastDimmingReport = report;
                if (mDimmingDashTv != null) {
                    mDimmingDashTv.setText(
                            "• dynamic_fps：" + dash.dynamicFps + "\n"
                                    + "• 原始 DBV 亮度：" + dash.rawDbv + " (" + dash.dbvSource + ")\n"
                                    + "• libsensor-boledalgo：" + dash.boledDcText + "\n"
                                    + "• 機身溫度：" + dash.thermalSummary + "\n"
                                    + "• DC 偵測摘要：" + dash.dcStatus.summary
                                    + "（mi_display 可讀節點 " + dash.dcStatus.readableDisplayNodes.size() + " 個）"
                    );
                }
            });
        });
    }

    private void copyDimmingReport() {
        if (mLastDimmingReport == null || mLastDimmingReport.isEmpty()) {
            Toast.makeText(this, "請先點擊「手動刷新顯示儀表板」", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("nezha_display_diag", mLastDimmingReport));
            Toast.makeText(this, "已複製顯示與調光診斷結果", Toast.LENGTH_SHORT).show();
        }
    }

    private void showCustomDcCommandDialog() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = UiKit.dp(this, 14);
        body.setPadding(p, p, p, p);

        TextView warn = new TextView(this);
        warn.setText("安全提示：禁止填寫 /vendor、/dtbo 或未驗證的 disp_param 十六進位寫入。須勾選已於 Termux 實測有效後才允許套用。");
        warn.setTextColor(UiKit.COLOR_AMBER);
        warn.setTextSize(12f);
        body.addView(warn);

        EditText onEt = new EditText(this);
        onEt.setHint("開啟 DC 指令（例如已驗證之 settings put ...）");
        onEt.setText(DisplayDimmingHelper.getCustomCmdOn(this));
        onEt.setSingleLine(true);
        body.addView(onEt);

        EditText offEt = new EditText(this);
        offEt.setHint("關閉 DC 指令（還原 PWM 模式）");
        offEt.setText(DisplayDimmingHelper.getCustomCmdOff(this));
        offEt.setSingleLine(true);
        body.addView(offEt);

        CheckBox cb = new CheckBox(this);
        cb.setText("我已在 Termux 實測有效");
        cb.setChecked(DisplayDimmingHelper.isCustomCmdVerified(this));
        body.addView(cb);

        new AlertDialog.Builder(this)
                .setTitle("DC 調光自訂實機驗證指令")
                .setView(body)
                .setPositiveButton("儲存", (d, w) -> {
                    String cmdOn = onEt.getText().toString().trim();
                    String cmdOff = offEt.getText().toString().trim();
                    boolean verified = cb.isChecked();
                    if (verified && (!DisplayDimmingHelper.isSafeCustomCommand(cmdOn)
                            || !DisplayDimmingHelper.isSafeCustomCommand(cmdOff))) {
                        Toast.makeText(this, "指令含禁止路徑或關鍵字（/vendor、disp_param 等），已拒絕儲存", Toast.LENGTH_LONG).show();
                        return;
                    }
                    DisplayDimmingHelper.saveCustomCommands(this, cmdOn, cmdOff, verified);
                    Toast.makeText(this, verified ? "已儲存自訂驗證指令" : "已儲存（未勾選實測，維持唯讀）", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void toggleCreativeModeAsync(boolean enable) {
        mExecutor.execute(() -> {
            CreativeModeHelper.Result res = CreativeModeHelper.setCreativeMode(this, enable);
            mMainHandler.post(() -> {
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                if (res.needsDndPermission) {
                    CreativeModeHelper.openDndPolicySettings(this);
                }
                refreshAllStatesAsync();
            });
        });
    }

    private void toggleTouch300HzAsync(boolean enable) {
        if (!requireRootOrWarn()) {
            refreshAllStatesAsync();
            return;
        }
        mExecutor.execute(() -> {
            IntegrityHelper.OpResult res = HardwareControlHelper.setTouch300HzPreference(enable);
            mMainHandler.post(() -> {
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                refreshAllStatesAsync();
            });
        });
    }

    private void exportSettingsBackupAsync() {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            ConfigBackupHelper.ExportResult res = ConfigBackupHelper.exportTimestampedBackup(this);
            mMainHandler.post(() -> Toast.makeText(this, res.message, Toast.LENGTH_LONG).show());
        });
    }

    private void confirmImportSettingsBackup() {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            final String defaultPath = ConfigBackupHelper.findLatestBackupPath();
            mMainHandler.post(() -> {
                EditText et = new EditText(this);
                et.setText(defaultPath);
                et.setSingleLine(true);
                new AlertDialog.Builder(this)
                        .setTitle("匯入設定備份（預覽差異）")
                        .setMessage("選擇備份 JSON 路徑（系統會先檢核格式並拒絕含私鑰檔案）：")
                        .setView(et)
                        .setPositiveButton("檢查並預覽差異", (d, w) -> {
                            String chosen = et.getText().toString().trim();
                            mExecutor.execute(() -> {
                                String raw = ConfigBackupHelper.readFileUtf8(chosen);
                                ConfigBackupHelper.ValidationResult vr = ConfigBackupHelper.validateImportJson(raw);
                                if (!vr.valid) {
                                    mMainHandler.post(() -> Toast.makeText(this, vr.message, Toast.LENGTH_LONG).show());
                                    return;
                                }
                                JSONObject current = ConfigBackupHelper.buildCurrentConfigJson(this);
                                String preview = ConfigBackupHelper.buildDiffPreview(current, vr.json);
                                mMainHandler.post(() -> new AlertDialog.Builder(this)
                                        .setTitle("確認還原設定（" + vr.message + "）")
                                        .setMessage(preview)
                                        .setPositiveButton("確定套用", (d2, w2) -> mExecutor.execute(() -> {
                                            ConfigBackupHelper.ApplyResult ar = ConfigBackupHelper.applyValidatedConfigDetailed(this, vr.json);
                                            mMainHandler.post(() -> {
                                                Toast.makeText(
                                                        this,
                                                        ar.message,
                                                        Toast.LENGTH_LONG
                                                ).show();
                                                refreshAllStatesAsync();
                                            });
                                        }))
                                        .setNegativeButton("取消", null)
                                        .show());
                            });
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }
}
