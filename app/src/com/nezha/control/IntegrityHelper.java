package com.nezha.control;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * 100% ROM-Native Keybox & Play Integrity Manager (zero TrickyStore / zero Zygisk / zero KSU modules).
 *
 * Manages:
 *   - /data/system/nezha_keybox.xml (mode 0644, read passively by framework.jar NezhaKeyboxProvider)
 *   - /data/system/nezha_keybox.xml.bak (automatic pre-overwrite backup)
 *   - /data/system/nezha_keybox_targets.txt (default: gms, vending, gsf)
 *   - persist.sys.nezha.keybox_enable (live 0/1 toggle; instant fallback to stock hardware chain)
 */
public final class IntegrityHelper {

    public static final String PROP_KEYBOX_ENABLE = "persist.sys.nezha.keybox_enable";
    public static final String SECURE_KEY_KEYBOX_XML = "nezha_keybox_xml";
    public static final String SECURE_KEY_KEYBOX_TARGETS = "nezha_keybox_targets";
    public static final String SECURE_KEY_KEYBOX_MTIME = "nezha_keybox_mtime";
    public static final String SECURE_KEY_PIF = "nezha_pif_config";
    public static final String KEYBOX_PATH = "/data/system/nezha_keybox.xml";
    public static final String KEYBOX_BAK_PATH = "/data/system/nezha_keybox.xml.bak";
    public static final String TARGETS_PATH = "/data/system/nezha_keybox_targets.txt";
    public static final String PIF_PATH = "/data/system/nezha_pif.json";
    public static final String TEST_ATTEST_ALIAS = "nezha_attest_self_test";
    public static final String OID_ANDROID_ATTESTATION = "1.3.6.1.4.1.11129.2.1.17";

    public static final List<String> DEFAULT_TARGETS = Arrays.asList(
            "com.google.android.gms",
            "com.android.vending",
            "com.google.android.gsf"
    );

    public static final class IntegrityStatus {
        public final boolean rootGranted;
        public final String selinuxMode;
        public final boolean selinuxEnforcing;
        public final boolean keyboxEnabled;
        public final boolean hasKeybox;
        public final boolean hasBackup;
        public final String keyboxMtime;
        public final int targetCount;
        public final boolean hasPifConfig;

        public IntegrityStatus(
                boolean rootGranted,
                String selinuxMode,
                boolean keyboxEnabled,
                boolean hasKeybox,
                boolean hasBackup,
                String keyboxMtime,
                int targetCount,
                boolean hasPifConfig
        ) {
            this.rootGranted = rootGranted;
            this.selinuxMode = selinuxMode;
            this.selinuxEnforcing = "Enforcing".equalsIgnoreCase(selinuxMode);
            this.keyboxEnabled = keyboxEnabled;
            this.hasKeybox = hasKeybox;
            this.hasBackup = hasBackup;
            this.keyboxMtime = keyboxMtime;
            this.targetCount = targetCount;
            this.hasPifConfig = hasPifConfig;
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
        boolean kbEnabled = "1".equals(PrivilegedHelper.getProp(PROP_KEYBOX_ENABLE, "0"));
        if (!root) {
            return new IntegrityStatus(false, "未知（未授 Root）", kbEnabled, false, false, "", 0, false);
        }

        String selinux = PrivilegedHelper.execRoot("getenforce 2>/dev/null || echo Unknown").stdout.trim();
        if (selinux.isEmpty()) selinux = "Unknown";

        String script =
                "KB_VAL=$(settings get secure " + SECURE_KEY_KEYBOX_XML + " 2>/dev/null)\n"
                        + "PIF_VAL=$(settings get secure " + SECURE_KEY_PIF + " 2>/dev/null)\n"
                        + "MT_VAL=$(settings get secure " + SECURE_KEY_KEYBOX_MTIME + " 2>/dev/null)\n"
                        + "echo \"HAS_KB=$([ -n \\\"$KB_VAL\\\" ] && [ \\\"$KB_VAL\\\" != 'null' ] && echo 1 || echo 0)\"\n"
                        + "echo \"HAS_BAK=$([ -s " + KEYBOX_BAK_PATH + " ] && echo 1 || echo 0)\"\n"
                        + "echo \"HAS_PIF=$([ -n \\\"$PIF_VAL\\\" ] && [ \\\"$PIF_VAL\\\" != 'null' ] && echo 1 || echo 0)\"\n"
                        + "echo \"MTIME=${MT_VAL}\"\n";
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(script);
        boolean hasKb = false;
        boolean hasBak = false;
        boolean hasPif = false;
        String mtime = "";

        if (res.ok && res.stdout != null) {
            for (String line : res.stdout.split("\n")) {
                if (line.startsWith("HAS_KB=")) hasKb = "1".equals(line.substring(7).trim());
                else if (line.startsWith("HAS_BAK=")) hasBak = "1".equals(line.substring(8).trim());
                else if (line.startsWith("HAS_PIF=")) hasPif = "1".equals(line.substring(8).trim());
                else if (line.startsWith("MTIME=")) {
                    String mv = line.substring(6).trim();
                    mtime = "null".equals(mv) ? "" : mv;
                }
            }
        }

        int targetCount = readTargetPackages().size();
        return new IntegrityStatus(true, selinux, kbEnabled, hasKb, hasBak, mtime, targetCount, hasPif);
    }

