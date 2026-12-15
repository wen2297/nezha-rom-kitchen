package com.nezha.control;

import android.os.Build;

import org.w3c.dom.Document;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Module-agnostic Play Integrity / Google Pay control backend.
 * Compatible with TrickyStore / TEESimulator (/data/adb/tricky_store/)
 * and Integrity-Box (/data/adb/Box-Brain/).
 */
public final class IntegrityHelper {

    public static final String DIR_TRICKY_STORE = "/data/adb/tricky_store";
    public static final String DIR_BOX_BRAIN = "/data/adb/Box-Brain";

    public static final List<String> DEFAULT_TARGETS = Arrays.asList(
            "com.google.android.gms",
            "com.android.vending",
            "com.google.android.apps.walletnfcrel"
    );

    public static final class IntegrityStatus {
        public final boolean rootGranted;
        public final String selinuxMode;
        public final boolean selinuxEnforcing;
        public final int activeModuleCount;
        public final List<String> activeZygiskImpls;
        public final boolean hasShamiko;
        public final boolean hasTrickyStoreDir;
        public final boolean hasBoxBrainDir;
        public final boolean hasKeybox;
        public final int targetCount;
        public final String securityPatchFile;
        public final List<String> conflictWarnings;

        public IntegrityStatus(
                boolean rootGranted,
                String selinuxMode,
                int activeModuleCount,
                List<String> activeZygiskImpls,
                boolean hasShamiko,
                boolean hasTrickyStoreDir,
                boolean hasBoxBrainDir,
                boolean hasKeybox,
                int targetCount,
                String securityPatchFile,
                List<String> conflictWarnings
        ) {
            this.rootGranted = rootGranted;
            this.selinuxMode = selinuxMode;
            this.selinuxEnforcing = "Enforcing".equalsIgnoreCase(selinuxMode);
            this.activeModuleCount = activeModuleCount;
            this.activeZygiskImpls = activeZygiskImpls;
            this.hasShamiko = hasShamiko;
            this.hasTrickyStoreDir = hasTrickyStoreDir;
            this.hasBoxBrainDir = hasBoxBrainDir;
            this.hasKeybox = hasKeybox;
            this.targetCount = targetCount;
            this.securityPatchFile = securityPatchFile;
            this.conflictWarnings = conflictWarnings;
        }
    }

    public static final class OpResult {
        public final boolean ok;
        public final String message;

        public OpResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    private IntegrityHelper() {
    }

