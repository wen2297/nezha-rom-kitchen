package com.nezha.control;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pixel/Privacy-inspired Share Link Tracker Stripper (zero resident overhead).
 *
 * Works both as an Android ACTION_SEND (text/plain) share target and as a
 * standalone utility screen opened from NezhaControl Tab 3.
 */
public class CleanShareActivity extends Activity {

    private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s<>\"'）)】」』]+");

    private static final Set<String> TRACKING_EXACT_KEYS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "fbclid", "gclid", "dclid", "msclkid", "yclid",
                    "igsh", "igshid", "si", "ref", "ref_src", "ref_url",
                    "spm", "mc_cid", "mc_eid", "s", "t", "feature", "pp",
                    "share_id", "sender_device", "sender_web_id", "_r",
                    "xmt", "slof", "rdt"
            ))
    );

    private EditText mInputEt;
    private TextView mOutputTv;
    private String mLastCleaned = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Intent incoming = getIntent();
        if (incoming != null && Intent.ACTION_SEND.equals(incoming.getAction())) {
            String shared = incoming.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null && !shared.trim().isEmpty()) {
                String cleaned = cleanTextUrls(shared);
                copyToClipboard(this, cleaned);
                Toast.makeText(this, "已清除追蹤參數並複製連結", Toast.LENGTH_SHORT).show();
                Intent out = new Intent(Intent.ACTION_SEND);
                out.setType("text/plain");
                out.putExtra(Intent.EXTRA_TEXT, cleaned);
                startActivity(Intent.createChooser(out, "分享乾淨連結"));
                finish();
                return;
            }
        }

        // Interactive standalone mode (launched from NezhaControl Tab 3)
        getWindow().setStatusBarColor(UiTheme.COLOR_BG_PAGE);
        getWindow().setNavigationBarColor(UiTheme.COLOR_BG_SUNKEN);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(UiTheme.COLOR_BG_PAGE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = UiTheme.dp(this, 16);
        root.setPadding(p, p, p, p);

        TextView title = new TextView(this);
        title.setText("連結去追蹤工具");
        title.setTextColor(UiTheme.COLOR_TEXT_PRIMARY);
        title.setTextSize(20f);
        title.setPadding(0, 0, 0, UiTheme.dp(this, 6));
        root.addView(title);

        TextView desc = new TextView(this);
        desc.setText("也可直接在 IG / Threads / YouTube / 蝦皮按「分享 → 去除追蹤碼並分享」，自動剝離 fbclid、igsh、si、utm_* 等追蹤參數（零背景常駐）。");
        desc.setTextColor(UiTheme.COLOR_TEXT_SECONDARY);
        desc.setTextSize(12f);
        desc.setPadding(0, 0, 0, UiTheme.dp(this, 14));
        root.addView(desc);

        LinearLayout card = UiTheme.makeCard(this);
        mInputEt = UiTheme.makeStyledInput(this, "貼上含有追蹤參數的連結或文字…");
        mInputEt.setSingleLine(false);
        mInputEt.setMinLines(3);
        card.addView(mInputEt);

        Button cleanBtn = UiTheme.makePillButton(this, "清除追蹤碼並複製", UiTheme.COLOR_ACCENT, Color.WHITE);
        cleanBtn.setOnClickListener(v -> {
            String raw = mInputEt.getText() != null ? mInputEt.getText().toString() : "";
            mLastCleaned = cleanTextUrls(raw);
            mOutputTv.setText(mLastCleaned.isEmpty() ? "（尚未輸入內容）" : mLastCleaned);
            if (!mLastCleaned.isEmpty()) {
                copyToClipboard(this, mLastCleaned);
                Toast.makeText(this, "已複製乾淨連結", Toast.LENGTH_SHORT).show();
            }
        });
        card.addView(cleanBtn);

        mOutputTv = new TextView(this);
        mOutputTv.setTextColor(UiTheme.COLOR_CYAN);
        mOutputTv.setTextSize(12.5f);
        mOutputTv.setPadding(0, UiTheme.dp(this, 10), 0, UiTheme.dp(this, 8));
        mOutputTv.setTextIsSelectable(true);
        card.addView(mOutputTv);

        Button shareBtn = UiTheme.makePillButton(this, "分享乾淨連結", UiTheme.COLOR_BG_ELEVATED, UiTheme.COLOR_TEXT_PRIMARY);
        shareBtn.setOnClickListener(v -> {
            if (mLastCleaned.isEmpty()) {
                String raw = mInputEt.getText() != null ? mInputEt.getText().toString() : "";
                mLastCleaned = cleanTextUrls(raw);
            }
            if (mLastCleaned.isEmpty()) return;
            Intent out = new Intent(Intent.ACTION_SEND);
            out.setType("text/plain");
            out.putExtra(Intent.EXTRA_TEXT, mLastCleaned);
            startActivity(Intent.createChooser(out, "分享乾淨連結"));
        });
        card.addView(shareBtn);
        root.addView(card);

        scroll.addView(root);
        setContentView(scroll);
    }

    public static String cleanTextUrls(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        Matcher m = URL_PATTERN.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String orig = m.group();
            String cleaned = stripTrackingParams(orig);
            m.appendReplacement(sb, Matcher.quoteReplacement(cleaned));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public static String stripTrackingParams(String url) {
        if (url == null || url.isEmpty() || !url.contains("?")) {
            return url == null ? "" : url;
        }
        try {
            URI uri = new URI(url);
            String rawQuery = uri.getRawQuery();
            if (rawQuery == null || rawQuery.isEmpty()) {
                return url;
            }
            StringBuilder kept = new StringBuilder();
            for (String pair : rawQuery.split("&")) {
                if (pair.isEmpty()) continue;
                int eq = pair.indexOf('=');
                String key = (eq >= 0 ? pair.substring(0, eq) : pair).toLowerCase(java.util.Locale.US);
                if (key.startsWith("utm_") || TRACKING_EXACT_KEYS.contains(key)) {
                    continue;
                }
                if (kept.length() > 0) kept.append('&');
                kept.append(pair);
            }
            int qIdx = url.indexOf('?');
            int hIdx = url.indexOf('#');
            String base = url.substring(0, qIdx);
            String frag = (hIdx > qIdx) ? url.substring(hIdx) : "";
            return kept.length() > 0 ? (base + "?" + kept + frag) : (base + frag);
        } catch (Throwable ignored) {
            return url;
        }
    }

    private static void copyToClipboard(Context ctx, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("clean_url", text));
            }
        } catch (Throwable ignored) {
        }
    }
}
