package com.nezha.control;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.BatteryManager;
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

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * NezhaControl v2.8.0 - Unified OLED Obsidian Eclipse Control Center for Xiaomi 17 Ultra (nezha).
 *
 * 4-Tab Layout:
 *   - Tab 1 (總覽): Live 2-col dashboard, Taiwan Profile, Battery & Smoothness/Scene controls
 *   - Tab 2 (顯示硬體): Refresh rate & blur, Display panel (HBM/CABC/DC), Focus ring, Touch, Face strength, Animation
 *   - Tab 3 (應用偽裝): App rules, Quick shortcuts, Spoof & Keybox, Installer & Freeform hooks, Private DNS
 *   - Tab 4 (系統救援): Network/qdisc/IO/ZRAM, ART, KSU & boot scripts, Backup, Hidden settings, Rescue & Safe mode
 */
public class MainActivity extends Activity {

    private static final String[] TAB_LABELS = { "首頁", "調度", "應用", "系統" };
    private static final int[] TAB_ICONS = {
            R.drawable.ic_nav_home,
            R.drawable.ic_nav_tune,
            R.drawable.ic_nav_apps,
            R.drawable.ic_nav_system
    };
    private static final String[] CHARGE_LIMIT_LABELS = { "關閉", "80%", "85%", "90%" };
    private static final int[] CHARGE_LIMIT_VALUES = { 0, 80, 85, 90 };
    private static final String[] QDISC_LABELS = { "CAKE（4G 防爆 Ping）", "FQ（吞吐優先）" };
    private static final String[] QDISC_VALUES = { "cake", "fq" };

    // Single Source of Truth shared with TileManagerActivity
    public static final Class<?>[] QS_TILE_CLASSES = {
            com.nezha.control.tiles.PhotosDualModeTileService.class,
            com.nezha.control.tiles.FastAutoBrightnessTileService.class,
            com.nezha.control.tiles.SmoothGamingTileService.class,
            com.nezha.control.tiles.SpeakerProfileTileService.class,
            com.nezha.control.tiles.RefreshRateTileService.class,
            com.nezha.control.tiles.SmartPowerTileService.class,
            com.nezha.control.tiles.NetworkGamingTileService.class,
            com.nezha.control.tiles.ArtOptTileService.class,
            com.nezha.control.tiles.SmartSceneTileService.class,
            RefreshModeTileService.class,
            PrivateDnsTileService.class,
            ScreenshotBypassTileService.class,
            TileScreenshotService.class,
            TileBypassChargeService.class,
            TilePerfOverlayService.class,
            com.nezha.control.tiles.CaffeineTileService.class
    };
    public static final String[] QS_TILE_LABELS = {
            "相簿雙模式", "快速自動亮度", "絲滑遊戲調度", "喇叭音效", "高刷新率解鎖",
            "後台溫和保活", "4G 遊戲網路", "ART 效能整理", "智慧場景", "LTPO / 120Hz",
            "私人 DNS", "臨時截圖", "截圖解除", "旁路供電", "效能疊層",
            "咖啡因常亮"
    };
    public static final int[] QS_TILE_ICONS = {
            R.drawable.ic_tile_photos, R.drawable.ic_tile_brightness, R.drawable.ic_tile_smooth_gaming,
            R.drawable.ic_tile_speaker, R.drawable.ic_tile_refresh_lock, R.drawable.ic_tile_smart_power,
            R.drawable.ic_tile_network, R.drawable.ic_tile_art, R.drawable.ic_tile_scene,
            R.drawable.ic_tile_refresh, R.drawable.ic_tile_private_dns, R.drawable.ic_tile_screenshot_bypass,
            R.drawable.ic_tile_screenshot, R.drawable.ic_tile_bypass_charge, R.drawable.ic_tile_perf_overlay,
            R.drawable.ic_tile_caffeine
    };

    private static final String PROP_SKIP_COUNTDOWN = NezhaProps.PROP_SKIP_COUNTDOWN;
    private static final String PROP_RO_CTRL_VERSION_CODE = NezhaProps.PROP_RO_CTRL_VERSION_CODE;

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean mDestroyed = false;

    private boolean mSyncingUi = false;
    private boolean mRootGranted = false;

    private final LinearLayout[] mTabButtons = new LinearLayout[4];
    private final android.widget.ImageView[] mTabIcons = new android.widget.ImageView[4];
    private final TextView[] mTabLabelTvs = new TextView[4];
    private final ScrollView[] mTabPages = new ScrollView[4];

    // Header & banners
    private TextView mRootPillTv;
    private TextView mSafeModePillTv;
    private LinearLayout mReadOnlyBanner;
    private LinearLayout mPkgCacheBanner;
    private TextView mPkgCacheMsgTv;

    // Tab 1: Home (Hero Eclipse Ring + 2x2 Quick Toggles + TW Profile + Navigation Rows)
    private EclipseStatusRingView mHeroRing;
    private TextView mHeroMetricsTv;
    private UiTheme.QuickToggleTile mQtSmartScene;
    private UiTheme.QuickToggleTile mQtAospSmooth;
    private UiTheme.QuickToggleTile mQtBypass;
    private UiTheme.QuickToggleTile mQtGamingNet;

    // Tab 2: Tuning (Scene, Smart Charge, Smoothness, Display, Hardware, Audio & Anim)
    private Switch mSwBypassCharge;
    private UiTheme.SegmentedGroup mSegChargeLimit;
    private Switch mSwAlarmCharge;
    private Switch mSwTempAlert;
    private Switch mSwUclampSmooth;
    private Switch mSwUnlockFpsThrottle;
    private Switch mSwRelaxBgKill;
    private Switch mSwSceneAuto;
    private Switch mSwSmartScene;
    private Switch mSwSmartSceneThermal;
    private Switch mSwVideoRotate;
    private Switch mSwGameBrightLock;
    private Switch mSwGameBypassLink;
    private TextView mSmartSceneStatusTv;
    private Switch mSwJoyose;
    private UiTheme.SegmentedGroup mSegHz;
    private TextView mDispStatusTv;
    private Switch mSwForceHighBlur;
    private Switch mSwFastAutoBrightness;
    private Switch mSwAospSmooth;
    private Switch mSwAospSmoothLtpo;
    private Switch mSwAospTouchFeel;
    private Switch mSwAospDirectLaunch;
    private Switch mSwAospMemIo;
    private Switch mSwCameraLab;
    private Switch mSwCameraMute;
    private Switch mSwNightEyeComfort;
    private UiTheme.SegmentedGroup mSegColorMode;
    private UiTheme.SegmentedGroup mSegNightTemp;
    private Switch mSwExtraDim;
    private UiTheme.SegmentedGroup mSegExtraDimLevel;
    private UiTheme.SegmentedGroup mSegSpeakerProfile;
    private Switch mSwBtDisableAbsVol;
    private Switch mSwHbm;
    private Switch mSwCabc;
    private Switch mSwHwDc;
    private UiTheme.SegmentedGroup mSegRing;
    private UiTheme.SegmentedGroup mSegTouchRate;
    private Switch mSwTouchWet;
    private UiTheme.SegmentedGroup mSegTouchEdge;
    private boolean mAnimExpanded = false;
    private Button mAnimCollapseBtn;
    private LinearLayout mAnimCollapseBody;

    // Tab 3: Apps, Spoofing, Installer/Freeform & DNS
    private Switch mSwAllowDowngrade;
    private Switch mSwAllowSigMismatch;
    private Switch mSwDisableSigVerify;
    private Switch mSwSkipInstallScan;
    private Switch mSwSkipCountdown;
    private Switch mSwForceMultiWin;
    private Switch mSwFreeformLimit;
    private EditText mDnsHostEt;

