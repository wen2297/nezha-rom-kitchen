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
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Unified Single-App Rule Manager (NezhaControl v2.7.0 / UiTheme OLED Dark).
 *
 * Horizontal quick-filter pills: 全部 / 遊戲 / 台灣金融 / 已隱藏 / 已斷網 / 已改語系 / 已改圖形
 * Per-App editor uses 4 collapsible sections:
 *   1. 基礎防護與保活 (default expanded)
 *   2. 獨立斷網防火牆 NEZHA_FW (default expanded)
 *   3. 隱私權限細管 AppOps (collapsed)
 *   4. 進階覆寫 Per-App 語系 & Vulkan/ANGLE (collapsed)
 */
public class AppRulesActivity extends Activity {

    private static final int FILTER_ALL = 0;
    private static final int FILTER_GAMES = 1;
    private static final int FILTER_TW_FINANCE = 2;
    private static final int FILTER_HIDDEN = 3;
    private static final int FILTER_FIREWALL = 4;
    private static final int FILTER_LOCALE = 5;
    private static final int FILTER_ANGLE = 6;

    private static final String[] FILTER_LABELS = {
            "全部", "遊戲", "台灣金融", "已隱藏", "已斷網", "已改語系", "已改圖形"
    };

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
    private volatile boolean mActivityDestroyed = false;

    private LinearLayout mListContainer;
    private TextView mCountTv;
    private final Button[] mFilterBtns = new Button[FILTER_LABELS.length];
    private int mActiveFilter = FILTER_ALL;
    private String mQuery = "";

    private List<AppEntry> mAllApps = new ArrayList<>();
    private Set<String> mGamePkgs = new HashSet<>();
    private Set<String> mHiddenPkgs = new HashSet<>();
    private Set<String> mBlockedPkgs = new HashSet<>();
    private Map<String, String> mAngleModes = new HashMap<>();
    private Map<String, String> mCustomLocaleCache = new HashMap<>();
    private boolean mLocaleScanLoaded = false;

    private boolean isUiAlive() {
        return !mActivityDestroyed && !isFinishing() && !isDestroyed();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiTheme.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);
        int p = UiTheme.dp(this, 12);
        root.setPadding(p, p, p, p);

        TextView header = new TextView(this);
        header.setText("單一 App 規則管理");
        header.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        header.setTextSize(17f);
        header.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        root.addView(header);

        mCountTv = new TextView(this);
        mCountTv.setText("正在載入已安裝 App（優先顯示使用者下載 App）...");
        mCountTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        mCountTv.setTextSize(12f);
        mCountTv.setPadding(0, UiTheme.dp(this, 2), 0, UiTheme.dp(this, 8));
        root.addView(mCountTv);

        EditText search = new EditText(this);
        search.setHint("搜尋 App 名稱或套件名稱...");
        search.setSingleLine(true);
        search.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        search.setHintTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        search.setBackground(UiTheme.roundedRect(this, UiTheme.COLOR_BG_CARD, 12, UiTheme.COLOR_BORDER));
        int sp = UiTheme.dp(this, 10);
        search.setPadding(sp, sp, sp, sp);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                mQuery = s == null ? "" : s.toString().trim().toLowerCase(Locale.US);
                renderFilteredList();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        root.addView(search);

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams hsvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        hsvLp.topMargin = UiTheme.dp(this, 8);
        hsvLp.bottomMargin = UiTheme.dp(this, 8);
        hsv.setLayoutParams(hsvLp);

