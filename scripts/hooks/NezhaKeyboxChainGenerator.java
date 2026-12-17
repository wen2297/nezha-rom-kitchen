package com.nezha.attest;

import android.os.Build;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Pure Java (zero external JAR / zero hidden BouncyCastle dependency) X.509 v3
 * Key Attestation Certificate Chain Generator for ROM-native Keybox support.
 *
 * Uses only standard java.security.* + ASN.1 DER encoding to sign an attestation
 * leaf certificate containing the Android KeyDescription extension
 * (OID 1.3.6.1.4.1.11129.2.1.17) with VerifiedBootState=VERIFIED (0),
 * deviceLocked=true, osVersion, and osPatchLevel, chained to the user's Keybox.
 */
public final class NezhaKeyboxChainGenerator {

    // Android Key Attestation Extension OID: 1.3.6.1.4.1.11129.2.1.17
    private static final int[] OID_ATTESTATION = {1, 3, 6, 1, 4, 1, 11129, 2, 1, 17};
    // KeyUsage OID: 2.5.29.15
    private static final int[] OID_KEY_USAGE = {2, 5, 29, 15};
    // Signature Algorithm OIDs
    private static final int[] OID_ECDSA_WITH_SHA256 = {1, 2, 840, 10045, 4, 3, 2};
    private static final int[] OID_SHA256_WITH_RSA = {1, 2, 840, 113549, 1, 1, 11};
    // Common Name OID: 2.5.4.3
    private static final int[] OID_CN = {2, 5, 4, 3};

    private static final SecureRandom RNG = new SecureRandom();

    public static final class KeyboxMaterial {
        public final String algorithm; // "EC" or "RSA"
        public final PrivateKey privateKey;
        public final List<X509Certificate> chain;

        public KeyboxMaterial(String algorithm, PrivateKey privateKey, List<X509Certificate> chain) {
            this.algorithm = algorithm;
            this.privateKey = privateKey;
            this.chain = chain;
        }
    }

    private NezhaKeyboxChainGenerator() {
    }

    /**
     * Generate a replacement X.509 certificate chain using the original leaf's
     * SubjectPublicKeyInfo (and original challenge if extracted) signed by the
     * Keybox issuer private key, with a valid Android KeyDescription extension
     * reporting VerifiedBootState=VERIFIED, deviceLocked=true, and current OS patch.
     */
    public static Certificate[] generateChain(
            X509Certificate origLeaf,
            KeyboxMaterial keybox,
            byte[] attestationChallenge
    ) throws Exception {
        if (origLeaf == null || keybox == null || keybox.privateKey == null || keybox.chain.isEmpty()) {
            return null;
        }

        X509Certificate issuerCert = keybox.chain.get(0);
        PublicKey subjectPubKey = origLeaf.getPublicKey();
        byte[] subjectSpki = subjectPubKey.getEncoded();
        byte[] issuerDn = issuerCert.getSubjectX500Principal().getEncoded();
        byte[] subjectDn = buildSubjectDn("Android Keystore Key");

        boolean isEc = "EC".equalsIgnoreCase(keybox.algorithm);
        byte[] sigAlgId = isEc
                ? derSeq(derOid(OID_ECDSA_WITH_SHA256))
                : derSeq(derOid(OID_SHA256_WITH_RSA), new byte[]{0x05, 0x00});

        long nowMs = System.currentTimeMillis();
        Date notBefore = new Date(nowMs - 86_400_000L);
        Date notAfter = new Date(nowMs + 365L * 10 * 86_400_000L);

        byte[] challenge = attestationChallenge != null ? attestationChallenge : new byte[0];
        byte[] keyDescExtVal = buildKeyDescriptionExtension(challenge);

        byte[] extKeyUsage = derSeq(
                derOid(OID_KEY_USAGE),
                new byte[]{0x01, 0x01, (byte) 0xFF}, // critical = TRUE
                derOctetString(derBitString(new byte[]{(byte) 0x80}, 7)) // digitalSignature
        );
        byte[] extAttest = derSeq(
                derOid(OID_ATTESTATION),
                derOctetString(keyDescExtVal)
        );
        byte[] extensions = derExplicit(3, derSeq(extKeyUsage, extAttest));

        BigInteger serial = new BigInteger(63, RNG).abs().add(BigInteger.ONE);
        byte[] tbsCert = derSeq(
                derExplicit(0, derInteger(2)), // v3
                derInteger(serial),
                sigAlgId,
                issuerDn,
                derSeq(derUtcTime(notBefore), derUtcTime(notAfter)),
                subjectDn,
                subjectSpki,
                extensions
        );

        Signature signer = Signature.getInstance(isEc ? "SHA256withECDSA" : "SHA256withRSA");
        signer.initSign(keybox.privateKey);
        signer.update(tbsCert);
        byte[] sigBytes = signer.sign();

        byte[] fullCertDer = derSeq(tbsCert, sigAlgId, derBitString(sigBytes, 0));
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        X509Certificate forgedLeaf = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(fullCertDer));