    public static IntegrityStatus inspectStatus() {
        boolean root = PrivilegedHelper.isRootAvailable();
        List<String> zygiskImpls = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (!root) {
            return new IntegrityStatus(false, "未知（未授 Root）", 0, zygiskImpls, false,
                    false, false, false, 0, "", warnings);
        }

        String selinux = PrivilegedHelper.execRoot("getenforce 2>/dev/null || echo Unknown").stdout.trim();
        if (selinux.isEmpty()) selinux = "Unknown";
        if (!"Enforcing".equalsIgnoreCase(selinux)) {
            warnings.add("SELinux 目前為 " + selinux + "（必須為 Enforcing 才可通過三綠與 Google Pay）");
        }

        String scanScript =
                "echo \"DIR_TS=$([ -d " + DIR_TRICKY_STORE + " ] && echo 1 || echo 0)\"\n"
                        + "echo \"DIR_BB=$([ -d " + DIR_BOX_BRAIN + " ] && echo 1 || echo 0)\"\n"
                        + "echo \"HAS_KB=$([ -s " + DIR_TRICKY_STORE + "/keybox.xml ] || [ -s " + DIR_BOX_BRAIN + "/keybox.xml ] && echo 1 || echo 0)\"\n"
                        + "echo \"PATCH=$(head -n 1 " + DIR_TRICKY_STORE + "/security_patch.txt 2>/dev/null || head -n 1 " + DIR_BOX_BRAIN + "/security_patch.txt 2>/dev/null || true)\"\n"
                        + "for d in /data/adb/modules/*; do\n"
                        + "  [ -d \"$d\" ] || continue\n"
                        + "  [ -f \"$d/disable\" ] || [ -f \"$d/remove\" ] && continue\n"
                        + "  ID=$(grep -m1 '^id=' \"$d/module.prop\" 2>/dev/null | cut -d= -f2-)\n"
                        + "  NAME=$(grep -m1 '^name=' \"$d/module.prop\" 2>/dev/null | cut -d= -f2-)\n"
                        + "  echo \"MOD=$(basename \"$d\")|${ID}|${NAME}\"\n"
                        + "done\n";

        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(scanScript);
        boolean hasTs = false;
        boolean hasBb = false;
        boolean hasKb = false;
        String patchTxt = "";
        int activeMods = 0;
        boolean hasShamiko = false;
        boolean hasZygiskNext = false;
        boolean hasReZygisk = false;
        boolean hasNeoZygisk = false;

        if (res.ok && res.stdout != null) {
            for (String line : res.stdout.split("\n")) {
                if (line.startsWith("DIR_TS=")) hasTs = "1".equals(line.substring(7).trim());
                else if (line.startsWith("DIR_BB=")) hasBb = "1".equals(line.substring(7).trim());
                else if (line.startsWith("HAS_KB=")) hasKb = "1".equals(line.substring(7).trim());
                else if (line.startsWith("PATCH=")) patchTxt = line.substring(6).trim();
                else if (line.startsWith("MOD=")) {
                    activeMods++;
                    String lower = line.substring(4).toLowerCase(Locale.US);
                    if (lower.contains("rezygisk")) {
                        if (!hasReZygisk) {
                            hasReZygisk = true;
                            zygiskImpls.add("ReZygisk");
                        }
                    } else if (lower.contains("neozygisk")) {
                        if (!hasNeoZygisk) {
                            hasNeoZygisk = true;
                            zygiskImpls.add("NeoZygisk");
                        }
                    } else if (lower.contains("zygisksu") || lower.contains("zygisknext") || lower.contains("zygisk next")) {
                        if (!hasZygiskNext) {
                            hasZygiskNext = true;
                            zygiskImpls.add("ZygiskNext");
                        }
                    }
                    if (lower.contains("shamiko")) {
                        hasShamiko = true;
                    }
                }
            }
        }

        if (zygiskImpls.size() > 1) {
            warnings.add("偵測到多套 Zygisk 實作同時啟用：" + String.join(" + ", zygiskImpls)
                    + "！極高機率導致卡開機動畫，請立即停用其一。");
        }
        if (hasReZygisk && hasShamiko) {
            warnings.add("偵測到不相容組合：ReZygisk + Shamiko！請改用 ZygiskNext 或移除 Shamiko 防卡開機。");
        }

        int targetCount = readTargetPackages().size();
        return new IntegrityStatus(
                true, selinux, activeMods, zygiskImpls, hasShamiko,
                hasTs, hasBb, hasKb, targetCount, patchTxt, warnings
        );
    }

    public static OpResult validateKeyboxXml(String xmlContent) {
        if (xmlContent == null || xmlContent.trim().isEmpty()) {
            return new OpResult(false, "keybox.xml 內容為空");
        }
        String lower = xmlContent.toLowerCase(Locale.US);
        if (lower.contains("<!doctype") || lower.contains("<!entity")) {
            return new OpResult(false, "拒絕包含 DOCTYPE 或 ENTITY 宣告的不安全 XML");
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            try {
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            } catch (Throwable ignored) {
            }
            try {
                factory.setExpandEntityReferences(false);
            } catch (Throwable ignored) {
            }
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new ByteArrayInputStream(xmlContent.getBytes(StandardCharsets.UTF_8)));
            String rootTag = doc.getDocumentElement() != null ? doc.getDocumentElement().getTagName() : "";
            if (!"AndroidAttestation".equals(rootTag) && !"Keybox".equals(rootTag)
                    && !xmlContent.contains("<Keybox")) {
                return new OpResult(false, "XML 結構不符（缺少 <AndroidAttestation> 或 <Keybox> 節點）");
            }
            return new OpResult(true, "XML 結構驗證通過");
        } catch (Throwable t) {
            return new OpResult(false, "XML 格式錯誤：" + t.getMessage());
        }
    }

