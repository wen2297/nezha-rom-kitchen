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
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Per-App Device Spoofing manager UI (ROM-native, zero LSPosed).
 * Allows selecting third-party apps, applying built-in presets or custom Build fields,
 * and one-click force-stopping the target app so new spoofed props take effect immediately.
 */
public class SpoofManagerActivity extends Activity {

    private static final class AppRow {
        final String label;
        final String pkg;

        AppRow(String label, String pkg) {
            this.label = label;
            this.pkg = pkg;
        }
    }

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final List<AppRow> mAllApps = new ArrayList<>();
    private Map<String, JSONObject> mConfigured = new LinkedHashMap<>();

    private LinearLayout mListContainer;
    private TextView mStatusTv;
    private TextView mQuickStatusTv;
    private Button mPhotosDualBtn;
    private String mQuery = "";
    private boolean mPhotosPixelXl = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiTheme.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        root.addView(UiTheme.makeTopBar(this, "自訂 App 機型模擬管理", this::finish));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        int p = UiTheme.dp(this, 14);
        top.setPadding(p, p, p, UiTheme.dp(this, 8));

        // Quick-Action Card: Google Photos Dual Mode + Safe Pixel Experience One-Click
        LinearLayout quickCard = UiTheme.makeCard(this);
        quickCard.addView(UiTheme.makeSectionHeader(this, "Google 相簿雙模式與安全版 Pixel 體驗"));

        mQuickStatusTv = new TextView(this);
        mQuickStatusTv.setText("正在檢查 Google 相簿模擬狀態與 nezha_pixel_experience.xml...");
        mQuickStatusTv.setTextColor(UiTheme.COLOR_ACCENT);
        mQuickStatusTv.setTextSize(11.5f);
        mQuickStatusTv.setPadding(0, 0, 0, UiTheme.dp(this, 8));
        quickCard.addView(mQuickStatusTv);

        LinearLayout quickBtnRow = new LinearLayout(this);
        quickBtnRow.setOrientation(LinearLayout.HORIZONTAL);

        mPhotosDualBtn = UiTheme.makePillButton(this, "📸 相簿：切換 Pixel XL", UiTheme.COLOR_ACCENT, Color.WHITE);
        mPhotosDualBtn.setTextSize(11.5f);
        LinearLayout.LayoutParams qb1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mPhotosDualBtn.setLayoutParams(qb1);
        mPhotosDualBtn.setOnClickListener(v -> togglePhotosDualModeAsync());
        quickBtnRow.addView(mPhotosDualBtn);

        Button pixelExpBtn = UiTheme.makePillButton(this, "✨ Pixel 體驗一鍵套用", UiTheme.COLOR_GREEN, Color.WHITE);
        pixelExpBtn.setTextSize(11.5f);
        LinearLayout.LayoutParams qb2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        qb2.leftMargin = UiTheme.dp(this, 8);
        pixelExpBtn.setLayoutParams(qb2);
        pixelExpBtn.setOnClickListener(v -> applyPixelExperienceOneClickAsync());
        quickBtnRow.addView(pixelExpBtn);

        quickCard.addView(quickBtnRow);
        top.addView(quickCard);

        EditText searchEt = new EditText(this);
        searchEt.setHint("搜尋第三方 App 名稱或套件名...");
        searchEt.setHintTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        searchEt.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        searchEt.setSingleLine(true);
        searchEt.setBackground(UiTheme.roundedRect(this, UiTheme.COLOR_BG_ELEVATED, 10, UiTheme.COLOR_BORDER));
        searchEt.setPadding(UiTheme.dp(this, 12), UiTheme.dp(this, 10), UiTheme.dp(this, 12), UiTheme.dp(this, 10));
        searchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                mQuery = s != null ? s.toString().trim().toLowerCase(Locale.US) : "";
                renderList();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        top.addView(searchEt);

        mStatusTv = new TextView(this);
        mStatusTv.setText("載入已安裝 App 與機型模擬設定...");
        mStatusTv.setTextColor(UiTheme.COLOR_ACCENT);
        mStatusTv.setTextSize(12f);
        mStatusTv.setPadding(0, UiTheme.dp(this, 8), 0, 0);
        top.addView(mStatusTv);
        root.addView(top);

