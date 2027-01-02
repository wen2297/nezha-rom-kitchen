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
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Manage Whitelist / Blacklist package list for FLAG_SECURE screenshot bypass.
 * Persists selected packages directly into persist.sys.nezha.ss_list_* properties.
 */
public class AppListActivity extends Activity {

    private static final class AppEntry {
        final String label;
        final String packageName;
        final boolean isSystem;

        AppEntry(String label, String packageName, boolean isSystem) {
            this.label = label;
            this.packageName = packageName;
            this.isSystem = isSystem;
        }
    }

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private final List<AppEntry> mAllApps = new ArrayList<>();
    private final List<AppEntry> mFilteredApps = new ArrayList<>();
    private final Set<String> mSelectedPackages = new LinkedHashSet<>();

    private boolean mShowSystem = false;
    private String mQuery = "";

    private TextView mStatusView;
    private AppAdapter mAdapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiTheme.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        int mode = PrivilegedHelper.getPropInt(NezhaProps.PROP_SCREENSHOT_MODE, NezhaProps.SCREENSHOT_OFF);
        String modeLabel = mode == NezhaProps.SCREENSHOT_WHITELIST
                ? "截圖白名單管理"
                : (mode == NezhaProps.SCREENSHOT_BLACKLIST ? "截圖黑名單管理" : "截圖 App 清單管理");
        root.addView(UiTheme.makeTopBar(this, modeLabel, this::finish));

        // Controls header
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(UiTheme.dp(this, 14), UiTheme.dp(this, 12), UiTheme.dp(this, 14), UiTheme.dp(this, 8));

