package com.nezha.control;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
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
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * NezhaControl v2.0 - 4-Tab Normal System App Control Center for Xiaomi 17 Ultra (nezha).
 *
 * Installed as a normal system app (/system_ext/app/NezhaControl/NezhaControl.apk) with
 * zero privapp-permissions dependency. All privileged operations run via KernelSU Root (su);
 * when Root is not yet granted, the UI safely degrades to read-only mode without crashing.
 */
public class MainActivity extends Activity {

    private static final String[] TAB_LABELS = {
            "系統框架",
            "三綠支付",
            "電池螢幕",
            "重啟救援"
    };

    private static final String[] SS_MODE_LABELS = {"關閉", "全域", "白名單", "黑名單"};
    private static final String[] CHARGE_LIMIT_LABELS = {"關閉", "80%", "85%", "90%"};
    private static final int[] CHARGE_LIMIT_VALUES = {0, 80, 85, 90};

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private boolean mSyncingUi = false;
    private boolean mRootGranted = false;
    private int mActiveTab = 0;

    // Header & Root read-only banner
    private TextView mRootBadgeTv;
    private LinearLayout mReadOnlyBanner;

    // 4-Tab navigation
    private final Button[] mTabButtons = new Button[4];
    private final ScrollView[] mTabPages = new ScrollView[4];

    // Tab 1: System & Framework
    private Switch mSwDowngrade, mSwDisableSig, mSwSigMismatch;
    private final Button[] mSsModeButtons = new Button[4];
    private Button mManageSsAppsBtn;
    private Switch mSwFreeformLimit, mSwForceHighBlur;

    // Tab 2: Play Integrity & Google Pay
    private TextView mIntegrityDashTv;
    private LinearLayout mConflictBox;
    private TextView mConflictTv;

    // Tab 3: Battery, Display & App Freezer
    private TextView mBatteryStatsTv;
    private LinearLayout mHardwareChargeCard;
    private TextView mChargeNodeTv;
    private Switch mSwBypassCharge;
    private final Button[] mChargeLimitButtons = new Button[4];
    private Button mBtnLtpo, mBtnLock120;
    private Switch mSwHzOverlay;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        root.addView(buildTopHeader());
        root.addView(buildReadOnlyBanner());

        // Main 4-tab content container
        FrameLayout tabHost = new FrameLayout(this);
        tabHost.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        mTabPages[0] = wrapInScroll(buildTab1Framework());
        mTabPages[1] = wrapInScroll(buildTab2Integrity());
        mTabPages[2] = wrapInScroll(buildTab3BatteryDisplay());
        mTabPages[3] = wrapInScroll(buildTab4Rescue());

