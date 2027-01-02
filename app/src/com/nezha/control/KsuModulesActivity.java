package com.nezha.control;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * KernelSU status & installed modules inspector + quick KernelSU Manager launcher.
 */
public class KsuModulesActivity extends Activity {

    private static final String[] KSU_MANAGER_PACKAGES = {
            "me.weishu.kernelsu",
            "com.rifsxd.ksunext",
            "com.sukisu.ultra",
            "com.shirkneko.ksu"
    };

    private static final class ModuleInfo {
        String id = "";
        String name = "";
        String version = "";
        String author = "";
        String description = "";
        boolean disabled = false;
        boolean pendingRemove = false;
    }

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private TextView mKsuStatusTv;
    private TextView mStackHealthTv;
    private LinearLayout mModulesContainer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiTheme.COLOR_BG_PAGE);
        root.setFitsSystemWindows(true);

        root.addView(UiTheme.makeTopBar(this, "KernelSU 模組狀態檢視", this::finish));

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int p = UiTheme.dp(this, 16);
        content.setPadding(p, p, p, p);

        // Status Card
        LinearLayout statusCard = UiTheme.makeCard(this);
        statusCard.addView(UiTheme.makeSectionHeader(this, "KernelSU 執行環境"));

        mKsuStatusTv = new TextView(this);
        mKsuStatusTv.setText("正在查詢 ksud 版本與 Root 權限...");
        mKsuStatusTv.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        mKsuStatusTv.setTextSize(14f);
        statusCard.addView(mKsuStatusTv);

        mStackHealthTv = new TextView(this);
        mStackHealthTv.setText("");
        mStackHealthTv.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        mStackHealthTv.setTextSize(12f);
        mStackHealthTv.setPadding(0, UiTheme.dp(this, 6), 0, UiTheme.dp(this, 12));
        statusCard.addView(mStackHealthTv);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        Button launchBtn = UiTheme.makePillButton(this, "開啟 KSU 管理器", UiTheme.COLOR_ACCENT, Color.WHITE);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = UiTheme.dp(this, 8);
        launchBtn.setLayoutParams(lp1);
        launchBtn.setOnClickListener(v -> launchKsuManager(this));
        btnRow.addView(launchBtn);

        Button refreshBtn = UiTheme.makePillButton(this, "重新整理", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        refreshBtn.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        refreshBtn.setOnClickListener(v -> loadKsuInfoAsync());
        btnRow.addView(refreshBtn);

        statusCard.addView(btnRow);
        content.addView(statusCard);

        // Modules List Card
        mModulesContainer = UiTheme.makeCard(this);
        mModulesContainer.addView(UiTheme.makeSectionHeader(this, "已安裝模組 (/data/adb/modules)"));
        content.addView(mModulesContainer);

        scroll.addView(content);
        root.addView(scroll);
        setContentView(root);

        loadKsuInfoAsync();
    }

    @Override
    protected void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    public static void launchKsuManager(Activity host) {
        PackageManager pm = host.getPackageManager();
        for (String pkg : KSU_MANAGER_PACKAGES) {
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                host.startActivity(launch);
                return;
            }
        }
        Toast.makeText(host, "尚未安裝 KernelSU 管理器 App（請安裝官方 KernelSU Manager）", Toast.LENGTH_LONG).show();
    }

    private void loadKsuInfoAsync() {
        mExecutor.execute(() -> {
            PrivilegedHelper.ExecResult verRes = PrivilegedHelper.execRoot("/data/adb/ksud -V");
            String ksuVer = verRes.ok && !verRes.stdout.trim().isEmpty()
                    ? verRes.stdout.trim()
                    : "未偵測到 ksud（請確認已刷入 KSU init_boot 並授權 Root）";

            String shellScript =
                    "for d in /data/adb/modules/*; do "
                    + "[ -d \"$d\" ] || continue; "
                    + "echo \"===MOD===\"; "
                    + "echo \"dir=$(basename \"$d\")\"; "
                    + "[ -f \"$d/disable\" ] && echo \"disabled=1\" || echo \"disabled=0\"; "
                    + "[ -f \"$d/remove\" ] && echo \"remove=1\" || echo \"remove=0\"; "
                    + "[ -f \"$d/module.prop\" ] && cat \"$d/module.prop\"; "
                    + "done";
            PrivilegedHelper.ExecResult modRes = PrivilegedHelper.execRoot(shellScript);
            List<ModuleInfo> modules = parseModules(modRes.stdout);

            boolean hasZygisk = false;
            boolean hasIntegrity = false;
            for (ModuleInfo m : modules) {
                String hay = (m.id + " " + m.name).toLowerCase();
                if (!m.disabled && (hay.contains("zygisk"))) hasZygisk = true;
                if (!m.disabled && (hay.contains("integrity") || hay.contains("tricky") || hay.contains("pif"))) {
                    hasIntegrity = true;
                }
            }

            boolean finalZygisk = hasZygisk;
            boolean finalIntegrity = hasIntegrity;
            mMainHandler.post(() -> renderModules(ksuVer, verRes.ok, finalZygisk, finalIntegrity, modules));
        });
    }

    private List<ModuleInfo> parseModules(String output) {
        List<ModuleInfo> list = new ArrayList<>();
        if (output == null || output.trim().isEmpty()) return list;

        ModuleInfo cur = null;
        for (String line : output.split("\n")) {
            line = line.trim();
            if ("===MOD===".equals(line)) {
                cur = new ModuleInfo();
                list.add(cur);
                continue;
            }
            if (cur == null || !line.contains("=")) continue;
            int idx = line.indexOf('=');
            String k = line.substring(0, idx).trim();
            String v = line.substring(idx + 1).trim();
            switch (k) {
                case "dir":
                    if (cur.id.isEmpty()) cur.id = v;
                    break;
                case "id":
                    cur.id = v;
                    break;
                case "name":
                    cur.name = v;
                    break;
                case "version":
                    cur.version = v;
                    break;
                case "author":
                    cur.author = v;
                    break;
                case "description":
                    cur.description = v;
                    break;
                case "disabled":
                    cur.disabled = "1".equals(v);
                    break;
                case "remove":
                    cur.pendingRemove = "1".equals(v);
                    break;
                default:
                    break;
            }
        }
        return list;
    }

    private void renderModules(
            String ksuVer,
            boolean ksuReady,
            boolean hasZygisk,
            boolean hasIntegrity,
            List<ModuleInfo> modules
    ) {
        mKsuStatusTv.setText((ksuReady ? "● " : "○ ") + ksuVer);
        mKsuStatusTv.setTextColor(ksuReady ? UiTheme.COLOR_GREEN : UiTheme.COLOR_AMBER);

        String stackText = "ZygiskNext / ReZygisk: " + (hasZygisk ? "已啟用 ✓" : "未偵測")
                + "   |   Integrity-Box: " + (hasIntegrity ? "已啟用 ✓" : "未偵測");
        mStackHealthTv.setText(stackText);

        mModulesContainer.removeAllViews();
        mModulesContainer.addView(UiTheme.makeSectionHeader(this, "已安裝模組（共 " + modules.size() + " 個）"));

        if (modules.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("目前沒有已安裝的 KernelSU 模組。\n請於電腦端執行 ./scripts/install_ksu_modules.sh 依序安裝 ZygiskNext/ReZygisk 與 Integrity-Box。");
            empty.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
            empty.setTextSize(13f);
            mModulesContainer.addView(empty);
            return;
        }

        for (int i = 0; i < modules.size(); i++) {
            ModuleInfo m = modules.get(i);
            if (i > 0) mModulesContainer.addView(UiTheme.makeDivider(this));

            LinearLayout header = new LinearLayout(this);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);

            TextView nameTv = new TextView(this);
            nameTv.setText((m.name.isEmpty() ? m.id : m.name) + (m.version.isEmpty() ? "" : "  " + m.version));
            nameTv.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
            nameTv.setTextSize(14f);
            nameTv.setTypeface(Typeface.DEFAULT_BOLD);
            nameTv.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            header.addView(nameTv);

            TextView badge = new TextView(this);
            String badgeTxt = m.pendingRemove ? "待移除" : (m.disabled ? "已停用" : "運行中");
            int badgeColor = m.pendingRemove ? UiTheme.COLOR_RED : (m.disabled ? UiTheme.COLOR_AMBER : UiTheme.COLOR_GREEN);
            badge.setText(badgeTxt);
            badge.setTextColor(Color.WHITE);
            badge.setTextSize(11f);
            badge.setPadding(UiTheme.dp(this, 8), UiTheme.dp(this, 2), UiTheme.dp(this, 8), UiTheme.dp(this, 2));
            badge.setBackground(UiTheme.roundedRect(this, badgeColor, 8, 0));
            header.addView(badge);
            mModulesContainer.addView(header);

            TextView meta = new TextView(this);
            meta.setText("ID: " + m.id + (m.author.isEmpty() ? "" : " · 作者: " + m.author));
            meta.setTextColor(UiTheme.COLOR_ACCENT);
            meta.setTextSize(11f);
            meta.setPadding(0, UiTheme.dp(this, 2), 0, 0);
            mModulesContainer.addView(meta);

            if (!m.description.isEmpty()) {
                TextView desc = new TextView(this);
                desc.setText(m.description);
                desc.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
                desc.setTextSize(12f);
                desc.setPadding(0, UiTheme.dp(this, 3), 0, 0);
                mModulesContainer.addView(desc);
            }
        }
    }
}