        EditText searchBox = new EditText(this);
        searchBox.setHint("搜尋 App 名稱或 Package Name...");
        searchBox.setHintTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        searchBox.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        searchBox.setSingleLine(true);
        searchBox.setBackground(UiTheme.roundedRect(this, UiTheme.COLOR_BG_CARD, 12, UiTheme.COLOR_BORDER));
        searchBox.setPadding(UiTheme.dp(this, 14), UiTheme.dp(this, 10), UiTheme.dp(this, 14), UiTheme.dp(this, 10));
        searchBox.addTextChangedListener(new TextWatcher() {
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
        controls.addView(searchBox);

        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        filterRow.setPadding(0, UiTheme.dp(this, 10), 0, UiTheme.dp(this, 4));

        mStatusView = new TextView(this);
        mStatusView.setText("載入中...");
        mStatusView.setTextColor(UiTheme.COLOR_ACCENT);
        mStatusView.setTextSize(13f);
        mStatusView.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        filterRow.addView(mStatusView);

        TextView sysLabel = new TextView(this);
        sysLabel.setText("系統 App ");
        sysLabel.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        sysLabel.setTextSize(12f);
        filterRow.addView(sysLabel);

        Switch sysSwitch = new Switch(this);
        sysSwitch.setChecked(false);
        sysSwitch.setOnCheckedChangeListener((b, checked) -> {
            mShowSystem = checked;
            applyFilter();
        });
        filterRow.addView(sysSwitch);
        controls.addView(filterRow);

        // Action row: Clear All & Save
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setPadding(0, UiTheme.dp(this, 6), 0, 0);

        Button clearBtn = UiTheme.makePillButton(this, "清空清單", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clearLp.rightMargin = UiTheme.dp(this, 8);
        clearBtn.setLayoutParams(clearLp);
        clearBtn.setOnClickListener(v -> {
            mSelectedPackages.clear();
            mAdapter.notifyDataSetChanged();
            updateStatusText();
            saveSelectionsAsync();
        });
        actionRow.addView(clearBtn);

        Button saveBtn = UiTheme.makePillButton(this, "立即儲存並套用", UiTheme.COLOR_ACCENT, Color.WHITE);
        saveBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        saveBtn.setOnClickListener(v -> saveSelectionsAsync());
        actionRow.addView(saveBtn);

        controls.addView(actionRow);
        root.addView(controls);

        ListView listView = new ListView(this);
        listView.setDividerHeight(UiTheme.dp(this, 1));
        listView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));
        mAdapter = new AppAdapter();
        listView.setAdapter(mAdapter);
        root.addView(listView);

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
            Set<String> saved = NezhaProps.readScreenshotPackageList();
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(PackageManager.MATCH_ALL);
            List<AppEntry> entries = new ArrayList<>(installed.size());
            for (ApplicationInfo ai : installed) {
                CharSequence cs = ai.loadLabel(pm);
                String label = cs != null ? cs.toString() : ai.packageName;
                boolean isSys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                entries.add(new AppEntry(label, ai.packageName, isSys));
            }
            Collections.sort(entries, Comparator
                    .comparing((AppEntry e) -> !saved.contains(e.packageName))
                    .thenComparing(e -> e.label.toLowerCase(Locale.ROOT)));

            mMainHandler.post(() -> {
                mSelectedPackages.clear();
                mSelectedPackages.addAll(saved);
                mAllApps.clear();
                mAllApps.addAll(entries);
                applyFilter();
            });
        });
    }

    private void applyFilter() {
        mFilteredApps.clear();
        for (AppEntry e : mAllApps) {
            boolean selected = mSelectedPackages.contains(e.packageName);
            if (!mShowSystem && e.isSystem && !selected) {
                continue;
            }
            if (!mQuery.isEmpty()) {
                boolean matchLabel = e.label.toLowerCase(Locale.ROOT).contains(mQuery);
                boolean matchPkg = e.packageName.toLowerCase(Locale.ROOT).contains(mQuery);
                if (!matchLabel && !matchPkg) {
                    continue;
                }
            }
            mFilteredApps.add(e);
        }
        mAdapter.notifyDataSetChanged();
        updateStatusText();
    }

    private void updateStatusText() {
        mStatusView.setText("已選取 " + mSelectedPackages.size() + " 個 App（顯示 " + mFilteredApps.size() + " 項）");
    }

    private void saveSelectionsAsync() {
        Set<String> snapshot = new LinkedHashSet<>(mSelectedPackages);
        mExecutor.execute(() -> {
            boolean ok = NezhaProps.writeScreenshotPackageList(snapshot);
            mMainHandler.post(() -> Toast.makeText(
                    this,
                    ok ? ("已套用截圖清單（共 " + snapshot.size() + " 個 App，無需重啟）")
                       : "寫入系統屬性失敗，請確認 KernelSU Root 權限",
                    Toast.LENGTH_SHORT
            ).show());
        });
    }

    private final class AppAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return mFilteredApps.size();
        }

        @Override
        public Object getItem(int position) {
            return mFilteredApps.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView titleTv;
            TextView pkgTv;
            CheckBox cb;

            if (convertView == null) {
                row = new LinearLayout(AppListActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(UiTheme.dp(AppListActivity.this, 16), UiTheme.dp(AppListActivity.this, 10),
                        UiTheme.dp(AppListActivity.this, 16), UiTheme.dp(AppListActivity.this, 10));

                LinearLayout col = new LinearLayout(AppListActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                titleTv = new TextView(AppListActivity.this);
                titleTv.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
                titleTv.setTextSize(15f);
                col.addView(titleTv);

                pkgTv = new TextView(AppListActivity.this);
                pkgTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
                pkgTv.setTextSize(12f);
                col.addView(pkgTv);

                cb = new CheckBox(AppListActivity.this);
                cb.setClickable(false);
                cb.setFocusable(false);

                row.addView(col);
                row.addView(cb);
                row.setTag(new Object[]{titleTv, pkgTv, cb});
            } else {
                row = (LinearLayout) convertView;
                Object[] holder = (Object[]) row.getTag();
                titleTv = (TextView) holder[0];
                pkgTv = (TextView) holder[1];
                cb = (CheckBox) holder[2];
            }

            AppEntry entry = mFilteredApps.get(position);
            titleTv.setText(entry.label + (entry.isSystem ? " [系統]" : ""));
            pkgTv.setText(entry.packageName);
            boolean checked = mSelectedPackages.contains(entry.packageName);
            cb.setChecked(checked);

            row.setOnClickListener(v -> {
                if (mSelectedPackages.contains(entry.packageName)) {
                    mSelectedPackages.remove(entry.packageName);
                } else {
                    mSelectedPackages.add(entry.packageName);
                }
                cb.setChecked(mSelectedPackages.contains(entry.packageName));
                updateStatusText();
            });
            return row;
        }
    }
}
