package com.nezha.control;

import android.content.Context;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Dedicated `NEZHA_FW` Per-App Firewall (zero VPN slot, zero polling) (NezhaControl v2.7.0).
 *
 * Manages an isolated iptables + ip6tables chain `NEZHA_FW` inserted at OUTPUT position 1.
 * NEVER modifies Android's system `bw_*` chains.
 * Hard guardrails block UID < 10000 and core system packages.
 */
public final class AppFirewallHelper {

    public static final String CHAIN_NAME = "NEZHA_FW";
    public static final String SECURE_KEY_BLOCKED_PKGS = "nezha_fw_blocked_pkgs";
    public static final int MIN_BLOCKABLE_UID = 10000;

    public static final Set<String> PROTECTED_CORE_PKGS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "com.android.phone",
            "com.android.systemui",
            "com.google.android.gms",
            "com.nezha.control"
    )));

    public static final class OpResult {
        public final boolean ok;
        public final String message;

        public OpResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message != null ? message : "";
        }
    }

    private AppFirewallHelper() {
    }

    public static boolean isProtectedPackage(String pkg) {
        return pkg == null || !AppLocaleHelper.isValidPackageName(pkg) || PROTECTED_CORE_PKGS.contains(pkg);
    }

    public static boolean isBlockableUid(int uid) {
        return uid >= MIN_BLOCKABLE_UID;
    }

    /**
     * Pure JVM-testable builder for the atomic NEZHA_FW chain flush & rebuild commands.
     */
    public static List<String> buildChainApplyCommands(List<Integer> uids) {
        List<String> cmds = new ArrayList<>();
        for (String ipt : new String[]{"iptables", "ip6tables"}) {
            cmds.add("if command -v " + ipt + " >/dev/null 2>&1; then "
                    + ipt + " -N " + CHAIN_NAME + " 2>/dev/null || true; "
                    + ipt + " -F " + CHAIN_NAME + " 2>/dev/null || true; "
                    + ipt + " -C OUTPUT -j " + CHAIN_NAME + " 2>/dev/null || "
                    + ipt + " -I OUTPUT 1 -j " + CHAIN_NAME + "; "
                    + "fi");
        }
        if (uids != null) {
            for (Integer uid : uids) {
                if (uid == null || !isBlockableUid(uid)) continue;
                for (String ipt : new String[]{"iptables", "ip6tables"}) {
                    cmds.add("command -v " + ipt + " >/dev/null 2>&1 && "
                            + ipt + " -A " + CHAIN_NAME + " -m owner --uid-owner " + uid + " -j REJECT || true");
                }
            }
        }
        return cmds;
    }

    public static List<String> buildChainFlushCommands() {
        return buildChainApplyCommands(Collections.emptyList());
    }

    public static Set<String> parseBlockedCsv(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null) return out;
        String clean = raw.trim();
        if (clean.isEmpty() || "null".equalsIgnoreCase(clean)) return out;
        for (String part : clean.split(",")) {
            String pkg = part.trim();
            if (!isProtectedPackage(pkg)) {
                out.add(pkg);
            }
        }
        return out;
    }

    public static String serializeBlockedCsv(Set<String> pkgs) {
        if (pkgs == null || pkgs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String pkg : pkgs) {
            if (isProtectedPackage(pkg)) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(pkg);
        }
        return sb.toString();
    }

    public static Set<String> readBlockedPackages(Context ctx) {
        String raw = PrivilegedHelper.getSetting(ctx, "secure", SECURE_KEY_BLOCKED_PKGS, "");
        return parseBlockedCsv(raw);
    }

    public static int resolvePackageUid(String pkg) {
        if (isProtectedPackage(pkg)) return -1;
        String q = SuExecutor.shellQuote(pkg);
        SuExecutor.Result r = SuExecutor.execRoot(
                "awk -v p=" + q + " '$1==p {print $2; exit}' /data/system/packages.list 2>/dev/null"
        );
        if (r.ok && r.stdout != null) {
            try {
                return Integer.parseInt(r.stdout.trim());
            } catch (Throwable ignored) {
            }
        }
        SuExecutor.Result r2 = SuExecutor.execRoot(
                "pm list packages -U " + q + " 2>/dev/null | head -n 1"
        );
        if (r2.ok && r2.stdout != null) {
            int idx = r2.stdout.indexOf("uid:");
            if (idx >= 0) {
                try {
                    return Integer.parseInt(r2.stdout.substring(idx + 4).trim().split("\\s+")[0]);
                } catch (Throwable ignored) {
                }
            }
        }
        return -1;
    }

    public static OpResult setPackageBlocked(Context ctx, String pkg, boolean blocked) {
        if (isProtectedPackage(pkg)) {
            return new OpResult(false, "安全保護：禁止封鎖系統核心或無效套件 " + pkg);
        }
        int uid = resolvePackageUid(pkg);
        if (blocked && !isBlockableUid(uid)) {
            return new OpResult(false, "安全保護：拒絕封鎖 UID < 10000 或無法解析之套件（uid=" + uid + "）");
        }
        Set<String> set = readBlockedPackages(ctx);
        if (blocked) set.add(pkg);
        else set.remove(pkg);
        return saveAndApply(ctx, set);
    }

    public static OpResult saveAndApply(Context ctx, Set<String> pkgs) {
        Set<String> clean = new LinkedHashSet<>();
        List<Integer> uids = new ArrayList<>();
        if (pkgs != null) {
            for (String pkg : pkgs) {
                if (isProtectedPackage(pkg)) continue;
                int uid = resolvePackageUid(pkg);
                if (isBlockableUid(uid)) {
                    clean.add(pkg);
                    uids.add(uid);
                }
            }
        }
        String csv = serializeBlockedCsv(clean);
        if (csv.isEmpty()) {
            SuExecutor.execRoot("settings delete secure " + SECURE_KEY_BLOCKED_PKGS);
        } else {
            PrivilegedHelper.putSetting(ctx, "secure", SECURE_KEY_BLOCKED_PKGS, csv);
        }
        SuExecutor.Result r = SuExecutor.execBatch(buildChainApplyCommands(uids), 20_000L);
        return new OpResult(
                r.ok,
                r.ok
                        ? ("獨立防火牆 NEZHA_FW 已套用（封鎖 " + uids.size() + " 個 App）")
                        : ("套用防火牆失敗：" + r.stderr)
        );
    }

    public static OpResult flushAllRules(Context ctx) {
        SuExecutor.execRoot("settings delete secure " + SECURE_KEY_BLOCKED_PKGS);
        SuExecutor.Result r = SuExecutor.execBatch(buildChainFlushCommands(), 20_000L);
        return new OpResult(r.ok, r.ok ? "已清空所有 NEZHA_FW 斷網規則" : ("清空失敗：" + r.stderr));
    }
}
