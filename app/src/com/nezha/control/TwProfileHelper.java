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
 * Taiwan (TWXM) One-Tap Optimization Profiles (NezhaControl v2.7.0).
 *
 * Strictly zero `deviceidle` whitelist calls (preserves Android Doze standby battery life).
 */
public final class TwProfileHelper {

    public static final List<String> TW_KEEPALIVE_PKGS = Collections.unmodifiableList(Arrays.asList(
            "jp.naver.line.android",
            "com.facebook.orca",
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "com.discord",
            "com.whatsapp",
            "com.global.foodpanda.android",
            "com.ubercab.eats",
            "com.ubercab",
            "com.whoscall.android",
            "com.thsrc.texpress",
            "tw.gov.tra.twtraffic",
            "tw.gov.tra.twrailway",
            "com.cht.mycht",
            "com.instagram.android",
            "com.instagram.barcelona"
    ));

    public static final List<String> TW_FINANCE_PKGS = Collections.unmodifiableList(Arrays.asList(
            "com.jkos.app",
            "com.linepaycorp.talaria",
            "com.linecorp.linepaytw.android",
            "com.pxpayplus.app",
            "com.pxmart.pxpayplus",
            "com.easycard.wallet",
            "tw.com.fisc.taiwanpay",
            "com.cathaybk.mymobibank.android",
            "com.ctbc.ebank",
            "com.taishinbank.richart",
            "com.esunbank.ebank",
            "com.fubon.mbank",
            "com.sinopac.dawho",
            "tw.gov.post.epost"
    ));

    private static final Set<String> TW_FINANCE_SET =
            Collections.unmodifiableSet(new HashSet<>(TW_FINANCE_PKGS));

    public static final class ApplyResult {
        public final int matched;
        public final int applied;
        public final String summary;

        public ApplyResult(int matched, int applied, String summary) {
            this.matched = matched;
            this.applied = applied;
            this.summary = summary != null ? summary : "";
        }
    }

    private TwProfileHelper() {
    }

    public static boolean isTaiwanFinancePackage(String pkg) {
        return pkg != null && TW_FINANCE_SET.contains(pkg);
    }

    public static Set<String> queryInstalledPackages() {
        Set<String> set = new HashSet<>();
        SuExecutor.Result res = SuExecutor.execRoot("pm list packages 2>/dev/null");
        if (!res.ok || res.stdout.isEmpty()) {
            return set;
        }
        for (String line : res.stdout.split("\n")) {
            String t = line.trim();
            if (t.startsWith("package:")) {
                String p = t.substring(8).trim();
                if (!p.isEmpty()) set.add(p);
            }
        }
        return set;
    }

    public static List<String> filterInstalled(List<String> targets, Set<String> installed) {
        List<String> matched = new ArrayList<>();
        if (targets == null || installed == null) return matched;
        for (String pkg : targets) {
            if (installed.contains(pkg)) {
                matched.add(pkg);
            }
        }
        return matched;
    }

    /**
     * Apply Taiwan Messaging / Delivery / Transit keep-alive via AppOps RUN_ANY_IN_BACKGROUND=allow.
     * NEVER modifies the Doze idle whitelist.
     */
    public static ApplyResult applyTwKeepAlive() {
        Set<String> installed = queryInstalledPackages();
        List<String> matched = filterInstalled(TW_KEEPALIVE_PKGS, installed);
        if (matched.isEmpty()) {
            return new ApplyResult(0, 0, "本機未偵測到台灣通訊／外送／交通預設清單中的已安裝 App。");
        }
        List<String> cmds = new ArrayList<>();
        for (String pkg : matched) {
            if (AppLocaleHelper.isValidPackageName(pkg)) {
                cmds.add("cmd appops set " + SuExecutor.shellQuote(pkg) + " RUN_ANY_IN_BACKGROUND allow");
            }
        }
        SuExecutor.Result r = SuExecutor.execBatch(cmds, 30_000L);
        int count = r.ok ? cmds.size() : 0;
        return new ApplyResult(
                matched.size(),
                count,
                r.ok
                        ? ("已對 " + count + " 款台灣常用 App 套用背景保活（未觸碰 Doze 白名單）。")
                        : ("部分指令失敗：" + r.stderr)
        );
    }

    /**
     * Apply Taiwan Bank / Payment selective root hiding + Keybox target protection.
     * Also clears any accidental ANGLE override on matched finance apps.
     */
    public static ApplyResult applyTwFinanceProtection(Context ctx) {
        Set<String> installed = queryInstalledPackages();
        List<String> matched = filterInstalled(TW_FINANCE_PKGS, installed);
        if (matched.isEmpty()) {
            return new ApplyResult(0, 0, "本機未偵測到台灣銀行／行動支付預設清單中的已安裝 App。");
        }

        HiddenAppsHelper.HideConfig hc = HiddenAppsHelper.readConfig(ctx);
        Set<String> kbTargets = new LinkedHashSet<>(IntegrityHelper.readTargetPackages());
        for (String pkg : matched) {
            Set<String> hidden = hc.callerRules.computeIfAbsent(pkg, k -> new LinkedHashSet<>());
            for (String rp : HiddenAppsHelper.DEFAULT_ROOT_TOOL_PKGS) {
                if (!rp.equals(pkg)) hidden.add(rp);
            }
            kbTargets.add(pkg);
            // Ensure finance apps never keep accidental ANGLE overrides
            AppVulkanHelper.AngleSelectionState ang = AppVulkanHelper.readSelectionState();
            if (!ang.malformed && ang.map.containsKey(pkg)) {
                AppVulkanHelper.setAppAngleMode(pkg, AppVulkanHelper.MODE_DEFAULT, false);
            }
        }
        HiddenAppsHelper.saveConfig(ctx, hc);
        IntegrityHelper.writeTargetPackages(kbTargets);

        return new ApplyResult(
                matched.size(),
                matched.size(),
                "已將 " + matched.size() + " 款台灣銀行／支付 App 加入選擇性隱藏＋Keybox 目標（已排除 ANGLE）。"
        );
    }
}
