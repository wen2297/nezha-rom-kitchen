package com.nezha.attest;

import android.app.ActivityThread;
import android.app.Application;
import android.content.ContentResolver;
import android.os.SystemProperties;
import android.provider.Settings;
import android.util.Log;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * 100% ROM-Native Keybox Attestation Provider injected into framework.jar.
 * Zero TrickyStore, zero Zygisk, zero KSU modules required.
 *
 * Reads Base64-encoded Keybox XML & target list from Settings.Secure via
 * ActivityThread.currentApplication().getContentResolver() so it works seamlessly
 * under Android 17 SELinux Enforcing without avc: denied on /data/system/.
 *
 * NEVER falls back across mismatched RSA/EC algorithms and NEVER logs private keys,
 * PEM bodies, or XML contents. Any failure safely returns the original chain.
 */
public final class NezhaKeyboxProvider {

    private static final String TAG = "NezhaKeybox";

    public static final String PROP_SAFE_MODE = "persist.sys.nezha.safe_mode";
    public static final String PROP_KEYBOX_ENABLE = "persist.sys.nezha.keybox_enable";
    public static final String SECURE_KEY_KEYBOX_XML = "nezha_keybox_xml";
    public static final String SECURE_KEY_KEYBOX_TARGETS = "nezha_keybox_targets";
    public static final String KEYBOX_PATH = "/data/system/nezha_keybox.xml";
    public static final String TARGETS_PATH = "/data/system/nezha_keybox_targets.txt";

    private static final Set<String> DEFAULT_TARGETS = new HashSet<>(Arrays.asList(
            "com.google.android.gms",
            "com.android.vending",
            "com.google.android.gsf"
    ));

    private static volatile String sCachedRawXml = null;
    private static volatile Map<String, NezhaKeyboxChainGenerator.KeyboxMaterial> sCachedKeys = null;
    private static volatile String sCachedRawTargets = null;
    private static volatile Set<String> sCachedTargets = null;

    private NezhaKeyboxProvider() {
    }

    /**
     * Passive bridge called right before returning from AndroidKeyStoreSpi.engineGetCertificateChain.
     */
    public static Certificate[] interceptCertificateChain(String alias, Certificate[] origChain) {
        String pkgName = null;
        String normAlg = null;
        try {
            if ("1".equals(SystemProperties.get(PROP_SAFE_MODE, "0"))) {
                return origChain;
            }
            if (origChain == null || origChain.length == 0) {
                return origChain;
            }
            if (!"1".equals(SystemProperties.get(PROP_KEYBOX_ENABLE, "0"))) {
                return origChain;
            }

            pkgName = getCurrentPackageName();
            if (pkgName == null) {
                return origChain;
            }

            ContentResolver cr = getCurrentContentResolver();
            if (cr == null) {
                Log.w(TAG, "cr_null pkg=" + pkgName);
            }
            if (!isTargetPackage(cr, pkgName)) {
                return origChain;
            }

            if (!(origChain[0] instanceof X509Certificate)) {
                return origChain;
            }
            X509Certificate origLeaf = (X509Certificate) origChain[0];

            // Only intercept genuine Key Attestation chains (with Android KeyDescription OID)
            byte[] challenge = NezhaKeyboxChainGenerator.extractChallengeFromLeaf(origLeaf);
            if (challenge == null) {
                Log.w(TAG, "challenge_missing pkg=" + pkgName);
                return origChain;
            }

            Map<String, NezhaKeyboxChainGenerator.KeyboxMaterial> keys = loadKeyboxCached(cr);
            if (keys == null || keys.isEmpty()) {
                Log.w(TAG, "keybox_unavailable pkg=" + pkgName);
                return origChain;
            }

            String keyAlg = origLeaf.getPublicKey() != null ? origLeaf.getPublicKey().getAlgorithm() : null;
            if ("RSA".equalsIgnoreCase(keyAlg)) {
                normAlg = "RSA";
            } else if ("EC".equalsIgnoreCase(keyAlg) || "ECDSA".equalsIgnoreCase(keyAlg)) {
                normAlg = "EC";
            } else {
                Log.w(TAG, "algo_unsupported pkg=" + pkgName + " alg=" + keyAlg);
                return origChain;
            }

            // Strictly match algorithm — NEVER cross-sign RSA leaf with EC keybox or vice versa
            NezhaKeyboxChainGenerator.KeyboxMaterial mat = keys.get(normAlg);
            if (mat == null) {
                Log.w(TAG, "algo_mismatch pkg=" + pkgName + " required=" + normAlg);
                return origChain;
            }

            Certificate[] forged = NezhaKeyboxChainGenerator.generateChain(origLeaf, mat, challenge);
            if (forged != null && forged.length > 0) {
                Log.i(TAG, "chain_signed pkg=" + pkgName + " alg=" + normAlg + " len=" + forged.length);
                return forged;
            }
            Log.w(TAG, "generate_empty pkg=" + pkgName + " alg=" + normAlg);
            return origChain;
        } catch (Throwable t) {
            Log.w(TAG, "generate_failed pkg=" + pkgName + " alg=" + normAlg + " err=" + safeErr(t));
            return origChain;
        }
    }

