package com.nezha.attest;

import android.os.Build;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

/**
 * Pure Java (zero external JAR / zero hidden BouncyCastle dependency) X.509 v3
 * Key Attestation Certificate Chain Generator for ROM-native Keybox support.
 *
 * Preserves the original leaf certificate's softwareEnforced AuthorizationList
 * (including Tag 709 attestationApplicationId) and existing teeEnforced key
 * authorization tags (sorted strictly ascending by tag number), overriding only
 * RootOfTrust (704) and OS/patch level tags (705/706/718/719) with deterministic
 * 32-byte verifiedBootKey and verifiedBootHash values.
 */
public final class NezhaKeyboxChainGenerator {

    // Android Key Attestation Extension OID: 1.3.6.1.4.1.11129.2.1.17
    private static final int[] OID_ATTESTATION = {1, 3, 6, 1, 4, 1, 11129, 2, 1, 17};
    // KeyUsage OID: 2.5.29.15
    private static final int[] OID_KEY_USAGE = {2, 5, 29, 15};
    // Signature Algorithm OIDs
    private static final int[] OID_ECDSA_WITH_SHA256 = {1, 2, 840, 10045, 4, 3, 2};
    private static final int[] OID_SHA256_WITH_RSA = {1, 2, 840, 113549, 1, 1, 11};
    // EC Public Key & supported curve OIDs
    private static final int[] OID_ID_EC_PUBLIC_KEY = {1, 2, 840, 10045, 2, 1};
    private static final int[] OID_PRIME256V1 = {1, 2, 840, 10045, 3, 1, 7};
    private static final int[] OID_SECP384R1 = {1, 3, 132, 0, 34};
    private static final int[] OID_SECP521R1 = {1, 3, 132, 0, 35};
    private static final byte[] DER_OID_PRIME256V1 = derOid(OID_PRIME256V1);
    private static final byte[] DER_OID_SECP384R1 = derOid(OID_SECP384R1);
    private static final byte[] DER_OID_SECP521R1 = derOid(OID_SECP521R1);
    // Common Name OID: 2.5.4.3
    private static final int[] OID_CN = {2, 5, 4, 3};

    // Deterministic per-build 32-byte RootOfTrust values (never randomized per call)
    private static final byte[] FIXED_VERIFIED_BOOT_KEY = deriveFixedBytes("nezha-verified-boot-key-v1");
    private static final byte[] FIXED_VERIFIED_BOOT_HASH = deriveFixedBytes("nezha-verified-boot-hash-v1");

    // Used strictly for X.509 certificate serial numbers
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

