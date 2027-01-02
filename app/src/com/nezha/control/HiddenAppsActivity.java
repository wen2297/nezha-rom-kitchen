package com.nezha.control;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 100% ROM-Native Hidden App Space Activity (backed by services.jar AppsFilterBase hook,
 * zero LSPosed).
 *
 * Only user-downloaded third-party apps can be hidden; NezhaControl itself always
 * remains exempt so hidden apps can be launched cleanly right from this space.
 */
public class HiddenAppsActivity extends Activity {

    private static final int REQ_DEVICE_CREDENTIAL = 3170;

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final List<HiddenAppsHelper.UserAppItem> mUserApps = new ArrayList<>();
    private HiddenAppsHelper.HideConfig mConfig = new HiddenAppsHelper.HideConfig();

    private boolean mSyncingUi = false;
    private boolean mUnlocked = false;
    private String mQuery = "";

    private LinearLayout mRootLayout;
    private Switch mSwMasterEnable;
    private Switch mSwSpaceLock;
    private Switch mSwPlayStore;
    private Switch mSwLauncher;
    private Switch mSwSystemApps;
    private Switch mSwThirdParty;
    private Switch mSwGms;
    private TextView mSummaryTv;
    private LinearLayout mAppsContainer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        mRootLayout = new LinearLayout(this);
        mRootLayout.setOrientation(LinearLayout.VERTICAL);
        mRootLayout.setBackgroundColor(UiTheme.COLOR_BG_PAGE);
        mRootLayout.setFitsSystemWindows(true);

        mRootLayout.addView(UiTheme.makeTopBar(this, "隱藏應用空間（ROM 原生零外掛）", this::finish));

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = UiTheme.dp(this, 14);
        body.setPadding(p, p, p, p);

        // Card 1: Master Switch, Space Lock & Target Scope Switches
        LinearLayout ctrlCard = UiTheme.makeCard(this);
        ctrlCard.addView(UiTheme.makeSectionHeader(this, "隱藏引擎與隱身範圍控制"));

