package com.nezha.control;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Single-track Keybox & Play Integrity conflict manager.
 *
 * - Scans /data/adb/modules/ for conflicting integrity modules
 *   (integrity-box, tricky_store, playintegrityfix, teesimulator, etc.).
 * - Parses local Keybox XML validity + certificate Subject & NotAfter expiry date ONLY.
 *   Private key material is NEVER printed to UI or logs.
 * - Provides mutually exclusive actions:
 *     1. 「純 ROM 原生接管」: keybox_enable=1 + confirm-gated disable of conflicting modules
 *     2. 「交給外掛模組」: keybox_enable=0 to prevent dual-track conflicts
 */
public class IntegrityManagerActivity extends Activity {

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private TextView mKeyboxStatusTv;
    private TextView mConflictTv;
    private TextView mAttestResultTv;
    private List<String> mActiveConflicts = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(UiKit.COLOR_BG_PAGE);
        sv.setFitsSystemWindows(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = UiKit.dp(this, 14);
        root.setPadding(p, p, p, p);

        // Card 1: ROM Native Keybox Summary (NO private key ever shown)
        LinearLayout kbCard = UiKit.makeCard(this);
        kbCard.addView(UiKit.makeSectionHeader(this, "ROM 原生 Keybox 狀態（絕不印出私鑰）"));

        mKeyboxStatusTv = new TextView(this);
        mKeyboxStatusTv.setText("正在讀取 Keybox 狀態與憑證有效期限...");
        mKeyboxStatusTv.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        mKeyboxStatusTv.setTextSize(12.5f);
        mKeyboxStatusTv.setLineSpacing(UiKit.dp(this, 3), 1f);
        kbCard.addView(mKeyboxStatusTv);
        root.addView(kbCard);

        // Card 2: Conflicting KSU Integrity Modules
        LinearLayout conflictCard = UiKit.makeCard(this);
        conflictCard.addView(UiKit.makeSectionHeader(this, "認證模組衝突偵測 (/data/adb/modules/)"));

        mConflictTv = new TextView(this);
        mConflictTv.setText("正在掃描可能衝突的外掛模組...");
        mConflictTv.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        mConflictTv.setTextSize(12.5f);
        mConflictTv.setLineSpacing(UiKit.dp(this, 3), 1f);
        conflictCard.addView(mConflictTv);
        root.addView(conflictCard);

        // Card 3: Mutually Exclusive Mode Selection
        LinearLayout modeCard = UiKit.makeCard(this);
        modeCard.addView(UiKit.makeSectionHeader(this, "單軌互斥接管切換（避免雙軌打架）"));

        Button nativeBtn = UiKit.makePillButton(this, "純 ROM 原生接管（啟用 Keybox + 停用衝突模組）", UiKit.COLOR_BLUE, Color.WHITE);
        nativeBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        nativeBtn.setOnClickListener(v -> confirmNativeTakeover());
        modeCard.addView(nativeBtn);

        Button moduleBtn = UiKit.makePillButton(this, "交給外掛模組（關閉 ROM 原生 Keybox）", UiKit.COLOR_PILL_OFF, UiKit.COLOR_TEXT_PRIMARY);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        mp.topMargin = UiKit.dp(this, 8);
        moduleBtn.setLayoutParams(mp);
        moduleBtn.setOnClickListener(v -> switchToExternalModules());
        modeCard.addView(moduleBtn);

        Button refreshBtn = UiKit.makePillButton(this, "重新整理狀態", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_CYAN);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        rp.topMargin = UiKit.dp(this, 8);
        refreshBtn.setLayoutParams(rp);
        refreshBtn.setOnClickListener(v -> refreshAsync());
        modeCard.addView(refreshBtn);
        root.addView(modeCard);

        // Card 4: Local Keybox Attestation Chain Self-Test + One-Click External Play Integrity Checks
        LinearLayout testCard = UiKit.makeCard(this);
        testCard.addView(UiKit.makeSectionHeader(this, "本機憑證鏈實測與一鍵三綠檢查"));

        mAttestResultTv = new TextView(this);
        mAttestResultTv.setText("點擊下方按鈕於本機產生暫時 EC 金鑰驗證 Keybox 憑證鏈（測完即自動刪除金鑰）。");
        mAttestResultTv.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        mAttestResultTv.setTextSize(12f);
        mAttestResultTv.setLineSpacing(UiKit.dp(this, 3), 1f);
        mAttestResultTv.setPadding(0, 0, 0, UiKit.dp(this, 8));
        testCard.addView(mAttestResultTv);

        Button selfTestBtn = UiKit.makePillButton(this, "執行本機 Keybox 憑證鏈實測", UiKit.COLOR_GREEN, Color.WHITE);
        selfTestBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        selfTestBtn.setOnClickListener(v -> runAttestationSelfTestAsync());
        testCard.addView(selfTestBtn);

        Button extCheckBtn = UiKit.makePillButton(this, "開啟 Play Integrity 檢查 (SPIC / YASNAC)", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_CYAN);
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        ep.topMargin = UiKit.dp(this, 8);
        extCheckBtn.setLayoutParams(ep);
        extCheckBtn.setOnClickListener(v -> openExternalIntegrityChecker());
        testCard.addView(extCheckBtn);

        Button playStoreBtn = UiKit.makePillButton(this, "開啟 Play 商店（設定 → 開發者選項檢查）", UiKit.COLOR_BG_ELEVATED, UiKit.COLOR_TEXT_PRIMARY);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        pp.topMargin = UiKit.dp(this, 8);
        playStoreBtn.setLayoutParams(pp);
        playStoreBtn.setOnClickListener(v -> openPlayStore());
        testCard.addView(playStoreBtn);

        root.addView(testCard);

        sv.addView(root);
        setContentView(sv);
        refreshAsync();
    }