    private static byte[] deriveFixedBytes(String seed) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(seed.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            byte[] fallback = new byte[32];
            byte[] src = seed.getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < 32; i++) {
                fallback[i] = src[i % src.length];
            }
            return fallback;
        }
    }

    /**
     * Generate a replacement X.509 certificate chain using the original leaf's
     * SubjectPublicKeyInfo, softwareEnforced (incl. Tag 709), and teeEnforced key
     * authorization attributes, signed by the Keybox issuer private key.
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
        byte[] keyDescExtVal = buildKeyDescriptionExtension(origLeaf, challenge);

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
                byte[] pkcs8 = wrapSec1EcToPkcs8(der);
                return kf.generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
            } else {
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
            byte[] seqBody = unwrapKeyDescriptionSeqBody(leaf);
            if (seqBody == null) return null;
            int[] fPos = new int[]{0};
            for (int i = 0; i < 4; i++) {
                if (readDerValue(seqBody, fPos, -1) == null) return null;
            }
            return readDerValue(seqBody, fPos, 0x04);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] unwrapKeyDescriptionSeqBody(X509Certificate leaf) {
        if (leaf == null) return null;
        byte[] extOctet = leaf.getExtensionValue("1.3.6.1.4.1.11129.2.1.17");
        if (extOctet == null || extOctet.length < 16) return null;
        int[] pos = new int[]{0};
        byte[] inner = readDerValue(extOctet, pos, 0x04);
        if (inner == null) return null;
        int[] seqPos = new int[]{0};
        return readDerValue(inner, seqPos, 0x30);
    }

    private static byte[] buildKeyDescriptionExtension(X509Certificate origLeaf, byte[] challenge) {
        byte[] uniqueId = new byte[0];
        byte[] softwareEnforced = null;
        TreeMap<Integer, byte[]> teeTags = new TreeMap<>();

        // Preserve original uniqueId, softwareEnforced (incl. Tag 709 attestationApplicationId),
        // and existing teeEnforced authorization tags from the hardware leaf certificate.
        try {
            byte[] seqBody = unwrapKeyDescriptionSeqBody(origLeaf);
            if (seqBody != null) {
                int[] fPos = new int[]{0};
                boolean headerOk = true;
                for (int i = 0; i < 5; i++) {
                    if (readDerValue(seqBody, fPos, -1) == null) {
                        headerOk = false;
                        break;
                    }
                }
                if (headerOk) {
                    byte[] origUid = readDerValue(seqBody, fPos, 0x04);
                    if (origUid != null) {
                        uniqueId = origUid;
                    }
                    byte[] origSwTlv = readDerTlv(seqBody, fPos, 0x30);
                    if (origSwTlv != null) {
                        softwareEnforced = origSwTlv;
                    }
                    byte[] origTeeBody = readDerValue(seqBody, fPos, 0x30);
                    if (origTeeBody != null) {
                        parseContextTaggedList(origTeeBody, teeTags);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        if (softwareEnforced == null) {
            softwareEnforced = derSeq();
        }

        // RootOfTrust ::= SEQUENCE { verifiedBootKey OCTET STRING, deviceLocked BOOLEAN,
        //                            verifiedBootState ENUMERATED (0=Verified), verifiedBootHash OCTET STRING }
        byte[] rootOfTrust = derSeq(
                derOctetString(FIXED_VERIFIED_BOOT_KEY),
                new byte[]{0x01, 0x01, (byte) 0xFF}, // deviceLocked = TRUE
                derEnumerated(0),                     // VerifiedBootState = Verified (0)
                derOctetString(FIXED_VERIFIED_BOOT_HASH)
        );

        int osVer = computeOsVersionInt();
        int osPatch = computePatchLevelInt();
        int fullPatch = computeFullPatchInt();

        // Override only RootOfTrust (704) and OS/patch level tags (705/706/718/719).
        // TreeMap guarantees strictly ascending context-specific tag order per ASN.1 spec.
        teeTags.put(704, derContextConstructed(704, rootOfTrust));
        teeTags.put(705, derContextConstructed(705, derInteger(osVer)));
        teeTags.put(706, derContextConstructed(706, derInteger(osPatch)));
        teeTags.put(718, derContextConstructed(718, derInteger(fullPatch)));
        teeTags.put(719, derContextConstructed(719, derInteger(fullPatch)));

        ByteArrayOutputStream teeBos = new ByteArrayOutputStream();
        for (Map.Entry<Integer, byte[]> entry : teeTags.entrySet()) {
            byte[] tlv = entry.getValue();
            if (tlv != null && tlv.length > 0) {
                teeBos.write(tlv, 0, tlv.length);
            }
        }
        byte[] teeEnforced = derWrap(0x30, teeBos.toByteArray());

        // KeyDescription ::= SEQUENCE {
        //   attestationVersion INTEGER (300 = KeyMint 3),
        //   attestationSecurityLevel ENUMERATED (1 = TrustedEnvironment),
        //   keymasterVersion INTEGER (300),
        //   keymasterSecurityLevel ENUMERATED (1 = TrustedEnvironment),
        //   attestationChallenge OCTET STRING,
        //   uniqueId OCTET STRING,
        //   softwareEnforced AuthorizationList,
        //   teeEnforced AuthorizationList
        // }
        return derSeq(
                derInteger(300),
                derEnumerated(1),
                derInteger(300),
                derEnumerated(1),
                derOctetString(challenge),
                derOctetString(uniqueId),
                softwareEnforced,
                teeEnforced
        );
    }

    private static void parseContextTaggedList(byte[] seqBody, TreeMap<Integer, byte[]> out) {
        int[] pos = new int[]{0};
        while (pos[0] < seqBody.length) {
            int start = pos[0];
            int firstByte = seqBody[pos[0]] & 0xFF;
            if ((firstByte & 0xE0) != 0xA0) {
                // Skip non-context-constructed entry safely without breaking parsing
                if (readDerTlv(seqBody, pos, -1) == null) break;
                continue;
            }
            int tagNum = decodeContextTagNumber(seqBody, pos);
            if (tagNum < 0 || pos[0] >= seqBody.length) break;
            int len = readDerLength(seqBody, pos);
            if (len < 0 || pos[0] + len > seqBody.length) break;
            int end = pos[0] + len;
            byte[] fullTlv = Arrays.copyOfRange(seqBody, start, end);
            out.put(tagNum, fullTlv);
            pos[0] = end;
        }
    }

    private static int decodeContextTagNumber(byte[] buf, int[] posRef) {
        int pos = posRef[0];
        if (pos >= buf.length) return -1;
        int b0 = buf[pos++] & 0xFF;
        int low = b0 & 0x1F;
        if (low < 31) {
            posRef[0] = pos;
            return low;
        }
        int tagNum = 0;
        int count = 0;
        while (pos < buf.length && count < 4) {
            int b = buf[pos++] & 0xFF;
            tagNum = (tagNum << 7) | (b & 0x7F);
            count++;
            if ((b & 0x80) == 0) {
                posRef[0] = pos;
                return tagNum;
            }
        }
        return -1;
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

    /**
     * Wrap RFC 5915 SEC1 ECPrivateKey into PKCS#8 PrivateKeyInfo without blindly
     * assuming prime256v1 (P-256). Respects explicit [0] namedCurve parameters
     * and validates curve OID / private key length for P-256, P-384, and P-521.
     */
    private static byte[] wrapSec1EcToPkcs8(byte[] sec1Der) {
        int[] seqPos = new int[]{0};
        byte[] seqBody = readDerValue(sec1Der, seqPos, 0x30);
        if (seqBody == null) {
            throw new IllegalArgumentException("Invalid SEC1 EC private key structure");
        }
        int[] fPos = new int[]{0};
        byte[] versionBytes = readDerValue(seqBody, fPos, 0x02);
        if (versionBytes == null || new BigInteger(1, versionBytes).intValue() != 1) {
            throw new IllegalArgumentException("Unsupported SEC1 EC private key version");
        }
        byte[] privBytes = readDerValue(seqBody, fPos, 0x04);
        if (privBytes == null || privBytes.length == 0) {
            throw new IllegalArgumentException("Missing SEC1 EC private key octet string");
        }

        byte[] explicitParamsTlv = null;
        while (fPos[0] < seqBody.length) {
            int tag = seqBody[fPos[0]] & 0xFF;
            if (tag == 0xA0) {
                explicitParamsTlv = readDerValue(seqBody, fPos, 0xA0);
                break;
            }
            if (readDerTlv(seqBody, fPos, -1) == null) break;
        }

        byte[] curveOidDer;
        if (explicitParamsTlv != null) {
            int[] pPos = new int[]{0};
            byte[] oidTlv = readDerTlv(explicitParamsTlv, pPos, 0x06);
            if (oidTlv == null) {
                throw new IllegalArgumentException("Unsupported non-namedCurve EC parameters in SEC1 key");
            }
            if (Arrays.equals(oidTlv, DER_OID_PRIME256V1)
                    || Arrays.equals(oidTlv, DER_OID_SECP384R1)
                    || Arrays.equals(oidTlv, DER_OID_SECP521R1)) {
                curveOidDer = oidTlv;
            } else {
                throw new IllegalArgumentException("Unsupported EC named curve in SEC1 key");
            }
        } else if (privBytes.length == 32) {
            curveOidDer = DER_OID_PRIME256V1;
        } else if (privBytes.length == 48) {
            curveOidDer = DER_OID_SECP384R1;
        } else if (privBytes.length == 66) {
            curveOidDer = DER_OID_SECP521R1;
        } else {
            throw new IllegalArgumentException("Cannot determine EC curve for SEC1 key length=" + privBytes.length);
        }

        byte[] algId = derSeq(derOid(OID_ID_EC_PUBLIC_KEY), curveOidDer);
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

    private static int readDerLength(byte[] buf, int[] posRef) {
        int pos = posRef[0];
        if (pos >= buf.length) return -1;
        int len = buf[pos++] & 0xFF;
        if ((len & 0x80) != 0) {
            int numBytes = len & 0x7F;
            if (numBytes == 0 || numBytes > 4 || pos + numBytes > buf.length) return -1;
            len = 0;
            for (int i = 0; i < numBytes; i++) {
                len = (len << 8) | (buf[pos++] & 0xFF);
            }
        }
        if (len < 0 || pos + len > buf.length) return -1;
        posRef[0] = pos;
        return len;
    }

    private static byte[] readDerValue(byte[] buf, int[] posRef, int expectedTag) {
        int pos = posRef[0];
        if (pos >= buf.length) return null;
        int tag = buf[pos++] & 0xFF;
        if (expectedTag >= 0 && tag != expectedTag) return null;
        posRef[0] = pos;
        int len = readDerLength(buf, posRef);
        if (len < 0) return null;
        int valStart = posRef[0];
        byte[] val = new byte[len];
        System.arraycopy(buf, valStart, val, 0, len);
        posRef[0] = valStart + len;
        return val;
    }

    private static byte[] readDerTlv(byte[] buf, int[] posRef, int expectedTag) {
        int start = posRef[0];
        if (start >= buf.length) return null;
        int tag = buf[start] & 0xFF;
        if (expectedTag >= 0 && tag != expectedTag) return null;
        int[] scan = new int[]{start + 1};
        if ((tag & 0x1F) == 31) {
            int count = 0;
            while (scan[0] < buf.length && count < 4) {
                int b = buf[scan[0]++] & 0xFF;
                count++;
                if ((b & 0x80) == 0) break;
            }
        }
        int len = readDerLength(buf, scan);
        if (len < 0) return null;
        int end = scan[0] + len;
        if (end > buf.length) return null;
        posRef[0] = end;
        return Arrays.copyOfRange(buf, start, end);
    }
}