        for (int i = 0; i < 4; i++) {
            mTabPages[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            tabHost.addView(mTabPages[i]);
        }
        root.addView(tabHost);

        // Bottom 4-Tab Navigation Bar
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
        title.setText("NezhaControl v2.0");
        title.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(19f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topRow.addView(title);

        Button refreshBtn = UiKit.makePillButton(this, "重新整理", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        refreshBtn.setOnClickListener(v -> refreshAllStatesAsync());
        topRow.addView(refreshBtn);
        bar.addView(topRow);

        String slot = PrivilegedHelper.getProp("ro.boot.slot_suffix", "");
        String slotTxt = slot.isEmpty() ? "" : (" · Slot " + slot.replace("_", "").toUpperCase(Locale.US));
        TextView sub = new TextView(this);
        sub.setText(Build.MODEL + " (" + Build.DEVICE + ")" + slotTxt + " · " + Build.VERSION.INCREMENTAL);
        sub.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        sub.setTextSize(11.5f);
        sub.setPadding(0, UiKit.dp(this, 2), 0, UiKit.dp(this, 4));
        bar.addView(sub);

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
            btn.setTextSize(12.5f);
            btn.setPadding(UiKit.dp(this, 6), UiKit.dp(this, 8), UiKit.dp(this, 6), UiKit.dp(this, 8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            );
            if (i > 0) lp.leftMargin = UiKit.dp(this, 6);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> selectTab(idx));
            mTabButtons[i] = btn;
            bar.addView(btn);
        }
        return bar;
    }

    private void selectTab(int index) {
        mActiveTab = index;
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
    // TAB 1: 系統與框架控制 (NezhaHooks persist.sys.nezha.*)
    // =========================================================================
    private LinearLayout buildTab1Framework() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // Card 1: Core Patches
        LinearLayout coreCard = UiKit.makeCard(this);
        coreCard.addView(UiKit.makeSectionHeader(this, "核心破解（NezhaHooks 無鎖即時生效）"));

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
        dLp.topMargin = UiKit.dp(this, 12);
        disableAllBtn.setLayoutParams(dLp);
        disableAllBtn.setOnClickListener(v -> disableAllCorePatchesAsync());
        coreCard.addView(disableAllBtn);
        page.addView(coreCard);

        // Card 2: FLAG_SECURE Screenshot Bypass
        LinearLayout ssCard = UiKit.makeCard(this);
        ssCard.addView(UiKit.makeSectionHeader(this, "解除 FLAG_SECURE 任意視窗截圖"));

        TextView ssDesc = new TextView(this);
        ssDesc.setText("無鎖讀取 persist.sys.nezha.screenshot_mode，支援全域／白名單／黑名單模式。");
        ssDesc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        ssDesc.setTextSize(12f);
        ssDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        ssCard.addView(ssDesc);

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
        mLp.topMargin = UiKit.dp(this, 10);
        mManageSsAppsBtn.setLayoutParams(mLp);
        mManageSsAppsBtn.setOnClickListener(v -> startActivity(new Intent(this, AppListActivity.class)));
        ssCard.addView(mManageSsAppsBtn);
        page.addView(ssCard);

        // Card 3: HyperOS Framework Enhancements
        LinearLayout fxCard = UiKit.makeCard(this);
        fxCard.addView(UiKit.makeSectionHeader(this, "HyperOS 框架增強（小窗與毛玻璃）"));

        mSwFreeformLimit = UiKit.addSwitchRow(
                this, fxCard,
                "解除小窗同開數量上限 (2 → 8)",
                "寫入 persist.sys.nezha.freeform_unlimited",
                false
        );
        mSwFreeformLimit.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) setNezhaPropAsync(NezhaProps.PROP_FREEFORM_UNLIMITED, checked ? "1" : "0", "解除小窗上限");
        });

        fxCard.addView(UiKit.makeDivider(this));

        mSwForceHighBlur = UiKit.addSwitchRow(
                this, fxCard,
                "強制開啟高階即時毛玻璃模糊",
                "寫入 persist.sys.nezha.force_high_blur（CrossWindowBlurListeners）",
                false
        );
        mSwForceHighBlur.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) setNezhaPropAsync(NezhaProps.PROP_FORCE_HIGH_BLUR, checked ? "1" : "0", "強制高階毛玻璃");
        });

        page.addView(fxCard);
        return page;
    }

    // =========================================================================
    // TAB 2: 三綠與 Google Pay（模組無關控制台）
    // =========================================================================
    private LinearLayout buildTab2Integrity() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // Prominent Red Conflict Warning Box
        mConflictBox = new LinearLayout(this);
        mConflictBox.setOrientation(LinearLayout.VERTICAL);
        mConflictBox.setBackground(UiKit.roundedRect(this, Color.parseColor("#3B1219"), 14, UiKit.COLOR_RED));
        int cp = UiKit.dp(this, 14);
        mConflictBox.setPadding(cp, cp, cp, cp);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cLp.bottomMargin = UiKit.dp(this, 12);
        mConflictBox.setLayoutParams(cLp);
        mConflictBox.setVisibility(View.GONE);

        TextView warnTitle = new TextView(this);
        warnTitle.setText("⛔ 偵測到三綠 / Zygisk 模組衝突警告（防卡開機動畫）");
        warnTitle.setTextColor(Color.parseColor("#FCA5A5"));
        warnTitle.setTextSize(14f);
        warnTitle.setTypeface(Typeface.DEFAULT_BOLD);
        mConflictBox.addView(warnTitle);

        mConflictTv = new TextView(this);
        mConflictTv.setTextColor(Color.WHITE);
        mConflictTv.setTextSize(12.5f);
        mConflictTv.setPadding(0, UiKit.dp(this, 6), 0, 0);
        mConflictBox.addView(mConflictTv);
        page.addView(mConflictBox);

        // Status Dashboard Card
        LinearLayout dashCard = UiKit.makeCard(this);
        dashCard.addView(UiKit.makeSectionHeader(this, "三綠與 Google Pay 狀態儀表板"));

        mIntegrityDashTv = new TextView(this);
        mIntegrityDashTv.setText("正在掃描 KernelSU、SELinux 與 /data/adb/modules/...");
        mIntegrityDashTv.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        mIntegrityDashTv.setTextSize(12.5f);
        mIntegrityDashTv.setLineSpacing(UiKit.dp(this, 3), 1f);
        dashCard.addView(mIntegrityDashTv);
        page.addView(dashCard);

        // Keybox / Target / Security Patch Management Card
        LinearLayout kbCard = UiKit.makeCard(this);
        kbCard.addView(UiKit.makeSectionHeader(this, "TrickyStore / TEESimulator / Integrity-Box 管理"));

        TextView kbDesc = new TextView(this);
        kbDesc.setText("同時相容 /data/adb/tricky_store/ 與 /data/adb/Box-Brain/；匯入 keybox.xml 前會先驗證 XML 結構並自動備份舊檔為 keybox.xml.bak。");
        kbDesc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        kbDesc.setTextSize(12f);
        kbDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        kbCard.addView(kbDesc);

        LinearLayout kbRow = new LinearLayout(this);
        kbRow.setOrientation(LinearLayout.HORIZONTAL);
        Button urlBtn = UiKit.makePillButton(this, "線上 URL 匯入 Keybox", UiKit.COLOR_BLUE, Color.WHITE);
        urlBtn.setOnClickListener(v -> showImportKeyboxUrlDialog());
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        uLp.rightMargin = UiKit.dp(this, 8);
        urlBtn.setLayoutParams(uLp);
        kbRow.addView(urlBtn);

        Button fileBtn = UiKit.makePillButton(this, "本機檔案匯入 Keybox", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        fileBtn.setOnClickListener(v -> showImportKeyboxFileDialog());
        fileBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        kbRow.addView(fileBtn);
        kbCard.addView(kbRow);

        Button targetBtn = UiKit.makePillButton(this, "勾選管理 target.txt（GMS / 商店 / 錢包 / 銀行）", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_CYAN);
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

        Button patchBtn = UiKit.makePillButton(
                this,
                "一鍵對齊 security_patch.txt (" + Build.VERSION.SECURITY_PATCH + ")",
                UiKit.COLOR_PILL_OFF,
                UiKit.COLOR_TEXT_PRIMARY
        );
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        pLp.topMargin = UiKit.dp(this, 8);
        patchBtn.setLayoutParams(pLp);
        patchBtn.setOnClickListener(v -> alignSecurityPatchAsync());
        kbCard.addView(patchBtn);
        page.addView(kbCard);

        // One-Click Play Store / Google Wallet Fix Card
        LinearLayout fixCard = UiKit.makeCard(this);
        fixCard.addView(UiKit.makeSectionHeader(this, "一鍵修復與模組檢視"));

        Button fixBtn = UiKit.makePillButton(this, "一鍵修復 Play 商店 / Google 錢包（停止並清快取）", UiKit.COLOR_GREEN, Color.WHITE);
        fixBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        fixBtn.setOnClickListener(v -> fixPlayWalletAsync());
        fixCard.addView(fixBtn);

        Button ksuBtn = UiKit.makePillButton(this, "檢視已安裝 KernelSU 模組清單", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        kLp.topMargin = UiKit.dp(this, 8);
        ksuBtn.setLayoutParams(kLp);
        ksuBtn.setOnClickListener(v -> startActivity(new Intent(this, KsuModulesActivity.class)));
        fixCard.addView(ksuBtn);
        page.addView(fixCard);

        return page;
    }

    // =========================================================================
    // TAB 3: 小米 17 電池保養、螢幕與凍結箱
    // =========================================================================
    private LinearLayout buildTab3BatteryDisplay() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // Card 1: Real Battery Telemetry
        LinearLayout telCard = UiKit.makeCard(this);
        telCard.addView(UiKit.makeSectionHeader(this, "電池健康與即時狀態（Root sysfs 讀取）"));

        mBatteryStatsTv = new TextView(this);
        mBatteryStatsTv.setText("正在讀取電池循環次數、電流與溫度...");
        mBatteryStatsTv.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        mBatteryStatsTv.setTextSize(13f);
        mBatteryStatsTv.setLineSpacing(UiKit.dp(this, 3), 1f);
        telCard.addView(mBatteryStatsTv);
        page.addView(telCard);

        // Card 2: Xiaomi 17 Surge MCA Hardware Bypass & Charge Limit (auto-hidden if unsupported)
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
                "寫入 bypass all 0（拔除 USB 線將自動觸發看門狗寫回 bypass all 1）",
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

        // Card 3: Display Refresh Rate Toggle
        LinearLayout dispCard = UiKit.makeCard(this);
        dispCard.addView(UiKit.makeSectionHeader(this, "螢幕更新率快捷切換"));

        LinearLayout hzRow = new LinearLayout(this);
        hzRow.setOrientation(LinearLayout.HORIZONTAL);

        mBtnLtpo = UiKit.makePillButton(this, "原廠 LTPO 動態省電", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        LinearLayout.LayoutParams ltpoLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ltpoLp.rightMargin = UiKit.dp(this, 8);
        mBtnLtpo.setLayoutParams(ltpoLp);
        mBtnLtpo.setOnClickListener(v -> setRefreshRateModeAsync(false));
        hzRow.addView(mBtnLtpo);

        mBtnLock120 = UiKit.makePillButton(this, "全域強制 120Hz", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        mBtnLock120.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mBtnLock120.setOnClickListener(v -> setRefreshRateModeAsync(true));
        hzRow.addView(mBtnLock120);
        dispCard.addView(hzRow);

        dispCard.addView(UiKit.makeDivider(this));

        mSwHzOverlay = UiKit.addSwitchRow(
                this, dispCard,
                "即時更新率 Hz 懸浮疊層",
                "於螢幕角落顯示即時更新率（需懸浮視窗權限）",
                false
        );
        mSwHzOverlay.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleHzOverlay(checked);
        });
        page.addView(dispCard);

        // Card 4: System App Safe Freezer
        LinearLayout freezeCard = UiKit.makeCard(this);
        freezeCard.addView(UiKit.makeSectionHeader(this, "系統 App 安全凍結箱"));

        TextView fDesc = new TextView(this);
        fDesc.setText("透過 pm disable-user --user 0 / pm enable 安全凍結與解凍內建軟體，完全不動實體系統分區檔案。");
        fDesc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        fDesc.setTextSize(12f);
        fDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        freezeCard.addView(fDesc);

        Button freezeBtn = UiKit.makePillButton(this, "開啟系統 App 安全凍結箱", UiKit.COLOR_BLUE, Color.WHITE);
        freezeBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        freezeBtn.setOnClickListener(v -> startActivity(new Intent(this, DebloatManagerActivity.class)));
        freezeCard.addView(freezeBtn);
        page.addView(freezeCard);

        return page;
    }

    // =========================================================================
    // TAB 4: 進階重啟與一鍵救援
    // =========================================================================
    private LinearLayout buildTab4Rescue() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // Card 1: Advanced Power Menu
        LinearLayout pwrCard = UiKit.makeCard(this);
        pwrCard.addView(UiKit.makeSectionHeader(this, "進階重啟選單"));

        Button fbBtn = UiKit.makePillButton(this, "重啟至 Fastboot 模式（線刷 / 救磚）", UiKit.COLOR_AMBER, Color.BLACK);
        fbBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        fbBtn.setOnClickListener(v -> confirmAndRun("重啟至 Fastboot", "確定立即重啟至 Fastboot 模式？",
                () -> RescueHelper.rebootFastboot()));
        pwrCard.addView(fbBtn);

        Button recBtn = UiKit.makePillButton(this, "重啟至 Recovery 模式", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        rLp.topMargin = UiKit.dp(this, 8);
        recBtn.setLayoutParams(rLp);
        recBtn.setOnClickListener(v -> confirmAndRun("重啟至 Recovery", "確定立即重啟至 Recovery 模式？",
                () -> RescueHelper.rebootRecovery()));
        pwrCard.addView(recBtn);

        Button uiBtn = UiKit.makePillButton(this, "僅重啟 SystemUI（套用介面設定免重開機）", UiKit.COLOR_BLUE, Color.WHITE);
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        uLp.topMargin = UiKit.dp(this, 8);
        uiBtn.setLayoutParams(uLp);
        uiBtn.setOnClickListener(v -> confirmAndRun("重啟 SystemUI", "確定重新啟動系統介面？畫面會短暫黑屏 1-2 秒。",
                () -> RescueHelper.restartSystemUi()));
        pwrCard.addView(uiBtn);
        page.addView(pwrCard);

        // Card 2: One-Click Debug Log Export
        LinearLayout logCard = UiKit.makeCard(this);
        logCard.addView(UiKit.makeSectionHeader(this, "一鍵匯出排錯日誌"));

        TextView logDesc = new TextView(this);
        logDesc.setText("擷取最近 500 行 logcat、KernelSU 模組清單、SELinux 狀態與 persist.sys.nezha.* 屬性，輸出至：\n"
                + RescueHelper.DEBUG_LOG_PATH);
        logDesc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        logDesc.setTextSize(12f);
        logDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        logCard.addView(logDesc);

        Button exportBtn = UiKit.makePillButton(this, "立即匯出排錯日誌", UiKit.COLOR_GREEN, Color.WHITE);
        exportBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        exportBtn.setOnClickListener(v -> exportDebugLogAsync());
        logCard.addView(exportBtn);
        page.addView(logCard);

        // Card 3: Emergency Safe Mode
        LinearLayout safeCard = UiKit.makeCard(this);
        safeCard.addView(UiKit.makeSectionHeader(this, "緊急安全模式（一鍵停用全部 KSU 模組）"));

        TextView safeDesc = new TextView(this);
        safeDesc.setText("若安裝新模組後異常或擔心重開機卡動畫，將為 /data/adb/modules/* 底下所有模組建立 disable 標記並立即重啟。");
        safeDesc.setTextColor(Color.parseColor("#FCA5A5"));
        safeDesc.setTextSize(12f);
        safeDesc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        safeCard.addView(safeDesc);

        Button safeBtn = UiKit.makePillButton(this, "⚠ 啟動緊急安全模式並重啟", UiKit.COLOR_RED, Color.WHITE);
        safeBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        safeBtn.setOnClickListener(v -> confirmAndRun(
                "啟動緊急安全模式",
                "這將停用所有 /data/adb/modules/* 內的 KernelSU 模組並立即重啟手機，確定繼續？",
                () -> RescueHelper.triggerEmergencySafeMode()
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

            // Tab 1 state
            final boolean downgrade = PrivilegedHelper.getPropBool(NezhaProps.PROP_ALLOW_DOWNGRADE, false);
            final boolean disableSig = PrivilegedHelper.getPropBool(NezhaProps.PROP_DISABLE_SIG_VERIFY, false);
            final boolean sigMismatch = PrivilegedHelper.getPropBool(NezhaProps.PROP_ALLOW_SIG_MISMATCH, false);
            final int ssMode = PrivilegedHelper.getPropInt(NezhaProps.PROP_SCREENSHOT_MODE, 0);
            final Set<String> ssPkgs = NezhaProps.readScreenshotPackageList();
            final boolean freeform = PrivilegedHelper.getPropBool(NezhaProps.PROP_FREEFORM_UNLIMITED, false);
            final boolean highBlur = PrivilegedHelper.getPropBool(NezhaProps.PROP_FORCE_HIGH_BLUR, false);

            // Tab 2 state
            final IntegrityHelper.IntegrityStatus integrity = IntegrityHelper.inspectStatus();

            // Tab 3 state
            final BatteryChargeHelper.BatteryStats bat = BatteryChargeHelper.readStats(this);
            final BatteryChargeHelper.ChargeNodeKind nodeKind = rootOk
                    ? BatteryChargeHelper.probeChargeNode()
                    : BatteryChargeHelper.ChargeNodeKind.NONE;
            final boolean bypassOn = PrivilegedHelper.getPropBool(NezhaProps.PROP_BYPASS_CHARGE, false);
            final int chargeLim = PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0);
            final boolean lock120 = PrivilegedHelper.getPropBool(NezhaProps.PROP_LOCK_120HZ, false);

            mMainHandler.post(() -> {
                mSyncingUi = true;
                mRootGranted = rootOk;
                try {
                    if (rootOk) {
                        mRootBadgeTv.setText("● KernelSU Root 已授權（一般系統 App 模式）");
                        mRootBadgeTv.setTextColor(UiKit.COLOR_GREEN);
                        mReadOnlyBanner.setVisibility(View.GONE);
                    } else {
                        mRootBadgeTv.setText("● 未授權 Root（唯讀降級模式）");
                        mRootBadgeTv.setTextColor(UiKit.COLOR_AMBER);
                        mReadOnlyBanner.setVisibility(View.VISIBLE);
                    }

                    // Tab 1 UI
                    mSwDowngrade.setChecked(downgrade);
                    mSwDisableSig.setChecked(disableSig);
                    mSwSigMismatch.setChecked(sigMismatch);
                    updateSsModeButtons(ssMode);
                    mManageSsAppsBtn.setText("管理截圖白名單 / 黑名單 App（目前 " + ssPkgs.size() + " 個）");
                    mSwFreeformLimit.setChecked(freeform);
                    mSwForceHighBlur.setChecked(highBlur);

                    // Tab 2 UI
                    if (!integrity.conflictWarnings.isEmpty()) {
                        mConflictBox.setVisibility(View.VISIBLE);
                        StringBuilder wsb = new StringBuilder();
                        for (String w : integrity.conflictWarnings) {
                            if (wsb.length() > 0) wsb.append("\n\n");
                            wsb.append("• ").append(w);
                        }
                        mConflictTv.setText(wsb.toString());
                    } else {
                        mConflictBox.setVisibility(View.GONE);
                    }

                    StringBuilder dsb = new StringBuilder();
                    dsb.append("• KernelSU Root：").append(integrity.rootGranted ? "已授權 ✓" : "未授權（唯讀）").append('\n');
                    dsb.append("• SELinux 狀態：").append(integrity.selinuxMode)
                            .append(integrity.selinuxEnforcing ? " ✓" : " ⚠（需 Enforcing）").append('\n');
                    dsb.append("• 啟用中模組數：").append(integrity.activeModuleCount).append(" 個\n");
                    dsb.append("• 偵測 Zygisk 實作：")
                            .append(integrity.activeZygiskImpls.isEmpty() ? "未偵測到" : String.join(", ", integrity.activeZygiskImpls))
                            .append(integrity.hasShamiko ? " + Shamiko" : "").append('\n');
                    dsb.append("• TrickyStore / TEESimulator：").append(integrity.hasTrickyStoreDir ? "已偵測 (/data/adb/tricky_store)" : "未建立").append('\n');
                    dsb.append("• Integrity-Box：").append(integrity.hasBoxBrainDir ? "已偵測 (/data/adb/Box-Brain)" : "未建立").append('\n');
                    dsb.append("• keybox.xml：").append(integrity.hasKeybox ? "已存在 ✓" : "尚未匯入").append('\n');
                    dsb.append("• target.txt 目標數：").append(integrity.targetCount).append(" 個套件\n");
                    dsb.append("• security_patch.txt：").append(integrity.securityPatchFile.isEmpty() ? "未設定" : integrity.securityPatchFile);
                    mIntegrityDashTv.setText(dsb.toString());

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

                    updateRefreshRateButtons(lock120);
                    mSwHzOverlay.setChecked(RefreshRateOverlayService.isRunning());
                } finally {
                    mSyncingUi = false;
                }
            });
        });
    }

    private void updateSsModeButtons(int activeMode) {
        for (int i = 0; i < 4; i++) {
            boolean sel = (i == activeMode);
            mSsModeButtons[i].setBackground(UiKit.roundedRect(
                    this, sel ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0
            ));
            mSsModeButtons[i].setTextColor(sel ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
        }
    }

    private void updateChargeLimitButtons(int activeLimit) {
        for (int i = 0; i < 4; i++) {
            boolean sel = (CHARGE_LIMIT_VALUES[i] == activeLimit);
            mChargeLimitButtons[i].setBackground(UiKit.roundedRect(
                    this, sel ? UiKit.COLOR_GREEN : UiKit.COLOR_PILL_OFF, 10, 0
            ));
            mChargeLimitButtons[i].setTextColor(sel ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
        }
    }

    private void updateRefreshRateButtons(boolean lock120) {
        mBtnLtpo.setBackground(UiKit.roundedRect(this, !lock120 ? UiKit.COLOR_GREEN : UiKit.COLOR_PILL_OFF, 10, 0));
        mBtnLtpo.setTextColor(!lock120 ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
        mBtnLock120.setBackground(UiKit.roundedRect(this, lock120 ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0));
        mBtnLock120.setTextColor(lock120 ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
    }

    // =========================================================================
    // Tab 1 Actions
    // =========================================================================
    private void setNezhaPropAsync(String key, String value, String label) {
        if (!requireRootOrWarn()) {
            refreshAllStatesAsync();
            return;
        }
        mExecutor.execute(() -> {
            boolean ok = PrivilegedHelper.setProp(key, value);
            mMainHandler.post(() -> {
                Toast.makeText(this, ok ? (label + " 已套用") : (label + " 套用失敗"), Toast.LENGTH_SHORT).show();
                if (!ok) refreshAllStatesAsync();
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
    // Tab 2 Actions
    // =========================================================================
    private void showImportKeyboxUrlDialog() {
        if (!requireRootOrWarn()) return;
        EditText et = new EditText(this);
        et.setHint("https://example.com/keybox.xml");
        et.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle("從線上 URL 匯入 keybox.xml")
                .setMessage("下載後會自動驗證 XML 結構合法並備份舊檔為 keybox.xml.bak。")
                .setView(et)
                .setPositiveButton("下載並匯入", (d, w) -> {
                    String url = et.getText().toString().trim();
                    Toast.makeText(this, "正在下載並驗證 keybox.xml...", Toast.LENGTH_SHORT).show();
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
                .setTitle("從本機檔案匯入 keybox.xml")
                .setMessage("讀取前會驗證 XML 結構合法，並自動備份既有檔案為 keybox.xml.bak。")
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

    private void alignSecurityPatchAsync() {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            IntegrityHelper.OpResult res = IntegrityHelper.alignSecurityPatch();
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

    private void setRefreshRateModeAsync(boolean lock120) {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            String cmd;
            if (lock120) {
                cmd = "settings put system min_refresh_rate 120.0\n"
                        + "settings put system peak_refresh_rate 120.0\n"
                        + "settings put system user_refresh_rate 120\n"
                        + "setprop " + NezhaProps.PROP_LOCK_120HZ + " 1\n";
            } else {
                cmd = "settings delete system min_refresh_rate\n"
                        + "settings put system peak_refresh_rate 120.0\n"
                        + "settings put system user_refresh_rate 120\n"
                        + "setprop " + NezhaProps.PROP_LOCK_120HZ + " 0\n";
            }
            boolean ok = PrivilegedHelper.execRoot(cmd).ok;
            mMainHandler.post(() -> {
                if (ok) updateRefreshRateButtons(lock120);
                Toast.makeText(this,
                        ok ? (lock120 ? "已切換為全域強制 120Hz" : "已恢復原廠 LTPO 動態省電") : "切換失敗",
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
        Toast.makeText(this, "正在擷取最近 500 行日誌與系統狀態...", Toast.LENGTH_SHORT).show();
        mExecutor.execute(() -> {
            IntegrityHelper.OpResult res = RescueHelper.exportDebugLog();
            mMainHandler.post(() -> Toast.makeText(this, res.message, Toast.LENGTH_LONG).show());
        });
    }
}
