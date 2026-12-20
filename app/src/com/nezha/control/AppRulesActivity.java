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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Unified Single-App Rule Manager (NezhaControl v2.7.0).
 *
 * Prioritizes user-installed apps. Tap any app to manage on one screen:
 *   1. ROM-native hide toggle (HiddenAppsHelper; ready for Wave 3 selective rules)
 *   2. Screenshot bypass whitelist toggle (NezhaProps ss_list_cnt / ss_list_0..N)
 *   3. Game Mode performance/standard + high-refresh toggle (GameBoostHelper)
 *   4. Per-App Locale (AppLocaleHelper; native LocaleManagerService)
 *   5. Per-App Graphics Driver / ANGLE Vulkan translation (AppVulkanHelper)
 *   6. Device spoof jump (SpoofManagerActivity)
 *   7. One-tap `pm compile -m speed-profile -f <pkg>` + live ART status display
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
    private volatile boolean mActivityDestroyed = false;

    private LinearLayout mListContainer;
    private TextView mCountTv;
    private List<AppEntry> mAllApps = new ArrayList<>();
    private String mQuery = "";
    private boolean mOnlyCustomLocale = false;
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

        LinearLayout filterBar = UiKit.makeCard(this);
        Switch swCustomLocaleOnly = UiKit.addSwitchRow(
                this, filterBar,
                "僅顯示已自訂語系",
                "按需於背景批次查詢 cmd locale（未開啟時零背景掃描）",
                false
        );
        swCustomLocaleOnly.setOnCheckedChangeListener((b, checked) -> {
            mOnlyCustomLocale = checked;
            if (!checked) {
                renderFilteredList();
                return;
            }
            if (mAllApps.isEmpty()) {
                Toast.makeText(this, "App 清單尚未載入完成", Toast.LENGTH_SHORT).show();
                return;
            }
            scanCustomLocalesAsync(swCustomLocaleOnly);
        });
        root.addView(filterBar);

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
        mActivityDestroyed = true;
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void scanCustomLocalesAsync(Switch toggle) {
        final List<String> pkgs = new ArrayList<>(mAllApps.size());
        for (AppEntry e : mAllApps) {
            pkgs.add(e.pkg);
        }
        mCountTv.setText("正在背景查詢 " + pkgs.size() + " 個 App 的指定語系...");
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
            mMain.post(() -> {
                if (!isUiAlive()) return;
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
            if (mOnlyCustomLocale && mLocaleScanLoaded && !mCustomLocaleCache.containsKey(e.pkg)) {
                continue;
            }
            if (!mQuery.isEmpty()
                    && !e.label.toLowerCase(Locale.US).contains(mQuery)
                    && !e.pkg.toLowerCase(Locale.US).contains(mQuery)) {
                continue;
            }
            LinearLayout card = UiKit.makeCard(this);
            TextView title = new TextView(this);
            String locBadge = mCustomLocaleCache.containsKey(e.pkg)
                    ? (" [" + mCustomLocaleCache.get(e.pkg) + "]")
                    : "";
            title.setText(e.label + (e.isSystem ? " [系統]" : "") + locBadge);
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
        if (shown == 0 && mOnlyCustomLocale && mLocaleScanLoaded) {
            TextView empty = new TextView(this);
            empty.setText("目前沒有符合條件的已自訂語系 App。");
            empty.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
            empty.setTextSize(12.5f);
            empty.setPadding(UiKit.dp(this, 8), UiKit.dp(this, 16), UiKit.dp(this, 8), UiKit.dp(this, 16));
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
            final Set<String> gameList = GameBoostHelper.readGameList(this);
            final boolean isGamePerf = gameList.contains(entry.pkg);
            final SceneRulesHelper.SceneRule sceneRule = SceneRulesHelper.getRuleForPackage(this, entry.pkg);
            final ArtOptimizerHelper.CoreArtStatus artStatus = readSingleAppArt(entry.pkg);
            final String curLocale = AppLocaleHelper.getAppLocales(entry.pkg);
            final AppVulkanHelper.CapabilityProbe gfxProbe = AppVulkanHelper.probeCapability();

            mMain.post(() -> {
                if (!isUiAlive()) return;
                showRuleEditorDialog(
                        entry,
                        isHidden,
                        hasCallerRootHide,
                        isSsWhite,
                        isGamePerf,
                        sceneRule,
                        artStatus,
                        curLocale,
                        gfxProbe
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
        Button btn = UiKit.makePillButton(this, label, bgColor, textColor);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.topMargin = UiKit.dp(this, 6);
        btn.setLayoutParams(lp);
        return btn;
    }

    private void showRuleEditorDialog(
            AppEntry entry,
            boolean isHidden,
            boolean hasCallerRootHide,
            boolean isSsWhite,
            boolean isGamePerf,
            SceneRulesHelper.SceneRule sceneRule,
            ArtOptimizerHelper.CoreArtStatus artStatus,
            String curLocale,
            AppVulkanHelper.CapabilityProbe gfxProbe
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

        // =====================================================================
        // Section: Per-App Locale (native LocaleManagerService)
        // =====================================================================
        body.addView(UiKit.makeDivider(this));
        TextView locHdr = new TextView(this);
        locHdr.setText("指定啟動語系（Per-App 語言）");
        locHdr.setTextColor(UiKit.COLOR_CYAN);
        locHdr.setTextSize(13f);
        locHdr.setPadding(0, UiKit.dp(this, 4), 0, UiKit.dp(this, 4));
        body.addView(locHdr);

        TextView locStatusTv = new TextView(this);
        final String locDisplay = curLocale == null
                ? "無法讀取（底包格式不符或無 Root）"
                : (curLocale.isEmpty() ? "跟隨系統" : curLocale);
        locStatusTv.setText("目前語系：" + locDisplay);
        locStatusTv.setTextColor(curLocale == null ? UiKit.COLOR_AMBER : UiKit.COLOR_TEXT_PRIMARY);
        locStatusTv.setTextSize(12f);
        body.addView(locStatusTv);

        Spinner locSpinner = new Spinner(this);
        ArrayAdapter<String> locAdapter = new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                AppLocaleHelper.PRESET_LABELS
        );
        locSpinner.setAdapter(locAdapter);
        body.addView(locSpinner);

        EditText locInput = new EditText(this);
        locInput.setHint("自訂 BCP-47 代碼（如 zh-Hant-TW、ja-JP、en-US；留空跟隨系統）");
        locInput.setSingleLine(true);
        locInput.setText(curLocale != null ? curLocale : "");
        locInput.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        locInput.setHintTextColor(UiKit.COLOR_TEXT_SECONDARY);
        body.addView(locInput);

        int initialPreset = 0;
        if (curLocale != null) {
            for (int i = 0; i < AppLocaleHelper.PRESET_TAGS.length; i++) {
                if (AppLocaleHelper.PRESET_TAGS[i].equals(curLocale)) {
                    initialPreset = i;
                    break;
                }
            }
        }
        locSpinner.setSelection(initialPreset, false);
        final boolean[] firstSelect = {true};
        locSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (firstSelect[0]) {
                    firstSelect[0] = false;
                    return;
                }
                if (pos >= 0 && pos < AppLocaleHelper.PRESET_TAGS.length) {
                    locInput.setText(AppLocaleHelper.PRESET_TAGS[pos]);
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        CheckBox cbLocRestart = new CheckBox(this);
        cbLocRestart.setText("套用後立即重啟該 App（am force-stop）");
        cbLocRestart.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        cbLocRestart.setChecked(true);
        body.addView(cbLocRestart);

        Button btnApplyLoc = makeDialogBtn("套用語系", UiKit.COLOR_BLUE, Color.WHITE);
        btnApplyLoc.setOnClickListener(v -> {
            final String tag = locInput.getText() != null ? locInput.getText().toString().trim() : "";
            final boolean stopNow = cbLocRestart.isChecked();
            mExecutor.execute(() -> {
                AppLocaleHelper.OpResult res = AppLocaleHelper.setAppLocales(entry.pkg, tag, stopNow);
                mMain.post(() -> {
                    if (!isUiAlive()) return;
                    if (res.ok) {
                        locStatusTv.setText("目前語系：" + (res.value.isEmpty() ? "跟隨系統" : res.value));
                        locStatusTv.setTextColor(UiKit.COLOR_GREEN);
                        if (res.value.isEmpty()) mCustomLocaleCache.remove(entry.pkg);
                        else mCustomLocaleCache.put(entry.pkg, res.value);
                    }
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                });
            });
        });
        body.addView(btnApplyLoc);

        Button btnResetLoc = makeDialogBtn("恢復跟隨系統", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_TEXT_PRIMARY);
        btnResetLoc.setOnClickListener(v -> {
            final boolean stopNow = cbLocRestart.isChecked();
            mExecutor.execute(() -> {
                AppLocaleHelper.OpResult res = AppLocaleHelper.setAppLocales(entry.pkg, "", stopNow);
                mMain.post(() -> {
                    if (!isUiAlive()) return;
                    if (res.ok) {
                        locInput.setText("");
                        locSpinner.setSelection(0, false);
                        locStatusTv.setText("目前語系：跟隨系統");
                        locStatusTv.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
                        mCustomLocaleCache.remove(entry.pkg);
                    }
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                });
            });
        });
        body.addView(btnResetLoc);

        Button btnSysLoc = makeDialogBtn("開啟系統語言頁（備援）", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_CYAN);
        btnSysLoc.setOnClickListener(v -> {
            if (!AppLocaleHelper.openSystemAppLocaleSettings(this, entry.pkg)) {
                Toast.makeText(this, "目前系統未開放此頁面（HyperOS 可能已移除或隱藏）", Toast.LENGTH_LONG).show();
            }
        });
        body.addView(btnSysLoc);

        TextView locNoteTv = new TextView(this);
        locNoteTv.setText("註：若 Play 商店僅下載單一語言 Split APK，或 App 內建獨立語言切換，指定語系可能仍退回預設語言。");
        locNoteTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        locNoteTv.setTextSize(11f);
        locNoteTv.setPadding(0, UiKit.dp(this, 6), 0, 0);
        body.addView(locNoteTv);

        // =====================================================================
        // Section: Per-App Graphics API (Vulkan / ANGLE translation)
        // =====================================================================
        body.addView(UiKit.makeDivider(this));
        TextView gfxHdr = new TextView(this);
        gfxHdr.setText("圖形 API（Vulkan / ANGLE 轉譯）");
        gfxHdr.setTextColor(UiKit.COLOR_CYAN);
        gfxHdr.setTextSize(13f);
        gfxHdr.setPadding(0, UiKit.dp(this, 4), 0, UiKit.dp(this, 4));
        body.addView(gfxHdr);

        TextView gfxProbeTv = new TextView(this);
        String vkName = gfxProbe.vulkanHardware.isEmpty() ? "(未回報)" : gfxProbe.vulkanHardware;
        String hwuiName = gfxProbe.hwuiRenderer.isEmpty() ? "(系統預設)" : gfxProbe.hwuiRenderer;
        String angState = gfxProbe.angleDetected ? "已偵測" : "未偵測，可能無效或回退";
        gfxProbeTv.setText(
                "ro.hardware.vulkan：" + vkName
                        + "\ndebug.hwui.renderer（唯讀）：" + hwuiName
                        + "\nANGLE 支援狀態：" + angState
                        + "\n探測依據：" + gfxProbe.angleEvidence
        );
        gfxProbeTv.setTextColor(gfxProbe.angleDetected ? UiKit.COLOR_TEXT_PRIMARY : UiKit.COLOR_AMBER);
        gfxProbeTv.setTextSize(11.5f);
        body.addView(gfxProbeTv);

        if (gfxProbe.globalAllAngleEnabled) {
            TextView warnAllTv = new TextView(this);
            warnAllTv.setText("⚠ 偵測到全域 angle_gl_driver_all_angle=1！這可能導致部分 App 或系統介面閃退／破圖，建議立即設回 0。");
            warnAllTv.setTextColor(UiKit.COLOR_RED);
            warnAllTv.setTextSize(12f);
            warnAllTv.setPadding(0, UiKit.dp(this, 6), 0, 0);
            body.addView(warnAllTv);

            Button btnFixGlobal = makeDialogBtn("恢復全域預設（設為 0）", UiKit.COLOR_RED, Color.WHITE);
            btnFixGlobal.setOnClickListener(v -> mExecutor.execute(() -> {
                AppVulkanHelper.OpResult r = AppVulkanHelper.resetAllAngleGlobalOverrides();
                mMain.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, r.message, Toast.LENGTH_LONG).show();
                });
            }));
            body.addView(btnFixGlobal);
        }

        if (gfxProbe.selection.malformed) {
            TextView warnMalTv = new TextView(this);
            warnMalTv.setText("⚠ 既有 ANGLE 清單格式異常：" + gfxProbe.selection.reason + "（已停用靜默覆寫保護）");
            warnMalTv.setTextColor(UiKit.COLOR_RED);
            warnMalTv.setTextSize(11.5f);
            warnMalTv.setPadding(0, UiKit.dp(this, 6), 0, 0);
            body.addView(warnMalTv);

            Button btnResetMalformed = makeDialogBtn("重置全部全域 ANGLE 覆寫", UiKit.COLOR_RED, Color.WHITE);
            btnResetMalformed.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle("重置全域 ANGLE 覆寫")
                    .setMessage("將把 angle_gl_driver_all_angle 設為 0，並刪除 angle_gl_driver_selection_pkgs / _values。確定執行？")
                    .setPositiveButton("確定重置", (d2, w2) -> mExecutor.execute(() -> {
                        AppVulkanHelper.OpResult r = AppVulkanHelper.resetAllAngleGlobalOverrides();
                        mMain.post(() -> {
                            if (!isUiAlive()) return;
                            Toast.makeText(this, r.message, Toast.LENGTH_LONG).show();
                        });
                    }))
                    .setNegativeButton("取消", null)
                    .show());
            body.addView(btnResetMalformed);
        }

        final String curAngleMode = gfxProbe.selection.map.containsKey(entry.pkg)
                ? gfxProbe.selection.map.get(entry.pkg)
                : AppVulkanHelper.MODE_DEFAULT;

        RadioGroup gfxGroup = new RadioGroup(this);
        RadioButton rbDefault = new RadioButton(this);
        rbDefault.setText("跟隨系統（預設）");
        rbDefault.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        rbDefault.setId(View.generateViewId());
        RadioButton rbNative = new RadioButton(this);
        rbNative.setText("原生 OpenGL ES (native)");
        rbNative.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        rbNative.setId(View.generateViewId());
        RadioButton rbAngle = new RadioButton(this);
        rbAngle.setText("Vulkan 轉譯 (angle)");
        rbAngle.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        rbAngle.setId(View.generateViewId());
        gfxGroup.addView(rbDefault);
        gfxGroup.addView(rbNative);
        gfxGroup.addView(rbAngle);
        if (AppVulkanHelper.MODE_NATIVE.equals(curAngleMode)) rbNative.setChecked(true);
        else if (AppVulkanHelper.MODE_ANGLE.equals(curAngleMode)) rbAngle.setChecked(true);
        else rbDefault.setChecked(true);
        body.addView(gfxGroup);

        CheckBox cbGfxRestart = new CheckBox(this);
        cbGfxRestart.setText("套用後立即強制停止該 App（am force-stop）");
        cbGfxRestart.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        cbGfxRestart.setChecked(true);
        body.addView(cbGfxRestart);

        TextView gfxPipeTv = new TextView(this);
        gfxPipeTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        gfxPipeTv.setTextSize(11f);
        gfxPipeTv.setVisibility(View.GONE);

        Button btnApplyGfx = makeDialogBtn("套用圖形設定", UiKit.COLOR_BLUE, Color.WHITE);
        btnApplyGfx.setOnClickListener(v -> {
            int checkedId = gfxGroup.getCheckedRadioButtonId();
            final String mode;
            if (checkedId == rbNative.getId()) mode = AppVulkanHelper.MODE_NATIVE;
            else if (checkedId == rbAngle.getId()) mode = AppVulkanHelper.MODE_ANGLE;
            else mode = AppVulkanHelper.MODE_DEFAULT;
            final boolean stopNow = cbGfxRestart.isChecked();

            Runnable doApply = () -> mExecutor.execute(() -> {
                AppVulkanHelper.OpResult res = AppVulkanHelper.setAppAngleMode(entry.pkg, mode, stopNow);
                mMain.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                });
            });

            if (AppVulkanHelper.MODE_ANGLE.equals(mode) && !gfxProbe.angleDetected) {
                new AlertDialog.Builder(this)
                        .setTitle("未偵測到 ANGLE 支援")
                        .setMessage("目前底包未偵測到 ANGLE 套件、程式庫或支援旗標。強制設為 angle 可能無效、回退或造成 App 閃退，仍要繼續嗎？")
                        .setPositiveButton("仍要套用", (d2, w2) -> doApply.run())
                        .setNegativeButton("取消", null)
                        .show();
            } else {
                doApply.run();
            }
        });
        body.addView(btnApplyGfx);

        Button btnResetGfx = makeDialogBtn("恢復跟隨系統（圖形）", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_TEXT_PRIMARY);
        btnResetGfx.setOnClickListener(v -> {
            final boolean stopNow = cbGfxRestart.isChecked();
            mExecutor.execute(() -> {
                AppVulkanHelper.OpResult res = AppVulkanHelper.setAppAngleMode(entry.pkg, AppVulkanHelper.MODE_DEFAULT, stopNow);
                mMain.post(() -> {
                    if (!isUiAlive()) return;
                    if (res.ok) rbDefault.setChecked(true);
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                });
            });
        });
        body.addView(btnResetGfx);

        Button btnInspectGfx = makeDialogBtn("檢查圖形管線（手動）", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_CYAN);
        btnInspectGfx.setOnClickListener(v -> {
            gfxPipeTv.setVisibility(View.VISIBLE);
            gfxPipeTv.setText("正在讀取 dumpsys gfxinfo...");
            mExecutor.execute(() -> {
                String info = AppVulkanHelper.inspectAppGfxPipeline(entry.pkg);
                mMain.post(() -> {
                    if (!isUiAlive()) return;
                    gfxPipeTv.setText(info);
                });
            });
        });
        body.addView(btnInspectGfx);
        body.addView(gfxPipeTv);

        TextView gfxNoteTv = new TextView(this);
        gfxNoteTv.setText("註：ANGLE 係將 OpenGL ES 轉譯為 Vulkan，與遊戲內建的原生 Vulkan 選項不同；若遊戲本身提供 Vulkan 設定，建議優先用遊戲內建。少數遊戲使用 ANGLE 可能破圖或閃退，隨時切回跟隨系統即可。");
        gfxNoteTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        gfxNoteTv.setTextSize(11f);
        gfxNoteTv.setPadding(0, UiKit.dp(this, 6), 0, 0);
        body.addView(gfxNoteTv);

        body.addView(UiKit.makeDivider(this));
        Button spoofBtn = makeDialogBtn("開啟機型模擬管理 (SpoofManager)", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_CYAN);
        spoofBtn.setOnClickListener(v -> startActivity(new Intent(this, SpoofManagerActivity.class)));
        body.addView(spoofBtn);

        Button compileBtn = makeDialogBtn("立即編譯 ART (speed-profile -f)", UiKit.COLOR_GREEN, Color.WHITE);
        compileBtn.setOnClickListener(v -> {
            Toast.makeText(this, "正在背景編譯 " + entry.pkg + "...", Toast.LENGTH_SHORT).show();
            mExecutor.execute(() -> {
                SuExecutor.Result r = SuExecutor.execRoot(
                        "pm compile -m speed-profile -f " + SuExecutor.shellQuote(entry.pkg),
                        60_000L
                );
                mMain.post(() -> {
                    if (!isUiAlive()) return;
                    Toast.makeText(
                            this,
                            r.ok ? ("編譯完成：" + entry.label) : ("編譯失敗：" + r.stderr),
                            Toast.LENGTH_LONG
                    ).show();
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

                    mMain.post(() -> {
                        if (!isUiAlive()) return;
                        Toast.makeText(this, "已儲存 " + entry.label + " 的整合規則", Toast.LENGTH_SHORT).show();
                    });
                }))
                .setNegativeButton("取消", null)
                .show();
    }
}