    public static boolean setKeyboxEnabled(boolean enable) {
        String cmd = "setprop " + PROP_KEYBOX_ENABLE + " " + (enable ? "1" : "0") + "\n"
                + "am force-stop com.google.android.gms.unstable 2>/dev/null || true\n";
        return PrivilegedHelper.execRoot(cmd).ok;
    }

    /**
     * Auto-decode single or multi-layer Base64 keybox payloads (up to 5 layers,
     * compatible with yurikey / tricky-addon community formats) down to raw XML.
     */
    public static String decodePotentialBase64Xml(String raw) {
        if (raw == null) return "";
        String cur = raw.trim();
        for (int depth = 0; depth < 5; depth++) {
            if (cur.startsWith("<") || cur.contains("<AndroidAttestation")) {
                return cur;
            }
            String compact = cur.replaceAll("\\s+", "");
            if (compact.length() < 16 || !compact.matches("^[A-Za-z0-9+/=_-]+$")) {
                break;
            }
            try {
                byte[] decoded = Base64.decode(compact, Base64.DEFAULT);
                String next = new String(decoded, StandardCharsets.UTF_8).trim();
                if (next.isEmpty() || next.equals(cur)) break;
                cur = next;
            } catch (Throwable ignored) {
                break;
            }
        }
        return cur;
    }

    /**
     * Strict pre-write Keybox XML + PEM cryptographic validation.
     * Verifies:
     *   1. No DOCTYPE/ENTITY (XXE protection)
     *   2. Well-formed XML with <AndroidAttestation>, <Keybox>, <PrivateKey>, <CertificateChain>, <Certificate>
     *   3. Real PEM PrivateKey & X.509 Certificate parsing (never writes corrupted or truncated files)
     */
    public static OpResult validateKeyboxXml(String xmlContent) {
        if (xmlContent == null || xmlContent.trim().isEmpty()) {
            return new OpResult(false, "keybox.xml 內容為空");
        }
        String lower = xmlContent.toLowerCase(Locale.US);
        if (lower.contains("<!doctype") || lower.contains("<!entity")) {
            return new OpResult(false, "拒絕包含 DOCTYPE 或 ENTITY 宣告的不安全 XML");
        }
        if (!xmlContent.contains("<AndroidAttestation")
                || !xmlContent.contains("<Keybox")
                || !xmlContent.contains("<PrivateKey")
                || !xmlContent.contains("<CertificateChain")) {
            return new OpResult(false, "XML 缺少必要標籤（須含 <AndroidAttestation>、<Keybox>、<PrivateKey>、<CertificateChain>）");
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

            NodeList keys = doc.getElementsByTagName("Key");
            if (keys.getLength() == 0) {
                return new OpResult(false, "XML 中找不到任何 <Key> 節點");
            }

            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            int validKeys = 0;
            for (int i = 0; i < keys.getLength(); i++) {
                Element keyEl = (Element) keys.item(i);
                String alg = "rsa".equalsIgnoreCase(keyEl.getAttribute("algorithm")) ? "RSA" : "EC";
                NodeList pkList = keyEl.getElementsByTagName("PrivateKey");
                NodeList certList = keyEl.getElementsByTagName("Certificate");
                if (pkList.getLength() == 0 || certList.getLength() == 0) continue;

                String pkPem = pkList.item(0).getTextContent();
                if (pkPem == null || !pkPem.contains("PRIVATE KEY")) {
                    return new OpResult(false, "PrivateKey PEM 格式不完整");
                }
                verifyPrivateKeyPem(pkPem, alg);

                for (int j = 0; j < certList.getLength(); j++) {
                    String cPem = certList.item(j).getTextContent();
                    if (cPem == null || !cPem.contains("BEGIN CERTIFICATE")) {
                        return new OpResult(false, "Certificate PEM 格式不完整");
                    }
                    cf.generateCertificate(new ByteArrayInputStream(cPem.trim().getBytes(StandardCharsets.UTF_8)));
                }
                validKeys++;
            }
            if (validKeys == 0) {
                return new OpResult(false, "未找到任何同時具備有效 PrivateKey 與 CertificateChain 的金鑰組");
            }
            return new OpResult(true, "XML 結構與 PEM 金鑰鏈實測解析通過（" + validKeys + " 組金鑰）");
        } catch (Throwable t) {
            return new OpResult(false, "Keybox 驗證失敗：" + t.getMessage());
        }
    }

