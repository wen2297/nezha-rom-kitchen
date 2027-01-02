package com.nezha.control;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 100% ROM-Native ART Optimizer UI (zero background service, zero polling).
 * Features:
 *   1. Manual-refresh core UI ART compilation status (com.miui.home, systemui, settings)
 *   2. One-click Post-Flash ART Quick Optimization + Abort button
 *   3. Single-App targeted compilation (speed-profile / speed / verify)
 */
public class ArtOptimizerActivity extends Activity {

    private static final String[] COMPILE_MODES = {
            ArtOptimizerHelper.MODE_SPEED_PROFILE,
            ArtOptimizerHelper.MODE_SPEED,
            ArtOptimizerHelper.MODE_VERIFY
    };
    private static final String[] COMPILE_LABELS = {
            "speed-profile\n(推薦均衡)",
            "speed\n(極速全編譯)",
            "verify\n(還原省空間)"
    };

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ArtOptimizerHelper.ArtTaskController mController = new ArtOptimizerHelper.ArtTaskController();

    private boolean mTaskRunning = false;
    private String mSelectedPkg = "";
    private String mSelectedLabel = "尚未選擇 App";
    private String mSelectedMode = ArtOptimizerHelper.MODE_SPEED_PROFILE;

    private TextView mCoreStatusTv;
    private Button mRefreshStatusBtn;
    private Button mStartQuickOptBtn;
    private Button mAbortBtn;
    private TextView mProgressStepTv;
    private TextView mLogTv;
    private ScrollView mLogScroll;

    private TextView mChosenAppTv;
    private Button mPickAppBtn;
    private final Button[] mModeBtns = new Button[3];
    private Button mCompileSingleBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiTheme.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        root.addView(UiTheme.makeTopBar(this, "ART 效能整理（Android 17 原生）", this::finish));

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = UiTheme.dp(this, 14);
        body.setPadding(p, p, p, p);

        // Card 1: Core UI Compilation Status (manual refresh, zero polling)
        LinearLayout statusCard = UiTheme.makeCard(this);
        statusCard.addView(UiTheme.makeSectionHeader(this, "核心介面目前 ART 編譯狀態（點擊手動刷新）"));

        mCoreStatusTv = new TextView(this);
        mCoreStatusTv.setText("點擊下方「刷新編譯狀態」透過 pm art dump 查詢核心套件目前狀態...");
        mCoreStatusTv.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        mCoreStatusTv.setTextSize(12.5f);
        mCoreStatusTv.setLineSpacing(UiTheme.dp(this, 4), 1f);
        mCoreStatusTv.setPadding(0, 0, 0, UiTheme.dp(this, 10));
        statusCard.addView(mCoreStatusTv);

        mRefreshStatusBtn = UiTheme.makePillButton(this, "刷新編譯狀態", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_ACCENT);
        mRefreshStatusBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        mRefreshStatusBtn.setOnClickListener(v -> refreshCoreStatusAsync());
        statusCard.addView(mRefreshStatusBtn);
        body.addView(statusCard);

        // Card 2: Post-Flash Quick Optimization + Cancel
        LinearLayout quickCard = UiTheme.makeCard(this);
        quickCard.addView(UiTheme.makeSectionHeader(this, "一鍵刷機後 ART 快速整理（推薦）"));

