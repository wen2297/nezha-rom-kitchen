package com.nezha.control;

import android.content.Context;
import android.content.SharedPreferences;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Private DNS 3-state Quick Settings Tile (NezhaControl v2.7.0).
 * Replaces DcDimmingTileService while preserving exact service count = 9.
 *
 * Cycles:
 *   opportunistic (自動) -> hostname (加密 DNS, default dns.adguard-dns.com) -> off (關閉)
 *
 * Zero background polling: single read-only query in onStartListening().
 */
public class PrivateDnsTileService extends TileService {

    public static final String PREFS_NAME = "nezha_private_dns_prefs";
    public static final String KEY_HOSTNAME = "custom_dns_hostname";
    public static final String DEFAULT_HOSTNAME = "dns.adguard-dns.com";

    public static final String MODE_AUTO = "opportunistic";
    public static final String MODE_HOSTNAME = "hostname";
    public static final String MODE_OFF = "off";

    public static String getSavedHostname(Context ctx) {
        if (ctx == null) return DEFAULT_HOSTNAME;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String host = sp.getString(KEY_HOSTNAME, DEFAULT_HOSTNAME);
            if (host == null || host.trim().isEmpty()) return DEFAULT_HOSTNAME;
            return host.trim();
        } catch (Throwable ignored) {
            return DEFAULT_HOSTNAME;
        }
    }

    public static boolean isValidHostname(String host) {
        if (host == null) return false;
        String h = host.trim();
        if (h.isEmpty() || h.length() > 253) return false;
        return h.matches("^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$") && h.contains(".");
    }

    public static boolean saveHostname(Context ctx, String host) {
        if (ctx == null || !isValidHostname(host)) return false;
        try {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_HOSTNAME, host.trim())
                    .apply();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String nextMode(String currentMode) {
        if (MODE_AUTO.equalsIgnoreCase(currentMode)) return MODE_HOSTNAME;
        if (MODE_HOSTNAME.equalsIgnoreCase(currentMode)) return MODE_OFF;
        return MODE_AUTO;
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        new Thread(this::refreshTileFromSystem, "nezha-dns-tile-read").start();
    }

    @Override
    public void onClick() {
        super.onClick();
        new Thread(() -> {
            String cur = readCurrentMode();
            String next = nextMode(cur);
            String host = getSavedHostname(this);
            if (!isValidHostname(host)) host = DEFAULT_HOSTNAME;
            String cmd;
            if (MODE_HOSTNAME.equals(next)) {
                cmd = "settings put global private_dns_specifier " + SuExecutor.shellQuote(host)
                        + " && settings put global private_dns_mode hostname";
            } else {
                cmd = "settings put global private_dns_mode " + SuExecutor.shellQuote(next);
            }
            SuExecutor.execRoot(cmd);
            refreshTileFromSystem();
        }, "nezha-dns-tile-click").start();
    }

    private String readCurrentMode() {
        SuExecutor.Result res = SuExecutor.execRoot("settings get global private_dns_mode 2>/dev/null");
        if (!res.ok || res.stdout == null) return MODE_AUTO;
        String val = res.stdout.trim();
        if (val.isEmpty() || "null".equalsIgnoreCase(val)) return MODE_AUTO;
        return val;
    }

    private void refreshTileFromSystem() {
        final String mode = readCurrentMode();
        final String host = getSavedHostname(this);
        final Tile tile = getQsTile();
        if (tile == null) return;
        if (MODE_HOSTNAME.equalsIgnoreCase(mode)) {
            tile.setState(Tile.STATE_ACTIVE);
            tile.setLabel("加密 DNS");
            tile.setSubtitle(host);
        } else if (MODE_OFF.equalsIgnoreCase(mode)) {
            tile.setState(Tile.STATE_INACTIVE);
            tile.setLabel("私人 DNS");
            tile.setSubtitle("已關閉");
        } else {
            tile.setState(Tile.STATE_ACTIVE);
            tile.setLabel("私人 DNS");
            tile.setSubtitle("自動");
        }
        try {
            tile.updateTile();
        } catch (Throwable ignored) {
        }
    }
}
