package com.nezha.control;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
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
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Unified Single-App Rule Manager (NezhaControl v2.5.0).
 *
 * Prioritizes user-installed apps. Tap any app to manage on one screen:
 *   1. ROM-native hide toggle (HiddenAppsHelper; ready for Wave 3 selective rules)
 *   2. Screenshot bypass whitelist toggle (NezhaProps ss_list_cnt / ss_list_0..N)
 *   3. Game Mode performance/standard + high-refresh toggle (GameBoostHelper)
 *   4. Device spoof jump (SpoofManagerActivity)
 *   5. One-tap `pm compile -m speed-profile -f <pkg>` + live ART status display
 */
public class AppRulesActivity extends Activity {

    private static final class AppEntry {
        final String label;
        final String pkg;
        final boolean isSystem;

        AppEntry(String label, String pkg, boolean isSystem) {
            this.label = label;
            this.pkg = pkg;
            this.isSystem = isSystem;
        }
    }

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private LinearLayout mListContainer;
    private TextView mCountTv;
    private List<AppEntry> mAllApps = new ArrayList<>();
    private String mQuery = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);
        int p = UiKit.dp(this, 12);
        root.setPadding(p, p, p, p);

        TextView header = new TextView(this);
        header.setText("單一 App 規則管理（點選任一 App 整合設定）");
        header.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        header.setTextSize(16f);
        root.addView(header);

        mCountTv = new TextView(this);
        mCountTv.setText("正在載入已安裝 App（優先顯示使用者下載 App）...");
        mCountTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        mCountTv.setTextSize(12f);
        mCountTv.setPadding(0, UiKit.dp(this, 2), 0, UiKit.dp(this, 8));
        root.addView(mCountTv);

        LinearLayout sceneBar = UiKit.makeCard(this);
        Switch swSceneMaster = UiKit.addSwitchRow(
                this, sceneBar,
                "事件驅動場景自動檔位 (scene_auto_enable)",
                "預設關閉；設好遊戲／相機規則後再開啟，離開自動還原 LTPO 1Hz 與 standard（零輪詢）",
                false
        );
        mExecutor.execute(() -> {
            final boolean on = SceneRulesHelper.isSceneAutoEnabled();
            mMain.post(() -> swSceneMaster.setChecked(on));
        });
        swSceneMaster.setOnCheckedChangeListener((b, checked) -> mExecutor.execute(() -> {
            SceneRulesHelper.setSceneAutoEnabled(checked);
            mMain.post(() -> Toast.makeText(
                    this,
                    checked ? "已啟用場景自動檔位" : "已關閉場景自動檔位",
                    Toast.LENGTH_SHORT
            ).show());
        }));
        root.addView(sceneBar);

        EditText search = new EditText(this);
        search.setHint("搜尋 App 名稱或套件名稱...");
        search.setSingleLine(true);
        search.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        search.setHintTextColor(UiKit.COLOR_TEXT_SECONDARY);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                mQuery = s == null ? "" : s.toString().trim().toLowerCase(Locale.US);
                renderFilteredList();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        root.addView(search);

        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));
        mListContainer = new LinearLayout(this);
        mListContainer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(mListContainer);
        root.addView(sv);

        setContentView(root);
        loadAppsAsync();
    }

    @Override
    protected void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void loadAppsAsync() {
        mExecutor.execute(() -> {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(0);
            List<AppEntry> userApps = new ArrayList<>();
            List<AppEntry> sysApps = new ArrayList<>();
            for (ApplicationInfo ai : installed) {
                if (ai == null || ai.packageName == null || ai.packageName.equals(getPackageName())) {
                    continue;
                }
                boolean isSys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                String lbl = String.valueOf(pm.getApplicationLabel(ai));
                AppEntry entry = new AppEntry(lbl, ai.packageName, isSys);
                if (isSys) sysApps.add(entry);
                else userApps.add(entry);
            }
            Collections.sort(userApps, (a, b) -> a.label.compareToIgnoreCase(b.label));
            Collections.sort(sysApps, (a, b) -> a.label.compareToIgnoreCase(b.label));

            List<AppEntry> combined = new ArrayList<>(userApps.size() + sysApps.size());
            combined.addAll(userApps);
            combined.addAll(sysApps);
            mMain.post(() -> {
                mAllApps = combined;
                mCountTv.setText("使用者 App：" + userApps.size() + " · 系統 App：" + sysApps.size());
                renderFilteredList();
            });
        });
    }

    private void renderFilteredList() {
        mListContainer.removeAllViews();
        int shown = 0;
        for (AppEntry e : mAllApps) {
            if (!mQuery.isEmpty()
                    && !e.label.toLowerCase(Locale.US).contains(mQuery)
                    && !e.pkg.toLowerCase(Locale.US).contains(mQuery)) {
                continue;
            }
            LinearLayout card = UiKit.makeCard(this);
            TextView title = new TextView(this);
            title.setText(e.label + (e.isSystem ? " [系統]" : ""));
            title.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
            title.setTextSize(14f);
            card.addView(title);

            TextView sub = new TextView(this);
            sub.setText(e.pkg);
            sub.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
            sub.setTextSize(11.5f);
            card.addView(sub);

            card.setOnClickListener(v -> openAppRuleDialog(e));
            mListContainer.addView(card);
            shown++;
            if (shown >= 120) break;
        }
    }

    private void openAppRuleDialog(AppEntry entry) {
        mExecutor.execute(() -> {
            final HiddenAppsHelper.HideConfig hideCfg = HiddenAppsHelper.readConfig(this);
            final boolean isHidden = hideCfg.hiddenPkgs.contains(entry.pkg);
            final boolean hasCallerRootHide = hideCfg.callerRules.containsKey(entry.pkg)
                    && !hideCfg.callerRules.get(entry.pkg).isEmpty();
            final Set<String> ssList = NezhaProps.readScreenshotPackageList();
            final boolean isSsWhite = ssList.contains(entry.pkg);
            final Set<String> gameList = GameBoostHelper.readGameList(this);
            final boolean isGamePerf = gameList.contains(entry.pkg);
            final SceneRulesHelper.SceneRule sceneRule = SceneRulesHelper.getRuleForPackage(this, entry.pkg);
            final ArtOptimizerHelper.CoreArtStatus artStatus = readSingleAppArt(entry.pkg);

            mMain.post(() -> showRuleEditorDialog(entry, isHidden, hasCallerRootHide, isSsWhite, isGamePerf, sceneRule, artStatus));
        });
    }

    private ArtOptimizerHelper.CoreArtStatus readSingleAppArt(String pkg) {
        SuExecutor.Result res = SuExecutor.execRoot("dumpsys package dexopt 2>/dev/null");
        if (!res.ok || res.stdout == null) {
            return new ArtOptimizerHelper.CoreArtStatus(pkg, pkg, ArtOptimizerHelper.STATUS_NO_RECORD, "", "none");
        }
        return ArtOptimizerHelper.parseDumpsysDexoptForPackage(res.stdout, pkg, pkg);
    }

    private void showRuleEditorDialog(
            AppEntry entry,
            boolean isHidden,
            boolean hasCallerRootHide,
            boolean isSsWhite,
            boolean isGamePerf,
            SceneRulesHelper.SceneRule sceneRule,
            ArtOptimizerHelper.CoreArtStatus artStatus
    ) {
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = UiKit.dp(this, 14);
        body.setPadding(p, p, p, p);

        TextView artTv = new TextView(this);
        artTv.setText("ART 狀態：" + artStatus.compilerFilter
                + (artStatus.reason.isEmpty() ? "" : (" (" + artStatus.reason + ")")));
        artTv.setTextColor(UiKit.COLOR_CYAN);
        artTv.setTextSize(12.5f);
        artTv.setPadding(0, 0, 0, UiKit.dp(this, 8));
        body.addView(artTv);

        Switch swHide = UiKit.addSwitchRow(this, body, "全域隱藏（桌面／商店／第三方）", "加入 hidden_pkgs", isHidden);
        Switch swCallerHide = UiKit.addSwitchRow(this, body, "選擇性隱藏常用 Root 工具鏈", "此 App 查詢時隱藏 KernelSU / Termux / hkf / Magisk", hasCallerRootHide);
        Switch swSs = UiKit.addSwitchRow(this, body, "允許截圖白名單 (ss_list)", "同步更新 persist.sys.nezha.ss_list_*", isSsWhite);
        Switch swGame = UiKit.addSwitchRow(this, body, "遊戲效能模式清單", "cmd game mode performance（退出即還原）", isGamePerf);

        body.addView(UiKit.makeDivider(this));
        TextView scHdr = new TextView(this);
        scHdr.setText("進入時自動套用場景檔位（離開自動還原 LTPO 1Hz / standard）");
        scHdr.setTextColor(UiKit.COLOR_CYAN);
        scHdr.setTextSize(12f);
        scHdr.setPadding(0, UiKit.dp(this, 6), 0, UiKit.dp(this, 4));
        body.addView(scHdr);

        Switch swSc120 = UiKit.addSwitchRow(this, body, "自動切換 120Hz 防降幀", "離開自動切回 LTPO 1Hz", sceneRule.high120);
        Switch swScPerf = UiKit.addSwitchRow(this, body, "自動啟用 game mode performance", "離開自動切回 standard", sceneRule.gamePerf);
        Switch swScBypass = UiKit.addSwitchRow(this, body, "插電時自動開啟旁路供電", "僅於插電且有硬體節點時生效", sceneRule.bypassCharge);
        Switch swScCreative = UiKit.addSwitchRow(this, body, "自動啟用創作拍攝模式", "勿擾＋常亮 10 分鐘（離開還原）", sceneRule.creativeMode);

        Button spoofBtn = UiKit.makePillButton(this, "開啟機型模擬管理 (SpoofManager)", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_CYAN);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.topMargin = UiKit.dp(this, 8);
        spoofBtn.setLayoutParams(spLp);
        spoofBtn.setOnClickListener(v -> startActivity(new Intent(this, SpoofManagerActivity.class)));
        body.addView(spoofBtn);

        Button compileBtn = UiKit.makePillButton(this, "立即編譯 ART (speed-profile -f)", UiKit.COLOR_GREEN, Color.WHITE);
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cpLp.topMargin = UiKit.dp(this, 8);
        compileBtn.setLayoutParams(cpLp);
        compileBtn.setOnClickListener(v -> {
            Toast.makeText(this, "正在背景編譯 " + entry.pkg + "...", Toast.LENGTH_SHORT).show();
            mExecutor.execute(() -> {
                SuExecutor.Result r = SuExecutor.execRoot(
                        "pm compile -m speed-profile -f " + SuExecutor.shellQuote(entry.pkg),
                        60_000L
                );
                mMain.post(() -> Toast.makeText(
                        this,
                        r.ok ? ("編譯完成：" + entry.label) : ("編譯失敗：" + r.stderr),
                        Toast.LENGTH_LONG
                ).show());
            });
        });
        body.addView(compileBtn);

        sv.addView(body);

        new AlertDialog.Builder(this)
                .setTitle(entry.label + "\n" + entry.pkg)
                .setView(sv)
                .setPositiveButton("儲存規則", (d, w) -> mExecutor.execute(() -> {
                    boolean nextHide = swHide.isChecked();
                    boolean nextCallerHide = swCallerHide.isChecked();
                    boolean nextSs = swSs.isChecked();
                    boolean nextGame = swGame.isChecked();
                    SceneRulesHelper.SceneRule nextScene = new SceneRulesHelper.SceneRule(
                            swSc120.isChecked(),
                            swScPerf.isChecked(),
                            swScBypass.isChecked(),
                            swScCreative.isChecked()
                    );

                    HiddenAppsHelper.HideConfig hc = HiddenAppsHelper.readConfig(this);
                    if (nextHide) hc.hiddenPkgs.add(entry.pkg);
                    else hc.hiddenPkgs.remove(entry.pkg);
                    if (nextCallerHide) {
                        java.util.Set<String> t = hc.callerRules.computeIfAbsent(
                                entry.pkg, k -> new java.util.LinkedHashSet<>()
                        );
                        for (String rp : HiddenAppsHelper.DEFAULT_ROOT_TOOL_PKGS) {
                            if (!rp.equals(entry.pkg)) t.add(rp);
                        }
                    } else {
                        hc.callerRules.remove(entry.pkg);
                    }
                    HiddenAppsHelper.saveConfig(this, hc);

                    Set<String> ss = NezhaProps.readScreenshotPackageList();
                    if (nextSs) ss.add(entry.pkg);
                    else ss.remove(entry.pkg);
                    NezhaProps.writeScreenshotPackageList(ss);

                    Set<String> gl = GameBoostHelper.readGameList(this);
                    if (nextGame) gl.add(entry.pkg);
                    else gl.remove(entry.pkg);
                    GameBoostHelper.saveGameList(this, gl);
                    SuExecutor.execRoot("cmd game mode " + (nextGame ? "performance " : "standard ") + SuExecutor.shellQuote(entry.pkg));

                    SceneRulesHelper.setRuleForPackage(this, entry.pkg, nextScene);

                    mMain.post(() -> Toast.makeText(this, "已儲存 " + entry.label + " 的整合規則", Toast.LENGTH_SHORT).show());
                }))
                .setNegativeButton("取消", null)
                .show();
    }
}
