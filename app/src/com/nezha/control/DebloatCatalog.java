package com.nezha.control;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Curated catalog of Xiaomi HyperOS 3/4 (CN & Global) system bloatware packages
 * that can be safely disabled or restored at runtime from DebloatManagerActivity.
 */
public final class DebloatCatalog {

    public static final Map<String, String> PACKAGES = new LinkedHashMap<>();

    static {
        // Ads & Telemetry
        PACKAGES.put("com.miui.systemAdSolution", "小米系統廣告服務 (MSA)");
        PACKAGES.put("com.miui.msa.global", "小米國際版廣告服務 (MSA Global)");
        PACKAGES.put("com.miui.analytics", "小米系統遙測分析 (Analytics)");
        PACKAGES.put("com.miui.daemon", "小米背景資料收集服務 (Daemon)");
        PACKAGES.put("com.miui.hybrid", "快應用服務框架 (Quick Apps)");
        PACKAGES.put("com.miui.hybrid.accessory", "快應用擴充元件");
        PACKAGES.put("com.xiaomi.ab", "小米 A/B 推廣測試服務");
        PACKAGES.put("com.miui.bugreport", "使用者回饋與錯誤回報");
        PACKAGES.put("com.miui.miservice", "小米服務與回饋");

        // HyperOS Promo / Commercial Apps
        PACKAGES.put("com.miui.newhome", "內容中心 / 資訊流");
        PACKAGES.put("com.miui.personalassistant", "智慧助理 / 負一屏");
        PACKAGES.put("com.mi.globalminusscreen", "國際版負一屏 (App Vault)");
        PACKAGES.put("com.xiaomi.gamecenter", "小米遊戲中心");
        PACKAGES.put("com.xiaomi.gamecenter.sdk.service", "遊戲中心 SDK 服務");
        PACKAGES.put("com.xiaomi.glgm", "國際版遊戲中心");
        PACKAGES.put("com.xiaomi.shop", "小米商城");
        PACKAGES.put("com.mi.global.shop", "小米國際商城");
        PACKAGES.put("com.xiaomi.youpin", "小米有品");
        PACKAGES.put("com.xiaomi.jr", "天星金融");
        PACKAGES.put("com.xiaomi.vipaccount", "小米社區");
        PACKAGES.put("com.xiaomi.mipicks", "GetApps 國際應用商店");
        PACKAGES.put("com.xiaomi.discover", "系統應用更新器 (Discover)");
        PACKAGES.put("com.miui.video", "小米影音 (CN)");
        PACKAGES.put("com.miui.videoplayer", "小米影片 (Global)");
        PACKAGES.put("com.miui.player", "小米音樂");
        PACKAGES.put("com.duokan.reader", "多看閱讀");
        PACKAGES.put("com.miui.yellowpage", "生活黃頁");
        PACKAGES.put("com.miui.virtualsim", "全球上網");
        PACKAGES.put("com.miui.voiceassist", "小愛同學語音助理");
        PACKAGES.put("com.miui.contentextension", "傳送門");
        PACKAGES.put("com.miui.phrase", "常用語");
        PACKAGES.put("com.miui.userguide", "使用手冊");
        PACKAGES.put("com.miui.touchassistant", "懸浮球");
        PACKAGES.put("com.xiaomi.joyose", "Joyose 溫控與推播調度");
        PACKAGES.put("com.mi.globalbrowser", "小米國際版瀏覽器");

        // Partner Bloatware
        PACKAGES.put("com.facebook.appmanager", "Facebook 預載管理員");
        PACKAGES.put("com.facebook.services", "Facebook 背景服務");
        PACKAGES.put("com.facebook.system", "Facebook 系統安裝器");
        PACKAGES.put("com.netflix.partner.activation", "Netflix 合作夥伴啟用服務");
        PACKAGES.put("com.amazon.appmanager", "Amazon 預載管理員");
        PACKAGES.put("com.microsoft.appmanager", "Microsoft 預載管理員");
    }

    private DebloatCatalog() {
    }
}
