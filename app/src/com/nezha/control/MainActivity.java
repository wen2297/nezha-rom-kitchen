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
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * NezhaControl - Exclusive Privileged Control Center for Xiaomi 17 Ultra (nezha) Plan B ROM.
 */
public class MainActivity extends Activity {

    private static final String[] AD_PACKAGES = {
            "com.miui.systemAdSolution",
            "com.miui.analytics",
            "com.miui.msa.global",
            "com.miui.daemon"
    };

    private static final String[] ANIM_LABELS = {"0x", "0.5x", "0.75x", "1.0x"};
    private static final String[] ANIM_VALUES = {"0.0", "0.5", "0.75", "1.0"};

    private static final String[] SS_MODE_LABELS = {"關閉", "全域", "白名單", "黑名單"};

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private boolean mSyncingUi = false;

    private TextView mRootBadgeTv;
    private Switch mSwDowngrade, mSwDisableSig, mSwSigMismatch;
    private final Button[] mSsModeButtons = new Button[4];
    private Button mManageSsAppsBtn;
    private Switch mSwLock120Hz, mSwHzOverlay, mSwForceMultiWin;
    private final Button[] mAnimButtons = new Button[4];
    private Switch mSwPhantom, mSwBlockAds, mSwClockSec, mSwDisableCaptive, mSwBlockOta;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int p = UiKit.dp(this, 16);
        content.setPadding(p, p, p, p);

        content.addView(buildHeaderCard());
        content.addView(buildCorePatchCard());
        content.addView(buildScreenshotCard());
        content.addView(buildDisplayCard());
        content.addView(buildHyperOsCard());
        content.addView(buildToolsCard());

        scroll.addView(content);
        root.addView(scroll);
        setContentView(root);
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

    // =========================================================================
    // Section 0: Hero Header
    // =========================================================================
    private LinearLayout buildHeaderCard() {
        LinearLayout card = UiKit.makeCard(this);

        TextView title = new TextView(this);
        title.setText(getString(R.string.app_name));
        title.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        title.setTextSize(22f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);

        TextView sub = new TextView(this);
        String romEd = PrivilegedHelper.getProp("ro.nezha.rom.edition", "PlanB-CustomStock");
        String slot = PrivilegedHelper.getProp("ro.boot.slot_suffix", "");
        String slotTxt = slot.isEmpty() ? "" : (" · Slot " + slot.replace("_", "").toUpperCase());
        sub.setText(Build.MODEL + " (" + Build.DEVICE + ")" + slotTxt + " · " + romEd + "\n" + Build.VERSION.INCREMENTAL);
        sub.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        sub.setTextSize(12f);
        sub.setPadding(0, UiKit.dp(this, 4), 0, UiKit.dp(this, 8));
        card.addView(sub);

        mRootBadgeTv = new TextView(this);
        mRootBadgeTv.setText("正在檢查特權與 KernelSU 狀態...");
        mRootBadgeTv.setTextColor(UiKit.COLOR_CYAN);
        mRootBadgeTv.setTextSize(12f);
        card.addView(mRootBadgeTv);

        return card;
    }