    private static String safeErr(Throwable t) {
        if (t == null) return "null";
        String cls = t.getClass().getSimpleName();
        String msg = t.getMessage();
        if (msg == null || msg.isEmpty()) {
            return cls;
        }
        String lower = msg.toLowerCase(Locale.US);
        if (lower.contains("begin ") || lower.contains("private key") || lower.contains("<keybox")
                || lower.contains("certificate") || msg.length() > 80) {
            return cls;
        }
        return cls + ": " + msg;
    }

    private static String getCurrentPackageName() {
        try {
            return ActivityThread.currentPackageName();
        } catch (Throwable t) {
            Log.w(TAG, "pkg_name_failed err=" + safeErr(t));
            return null;
        }
    }

    private static ContentResolver getCurrentContentResolver() {
        try {
            Application app = ActivityThread.currentApplication();
            return app != null ? app.getContentResolver() : null;
        } catch (Throwable t) {
            Log.w(TAG, "cr_lookup_failed err=" + safeErr(t));
            return null;
        }
    }

    private static boolean isTargetPackage(ContentResolver cr, String pkgName) {
        try {
            String raw = readSecureOrFile(cr, SECURE_KEY_KEYBOX_TARGETS, TARGETS_PATH);
            if (raw != null && !raw.isEmpty()) {
                Set<String> targets;
                if (raw.equals(sCachedRawTargets) && sCachedTargets != null) {
                    targets = sCachedTargets;
                } else {
                    String decoded = decodeMaybeBase64(raw, false);
                    targets = new HashSet<>();
                    if (decoded != null) {
                        for (String line : decoded.split("\\r?\\n")) {
                            String t = line.trim();
                            if (t.isEmpty() || t.startsWith("#")) continue;
                            if (t.endsWith("!") || t.endsWith("?")) {
                                t = t.substring(0, t.length() - 1).trim();
                            }
                            if (!t.isEmpty()) targets.add(t);
                        }
                    }
                    sCachedRawTargets = raw;
                    sCachedTargets = targets;
                }
                if (!targets.isEmpty()) {
                    return targets.contains(pkgName);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "targets_parse_failed err=" + safeErr(t));
        }
        return DEFAULT_TARGETS.contains(pkgName);
    }

    private static Map<String, NezhaKeyboxChainGenerator.KeyboxMaterial> loadKeyboxCached(ContentResolver cr) {
        try {
            String raw = readSecureOrFile(cr, SECURE_KEY_KEYBOX_XML, KEYBOX_PATH);
            if (raw == null || raw.isEmpty()) {
                return null;
            }
            if (raw.equals(sCachedRawXml) && sCachedKeys != null) {
                return sCachedKeys;
            }

            String xml = decodeMaybeBase64(raw, true);
            if (xml == null || xml.isEmpty()) {
                Log.w(TAG, "xml_decode_empty");
                return null;
            }
            String lower = xml.toLowerCase(Locale.US);
            if (lower.contains("<!doctype") || lower.contains("<!entity")) {
                Log.w(TAG, "xml_xxe_rejected");
                return null;
            }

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
            Document doc = builder.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

            Map<String, NezhaKeyboxChainGenerator.KeyboxMaterial> parsed = new HashMap<>();
            NodeList keyNodes = doc.getElementsByTagName("Key");
            for (int i = 0; i < keyNodes.getLength(); i++) {
                Element keyEl = (Element) keyNodes.item(i);
                String algAttr = keyEl.getAttribute("algorithm");
                String normAlg;
                if ("rsa".equalsIgnoreCase(algAttr)) {
                    normAlg = "RSA";
                } else if ("ecdsa".equalsIgnoreCase(algAttr) || "ec".equalsIgnoreCase(algAttr)) {
                    normAlg = "EC";
                } else {
                    Log.w(TAG, "xml_key_alg_unknown alg=" + algAttr);
                    continue;
                }

                try {
                    NodeList pkList = keyEl.getElementsByTagName("PrivateKey");
                    if (pkList.getLength() == 0) continue;
                    String pkPem = pkList.item(0).getTextContent();
                    if (pkPem == null || pkPem.trim().isEmpty()) continue;

                    NodeList certList = keyEl.getElementsByTagName("Certificate");
                    List<X509Certificate> chain = new ArrayList<>();
                    for (int j = 0; j < certList.getLength(); j++) {
                        String cPem = certList.item(j).getTextContent();
                        if (cPem != null && !cPem.trim().isEmpty()) {
                            chain.add(NezhaKeyboxChainGenerator.parseCertificatePem(cPem));
                        }
                    }
                    if (chain.isEmpty()) continue;

                    PrivateKey privKey = NezhaKeyboxChainGenerator.parsePrivateKeyPem(pkPem, normAlg);
                    parsed.put(normAlg, new NezhaKeyboxChainGenerator.KeyboxMaterial(normAlg, privKey, chain));
                } catch (Throwable entryErr) {
                    Log.w(TAG, "xml_key_parse_failed alg=" + normAlg + " err=" + safeErr(entryErr));
                }
            }
            sCachedRawXml = raw;
            sCachedKeys = parsed;
            return parsed;
        } catch (Throwable t) {
            Log.w(TAG, "xml_parse_failed err=" + safeErr(t));
            return null;
        }
    }

    private static String readSecureOrFile(ContentResolver cr, String secureKey, String fallbackPath) {
        if (cr != null) {
            try {
                String val = Settings.Secure.getString(cr, secureKey);
                if (val != null && !val.trim().isEmpty()) {
                    return val.trim();
                }
            } catch (Throwable t) {
                Log.w(TAG, "secure_read_failed key=" + secureKey + " err=" + safeErr(t));
            }
        }
        try {
            File f = new File(fallbackPath);
            if (f.isFile() && f.canRead()) {
                return readFileUtf8(f);
            }
        } catch (Throwable t) {
            Log.w(TAG, "file_read_failed key=" + secureKey + " err=" + safeErr(t));
        }
        return null;
    }

    private static String decodeMaybeBase64(String raw, boolean expectXml) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (expectXml && trimmed.startsWith("<")) {
            return trimmed;
        }
        if (!expectXml && trimmed.contains(".")) {
            return trimmed;
        }
        try {
            byte[] decoded = Base64.getMimeDecoder().decode(trimmed);
            String s = new String(decoded, StandardCharsets.UTF_8).trim();
            if (!s.isEmpty()) return s;
        } catch (Throwable t) {
            Log.w(TAG, "b64_decode_failed err=" + safeErr(t));
        }
        return trimmed;
    }

    private static String readFileUtf8(File file) {
        try {
            if (file.length() > 1024 * 1024) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            Log.w(TAG, "file_io_failed err=" + safeErr(t));
            return null;
        }
    }
}
