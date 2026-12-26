package com.nezha.control.tiles;

import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import com.nezha.control.IntegrityHelper;
import com.nezha.control.SpeakerAudioHelper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Quick Settings Tile: Safe ROM Speaker Audio Profile (cycles stock / vocal / gaming / cinema).
 */
public class SpeakerProfileTileService extends TileService {

    private static final String LABEL = "喇叭音效";
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        mExecutor.execute(() -> {
            String cur = SpeakerAudioHelper.getSavedProfile();
            mMain.post(() -> render(cur));
        });
    }

    @Override
    public void onClick() {
        super.onClick();
        mExecutor.execute(() -> {
            String cur = SpeakerAudioHelper.getSavedProfile();
            int curIdx = indexOfProfile(cur);
            int nextIdx = (curIdx + 1) % SpeakerAudioHelper.PROFILES.length;
            String next = SpeakerAudioHelper.PROFILES[nextIdx];
            IntegrityHelper.OpResult res = SpeakerAudioHelper.applyProfile(next);
            String actual = res.ok ? next : cur;
            mMain.post(() -> {
                render(actual);
                if (!res.ok) {
                    Toast.makeText(getApplicationContext(), res.message, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void render(String profile) {
        int idx = indexOfProfile(profile);
        boolean active = !SpeakerAudioHelper.PROFILE_STOCK.equals(profile);
        TileHelper.updateTile(
                this,
                active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE,
                LABEL,
                SpeakerAudioHelper.PROFILE_LABELS[idx]
        );
    }

    private static int indexOfProfile(String profile) {
        for (int i = 0; i < SpeakerAudioHelper.PROFILES.length; i++) {
            if (SpeakerAudioHelper.PROFILES[i].equals(profile)) {
                return i;
            }
        }
        return 0;
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }
}