        ScrollView scroll = new ScrollView(this);
        mListContainer = new LinearLayout(this);
        mListContainer.setOrientation(LinearLayout.VERTICAL);
        mListContainer.setPadding(p, 0, p, p);
        scroll.addView(mListContainer);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        loadAppsAsync();
    }

    @Override
    protected void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void togglePhotosDualModeAsync() {
        final boolean target = !mPhotosPixelXl;
        mExecutor.execute(() -> {
            OpResult res = SpoofHelper.setAppProfile(
                    SpoofHelper.PHOTOS_PKG, SpoofHelper.PRESET_PIXEL_XL, target
            );
            if (res.ok) {
                SpoofHelper.forceStopPackage(SpoofHelper.PHOTOS_PKG);
            }
            mMainHandler.post(() -> {
                Toast.makeText(
                        this,
                        res.ok
                                ? (target ? "已切換 Google 相簿為 Pixel XL 無限原始畫質並強停重載" : "已還原 Google 相簿為原廠機型")
                                : res.message,
                        Toast.LENGTH_LONG
                ).show();
                loadAppsAsync();
            });
        });
    }

    private void applyPixelExperienceOneClickAsync() {
        mExecutor.execute(() -> {
            OpResult res = SpoofHelper.applyPixelExperienceOneClick();
            mMainHandler.post(() -> {
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                loadAppsAsync();
            });
        });
    }

    private void loadAppsAsync() {
        mExecutor.execute(() -> {
            Map<String, JSONObject> cfg = SpoofHelper.readAllConfiguredApps();
            final boolean photosXl = SpoofHelper.isGooglePhotosPixelXlEnabled();
            final boolean aiCoreOn = SpoofHelper.isAiCoreOverrideEnabled();
            final boolean hasPixelXml = SpoofHelper.hasPixelExperienceSysconfig();
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> installed = pm.getInstalledApplications(PackageManager.GET_META_DATA);
            List<AppRow> rows = new ArrayList<>();

            for (ApplicationInfo ai : installed) {
                if (SpoofHelper.isProtected(ai.packageName)) continue;
                boolean isUser = (ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0;
                boolean isPhotos = SpoofHelper.PHOTOS_PKG.equals(ai.packageName);
                boolean isAiCore = SpoofHelper.AICORE_PKG.equals(ai.packageName);
                boolean isConfigured = cfg.containsKey(ai.packageName);
                if (!isUser && !isPhotos && !isAiCore && !isConfigured) continue;
                CharSequence cs = pm.getApplicationLabel(ai);
                String label = cs != null ? cs.toString() : ai.packageName;
                rows.add(new AppRow(label, ai.packageName));
            }
            Collections.sort(rows, (a, b) -> {
                boolean ac = cfg.containsKey(a.pkg);
                boolean bc = cfg.containsKey(b.pkg);
                if (ac != bc) return ac ? -1 : 1;
                return a.label.compareToIgnoreCase(b.label);
            });

            mMainHandler.post(() -> {
                mConfigured = cfg;
                mPhotosPixelXl = photosXl;
                if (mPhotosDualBtn != null) {
                    mPhotosDualBtn.setText(photosXl ? "📸 相簿：Pixel XL ✓" : "📸 相簿：原廠機型");
                }
                if (mQuickStatusTv != null) {
                    mQuickStatusTv.setText(
                            "相簿：" + (photosXl ? "Pixel XL 無限畫質" : "原廠")
                                    + " · AICore：" + (aiCoreOn ? "Pixel 11 Pro XL" : "原廠")
                                    + " · sysconfig：" + (hasPixelXml ? "已部署 ✓" : "待刷入")
                    );
                }
                mAllApps.clear();
                mAllApps.addAll(rows);
                renderList();
            });
        });
    }

    private void renderList() {
        mListContainer.removeAllViews();
        int shown = 0;
        for (AppRow app : mAllApps) {
            if (!mQuery.isEmpty()
                    && !app.label.toLowerCase(Locale.US).contains(mQuery)
                    && !app.pkg.toLowerCase(Locale.US).contains(mQuery)) {
                continue;
            }
            shown++;
            JSONObject entry = mConfigured.get(app.pkg);
            boolean active = entry != null && entry.optBoolean("enabled", false);

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(UiTheme.roundedRect(
                    this, UiTheme.COLOR_BG_CARD, 12,
                    active ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_BORDER
            ));
            int pad = UiTheme.dp(this, 12);
            card.setPadding(pad, UiTheme.dp(this, 10), pad, UiTheme.dp(this, 10));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            cLp.bottomMargin = UiTheme.dp(this, 8);
            card.setLayoutParams(cLp);

            TextView titleTv = new TextView(this);
            titleTv.setText(active ? ("● " + app.label) : app.label);
            titleTv.setTextColor(active ? UiTheme.COLOR_ACCENT : UiTheme.COLOR_TEXT_PRIMARY);
            titleTv.setTextSize(14f);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(titleTv);

            TextView pkgTv = new TextView(this);
            String detail = app.pkg;
            if (active) {
                detail += "\n已模擬：" + entry.optString("MODEL", "") + " (" + entry.optString("DEVICE", "") + ")";
            }
            pkgTv.setText(detail);
            pkgTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
            pkgTv.setTextSize(11.5f);
            pkgTv.setPadding(0, UiTheme.dp(this, 2), 0, UiTheme.dp(this, 8));
            card.addView(pkgTv);

            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.END);

            Button pickBtn = UiTheme.makePillButton(this, active ? "變更機型" : "設定模擬", UiTheme.COLOR_ACCENT, Color.WHITE);
            pickBtn.setOnClickListener(v -> showPresetChooserDialog(app, entry));
            btnRow.addView(pickBtn);

            if (active) {
                Button stopBtn = UiTheme.makePillButton(this, "強停生效", UiTheme.COLOR_GREEN, Color.WHITE);
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                );
                sLp.leftMargin = UiTheme.dp(this, 6);
                stopBtn.setLayoutParams(sLp);
                stopBtn.setOnClickListener(v -> forceStopAsync(app));
                btnRow.addView(stopBtn);

                Button clearBtn = UiTheme.makePillButton(this, "關閉", UiTheme.COLOR_RED, Color.WHITE);
                LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                );
                clLp.leftMargin = UiTheme.dp(this, 6);
                clearBtn.setLayoutParams(clLp);
                clearBtn.setOnClickListener(v -> applyProfileAsync(app, SpoofHelper.PRESET_PIXEL_XL, false));
                btnRow.addView(clearBtn);
            }

            card.addView(btnRow);
            mListContainer.addView(card);
        }
        mStatusTv.setText("已啟用模擬 " + mConfigured.size() + " 個 App（顯示 " + shown + " 項，系統核心黑名單已自動排除）");
    }

    private void showPresetChooserDialog(AppRow app, JSONObject existing) {
        String[] labels = new String[SpoofHelper.ALL_PRESETS.length + 1];
        for (int i = 0; i < SpoofHelper.ALL_PRESETS.length; i++) {
            labels[i] = SpoofHelper.ALL_PRESETS[i].label;
        }
        labels[SpoofHelper.ALL_PRESETS.length] = "手動自訂 Build 欄位...";

        new AlertDialog.Builder(this)
                .setTitle("選擇模擬機型：" + app.label)
                .setItems(labels, (d, which) -> {
                    if (which < SpoofHelper.ALL_PRESETS.length) {
                        SpoofHelper.DeviceProfile chosen = SpoofHelper.ALL_PRESETS[which];
                        if (SpoofHelper.PRESET_IPHONE_17_PRO_MAX.presetId.equals(chosen.presetId)) {
                            new AlertDialog.Builder(this)
                                    .setTitle("iPhone 機型字串提示")
                                    .setMessage("僅偽裝機型字串（如社群顯示），不會轉為 iOS；遊戲高幀率請改選 Android 旗艦。")
                                    .setPositiveButton("確定套用", (d2, w2) -> applyProfileAsync(app, chosen, true))
                                    .setNegativeButton("取消", null)
                                    .show();
                        } else {
                            applyProfileAsync(app, chosen, true);
                        }
                    } else {
                        showCustomProfileDialog(app, existing);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showCustomProfileDialog(AppRow app, JSONObject existing) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int p = UiTheme.dp(this, 16);
        form.setPadding(p, p, p, p);

        EditText etBrand = makeField(form, "BRAND", existing != null ? existing.optString("BRAND", "google") : "google");
        EditText etMfr = makeField(form, "MANUFACTURER", existing != null ? existing.optString("MANUFACTURER", "Google") : "Google");
        EditText etDev = makeField(form, "DEVICE", existing != null ? existing.optString("DEVICE", "marlin") : "marlin");
        EditText etProd = makeField(form, "PRODUCT", existing != null ? existing.optString("PRODUCT", "marlin") : "marlin");
        EditText etModel = makeField(form, "MODEL", existing != null ? existing.optString("MODEL", "Pixel XL") : "Pixel XL");
        EditText etFp = makeField(form, "FINGERPRINT", existing != null ? existing.optString("FINGERPRINT", "") : "");

        ScrollView sv = new ScrollView(this);
        sv.addView(form);

        new AlertDialog.Builder(this)
                .setTitle("手動自訂機型：" + app.label)
                .setView(sv)
                .setPositiveButton("儲存並套用", (d, w) -> {
                    SpoofHelper.DeviceProfile custom = new SpoofHelper.DeviceProfile(
                            "custom",
                            etModel.getText().toString().trim(),
                            etBrand.getText().toString().trim(),
                            etMfr.getText().toString().trim(),
                            etDev.getText().toString().trim(),
                            etProd.getText().toString().trim(),
                            etModel.getText().toString().trim(),
                            etFp.getText().toString().trim()
                    );
                    applyProfileAsync(app, custom, true);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private EditText makeField(LinearLayout parent, String hint, String value) {
        TextView lbl = new TextView(this);
        lbl.setText(hint);
        lbl.setTextSize(12f);
        parent.addView(lbl);

        EditText et = new EditText(this);
        et.setText(value);
        et.setSingleLine(true);
        parent.addView(et);
        return et;
    }

    private void applyProfileAsync(AppRow app, SpoofHelper.DeviceProfile profile, boolean enable) {
        mExecutor.execute(() -> {
            OpResult res = SpoofHelper.setAppProfile(app.pkg, profile, enable);
            mMainHandler.post(() -> {
                Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show();
                loadAppsAsync();
            });
        });
    }

    private void forceStopAsync(AppRow app) {
        mExecutor.execute(() -> {
            boolean ok = SpoofHelper.forceStopPackage(app.pkg);
            mMainHandler.post(() -> Toast.makeText(
                    this,
                    ok ? ("已強制停止 " + app.label + "，下次開啟即套用新機型") : "強制停止失敗",
                    Toast.LENGTH_SHORT
            ).show());
        });
    }
}
