package com.nezha.attest;

import android.app.ActivityThread;
import android.os.SystemProperties;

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
 * Hooked at android.security.keystore2.AndroidKeyStoreSpi.engineGetCertificateChain(String).
 * Intercepts ONLY when:
 *   1. persist.sys.nezha.keybox_enable == "1"
 *   2. /data/system/nezha_keybox.xml exists and parses cleanly
 *   3. Current app package is in the target list (default: gms, vending, gsf;
 *      extensible via /data/system/nezha_keybox_targets.txt)
 *   4. The original hardware chain has an attestation extension (never touches
 *      normal lockscreen, banking local keys, or non-attestation chains)
 *
 * Any exception silently returns the original hardware certificate chain untouched.
 */
public final class NezhaKeyboxProvider {

    public static final String PROP_KEYBOX_ENABLE = "persist.sys.nezha.keybox_enable";
    public static final String KEYBOX_PATH = "/data/system/nezha_keybox.xml";
    public static final String TARGETS_PATH = "/data/system/nezha_keybox_targets.txt";

    private static final Set<String> DEFAULT_TARGETS = new HashSet<>(Arrays.asList(
            "com.google.android.gms",
            "com.android.vending",
            "com.google.android.gsf"
    ));

    private static volatile long sCachedMtime = -1L;
    private static volatile Map<String, NezhaKeyboxChainGenerator.KeyboxMaterial> sCachedKeys = null;

    private NezhaKeyboxProvider() {
    }

    /**
     * Passive bridge called right before returning from AndroidKeyStoreSpi.engineGetCertificateChain.
     */
    public static Certificate[] interceptCertificateChain(String alias, Certificate[] origChain) {
        try {
            if (origChain == null || origChain.length == 0) {
                return origChain;
            }
            if (!"1".equals(SystemProperties.get(PROP_KEYBOX_ENABLE, "0"))) {
                return origChain;
            }

            String pkgName = getCurrentPackageName();
            if (pkgName == null || !isTargetPackage(pkgName)) {
                return origChain;
            }

            if (!(origChain[0] instanceof X509Certificate)) {
                return origChain;
            }
            X509Certificate origLeaf = (X509Certificate) origChain[0];

            // Only intercept genuine Key Attestation chains (with Android KeyDescription OID)
            byte[] challenge = NezhaKeyboxChainGenerator.extractChallengeFromLeaf(origLeaf);
            if (challenge == null) {
                return origChain;
            }

            Map<String, NezhaKeyboxChainGenerator.KeyboxMaterial> keys = loadKeyboxCached();
            if (keys == null || keys.isEmpty()) {
                return origChain;
            }

            String keyAlg = origLeaf.getPublicKey() != null ? origLeaf.getPublicKey().getAlgorithm() : "EC";
            String normAlg = "RSA".equalsIgnoreCase(keyAlg) ? "RSA" : "EC";
            NezhaKeyboxChainGenerator.KeyboxMaterial mat = keys.get(normAlg);
            if (mat == null) {
                mat = keys.get("EC");
            }
            if (mat == null) {
                mat = keys.get("RSA");
            }
            if (mat == null) {
                return origChain;
            }

            Certificate[] forged = NezhaKeyboxChainGenerator.generateChain(origLeaf, mat, challenge);
            return (forged != null && forged.length > 0) ? forged : origChain;
        } catch (Throwable ignored) {
            return origChain;
        }
    }

    private static String getCurrentPackageName() {
        try {
            return ActivityThread.currentPackageName();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isTargetPackage(String pkgName) {
        try {
            File tf = new File(TARGETS_PATH);
            if (tf.isFile() && tf.canRead()) {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(new FileInputStream(tf), StandardCharsets.UTF_8))) {
                    String line;
                    boolean any = false;
                    while ((line = br.readLine()) != null) {
                        String t = line.trim();
                        if (t.isEmpty() || t.startsWith("#")) continue;
                        if (t.endsWith("!") || t.endsWith("?")) {
                            t = t.substring(0, t.length() - 1).trim();
                        }
                        any = true;
                        if (pkgName.equals(t)) return true;
                    }
                    if (any) return false;
                }
            }
        } catch (Throwable ignored) {
        }
        return DEFAULT_TARGETS.contains(pkgName);
    }

    private static Map<String, NezhaKeyboxChainGenerator.KeyboxMaterial> loadKeyboxCached() {
        try {
            File kbFile = new File(KEYBOX_PATH);
            if (!kbFile.isFile() || !kbFile.canRead()) {
                return null;
            }
            long mtime = kbFile.lastModified();
            if (sCachedKeys != null && mtime == sCachedMtime) {
                return sCachedKeys;
            }
            String xml = readFileUtf8(kbFile);
            if (xml == null || xml.isEmpty()) {
                return null;
            }
            String lower = xml.toLowerCase(Locale.US);
            if (lower.contains("<!doctype") || lower.contains("<!entity")) {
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
                String normAlg = "rsa".equalsIgnoreCase(algAttr) ? "RSA" : "EC";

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
            }
            sCachedKeys = parsed;
            sCachedMtime = mtime;
            return parsed;
        } catch (Throwable ignored) {
            return null;
        }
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
        } catch (Throwable ignored) {
            return null;
        }
    }
}