    @Override
    protected void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void refreshAsync() {
        mExecutor.execute(() -> {
            final boolean kbEnabled = PrivilegedHelper.getPropBool(IntegrityHelper.PROP_KEYBOX_ENABLE, false);
            final String kbSummary = inspectKeyboxMetadataSafe();
            final boolean kbWarn = kbSummary.contains("⚠") || kbSummary.contains("已過期") || kbSummary.contains("未放置");
            final List<String> conflicts = detectActiveIntegrityModules();
            mMain.post(() -> {
                mActiveConflicts = conflicts;
                mKeyboxStatusTv.setText(
                        "• 原生開關 (keybox_enable)：" + (kbEnabled ? "啟用中 (1)" : "已關閉 (0)") + "\n"
                                + kbSummary
                );
                mKeyboxStatusTv.setTextColor(kbWarn ? Color.parseColor("#FCA5A5") : UiKit.COLOR_TEXT_PRIMARY);

                if (conflicts.isEmpty()) {
                    mConflictTv.setText("✓ 未偵測到啟用中的衝突認證模組（integrity-box / tricky_store / playintegrityfix）。");
                    mConflictTv.setTextColor(UiKit.COLOR_GREEN);
                } else {
                    StringBuilder sb = new StringBuilder();
                    sb.append("⚠ 偵測到以下啟用中的認證相關模組：\n");
                    for (String m : conflicts) {
                        sb.append("  • ").append(m).append('\n');
                    }
                    sb.append("\n若同時啟用「ROM 原生 Keybox」會造成雙軌衝突，可能導致 Play 商店顯示「修正裝置」。");
                    mConflictTv.setText(sb.toString());
                    mConflictTv.setTextColor(UiKit.COLOR_AMBER);
                }
            });
        });
    }

