package com.nezha.control;

import android.app.Activity;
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
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Checkbox manager for TrickyStore / Integrity-Box target.txt.
 * Defaults to GMS, Play Store, and Google Wallet, plus user-selectable banking/payment apps.
 */
public class TargetListActivity extends Activity {

    private static final class AppItem {
        final String label;
        final String pkg;
        final boolean isCoreDefault;

        AppItem(String label, String pkg, boolean isCoreDefault) {
            this.label = label;
            this.pkg = pkg;
            this.isCoreDefault = isCoreDefault;
        }
    }

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private final List<AppItem> mAllApps = new ArrayList<>();
    private final Set<String> mSelected = new LinkedHashSet<>();

    private LinearLayout mListContainer;
    private TextView mStatusTv;
    private String mQuery = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        root.addView(UiKit.makeTopBar(this, "管理 target.txt 目標清單", this::finish));

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        int p = UiKit.dp(this, 14);
        controls.setPadding(p, p, p, UiKit.dp(this, 8));

        EditText searchEt = new EditText(this);
        searchEt.setHint("搜尋 App 名稱或套件名（如 bank、pay、wallet）...");
        searchEt.setHintTextColor(UiKit.COLOR_TEXT_SECONDARY);
        searchEt.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        searchEt.setSingleLine(true);
        searchEt.setBackground(UiKit.roundedRect(this, UiKit.COLOR_BG_ELEVATED, 10, UiKit.COLOR_BORDER));
        searchEt.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 10), UiKit.dp(this, 12), UiKit.dp(this, 10));
        searchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                mQuery = s != null ? s.toString().trim().toLowerCase(Locale.US) : "";
                renderList();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        controls.addView(searchEt);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        brLp.topMargin = UiKit.dp(this, 10);
        btnRow.setLayoutParams(brLp);

        Button defaultBtn = UiKit.makePillButton(this, "恢復預設三核心", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        defaultBtn.setOnClickListener(v -> {
            mSelected.addAll(IntegrityHelper.DEFAULT_TARGETS);
            renderList();
        });
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1Lp.rightMargin = UiKit.dp(this, 8);
        defaultBtn.setLayoutParams(b1Lp);
        btnRow.addView(defaultBtn);

        Button saveBtn = UiKit.makePillButton(this, "儲存 target.txt", UiKit.COLOR_GREEN, Color.WHITE);
        saveBtn.setOnClickListener(v -> saveTargetsAsync());
        LinearLayout.LayoutParams b2Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        saveBtn.setLayoutParams(b2Lp);
        btnRow.addView(saveBtn);

        controls.addView(btnRow);

        mStatusTv = new TextView(this);
        mStatusTv.setText("正在載入已安裝 App 與 target.txt...");
        mStatusTv.setTextColor(UiKit.COLOR_CYAN);
        mStatusTv.setTextSize(12f);
        mStatusTv.setPadding(0, UiKit.dp(this, 8), 0, 0);
        controls.addView(mStatusTv);

        root.addView(controls);

        ScrollView scroll = new ScrollView(this);
        mListContainer = new LinearLayout(this);
        mListContainer.setOrientation(LinearLayout.VERTICAL);
        mListContainer.setPadding(p, 0, p, p);
        scroll.addView(mListContainer);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));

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
            Set<String> current = IntegrityHelper.readTargetPackages();
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(PackageManager.GET_META_DATA);
            List<AppItem> items = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();

            for (ApplicationInfo ai : installed) {
                boolean isCore = IntegrityHelper.DEFAULT_TARGETS.contains(ai.packageName);
                boolean isUser = (ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0;
                if (!isCore && !isUser && !current.contains(ai.packageName)) continue;
                CharSequence lblCs = pm.getApplicationLabel(ai);
                String label = lblCs != null ? lblCs.toString() : ai.packageName;
                items.add(new AppItem(label, ai.packageName, isCore));
                seen.add(ai.packageName);
            }
            for (String defPkg : IntegrityHelper.DEFAULT_TARGETS) {
                if (!seen.contains(defPkg)) {
                    items.add(new AppItem(defPkg, defPkg, true));
                }
            }

            Collections.sort(items, (a, b) -> {
                if (a.isCoreDefault != b.isCoreDefault) return a.isCoreDefault ? -1 : 1;
                boolean aSel = current.contains(a.pkg);
                boolean bSel = current.contains(b.pkg);
                if (aSel != bSel) return aSel ? -1 : 1;
                return a.label.compareToIgnoreCase(b.label);
            });

            mMainHandler.post(() -> {
                mAllApps.clear();
                mAllApps.addAll(items);
                mSelected.clear();
                mSelected.addAll(current);
                renderList();
            });
        });
    }

    private void renderList() {
        mListContainer.removeAllViews();
        int shown = 0;
        for (AppItem item : mAllApps) {
            if (!mQuery.isEmpty()
                    && !item.label.toLowerCase(Locale.US).contains(mQuery)
                    && !item.pkg.toLowerCase(Locale.US).contains(mQuery)) {
                continue;
            }
            shown++;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(UiKit.roundedRect(this, UiKit.COLOR_BG_CARD, 12, UiKit.COLOR_BORDER));
            int pad = UiKit.dp(this, 12);
            row.setPadding(pad, UiKit.dp(this, 10), pad, UiKit.dp(this, 10));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            rLp.bottomMargin = UiKit.dp(this, 8);
            row.setLayoutParams(rLp);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView t = new TextView(this);
            t.setText(item.isCoreDefault ? ("[核心] " + item.label) : item.label);
            t.setTextColor(item.isCoreDefault ? UiKit.COLOR_CYAN : UiKit.COLOR_TEXT_PRIMARY);
            t.setTextSize(14f);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            col.addView(t);

            TextView p = new TextView(this);
            p.setText(item.pkg);
            p.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
            p.setTextSize(11f);
            col.addView(p);

            CheckBox cb = new CheckBox(this);
            cb.setChecked(mSelected.contains(item.pkg));
            cb.setOnCheckedChangeListener((b, checked) -> {
                if (checked) mSelected.add(item.pkg);
                else mSelected.remove(item.pkg);
                updateStatus();
            });
            row.setOnClickListener(v -> cb.setChecked(!cb.isChecked()));

            row.addView(col);
            row.addView(cb);
            mListContainer.addView(row);
        }
        updateStatus(shown);
    }

    private void updateStatus() {
        updateStatus(mListContainer.getChildCount());
    }

    private void updateStatus(int shown) {
        mStatusTv.setText("已勾選 " + mSelected.size() + " 個目標套件（目前顯示 " + shown + " 項）");
    }

    private void saveTargetsAsync() {
        Set<String> snap = new LinkedHashSet<>(mSelected);
        mExecutor.execute(() -> {
            IntegrityHelper.OpResult res = IntegrityHelper.writeTargetPackages(snap);
            mMainHandler.post(() -> {
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                if (res.ok) finish();
            });
        });
    }
}
