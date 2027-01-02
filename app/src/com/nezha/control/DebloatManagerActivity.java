package com.nezha.control;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 100% ROM-Native System App Safe Manager (Anti-Bootloop Edition).
 * Never deletes physical EROFS /system files.
 *
 * Modes (via KernelSU su):
 *   - Safe Freeze (recommended): pm disable-user --user 0 <pkg>  /  pm enable <pkg>
 *   - Uninstall for user 0     : pm uninstall -k --user 0 <pkg>  /  cmd package install-existing <pkg>
 *
 * Hardcoded 17-package anti-bootloop core protection list is locked in BOTH UI and command execution.
 */
public class DebloatManagerActivity extends Activity {

    private static final int FILTER_ALL = 0;
    private static final int FILTER_ENABLED = 1;
    private static final int FILTER_FROZEN = 2;
    private static final int FILTER_REMOVED = 3;

    private static final int STATE_ENABLED = 0;
    private static final int STATE_FROZEN = 1;
    private static final int STATE_REMOVED = 2;

    // Hardcoded anti-bootloop core protection list (NEVER allowed to freeze or uninstall)
    public static final Set<String> CORE_PROTECTED_PACKAGES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "android",
                    "com.android.systemui",
                    "com.android.settings",
                    "com.android.phone",
                    "com.android.providers.settings",
                    "com.xiaomi.finddevice",
                    "com.xiaomi.powerkeeper",
                    "com.miui.securitycenter",
                    "com.xiaomi.xmsf",
                    "com.xiaomi.account",
                    "com.miui.global.packageinstaller",
                    "com.android.packageinstaller",
                    "com.google.android.packageinstaller",
                    "com.google.android.gms",
                    "com.google.android.gsf",
                    "com.android.vending",
                    "com.miui.home"
            ))
    );

    public static boolean isCoreProtected(String pkg) {
        return pkg == null || pkg.trim().isEmpty() || CORE_PROTECTED_PACKAGES.contains(pkg.trim());
    }

    private static final class PkgItem {
        final String packageName;
        final String displayName;
        final boolean coreProtected;
        int state; // STATE_ENABLED, STATE_FROZEN, STATE_REMOVED

        PkgItem(String packageName, String displayName, boolean coreProtected, int state) {
            this.packageName = packageName;
            this.displayName = displayName;
            this.coreProtected = coreProtected;
            this.state = state;
        }
    }

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final List<PkgItem> mAllItems = new ArrayList<>();
    private final List<PkgItem> mFiltered = new ArrayList<>();

    private int mFilterMode = FILTER_ALL;
    private String mQuery = "";

    private Button mBtnAll, mBtnEnabled, mBtnFrozen, mBtnRemoved;
    private TextView mSummaryTv;
    private AppAdapter mAdapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiTheme.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        root.addView(UiTheme.makeTopBar(this, "系統應用管理（凍結箱／安全移除）", this::finish));

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(UiTheme.dp(this, 14), UiTheme.dp(this, 12), UiTheme.dp(this, 14), UiTheme.dp(this, 8));

        EditText search = new EditText(this);
        search.setHint("搜尋系統 App 名稱或套件名...");
        search.setHintTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        search.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        search.setSingleLine(true);
        search.setBackground(UiTheme.roundedRect(this, UiTheme.COLOR_BG_CARD, 12, UiTheme.COLOR_BORDER));
        search.setPadding(UiTheme.dp(this, 14), UiTheme.dp(this, 10), UiTheme.dp(this, 14), UiTheme.dp(this, 10));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                mQuery = s != null ? s.toString().trim().toLowerCase(Locale.ROOT) : "";
                applyFilter();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        controls.addView(search);

        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setPadding(0, UiTheme.dp(this, 10), 0, UiTheme.dp(this, 6));

        mBtnAll = makeFilterBtn("全部", FILTER_ALL);
        mBtnEnabled = makeFilterBtn("啟用中", FILTER_ENABLED);
        mBtnFrozen = makeFilterBtn("已凍結", FILTER_FROZEN);
        mBtnRemoved = makeFilterBtn("已移除", FILTER_REMOVED);
        filterRow.addView(mBtnAll);
        filterRow.addView(mBtnEnabled);
        filterRow.addView(mBtnFrozen);
        filterRow.addView(mBtnRemoved);
        controls.addView(filterRow);

        LinearLayout summaryRow = new LinearLayout(this);
        summaryRow.setOrientation(LinearLayout.HORIZONTAL);
        summaryRow.setGravity(Gravity.CENTER_VERTICAL);

        mSummaryTv = new TextView(this);
        mSummaryTv.setText("掃描系統預載 App 中...");
        mSummaryTv.setTextColor(UiTheme.COLOR_ACCENT);
        mSummaryTv.setTextSize(12f);
        mSummaryTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        summaryRow.addView(mSummaryTv);

        Button restoreAllBtn = UiTheme.makePillButton(this, "全部還原", UiTheme.COLOR_GREEN, Color.WHITE);
        restoreAllBtn.setOnClickListener(v -> restoreAllAsync());
        summaryRow.addView(restoreAllBtn);

        controls.addView(summaryRow);
        root.addView(controls);

        ListView lv = new ListView(this);
        lv.setDividerHeight(UiTheme.dp(this, 1));
        lv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        mAdapter = new AppAdapter();
        lv.setAdapter(mAdapter);
        root.addView(lv);

        setContentView(root);
        updateFilterButtons();
        loadPackagesAsync();
    }

    @Override
    protected void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private Button makeFilterBtn(String label, int mode) {
        Button b = UiTheme.makePillButton(this, label, UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        b.setTextSize(12f);
        b.setPadding(UiTheme.dp(this, 6), UiTheme.dp(this, 6), UiTheme.dp(this, 6), UiTheme.dp(this, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = UiTheme.dp(this, 5);
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> {
            mFilterMode = mode;
            updateFilterButtons();
            applyFilter();
        });
        return b;
    }

    private void updateFilterButtons() {
        styleFilter(mBtnAll, mFilterMode == FILTER_ALL);
        styleFilter(mBtnEnabled, mFilterMode == FILTER_ENABLED);
        styleFilter(mBtnFrozen, mFilterMode == FILTER_FROZEN);
        styleFilter(mBtnRemoved, mFilterMode == FILTER_REMOVED);
    }

    private void styleFilter(Button b, boolean active) {
        b.setBackground(UiTheme.roundedRect(this, active ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_BG_ELEVATED, 10, 0));
        b.setTextColor(active ? Color.WHITE : UiTheme.COLOR_TEXT_SECONDARY);
    }

    private void loadPackagesAsync() {
        mExecutor.execute(() -> {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> allWithUninstalled = pm.getInstalledApplications(
                    PackageManager.MATCH_DISABLED_COMPONENTS | PackageManager.MATCH_UNINSTALLED_PACKAGES
            );
            Set<String> installedForUser0 = new HashSet<>();
            for (ApplicationInfo ai : pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)) {
                installedForUser0.add(ai.packageName);
            }

            List<PkgItem> result = new ArrayList<>();
            Map<String, String> catalog = DebloatCatalog.PACKAGES;

            for (ApplicationInfo ai : allWithUninstalled) {
                boolean isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                if (!isSystem && !catalog.containsKey(ai.packageName)) continue;

                String label = catalog.containsKey(ai.packageName)
                        ? catalog.get(ai.packageName)
                        : (ai.loadLabel(pm) != null ? ai.loadLabel(pm).toString() : ai.packageName);

                int st;
                if (!installedForUser0.contains(ai.packageName)) {
                    st = STATE_REMOVED;
                } else if (!ai.enabled) {
                    st = STATE_FROZEN;
                } else {
                    st = STATE_ENABLED;
                }
                result.add(new PkgItem(ai.packageName, label, isCoreProtected(ai.packageName), st));
            }

            Collections.sort(result, Comparator
                    .comparingInt((PkgItem p) -> p.state == STATE_REMOVED ? 0 : (p.state == STATE_FROZEN ? 1 : (p.coreProtected ? 3 : 2)))
                    .thenComparing(p -> p.displayName, String.CASE_INSENSITIVE_ORDER));

            mMainHandler.post(() -> {
                mAllItems.clear();
                mAllItems.addAll(result);
                applyFilter();
            });
        });
    }

    private void applyFilter() {
        mFiltered.clear();
        int frozenCnt = 0;
        int removedCnt = 0;
        for (PkgItem item : mAllItems) {
            if (item.state == STATE_FROZEN) frozenCnt++;
            if (item.state == STATE_REMOVED) removedCnt++;

            if (mFilterMode == FILTER_ENABLED && item.state != STATE_ENABLED) continue;
            if (mFilterMode == FILTER_FROZEN && item.state != STATE_FROZEN) continue;
            if (mFilterMode == FILTER_REMOVED && item.state != STATE_REMOVED) continue;

            if (!mQuery.isEmpty()) {
                boolean m1 = item.displayName.toLowerCase(Locale.ROOT).contains(mQuery);
                boolean m2 = item.packageName.toLowerCase(Locale.ROOT).contains(mQuery);
                if (!m1 && !m2) continue;
            }
            mFiltered.add(item);
        }
        mSummaryTv.setText("系統應用 " + mAllItems.size() + " 項（已凍結 " + frozenCnt + " · 已移除 " + removedCnt + "）");
        mAdapter.notifyDataSetChanged();
    }

    private void execPkgActionAsync(PkgItem item, int targetState) {
        // Hard anti-bootloop guard in command layer too
        if (isCoreProtected(item.packageName) && targetState != STATE_ENABLED) {
            Toast.makeText(this, "安全攔截：核心系統套件禁止凍結或移除！", Toast.LENGTH_LONG).show();
            return;
        }
        mExecutor.execute(() -> {
            String qPkg = PrivilegedHelper.shellQuote(item.packageName);
            String cmd;
            String msg;
            if (targetState == STATE_FROZEN) {
                cmd = "pm disable-user --user 0 " + qPkg;
                msg = "已安全凍結：" + item.displayName;
            } else if (targetState == STATE_REMOVED) {
                cmd = "pm uninstall -k --user 0 " + qPkg;
                msg = "已為目前使用者移除（可隨時一鍵還原）：" + item.displayName;
            } else if (item.state == STATE_REMOVED) {
                cmd = "cmd package install-existing " + qPkg + " && pm enable " + qPkg;
                msg = "已還原安裝並啟用：" + item.displayName;
            } else {
                cmd = "pm enable " + qPkg;
                msg = "已解凍啟用：" + item.displayName;
            }
            PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(cmd);
            mMainHandler.post(() -> {
                if (res.ok) {
                    item.state = targetState;
                    applyFilter();
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "操作失敗：" + res.stderr, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void restoreAllAsync() {
        mExecutor.execute(() -> {
            StringBuilder script = new StringBuilder();
            int cnt = 0;
            for (PkgItem item : mAllItems) {
                if (item.state == STATE_FROZEN) {
                    script.append("pm enable ").append(PrivilegedHelper.shellQuote(item.packageName)).append('\n');
                    cnt++;
                } else if (item.state == STATE_REMOVED) {
                    script.append("cmd package install-existing ").append(PrivilegedHelper.shellQuote(item.packageName)).append('\n');
                    script.append("pm enable ").append(PrivilegedHelper.shellQuote(item.packageName)).append('\n');
                    cnt++;
                }
            }
            if (cnt == 0) {
                mMainHandler.post(() -> Toast.makeText(this, "目前沒有任何已凍結或已移除的系統 App", Toast.LENGTH_SHORT).show());
                return;
            }
            final int total = cnt;
            boolean ok = PrivilegedHelper.execRoot(script.toString()).ok;
            mMainHandler.post(() -> {
                Toast.makeText(this, ok ? ("已還原 " + total + " 個系統 App") : "部分還原失敗", Toast.LENGTH_LONG).show();
                loadPackagesAsync();
            });
        });
    }

    private final class AppAdapter extends BaseAdapter {
        @Override public int getCount() { return mFiltered.size(); }
        @Override public Object getItem(int position) { return mFiltered.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            PkgItem item = mFiltered.get(position);

            LinearLayout row = new LinearLayout(DebloatManagerActivity.this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackgroundColor(UiTheme.COLOR_BG_CARD);
            int p = UiTheme.dp(DebloatManagerActivity.this, 12);
            row.setPadding(p, UiTheme.dp(DebloatManagerActivity.this, 10), p, UiTheme.dp(DebloatManagerActivity.this, 10));

            String badge;
            int badgeColor;
            if (item.coreProtected) {
                badge = "🔒 核心保護";
                badgeColor = UiTheme.COLOR_AMBER;
            } else if (item.state == STATE_REMOVED) {
                badge = "已移除";
                badgeColor = UiTheme.COLOR_RED;
            } else if (item.state == STATE_FROZEN) {
                badge = "已凍結";
                badgeColor = UiTheme.COLOR_ACCENT;
            } else {
                badge = "啟用中";
                badgeColor = UiTheme.COLOR_GREEN;
            }

            LinearLayout header = new LinearLayout(DebloatManagerActivity.this);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);

            TextView nameTv = new TextView(DebloatManagerActivity.this);
            nameTv.setText(item.displayName);
            nameTv.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
            nameTv.setTextSize(14f);
            nameTv.setTypeface(Typeface.DEFAULT_BOLD);
            nameTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            header.addView(nameTv);

            TextView badgeTv = new TextView(DebloatManagerActivity.this);
            badgeTv.setText(badge);
            badgeTv.setTextColor(badgeColor);
            badgeTv.setTextSize(11.5f);
            badgeTv.setTypeface(Typeface.DEFAULT_BOLD);
            header.addView(badgeTv);
            row.addView(header);

            TextView pkgTv = new TextView(DebloatManagerActivity.this);
            pkgTv.setText(item.packageName);
            pkgTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
            pkgTv.setTextSize(11.5f);
            pkgTv.setPadding(0, UiTheme.dp(DebloatManagerActivity.this, 2), 0, UiTheme.dp(DebloatManagerActivity.this, 8));
            row.addView(pkgTv);

            LinearLayout btnRow = new LinearLayout(DebloatManagerActivity.this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.END);

            if (item.coreProtected) {
                Button lockBtn = UiTheme.makePillButton(DebloatManagerActivity.this, "核心保護（已鎖定）", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_SECONDARY);
                lockBtn.setEnabled(false);
                btnRow.addView(lockBtn);
            } else if (item.state == STATE_REMOVED) {
                Button restoreBtn = UiTheme.makePillButton(DebloatManagerActivity.this, "一鍵還原 (install-existing)", UiTheme.COLOR_GREEN, Color.WHITE);
                restoreBtn.setOnClickListener(v -> execPkgActionAsync(item, STATE_ENABLED));
                btnRow.addView(restoreBtn);
            } else if (item.state == STATE_FROZEN) {
                Button unfreezeBtn = UiTheme.makePillButton(DebloatManagerActivity.this, "解凍恢復", UiTheme.COLOR_GREEN, Color.WHITE);
                unfreezeBtn.setOnClickListener(v -> execPkgActionAsync(item, STATE_ENABLED));
                btnRow.addView(unfreezeBtn);

                Button rmBtn = UiTheme.makePillButton(DebloatManagerActivity.this, "為使用者移除", UiTheme.COLOR_RED, Color.WHITE);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.leftMargin = UiTheme.dp(DebloatManagerActivity.this, 8);
                rmBtn.setLayoutParams(rLp);
                rmBtn.setOnClickListener(v -> confirmUninstall(item));
                btnRow.addView(rmBtn);
            } else {
                Button freezeBtn = UiTheme.makePillButton(DebloatManagerActivity.this, "安全凍結（推薦）", UiTheme.COLOR_ACCENT, Color.WHITE);
                freezeBtn.setOnClickListener(v -> execPkgActionAsync(item, STATE_FROZEN));
                btnRow.addView(freezeBtn);

                Button rmBtn = UiTheme.makePillButton(DebloatManagerActivity.this, "移除(用戶0)", UiTheme.COLOR_RED, Color.WHITE);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.leftMargin = UiTheme.dp(DebloatManagerActivity.this, 8);
                rmBtn.setLayoutParams(rLp);
                rmBtn.setOnClickListener(v -> confirmUninstall(item));
                btnRow.addView(rmBtn);
            }

            row.addView(btnRow);
            return row;
        }
    }

    private void confirmUninstall(PkgItem item) {
        new AlertDialog.Builder(this)
                .setTitle("為目前使用者移除：" + item.displayName)
                .setMessage("將執行 pm uninstall -k --user 0 " + item.packageName + "（不動系統分區實體檔，隨時可在「已移除」分頁一鍵還原）。確定繼續？")
                .setPositiveButton("確定移除", (d, w) -> execPkgActionAsync(item, STATE_REMOVED))
                .setNegativeButton("取消", null)
                .show();
    }
}