    // =========================================================================
    // Section 1: 核心破解 (3 switches + one-click disable all)
    // =========================================================================
    private LinearLayout buildCorePatchCard() {
        LinearLayout card = UiKit.makeCard(this);
        card.addView(UiKit.makeSectionHeader(this, getString(R.string.section_core_patch)));

        mSwDowngrade = UiKit.addSwitchRow(
                this, card,
                "允許降級安裝 (Allow Downgrade)",
                "略過 PackageManagerService checkDowngrade 版本檢查",
                false
        );
        mSwDowngrade.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) setNezhaPropAsync(NezhaProps.PROP_ALLOW_DOWNGRADE, checked ? "1" : "0", "允許降級安裝");
        });

        card.addView(UiKit.makeDivider(this));

        mSwDisableSig = UiKit.addSwitchRow(
                this, card,
                "停用 APK 簽名驗證 (Disable Signature Verify)",
                "允許安裝未簽章或修改過內容的 APK（跳過完整雜湊校驗）",
                false
        );
        mSwDisableSig.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) setNezhaPropAsync(NezhaProps.PROP_DISABLE_SIG_VERIFY, checked ? "1" : "0", "停用簽名驗證");
        });

        card.addView(UiKit.makeDivider(this));

        mSwSigMismatch = UiKit.addSwitchRow(
                this, card,
                "允許不同簽名覆蓋 (Allow Signature Mismatch)",
                "跳過 compareSignatures 與 SigningDetails 憑證比對",
                false
        );
        mSwSigMismatch.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) setNezhaPropAsync(NezhaProps.PROP_ALLOW_SIG_MISMATCH, checked ? "1" : "0", "允許不同簽名覆蓋");
        });

        Button disableAllBtn = UiKit.makePillButton(this, "一鍵全部關閉核心破解", UiKit.COLOR_RED, Color.WHITE);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        btnLp.topMargin = UiKit.dp(this, 12);
        disableAllBtn.setLayoutParams(btnLp);
        disableAllBtn.setOnClickListener(v -> disableAllCorePatchesAsync());
        card.addView(disableAllBtn);

        return card;
    }

    // =========================================================================
    // Section 2: 允許任何視窗截圖 (4 modes + App List Manager)
    // =========================================================================
    private LinearLayout buildScreenshotCard() {
        LinearLayout card = UiKit.makeCard(this);
        card.addView(UiKit.makeSectionHeader(this, getString(R.string.section_screenshot)));

        TextView desc = new TextView(this);
        desc.setText("無鎖讀取 persist.sys.nezha.screenshot_mode，不影響金融 App 以外的系統效能。");
        desc.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        desc.setTextSize(12f);
        desc.setPadding(0, 0, 0, UiKit.dp(this, 10));
        card.addView(desc);

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 4; i++) {
            final int modeIdx = i;
            Button btn = UiKit.makePillButton(this, SS_MODE_LABELS[i], UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_SECONDARY);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 3) lp.rightMargin = UiKit.dp(this, 6);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> setScreenshotModeAsync(modeIdx));
            mSsModeButtons[i] = btn;
            modeRow.addView(btn);
        }
        card.addView(modeRow);

        mManageSsAppsBtn = UiKit.makePillButton(this, "管理白名單 / 黑名單 App 清單", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_CYAN);
        LinearLayout.LayoutParams manageLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        manageLp.topMargin = UiKit.dp(this, 10);
        mManageSsAppsBtn.setLayoutParams(manageLp);
        mManageSsAppsBtn.setOnClickListener(v -> startActivity(new Intent(this, AppListActivity.class)));
        card.addView(mManageSsAppsBtn);

        return card;
    }

    // =========================================================================
    // Section 3: 顯示與流暢度
    // =========================================================================
    private LinearLayout buildDisplayCard() {
        LinearLayout card = UiKit.makeCard(this);
        card.addView(UiKit.makeSectionHeader(this, getString(R.string.section_display)));

        mSwLock120Hz = UiKit.addSwitchRow(
                this, card,
                "全域鎖定 120Hz 更新率",
                "開啟鎖定全場景 120Hz；關閉立即恢復 LTPO 1-120Hz 動態省電",
                false
        );
        mSwLock120Hz.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) applyLock120HzAsync(checked);
        });

        card.addView(UiKit.makeDivider(this));

        mSwHzOverlay = UiKit.addSwitchRow(
                this, card,
                "即時更新率 Hz 浮動疊層",
                "顯示即時面板更新率 (Hz) 與實測幀率 (FPS)，可自由拖曳位置",
                RefreshRateOverlayService.isRunning()
        );
        mSwHzOverlay.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleRefreshRateOverlay(checked);
        });

        card.addView(UiKit.makeDivider(this));

        mSwForceMultiWin = UiKit.addSwitchRow(
                this, card,
                "強制全 App 分割畫面與小窗",
                "啟用 force_resizable_activities、freeform 與 HyperOS 多視窗支援",
                false
        );
        mSwForceMultiWin.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) applyMultiWindowAsync(checked);
        });

        card.addView(UiKit.makeDivider(this));

        TextView animTitle = new TextView(this);
        animTitle.setText("系統動畫速度倍率");
        animTitle.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        animTitle.setTextSize(15f);
        animTitle.setTypeface(Typeface.DEFAULT_BOLD);
        animTitle.setPadding(0, UiKit.dp(this, 4), 0, UiKit.dp(this, 8));
        card.addView(animTitle);

        LinearLayout animRow = new LinearLayout(this);
        animRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < ANIM_LABELS.length; i++) {
            final int idx = i;
            Button btn = UiKit.makePillButton(this, ANIM_LABELS[i], UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_SECONDARY);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < ANIM_LABELS.length - 1) lp.rightMargin = UiKit.dp(this, 6);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(v -> applyAnimationScaleAsync(idx));
            mAnimButtons[i] = btn;
            animRow.addView(btn);
        }
        card.addView(animRow);

        return card;
    }

    // =========================================================================
    // Section 4: HyperOS 增強
    // =========================================================================
    private LinearLayout buildHyperOsCard() {
        LinearLayout card = UiKit.makeCard(this);
        card.addView(UiKit.makeSectionHeader(this, getString(R.string.section_hyperos)));

        mSwPhantom = UiKit.addSwitchRow(
                this, card,
                "解除幽靈進程 32 個上限",
                "設定 max_phantom_processes=2147483647 並關閉系統監視（防止 Termux / 背景子程序被殺）",
                false
        );
        mSwPhantom.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) applyPhantomProcessUnlockAsync(checked);
        });

        card.addView(UiKit.makeDivider(this));

        mSwBlockAds = UiKit.addSwitchRow(
                this, card,
                "關閉系統廣告推薦與遙測回傳",
                "停用 MSA / Analytics / 個人化廣告推薦與系統日誌上傳",
                false
        );
        mSwBlockAds.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) applyBlockAdsAsync(checked);
        });

        card.addView(UiKit.makeDivider(this));

        mSwClockSec = UiKit.addSwitchRow(
                this, card,
                "狀態列時鐘顯示秒數",
                "於狀態列時間精確顯示至秒 (clock_seconds)",
                false
        );
        mSwClockSec.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) applyClockSecondsAsync(checked);
        });

        card.addView(UiKit.makeDivider(this));

        mSwDisableCaptive = UiKit.addSwitchRow(
                this, card,
                "停用 Captive Portal 去除 Wi-Fi 驚嘆號",
                "關閉網路連線驗證探測，消除 Wi-Fi / 行動網路打叉與驚嘆號",
                false
        );
        mSwDisableCaptive.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) applyCaptivePortalAsync(checked);
        });

        card.addView(UiKit.makeDivider(this));

        mSwBlockOta = UiKit.addSwitchRow(
                this, card,
                "停用官方系統更新推送 (防誤點 OTA)",
                "停用 com.android.updater 避免誤裝官方 OTA 覆蓋官改補丁；升級請透過本工具包免三清線刷",
                false
        );
        mSwBlockOta.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) applyBlockOtaAsync(checked);
        });

        return card;
    }

    // =========================================================================
    // Section 5: 系統管理與進階工具
    // =========================================================================
    private LinearLayout buildToolsCard() {
        LinearLayout card = UiKit.makeCard(this);
        card.addView(UiKit.makeSectionHeader(this, getString(R.string.section_tools)));

        Button debloatBtn = UiKit.makePillButton(this, "系統精簡停用 / 還原管理頁 →", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_TEXT_PRIMARY);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp1.bottomMargin = UiKit.dp(this, 8);
        debloatBtn.setLayoutParams(lp1);
        debloatBtn.setOnClickListener(v -> startActivity(new Intent(this, DebloatManagerActivity.class)));
        card.addView(debloatBtn);

        LinearLayout ksuRow = new LinearLayout(this);
        ksuRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams ksuRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        ksuRowLp.bottomMargin = UiKit.dp(this, 10);
        ksuRow.setLayoutParams(ksuRowLp);

        Button ksuStatusBtn = UiKit.makePillButton(this, "KSU 模組狀態檢視", UiKit.COLOR_BLUE, Color.WHITE);
        LinearLayout.LayoutParams k1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        k1.rightMargin = UiKit.dp(this, 8);
        ksuStatusBtn.setLayoutParams(k1);
        ksuStatusBtn.setOnClickListener(v -> startActivity(new Intent(this, KsuModulesActivity.class)));
        ksuRow.addView(ksuStatusBtn);

        Button ksuOpenBtn = UiKit.makePillButton(this, "快速開啟 KSU 管理器", UiKit.COLOR_GREEN, Color.WHITE);
        ksuOpenBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ksuOpenBtn.setOnClickListener(v -> KsuModulesActivity.launchKsuManager(this));
        ksuRow.addView(ksuOpenBtn);

        card.addView(ksuRow);

        Button powerMenuBtn = UiKit.makePillButton(this, "進階電源選單（重啟 / Fastboot / Recovery / SystemUI）", UiKit.COLOR_AMBER, Color.parseColor("#0E1117"));
        powerMenuBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        powerMenuBtn.setOnClickListener(v -> showAdvancedPowerDialog());
        card.addView(powerMenuBtn);

        return card;
    }

    // =========================================================================
    // State Refresh & Action Implementations
    // =========================================================================
    private void refreshAllStatesAsync() {
        mExecutor.execute(() -> {
            boolean hasRoot = PrivilegedHelper.isRootAvailable();
            boolean downgrade = PrivilegedHelper.getPropBool(NezhaProps.PROP_ALLOW_DOWNGRADE, false);
            boolean disableSig = PrivilegedHelper.getPropBool(NezhaProps.PROP_DISABLE_SIG_VERIFY, false);
            boolean sigMismatch = PrivilegedHelper.getPropBool(NezhaProps.PROP_ALLOW_SIG_MISMATCH, false);
            int ssMode = PrivilegedHelper.getPropInt(NezhaProps.PROP_SCREENSHOT_MODE, NezhaProps.SCREENSHOT_OFF);
            Set<String> ssList = NezhaProps.readScreenshotPackageList();

            boolean lock120 = PrivilegedHelper.getPropBool(NezhaProps.PROP_LOCK_120HZ, false)
                    || "120".equals(PrivilegedHelper.getSetting(this, "system", "min_refresh_rate", "1"))
                    || "120.0".equals(PrivilegedHelper.getSetting(this, "system", "min_refresh_rate", "1"));
            boolean multiWin = "1".equals(PrivilegedHelper.getSetting(this, "global", "force_resizable_activities", "0"));
            String animScale = PrivilegedHelper.getSetting(this, "global", "window_animation_scale", "1.0");
            boolean phantom = PrivilegedHelper.getPropBool(NezhaProps.PROP_PHANTOM_UNLOCK, false)
                    || "false".equals(PrivilegedHelper.getSetting(this, "global", "settings_enable_monitor_phantom_procs", "true"));
            boolean blockAds = PrivilegedHelper.getPropBool(NezhaProps.PROP_BLOCK_ADS, false);
            boolean clockSec = "1".equals(PrivilegedHelper.getSetting(this, "secure", "clock_seconds", "0"));
            boolean disableCaptive = "0".equals(PrivilegedHelper.getSetting(this, "global", "captive_portal_mode", "1"));
            boolean blockOta = PrivilegedHelper.getPropBool(NezhaProps.PROP_BLOCK_OTA, false);

            mMainHandler.post(() -> {
                mSyncingUi = true;
                mRootBadgeTv.setText(hasRoot
                        ? "● KernelSU Root 就緒 · 特權系統模式"
                        : "○ 未取得 KernelSU Root（部分系統屬性寫入需於 KSU 管理器授權本 App）");
                mRootBadgeTv.setTextColor(hasRoot ? UiKit.COLOR_GREEN : UiKit.COLOR_AMBER);

                mSwDowngrade.setChecked(downgrade);
                mSwDisableSig.setChecked(disableSig);
                mSwSigMismatch.setChecked(sigMismatch);

                updateScreenshotModeButtons(ssMode);
                mManageSsAppsBtn.setText("管理白名單 / 黑名單 App 清單（目前 " + ssList.size() + " 個 App）");

                mSwLock120Hz.setChecked(lock120);
                mSwHzOverlay.setChecked(RefreshRateOverlayService.isRunning());
                mSwForceMultiWin.setChecked(multiWin);
                updateAnimButtons(animScale);

                mSwPhantom.setChecked(phantom);
                mSwBlockAds.setChecked(blockAds);
                mSwClockSec.setChecked(clockSec);
                mSwDisableCaptive.setChecked(disableCaptive);
                mSwBlockOta.setChecked(blockOta);
                mSyncingUi = false;
            });
        });
    }

    private void setNezhaPropAsync(String key, String value, String label) {
        mExecutor.execute(() -> {
            boolean ok = PrivilegedHelper.setProp(key, value);
            mMainHandler.post(() -> Toast.makeText(
                    this,
                    ok ? (label + ("1".equals(value) ? "：已開啟（即時生效）" : "：已關閉"))
                       : "設定失敗：請先授權 KernelSU Root 權限",
                    Toast.LENGTH_SHORT
            ).show());
        });
    }

    private void disableAllCorePatchesAsync() {
        mExecutor.execute(() -> {
            String cmd = "setprop " + NezhaProps.PROP_ALLOW_DOWNGRADE + " 0\n"
                    + "setprop " + NezhaProps.PROP_DISABLE_SIG_VERIFY + " 0\n"
                    + "setprop " + NezhaProps.PROP_ALLOW_SIG_MISMATCH + " 0\n";
            boolean ok = PrivilegedHelper.execRoot(cmd).ok;
            mMainHandler.post(() -> {
                if (ok) {
                    mSyncingUi = true;
                    mSwDowngrade.setChecked(false);
                    mSwDisableSig.setChecked(false);
                    mSwSigMismatch.setChecked(false);
                    mSyncingUi = false;
                    Toast.makeText(this, "已一鍵關閉全部 3 項核心破解開關", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "操作失敗，請確認 Root 權限", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void setScreenshotModeAsync(int mode) {
        updateScreenshotModeButtons(mode);
        mExecutor.execute(() -> {
            boolean ok = PrivilegedHelper.setProp(NezhaProps.PROP_SCREENSHOT_MODE, String.valueOf(mode));
            mMainHandler.post(() -> Toast.makeText(
                    this,
                    ok ? ("視窗截圖解除模式：" + SS_MODE_LABELS[mode] + "（無需重啟）")
                       : "切換模式失敗，請確認 Root 權限",
                    Toast.LENGTH_SHORT
            ).show());
        });
    }

    private void updateScreenshotModeButtons(int activeMode) {
        for (int i = 0; i < mSsModeButtons.length; i++) {
            boolean active = (i == activeMode);
            mSsModeButtons[i].setBackground(UiKit.roundedRect(
                    this, active ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0
            ));
            mSsModeButtons[i].setTextColor(active ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
        }
    }

    private void applyLock120HzAsync(boolean lock) {
        mExecutor.execute(() -> {
            if (lock) {
                PrivilegedHelper.putSetting(this, "system", "min_refresh_rate", "120.0");
                PrivilegedHelper.putSetting(this, "system", "peak_refresh_rate", "120.0");
                PrivilegedHelper.putSetting(this, "secure", "user_refresh_rate", "120");
                PrivilegedHelper.putSetting(this, "secure", "miui_refresh_rate", "120");
                PrivilegedHelper.setProp(NezhaProps.PROP_LOCK_120HZ, "1");
            } else {
                // Restore LTPO 1-120Hz dynamic adaptive refresh rate
                PrivilegedHelper.putSetting(this, "system", "min_refresh_rate", "1.0");
                PrivilegedHelper.putSetting(this, "system", "peak_refresh_rate", "120.0");
                PrivilegedHelper.deleteSetting("secure", "user_refresh_rate");
                PrivilegedHelper.putSetting(this, "secure", "miui_refresh_rate", "120");
                PrivilegedHelper.setProp(NezhaProps.PROP_LOCK_120HZ, "0");
            }
            mMainHandler.post(() -> Toast.makeText(
                    this,
                    lock ? "已開啟全域鎖定 120Hz" : "已恢復 LTPO 1-120Hz 動態更新率",
                    Toast.LENGTH_SHORT
            ).show());
        });
    }

    private void toggleRefreshRateOverlay(boolean enable) {
        if (!enable) {
            stopService(new Intent(this, RefreshRateOverlayService.class));
            Toast.makeText(this, "已關閉即時更新率疊層", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            // Attempt privileged auto-grant first; fall back to Settings prompt
            mExecutor.execute(() -> {
                PrivilegedHelper.execRoot("appops set " + getPackageName() + " SYSTEM_ALERT_WINDOW allow");
                mMainHandler.post(() -> {
                    if (Settings.canDrawOverlays(this)) {
                        startForegroundService(new Intent(this, RefreshRateOverlayService.class));
                        Toast.makeText(this, "已開啟即時更新率 Hz 疊層", Toast.LENGTH_SHORT).show();
                    } else {
                        mSyncingUi = true;
                        mSwHzOverlay.setChecked(false);
                        mSyncingUi = false;
                        Toast.makeText(this, "請先允許「顯示在其他應用程式上層」權限", Toast.LENGTH_LONG).show();
                        Intent intent = new Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())
                        );
                        startActivity(intent);
                    }
                });
            });
            return;
        }
        startForegroundService(new Intent(this, RefreshRateOverlayService.class));
        Toast.makeText(this, "已開啟即時更新率 Hz 疊層", Toast.LENGTH_SHORT).show();
    }

    private void applyMultiWindowAsync(boolean enable) {
        String v = enable ? "1" : "0";
        mExecutor.execute(() -> {
            PrivilegedHelper.putSetting(this, "global", "force_resizable_activities", v);
            PrivilegedHelper.putSetting(this, "global", "enable_freeform_support", v);
            PrivilegedHelper.putSetting(this, "global", "enable_non_resizable_multi_window", v);
            PrivilegedHelper.putSetting(this, "system", "miui_multi_window_switch", v);
            mMainHandler.post(() -> Toast.makeText(
                    this,
                    enable ? "已強制啟用全 App 分割畫面與自由小窗" : "已恢復預設多視窗限制",
                    Toast.LENGTH_SHORT
            ).show());
        });
    }

    private void applyAnimationScaleAsync(int idx) {
        String scale = ANIM_VALUES[idx];
        updateAnimButtons(scale);
        mExecutor.execute(() -> {
            PrivilegedHelper.putSetting(this, "global", "window_animation_scale", scale);
            PrivilegedHelper.putSetting(this, "global", "transition_animation_scale", scale);
            PrivilegedHelper.putSetting(this, "global", "animator_duration_scale", scale);
            mMainHandler.post(() -> Toast.makeText(
                    this, "動畫速度已切換為 " + ANIM_LABELS[idx], Toast.LENGTH_SHORT
            ).show());
        });
    }

    private void updateAnimButtons(String currentScale) {
        float cur = 1.0f;
        try {
            cur = Float.parseFloat(currentScale);
        } catch (Throwable ignored) {
        }
        for (int i = 0; i < ANIM_VALUES.length; i++) {
            float target = Float.parseFloat(ANIM_VALUES[i]);
            boolean active = Math.abs(cur - target) < 0.05f;
            mAnimButtons[i].setBackground(UiKit.roundedRect(
                    this, active ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0
            ));
            mAnimButtons[i].setTextColor(active ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
        }
    }

    private void applyPhantomProcessUnlockAsync(boolean unlock) {
        mExecutor.execute(() -> {
            String cmd;
            if (unlock) {
                cmd = "device_config set_sync_disabled_for_tests persistent\n"
                        + "device_config put activity_manager max_phantom_processes 2147483647\n"
                        + "settings put global settings_enable_monitor_phantom_procs false\n"
                        + "setprop " + NezhaProps.PROP_PHANTOM_UNLOCK + " 1\n";
            } else {
                cmd = "device_config set_sync_disabled_for_tests none\n"
                        + "device_config put activity_manager max_phantom_processes 32\n"
                        + "settings put global settings_enable_monitor_phantom_procs true\n"
                        + "setprop " + NezhaProps.PROP_PHANTOM_UNLOCK + " 0\n";
            }
            boolean ok = PrivilegedHelper.execRoot(cmd).ok;
            mMainHandler.post(() -> Toast.makeText(
                    this,
                    ok ? (unlock ? "已解除幽靈進程 32 個上限" : "已恢復預設幽靈進程限制")
                       : "設定失敗，請確認 Root 權限",
                    Toast.LENGTH_SHORT
            ).show());
        });
    }

    private void applyBlockAdsAsync(boolean block) {
        mExecutor.execute(() -> {
            StringBuilder cmd = new StringBuilder();
            if (block) {
                cmd.append("settings put global personalized_ad_enabled 0\n");
                cmd.append("settings put secure miui_rec_enable 0\n");
                cmd.append("settings put secure upload_log_pref 0\n");
                cmd.append("settings put global ad_aaid ''\n");
                for (String pkg : AD_PACKAGES) {
                    cmd.append("pm disable-user --user 0 ").append(pkg).append(" 2>/dev/null || true\n");
                }
                cmd.append("setprop ").append(NezhaProps.PROP_BLOCK_ADS).append(" 1\n");
            } else {
                cmd.append("settings put global personalized_ad_enabled 1\n");
                cmd.append("settings put secure miui_rec_enable 1\n");
                for (String pkg : AD_PACKAGES) {
                    cmd.append("pm enable ").append(pkg).append(" 2>/dev/null || true\n");
                }
                cmd.append("setprop ").append(NezhaProps.PROP_BLOCK_ADS).append(" 0\n");
            }
            boolean ok = PrivilegedHelper.execRoot(cmd.toString()).ok;
            mMainHandler.post(() -> Toast.makeText(
                    this,
                    ok ? (block ? "已關閉系統廣告推薦與遙測回傳" : "已還原系統廣告推薦元件")
                       : "設定失敗，請確認 Root 權限",
                    Toast.LENGTH_SHORT
            ).show());
        });
    }

    private void applyClockSecondsAsync(boolean show) {
        mExecutor.execute(() -> {
            PrivilegedHelper.putSetting(this, "secure", "clock_seconds", show ? "1" : "0");
            mMainHandler.post(() -> Toast.makeText(
                    this,
                    show ? "已開啟狀態列時鐘秒數顯示" : "已關閉狀態列時鐘秒數顯示",
                    Toast.LENGTH_SHORT
            ).show());
        });
    }

    private void applyCaptivePortalAsync(boolean disable) {
        mExecutor.execute(() -> {
            if (disable) {
                PrivilegedHelper.putSetting(this, "global", "captive_portal_mode", "0");
                PrivilegedHelper.putSetting(this, "global", "captive_portal_detection_enabled", "0");
            } else {
                PrivilegedHelper.putSetting(this, "global", "captive_portal_mode", "1");
                PrivilegedHelper.putSetting(this, "global", "captive_portal_detection_enabled", "1");
            }
            mMainHandler.post(() -> Toast.makeText(
                    this,
                    disable ? "已停用 Captive Portal（Wi-Fi 驚嘆號已移除）" : "已恢復預設 Captive Portal 偵測",
                    Toast.LENGTH_SHORT
            ).show());
        });
    }

    private void applyBlockOtaAsync(boolean block) {
        mExecutor.execute(() -> {
            String cmd = block
                    ? ("pm disable-user --user 0 com.android.updater 2>/dev/null || true\n"
                       + "setprop " + NezhaProps.PROP_BLOCK_OTA + " 1\n")
                    : ("pm enable com.android.updater 2>/dev/null || true\n"
                       + "setprop " + NezhaProps.PROP_BLOCK_OTA + " 0\n");
            boolean ok = PrivilegedHelper.execRoot(cmd).ok;
            mMainHandler.post(() -> Toast.makeText(
                    this,
                    ok ? (block ? "已停用官方 OTA 更新推送（防誤觸覆蓋）" : "已恢復官方系統更新器")
                       : "設定失敗，請確認 Root 權限",
                    Toast.LENGTH_SHORT
            ).show());
        });
    }

    // =========================================================================
    // Advanced Power Menu
    // =========================================================================
    private void showAdvancedPowerDialog() {
        final String[] options = {
                "重啟系統 (Reboot)",
                "重啟至 Fastboot 模式 (Bootloader)",
                "重啟至 Recovery 模式",
                "重啟 SystemUI（介面快速重載）"
        };
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("進階電源選單")
                .setItems(options, (dialog, which) -> confirmAndRunPowerAction(options[which], which))
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmAndRunPowerAction(String label, int actionIdx) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("確認執行")
                .setMessage("確定要執行「" + label + "」嗎？")
                .setPositiveButton("確定", (d, w) -> mExecutor.execute(() -> {
                    switch (actionIdx) {
                        case 0:
                            PrivilegedHelper.execRoot("svc power reboot || reboot");
                            break;
                        case 1:
                            PrivilegedHelper.execRoot("svc power reboot bootloader || reboot bootloader");
                            break;
                        case 2:
                            PrivilegedHelper.execRoot("svc power reboot recovery || reboot recovery");
                            break;
                        case 3:
                            PrivilegedHelper.execRoot("pkill -f com.android.systemui");
                            break;
                        default:
                            break;
                    }
                }))
                .setNegativeButton("取消", null)
                .show();
    }
}