    /**
     * Read certificate Subject & NotAfter ONLY. Never prints private key PEM or raw XML.
     */
    private static String inspectKeyboxMetadataSafe() {
        SuExecutor.Result res = SuExecutor.execRoot(
                "VAL=$(settings get secure " + IntegrityHelper.SECURE_KEY_KEYBOX_XML + " 2>/dev/null)\n"
                        + "if [ -n \"$VAL\" ] && [ \"$VAL\" != 'null' ]; then echo \"$VAL\"; "
                        + "elif [ -s " + IntegrityHelper.KEYBOX_PATH + " ]; then cat " + IntegrityHelper.KEYBOX_PATH + "; fi"
        );
        if (!res.ok || res.stdout == null || res.stdout.trim().isEmpty()) {
            return "⚠ 未放置 Keybox 檔案（請先於主頁「三綠Keybox」分頁匯入）。";
        }
        String xml = res.stdout.trim();
        if (!xml.startsWith("<")) {
            try {
                xml = new String(Base64.decode(xml, Base64.DEFAULT), StandardCharsets.UTF_8).trim();
            } catch (Throwable ignored) {
            }
        }
        if (!xml.contains("<AndroidAttestation") || !xml.contains("<CertificateChain")) {
            return "⚠ Keybox XML 結構不完整（缺少必要標籤）。";
        }
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            try {
                f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            } catch (Throwable ignored) {
            }
            Document doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            NodeList certs = doc.getElementsByTagName("Certificate");
            if (certs.getLength() == 0) {
                return "⚠ Keybox 內未包含任何憑證。";
            }
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            X509Certificate leaf = (X509Certificate) cf.generateCertificate(
                    new ByteArrayInputStream(certs.item(0).getTextContent().trim().getBytes(StandardCharsets.UTF_8))
            );
            String subject = leaf.getSubjectX500Principal().getName();
            Date notAfter = leaf.getNotAfter();
            boolean expired = notAfter != null && notAfter.getTime() < System.currentTimeMillis();
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            String expStr = notAfter != null ? sdf.format(notAfter) : "未知";
            return "• XML 結構：完整（共 " + certs.getLength() + " 張憑證，私鑰已隱藏）\n"
                    + "• 憑證主體：" + subject + "\n"
                    + "• 到期日：" + expStr + (expired ? " ⚠（已過期！）" : " ✓");
        } catch (Throwable t) {
            return "⚠ 憑證解析失敗：" + t.getMessage();
        }
    }

    private static List<String> detectActiveIntegrityModules() {
        List<String> hits = new ArrayList<>();
        String script =
                "for d in /data/adb/modules/*; do\n"
                        + "  [ -d \"$d\" ] || continue\n"
                        + "  [ -f \"$d/disable\" ] && continue\n"
                        + "  [ -f \"$d/remove\" ] && continue\n"
                        + "  nm=$(basename \"$d\")\n"
                        + "  case \"$(echo \"$nm\" | tr 'A-Z' 'a-z')\" in\n"
                        + "    *integrity*|*tricky*|*playintegrity*|*pif*|*teesim*|*yurikey*) echo \"$nm\" ;;\n"
                        + "  esac\n"
                        + "done\n";
        SuExecutor.Result res = SuExecutor.execRoot(script);
        if (res.ok && res.stdout != null) {
            for (String line : res.stdout.split("\\r?\\n")) {
                String t = line.trim();
                if (!t.isEmpty()) hits.add(t);
            }
        }
        return hits;
    }

    private void confirmNativeTakeover() {
        String msg = mActiveConflicts.isEmpty()
                ? "將開啟 persist.sys.nezha.keybox_enable=1，並建議重啟後清除 Play 商店資料。"
                : "將開啟 persist.sys.nezha.keybox_enable=1，並為以下衝突模組寫入 disable 停用檔：\n"
                + String.join("、", mActiveConflicts)
                + "\n\n完成後請重啟手機並清除 Play 商店資料。確定繼續？";
        new AlertDialog.Builder(this)
                .setTitle("純 ROM 原生接管")
                .setMessage(msg)
                .setPositiveButton("確定接管", (d, w) -> mExecutor.execute(() -> {
                    boolean ok = IntegrityHelper.setKeyboxEnabled(true);
                    for (String mod : mActiveConflicts) {
                        SuExecutor.execRoot("touch " + SuExecutor.shellQuote("/data/adb/modules/" + mod + "/disable"));
                    }
                    mMain.post(() -> {
                        Toast.makeText(
                                this,
                                ok ? "已切換為純 ROM 原生接管（請重啟後清除 Play 商店資料）" : "切換失敗",
                                Toast.LENGTH_LONG
                        ).show();
                        refreshAsync();
                    });
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private void switchToExternalModules() {
        mExecutor.execute(() -> {
            boolean ok = IntegrityHelper.setKeyboxEnabled(false);
            mMain.post(() -> {
                Toast.makeText(
                        this,
                        ok ? "已關閉 ROM 原生 Keybox，改交給外掛模組接管（零雙軌衝突）" : "切換失敗",
                        Toast.LENGTH_LONG
                ).show();
                refreshAsync();
            });
        });
    }

    private void runAttestationSelfTestAsync() {
        mAttestResultTv.setText("正在產生暫時 EC 金鑰並向 AndroidKeyStore 請求憑證鏈...");
        mAttestResultTv.setTextColor(UiKit.COLOR_CYAN);
        mExecutor.execute(() -> {
            IntegrityHelper.AttestationSelfTestResult r = IntegrityHelper.runLocalAttestationSelfTest();
            mMain.post(() -> {
                mAttestResultTv.setText(r.report);
                mAttestResultTv.setTextColor(r.intercepted ? UiKit.COLOR_GREEN : UiKit.COLOR_AMBER);
            });
        });
    }

    private void openExternalIntegrityChecker() {
        String[] pkgs = {
                "gr.nikolasspyr.integritycheck",
                "com.henrikherzig.playintegritychecker"
        };
        for (String pkg : pkgs) {
            try {
                Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(launch);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            startActivity(new Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=gr.nikolasspyr.integritycheck")
            ));
        } catch (Throwable t) {
            try {
                startActivity(new Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=gr.nikolasspyr.integritycheck")
                ));
            } catch (Throwable ignored) {
                Toast.makeText(this, "找不到 Play 商店或瀏覽器可開啟檢查工具頁面", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void openPlayStore() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage("com.android.vending");
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(launch);
                return;
            }
            Toast.makeText(this, "未找到 Play 商店 (com.android.vending)", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "開啟 Play 商店失敗：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }
}
