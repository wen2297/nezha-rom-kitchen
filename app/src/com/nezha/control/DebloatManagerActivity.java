package com.nezha.control;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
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
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runtime system bloatware disable/restore management page.
 * Allows safe one-tap `pm disable-user --user 0` and `pm enable` without removing APKs.
 */
public class DebloatManagerActivity extends Activity {

    private static final int FILTER_ALL = 0;
    private static final int FILTER_DISABLED = 1;
    private static final int FILTER_ENABLED = 2;

    private static final class PkgItem {
        final String packageName;
        final String displayName;
        final boolean recommended;
        boolean enabled;

        PkgItem(String packageName, String displayName, boolean recommended, boolean enabled) {
            this.packageName = packageName;
            this.displayName = displayName;
            this.recommended = recommended;
            this.enabled = enabled;
        }
    }

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final List<PkgItem> mAllItems = new ArrayList<>();
    private final List<PkgItem> mFiltered = new ArrayList<>();

    private int mFilterMode = FILTER_ALL;
    private String mQuery = "";

    private Button mBtnAll, mBtnDisabled, mBtnEnabled;
    private TextView mSummaryTv;
    private DebloatAdapter mAdapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        root.addView(UiKit.makeTopBar(this, "系統精簡停用 / 還原管理", this::finish));

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 12), UiKit.dp(this, 14), UiKit.dp(this, 8));

        EditText search = new EditText(this);
        search.setHint("搜尋系統 App 或 Package Name...");
        search.setHintTextColor(UiKit.COLOR_TEXT_SECONDARY);
        search.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        search.setSingleLine(true);
        search.setBackground(UiKit.roundedRect(this, UiKit.COLOR_BG_CARD, 12, UiKit.COLOR_BORDER));
        search.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 10), UiKit.dp(this, 14), UiKit.dp(this, 10));
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                mQuery = s != null ? s.toString().trim().toLowerCase(Locale.ROOT) : "";
                applyFilter();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        controls.addView(search);

        // Filter pills
        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setPadding(0, UiKit.dp(this, 10), 0, UiKit.dp(this, 6));

        mBtnAll = makeFilterBtn("全部", FILTER_ALL);
        mBtnDisabled = makeFilterBtn("已停用", FILTER_DISABLED);
        mBtnEnabled = makeFilterBtn("啟用中", FILTER_ENABLED);
        filterRow.addView(mBtnAll);
        filterRow.addView(mBtnDisabled);
        filterRow.addView(mBtnEnabled);
        controls.addView(filterRow);

        // Summary + Restore All button
        LinearLayout summaryRow = new LinearLayout(this);
        summaryRow.setOrientation(LinearLayout.HORIZONTAL);
        summaryRow.setGravity(Gravity.CENTER_VERTICAL);

        mSummaryTv = new TextView(this);
        mSummaryTv.setText("掃描系統元件中...");
        mSummaryTv.setTextColor(UiKit.COLOR_CYAN);
        mSummaryTv.setTextSize(12f);
        mSummaryTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        summaryRow.addView(mSummaryTv);

        Button restoreAllBtn = UiKit.makePillButton(this, "一鍵全部還原", UiKit.COLOR_GREEN, Color.WHITE);
        restoreAllBtn.setOnClickListener(v -> restoreAllDisabledAsync());
        summaryRow.addView(restoreAllBtn);

        controls.addView(summaryRow);
        root.addView(controls);

        ListView lv = new ListView(this);
        lv.setDividerHeight(UiKit.dp(this, 1));
        lv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        mAdapter = new DebloatAdapter();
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
        Button b = UiKit.makePillButton(this, label, UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = UiKit.dp(this, 6);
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
        styleFilter(mBtnDisabled, mFilterMode == FILTER_DISABLED);
        styleFilter(mBtnEnabled, mFilterMode == FILTER_ENABLED);
    }

    private void styleFilter(Button b, boolean active) {
        b.setBackground(UiKit.roundedRect(this, active ? UiKit.COLOR_BLUE : UiKit.COLOR_PILL_OFF, 10, 0));
        b.setTextColor(active ? Color.WHITE : UiKit.COLOR_TEXT_SECONDARY);
    }

    private void loadPackagesAsync() {
        mExecutor.execute(() -> {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> apps = pm.getInstalledApplications(
                    PackageManager.MATCH_DISABLED_COMPONENTS | PackageManager.MATCH_UNINSTALLED_PACKAGES
            );
            List<PkgItem> result = new ArrayList<>();
            Map<String, String> catalog = DebloatCatalog.PACKAGES;

            for (ApplicationInfo ai : apps) {
                boolean inCatalog = catalog.containsKey(ai.packageName);
                boolean isDisabled = !ai.enabled;
                boolean isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                if (!inCatalog && !(isSystem && isDisabled)) {
                    continue;
                }
                String label = inCatalog
                        ? catalog.get(ai.packageName)
                        : (ai.loadLabel(pm) != null ? ai.loadLabel(pm).toString() : ai.packageName);
                result.add(new PkgItem(ai.packageName, label, inCatalog, ai.enabled));
            }
            Collections.sort(result, Comparator
                    .comparing((PkgItem p) -> p.enabled)
                    .thenComparing(p -> p.displayName));

            mMainHandler.post(() -> {
                mAllItems.clear();
                mAllItems.addAll(result);
                applyFilter();
            });
        });
    }

    private void applyFilter() {
        mFiltered.clear();
        int disabledCnt = 0;
        for (PkgItem item : mAllItems) {
            if (!item.enabled) disabledCnt++;
            if (mFilterMode == FILTER_DISABLED && item.enabled) continue;
            if (mFilterMode == FILTER_ENABLED && !item.enabled) continue;
            if (!mQuery.isEmpty()) {
                boolean m1 = item.displayName.toLowerCase(Locale.ROOT).contains(mQuery);
                boolean m2 = item.packageName.toLowerCase(Locale.ROOT).contains(mQuery);
                if (!m1 && !m2) continue;
            }
            mFiltered.add(item);
        }
        mSummaryTv.setText("共 " + mAllItems.size() + " 項（已停用 " + disabledCnt + " 項）");
        mAdapter.notifyDataSetChanged();
    }

    private void togglePackageAsync(PkgItem item) {
        boolean targetEnable = !item.enabled;
        mExecutor.execute(() -> {
            String cmd = targetEnable
                    ? ("pm enable " + PrivilegedHelper.shellQuote(item.packageName))
                    : ("pm disable-user --user 0 " + PrivilegedHelper.shellQuote(item.packageName));
            PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(cmd);
            mMainHandler.post(() -> {
                if (res.ok) {
                    item.enabled = targetEnable;
                    applyFilter();
                    Toast.makeText(this,
                            (targetEnable ? "已還原啟用: " : "已安全停用: ") + item.displayName,
                            Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "操作失敗: " + res.stderr, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void restoreAllDisabledAsync() {
        List<PkgItem> disabled = new ArrayList<>();
        for (PkgItem item : mAllItems) {
            if (!item.enabled) disabled.add(item);
        }
        if (disabled.isEmpty()) {
            Toast.makeText(this, "目前沒有已停用的系統元件", Toast.LENGTH_SHORT).show();
            return;
        }
        mExecutor.execute(() -> {
            int restored = 0;
            for (PkgItem item : disabled) {
                if (PrivilegedHelper.execRoot("pm enable " + PrivilegedHelper.shellQuote(item.packageName)).ok) {
                    item.enabled = true;
                    restored++;
                }
            }
            int finalRestored = restored;
            mMainHandler.post(() -> {
                applyFilter();
                Toast.makeText(this, "已還原 " + finalRestored + " 個系統元件", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private final class DebloatAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return mFiltered.size();
        }

        @Override
        public Object getItem(int position) {
            return mFiltered.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView titleTv, pkgTv;
            Button actionBtn;

            if (convertView == null) {
                row = new LinearLayout(DebloatManagerActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(UiKit.dp(DebloatManagerActivity.this, 14), UiKit.dp(DebloatManagerActivity.this, 10),
                        UiKit.dp(DebloatManagerActivity.this, 14), UiKit.dp(DebloatManagerActivity.this, 10));

                LinearLayout col = new LinearLayout(DebloatManagerActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                titleTv = new TextView(DebloatManagerActivity.this);
                titleTv.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
                titleTv.setTextSize(14f);
                col.addView(titleTv);

                pkgTv = new TextView(DebloatManagerActivity.this);
                pkgTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
                pkgTv.setTextSize(11f);
                col.addView(pkgTv);

                actionBtn = UiKit.makePillButton(DebloatManagerActivity.this, "停用", UiKit.COLOR_RED, Color.WHITE);
                row.addView(col);
                row.addView(actionBtn);
                row.setTag(new Object[]{titleTv, pkgTv, actionBtn});
            } else {
                row = (LinearLayout) convertView;
                Object[] h = (Object[]) row.getTag();
                titleTv = (TextView) h[0];
                pkgTv = (TextView) h[1];
                actionBtn = (Button) h[2];
            }

            PkgItem item = mFiltered.get(position);
            titleTv.setText(item.displayName);
            pkgTv.setText(item.packageName + (item.enabled ? " · 啟用中" : " · 已停用"));
            if (item.enabled) {
                actionBtn.setText("停用");
                actionBtn.setBackground(UiKit.roundedRect(DebloatManagerActivity.this, UiKit.COLOR_RED, 8, 0));
            } else {
                actionBtn.setText("還原");
                actionBtn.setBackground(UiKit.roundedRect(DebloatManagerActivity.this, UiKit.COLOR_GREEN, 8, 0));
            }
            actionBtn.setOnClickListener(v -> togglePackageAsync(item));
            return row;
        }
    }
}