        TextView adviceTv = new TextView(this);
        adviceTv.setText(
                "補回刷寫修補框架清除舊 ART 快取後的開機預編譯：\n"
                        + "1. 核心介面編譯 (com.miui.home / systemui -> speed；settings -> speed-profile)\n"
                        + "2. 全機增量 Profile 編譯 (pm art dexopt-packages -r bg-dexopt，自動回退 bg-dexopt-job)\n"
                        + "3. 清理過期殘留產物 (pm art cleanup)\n"
                        + "💡 建議連接充電器時執行，完成後立即釋放資源，無任何背景常駐。"
        );
        adviceTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        adviceTv.setTextSize(12f);
        adviceTv.setLineSpacing(UiTheme.dp(this, 2), 1f);
        adviceTv.setPadding(0, 0, 0, UiTheme.dp(this, 12));
        quickCard.addView(adviceTv);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);

        mStartQuickOptBtn = UiTheme.makePillButton(this, "開始刷機後 ART 整理", UiTheme.COLOR_GREEN, Color.WHITE);
        LinearLayout.LayoutParams startLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.5f);
        startLp.rightMargin = UiTheme.dp(this, 8);
        mStartQuickOptBtn.setLayoutParams(startLp);
        mStartQuickOptBtn.setOnClickListener(v -> startPostFlashOptimize());
        actionRow.addView(mStartQuickOptBtn);

        mAbortBtn = UiTheme.makePillButton(this, "立即中止", UiTheme.COLOR_RED, Color.WHITE);
        mAbortBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mAbortBtn.setEnabled(false);
        mAbortBtn.setOnClickListener(v -> abortActiveTask());
        actionRow.addView(mAbortBtn);
        quickCard.addView(actionRow);

        mProgressStepTv = new TextView(this);
        mProgressStepTv.setText("狀態：待命（零背景執行緒）");
        mProgressStepTv.setTextColor(UiTheme.COLOR_ACCENT);
        mProgressStepTv.setTextSize(12.5f);
        mProgressStepTv.setTypeface(Typeface.DEFAULT_BOLD);
        mProgressStepTv.setPadding(0, UiTheme.dp(this, 10), 0, UiTheme.dp(this, 6));
        quickCard.addView(mProgressStepTv);

        mLogScroll = new ScrollView(this);
        mLogScroll.setBackground(UiTheme.roundedRect(this, UiTheme.COLOR_BG_ELEVATED, 10, UiTheme.COLOR_BORDER));
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(this, 150)
        );
        mLogScroll.setLayoutParams(logLp);
        mLogTv = new TextView(this);
        int lpPad = UiTheme.dp(this, 10);
        mLogTv.setPadding(lpPad, lpPad, lpPad, lpPad);
        mLogTv.setText("等待執行日誌輸出...\n");
        mLogTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        mLogTv.setTextSize(11f);
        mLogTv.setTypeface(Typeface.MONOSPACE);
        mLogScroll.addView(mLogTv);
        quickCard.addView(mLogScroll);
        body.addView(quickCard);

        // Card 3: Single-App Targeted Compilation
        LinearLayout singleCard = UiTheme.makeCard(this);
        singleCard.addView(UiTheme.makeSectionHeader(this, "指定單一 App 編譯"));

        mChosenAppTv = new TextView(this);
        mChosenAppTv.setText("目標套件：尚未選擇 App");
        mChosenAppTv.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        mChosenAppTv.setTextSize(13f);
        mChosenAppTv.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        singleCard.addView(mChosenAppTv);

        mPickAppBtn = UiTheme.makePillButton(this, "選擇已安裝 App...", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        mPickAppBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        mPickAppBtn.setOnClickListener(v -> showAppPickerDialog());
        singleCard.addView(mPickAppBtn);

        TextView modeTitle = new TextView(this);
        modeTitle.setText("選擇編譯策略：");
        modeTitle.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        modeTitle.setTextSize(12f);
        modeTitle.setPadding(0, UiTheme.dp(this, 10), 0, UiTheme.dp(this, 6));
        singleCard.addView(modeTitle);

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < COMPILE_MODES.length; i++) {
            final String mode = COMPILE_MODES[i];
            Button btn = UiTheme.makePillButton(this, COMPILE_LABELS[i], UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
            btn.setTextSize(11.5f);
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) mLp.leftMargin = UiTheme.dp(this, 6);
            btn.setLayoutParams(mLp);
            btn.setOnClickListener(v -> {
                mSelectedMode = mode;
                updateModeButtons();
            });
            mModeBtns[i] = btn;
            modeRow.addView(btn);
        }
        singleCard.addView(modeRow);
        updateModeButtons();

        mCompileSingleBtn = UiTheme.makePillButton(this, "編譯選定 App", UiTheme.COLOR_ACCENT, Color.WHITE);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cLp.topMargin = UiTheme.dp(this, 10);
        mCompileSingleBtn.setLayoutParams(cLp);
        mCompileSingleBtn.setOnClickListener(v -> startSingleAppCompile());
        singleCard.addView(mCompileSingleBtn);

        body.addView(singleCard);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        refreshCoreStatusAsync();
    }

    @Override
    protected void onDestroy() {
        if (mTaskRunning) {
            mController.cancel();
        }
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void updateModeButtons() {
        for (int i = 0; i < COMPILE_MODES.length; i++) {
            boolean sel = COMPILE_MODES[i].equals(mSelectedMode);
            mModeBtns[i].setBackground(UiTheme.roundedRect(this, sel ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_BG_ELEVATED, 10, 0));
            mModeBtns[i].setTextColor(sel ? Color.WHITE : UiTheme.COLOR_TEXT_SECONDARY);
        }
    }

    private void setBusyUi(boolean busy) {
        mTaskRunning = busy;
        mStartQuickOptBtn.setEnabled(!busy);
        mCompileSingleBtn.setEnabled(!busy);
        mPickAppBtn.setEnabled(!busy);
        mRefreshStatusBtn.setEnabled(!busy);
        mAbortBtn.setEnabled(busy);
    }

    private void runUi(Runnable action) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) {
                action.run();
            }
        });
    }

    private void appendLogLine(String line) {
        runUi(() -> {
            mLogTv.append(line + "\n");
            mLogScroll.post(() -> mLogScroll.fullScroll(ScrollView.FOCUS_DOWN));
        });
    }

    private void refreshCoreStatusAsync() {
        if (mTaskRunning) return;
        mCoreStatusTv.setText("正在透過 su 查詢核心套件 ART 狀態...");
        mExecutor.execute(() -> {
            boolean rootOk = PrivilegedHelper.isRootAvailable();
            if (!rootOk) {
                runUi(() -> mCoreStatusTv.setText("⚠ 尚未取得 KernelSU Root 授權，無法讀取 dumpsys package dexopt。"));
                return;
            }
            List<ArtOptimizerHelper.CoreArtStatus> statuses = ArtOptimizerHelper.inspectCoreArtStatus();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < statuses.size(); i++) {
                ArtOptimizerHelper.CoreArtStatus st = statuses.get(i);
                sb.append("• ").append(st.label).append(" (").append(st.packageName).append(")\n");
                sb.append("   狀態：").append(st.compilerFilter);
                if (!"-".equals(st.reason)) {
                    sb.append("  [原因: ").append(st.reason).append(']');
                }
                sb.append("  (").append(st.source).append(')');
                if (i + 1 < statuses.size()) sb.append('\n');
            }
            runUi(() -> mCoreStatusTv.setText(sb.toString()));
        });
    }

    private void startPostFlashOptimize() {
        if (mTaskRunning) return;
        setBusyUi(true);
        mLogTv.setText("");
        mProgressStepTv.setText("狀態：檢查 Root 權限並準備 ART 編譯...");
        mExecutor.execute(() -> {
            if (!PrivilegedHelper.isRootAvailable()) {
                runUi(() -> {
                    mProgressStepTv.setText("狀態：失敗（需先授權 KernelSU Root）");
                    setBusyUi(false);
                    Toast.makeText(this, "請先授權 NezhaControl Root 權限", Toast.LENGTH_LONG).show();
                });
                return;
            }
            ArtOptimizerHelper.OptimizeResult res = ArtOptimizerHelper.runPostFlashOptimize(
                    mController,
                    new ArtOptimizerHelper.ProgressListener() {
                        @Override
                        public void onStep(String stageTitle) {
                            runUi(() -> mProgressStepTv.setText("進行中：" + stageTitle));
                        }

                        @Override
                        public void onLog(String line) {
                            appendLogLine(line);
                        }
                    }
            );
            runUi(() -> {
                setBusyUi(false);
                mProgressStepTv.setText("狀態：" + res.summary);
                Toast.makeText(this, res.summary, Toast.LENGTH_LONG).show();
                if (!res.cancelled) {
                    refreshCoreStatusAsync();
                }
            });
        });
    }

    private void abortActiveTask() {
        if (!mTaskRunning) return;
        mController.cancel();
        mProgressStepTv.setText("狀態：正在發送 pm bg-dexopt-job --cancel 中止...");
        appendLogLine("[ABORT] 使用者要求立即中止 ART 編譯任務...");
    }

    private void showAppPickerDialog() {
        Toast.makeText(this, "正在載入已安裝 App 清單...", Toast.LENGTH_SHORT).show();
        mExecutor.execute(() -> {
            List<ArtOptimizerHelper.InstalledAppItem> all = ArtOptimizerHelper.listInstalledApps(this);
            runUi(() -> presentAppPickerDialog(all));
        });
    }

    private void presentAppPickerDialog(List<ArtOptimizerHelper.InstalledAppItem> allApps) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = UiTheme.dp(this, 12);
        box.setPadding(pad, pad, pad, pad);

        EditText searchEt = new EditText(this);
        searchEt.setHint("輸入 App 名稱或套件名過濾...");
        searchEt.setSingleLine(true);
        box.addView(searchEt);

        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiTheme.dp(this, 320)
        ));
        LinearLayout rowsLayout = new LinearLayout(this);
        rowsLayout.setOrientation(LinearLayout.VERTICAL);
        sv.addView(rowsLayout);
        box.addView(sv);

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("選擇要編譯的 App")
                .setView(box)
                .setNegativeButton("取消", null)
                .create();

        Runnable render = () -> {
            rowsLayout.removeAllViews();
            String q = searchEt.getText() != null ? searchEt.getText().toString().trim().toLowerCase(Locale.US) : "";
            int shown = 0;
            for (ArtOptimizerHelper.InstalledAppItem item : allApps) {
                if (!q.isEmpty()
                        && !item.label.toLowerCase(Locale.US).contains(q)
                        && !item.packageName.toLowerCase(Locale.US).contains(q)) {
                    continue;
                }
                Button rowBtn = UiTheme.makePillButton(
                        this,
                        item.label + (item.systemApp ? " [系統]" : "") + "\n" + item.packageName,
                        UiTheme.COLOR_BG_ELEVATED,
                        UiTheme.COLOR_TEXT_PRIMARY
                );
                rowBtn.setTextSize(12f);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                );
                rLp.topMargin = UiTheme.dp(this, 6);
                rowBtn.setLayoutParams(rLp);
                rowBtn.setOnClickListener(v -> {
                    mSelectedPkg = item.packageName;
                    mSelectedLabel = item.label;
                    mChosenAppTv.setText("目標套件：" + mSelectedLabel + "\n(" + mSelectedPkg + ")");
                    dlg.dismiss();
                });
                rowsLayout.addView(rowBtn);
                if (++shown >= 80) break;
            }
        };

        searchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { render.run(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        render.run();
        dlg.show();
    }

    private void startSingleAppCompile() {
        if (mTaskRunning) return;
        if (mSelectedPkg.isEmpty()) {
            Toast.makeText(this, "請先選擇要編譯的 App", Toast.LENGTH_SHORT).show();
            return;
        }
        setBusyUi(true);
        mLogTv.setText("");
        mProgressStepTv.setText("狀態：編譯 " + mSelectedPkg + " (" + mSelectedMode + ")...");
        final String pkg = mSelectedPkg;
        final String mode = mSelectedMode;
        mExecutor.execute(() -> {
            if (!PrivilegedHelper.isRootAvailable()) {
                runUi(() -> {
                    mProgressStepTv.setText("狀態：失敗（需先授權 KernelSU Root）");
                    setBusyUi(false);
                    Toast.makeText(this, "請先授權 NezhaControl Root 權限", Toast.LENGTH_LONG).show();
                });
                return;
            }
            ArtOptimizerHelper.OptimizeResult res = ArtOptimizerHelper.compileSingleApp(
                    pkg,
                    mode,
                    mController,
                    new ArtOptimizerHelper.ProgressListener() {
                        @Override
                        public void onStep(String stageTitle) {
                            runUi(() -> mProgressStepTv.setText("進行中：" + stageTitle));
                        }

                        @Override
                        public void onLog(String line) {
                            appendLogLine(line);
                        }
                    }
            );
            runUi(() -> {
                setBusyUi(false);
                mProgressStepTv.setText("狀態：" + res.summary);
                Toast.makeText(this, res.summary, Toast.LENGTH_LONG).show();
            });
        });
    }
}