    private static void verifyPrivateKeyPem(String pem, String alg) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String line : pem.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("-----")) continue;
            sb.append(t);
        }
        byte[] der = Base64.decode(sb.toString(), Base64.DEFAULT);
        if (der == null || der.length < 32) {
            throw new IllegalArgumentException("PrivateKey DER 長度異常");
        }
        try {
            KeyFactory.getInstance(alg).generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception pkcs8Err) {
            // SEC1 EC PRIVATE KEY or PKCS#1 RSA PRIVATE KEY are valid ASN.1 SEQUENCE (0x30)
            if (der[0] != 0x30) {
                throw pkcs8Err;
            }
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
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "NezhaControl/2.1");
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
            String raw = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            String decodedXml = decodePotentialBase64Xml(raw);
            return writeValidatedKeybox(decodedXml);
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
        String decodedXml = decodePotentialBase64Xml(readRes.stdout);
        return writeValidatedKeybox(decodedXml);
    }

    private static OpResult writeValidatedKeybox(String xmlContent) {
        OpResult valid = validateKeyboxXml(xmlContent);
        if (!valid.ok) return valid;

        String b64 = Base64.encodeToString(xmlContent.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        String script =
                "mkdir -p /data/system\n"
                        + "CUR_B64=$(settings get secure " + SECURE_KEY_KEYBOX_XML + " 2>/dev/null)\n"
                        + "if [ -n \"$CUR_B64\" ] && [ \"$CUR_B64\" != 'null' ]; then\n"
                        + "  printf '%s' \"$CUR_B64\" | base64 -d > " + KEYBOX_BAK_PATH + " 2>/dev/null || true\n"
                        + "elif [ -f " + KEYBOX_PATH + " ]; then\n"
                        + "  cp -f " + KEYBOX_PATH + " " + KEYBOX_BAK_PATH + "\n"
                        + "fi\n"
                        + "settings put secure " + SECURE_KEY_KEYBOX_XML + " " + PrivilegedHelper.shellQuote(b64) + "\n"
                        + "settings put secure " + SECURE_KEY_KEYBOX_MTIME + " \"$(date '+%Y-%m-%d %H:%M:%S')\"\n"
                        + "setprop " + PROP_KEYBOX_ENABLE + " 1\n"
                        + "am force-stop com.google.android.gms.unstable 2>/dev/null || true\n";
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(script);
        if (!res.ok) {
            return new OpResult(false, "寫入 Settings.Secure[" + SECURE_KEY_KEYBOX_XML + "] 失敗：" + res.stderr);
        }
        return new OpResult(true, valid.message + "；已備份舊檔、寫入 Settings.Secure 並重啟 gms.unstable！");
    }

    public static OpResult restoreKeyboxBackup() {
        String script =
                "if [ ! -s " + KEYBOX_BAK_PATH + " ]; then exit 2; fi\n"
                        + "BAK_B64=$(base64 " + KEYBOX_BAK_PATH + " | tr -d '\\r\\n')\n"
                        + "settings put secure " + SECURE_KEY_KEYBOX_XML + " \"$BAK_B64\"\n"
                        + "settings put secure " + SECURE_KEY_KEYBOX_MTIME + " \"$(date '+%Y-%m-%d %H:%M:%S') (restored)\"\n"
                        + "am force-stop com.google.android.gms.unstable 2>/dev/null || true\n";
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(script);
        if (res.exitCode == 2) {
            return new OpResult(false, "找不到上次備份檔 (" + KEYBOX_BAK_PATH + ")");
        }
        return new OpResult(res.ok, res.ok ? "已還原上次 Keybox 備份至 Settings.Secure 並重啟 gms.unstable" : ("還原失敗：" + res.stderr));
    }

    public static OpResult clearKeybox() {
        String script =
                "setprop " + PROP_KEYBOX_ENABLE + " 0\n"
                        + "settings delete secure " + SECURE_KEY_KEYBOX_XML + " 2>/dev/null || true\n"
                        + "settings delete secure " + SECURE_KEY_KEYBOX_MTIME + " 2>/dev/null || true\n"
                        + "rm -f " + KEYBOX_PATH + "\n"
                        + "am force-stop com.google.android.gms.unstable 2>/dev/null || true\n";
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(script);
        return new OpResult(res.ok, res.ok ? "已關閉並清除 Keybox，立即恢復原廠硬體證書鏈" : ("清除失敗：" + res.stderr));
    }

    public static Set<String> readTargetPackages() {
        Set<String> pkgs = new LinkedHashSet<>();
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(
                "settings get secure " + SECURE_KEY_KEYBOX_TARGETS
        );
        String content = "";
        if (res.ok && res.stdout != null) {
            String raw = res.stdout.trim();
            if (!raw.isEmpty() && !"null".equals(raw)) {
                try {
                    content = raw.contains(".")
                            ? raw
                            : new String(Base64.decode(raw, Base64.DEFAULT), StandardCharsets.UTF_8);
                } catch (Throwable ignored) {
                    content = raw;
                }
            }
        }
        if (content.isEmpty()) {
            PrivilegedHelper.ExecResult fRes = PrivilegedHelper.execRoot(
                    "[ -f " + TARGETS_PATH + " ] && cat " + TARGETS_PATH
            );
            if (fRes.ok && fRes.stdout != null) content = fRes.stdout;
        }
        for (String line : content.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            if (t.endsWith("!") || t.endsWith("?")) {
                t = t.substring(0, t.length() - 1).trim();
            }
            if (!t.isEmpty()) pkgs.add(t);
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
        String b64 = Base64.encodeToString(sb.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        String script =
                "settings put secure " + SECURE_KEY_KEYBOX_TARGETS + " " + PrivilegedHelper.shellQuote(b64) + "\n";
        PrivilegedHelper.ExecResult res = PrivilegedHelper.execRoot(script);
        if (!res.ok) {
            return new OpResult(false, "寫入 Settings.Secure[" + SECURE_KEY_KEYBOX_TARGETS + "] 失敗：" + res.stderr);
        }
        return new OpResult(true, "已儲存 " + packages.size() + " 個目標套件至 Settings.Secure");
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

    public static final class AttestationSelfTestResult {
        public final boolean ok;
        public final boolean intercepted;
        public final int chainLength;
        public final boolean hasAttestationOid;
        public final boolean validPeriod;
        public final String report;

        public AttestationSelfTestResult(
                boolean ok,
                boolean intercepted,
                int chainLength,
                boolean hasAttestationOid,
                boolean validPeriod,
                String report
        ) {
            this.ok = ok;
            this.intercepted = intercepted;
            this.chainLength = chainLength;
            this.hasAttestationOid = hasAttestationOid;
            this.validPeriod = validPeriod;
            this.report = report;
        }
    }

    /**
     * Generate a temporary EC key in AndroidKeyStore with attestation challenge "nezha_check",
     * inspect the returned certificate chain, and ALWAYS delete the temporary key in finally.
     * Never prints or logs any private key material.
     */
    public static AttestationSelfTestResult runLocalAttestationSelfTest() {
        KeyStore ks = null;
        try {
            ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            try {
                if (ks.containsAlias(TEST_ATTEST_ALIAS)) {
                    ks.deleteEntry(TEST_ATTEST_ALIAS);
                }
            } catch (Throwable ignored) {
            }

            KeyPairGenerator kpg = KeyPairGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore"
            );
            KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                    TEST_ATTEST_ALIAS,
                    KeyProperties.PURPOSE_SIGN
            )
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setAttestationChallenge("nezha_check".getBytes(StandardCharsets.UTF_8))
                    .build();
            kpg.initialize(spec);
            kpg.generateKeyPair();

            Certificate[] chain = ks.getCertificateChain(TEST_ATTEST_ALIAS);
            if (chain == null || chain.length == 0 || !(chain[0] instanceof X509Certificate)) {
                return new AttestationSelfTestResult(
                        false, false, 0, false, false,
                        "⚠ 異常／未攔截：AndroidKeyStore 未回傳有效 X.509 憑證鏈。"
                );
            }

            X509Certificate leaf = (X509Certificate) chain[0];
            X509Certificate root = (chain[chain.length - 1] instanceof X509Certificate)
                    ? (X509Certificate) chain[chain.length - 1]
                    : leaf;

            byte[] attestExt = leaf.getExtensionValue(OID_ANDROID_ATTESTATION);
            boolean hasOid = attestExt != null && attestExt.length > 0;

            boolean validPeriod = true;
            String validityNote = "有效";
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            try {
                leaf.checkValidity();
                root.checkValidity();
            } catch (Throwable vErr) {
                validPeriod = false;
                validityNote = "過期或尚未生效 (" + vErr.getClass().getSimpleName() + ")";
            }

            String leafSubj = leaf.getSubjectX500Principal().getName();
            String leafIss = leaf.getIssuerX500Principal().getName();
            String rootSubj = root.getSubjectX500Principal().getName();
            String rootIss = root.getIssuerX500Principal().getName();
            String leafExp = leaf.getNotAfter() != null ? sdf.format(leaf.getNotAfter()) : "未知";
            String rootExp = root.getNotAfter() != null ? sdf.format(root.getNotAfter()) : "未知";

            boolean chainLenOk = chain.length >= 3;
            boolean kbEnabled = "1".equals(PrivilegedHelper.getProp(PROP_KEYBOX_ENABLE, "0"));
            boolean looksIntercepted = kbEnabled && chainLenOk && hasOid && validPeriod && !leafSubj.equals(leafIss);

            String statusLine = looksIntercepted
                    ? "✓ 本機 Keybox 攔截生效（可進一步測三綠）"
                    : "⚠ 異常／未攔截（"
                    + (!kbEnabled ? "keybox_enable=0" : !chainLenOk ? "鏈長不足 " + chain.length : !hasOid ? "缺少 OID" : !validPeriod ? "憑證逾期" : "疑為自簽原廠鏈")
                    + "）";

            String report = statusLine
                    + "\n• 憑證鏈長度：" + chain.length + (chainLenOk ? "（正常 >= 3）" : "（異常，正常應 >= 3）")
                    + "\n• Attestation OID (" + OID_ANDROID_ATTESTATION + ")：" + (hasOid ? "存在 ✓" : "缺少 ⚠")
                    + "\n• 有效期限：" + validityNote + "（葉 " + leafExp + " / 根 " + rootExp + "）"
                    + "\n• 葉 Subject：" + leafSubj
                    + "\n• 葉 Issuer：" + leafIss
                    + "\n• 根 Subject：" + rootSubj
                    + "\n• 根 Issuer：" + rootIss
                    + "\n• 暫時金鑰：" + TEST_ATTEST_ALIAS + "（已自動刪除）";

            return new AttestationSelfTestResult(
                    true, looksIntercepted, chain.length, hasOid, validPeriod, report
            );
        } catch (Throwable t) {
            return new AttestationSelfTestResult(
                    false, false, 0, false, false,
                    "⚠ 異常／未攔截：" + t.getClass().getSimpleName()
                            + (t.getMessage() != null ? " — " + t.getMessage() : "")
                            + "\n• 暫時金鑰：" + TEST_ATTEST_ALIAS + "（已嘗試清理）"
            );
        } finally {
            if (ks != null) {
                try {
                    ks.deleteEntry(TEST_ATTEST_ALIAS);
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