        mSwMasterEnable = UiTheme.makeSwitchRow(
                this, ctrlCard,
                "啟用 ROM 原生隱藏引擎",
                "即時透過 services.jar AppsFilterBase 過濾套件可見性（核心系統與自查永不攔截）",
                true
        );
        mSwMasterEnable.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleMasterAsync(checked);
        });

        mSwSpaceLock = UiTheme.makeSwitchRow(
                this, ctrlCard,
                "進入空間時啟用指紋／密碼鎖",
                "使用系統裝置憑證驗證（未設螢幕鎖時自動提示）",
                false
        );
        mSwSpaceLock.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) toggleSpaceLockAsync(checked);
        });

        ctrlCard.addView(UiTheme.makeDivider(this));

        mSwPlayStore = UiTheme.makeSwitchRow(
                this, ctrlCard,
                "對 Play 商店隱藏 (com.android.vending)",
                "預設開啟：Play 商店不會偵測或提示更新已隱藏 App",
                true
        );
        mSwPlayStore.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) { mConfig.hideFromPlayStore = checked; saveConfigAsync(); }
        });

        mSwLauncher = UiTheme.makeSwitchRow(
                this, ctrlCard,
                "對桌面與抽屜隱藏",
                "預設開啟：隱藏 com.miui.home / 全域桌面圖示",
                true
        );
        mSwLauncher.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) { mConfig.hideFromLauncher = checked; saveConfigAsync(); }
        });

        mSwSystemApps = UiTheme.makeSwitchRow(
                this, ctrlCard,
                "對非核心系統與掃描 App 隱藏",
                "預設開啟：對小米應用商店、安全掃描與分析等隱藏（保留設定／權限／安裝器運作）",
                true
        );
        mSwSystemApps.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) { mConfig.hideFromSystemApps = checked; saveConfigAsync(); }
        });

        mSwThirdParty = UiTheme.makeSwitchRow(
                this, ctrlCard,
                "對其他所有第三方 App 隱藏",
                "預設開啟：防止其他 App 探測已安裝列表",
                true
        );
        mSwThirdParty.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) { mConfig.hideFromThirdParty = checked; saveConfigAsync(); }
        });

        mSwGms = UiTheme.makeSwitchRow(
                this, ctrlCard,
                "對 Google 服務 (GMS / GSF) 隱藏",
                "⚠ 預設關閉：開啟後可能影響該隱藏 App 的 Google 登入或推播通知",
                false
        );
        mSwGms.setOnCheckedChangeListener((b, checked) -> {
            if (!mSyncingUi) { mConfig.hideFromGms = checked; saveConfigAsync(); }
        });

        ctrlCard.addView(UiTheme.makeDivider(this));

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        Button applyRefreshBtn = UiTheme.makePillButton(this, "立即刷新桌面與 Play 商店", UiTheme.COLOR_ACCENT, Color.WHITE);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f);
        arLp.rightMargin = UiTheme.dp(this, 6);
        applyRefreshBtn.setLayoutParams(arLp);
        applyRefreshBtn.setOnClickListener(v -> applyAndRefreshAsync());
        btnRow.addView(applyRefreshBtn);

        Button unhideAllBtn = UiTheme.makePillButton(this, "一鍵解除全部隱藏", UiTheme.COLOR_RED, Color.WHITE);
        unhideAllBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        unhideAllBtn.setOnClickListener(v -> unhideAllAsync());
        btnRow.addView(unhideAllBtn);
        ctrlCard.addView(btnRow);

        body.addView(ctrlCard);

        // Card 1.5: Wave 3 Selective Caller Rules (HMA-style per-caller hiding)
        LinearLayout callerCard = UiTheme.makeCard(this);
        callerCard.addView(UiTheme.makeSectionHeader(this, "選擇性隱藏規則組（類 HMA · 依查詢方隱藏）"));

        TextView boundaryTv = new TextView(this);
        boundaryTv.setText(
                "例：讓 KernelSU / Termux 照常顯示在桌面，但當指定銀行或遊戲 App 查詢時隱藏。\n"
                        + "⚠ 技術邊界：純 Java AppsFilterBase 過濾僅遮蔽套件管理查詢；"
                        + "若對方改用底層 syscall 或掃描 /sdcard/Android/data/ 目錄名稱，純 ROM Java 層無法攔截。\n"
                        + "提示：儲存後會自動遞增 hide_apps_ver 即時生效，建議同時清除受限 App 快取。"
        );
        boundaryTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        boundaryTv.setTextSize(11.5f);
        boundaryTv.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        callerCard.addView(boundaryTv);

        Button callerBtn = UiTheme.makePillButton(this, "新增／管理選擇性隱藏規則組", UiTheme.COLOR_ACCENT, Color.WHITE);
        callerBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        callerBtn.setOnClickListener(v -> showCallerRuleEditorDialog());
        callerCard.addView(callerBtn);
        body.addView(callerCard);

        // Card 2: Third-party User Apps Selection & Direct Launch
        LinearLayout listCard = UiTheme.makeCard(this);
        listCard.addView(UiTheme.makeSectionHeader(this, "已下載第三方 App 空間（系統核心永不可隱藏）"));

        mSummaryTv = new TextView(this);
        mSummaryTv.setText("正在載入已下載第三方 App...");
        mSummaryTv.setTextColor(UiTheme.COLOR_ACCENT);
        mSummaryTv.setTextSize(12f);
        mSummaryTv.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        listCard.addView(mSummaryTv);

        EditText searchEt = new EditText(this);
        searchEt.setHint("搜尋第三方 App 名稱或套件名...");
        searchEt.setHintTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        searchEt.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        searchEt.setSingleLine(true);
        searchEt.setBackground(UiTheme.roundedRect(this, UiTheme.COLOR_BG_ELEVATED, 10, UiTheme.COLOR_BORDER));
        searchEt.setPadding(UiTheme.dp(this, 12), UiTheme.dp(this, 8), UiTheme.dp(this, 12), UiTheme.dp(this, 8));
        searchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                mQuery = s != null ? s.toString().trim().toLowerCase(Locale.US) : "";
                renderAppsList();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        listCard.addView(searchEt);

        mAppsContainer = new LinearLayout(this);
        mAppsContainer.setOrientation(LinearLayout.VERTICAL);
        mAppsContainer.setPadding(0, UiTheme.dp(this, 8), 0, 0);
        listCard.addView(mAppsContainer);

        body.addView(listCard);
        scroll.addView(body);
        mRootLayout.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(mRootLayout);

        maybeAuthenticateAndLoad();
    }

    @SuppressWarnings("deprecation")
    private void maybeAuthenticateAndLoad() {
        boolean lockOn = HiddenAppsHelper.isSpaceLockEnabled();
        if (!lockOn) {
            mUnlocked = true;
            loadDataAsync();
            return;
        }
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (km != null && km.isDeviceSecure()) {
                Intent auth = km.createConfirmDeviceCredentialIntent("解鎖隱藏應用空間", "請驗證指紋或螢幕鎖密碼以進入");
                if (auth != null) {
                    mRootLayout.setVisibility(View.INVISIBLE);
                    startActivityForResult(auth, REQ_DEVICE_CREDENTIAL);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
        mUnlocked = true;
        loadDataAsync();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_DEVICE_CREDENTIAL) {
            if (resultCode == RESULT_OK) {
                mUnlocked = true;
                mRootLayout.setVisibility(View.VISIBLE);
                loadDataAsync();
            } else {
                Toast.makeText(this, "驗證未通過，已退出隱藏空間", Toast.LENGTH_SHORT).show();
                finish();
            }
        }
    }

    @Override
    protected void onDestroy() {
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

    private void loadDataAsync() {
        if (!mUnlocked) return;
        mExecutor.execute(() -> {
            final boolean master = HiddenAppsHelper.isHideEnabled();
            final boolean lock = HiddenAppsHelper.isSpaceLockEnabled();
            final HiddenAppsHelper.HideConfig cfg = HiddenAppsHelper.readConfig(this);
            final List<HiddenAppsHelper.UserAppItem> apps = HiddenAppsHelper.listThirdPartyUserApps(this);

            Collections.sort(apps, (a, b) -> {
                boolean ah = cfg.hiddenPkgs.contains(a.packageName);
                boolean bh = cfg.hiddenPkgs.contains(b.packageName);
                if (ah != bh) return ah ? -1 : 1;
                return a.label.compareToIgnoreCase(b.label);
            });

            runUi(() -> {
                mSyncingUi = true;
                try {
                    mConfig = cfg;
                    mSwMasterEnable.setChecked(master);
                    mSwSpaceLock.setChecked(lock);
                    mSwPlayStore.setChecked(cfg.hideFromPlayStore);
                    mSwLauncher.setChecked(cfg.hideFromLauncher);
                    mSwSystemApps.setChecked(cfg.hideFromSystemApps);
                    mSwThirdParty.setChecked(cfg.hideFromThirdParty);
                    mSwGms.setChecked(cfg.hideFromGms);
                    mUserApps.clear();
                    mUserApps.addAll(apps);
                    renderAppsList();
                } finally {
                    mSyncingUi = false;
                }
            });
        });
    }

    private void renderAppsList() {
        mAppsContainer.removeAllViews();
        mSummaryTv.setText("已隱藏 " + mConfig.hiddenPkgs.size() + " 個第三方 App（共掃描 " + mUserApps.size() + " 個使用者已下載 App）");

        int shown = 0;
        for (HiddenAppsHelper.UserAppItem item : mUserApps) {
            if (!mQuery.isEmpty()
                    && !item.label.toLowerCase(Locale.US).contains(mQuery)
                    && !item.packageName.toLowerCase(Locale.US).contains(mQuery)) {
                continue;
            }
            final boolean hidden = mConfig.hiddenPkgs.contains(item.packageName);

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(UiTheme.roundedRect(this, UiTheme.COLOR_BG_ELEVATED, 12,
                    hidden ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_BORDER));
            int pad = UiTheme.dp(this, 10);
            card.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            cLp.bottomMargin = UiTheme.dp(this, 8);
            card.setLayoutParams(cLp);

            LinearLayout topRow = new LinearLayout(this);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout infoCol = new LinearLayout(this);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            infoCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView nameTv = new TextView(this);
            nameTv.setText(item.label + (hidden ? "  [已隱藏]" : ""));
            nameTv.setTextColor(hidden ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_TEXT_PRIMARY);
            nameTv.setTextSize(14f);
            nameTv.setTypeface(Typeface.DEFAULT_BOLD);
            infoCol.addView(nameTv);

            TextView pkgTv = new TextView(this);
            pkgTv.setText(item.packageName);
            pkgTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
            pkgTv.setTextSize(11.5f);
            infoCol.addView(pkgTv);

            topRow.addView(infoCol);

            if (hidden) {
                Button launchBtn = UiTheme.makePillButton(this, "直接啟動", UiTheme.COLOR_GREEN, Color.WHITE);
                launchBtn.setTextSize(11.5f);
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                );
                lLp.rightMargin = UiTheme.dp(this, 8);
                launchBtn.setLayoutParams(lLp);
                launchBtn.setOnClickListener(v -> launchHiddenApp(item.packageName));
                topRow.addView(launchBtn);
            }

            Switch hideSw = new Switch(this);
            hideSw.setChecked(hidden);
            hideSw.setOnCheckedChangeListener((b, checked) -> {
                if (checked) mConfig.hiddenPkgs.add(item.packageName);
                else mConfig.hiddenPkgs.remove(item.packageName);
                saveConfigAndRerender();
            });
            topRow.addView(hideSw);

            card.addView(topRow);
            mAppsContainer.addView(card);
            if (++shown >= 120) break;
        }
    }

    private void launchHiddenApp(String pkg) {
        try {
            Intent launchIntent = getPackageManager().getLaunchIntentForPackage(pkg);
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(launchIntent);
            } else {
                Toast.makeText(this, "此套件無可啟動主畫面 Activity：" + pkg, Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            Toast.makeText(this, "啟動失敗：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void toggleMasterAsync(boolean enable) {
        mExecutor.execute(() -> {
            boolean ok = HiddenAppsHelper.setHideEnabled(enable);
            HiddenAppsHelper.applyAndRefreshViews();
            runUi(() -> Toast.makeText(this, ok ? (enable ? "已啟用隱藏引擎" : "已暫停隱藏引擎") : "設定失敗", Toast.LENGTH_SHORT).show());
        });
    }

    private void toggleSpaceLockAsync(boolean enable) {
        mExecutor.execute(() -> {
            boolean ok = HiddenAppsHelper.setSpaceLockEnabled(enable);
            runUi(() -> Toast.makeText(this, ok ? (enable ? "已開啟空間驗證鎖" : "已關閉空間驗證鎖") : "設定失敗", Toast.LENGTH_SHORT).show());
        });
    }

    private void saveConfigAsync() {
        final HiddenAppsHelper.HideConfig snapshot = copyConfig(mConfig);
        mExecutor.execute(() -> {
            boolean ok = HiddenAppsHelper.saveConfig(this, snapshot);
            runUi(() -> {
                if (!ok) Toast.makeText(this, "寫入隱藏設定失敗", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void saveConfigAndRerender() {
        final HiddenAppsHelper.HideConfig snapshot = copyConfig(mConfig);
        renderAppsList();
        mExecutor.execute(() -> {
            boolean ok = HiddenAppsHelper.saveConfig(this, snapshot);
            runUi(() -> Toast.makeText(this,
                    ok ? "已更新隱藏清單（點擊上方按鈕立即刷新桌面與 Play 商店）" : "寫入失敗",
                    Toast.LENGTH_SHORT).show());
        });
    }

    private void applyAndRefreshAsync() {
        final HiddenAppsHelper.HideConfig snapshot = copyConfig(mConfig);
        mExecutor.execute(() -> {
            HiddenAppsHelper.saveConfig(this, snapshot);
            boolean ok = HiddenAppsHelper.applyAndRefreshViews();
            runUi(() -> Toast.makeText(this,
                    ok ? "已套用隱藏設定並重整桌面 / Play 商店快取" : "刷新指令回傳異常",
                    Toast.LENGTH_SHORT).show());
        });
    }

    private void unhideAllAsync() {
        mConfig.hiddenPkgs.clear();
        renderAppsList();
        mExecutor.execute(() -> {
            boolean ok = HiddenAppsHelper.unhideAllAndRefresh(this);
            runUi(() -> Toast.makeText(this,
                    ok ? "已解除全部隱藏並刷新桌面與 Play 商店" : "操作失敗",
                    Toast.LENGTH_SHORT).show());
        });
    }

    private void showCallerRuleEditorDialog() {
        if (mUserApps.isEmpty()) {
            Toast.makeText(this, "尚未載入第三方 App 清單", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] callerLabels = new String[mUserApps.size()];
        for (int i = 0; i < mUserApps.size(); i++) {
            HiddenAppsHelper.UserAppItem it = mUserApps.get(i);
            int cnt = mConfig.callerRules.containsKey(it.packageName)
                    ? mConfig.callerRules.get(it.packageName).size()
                    : 0;
            callerLabels[i] = it.label + " (" + it.packageName + ")" + (cnt > 0 ? (" [" + cnt + "條]") : "");
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("選擇受限的查詢方 App（銀行／遊戲）")
                .setItems(callerLabels, (d, idx) -> showTargetsForCallerDialog(mUserApps.get(idx)))
                .setNegativeButton("取消", null)
                .show();
    }

    private void showTargetsForCallerDialog(HiddenAppsHelper.UserAppItem caller) {
        java.util.LinkedHashSet<String> candidatePkgs = new java.util.LinkedHashSet<>(HiddenAppsHelper.DEFAULT_ROOT_TOOL_PKGS);
        for (HiddenAppsHelper.UserAppItem it : mUserApps) {
            if (!it.packageName.equals(caller.packageName)) {
                candidatePkgs.add(it.packageName);
            }
        }
        final String[] targetArr = candidatePkgs.toArray(new String[0]);
        final boolean[] checked = new boolean[targetArr.length];
        java.util.Set<String> existing = mConfig.callerRules.get(caller.packageName);
        for (int i = 0; i < targetArr.length; i++) {
            checked[i] = existing != null && existing.contains(targetArr[i]);
        }

        new android.app.AlertDialog.Builder(this)
                .setTitle("對「" + caller.label + "」隱藏以下目標")
                .setMultiChoiceItems(targetArr, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setNeutralButton("一鍵帶入常用 Root 工具鏈", (d, w) -> {
                    java.util.Set<String> next = mConfig.callerRules.computeIfAbsent(
                            caller.packageName, k -> new java.util.LinkedHashSet<>()
                    );
                    for (String rootPkg : HiddenAppsHelper.DEFAULT_ROOT_TOOL_PKGS) {
                        if (!rootPkg.equals(caller.packageName)) {
                            next.add(rootPkg);
                        }
                    }
                    saveConfigAsync();
                    Toast.makeText(this, "已為 " + caller.label + " 帶入常用 Root 工具鏈並即時重載", Toast.LENGTH_LONG).show();
                })
                .setPositiveButton("儲存規則", (d, w) -> {
                    java.util.Set<String> next = new java.util.LinkedHashSet<>();
                    for (int i = 0; i < targetArr.length; i++) {
                        if (checked[i]) next.add(targetArr[i]);
                    }
                    if (next.isEmpty()) mConfig.callerRules.remove(caller.packageName);
                    else mConfig.callerRules.put(caller.packageName, next);
                    saveConfigAsync();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static HiddenAppsHelper.HideConfig copyConfig(HiddenAppsHelper.HideConfig src) {
        HiddenAppsHelper.HideConfig copy = new HiddenAppsHelper.HideConfig();
        copy.hiddenPkgs.addAll(src.hiddenPkgs);
        for (java.util.Map.Entry<String, java.util.Set<String>> e : src.callerRules.entrySet()) {
            copy.callerRules.put(e.getKey(), new java.util.LinkedHashSet<>(e.getValue()));
        }
        copy.hideFromPlayStore = src.hideFromPlayStore;
        copy.hideFromLauncher = src.hideFromLauncher;
        copy.hideFromSystemApps = src.hideFromSystemApps;
        copy.hideFromThirdParty = src.hideFromThirdParty;
        copy.hideFromGms = src.hideFromGms;
        return copy;
    }
}