        LinearLayout pillRow = new LinearLayout(this);
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < FILTER_LABELS.length; i++) {
            final int idx = i;
            Button pill = UiTheme.makePillButton(this, FILTER_LABELS[i], UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY);
            pill.setTextSize(12f);
            pill.setMinHeight(UiTheme.dp(this, 34));
            pill.setPadding(UiTheme.dp(this, 12), UiTheme.dp(this, 4), UiTheme.dp(this, 12), UiTheme.dp(this, 4));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            if (i > 0) blp.leftMargin = UiTheme.dp(this, 6);
            pill.setLayoutParams(blp);
            pill.setOnClickListener(v -> selectFilter(idx));
            mFilterBtns[i] = pill;
            pillRow.addView(pill);
        }
        hsv.addView(pillRow);
        root.addView(hsv);

        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));
        mListContainer = new LinearLayout(this);
        mListContainer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(mListContainer);
        root.addView(sv);

        setContentView(root);
        updateFilterPillStyles();
        loadAppsAsync();
    }

    @Override
    protected void onDestroy() {
        mActivityDestroyed = true;
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void selectFilter(int idx) {
        mActiveFilter = idx;
        updateFilterPillStyles();
        if (idx == FILTER_LOCALE && !mLocaleScanLoaded && !mAllApps.isEmpty()) {
            scanCustomLocalesAsync();
            return;
        }
        renderFilteredList();
    }

    private void updateFilterPillStyles() {
        for (int i = 0; i < mFilterBtns.length; i++) {
            boolean on = (i == mActiveFilter);
            mFilterBtns[i].setBackground(UiTheme.roundedRect(
                    this, on ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_BG_ELEVATED, 999,
                    on ? 0 : UiTheme.COLOR_BORDER
            ));
            mFilterBtns[i].setTextColor(on ? Color.WHITE : UiTheme.COLOR_TEXT_SECONDARY);
        }
    }

    private void scanCustomLocalesAsync() {
        final List<String> pkgs = new ArrayList<>(mAllApps.size());
        for (AppEntry e : mAllApps) pkgs.add(e.pkg);
        mCountTv.setText("正在按需背景查詢 " + pkgs.size() + " 個 App 的指定語系...");
        mExecutor.execute(() -> {
            final Map<String, String> found = AppLocaleHelper.getBatchAppLocales(pkgs);
            mMain.post(() -> {
                if (!isUiAlive()) return;
                mCustomLocaleCache = found;
                mLocaleScanLoaded = true;
                mCountTv.setText("已自訂語系 App：" + found.size() + " / " + pkgs.size());
                renderFilteredList();
            });
        });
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

            final Set<String> games = GameBoostHelper.readGameList(this);
            final HiddenAppsHelper.HideConfig hc = HiddenAppsHelper.readConfig(this);
            final Set<String> hidden = new HashSet<>(hc.hiddenPkgs);
            for (Map.Entry<String, Set<String>> me : hc.callerRules.entrySet()) {
                if (me.getValue() != null && !me.getValue().isEmpty()) hidden.add(me.getKey());
            }
            final Set<String> blocked = AppFirewallHelper.readBlockedPackages(this);
            final AppVulkanHelper.AngleSelectionState ang = AppVulkanHelper.readSelectionState();

            mMain.post(() -> {
                if (!isUiAlive()) return;
                mAllApps = combined;
                mGamePkgs = games;
                mHiddenPkgs = hidden;
                mBlockedPkgs = blocked;
                mAngleModes = ang.malformed ? new HashMap<>() : new HashMap<>(ang.map);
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
            if (mActiveFilter == FILTER_GAMES && !mGamePkgs.contains(e.pkg)) continue;
            if (mActiveFilter == FILTER_TW_FINANCE && !TwProfileHelper.isTaiwanFinancePackage(e.pkg)) continue;
            if (mActiveFilter == FILTER_HIDDEN && !mHiddenPkgs.contains(e.pkg)) continue;
            if (mActiveFilter == FILTER_FIREWALL && !mBlockedPkgs.contains(e.pkg)) continue;
            if (mActiveFilter == FILTER_LOCALE && mLocaleScanLoaded && !mCustomLocaleCache.containsKey(e.pkg)) continue;
            if (mActiveFilter == FILTER_ANGLE && !mAngleModes.containsKey(e.pkg)) continue;

            LinearLayout card = UiTheme.makeCard(this);
            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            TextView title = new TextView(this);
            title.setText(e.label + (e.isSystem ? " [系統]" : ""));
            title.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
            title.setTextSize(14f);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(title);

            StringBuilder tags = new StringBuilder();
            if (mBlockedPkgs.contains(e.pkg)) tags.append("斷網 ");
            if (mHiddenPkgs.contains(e.pkg)) tags.append("隱藏 ");
            if (mCustomLocaleCache.containsKey(e.pkg)) tags.append(mCustomLocaleCache.get(e.pkg)).append(' ');
            if (mAngleModes.containsKey(e.pkg)) tags.append(mAngleModes.get(e.pkg)).append(' ');
            if (TwProfileHelper.isTaiwanFinancePackage(e.pkg)) tags.append("金融");
            if (tags.length() > 0) {
                top.addView(UiTheme.makePillBadge(
                        this, tags.toString().trim(), UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_ACCENT
                ));
            }
            card.addView(top);

            TextView sub = new TextView(this);
            sub.setText(e.pkg);
            sub.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
            sub.setTextSize(11.5f);
            card.addView(sub);

            card.setOnClickListener(v -> openAppRuleDialog(e));
            mListContainer.addView(card);
            shown++;
            if (shown >= 120) break;
        }
        if (shown == 0) {
            TextView empty = new TextView(this);
            empty.setText("目前篩選條件下沒有符合的 App。");
            empty.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
            empty.setTextSize(12.5f);
            empty.setPadding(UiTheme.dp(this, 8), UiTheme.dp(this, 16), UiTheme.dp(this, 8), UiTheme.dp(this, 16));
            mListContainer.addView(empty);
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
            final Set<String> kbTargets = IntegrityHelper.readTargetPackages();
            final boolean isKbTarget = kbTargets.contains(entry.pkg);
            final Set<String> gameList = GameBoostHelper.readGameList(this);
            final boolean isGamePerf = gameList.contains(entry.pkg);
            final SceneRulesHelper.SceneRule sceneRule = SceneRulesHelper.getRuleForPackage(this, entry.pkg);
            final boolean isFwBlocked = AppFirewallHelper.readBlockedPackages(this).contains(entry.pkg);
            final String curLocale = AppLocaleHelper.getAppLocales(entry.pkg);
            final AppVulkanHelper.CapabilityProbe gfxProbe = AppVulkanHelper.probeCapability();
            final Map<String, String> curOps = new LinkedHashMap<>();
            for (String op : AppOpsHelper.ALLOWED_OPS) {
                String mode = AppOpsHelper.getAppOpMode(entry.pkg, op);
                curOps.put(op, mode != null ? mode : "default");
            }
            final ArtOptimizerHelper.CoreArtStatus artStatus = readSingleAppArt(entry.pkg);

            mMain.post(() -> {
                if (!isUiAlive()) return;
                showRuleEditorDialog(
                        entry, isHidden, hasCallerRootHide, isSsWhite, isKbTarget,
                        isGamePerf, sceneRule, isFwBlocked, curLocale, gfxProbe, curOps, artStatus
                );
            });
        });
    }

    private ArtOptimizerHelper.CoreArtStatus readSingleAppArt(String pkg) {
        SuExecutor.Result res = SuExecutor.execRoot("dumpsys package dexopt 2>/dev/null");
        if (!res.ok || res.stdout == null) {
            return new ArtOptimizerHelper.CoreArtStatus(pkg, pkg, ArtOptimizerHelper.STATUS_NO_RECORD, "", "none");
        }
        return ArtOptimizerHelper.parseDumpsysDexoptForPackage(res.stdout, pkg, pkg);
    }

    private Button makeDialogBtn(String label, int bgColor, int textColor) {
        Button btn = UiTheme.makePillButton(this, label, bgColor, textColor);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.topMargin = UiTheme.dp(this, 6);
        btn.setLayoutParams(lp);
        return btn;
    }

    private void showRuleEditorDialog(
            AppEntry entry,
            boolean isHidden,
            boolean hasCallerRootHide,
            boolean isSsWhite,
            boolean isKbTarget,
            boolean isGamePerf,
            SceneRulesHelper.SceneRule sceneRule,
            boolean isFwBlocked,
            String curLocale,
            AppVulkanHelper.CapabilityProbe gfxProbe,
            Map<String, String> curOps,
            ArtOptimizerHelper.CoreArtStatus artStatus
    ) {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(UiTheme.COLOR_BG_PAGE);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = UiTheme.dp(this, 12);
        body.setPadding(p, p, p, p);

        TextView artTv = new TextView(this);
        artTv.setText("ART 狀態：" + artStatus.compilerFilter
                + (artStatus.reason.isEmpty() ? "" : (" (" + artStatus.reason + ")")));
        artTv.setTextColor(UiTheme.COLOR_ACCENT);
        artTv.setTextSize(12f);
        artTv.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        body.addView(artTv);

        // ---------------------------------------------------------------------
        // Card 1: 基礎防護與保活 (Default Expanded)
        // ---------------------------------------------------------------------
        LinearLayout sec1 = UiTheme.makeCollapsibleSection(this, body, "1. 基礎防護與保活", true);
        Switch swHide = UiTheme.makeSwitchRow(this, sec1, "全域隱藏", "從桌面／商店／他 App 隱藏", isHidden);
        Switch swCallerHide = UiTheme.makeSwitchRow(this, sec1, "隱藏 Root 工具鏈", "此 App 查詢時隱藏 KernelSU / Termux / hkf", hasCallerRootHide);
        Switch swKb = UiTheme.makeSwitchRow(this, sec1, "加入 Keybox 目標", "銀行／支付環境認證保護", isKbTarget);
        Switch swSs = UiTheme.makeSwitchRow(this, sec1, "允許截圖白名單", "解除此 App 的截圖限制", isSsWhite);
        Switch swGame = UiTheme.makeSwitchRow(this, sec1, "遊戲效能模式", "進入遊戲時套用效能檔位", isGamePerf);
        Switch swSc120 = UiTheme.makeSwitchRow(this, sec1, "自動 120Hz 防降幀", "離開自動切回 LTPO 1Hz", sceneRule.high120);
        Switch swScPerf = UiTheme.makeSwitchRow(this, sec1, "自動 game mode performance", "離開還原 standard", sceneRule.gamePerf);
        Switch swScBypass = UiTheme.makeSwitchRow(this, sec1, "插電自動旁路供電", "僅插電且硬體支援時生效", sceneRule.bypassCharge);
        Switch swScCreative = UiTheme.makeSwitchRow(this, sec1, "自動創作拍攝模式", "勿擾＋常亮 10 分鐘", sceneRule.creativeMode);

        // ---------------------------------------------------------------------
        // Card 2: 獨立斷網防火牆 NEZHA_FW (Default Expanded)
        // ---------------------------------------------------------------------
        LinearLayout sec2 = UiTheme.makeCollapsibleSection(this, body, "2. 獨立斷網防火牆（免佔 VPN 槽位）", true);
        Switch swFw = UiTheme.makeSwitchRow(
                this, sec2,
                "封鎖 Wi-Fi / 行動數據連網",
                AppFirewallHelper.isProtectedPackage(entry.pkg)
                        ? "核心系統套件已鎖定保護，禁止封鎖"
                        : "透過獨立 NEZHA_FW 鏈阻斷此 App 連網（重開機自動還原）",
                isFwBlocked
        );
        if (AppFirewallHelper.isProtectedPackage(entry.pkg)) {
            swFw.setEnabled(false);
        }

        // ---------------------------------------------------------------------
        // Card 3: 隱私權限細管 AppOps (Default Collapsed)
        // ---------------------------------------------------------------------
        LinearLayout sec3 = UiTheme.makeCollapsibleSection(this, body, "3. 隱私權限細管（AppOps）", false);
        final Map<String, Spinner> opSpinners = new LinkedHashMap<>();
        for (int i = 0; i < AppOpsHelper.ALLOWED_OPS.size(); i++) {
            final String op = AppOpsHelper.ALLOWED_OPS.get(i);
            final String label = AppOpsHelper.OP_LABELS[i];
            TextView opTv = new TextView(this);
            opTv.setText(label + " (" + op + ")");
            opTv.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
            opTv.setTextSize(12.5f);
            opTv.setPadding(0, UiTheme.dp(this, 6), 0, UiTheme.dp(this, 2));
            sec3.addView(opTv);

            Spinner sp = new Spinner(this);
            sp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, AppOpsHelper.ALLOWED_MODES));
            String curMode = curOps.getOrDefault(op, "default");
            int sel = AppOpsHelper.ALLOWED_MODES.indexOf(curMode);
            sp.setSelection(sel >= 0 ? sel : 3, false);
            sec3.addView(sp);
            opSpinners.put(op, sp);
        }
        Button btnApplyOps = makeDialogBtn("套用 AppOps 權限變更", UiTheme.COLOR_ACCENT, Color.WHITE);
        btnApplyOps.setOnClickListener(v -> mExecutor.execute(() -> {
            int okCnt = 0;
            int failCnt = 0;
            for (Map.Entry<String, Spinner> me : opSpinners.entrySet()) {
                String op = me.getKey();
                String mode = String.valueOf(me.getValue().getSelectedItem());
                if (mode.equals(curOps.getOrDefault(op, "default"))) continue;
                AppOpsHelper.OpResult r = AppOpsHelper.setAppOpMode(entry.pkg, op, mode);
                if (r.ok) {
                    curOps.put(op, r.mode);
                    okCnt++;
                } else {
                    failCnt++;
                }
            }
            final String msg = (okCnt + failCnt == 0)
                    ? "沒有變更的 AppOps 項目"
                    : ("AppOps 更新完成：成功 " + okCnt + " / 失敗 " + failCnt);
            mMain.post(() -> {
                if (!isUiAlive()) return;
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            });
        }));
        sec3.addView(btnApplyOps);

        // ---------------------------------------------------------------------
        // Card 4: 進階覆寫 Per-App 語系 & Vulkan/ANGLE (Default Collapsed)
        // ---------------------------------------------------------------------
        LinearLayout sec4 = UiTheme.makeCollapsibleSection(this, body, "4. 進階覆寫（啟動語系／Vulkan ANGLE）", false);

        TextView locStatusTv = new TextView(this);
        locStatusTv.setText("目前語系：" + (curLocale == null ? "無法讀取" : (curLocale.isEmpty() ? "跟隨系統" : curLocale)));
        locStatusTv.setTextColor(curLocale == null ? UiTheme.COLOR_AMBER : UiTheme.COLOR_TEXT_PRIMARY);
        locStatusTv.setTextSize(12f);
        sec4.addView(locStatusTv);

        Spinner locSpinner = new Spinner(this);
        locSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, AppLocaleHelper.PRESET_LABELS));
        sec4.addView(locSpinner);

        EditText locInput = new EditText(this);
        locInput.setHint("自訂 BCP-47（如 zh-Hant-TW、ja-JP、en-US；留空跟隨系統）");
        locInput.setSingleLine(true);
        locInput.setText(curLocale != null ? curLocale : "");
        locInput.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        locInput.setHintTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        sec4.addView(locInput);

        final boolean[] firstLocSel = {true};
        locSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (firstLocSel[0]) {
                    firstLocSel[0] = false;
                    return;
                }
                if (pos >= 0 && pos < AppLocaleHelper.PRESET_TAGS.length) {
                    locInput.setText(AppLocaleHelper.PRESET_TAGS[pos]);
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        CheckBox cbLocRestart = new CheckBox(this);
        cbLocRestart.setText("套用後立即強制停止 App");
        cbLocRestart.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        cbLocRestart.setChecked(true);
        sec4.addView(cbLocRestart);

        Button btnApplyLoc = makeDialogBtn("套用語系", UiTheme.COLOR_ACCENT, Color.WHITE);
        btnApplyLoc.setOnClickListener(v -> {
            final String tag = locInput.getText() != null ? locInput.getText().toString().trim() : "";
            final boolean stopNow = cbLocRestart.isChecked();
            mExecutor.execute(() -> {
                AppLocaleHelper.OpResult res = AppLocaleHelper.setAppLocales(entry.pkg, tag, stopNow);
                mMain.post(() -> {
                    if (!isUiAlive()) return;
                    if (res.ok) {
                        locStatusTv.setText("目前語系：" + (res.value.isEmpty() ? "跟隨系統" : res.value));
                        locStatusTv.setTextColor(UiTheme.COLOR_GREEN);
                        if (res.value.isEmpty()) mCustomLocaleCache.remove(entry.pkg);
                        else mCustomLocaleCache.put(entry.pkg, res.value);
                    }
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                });
            });
        });
        sec4.addView(btnApplyLoc);

        Button btnSysLoc = makeDialogBtn("開啟系統語言頁（備援）", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_ACCENT);
        btnSysLoc.setOnClickListener(v -> {
            if (!AppLocaleHelper.openSystemAppLocaleSettings(this, entry.pkg)) {
                Toast.makeText(this, "目前系統未開放此頁面", Toast.LENGTH_SHORT).show();
            }
        });
        sec4.addView(btnSysLoc);

        sec4.addView(UiTheme.makeDivider(this));
        TextView gfxProbeTv = new TextView(this);
        gfxProbeTv.setText(
                "Vulkan：" + (gfxProbe.vulkanHardware.isEmpty() ? "(未回報)" : gfxProbe.vulkanHardware)
                        + " · ANGLE：" + (gfxProbe.angleDetected ? "已偵測" : "未偵測，可能無效或回退")
        );
        gfxProbeTv.setTextColor(gfxProbe.angleDetected ? UiTheme.COLOR_TEXT_PRIMARY : UiTheme.COLOR_AMBER);
        gfxProbeTv.setTextSize(11.5f);
        sec4.addView(gfxProbeTv);

        if (gfxProbe.globalAllAngleEnabled) {
            Button btnFixGlobal = makeDialogBtn("⚠ 恢復全域 ANGLE=0", UiTheme.COLOR_RED, Color.WHITE);
            btnFixGlobal.setOnClickListener(v -> mExecutor.execute(() -> {
                AppVulkanHelper.OpResult r = AppVulkanHelper.resetAllAngleGlobalOverrides();
                mMain.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_LONG).show();
                });
            }));
            sec4.addView(btnFixGlobal);
        }

        final String curAngleMode = gfxProbe.selection.map.getOrDefault(entry.pkg, AppVulkanHelper.MODE_DEFAULT);
        RadioGroup gfxGroup = new RadioGroup(this);
        RadioButton rbDefault = new RadioButton(this);
        rbDefault.setText("跟隨系統（預設）");
        rbDefault.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        rbDefault.setId(View.generateViewId());
        RadioButton rbNative = new RadioButton(this);
        rbNative.setText("原生 OpenGL ES (native)");
        rbNative.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        rbNative.setId(View.generateViewId());
        RadioButton rbAngle = new RadioButton(this);
        rbAngle.setText("Vulkan 轉譯 (angle)");
        rbAngle.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        rbAngle.setId(View.generateViewId());
        gfxGroup.addView(rbDefault);
        gfxGroup.addView(rbNative);
        gfxGroup.addView(rbAngle);
        if (AppVulkanHelper.MODE_NATIVE.equals(curAngleMode)) rbNative.setChecked(true);
        else if (AppVulkanHelper.MODE_ANGLE.equals(curAngleMode)) rbAngle.setChecked(true);
        else rbDefault.setChecked(true);
        sec4.addView(gfxGroup);

        Button btnApplyGfx = makeDialogBtn("套用圖形設定", UiTheme.COLOR_ACCENT, Color.WHITE);
        btnApplyGfx.setOnClickListener(v -> {
            int cid = gfxGroup.getCheckedRadioButtonId();
            final String mode = cid == rbNative.getId()
                    ? AppVulkanHelper.MODE_NATIVE
                    : (cid == rbAngle.getId() ? AppVulkanHelper.MODE_ANGLE : AppVulkanHelper.MODE_DEFAULT);
            Runnable runApply = () -> mExecutor.execute(() -> {
                AppVulkanHelper.OpResult res = AppVulkanHelper.setAppAngleMode(entry.pkg, mode, true);
                mMain.post(() -> {
                    if (!isUiAlive()) return;
                    if (res.ok) {
                        if (AppVulkanHelper.MODE_DEFAULT.equals(mode)) mAngleModes.remove(entry.pkg);
                        else mAngleModes.put(entry.pkg, mode);
                    }
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                });
            });
            if (AppVulkanHelper.MODE_ANGLE.equals(mode) && !gfxProbe.angleDetected) {
                new AlertDialog.Builder(this)
                        .setTitle("未偵測到 ANGLE 支援")
                        .setMessage("強制設為 angle 可能無效或閃退，確定繼續？")
                        .setPositiveButton("仍要套用", (d2, w2) -> runApply.run())
                        .setNegativeButton("取消", null)
                        .show();
            } else {
                runApply.run();
            }
        });
        sec4.addView(btnApplyGfx);

        TextView pipeTv = new TextView(this);
        pipeTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        pipeTv.setTextSize(11f);
        pipeTv.setVisibility(View.GONE);
        Button btnInspectGfx = makeDialogBtn("檢查圖形管線（手動）", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_ACCENT);
        btnInspectGfx.setOnClickListener(v -> {
            pipeTv.setVisibility(View.VISIBLE);
            pipeTv.setText("正在讀取 dumpsys gfxinfo...");
            mExecutor.execute(() -> {
                String info = AppVulkanHelper.inspectAppGfxPipeline(entry.pkg);
                mMain.post(() -> {
                    if (!isUiAlive()) return;
                    pipeTv.setText(info);
                });
            });
        });
        sec4.addView(btnInspectGfx);
        sec4.addView(pipeTv);

        Button spoofBtn = makeDialogBtn("開啟機型模擬管理", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_ACCENT);
        spoofBtn.setOnClickListener(v -> startActivity(new Intent(this, SpoofManagerActivity.class)));
        body.addView(spoofBtn);

        Button compileBtn = makeDialogBtn("立即編譯 ART (speed-profile -f)", UiTheme.COLOR_GREEN, Color.WHITE);
        compileBtn.setOnClickListener(v -> {
            Toast.makeText(this, "正在背景編譯 " + entry.pkg + "...", Toast.LENGTH_SHORT).show();
            mExecutor.execute(() -> {
                SuExecutor.Result r = SuExecutor.execRoot(
                        "pm compile -m speed-profile -f " + SuExecutor.shellQuote(entry.pkg), 60_000L
                );
                mMain.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.ok ? ("編譯完成：" + entry.label) : ("編譯失敗：" + r.stderr), Toast.LENGTH_LONG).show();
                });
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
                    boolean nextKb = swKb.isChecked();
                    boolean nextSs = swSs.isChecked();
                    boolean nextGame = swGame.isChecked();
                    boolean nextFw = swFw.isChecked();
                    SceneRulesHelper.SceneRule nextScene = new SceneRulesHelper.SceneRule(
                            swSc120.isChecked(), swScPerf.isChecked(), swScBypass.isChecked(), swScCreative.isChecked()
                    );

                    HiddenAppsHelper.HideConfig hc = HiddenAppsHelper.readConfig(this);
                    if (nextHide) hc.hiddenPkgs.add(entry.pkg);
                    else hc.hiddenPkgs.remove(entry.pkg);
                    if (nextCallerHide) {
                        Set<String> t = hc.callerRules.computeIfAbsent(entry.pkg, k -> new LinkedHashSet<>());
                        for (String rp : HiddenAppsHelper.DEFAULT_ROOT_TOOL_PKGS) {
                            if (!rp.equals(entry.pkg)) t.add(rp);
                        }
                    } else {
                        hc.callerRules.remove(entry.pkg);
                    }
                    HiddenAppsHelper.saveConfig(this, hc);

                    Set<String> kb = new LinkedHashSet<>(IntegrityHelper.readTargetPackages());
                    if (nextKb) kb.add(entry.pkg);
                    else kb.remove(entry.pkg);
                    IntegrityHelper.writeTargetPackages(kb);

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

                    if (!AppFirewallHelper.isProtectedPackage(entry.pkg)) {
                        AppFirewallHelper.setPackageBlocked(this, entry.pkg, nextFw);
                    }

                    mMain.post(() -> {
                        if (!isUiAlive()) return;
                        if (nextHide || nextCallerHide) mHiddenPkgs.add(entry.pkg);
                        else mHiddenPkgs.remove(entry.pkg);
                        if (nextGame) mGamePkgs.add(entry.pkg);
                        else mGamePkgs.remove(entry.pkg);
                        if (nextFw && !AppFirewallHelper.isProtectedPackage(entry.pkg)) mBlockedPkgs.add(entry.pkg);
                        else mBlockedPkgs.remove(entry.pkg);
                        renderFilteredList();
                        Toast.makeText(this, "已儲存 " + entry.label + " 的整合規則", Toast.LENGTH_SHORT).show();
                    });
                }))
                .setNegativeButton("取消", null)
                .show();
    }
}