    // Tab 4: System, Kernel/Network/IO/ZRAM, KSU, Rescue, Diagnostics & Safe Mode
    private UiTheme.SegmentedGroup mSegCc;
    private Switch mSwCgnat;
    private UiTheme.SegmentedGroup mSegKeepalive;
    private UiTheme.SegmentedGroup mSegQdisc;
    private Switch mSwAdios;
    private UiTheme.SegmentedGroup mSegZram;
    private TextView mZramStatusTv;
    private TextView mBootScriptStatusTv;
    private TextView mDiagTv;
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
        mTabPages[1] = wrapInScroll(buildTab2DisplayHardware());
        mTabPages[2] = wrapInScroll(buildTab3AppsAndSpoof());
        mTabPages[3] = wrapInScroll(buildTab4SystemRescue());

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
        mDestroyed = true;
        SpeakerAudioHelper.releaseEqualizerQuietly();
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private ScrollView wrapInScroll(LinearLayout content) {
        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));
        int p = UiTheme.dp(this, 14);
        content.setPadding(p, p, p, UiTheme.dp(this, 20));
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

    private LinearLayout makeTwoColRow(View left, View right) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp2.leftMargin = UiTheme.dp(this, 8);
        left.setLayoutParams(lp1);
        right.setLayoutParams(lp2);
        row.addView(left);
        row.addView(right);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        rlp.topMargin = UiTheme.dp(this, 8);
        row.setLayoutParams(rlp);
        return row;
    }

    private Switch addAsyncPropSwitch(
            LinearLayout parent,
            String title,
            String subtitle,
            String propKey,
            boolean defaultChecked,
            String toastOnToggle
    ) {
        Switch sw = UiTheme.makeSwitchRow(this, parent, title, subtitle, defaultChecked);
        sw.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                boolean ok = PrivilegedHelper.setProp(propKey, checked ? "1" : "0");
                if (toastOnToggle != null || !ok) {
                    mMainHandler.post(() -> {
                        if (!isUiAlive()) return;
                        Toast.makeText(
                                this,
                                ok ? toastOnToggle : "寫入屬性失敗（請確認 Root 授權）",
                                Toast.LENGTH_SHORT
                        ).show();
                    });
                }
            });
        });
        return sw;
    }

    private LinearLayout buildTopHeader() {
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setBackgroundColor(UiTheme.COLOR_BG_CARD);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        int p = UiTheme.dp(this, 14);
        bar.setPadding(p, UiTheme.dp(this, 12), p, UiTheme.dp(this, 12));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("NezhaControl v2.8");
        title.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        title.setTextSize(19.5f);
        title.setLetterSpacing(0.01f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topRow.addView(title);

        Button refreshBtn = UiTheme.makePillButton(this, "↻ 重新整理", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        refreshBtn.setMinHeight(UiTheme.dp(this, 34));
        refreshBtn.setMinimumHeight(UiTheme.dp(this, 34));
        refreshBtn.setOnClickListener(v -> refreshAllStatesAsync());
        topRow.addView(refreshBtn);
        bar.addView(topRow);

        TextView sub = new TextView(this);
        sub.setText(Build.MODEL + " (" + Build.DEVICE + ") · Obsidian Eclipse 原生控制中心");
        sub.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        sub.setTextSize(11.5f);
        sub.setPadding(0, UiTheme.dp(this, 2), 0, UiTheme.dp(this, 8));
        bar.addView(sub);

        LinearLayout pillRow = new LinearLayout(this);
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        mRootPillTv = UiTheme.makePillBadge(this, "檢查 Root...", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY);
        mSafeModePillTv = UiTheme.makePillBadge(this, "正常模式", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY);

        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        mp.leftMargin = UiTheme.dp(this, 6);
        mSafeModePillTv.setLayoutParams(mp);

        pillRow.addView(mRootPillTv);
        pillRow.addView(mSafeModePillTv);
        bar.addView(pillRow);
        wrapper.addView(bar);

        View hairline = new View(this);
        hairline.setBackgroundColor(UiTheme.COLOR_BORDER);
        hairline.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, UiTheme.dp(this, 1))
        ));
        wrapper.addView(hairline);
        return wrapper;
    }

    private LinearLayout buildReadOnlyBanner() {
        mReadOnlyBanner = new LinearLayout(this);
        mReadOnlyBanner.setOrientation(LinearLayout.VERTICAL);
        mReadOnlyBanner.setBackgroundColor(UiTheme.COLOR_DANGER_BG);
        int p = UiTheme.dp(this, 12);
        mReadOnlyBanner.setPadding(p, UiTheme.dp(this, 8), p, UiTheme.dp(this, 8));
        mReadOnlyBanner.setVisibility(View.GONE);
        TextView tv = new TextView(this);
        tv.setText("尚未取得 KernelSU Root 授權：目前為唯讀預覽模式，請至 KernelSU 授權後按「重新整理」。");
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
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(UiTheme.COLOR_BG_SUNKEN);

        View topLine = new View(this);
        topLine.setBackgroundColor(UiTheme.COLOR_BORDER);
        topLine.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, UiTheme.dp(this, 1))
        ));
        outer.addView(topLine);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(UiTheme.dp(this, 8), UiTheme.dp(this, 8), UiTheme.dp(this, 8), UiTheme.dp(this, 10));

        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(UiTheme.dp(this, 4), UiTheme.dp(this, 6), UiTheme.dp(this, 4), UiTheme.dp(this, 6));
            item.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            android.widget.ImageView iv = new android.widget.ImageView(this);
            iv.setImageResource(TAB_ICONS[i]);
            iv.setLayoutParams(new LinearLayout.LayoutParams(UiTheme.dp(this, 22), UiTheme.dp(this, 22)));
            item.addView(iv);

            TextView tv = new TextView(this);
            tv.setText(TAB_LABELS[i]);
            tv.setTextSize(11f);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setPadding(0, UiTheme.dp(this, 3), 0, 0);
            item.addView(tv);

            item.setClickable(true);
            item.setFocusable(true);
            item.setOnClickListener(v -> selectTab(idx));
            mTabButtons[i] = item;
            mTabIcons[i] = iv;
            mTabLabelTvs[i] = tv;
            bar.addView(item);
        }
        outer.addView(bar);
        return outer;
    }

    private void selectTab(int index) {
        for (int i = 0; i < 4; i++) {
            boolean active = (i == index);
            mTabPages[i].setVisibility(active ? View.VISIBLE : View.GONE);
            int tint = active ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_TEXT_SECONDARY;
            mTabIcons[i].setColorFilter(tint);
            mTabLabelTvs[i].setTextColor(tint);
            mTabButtons[i].setBackground(UiTheme.roundedRect(
                    this, active ? UiTheme.COLOR_BG_ELEVATED : Color.TRANSPARENT, 12, 0
            ));
        }
    }

    private boolean requireRootOrWarn() {
        if (mRootGranted) return true;
        Toast.makeText(this, "目前為唯讀模式：請先在 KernelSU 授權 Root", Toast.LENGTH_SHORT).show();
        return false;
    }

    // =========================================================================
    // TAB 1: 首頁 (3 One-Tap Global Presets + Hero Ring + Quick Toggles + TW Profile + QS Tiles)
    // =========================================================================
    private LinearLayout buildTab1Overview() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // 0. Top One-Tap Global Preset Card
        LinearLayout presetCard = UiTheme.makeCard(this);
        presetCard.addView(UiTheme.makeSectionHeader(this, "一鍵情境模式"));
        TextView presetSub = new TextView(this);
        presetSub.setText("不用研究複雜參數，依當下需求點一顆就自動配好");
        presetSub.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        presetSub.setTextSize(12.5f);
        presetSub.setPadding(0, 0, 0, UiTheme.dp(this, 10));
        presetCard.addView(presetSub);

        Button btnEco = makeFullBtn("🌿 省電日常", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        btnEco.setTextSize(14f);
        btnEco.setPadding(UiTheme.dp(this, 14), UiTheme.dp(this, 12), UiTheme.dp(this, 14), UiTheme.dp(this, 12));
        ((LinearLayout.LayoutParams) btnEco.getLayoutParams()).topMargin = 0;
        btnEco.setOnClickListener(v -> applyQuickMode(QuickModeHelper.MODE_OVERVIEW_ECO));
        presetCard.addView(btnEco);

        Button btnSmooth = makeFullBtn("✨ 類原生順滑（推薦）", UiTheme.COLOR_ACCENT, Color.WHITE);
        btnSmooth.setTextSize(14f);
        btnSmooth.setPadding(UiTheme.dp(this, 14), UiTheme.dp(this, 12), UiTheme.dp(this, 14), UiTheme.dp(this, 12));
        btnSmooth.setOnClickListener(v -> applyQuickMode(QuickModeHelper.MODE_OVERVIEW_SMOOTH));
        presetCard.addView(btnSmooth);

        Button btnGameFull = makeFullBtn("🔥 遊戲滿血", UiTheme.COLOR_AMBER, Color.BLACK);
        btnGameFull.setTextSize(14f);
        btnGameFull.setPadding(UiTheme.dp(this, 14), UiTheme.dp(this, 12), UiTheme.dp(this, 14), UiTheme.dp(this, 12));
        btnGameFull.setOnClickListener(v -> applyQuickMode(QuickModeHelper.MODE_OVERVIEW_GAMING));
        presetCard.addView(btnGameFull);
        page.addView(presetCard);

        // 1. Hero Eclipse Status Ring
        LinearLayout heroWrap = new LinearLayout(this);
        heroWrap.setOrientation(LinearLayout.VERTICAL);
        heroWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        heroWrap.setPadding(0, UiTheme.dp(this, 6), 0, UiTheme.dp(this, 16));
        mHeroRing = new EclipseStatusRingView(this);
        heroWrap.addView(mHeroRing);

        mHeroMetricsTv = new TextView(this);
        mHeroMetricsTv.setText("--°C  |  LTPO  |  --%");
        mHeroMetricsTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        mHeroMetricsTv.setTextSize(13f);
        mHeroMetricsTv.setGravity(Gravity.CENTER);
        mHeroMetricsTv.setPadding(0, UiTheme.dp(this, 6), 0, 0);
        heroWrap.addView(mHeroMetricsTv);
        page.addView(heroWrap);

        // 2. Airy 2x2 Quick Toggle Grid
        mQtSmartScene = new UiTheme.QuickToggleTile(
                this, R.drawable.ic_tile_scene, "智慧場景", "已關閉", UiTheme.COLOR_ACCENT,
                v -> {
                    if (!requireRootOrWarn()) return;
                    final boolean next = !com.nezha.control.scene.SmartSceneConfig.isEngineEnabled();
                    mExecutor.execute(() -> {
                        com.nezha.control.scene.SmartSceneConfig.setEngineEnabled(getApplicationContext(), next);
                        mMainHandler.post(this::refreshAllStatesAsync);
                    });
                }
        );
        mQtAospSmooth = new UiTheme.QuickToggleTile(
                this, R.drawable.ic_tile_refresh_lock, "類原生順滑", "原廠模糊", UiTheme.COLOR_CYAN,
                v -> {
                    if (!requireRootOrWarn()) return;
                    final boolean next = !KernelTuningHelper.isAospSmoothEnabled();
                    mExecutor.execute(() -> {
                        OpResult r = KernelTuningHelper.setAospSmoothMode(next);
                        mMainHandler.post(() -> {
                            if (!isUiAlive()) return;
                            Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                            refreshAllStatesAsync();
                        });
                    });
                }
        );
        LinearLayout qRow1 = makeTwoColRow(mQtSmartScene.view, mQtAospSmooth.view);
        ((LinearLayout.LayoutParams) qRow1.getLayoutParams()).topMargin = 0;
        ((LinearLayout.LayoutParams) qRow1.getLayoutParams()).bottomMargin = UiTheme.dp(this, 2);
        page.addView(qRow1);

        mQtBypass = new UiTheme.QuickToggleTile(
                this, R.drawable.ic_tile_bypass_charge, "旁路供電", "正常充電", UiTheme.COLOR_AMBER,
                v -> {
                    if (!requireRootOrWarn()) return;
                    final boolean next = !"1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_BYPASS_CHARGE, "0"));
                    mExecutor.execute(() -> {
                        BatteryChargeHelper.setBypassCharging(next);
                        BatteryWatchdogService.syncServiceState(this);
                        mMainHandler.post(this::refreshAllStatesAsync);
                    });
                }
        );
        mQtGamingNet = new UiTheme.QuickToggleTile(
                this, R.drawable.ic_tile_network, "4G 遊戲網路", "省電佇列", UiTheme.COLOR_GREEN,
                v -> {
                    if (!requireRootOrWarn()) return;
                    final boolean next = !PrivilegedHelper.getPropBool(NezhaProps.PROP_GAMING_NET, true);
                    mExecutor.execute(() -> {
                        PrivilegedHelper.setProp(NezhaProps.PROP_GAMING_NET, next ? "1" : "0");
                        PrivilegedHelper.setProp(NezhaProps.PROP_NET_QDISC, next ? "cake" : "fq");
                        SuExecutor.execRoot(com.nezha.control.scene.SmartSceneConfig.buildQdiscApplySnippet(next ? "cake" : "fq"));
                        mMainHandler.post(this::refreshAllStatesAsync);
                    });
                }
        );
        LinearLayout qRow2 = makeTwoColRow(mQtBypass.view, mQtGamingNet.view);
        ((LinearLayout.LayoutParams) qRow2.getLayoutParams()).bottomMargin = UiTheme.dp(this, 14);
        page.addView(qRow2);

        // 3. Compact Taiwan One-Tap Profile Card
        LinearLayout twCard = UiTheme.makeCard(this);
        twCard.addView(UiTheme.makeSectionHeader(this, "台灣常用最佳化（TW Profile）"));
        Button btnTwKeep = UiTheme.makePillButton(this, "通訊／外送保活", UiTheme.COLOR_ACCENT, Color.WHITE);
        btnTwKeep.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            previewAndRunTwKeepAlive();
        });
        Button btnTwBank = UiTheme.makePillButton(this, "銀行／支付防護", UiTheme.COLOR_GREEN, Color.WHITE);
        btnTwBank.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            previewAndRunTwFinance();
        });
        twCard.addView(makeTwoColRow(btnTwKeep, btnTwBank));
        page.addView(twCard);

        // 4. Simplified QS Tile Pinning Card (4 Recommended + Collapsible Advanced Tiles)
        LinearLayout tilesCard = UiTheme.makeCard(this);
        tilesCard.addView(UiTheme.makeSectionHeader(this, "控制中心快捷磁磚"));

        TextView recHeader = new TextView(this);
        recHeader.setText("⭐ 推薦必釘（最實用 4 顆）");
        recHeader.setTextColor(UiTheme.COLOR_CYAN);
        recHeader.setTextSize(12.5f);
        recHeader.setTypeface(Typeface.DEFAULT_BOLD);
        recHeader.setPadding(0, 0, 0, UiTheme.dp(this, 6));
        tilesCard.addView(recHeader);

        final List<Class<?>> recommendedOrder = Arrays.<Class<?>>asList(
                com.nezha.control.tiles.SmartSceneTileService.class,
                com.nezha.control.tiles.PhotosDualModeTileService.class,
                com.nezha.control.tiles.CaffeineTileService.class,
                com.nezha.control.tiles.SpeakerProfileTileService.class
        );
        java.util.List<Integer> recIndices = new java.util.ArrayList<>();
        for (Class<?> target : recommendedOrder) {
            for (int i = 0; i < QS_TILE_CLASSES.length; i++) {
                if (QS_TILE_CLASSES[i] == target) {
                    recIndices.add(i);
                    break;
                }
            }
        }
        java.util.List<Integer> advIndices = new java.util.ArrayList<>();
        for (int i = 0; i < QS_TILE_CLASSES.length; i++) {
            if (!recommendedOrder.contains(QS_TILE_CLASSES[i])) {
                advIndices.add(i);
            }
        }
        addTwoColTileGrid(tilesCard, recIndices);

        final LinearLayout advTilesContainer = new LinearLayout(this);
        advTilesContainer.setOrientation(LinearLayout.VERTICAL);
        advTilesContainer.setVisibility(View.GONE);
        addTwoColTileGrid(advTilesContainer, advIndices);

        Button btnOpenTileMgr = makeFullBtn("開啟完整磁磚管理頁", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY);
        btnOpenTileMgr.setOnClickListener(v -> startActivity(new Intent(this, TileManagerActivity.class)));
        advTilesContainer.addView(btnOpenTileMgr);

        final Button btnToggleAdvTiles = makeFullBtn("▸ 展開更多進階磁磚", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY);
        btnToggleAdvTiles.setOnClickListener(v -> {
            boolean expanding = advTilesContainer.getVisibility() != View.VISIBLE;
            advTilesContainer.setVisibility(expanding ? View.VISIBLE : View.GONE);
            btnToggleAdvTiles.setText(expanding ? "▾ 收合更多進階磁磚" : "▸ 展開更多進階磁磚");
        });
        tilesCard.addView(btnToggleAdvTiles);
        tilesCard.addView(advTilesContainer);
        page.addView(tilesCard);

        page.addView(UiTheme.makeNavRowCard(
                this,
                R.drawable.ic_tile_bypass_charge,
                UiTheme.COLOR_GREEN,
                "詳細耗電診斷",
                "電池健康、耗電率 (%/hr)、深睡率與喚醒元兇",
                v -> startActivity(new Intent(this, BatteryStatsActivity.class))
        ));

        return page;
    }

    // =========================================================================
    // TAB 2: 調度 (Smart Scene, Smart Charge, Smoothness, Display, Ring, Touch, Audio)
    // =========================================================================
    private LinearLayout buildTab2DisplayHardware() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // 1. Event-driven 5-Scene Smart Engine + Reversible Joyose + Batch 3 Hooks
        LinearLayout smartCard = UiTheme.makeCard(this);
        smartCard.addView(UiTheme.makeSectionHeader(this, "🤖 智慧場景自動切換"));

        mSmartSceneStatusTv = new TextView(this);
        mSmartSceneStatusTv.setText("目前偵測場景：已關閉（純事件驅動，待機 0 輪詢）");
        mSmartSceneStatusTv.setTextColor(UiTheme.COLOR_CYAN);
        mSmartSceneStatusTv.setTextSize(12f);
        mSmartSceneStatusTv.setPadding(0, 0, 0, UiTheme.dp(this, 4));
        smartCard.addView(mSmartSceneStatusTv);

        mSwSmartScene = UiTheme.makeSwitchRow(
                this, smartCard,
                "啟用智慧場景引擎 (NezhaSceneService)",
                "偵測遊戲／影音／滑社群／相機／日常，退出自動還原基準設定",
                false
        );
        mSwSmartScene.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                boolean ok = com.nezha.control.scene.SmartSceneConfig.setEngineEnabled(getApplicationContext(), checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(
                            this,
                            ok ? (checked ? "已啟用智慧場景引擎" : "已關閉智慧場景並還原基準")
                               : "切換智慧場景失敗（請確認 Root 授權）",
                            Toast.LENGTH_SHORT
                    ).show();
                    refreshAllStatesAsync();
                });
            });
        });

        mSwSmartSceneThermal = UiTheme.makeSwitchRow(
                this, smartCard,
                "護電池自動降溫保護",
                "40°C 溫和降檔／42°C 護電池降溫，38.5°C 自動恢復",
                true
        );
        mSwSmartSceneThermal.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                boolean ok = com.nezha.control.scene.SmartSceneConfig.setThermalGuardEnabled(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(
                            this,
                            ok ? (checked ? "已開啟護電池自動降溫保護" : "已關閉護電池自動降溫保護")
                               : "切換失敗（請確認 Root 授權）",
                            Toast.LENGTH_SHORT
                    ).show();
                    refreshAllStatesAsync();
                });
            });
        });

        mSwVideoRotate = UiTheme.makeSwitchRow(
                this, smartCard,
                "影音自動解鎖螢幕旋轉",
                "進入 YouTube / Netflix / 動畫瘋等 App 自動開啟旋轉，離開還原",
                true
        );
        mSwVideoRotate.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi) return;
            com.nezha.control.scene.SmartSceneConfig.setVideoRotateUnlockEnabled(this, checked);
        });

        mSwGameBrightLock = UiTheme.makeSwitchRow(
                this, smartCard,
                "遊戲鎖定自動亮度",
                "避免橫屏遊玩遮擋光感造成螢幕忽暗，離開自動恢復",
                true
        );
        mSwGameBrightLock.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi) return;
            com.nezha.control.scene.SmartSceneConfig.setGameBrightnessLockEnabled(this, checked);
        });

        mSwGameBypassLink = UiTheme.makeSwitchRow(
                this, smartCard,
                "遊戲插電自動旁路供電",
                "進入遊戲且偵測已插電時自動直供系統，離開或拔線秒還原",
                false
        );
        mSwGameBypassLink.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi) return;
            com.nezha.control.scene.SmartSceneConfig.setGameBypassLinkEnabled(this, checked);
        });

        Button btnGameList = UiTheme.makePillButton(this, "遊戲自訂名單", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        btnGameList.setOnClickListener(v -> showCustomSceneListDialog(
                "遊戲自訂名單",
                com.nezha.control.scene.SmartSceneConfig.KEY_CUSTOM_GAMES
        ));
        Button btnVideoList = UiTheme.makePillButton(this, "影音自訂名單", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        btnVideoList.setOnClickListener(v -> showCustomSceneListDialog(
                "影音自訂名單",
                com.nezha.control.scene.SmartSceneConfig.KEY_CUSTOM_VIDEOS
        ));
        smartCard.addView(makeTwoColRow(btnGameList, btnVideoList));

        Button btnSocialList = makeFullBtn("滑社群自訂名單（IG / Threads / Dcard / FB）", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        btnSocialList.setOnClickListener(v -> showCustomSceneListDialog(
                "滑社群自訂名單",
                com.nezha.control.scene.SmartSceneConfig.KEY_CUSTOM_SOCIAL
        ));
        smartCard.addView(btnSocialList);

        smartCard.addView(UiTheme.makeDivider(this));
        mSwJoyose = UiTheme.makeSwitchRow(
                this, smartCard,
                "Joyose 雲控狀態",
                "停用可避免雲端鎖幀，但重度遊戲發熱與耗電會上升；隨時可一鍵還原",
                true
        );
        mSwJoyose.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult res = JoyoseHelper.setEnabled(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                });
            });
        });
        page.addView(smartCard);

        // 2. Battery & Smart Charging Schedule Card
        LinearLayout battCard = UiTheme.makeCard(this);
        battCard.addView(UiTheme.makeSectionHeader(this, "電池與智慧充電排程"));
        mSwBypassCharge = UiTheme.makeSwitchRow(this, battCard, "旁路供電保護", "插電遊玩直供系統，減少電池發熱與循環老化", false);
        mSwBypassCharge.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                BatteryChargeHelper.setBypassCharging(checked);
                BatteryWatchdogService.syncServiceState(this);
                mMainHandler.post(this::refreshAllStatesAsync);
            });
        });

        TextView limLabel = new TextView(this);
        limLabel.setText("充電上限（2% 遲滯回差自動復充）");
        limLabel.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        limLabel.setTextSize(11.5f);
        limLabel.setPadding(0, UiTheme.dp(this, 6), 0, UiTheme.dp(this, 6));
        battCard.addView(limLabel);

        mSegChargeLimit = new UiTheme.SegmentedGroup(this, CHARGE_LIMIT_LABELS, UiTheme.COLOR_ACCENT, idx -> {
            if (!requireRootOrWarn()) return;
            final int val = CHARGE_LIMIT_VALUES[idx];
            mSegChargeLimit.selectIndex(idx);
            mExecutor.execute(() -> {
                BatteryChargeHelper.setChargeLimit(val);
                BatteryWatchdogService.syncServiceState(this);
                mMainHandler.post(this::refreshAllStatesAsync);
            });
        });
        battCard.addView(mSegChargeLimit.container);

        battCard.addView(UiTheme.makeDivider(this));
        mSwAlarmCharge = UiTheme.makeSwitchRow(
                this, battCard,
                "鬧鐘前滿電智慧排程（80% → 100%）",
                "夜間充至 80% 待機護電，系統鬧鐘前 60 分鐘自動補滿至 100%",
                false
        );
        mSwAlarmCharge.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi) return;
            SmartChargeScheduleHelper.setAlarmScheduleEnabled(this, checked);
            refreshAllStatesAsync();
        });
        mSwTempAlert = UiTheme.makeSwitchRow(
                this, battCard,
                "充電高溫提醒（≥42°C）",
                "插電充電溫度達 42°C 單次通知提醒，降回 39.5°C 自動解除",
                true
        );
        mSwTempAlert.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi) return;
            SmartChargeScheduleHelper.setTempAlertEnabled(this, checked);
        });
        page.addView(battCard);

        // 3. Smoothness & Background Scheduling Card
        LinearLayout smoothCard = UiTheme.makeCard(this);
        smoothCard.addView(UiTheme.makeSectionHeader(this, "類原生流暢度與背景優化"));
        mSwUclampSmooth = addAsyncPropSwitch(
                smoothCard,
                "uclamp 前台低延遲排程",
                "top-app 低延遲排程；變更後需重開機或同步開機腳本生效",
                NezhaProps.PROP_UCLAMP_SMOOTH,
                true,
                "已更新 uclamp 排程開關（重開機或同步開機腳本生效）"
        );
        mSwUnlockFpsThrottle = addAsyncPropSwitch(
                smoothCard,
                "解除非遊戲 60Hz 靜默降幀（保留 1Hz LTPO）",
                "攔截靜默 60/90Hz 壓制，保留 LTPO 1Hz 與高溫保護；需重開機生效",
                NezhaProps.PROP_UNLOCK_FPS_THROTTLE,
                true,
                "已更新解除靜默降幀開關（重開機後生效）"
        );
        mSwRelaxBgKill = addAsyncPropSwitch(
                smoothCard,
                "放寬 MIUI 殺後台（交還 cgroup v2 Freezer）",
                "停用 SmartPower 閒置殺行程，不動手動清後台與 LMKD；需重開機生效",
                NezhaProps.PROP_RELAX_BG_KILL,
                true,
                "已更新放寬殺後台開關（重開機後生效）"
        );
        mSwAospTouchFeel = addAsyncPropSwitch(
                smoothCard,
                "類原生觸控與滑動物理曲線（Framework）",
                "ViewConfiguration 降低起滑門檻 (-18%)、輕量化慣性阻尼與 320ms 長按（0% 額外耗電，重開 App 生效）",
                NezhaProps.PROP_AOSP_TOUCH_FEEL,
                true,
                "已更新類原生觸控與滑動曲線（新啟動 App 立即生效）"
        );
        mSwAospDirectLaunch = addAsyncPropSwitch(
                smoothCard,
                "去 HyperOS 啟動遙測直通加速（miui-services）",
                "旁路每次開 App 的 AppBehavior／WakePath 同步記錄，縮短冷熱啟動延遲並省電",
                NezhaProps.PROP_AOSP_DIRECT_LAUNCH,
                true,
                "已更新 HyperOS 啟動遙測直通開關（免重開機即時生效）"
        );
        mSwAospMemIo = UiTheme.makeSwitchRow(
                this,
                smoothCard,
                "大記憶體低交換與平滑寫回（swappiness=35 + 預測返回）",
                "減少 12–16GB RAM 無謂 ZRAM 壓縮耗電與 UFS 髒頁卡頓，同時開啟 Android 16/17 預測返回手勢",
                true
        );
        mSwAospMemIo.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult r = KernelTuningHelper.setAospMemIoMode(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    if (!r.ok) {
                        mSyncingUi = true;
                        mSwAospMemIo.setChecked(!checked);
                        mSyncingUi = false;
                    }
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });
        smoothCard.addView(UiTheme.makeDivider(this));
        mSwSceneAuto = UiTheme.makeSwitchRow(
                this, smoothCard,
                "遊戲／相機自動場景檔位（Framework Hook）",
                "離開自動還原 LTPO 1Hz 與 standard（事件驅動零輪詢）",
                false
        );
        mSwSceneAuto.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> SceneRulesHelper.setSceneAutoEnabled(checked));
        });
        page.addView(smoothCard);

        // 4. Refresh Rate & High-Tier Blur
        LinearLayout dispCard = UiTheme.makeCard(this);
        dispCard.addView(UiTheme.makeSectionHeader(this, "螢幕更新率與即時模糊"));
        mSegHz = new UiTheme.SegmentedGroup(
                this,
                new String[]{ "LTPO 1~120Hz 自適應", "鎖定 120Hz 滿血" },
                UiTheme.COLOR_ACCENT,
                idx -> {
                    if (!requireRootOrWarn()) return;
                    final boolean lock120 = (idx == 1);
                    mSegHz.selectIndex(idx);
                    mExecutor.execute(() -> {
                        DisplayRefreshHelper.setRefreshMode(this, lock120);
                        DisplayRefreshHelper.DisplayRefreshStatus st = DisplayRefreshHelper.inspectStatus(this);
                        mMainHandler.post(() -> {
                            if (!isUiAlive()) return;
                            mDispStatusTv.setText("目前 min=" + st.minRefreshRate + "Hz / peak=" + st.peakRefreshRate
                                    + "Hz / dynamic_fps=" + st.dynamicFps + "\n" + DisplayRefreshHelper.LOW_BRIGHTNESS_NOTICE);
                        });
                    });
                }
        );
        dispCard.addView(mSegHz.container);

        mDispStatusTv = new TextView(this);
        mDispStatusTv.setText(DisplayRefreshHelper.LOW_BRIGHTNESS_NOTICE);
        mDispStatusTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        mDispStatusTv.setTextSize(11f);
        mDispStatusTv.setPadding(0, UiTheme.dp(this, 6), 0, UiTheme.dp(this, 4));
        dispCard.addView(mDispStatusTv);

        dispCard.addView(UiTheme.makeDivider(this));
        mSwForceHighBlur = addAsyncPropSwitch(
                dispCard,
                "強制開啟高階即時模糊",
                "跨視窗即時毛玻璃渲染效果",
                NezhaProps.PROP_FORCE_HIGH_BLUR,
                false,
                null
        );
        mSwFastAutoBrightness = addAsyncPropSwitch(
                dispCard,
                "自動亮度快速調光",
                "進出明暗環境加速響應，免重開機即時生效",
                NezhaProps.PROP_FAST_AUTO_BRIGHTNESS,
                false,
                "已更新自動亮度快速調光（免重開機即時生效）"
        );
        mSwAospSmooth = UiTheme.makeSwitchRow(
                this,
                dispCard,
                "類原生極致順滑模式 (AOSP Feel)",
                "關閉視窗即時模糊降 GPU 延遲 + SurfaceFlinger 專屬保護 + 預設保留 LTPO 1Hz 省電，免重開機即時生效",
                false
        );
        mSwAospSmooth.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult r = KernelTuningHelper.setAospSmoothMode(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    if (!r.ok) {
                        mSyncingUi = true;
                        mSwAospSmooth.setChecked(!checked);
                        mSyncingUi = false;
                    }
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                    refreshAllStatesAsync();
                });
            });
        });
        mSwAospSmoothLtpo = UiTheme.makeSwitchRow(
                this,
                dispCard,
                "類原生模式保留 LTPO 1Hz 省電（推薦）",
                "開啟時靜止畫面照常降回 1–10Hz 且 top-app 保底 12；關閉則改為 60–120Hz 鎖定與保底 18",
                true
        );
        mSwAospSmoothLtpo.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult r = KernelTuningHelper.setAospSmoothLtpoEnabled(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    if (!r.ok) {
                        mSyncingUi = true;
                        mSwAospSmoothLtpo.setChecked(!checked);
                        mSyncingUi = false;
                    }
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                    refreshAllStatesAsync();
                });
            });
        });
        mSwCameraLab = UiTheme.makeSwitchRow(
                this,
                dispCard,
                "小米相機隱藏實驗室 (Lab Options)",
                "一鍵解鎖原廠相機實驗室設定（不改 APK，切換後自動重啟相機生效）",
                false
        );
        mSwCameraLab.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult r = MediaEyeHelper.setCameraLabEnabled(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    if (!r.ok) {
                        mSyncingUi = true;
                        mSwCameraLab.setChecked(!checked);
                        mSyncingUi = false;
                    }
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });
        mSwCameraMute = UiTheme.makeSwitchRow(
                this,
                dispCard,
                "相機快門靜音",
                "安全屬性設定快門靜音（不改 Camera APK 或底層 HAL）",
                false
        );
        mSwCameraMute.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult r = MediaEyeHelper.setCameraShutterMute(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    if (!r.ok) {
                        mSyncingUi = true;
                        mSwCameraMute.setChecked(!checked);
                        mSyncingUi = false;
                    }
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });
        page.addView(dispCard);

        // 4b. Display Color Accuracy & Native Eye Comfort Card (Zero Fake Overlay)
        LinearLayout eyeCard = UiTheme.makeCard(this);
        eyeCard.addView(UiTheme.makeSectionHeader(this, "👁️ 顯示色準與護眼舒適（原生色彩管線）"));

        mSwNightEyeComfort = UiTheme.makeSwitchRow(
                this,
                eyeCard,
                "🌙 深夜護眼一鍵聯動",
                "硬體 DC 調光 + 4200K 溫潤暖色 + Android 原生極暗 35%（關閉自動回原色專業模式，零假遮罩）",
                false
        );
        mSwNightEyeComfort.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult r = MediaEyeHelper.setNightEyeComfortMode(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    if (!r.ok) {
                        mSyncingUi = true;
                        mSwNightEyeComfort.setChecked(!checked);
                        mSyncingUi = false;
                    }
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                    refreshAllStatesAsync();
                });
            });
        });

        eyeCard.addView(UiTheme.makeDivider(this));
        TextView colorLbl = new TextView(this);
        colorLbl.setText("螢幕色彩準確度（原色專業 ΔE 最準、久看不刺眼）");
        colorLbl.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        colorLbl.setTextSize(11.5f);
        colorLbl.setPadding(0, 0, 0, UiTheme.dp(this, 6));
        eyeCard.addView(colorLbl);

        mSegColorMode = new UiTheme.SegmentedGroup(
                this,
                MediaEyeHelper.COLOR_LABELS,
                UiTheme.COLOR_ACCENT,
                idx -> {
                    if (!requireRootOrWarn()) return;
                    final String mode = MediaEyeHelper.COLOR_MODES[idx];
                    mSegColorMode.selectIndex(idx);
                    mExecutor.execute(() -> {
                        OpResult r = MediaEyeHelper.setColorMode(mode);
                        mMainHandler.post(() -> {
                            if (!isUiAlive()) return;
                            Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                        });
                    });
                }
        );
        eyeCard.addView(mSegColorMode.container);

        Button openColorSysBtn = makeFullBtn("開啟系統色彩風格詳情", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_CYAN);
        openColorSysBtn.setOnClickListener(v -> {
            if (!MediaEyeHelper.openDisplayColorSettings(this)) {
                Toast.makeText(this, "無法開啟系統顯示設定", Toast.LENGTH_SHORT).show();
            }
        });
        eyeCard.addView(openColorSysBtn);

        eyeCard.addView(UiTheme.makeDivider(this));
        TextView tempLbl = new TextView(this);
        tempLbl.setText("原生色溫護眼 (Night Display · 不破壞色彩管理)");
        tempLbl.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        tempLbl.setTextSize(11.5f);
        tempLbl.setPadding(0, 0, 0, UiTheme.dp(this, 6));
        eyeCard.addView(tempLbl);

        mSegNightTemp = new UiTheme.SegmentedGroup(
                this,
                MediaEyeHelper.NIGHT_TEMP_LABELS,
                UiTheme.COLOR_AMBER,
                idx -> {
                    if (!requireRootOrWarn()) return;
                    final int kelvin = MediaEyeHelper.NIGHT_TEMP_PRESETS[idx];
                    mSegNightTemp.selectIndex(idx);
                    mExecutor.execute(() -> {
                        OpResult r = MediaEyeHelper.setNightDisplayTemp(kelvin);
                        mMainHandler.post(() -> {
                            if (!isUiAlive()) return;
                            Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                        });
                    });
                }
        );
        eyeCard.addView(mSegNightTemp.container);

        eyeCard.addView(UiTheme.makeDivider(this));
        mSwExtraDim = UiTheme.makeSwitchRow(
                this,
                eyeCard,
                "Android 原生極暗保護 (Extra Dim)",
                "暗光環境壓低最低亮度（系統 SurfaceFlinger 原生矩陣，絕非第三方黑遮罩）",
                false
        );
        mSwExtraDim.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                int lv = MediaEyeHelper.getExtraDimLevel(this);
                OpResult r = MediaEyeHelper.setExtraDim(checked, lv);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    if (!r.ok) {
                        mSyncingUi = true;
                        mSwExtraDim.setChecked(!checked);
                        mSyncingUi = false;
                    }
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });

        mSegExtraDimLevel = new UiTheme.SegmentedGroup(
                this,
                MediaEyeHelper.EXTRA_DIM_LABELS,
                UiTheme.COLOR_ACCENT,
                idx -> {
                    if (!requireRootOrWarn()) return;
                    final int lv = MediaEyeHelper.EXTRA_DIM_LEVELS[idx];
                    mSegExtraDimLevel.selectIndex(idx);
                    mExecutor.execute(() -> {
                        OpResult r = MediaEyeHelper.setExtraDim(true, lv);
                        mMainHandler.post(() -> {
                            if (!isUiAlive()) return;
                            if (r.ok) {
                                mSyncingUi = true;
                                mSwExtraDim.setChecked(true);
                                mSyncingUi = false;
                            }
                            Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                        });
                    });
                }
        );
        eyeCard.addView(mSegExtraDimLevel.container);
        page.addView(eyeCard);

        // 2. Collapsible TCL M10 mi_disp Advanced Display Controls
        LinearLayout dispAdvCard = UiTheme.makeCollapsibleSection(this, page, "影像與顯示面板進階調校（HBM / DC）", false);
        mSwHbm = UiTheme.makeSwitchRow(this, dispAdvCard, "HBM 高亮度（1 1 / 1 0）", DisplayDimmingHelper.HBM_WARNING, false);
        mSwHbm.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                DisplayDimmingHelper.ToggleResult r = DisplayDimmingHelper.setHbmEnabled(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });
        mSwCabc = UiTheme.makeSwitchRow(this, dispAdvCard, "CABC 自適應背光（28 1 / 28 0）", "內容自適應背光節能", false);
        mSwCabc.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                DisplayDimmingHelper.ToggleResult r = DisplayDimmingHelper.setCabcEnabled(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });
        mSwHwDc = UiTheme.makeSwitchRow(this, dispAdvCard, "硬體 DC 調光（8 1 / 8 0）", "直寫 mi_disp disp_param（絕非軟體黑遮罩）", false);
        mSwHwDc.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                DisplayDimmingHelper.ToggleResult r = DisplayDimmingHelper.setHardwareDcEnabled(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });
        Button btnPanelDiag = makeFullBtn("手動擷取顯示面板診斷", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        btnPanelDiag.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                DisplayDimmingHelper.DisplayDashboard db = DisplayDimmingHelper.readDashboard(this);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    new AlertDialog.Builder(this)
                            .setTitle("顯示面板診斷")
                            .setMessage(db.toCopyableReport())
                            .setPositiveButton("確定", null)
                            .show();
                });
            });
        });
        dispAdvCard.addView(btnPanelDiag);

        // 3. Master Focus Ring Global Mapping (nezha_ringd)
        LinearLayout ringCard = UiTheme.makeCard(this);
        ringCard.addView(UiTheme.makeSectionHeader(this, "大師變焦環全域映射"));
        TextView ringSub = new TextView(this);
        ringSub.setText("關閉時零常駐；開啟前景相機時自動讓位（免 logcat 輪詢）。");
        ringSub.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        ringSub.setTextSize(11.5f);
        ringSub.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        ringCard.addView(ringSub);
        mSegRing = new UiTheme.SegmentedGroup(this, FocusRingHelper.MODE_LABELS, UiTheme.COLOR_ACCENT, idx -> {
            if (!requireRootOrWarn()) return;
            final String rMode = FocusRingHelper.MODES[idx];
            mSegRing.selectIndex(idx);
            mExecutor.execute(() -> {
                OpResult r = FocusRingHelper.setMode(rMode);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });
        ringCard.addView(mSegRing.container);
        page.addView(ringCard);

        // 4. Collapsible 300Hz Touch / Wet-Hand / Edge Palm-Rejection Card
        LinearLayout touchCard = UiTheme.makeCollapsibleSection(this, page, "300Hz 高頻觸控與防誤觸調校", false);
        final String[] tRateModes = {TouchControlHelper.RATE_AUTO, TouchControlHelper.RATE_300, TouchControlHelper.RATE_ECO};
        mSegTouchRate = new UiTheme.SegmentedGroup(this, new String[]{"自動取樣", "300Hz 極速", "省電取樣"}, UiTheme.COLOR_ACCENT, idx -> {
            if (!requireRootOrWarn()) return;
            final String rm = tRateModes[idx];
            mSegTouchRate.selectIndex(idx);
            mExecutor.execute(() -> {
                OpResult r = TouchControlHelper.setRateMode(rm);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });
        touchCard.addView(mSegTouchRate.container);

        mSwTouchWet = UiTheme.makeSwitchRow(this, touchCard, "濕手觸控增強模式", "透過 /system_ext/bin/nezha_touchctl 控制", false);
        mSwTouchWet.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult r = TouchControlHelper.setWetMode(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });

        TextView edgeLbl = new TextView(this);
        edgeLbl.setText("邊緣防誤觸等級");
        edgeLbl.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        edgeLbl.setTextSize(11.5f);
        edgeLbl.setPadding(0, UiTheme.dp(this, 4), 0, UiTheme.dp(this, 6));
        touchCard.addView(edgeLbl);

        mSegTouchEdge = new UiTheme.SegmentedGroup(this, new String[]{"等級 0", "等級 1", "等級 2", "等級 3"}, UiTheme.COLOR_ACCENT, idx -> {
            if (!requireRootOrWarn()) return;
            mSegTouchEdge.selectIndex(idx);
            mExecutor.execute(() -> {
                OpResult r = TouchControlHelper.setEdgeLevel(idx);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });
        touchCard.addView(mSegTouchEdge.container);

        // 5. Safe ROM Speaker & Dolby Atmos Card (never touches mixer_paths or ACDB)
        LinearLayout audioCard = UiTheme.makeCard(this);
        audioCard.addView(UiTheme.makeSectionHeader(this, "🔊 喇叭與杜比音效"));

        Button openDolbyBtn = makeFullBtn("開啟原廠杜比全景聲 / 小米音效設定", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_CYAN);
        openDolbyBtn.setOnClickListener(v -> {
            if (!SpeakerAudioHelper.openSystemSoundEffects(this)) {
                Toast.makeText(this, "找不到系統音效設定頁面", Toast.LENGTH_SHORT).show();
            }
        });
        audioCard.addView(openDolbyBtn);

        mSwBtDisableAbsVol = UiTheme.makeSwitchRow(
                this,
                audioCard,
                "停用藍牙絕對音量（精細 30 段控制）",
                "解決藍牙耳機最小聲太大聲或跳格問題（搭配 ROM 30 段媒體音量，重連耳機生效）",
                false
        );
        mSwBtDisableAbsVol.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult r = MediaEyeHelper.setBtAbsoluteVolumeDisabled(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    if (!r.ok) {
                        mSyncingUi = true;
                        mSwBtDisableAbsVol.setChecked(!checked);
                        mSyncingUi = false;
                    }
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });

        audioCard.addView(UiTheme.makeDivider(this));
        TextView spkLbl = new TextView(this);
        spkLbl.setText("ROM 端喇叭音效模式（persist.sys.nezha.speaker_profile）");
        spkLbl.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        spkLbl.setTextSize(11.5f);
        spkLbl.setPadding(0, 0, 0, UiTheme.dp(this, 6));
        audioCard.addView(spkLbl);

        mSegSpeakerProfile = new UiTheme.SegmentedGroup(
                this,
                SpeakerAudioHelper.PROFILE_LABELS,
                UiTheme.COLOR_ACCENT,
                idx -> {
                    if (!requireRootOrWarn()) return;
                    final String prof = SpeakerAudioHelper.PROFILES[idx];
                    mSegSpeakerProfile.selectIndex(idx);
                    mExecutor.execute(() -> {
                        OpResult r = SpeakerAudioHelper.applyProfile(prof);
                        mMainHandler.post(() -> {
                            if (!isUiAlive()) return;
                            Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                        });
                    });
                }
        );
        audioCard.addView(mSegSpeakerProfile.container);

        TextView spkNote = new TextView(this);
        spkNote.setText("不更動底層功放保護，隨時可切回原廠（零修改 mixer_paths / ACDB）。");
        spkNote.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        spkNote.setTextSize(11f);
        spkNote.setPadding(0, UiTheme.dp(this, 6), 0, 0);
        audioCard.addView(spkNote);
        page.addView(audioCard);

        // 6. Collapsible animation speed presets card (default collapsed)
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

        return page;
    }

    // =========================================================================
    // TAB 3: ❖ 應用偽裝 (App Rules, Shortcuts, Spoof/Keybox, Installer/Freeform, DNS)
    // =========================================================================
    private LinearLayout buildTab3AppsAndSpoof() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // 1. Unified Per-App Rules Center
        LinearLayout hero = UiTheme.makeCard(this);
        hero.addView(UiTheme.makeSectionHeader(this, "統一單一 App 規則中心"));
        TextView desc = new TextView(this);
        desc.setText("集中管理單一 App 的選擇性隱藏、NEZHA_FW 獨立斷網、AppOps 隱私細管、指定語系與 Vulkan / ANGLE 圖形轉譯。");
        desc.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        desc.setTextSize(12.5f);
        hero.addView(desc);
        Button openRules = makeFullBtn("開啟單一 App 規則管理清單 →", UiTheme.COLOR_ACCENT, Color.WHITE);
        openRules.setOnClickListener(v -> startActivity(new Intent(this, AppRulesActivity.class)));
        hero.addView(openRules);
        page.addView(hero);

        // 2. Specialized Shortcuts
        LinearLayout quickCard = UiTheme.makeCard(this);
        quickCard.addView(UiTheme.makeSectionHeader(this, "專項管理捷徑"));

        Button bHide = UiTheme.makePillButton(this, "隱藏應用空間", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bHide.setOnClickListener(v -> startActivity(new Intent(this, HiddenAppsActivity.class)));
        Button bDebloat = UiTheme.makePillButton(this, "系統應用凍結箱", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bDebloat.setOnClickListener(v -> startActivity(new Intent(this, DebloatManagerActivity.class)));
        quickCard.addView(makeTwoColRow(bHide, bDebloat));

        Button bSs = UiTheme.makePillButton(this, "截圖白／黑名單", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bSs.setOnClickListener(v -> startActivity(new Intent(this, AppListActivity.class)));
        Button bFast = UiTheme.makePillButton(this, "記憶體與讀取快取（日常／多工）", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bFast.setOnClickListener(v -> startActivity(new Intent(this, FastLaunchActivity.class)));
        quickCard.addView(makeTwoColRow(bSs, bFast));
        page.addView(quickCard);

        // 3. Per-App Device Spoofing & Google Photos Dual Mode Zone
        LinearLayout spoofCard = UiTheme.makeCard(this);
        spoofCard.addView(UiTheme.makeSectionHeader(this, "機型模擬與 Pixel 體驗專區"));
        TextView spoofDesc = new TextView(this);
        spoofDesc.setText("集中管理 Google 相簿無限原始畫質雙模式、安全版 Pixel 體驗與 8 組自訂 App 機型模擬（Play Integrity 由系統原生或外掛模組管理）。");
        spoofDesc.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        spoofDesc.setTextSize(12f);
        spoofCard.addView(spoofDesc);

        Button bSpoof = makeFullBtn("開啟機型模擬／相簿雙模式／Pixel 體驗 →", UiTheme.COLOR_ACCENT, Color.WHITE);
        bSpoof.setOnClickListener(v -> startActivity(new Intent(this, SpoofManagerActivity.class)));
        spoofCard.addView(bSpoof);
        page.addView(spoofCard);

        // 4. Installer & Freeform Framework Hooks (moved from Tab 1)
        LinearLayout fwCard = UiTheme.makeCard(this);
        fwCard.addView(UiTheme.makeSectionHeader(this, "安裝與小窗強化（NezhaHooks）"));

        mSwAllowDowngrade = addAsyncPropSwitch(
                fwCard,
                "允許應用降級安裝",
                "免解除安裝直接覆蓋舊版 APK（保留 App 資料）",
                NezhaProps.PROP_ALLOW_DOWNGRADE,
                false,
                null
        );
        mSwAllowSigMismatch = addAsyncPropSwitch(
                fwCard,
                "允許不同簽章覆蓋安裝",
                "官改版／自簽版可直接覆蓋原版 APK",
                NezhaProps.PROP_ALLOW_SIG_MISMATCH,
                false,
                null
        );
        mSwDisableSigVerify = addAsyncPropSwitch(
                fwCard,
                "停用 APK 簽章雜湊校驗",
                "⚠ 僅建議於測試修改版 APK 時臨時開啟，日常建議關閉",
                NezhaProps.PROP_DISABLE_SIG_VERIFY,
                false,
                null
        );
        mSwSkipInstallScan = UiTheme.makeSwitchRow(
                this, fwCard,
                "略過小米安裝安全掃描／USB 免確認",
                "跳過安裝前雲端掃描與 ADB USB 安裝攔截",
                false
        );
        mSwSkipInstallScan.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> InstallerHelper.applySkipInstallScan(checked));
        });

        fwCard.addView(UiTheme.makeDivider(this));

        mSwSkipCountdown = addAsyncPropSwitch(
                fwCard,
                "免等安全警告 10 秒倒數",
                "將手機管家 4~15 秒倒數警告自動縮短至 0.1 秒",
                PROP_SKIP_COUNTDOWN,
                true,
                null
        );
        mSwForceMultiWin = UiTheme.makeSwitchRow(
                this, fwCard,
                "強制所有 App 支援自由小窗／分屏",
                "透過 Android 原生全域旗標解除不可縮放限制",
                false
        );
        mSwForceMultiWin.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            final String v = checked ? "1" : "0";
            mExecutor.execute(() -> SuExecutor.execBatch(Arrays.asList(
                    "settings put global force_resizable_activities " + v,
                    "settings put global enable_freeform_support " + v,
                    "settings put global enable_non_resizable_multi_window " + v
            ), SuExecutor.DEFAULT_TIMEOUT_MS));
        });
        mSwFreeformLimit = addAsyncPropSwitch(
                fwCard,
                "解除同時開啟小窗數量上限",
                "HyperOS 自由小窗上限 2 → 8 個",
                NezhaProps.PROP_FREEFORM_UNLIMITED,
                false,
                null
        );
        page.addView(fwCard);

        // 5. Private DNS Tile Settings
        LinearLayout dnsCard = UiTheme.makeCard(this);
        dnsCard.addView(UiTheme.makeSectionHeader(this, "私人 DNS 快捷磚設定"));
        TextView dnsNote = new TextView(this);
        dnsNote.setText("下拉控制中心「私人 DNS」磁貼將循環：自動 → 加密 DNS → 關閉。");
        dnsNote.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        dnsNote.setTextSize(12f);
        dnsNote.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        dnsCard.addView(dnsNote);

        mDnsHostEt = UiTheme.makeStyledInput(this, PrivateDnsTileService.DEFAULT_HOSTNAME);
        mDnsHostEt.setText(PrivateDnsTileService.getSavedHostname(this));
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

        page.addView(UiTheme.makeNavRowCard(
                this,
                R.drawable.ic_tile_link_clean,
                UiTheme.COLOR_CYAN,
                "連結去追蹤工具",
                "分享前自動剝離 IG / Threads / YT / 蝦皮追蹤參數",
                v -> startActivity(new Intent(this, CleanShareActivity.class))
        ));

        return page;
    }

    // =========================================================================
    // TAB 4: 系統 (Quick Modes, Net/qdisc/IO/ZRAM, ART, KSU, Backup, Rescue, Safe)
    // =========================================================================
    private LinearLayout buildTab4SystemRescue() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        // 0. One-Tap Scenario Presets (Samsung Modes & Routines-inspired)
        LinearLayout modeCard = UiTheme.makeCard(this);
        modeCard.addView(UiTheme.makeSectionHeader(this, "一鍵情境模式"));
        Button btnHome = UiTheme.makePillButton(this, "在家 Wi-Fi", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        btnHome.setOnClickListener(v -> applyQuickMode(QuickModeHelper.MODE_HOME_WIFI));
        Button btn4g = UiTheme.makePillButton(this, "外出中華 4G", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_CYAN);
        btn4g.setOnClickListener(v -> applyQuickMode(QuickModeHelper.MODE_MOBILE_4G));
        modeCard.addView(makeTwoColRow(btnHome, btn4g));
        Button btnGame = UiTheme.makePillButton(this, "遊戲電競", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_AMBER);
        btnGame.setOnClickListener(v -> applyQuickMode(QuickModeHelper.MODE_GAMING));
        Button btnSleep = UiTheme.makePillButton(this, "睡眠護電", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_GREEN);
        btnSleep.setOnClickListener(v -> applyQuickMode(QuickModeHelper.MODE_SLEEP));
        modeCard.addView(makeTwoColRow(btnGame, btnSleep));
        page.addView(modeCard);

        // 1. Network / qdisc / Taiwan CHT CGNAT / ADIOS / ZRAM Tuning Card
        LinearLayout tuneCard = UiTheme.makeCard(this);
        tuneCard.addView(UiTheme.makeSectionHeader(this, "底層網路 / I/O / ZRAM 調校"));
        TextView tuneNote = new TextView(this);
        tuneNote.setText("一次性開機腳本套用（零輪詢）；tc qdisc 僅作用於預設對外介面以保護 VoLTE/VoWiFi。");
        tuneNote.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        tuneNote.setTextSize(11.5f);
        tuneNote.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        tuneCard.addView(tuneNote);

        mSegCc = new UiTheme.SegmentedGroup(
                this,
                new String[]{ "BBRv3 / BBR + fq", "CUBIC + fq_codel" },
                UiTheme.COLOR_GREEN,
                idx -> {
                    if (!requireRootOrWarn()) return;
                    final String mode = (idx == 0) ? "bbr3" : "cubic";
                    mSegCc.selectIndex(idx);
                    mExecutor.execute(() -> {
                        OpResult r = KernelTuningHelper.setNetCcMode(mode);
                        mMainHandler.post(() -> {
                            if (!isUiAlive()) return;
                            Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                        });
                    });
                }
        );
        tuneCard.addView(mSegCc.container);

        mSwCgnat = UiTheme.makeSwitchRow(this, tuneCard, "中華電信 CGNAT / 464XLAT 優化", "MTU probing / ECN / idle slow-start", true);
        mSwCgnat.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult r = KernelTuningHelper.setCgnatEnabled(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });

        mSegKeepalive = new UiTheme.SegmentedGroup(
                this,
                new String[]{ "Keepalive 240s", "Keepalive 300s", "Keepalive 480s" },
                UiTheme.COLOR_ACCENT,
                idx -> {
                    if (!requireRootOrWarn()) return;
                    final int sec = KernelTuningHelper.KEEPALIVE_OPTIONS[idx];
                    mSegKeepalive.selectIndex(idx);
                    mExecutor.execute(() -> {
                        OpResult r = KernelTuningHelper.setKeepaliveTime(sec);
                        mMainHandler.post(() -> {
                            if (!isUiAlive()) return;
                            Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                        });
                    });
                }
        );
        tuneCard.addView(mSegKeepalive.container);

        TextView qdiscLabel = new TextView(this);
        qdiscLabel.setText("預設介面佇列（qdisc）");
        qdiscLabel.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        qdiscLabel.setTextSize(11.5f);
        qdiscLabel.setPadding(0, UiTheme.dp(this, 8), 0, UiTheme.dp(this, 6));
        tuneCard.addView(qdiscLabel);

        mSegQdisc = new UiTheme.SegmentedGroup(this, QDISC_LABELS, UiTheme.COLOR_GREEN, idx -> {
            if (!requireRootOrWarn()) return;
            final String qMode = QDISC_VALUES[idx];
            mSegQdisc.selectIndex(idx);
            mExecutor.execute(() -> {
                boolean ok = PrivilegedHelper.setProp(NezhaProps.PROP_NET_QDISC, qMode);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(
                            this,
                            ok ? ("已設定預設佇列為 " + qMode.toUpperCase(Locale.US) + "（透過同步開機腳本或重開機生效）")
                               : "寫入 qdisc 屬性失敗（請確認 Root 授權）",
                            Toast.LENGTH_SHORT
                    ).show();
                });
            });
        });
        tuneCard.addView(mSegQdisc.container);

        TextView qdiscNote = new TextView(this);
        qdiscNote.setText("透過「同步並套用開機腳本」或重開機生效，僅作用於預設對外介面，絕不碰 VoLTE IMS rmnet_data*。");
        qdiscNote.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        qdiscNote.setTextSize(10.5f);
        qdiscNote.setPadding(0, UiTheme.dp(this, 4), 0, UiTheme.dp(this, 4));
        tuneCard.addView(qdiscNote);

        mSwAdios = UiTheme.makeSwitchRow(this, tuneCard, "ADIOS I/O 排程器", "僅對支援 adios 之 sd* 磁碟生效並備份原排程", true);
        mSwAdios.setOnCheckedChangeListener((b, checked) -> {
            if (mSyncingUi || !requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult r = KernelTuningHelper.setAdiosEnabled(checked);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                });
            });
        });

        mSegZram = new UiTheme.SegmentedGroup(this, KernelTuningHelper.ZRAM_ALGOS, UiTheme.COLOR_ACCENT, idx -> {
            if (!requireRootOrWarn()) return;
            final String algo = KernelTuningHelper.ZRAM_ALGOS[idx];
            mSegZram.selectIndex(idx);
            mExecutor.execute(() -> {
                OpResult r = KernelTuningHelper.setZramAlgo(algo);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_LONG).show();
                });
            });
        });
        tuneCard.addView(mSegZram.container);

        mZramStatusTv = new TextView(this);
        mZramStatusTv.setText("ZRAM 早開機狀態：讀取中...");
        mZramStatusTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        mZramStatusTv.setTextSize(11f);
        mZramStatusTv.setPadding(0, UiTheme.dp(this, 6), 0, 0);
        tuneCard.addView(mZramStatusTv);
        page.addView(tuneCard);

        // 2. ART Compilation Accelerator
        LinearLayout artCard = UiTheme.makeCard(this);
        artCard.addView(UiTheme.makeSectionHeader(this, "ART 編譯加速"));
        TextView artDesc = new TextView(this);
        artDesc.setText("支援刷機後 --full 桌面／系統介面極速編譯與空間清理。");
        artDesc.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        artDesc.setTextSize(12f);
        artCard.addView(artDesc);

        Button btnArt = makeFullBtn("開啟 ART 效能整理 →", UiTheme.COLOR_ACCENT, Color.WHITE);
        btnArt.setOnClickListener(v -> startActivity(new Intent(this, ArtOptimizerActivity.class)));
        artCard.addView(btnArt);

        Button btnSpeedUi = makeFullBtn("10 秒桌面／系統介面極速編譯 (speed)", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        btnSpeedUi.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            btnSpeedUi.setEnabled(false);
            btnSpeedUi.setText("編譯中（桌面／SystemUI）...");
            mExecutor.execute(() -> {
                SuExecutor.Result r = SuExecutor.execRoot(
                        "cmd package compile -m speed -f com.miui.home && cmd package compile -m speed -f com.android.systemui"
                );
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    btnSpeedUi.setEnabled(true);
                    btnSpeedUi.setText("10 秒桌面／系統介面極速編譯 (speed)");
                    Toast.makeText(
                            this,
                            r.ok ? "桌面與系統介面 speed 編譯完成" : "編譯失敗（請確認 Root 授權）",
                            Toast.LENGTH_SHORT
                    ).show();
                });
            });
        });
        artCard.addView(btnSpeedUi);
        page.addView(artCard);

        // 3. KernelSU Modules & Built-in Boot Scripts Self-Deployment Card
        LinearLayout ksuCard = UiTheme.makeCard(this);
        ksuCard.addView(UiTheme.makeSectionHeader(this, "KernelSU 模組與內建開機腳本"));
        mBootScriptStatusTv = new TextView(this);
        mBootScriptStatusTv.setText("ROM 內建 4 支開機腳本（/system_ext/etc/nezha/ksu_boot）：檢查中...");
        mBootScriptStatusTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        mBootScriptStatusTv.setTextSize(12f);
        ksuCard.addView(mBootScriptStatusTv);

        Button btnSyncBoot = UiTheme.makePillButton(this, "同步並套用開機腳本", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_CYAN);
        btnSyncBoot.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult r = BootScriptSyncHelper.syncBuiltInScripts(true);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_LONG).show();
                    refreshAllStatesAsync();
                });
            });
        });
        Button btnKsuMods = UiTheme.makePillButton(this, "KernelSU 模組狀態", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        btnKsuMods.setOnClickListener(v -> startActivity(new Intent(this, KsuModulesActivity.class)));
        ksuCard.addView(makeTwoColRow(btnSyncBoot, btnKsuMods));
        page.addView(ksuCard);

        // 4. Backup & Restore Card
        LinearLayout bkCard = UiTheme.makeCard(this);
        bkCard.addView(UiTheme.makeSectionHeader(this, "設定備份與還原（絕不含 Keybox 私鑰）"));
        Button bExp = UiTheme.makePillButton(this, "匯出 JSON 備份", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_ACCENT);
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
        Button bImp = UiTheme.makePillButton(this, "從備份還原（預覽）", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bImp.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            promptImportBackup();
        });
        bkCard.addView(makeTwoColRow(bExp, bImp));
        page.addView(bkCard);

        // 5. Hidden Native Settings Shortcuts (Compact 2x2 Grid)
        LinearLayout hsCard = UiTheme.makeCard(this);
        hsCard.addView(UiTheme.makeSectionHeader(this, "原生隱藏設定直達車"));
        Button bNotif = UiTheme.makePillButton(this, "通知歷程", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bNotif.setOnClickListener(v -> {
            if (!HiddenSettingsHelper.openNotificationHistory(this)) {
                Toast.makeText(this, "系統未開放通知歷程頁面", Toast.LENGTH_SHORT).show();
            }
        });
        Button bRadio = UiTheme.makePillButton(this, "工程網路 (4636)", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bRadio.setOnClickListener(v -> HiddenSettingsHelper.openRadioInfo(this));
        hsCard.addView(makeTwoColRow(bNotif, bRadio));

        Button bBatt = UiTheme.makePillButton(this, "原生電池詳情", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bBatt.setOnClickListener(v -> {
            if (!HiddenSettingsHelper.openBatteryUsage(this)) {
                Toast.makeText(this, "系統未開放原生電池頁面", Toast.LENGTH_SHORT).show();
            }
        });
        Button bDev = UiTheme.makePillButton(this, "開發者選項", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bDev.setOnClickListener(v -> {
            if (!HiddenSettingsHelper.openDeveloperOptions(this)) {
                Toast.makeText(this, "請先開啟開發者選項", Toast.LENGTH_SHORT).show();
            }
        });
        hsCard.addView(makeTwoColRow(bBatt, bDev));

        Button bPiCheck = makeFullBtn("開啟 Play Integrity 檢查 (SPIC / Play 商店)", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_CYAN);
        bPiCheck.setOnClickListener(v -> openPlayIntegrityChecker());
        hsCard.addView(bPiCheck);
        page.addView(hsCard);

        // 6. Quick Reboot, Sanitized Debug Rescue & Collapsible Diagnostics
        LinearLayout rescueCard = UiTheme.makeCard(this);
        rescueCard.addView(UiTheme.makeSectionHeader(this, "快捷重啟與脫敏除錯救援"));
        Button bSysUi = UiTheme.makePillButton(this, "重啟 SystemUI", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        bSysUi.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            mExecutor.execute(() -> RescueHelper.restartSystemUi());
        });
        Button bDbg = UiTheme.makePillButton(this, "匯出脫敏除錯包", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_ACCENT);
        bDbg.setOnClickListener(v -> {
            if (!requireRootOrWarn()) return;
            mExecutor.execute(() -> {
                OpResult r = RescueHelper.exportDebugLog(this);
                mMainHandler.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_LONG).show();
                });
            });
        });
        rescueCard.addView(makeTwoColRow(bSysUi, bDbg));

        Button bFb = UiTheme.makePillButton(this, "重啟至 Fastboot", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_AMBER);
        bFb.setOnClickListener(v -> confirmPowerAction("重啟至 Fastboot 模式", () -> RescueHelper.rebootFastboot()));
        Button bRec = UiTheme.makePillButton(this, "重啟至 Recovery", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_AMBER);
        bRec.setOnClickListener(v -> confirmPowerAction("重啟至 Recovery 模式", () -> RescueHelper.rebootRecovery()));
        rescueCard.addView(makeTwoColRow(bFb, bRec));
        page.addView(rescueCard);

        LinearLayout diagContent = UiTheme.makeCollapsibleSection(this, page, "底層診斷資訊（點擊展開）", false);
        mDiagTv = new TextView(this);
        mDiagTv.setText("重新整理後顯示核心模式與關鍵旗標...");
        mDiagTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        mDiagTv.setTextSize(11.5f);
        mDiagTv.setTypeface(Typeface.MONOSPACE);
        diagContent.addView(mDiagTv);

        // 7. Danger / Safe Mode Fuse Card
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
            mExecutor.execute(() -> {
                PrivilegedHelper.setProp(NezhaProps.PROP_SAFE_MODE, checked ? "1" : "0");
                mMainHandler.post(this::refreshAllStatesAsync);
            });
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
    // Actions & Single-`su` Batched State Sync
    // =========================================================================
    private void confirmPowerAction(String label, Runnable rootTask) {
        if (!requireRootOrWarn()) return;
        new AlertDialog.Builder(this)
                .setTitle(label)
                .setMessage("確定要立即執行「" + label + "」嗎？")
                .setPositiveButton("立即執行", (d, w) -> mExecutor.execute(rootTask))
                .setNegativeButton("取消", null)
                .show();
    }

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

    private static int indexOfInt(int[] arr, int target, int fallback) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == target) return i;
        }
        return fallback;
    }

    private static int indexOfStr(String[] arr, String target, int fallback) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i].equals(target)) return i;
        }
        return fallback;
    }

    private void showCustomSceneListDialog(String title, String prefKey) {
        Set<String> existing = com.nezha.control.scene.SmartSceneConfig.getCustomPackages(this, prefKey);
        StringBuilder sb = new StringBuilder();
        for (String pkg : existing) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(pkg);
        }

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        int pad = UiTheme.dp(this, 16);
        wrap.setPadding(pad, UiTheme.dp(this, 8), pad, UiTheme.dp(this, 4));

        TextView hint = new TextView(this);
        hint.setText("每行輸入一個套件名稱（例如 com.miHoYo.GenshinImpact 或 tv.danmaku.bili），留空代表不覆寫系統分類。");
        hint.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        hint.setTextSize(12f);
        hint.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        wrap.addView(hint);

        EditText input = new EditText(this);
        input.setText(sb.toString());
        input.setHint("com.example.game\ncom.example.video");
        input.setMinLines(4);
        input.setMaxLines(10);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        input.setHintTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        wrap.addView(input);

        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(wrap)
                .setPositiveButton("儲存", (d, w) -> {
                    Set<String> updated = new java.util.LinkedHashSet<>();
                    String raw = input.getText() != null ? input.getText().toString() : "";
                    int invalidCount = 0;
                    for (String line : raw.split("\\r?\\n")) {
                        String pkg = line.trim();
                        if (pkg.isEmpty()) continue;
                        if (pkg.matches("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")) {
                            updated.add(pkg);
                        } else {
                            invalidCount++;
                        }
                    }
                    com.nezha.control.scene.SmartSceneConfig.setCustomPackages(getApplicationContext(), prefKey, updated);
                    String msg = "已儲存 " + updated.size() + " 個套件"
                            + (invalidCount > 0 ? ("（略過 " + invalidCount + " 筆無效格式）") : "");
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("清空", (d, w) -> {
                    com.nezha.control.scene.SmartSceneConfig.setCustomPackages(
                            getApplicationContext(),
                            prefKey,
                            new java.util.LinkedHashSet<>()
                    );
                    Toast.makeText(this, "已清空" + title, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void refreshAllStatesAsync() {
        mExecutor.execute(() -> {
            // 1. Read sticky battery intent (zero-root, zero-fork)
            int battLevel = -1;
            float battTemp = 0f;
            try {
                Intent bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (bi != null) {
                    battLevel = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                    battTemp = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0f;
                }
            } catch (Throwable ignored) {
            }

            // 2. Read SystemProperties via zero-fork in-process reflection first
            final boolean safeMode = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_SAFE_MODE, "0"));
            final boolean bypass = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_BYPASS_CHARGE, "0"));
            final int chargeLim = PrivilegedHelper.getPropInt(NezhaProps.PROP_CHARGE_LIMIT, 0);
            final boolean uclampSmooth = !"0".equals(PrivilegedHelper.getProp(NezhaProps.PROP_UCLAMP_SMOOTH, "1"));
            final boolean unlockFpsThrottle = !"0".equals(PrivilegedHelper.getProp(NezhaProps.PROP_UNLOCK_FPS_THROTTLE, "1"));
            final boolean relaxBgKill = !"0".equals(PrivilegedHelper.getProp(NezhaProps.PROP_RELAX_BG_KILL, "1"));
            final boolean smartSceneOn = com.nezha.control.scene.SmartSceneConfig.isEngineEnabled();
            final boolean smartSceneThermalOn = com.nezha.control.scene.SmartSceneConfig.isThermalGuardEnabled();
            final boolean videoRotateOn = com.nezha.control.scene.SmartSceneConfig.isVideoRotateUnlockEnabled(this);
            final boolean gameBrightLockOn = com.nezha.control.scene.SmartSceneConfig.isGameBrightnessLockEnabled(this);
            final boolean gameBypassLinkOn = com.nezha.control.scene.SmartSceneConfig.isGameBypassLinkEnabled(this);
            final boolean alarmChargeOn = SmartChargeScheduleHelper.isAlarmScheduleEnabled(this);
            final boolean tempAlertOn = SmartChargeScheduleHelper.isTempAlertEnabled(this);
            final boolean gamingNetOn = PrivilegedHelper.getPropBool(NezhaProps.PROP_GAMING_NET, true);
            final String activeScene = com.nezha.control.scene.SmartSceneConfig.getActiveScene();
            final boolean lock120 = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_LOCK_120HZ, "0"));
            final String touchRate = TouchControlHelper.getSavedRateMode();
            final boolean touchWet = TouchControlHelper.getSavedWetMode();
            final int touchEdge = TouchControlHelper.getSavedEdgeLevel();
            final String ringMode = FocusRingHelper.getSavedMode();
            final String ccMode = KernelTuningHelper.getNetCcMode();
            final boolean cgnatOn = KernelTuningHelper.isCgnatEnabled();
            final int kaSec = KernelTuningHelper.getKeepaliveTime();
            final String netQdiscRaw = PrivilegedHelper.getProp(NezhaProps.PROP_NET_QDISC, "cake");
            final String netQdisc = ("fq".equals(netQdiscRaw) || "fq_codel".equals(netQdiscRaw)) ? netQdiscRaw : "cake";
            final boolean adiosOn = KernelTuningHelper.isAdiosEnabled();
            final String zramAlgo = KernelTuningHelper.getZramAlgo();
            final boolean sceneAuto = SceneRulesHelper.isSceneAutoEnabled();
            final boolean allowDown = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_ALLOW_DOWNGRADE, "0"));
            final boolean allowMismatch = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_ALLOW_SIG_MISMATCH, "0"));
            final boolean disableSig = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_DISABLE_SIG_VERIFY, "0"));
            final boolean skipScan = InstallerHelper.isSkipInstallScanEnabled();
            final boolean skipCd = !"0".equals(PrivilegedHelper.getProp(PROP_SKIP_COUNTDOWN, "1"));
            final boolean freeform = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_FREEFORM_UNLIMITED, "0"));
            final boolean blur = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_FORCE_HIGH_BLUR, "0"));
            final boolean fastAb = "1".equals(PrivilegedHelper.getProp(NezhaProps.PROP_FAST_AUTO_BRIGHTNESS, "0"));
            final boolean aospSmooth = KernelTuningHelper.isAospSmoothEnabled();
            final boolean aospSmoothLtpo = KernelTuningHelper.isAospSmoothLtpoEnabled();
            final boolean aospTouchFeel = !"0".equals(PrivilegedHelper.getProp(NezhaProps.PROP_AOSP_TOUCH_FEEL, "1"));
            final boolean aospDirectLaunch = !"0".equals(PrivilegedHelper.getProp(NezhaProps.PROP_AOSP_DIRECT_LAUNCH, "1"));
            final boolean aospMemIo = KernelTuningHelper.isAospMemIoEnabled();
            final boolean cameraMute = MediaEyeHelper.isCameraShutterMuteEnabled();
            final boolean nightEyeComfort = MediaEyeHelper.isNightEyeComfortEnabled();
            final String colorMode = MediaEyeHelper.getSavedColorMode(this);
            final int nightTempIdx = MediaEyeHelper.nearestNightTempIndex(MediaEyeHelper.getNightDisplayTemp(this));
            final boolean extraDimOn = MediaEyeHelper.isExtraDimEnabled(this);
            final int extraDimIdx = MediaEyeHelper.nearestExtraDimIndex(MediaEyeHelper.getExtraDimLevel(this));
            final boolean btDisableAbsVol = MediaEyeHelper.isBtAbsoluteVolumeDisabled();
            final String speakerProfile = SpeakerAudioHelper.getSavedProfile();
            final String romVer = PrivilegedHelper.getProp("ro.nezha.rom.version", "2.8.0");
            final String romCtrlCode = PrivilegedHelper.getProp(PROP_RO_CTRL_VERSION_CODE, "");
            final String buildTs = PrivilegedHelper.getProp("ro.nezha.rom.build_ts", "");

            // 3. Single batched `su` call: verify root + auto-sync built-in boot scripts + read root-only nodes
            String batchCmd = "echo \"UID=$(id -u)\"\n"
                    + BootScriptSyncHelper.buildSyncShellSnippet(true)
                    + "echo \"ZRAM=$(cat " + KernelTuningHelper.ZRAM_STATUS_FILE + " 2>/dev/null || echo unknown)\"\n"
                    + "echo \"DFPS=$(cat " + DisplayRefreshHelper.MI_DISPLAY_DYNAMIC_FPS_PATH + " 2>/dev/null || echo -)\"\n"
                    + "if pm list packages -e " + JoyoseHelper.PKG + " 2>/dev/null | grep -qx 'package:" + JoyoseHelper.PKG + "'; then echo \"JOYOSE=1\"; "
                    + "elif (pm list packages -d " + JoyoseHelper.PKG + " 2>/dev/null; pm list packages -u " + JoyoseHelper.PKG + " 2>/dev/null) | grep -qx 'package:" + JoyoseHelper.PKG + "'; then echo \"JOYOSE=0\"; "
                    + "else echo \"JOYOSE=1\"; fi\n"
                    + "echo \"CAMLAB=$([ -f /sdcard/DCIM/Camera/lab_options_visible ] && echo 1 || echo 0)\"\n";
            SuExecutor.Result batchRes = SuExecutor.execRoot(batchCmd);

            boolean rootUidZero = false;
            String zramStatusRaw = "unknown";
            String dynFpsRaw = "-";
            boolean joyoseEnabledVal = true;
            boolean cameraLabVal = false;
            if (batchRes.ok && batchRes.stdout != null) {
                for (String line : batchRes.stdout.split("\\r?\\n")) {
                    String t = line.trim();
                    if ("UID=0".equals(t)) rootUidZero = true;
                    else if (t.startsWith("ZRAM=")) zramStatusRaw = t.substring(5).trim();
                    else if (t.startsWith("DFPS=")) dynFpsRaw = t.substring(5).trim();
                    else if ("JOYOSE=0".equals(t)) joyoseEnabledVal = false;
                    else if ("JOYOSE=1".equals(t)) joyoseEnabledVal = true;
                    else if ("CAMLAB=1".equals(t)) cameraLabVal = true;
                    else if ("CAMLAB=0".equals(t)) cameraLabVal = false;
                }
            }
            final boolean rootOk = rootUidZero;
            final boolean joyoseOn = joyoseEnabledVal;
            final boolean cameraLab = cameraLabVal;
            final String zramStatus = zramStatusRaw.isEmpty() ? "unknown" : zramStatusRaw;
            final String bootSyncSummary = rootOk ? BootScriptSyncHelper.parseSyncTag(batchRes.stdout) : "等待 Root 授權";
            final String minHz = PrivilegedHelper.getSetting(this, "system", "min_refresh_rate", "未設定");
            final String peakHz = PrivilegedHelper.getSetting(this, "system", "peak_refresh_rate", "未設定");
            final boolean multiWin = "1".equals(PrivilegedHelper.getSetting(this, "global", "force_resizable_activities", "0"));

            String localVcode = "";
            try {
                PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                localVcode = String.valueOf(pi.getLongVersionCode());
            } catch (Throwable ignored) {
            }
            final String appVcode = localVcode;
            final boolean cacheMismatch = !romCtrlCode.isEmpty() && !appVcode.isEmpty() && !romCtrlCode.equals(appVcode);
            final String dispSummary = "目前 min=" + minHz
                    + "Hz / peak=" + peakHz
                    + "Hz / dynamic_fps=" + (dynFpsRaw.isEmpty() ? "-" : dynFpsRaw);
            final String powerHeadline = (battLevel >= 0 ? (battLevel + "%") : "--%")
                    + " · " + String.format(Locale.US, "%.1f°C", battTemp);
            final float heroSweep = battLevel >= 0 ? Math.max(0.2f, battLevel / 100.0f) : 0.72f;
            final String heroMetrics = String.format(Locale.US, "%.1f°C", battTemp)
                    + "  |  " + (lock120 ? "120Hz" : ((aospSmooth && !aospSmoothLtpo) ? "60–120Hz" : "1–120Hz"))
                    + "  |  " + (battLevel >= 0 ? (battLevel + "%") : "--%");
            final String sceneDesc = com.nezha.control.scene.SmartSceneConfig.describeScene(smartSceneOn, activeScene);
            final String sceneSub = smartSceneOn
                    ? (bypass ? "旁路直供中" : ("腳本 " + bootSyncSummary))
                    : (rootOk ? "點下方卡片啟用" : "等待 Root 授權");
            final String sceneStatusLine = "目前運作檔位：" + sceneDesc
                    + " · 電池 " + powerHeadline
                    + "（僅遊戲時監聽溫度，待機 0 輪詢）";
            final String diag = "ROM v" + romVer + " | build_ts=" + (buildTs.isEmpty() ? "-" : buildTs)
                    + "\nprop control_code=" + (romCtrlCode.isEmpty() ? "-" : romCtrlCode)
                    + " | apk=" + appVcode
                    + "\nboot_scripts=" + bootSyncSummary
                    + "\n" + dispSummary
                    + "\nuclamp=" + (uclampSmooth ? "1" : "0")
                    + " | fps_unthrottle=" + (unlockFpsThrottle ? "1" : "0")
                    + " | relax_kill=" + (relaxBgKill ? "1" : "0")
                    + " | fast_ab=" + (fastAb ? "1" : "0")
                    + " | aosp_smooth=" + (aospSmooth ? "1" : "0")
                    + " (ltpo=" + (aospSmoothLtpo ? "1" : "0") + ")"
                    + " | touch_feel=" + (aospTouchFeel ? "1" : "0")
                    + " | direct_launch=" + (aospDirectLaunch ? "1" : "0")
                    + " | mem_io=" + (aospMemIo ? "1" : "0")
                    + " | color=" + colorMode
                    + " | extra_dim=" + (extraDimOn ? "1" : "0")
                    + " | bt_no_absvol=" + (btDisableAbsVol ? "1" : "0")
                    + " | speaker=" + speakerProfile
                    + "\nsmart_scene=" + (smartSceneOn ? "1" : "0")
                    + " | scene_thermal=" + (smartSceneThermalOn ? "1" : "0")
                    + " | active_scene=" + activeScene
                    + " | joyose=" + (joyoseOn ? "1" : "0")
                    + "\ntouch=" + touchRate + " wet=" + (touchWet ? "1" : "0") + " edge=" + touchEdge
                    + " | ring=" + ringMode
                    + "\nnet=" + ccMode + " qdisc=" + netQdisc + " cgnat=" + (cgnatOn ? "1" : "0")
                    + " ka=" + kaSec + " adios=" + (adiosOn ? "1" : "0")
                    + "\ndowngrade=" + (allowDown ? "1" : "0")
                    + " | sig_mismatch=" + (allowMismatch ? "1" : "0")
                    + " | sig_verify_off=" + (disableSig ? "1" : "0")
                    + "\nskip_countdown=" + (skipCd ? "1" : "0")
                    + " | safe_mode=" + (safeMode ? "1" : "0");

            mMainHandler.post(() -> {
                if (!isUiAlive()) return;
                mRootGranted = rootOk;
                mReadOnlyBanner.setVisibility(rootOk ? View.GONE : View.VISIBLE);
                mRootPillTv.setText(rootOk ? "Root 已授權" : "唯讀模式");
                mRootPillTv.setBackground(UiTheme.roundedRect(this, rootOk ? UiTheme.COLOR_GREEN : UiTheme.COLOR_RED, 999, 0));
                mRootPillTv.setTextColor(Color.WHITE);

                mSafeModePillTv.setText(safeMode ? "安全熔斷 ON" : "正常模式");
                mSafeModePillTv.setBackground(UiTheme.roundedRect(this, safeMode ? UiTheme.COLOR_RED : UiTheme.COLOR_BG_ELEVATED, 999, safeMode ? 0 : UiTheme.COLOR_BORDER));
                mSafeModePillTv.setTextColor(safeMode ? Color.WHITE : UiTheme.COLOR_TEXT_SECONDARY);

                mHeroRing.setStatus(
                        safeMode ? "安全熔斷" : (smartSceneOn ? sceneDesc : "日常省電"),
                        safeMode ? "已旁路 Hook" : sceneSub,
                        safeMode ? UiTheme.COLOR_RED : accentForScene(smartSceneOn ? activeScene : "normal"),
                        heroSweep
                );
                mHeroMetricsTv.setText(heroMetrics);
                mQtSmartScene.setActive(smartSceneOn, smartSceneOn ? sceneDesc : "已關閉");
                mQtAospSmooth.setActive(aospSmooth, aospSmooth ? (aospSmoothLtpo ? "LTPO 順滑中" : "60–120Hz") : "原廠模糊");
                mQtBypass.setActive(bypass, bypass ? "直供系統中" : (chargeLim > 0 ? ("上限 " + chargeLim + "%") : (alarmChargeOn ? "鬧鐘護電中" : "正常充電")));
                mQtGamingNet.setActive(gamingNetOn && "cake".equals(netQdisc), (gamingNetOn && "cake".equals(netQdisc)) ? "CAKE 加速中" : ("佇列 " + netQdisc));

                mBootScriptStatusTv.setText("ROM 內建 4 支開機腳本狀態：" + bootSyncSummary + "（三清刷機免接電腦自動部署）");
                mSmartSceneStatusTv.setText(sceneStatusLine);

                mPkgCacheBanner.setVisibility(cacheMismatch ? View.VISIBLE : View.GONE);
                if (cacheMismatch) {
                    mPkgCacheMsgTv.setText("偵測到 NezhaControl 版本不符（ROM=" + romCtrlCode + ", App=" + appVcode + "），建議清除 package_cache。");
                }

                mSyncingUi = true;
                mSwBypassCharge.setChecked(bypass);
                mSegChargeLimit.selectIndex(indexOfInt(CHARGE_LIMIT_VALUES, chargeLim, 0));
                mSwAlarmCharge.setChecked(alarmChargeOn);
                mSwTempAlert.setChecked(tempAlertOn);
                mSwUclampSmooth.setChecked(uclampSmooth);
                mSwUnlockFpsThrottle.setChecked(unlockFpsThrottle);
                mSwRelaxBgKill.setChecked(relaxBgKill);
                mSwAospTouchFeel.setChecked(aospTouchFeel);
                mSwAospDirectLaunch.setChecked(aospDirectLaunch);
                mSwAospMemIo.setChecked(aospMemIo);
                mSwSmartScene.setChecked(smartSceneOn);
                mSwSmartSceneThermal.setChecked(smartSceneThermalOn);
                mSwVideoRotate.setChecked(videoRotateOn);
                mSwGameBrightLock.setChecked(gameBrightLockOn);
                mSwGameBypassLink.setChecked(gameBypassLinkOn);
                mSwJoyose.setChecked(joyoseOn);
                mSwSceneAuto.setChecked(sceneAuto);

                mSegHz.selectIndex(lock120 ? 1 : 0);
                mDispStatusTv.setText(dispSummary + "\n" + DisplayRefreshHelper.LOW_BRIGHTNESS_NOTICE);
                mSwForceHighBlur.setChecked(blur);
                mSwFastAutoBrightness.setChecked(fastAb);
                mSwAospSmooth.setChecked(aospSmooth);
                mSwAospSmoothLtpo.setChecked(aospSmoothLtpo);
                mSwCameraLab.setChecked(cameraLab);
                mSwCameraMute.setChecked(cameraMute);
                mSwNightEyeComfort.setChecked(nightEyeComfort);
                mSegColorMode.selectIndex(indexOfStr(MediaEyeHelper.COLOR_MODES, colorMode, 0));
                mSegNightTemp.selectIndex(nightTempIdx);
                mSwExtraDim.setChecked(extraDimOn);
                mSegExtraDimLevel.selectIndex(extraDimIdx);
                mSwBtDisableAbsVol.setChecked(btDisableAbsVol);
                mSegSpeakerProfile.selectIndex(indexOfStr(SpeakerAudioHelper.PROFILES, speakerProfile, 0));
                mSegRing.selectIndex(indexOfStr(FocusRingHelper.MODES, ringMode, 0));
                mSegTouchRate.selectIndex(indexOfStr(
                        new String[]{TouchControlHelper.RATE_AUTO, TouchControlHelper.RATE_300, TouchControlHelper.RATE_ECO},
                        touchRate, 0
                ));
                mSwTouchWet.setChecked(touchWet);
                mSegTouchEdge.selectIndex(Math.max(0, Math.min(3, touchEdge)));

                mSwAllowDowngrade.setChecked(allowDown);
                mSwAllowSigMismatch.setChecked(allowMismatch);
                mSwDisableSigVerify.setChecked(disableSig);
                mSwSkipInstallScan.setChecked(skipScan);
                mSwSkipCountdown.setChecked(skipCd);
                mSwForceMultiWin.setChecked(multiWin);
                mSwFreeformLimit.setChecked(freeform);

                mSegCc.selectIndex("cubic".equals(ccMode) ? 1 : 0);
                mSwCgnat.setChecked(cgnatOn);
                mSegKeepalive.selectIndex(indexOfInt(KernelTuningHelper.KEEPALIVE_OPTIONS, kaSec, 0));
                mSegQdisc.selectIndex("fq".equals(netQdisc) ? 1 : 0);
                mSwAdios.setChecked(adiosOn);
                mSegZram.selectIndex(indexOfStr(KernelTuningHelper.ZRAM_ALGOS, zramAlgo, 0));
                mZramStatusTv.setText("ZRAM 早開機狀態：" + zramStatus);

                mSwSafeMode.setChecked(safeMode);
                mSyncingUi = false;

                mDiagTv.setText(diag);
            });
        });
    }

    private void addTwoColTileGrid(LinearLayout parent, List<Integer> indices) {
        for (int i = 0; i < indices.size(); i += 2) {
            final int idxA = indices.get(i);
            Button btnA = UiTheme.makePillButton(
                    this, "+ " + QS_TILE_LABELS[idxA], UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY
            );
            btnA.setOnClickListener(v -> com.nezha.control.tiles.TileHelper.requestPinTile(
                    this, QS_TILE_CLASSES[idxA], QS_TILE_LABELS[idxA], QS_TILE_ICONS[idxA]
            ));

            if (i + 1 < indices.size()) {
                final int idxB = indices.get(i + 1);
                Button btnB = UiTheme.makePillButton(
                        this, "+ " + QS_TILE_LABELS[idxB], UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY
                );
                btnB.setOnClickListener(v -> com.nezha.control.tiles.TileHelper.requestPinTile(
                        this, QS_TILE_CLASSES[idxB], QS_TILE_LABELS[idxB], QS_TILE_ICONS[idxB]
                ));
                parent.addView(makeTwoColRow(btnA, btnB));
            } else {
                View spacer = new View(this);
                parent.addView(makeTwoColRow(btnA, spacer));
            }
        }
    }

    private void applyQuickMode(String mode) {
        if (!requireRootOrWarn()) return;
        mExecutor.execute(() -> {
            OpResult r = QuickModeHelper.applyMode(getApplicationContext(), mode);
            mMainHandler.post(() -> {
                if (!isUiAlive()) return;
                Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                refreshAllStatesAsync();
            });
        });
    }

    private static int accentForScene(String scene) {
        if ("game".equals(scene)) return UiTheme.COLOR_AMBER;
        if ("game_cool".equals(scene) || "game_protect".equals(scene) || "camera".equals(scene)) {
            return UiTheme.COLOR_GREEN;
        }
        if ("video".equals(scene)) return UiTheme.COLOR_CYAN;
        if ("social".equals(scene)) return Color.parseColor("#A78BFA");
        return UiTheme.COLOR_ACCENT;
    }

    /**
     * Pure external launcher for Play Integrity verification (SPIC / YASNAC / Play Store).
     * Performs zero certificate or attestation interception.
     */
    private void openPlayIntegrityChecker() {
        String[] pkgs = {
                "gr.nikolasspyr.integritycheck",
                "com.henrikherzig.playintegritychecker",
                "com.android.vending"
        };
        for (String pkg : pkgs) {
            try {
                Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(launch);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            startActivity(new Intent(
                    Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://play.google.com/store/apps/details?id=gr.nikolasspyr.integritycheck")
            ));
        } catch (Throwable ignored) {
            Toast.makeText(this, "找不到 Play Integrity 檢查工具或 Play 商店", Toast.LENGTH_SHORT).show();
        }
    }
}