        Certificate[] out = new Certificate[1 + keybox.chain.size()];
        out[0] = forgedLeaf;
        for (int i = 0; i < keybox.chain.size(); i++) {
            out[i + 1] = keybox.chain.get(i);
        }
        return out;
    }

    /**
     * Parse a PEM-encoded PrivateKey (supports PKCS#8 "PRIVATE KEY" and SEC1 "EC PRIVATE KEY").
     */
    public static PrivateKey parsePrivateKeyPem(String pem, String algorithm) throws Exception {
        String clean = stripPemHeaders(pem);
        byte[] der = Base64.getMimeDecoder().decode(clean);
        String alg = "EC".equalsIgnoreCase(algorithm) ? "EC" : "RSA";
        KeyFactory kf = KeyFactory.getInstance(alg);
        try {
            return kf.generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception firstErr) {
            if ("EC".equals(alg)) {
                // Wrap SEC1 ECPrivateKey (RFC 5915) into PKCS#8 PrivateKeyInfo for P-256
                byte[] pkcs8 = wrapSec1EcToPkcs8(der);
                return kf.generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
            } else {
                // Wrap PKCS#1 RSAPrivateKey into PKCS#8 PrivateKeyInfo
                byte[] pkcs8 = wrapPkcs1RsaToPkcs8(der);
                return kf.generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
            }
        }
    }

    /**
     * Parse a PEM-encoded X.509 certificate.
     */
    public static X509Certificate parseCertificatePem(String pem) throws Exception {
        String trimmed = pem.trim();
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        return (X509Certificate) cf.generateCertificate(
                new ByteArrayInputStream(trimmed.getBytes(StandardCharsets.UTF_8))
        );
    }

    /**
     * Extract attestationChallenge OCTET STRING (index 4 of KeyDescription SEQUENCE)
     * from an existing hardware attestation leaf certificate if present.
     */
    public static byte[] extractChallengeFromLeaf(X509Certificate leaf) {
        try {
            byte[] extOctet = leaf.getExtensionValue("1.3.6.1.4.1.11129.2.1.17");
            if (extOctet == null || extOctet.length < 16) return null;
            // Unwrap outer OCTET STRING
            int[] pos = new int[]{0};
            byte[] inner = readDerValue(extOctet, pos, 0x04);
            if (inner == null) return null;
            // Unwrap KeyDescription SEQUENCE
            int[] seqPos = new int[]{0};
            byte[] seqBody = readDerValue(inner, seqPos, 0x30);
            if (seqBody == null) return null;
            // Skip fields 0..3 (attestationVersion, attestationSecurityLevel, keymasterVersion, keymasterSecurityLevel)
            int[] fPos = new int[]{0};
            for (int i = 0; i < 4; i++) {
                if (readDerValue(seqBody, fPos, -1) == null) return null;
            }
            // Field 4: attestationChallenge OCTET STRING
            return readDerValue(seqBody, fPos, 0x04);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] buildKeyDescriptionExtension(byte[] challenge) {
        byte[] verifiedBootKey = new byte[32];
        RNG.nextBytes(verifiedBootKey);
        byte[] verifiedBootHash = new byte[32];
        RNG.nextBytes(verifiedBootHash);

        // RootOfTrust ::= SEQUENCE { verifiedBootKey OCTET STRING, deviceLocked BOOLEAN, verifiedBootState ENUMERATED (0=Verified), verifiedBootHash OCTET STRING }
        byte[] rootOfTrust = derSeq(
                derOctetString(verifiedBootKey),
                new byte[]{0x01, 0x01, (byte) 0xFF}, // deviceLocked = TRUE
                derEnumerated(0),                     // VerifiedBootState = Verified (0)
                derOctetString(verifiedBootHash)
        );

        int osVer = computeOsVersionInt();
        int osPatch = computePatchLevelInt();

        // AuthorizationList (teeEnforced): tags 704 (rootOfTrust), 705 (osVersion), 706 (osPatchLevel), 718 (vendorPatchLevel), 719 (bootPatchLevel)
        int fullPatch = computeFullPatchInt();
        byte[] teeEnforced = derSeq(
                derContextConstructed(704, rootOfTrust),
                derContextConstructed(705, derInteger(osVer)),
                derContextConstructed(706, derInteger(osPatch)),
                derContextConstructed(718, derInteger(fullPatch)),
                derContextConstructed(719, derInteger(fullPatch))
        );

        byte[] softwareEnforced = derSeq();

        // KeyDescription ::= SEQUENCE {
        //   attestationVersion INTEGER (300 = KeyMint 3),
        //   attestationSecurityLevel ENUMERATED (1 = TrustedEnvironment),
        //   keymasterVersion INTEGER (300),
        //   keymasterSecurityLevel ENUMERATED (1 = TrustedEnvironment),
        //   attestationChallenge OCTET STRING,
        //   uniqueId OCTET STRING (empty),
        //   softwareEnforced AuthorizationList,
        //   teeEnforced AuthorizationList
        // }
        return derSeq(
                derInteger(300),
                derEnumerated(1),
                derInteger(300),
                derEnumerated(1),
                derOctetString(challenge),
                derOctetString(new byte[0]),
                softwareEnforced,
                teeEnforced
        );
    }

    private static int computeOsVersionInt() {
        try {
            String rel = Build.VERSION.RELEASE;
            if (rel != null && !rel.isEmpty()) {
                String[] parts = rel.split("\\.");
                int major = Integer.parseInt(parts[0].replaceAll("[^0-9]", ""));
                int minor = parts.length > 1 ? Integer.parseInt(parts[1].replaceAll("[^0-9]", "")) : 0;
                return major * 10000 + minor * 100;
            }
        } catch (Throwable ignored) {
        }
        return 160000;
    }

    private static int computePatchLevelInt() {
        try {
            String p = Build.VERSION.SECURITY_PATCH;
            if (p != null && p.length() >= 7) {
                String digits = p.replace("-", "");
                return Integer.parseInt(digits.substring(0, 6));
            }
        } catch (Throwable ignored) {
        }
        return 202612;
    }

    private static int computeFullPatchInt() {
        try {
            String p = Build.VERSION.SECURITY_PATCH;
            if (p != null && p.length() >= 10) {
                String digits = p.replace("-", "");
                return Integer.parseInt(digits.substring(0, 8));
            }
        } catch (Throwable ignored) {
        }
        return 20261205;
    }

    private static String stripPemHeaders(String pem) {
        StringBuilder sb = new StringBuilder();
        for (String line : pem.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("-----")) continue;
            sb.append(t);
        }
        return sb.toString();
    }

    private static byte[] wrapSec1EcToPkcs8(byte[] sec1Der) {
        // AlgorithmIdentifier: id-ecPublicKey (1.2.840.10045.2.1), prime256v1 (1.2.840.10045.3.1.7)
        byte[] algId = derSeq(
                derOid(new int[]{1, 2, 840, 10045, 2, 1}),
                derOid(new int[]{1, 2, 840, 10045, 3, 1, 7})
        );
        return derSeq(derInteger(0), algId, derOctetString(sec1Der));
    }

    private static byte[] wrapPkcs1RsaToPkcs8(byte[] pkcs1Der) {
        byte[] algId = derSeq(
                derOid(new int[]{1, 2, 840, 113549, 1, 1, 1}),
                new byte[]{0x05, 0x00}
        );
        return derSeq(derInteger(0), algId, derOctetString(pkcs1Der));
    }

    private static byte[] buildSubjectDn(String cn) {
        byte[] cnUtf8 = derWrap(0x0C, cn.getBytes(StandardCharsets.UTF_8));
        return derSeq(derWrap(0x31, derSeq(derOid(OID_CN), cnUtf8)));
    }

    // ---- Minimal ASN.1 DER Primitives ----

    private static byte[] derSeq(byte[]... items) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        for (byte[] item : items) {
            if (item != null) bos.write(item, 0, item.length);
        }
        return derWrap(0x30, bos.toByteArray());
    }

    private static byte[] derInteger(int v) {
        return derInteger(BigInteger.valueOf(v));
    }

    private static byte[] derInteger(BigInteger v) {
        return derWrap(0x02, v.toByteArray());
    }

    private static byte[] derEnumerated(int v) {
        return derWrap(0x0A, BigInteger.valueOf(v).toByteArray());
    }

    private static byte[] derOctetString(byte[] data) {
        return derWrap(0x04, data);
    }

    private static byte[] derBitString(byte[] data, int unusedBits) {
        byte[] out = new byte[data.length + 1];
        out[0] = (byte) unusedBits;
        System.arraycopy(data, 0, out, 1, data.length);
        return derWrap(0x03, out);
    }

    private static byte[] derExplicit(int tagNum, byte[] content) {
        return derWrap(0xA0 | tagNum, content);
    }

    private static byte[] derContextConstructed(int tagNum, byte[] content) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (tagNum < 31) {
            bos.write(0xA0 | tagNum);
        } else {
            bos.write(0xBF);
            List<Integer> parts = new ArrayList<>();
            int v = tagNum;
            parts.add(v & 0x7F);
            v >>= 7;
            while (v > 0) {
                parts.add((v & 0x7F) | 0x80);
                v >>= 7;
            }
            for (int i = parts.size() - 1; i >= 0; i--) {
                bos.write(parts.get(i));
            }
        }
        writeDerLength(bos, content.length);
        bos.write(content, 0, content.length);
        return bos.toByteArray();
    }

    private static byte[] derOid(int[] arcs) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write(arcs[0] * 40 + arcs[1]);
        for (int i = 2; i < arcs.length; i++) {
            int val = arcs[i];
            if (val < 128) {
                bos.write(val);
            } else {
                List<Integer> bytes = new ArrayList<>();
                bytes.add(val & 0x7F);
                val >>= 7;
                while (val > 0) {
                    bytes.add((val & 0x7F) | 0x80);
                    val >>= 7;
                }
                for (int j = bytes.size() - 1; j >= 0; j--) {
                    bos.write(bytes.get(j));
                }
            }
        }
        return derWrap(0x06, bos.toByteArray());
    }

    private static byte[] derUtcTime(Date date) {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        cal.setTime(date);
        int yy = cal.get(Calendar.YEAR) % 100;
        String s = String.format(Locale.US, "%02d%02d%02d%02d%02d%02dZ",
                yy, cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH),
                cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND));
        return derWrap(0x17, s.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] derWrap(int tag, byte[] content) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write(tag);
        writeDerLength(bos, content.length);
        bos.write(content, 0, content.length);
        return bos.toByteArray();
    }

    private static void writeDerLength(ByteArrayOutputStream bos, int len) {
        if (len < 128) {
            bos.write(len);
        } else if (len < 256) {
            bos.write(0x81);
            bos.write(len);
        } else if (len < 65536) {
            bos.write(0x82);
            bos.write((len >> 8) & 0xFF);
            bos.write(len & 0xFF);
        } else {
            bos.write(0x83);
            bos.write((len >> 16) & 0xFF);
            bos.write((len >> 8) & 0xFF);
            bos.write(len & 0xFF);
        }
    }

    private static byte[] readDerValue(byte[] buf, int[] posRef, int expectedTag) {
        int pos = posRef[0];
        if (pos >= buf.length) return null;
        int tag = buf[pos++] & 0xFF;
        if (expectedTag >= 0 && tag != expectedTag) return null;
        if (pos >= buf.length) return null;
        int len = buf[pos++] & 0xFF;
        if ((len & 0x80) != 0) {
            int numBytes = len & 0x7F;
            if (numBytes == 0 || numBytes > 4 || pos + numBytes > buf.length) return null;
            len = 0;
            for (int i = 0; i < numBytes; i++) {
                len = (len << 8) | (buf[pos++] & 0xFF);
            }
        }
        if (len < 0 || pos + len > buf.length) return null;
        byte[] val = new byte[len];
        System.arraycopy(buf, pos, val, 0, len);
        posRef[0] = pos + len;
        return val;
    }
}