    public static OpResult importKeyboxFromUrl(String urlStr) {
        if (urlStr == null || (!urlStr.startsWith("https://") && !urlStr.startsWith("http://"))) {
            return new OpResult(false, "請輸入有效的 http:// 或 https:// 網址");
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr.trim());
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", "NezhaControl/2.0");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return new OpResult(false, "下載失敗 (HTTP " + code + ")");
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = is.read(buf)) > 0) {
                    total += n;
                    if (total > 2 * 1024 * 1024) {
                        return new OpResult(false, "檔案過大（超過 2 MB），疑似非 keybox.xml");
                    }
                    baos.write(buf, 0, n);
                }
            }
            String xml = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            return writeValidatedKeybox(xml);
        } catch (Throwable t) {
            return new OpResult(false, "下載或連線失敗：" + t.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static OpResult importKeyboxFromLocalFile(String filePath) {
        if (filePath == null || filePath.trim().isEmpty()) {
            return new OpResult(false, "請輸入本機檔案路徑（例如 /sdcard/Download/keybox.xml）");
        }
        String cleanPath = filePath.trim();
        PrivilegedHelper.ExecResult readRes = PrivilegedHelper.execRoot(
                "[ -f " + PrivilegedHelper.shellQuote(cleanPath) + " ] && cat " + PrivilegedHelper.shellQuote(cleanPath)
        );
        if (!readRes.ok || readRes.stdout.trim().isEmpty()) {
            return new OpResult(false, "讀取本機檔案失敗或檔案不存在：" + cleanPath);
        }
        return writeValidatedKeybox(readRes.stdout);
    }

    private static OpResult writeValidatedKeybox(String xmlContent) {
        OpResult valid = validateKeyboxXml(xmlContent);
        if (!valid.ok) return valid;

        String b64 = android.util.Base64.encodeToString(
                xmlContent.getBytes(StandardCharsets.UTF_8),
                android.util.Base64.NO_WRAP
        );
        String script =
                "TARGETS=\"\"\n"
                        + "[ -d " + DIR_TRICKY_STORE + " ] && TARGETS=\"$TARGETS " + DIR_TRICKY_STORE + "\"\n"
                        + "[ -d " + DIR_BOX_BRAIN + " ] && TARGETS=\"$TARGETS " + DIR_BOX_BRAIN + "\"\n"
                        + "if [ -z \"$TARGETS\" ]; then mkdir -p " + DIR_TRICKY_STORE + "; TARGETS=\"" + DIR_TRICKY_STORE + "\"; fi\n"
                        + "TMPF=/data/local/tmp/nezha_keybox_new.xml\n"
                        + "printf '%s' " + PrivilegedHelper.shellQuote(b64) + " | base64 -d > \"$TMPF\"\n"
                        + "for dir in $TARGETS; do\n"
                        + "  [ -f \"$dir/keybox.xml\" ] && cp -f \"$dir/keybox.xml\" \"$dir/keybox.xml.bak\"\n"
                        + "  cp -f \"$TMPF\" \"$dir/keybox.xml\"\n"
                        + "  chmod 0644 \"$dir/keybox.xml\"\n"
                        + "done\n"
                        + "rm -f \"$TMPF\"\n"
                        + "echo \"$TARGETS\"\n";
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(script);
        if (!res.ok) {
            return new OpResult(false, "寫入 keybox.xml 失敗：" + res.stderr);
        }
        return new OpResult(true, "已驗證並匯入 keybox.xml（舊檔已備份為 keybox.xml.bak）至：" + res.stdout.trim());
    }

    public static Set<String> readTargetPackages() {
        Set<String> pkgs = new LinkedHashSet<>();
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(
                "if [ -f " + DIR_TRICKY_STORE + "/target.txt ]; then cat " + DIR_TRICKY_STORE + "/target.txt; "
                        + "elif [ -f " + DIR_BOX_BRAIN + "/target.txt ]; then cat " + DIR_BOX_BRAIN + "/target.txt; fi"
        );
        if (res.ok && res.stdout != null) {
            for (String line : res.stdout.split("\n")) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("#")) continue;
                // Strip optional TrickyStore leaf/gen suffix (! or ?)
                if (t.endsWith("!") || t.endsWith("?")) {
                    t = t.substring(0, t.length() - 1).trim();
                }
                if (!t.isEmpty()) pkgs.add(t);
            }
        }
        if (pkgs.isEmpty()) {
            pkgs.addAll(DEFAULT_TARGETS);
        }
        return pkgs;
    }

    public static OpResult writeTargetPackages(Set<String> packages) {
        StringBuilder sb = new StringBuilder();
        for (String pkg : packages) {
            if (pkg == null) continue;
            String clean = pkg.trim();
            if (!clean.isEmpty()) {
                sb.append(clean).append('\n');
            }
        }
        String b64 = android.util.Base64.encodeToString(
                sb.toString().getBytes(StandardCharsets.UTF_8),
                android.util.Base64.NO_WRAP
        );
        String script =
                "TARGETS=\"\"\n"
                        + "[ -d " + DIR_TRICKY_STORE + " ] && TARGETS=\"$TARGETS " + DIR_TRICKY_STORE + "\"\n"
                        + "[ -d " + DIR_BOX_BRAIN + " ] && TARGETS=\"$TARGETS " + DIR_BOX_BRAIN + "\"\n"
                        + "if [ -z \"$TARGETS\" ]; then mkdir -p " + DIR_TRICKY_STORE + "; TARGETS=\"" + DIR_TRICKY_STORE + "\"; fi\n"
                        + "TMPF=/data/local/tmp/nezha_target_new.txt\n"
                        + "printf '%s' " + PrivilegedHelper.shellQuote(b64) + " | base64 -d > \"$TMPF\"\n"
                        + "for dir in $TARGETS; do\n"
                        + "  cp -f \"$TMPF\" \"$dir/target.txt\"\n"
                        + "  chmod 0644 \"$dir/target.txt\"\n"
                        + "done\n"
                        + "rm -f \"$TMPF\"\n"
                        + "echo \"$TARGETS\"\n";
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(script);
        if (!res.ok) {
            return new OpResult(false, "寫入 target.txt 失敗：" + res.stderr);
        }
        return new OpResult(true, "已更新 " + packages.size() + " 個套件至 target.txt (" + res.stdout.trim() + ")");
    }

    public static OpResult alignSecurityPatch() {
        String patch = Build.VERSION.SECURITY_PATCH;
        if (patch == null || patch.trim().isEmpty()) {
            patch = "2026-12-05";
        }
        String content = "all=" + patch.trim() + "\n";
        String b64 = android.util.Base64.encodeToString(
                content.getBytes(StandardCharsets.UTF_8),
                android.util.Base64.NO_WRAP
        );
        String script =
                "TARGETS=\"\"\n"
                        + "[ -d " + DIR_TRICKY_STORE + " ] && TARGETS=\"$TARGETS " + DIR_TRICKY_STORE + "\"\n"
                        + "[ -d " + DIR_BOX_BRAIN + " ] && TARGETS=\"$TARGETS " + DIR_BOX_BRAIN + "\"\n"
                        + "if [ -z \"$TARGETS\" ]; then mkdir -p " + DIR_TRICKY_STORE + "; TARGETS=\"" + DIR_TRICKY_STORE + "\"; fi\n"
                        + "for dir in $TARGETS; do\n"
                        + "  printf '%s' " + PrivilegedHelper.shellQuote(b64) + " | base64 -d > \"$dir/security_patch.txt\"\n"
                        + "  chmod 0644 \"$dir/security_patch.txt\"\n"
                        + "done\n"
                        + "echo \"$TARGETS\"\n";
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(script);
        if (!res.ok) {
            return new OpResult(false, "對齊 security_patch.txt 失敗：" + res.stderr);
        }
        return new OpResult(true, "已對齊 security_patch.txt = " + patch.trim() + " (" + res.stdout.trim() + ")");
    }

    public static OpResult fixPlayAndWalletCache() {
        String script =
                "for pkg in com.google.android.gms com.android.vending com.google.android.apps.walletnfcrel; do\n"
                        + "  am force-stop \"$pkg\" 2>/dev/null || true\n"
                        + "  rm -rf \"/data/data/$pkg/cache/\"* \"/data/data/$pkg/code_cache/\"* 2>/dev/null || true\n"
                        + "  rm -rf \"/data/user_de/0/$pkg/cache/\"* \"/data/user_de/0/$pkg/code_cache/\"* 2>/dev/null || true\n"
                        + "done\n";
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(script);
        if (!res.ok) {
            return new OpResult(false, "清理快取失敗（請確認已授權 Root）：" + res.stderr);
        }
        return new OpResult(true, "已強制停止並清理 GMS / Play 商店 / Google 錢包快取");
    }
}
