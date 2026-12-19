package com.nezha.control;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Choreographer;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import java.util.Locale;

/**
 * Floating real-time performance monitor pill:
 *   - Panel refresh rate (Hz) + rendered FPS
 *   - Optional battery temperature (°C) + live charging/discharging power (W)
 * Automatically pauses Choreographer callbacks on ACTION_SCREEN_OFF so standby
 * power stays untouched.
 */
public class RefreshRateOverlayService extends Service {

    public static final String ACTION_STOP = "com.nezha.control.action.STOP_OVERLAY";
    private static final String CHANNEL_ID = "nezha_hz_overlay";
    private static final int NOTIF_ID = 1701;

    private static volatile boolean sRunning = false;

    private WindowManager mWindowManager;
    private DisplayManager mDisplayManager;
    private TextView mBadgeView;
    private WindowManager.LayoutParams mParams;
    private Handler mHandler;
    private boolean mScreenOn = true;
    private boolean mScreenReceiverRegistered = false;

    private float mPanelHz = 120f;
    private int mFrameCount = 0;
    private long mLastWindowNs = 0L;
    private int mMeasuredFps = 0;
    private int mTickCounter = 0;
    private float mBatteryTempC = 0f;
    private float mBatteryWatts = 0f;

    public static boolean isRunning() {
        return sRunning;
    }

    private final BroadcastReceiver mScreenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                mScreenOn = false;
                Choreographer.getInstance().removeFrameCallback(mFrameCallback);
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                mScreenOn = true;
                mLastWindowNs = 0L;
                mFrameCount = 0;
                if (sRunning) {
                    Choreographer.getInstance().removeFrameCallback(mFrameCallback);
                    Choreographer.getInstance().postFrameCallback(mFrameCallback);
                }
            }
        }
    };

    private final DisplayManager.DisplayListener mDisplayListener = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int displayId) {
        }

        @Override
        public void onDisplayRemoved(int displayId) {
        }

        @Override
        public void onDisplayChanged(int displayId) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                updatePanelHz();
                renderBadge();
            }
        }
    };

    private final Choreographer.FrameCallback mFrameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!sRunning || !mScreenOn) return;
            if (mLastWindowNs == 0L) {
                mLastWindowNs = frameTimeNanos;
            }
            mFrameCount++;
            long elapsedNs = frameTimeNanos - mLastWindowNs;
            if (elapsedNs >= 500_000_000L) {
                mMeasuredFps = Math.round(mFrameCount * 1_000_000_000f / elapsedNs);
                mFrameCount = 0;
                mLastWindowNs = frameTimeNanos;
                updatePanelHz();
                mTickCounter++;
                // Refresh battery telemetry every ~1.5s to stay ultra-lightweight
                if (mTickCounter % 3 == 1) {
                    updateBatteryTelemetry();
                }
                renderBadge();
            }
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        sRunning = true;
        mScreenOn = true;
        mHandler = new Handler(Looper.getMainLooper());
        mWindowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        mDisplayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);

        startForegroundNotification();
        createOverlayView();
        updatePanelHz();
        updateBatteryTelemetry();
        renderBadge();

        if (mDisplayManager != null) {
            mDisplayManager.registerDisplayListener(mDisplayListener, mHandler);
        }
        IntentFilter sf = new IntentFilter();
        sf.addAction(Intent.ACTION_SCREEN_OFF);
        sf.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(mScreenReceiver, sf, Context.RECEIVER_NOT_EXPORTED);
        mScreenReceiverRegistered = true;

        Choreographer.getInstance().postFrameCallback(mFrameCallback);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        sRunning = false;
        mScreenOn = false;
        Choreographer.getInstance().removeFrameCallback(mFrameCallback);
        if (mScreenReceiverRegistered) {
            try {
                unregisterReceiver(mScreenReceiver);
            } catch (Throwable ignored) {
            }
            mScreenReceiverRegistered = false;
        }
        if (mDisplayManager != null) {
            mDisplayManager.unregisterDisplayListener(mDisplayListener);
        }
        if (mWindowManager != null && mBadgeView != null) {
            try {
                mWindowManager.removeViewImmediate(mBadgeView);
            } catch (Throwable ignored) {
            }
            mBadgeView = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startForegroundNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.overlay_channel_name),
                    NotificationManager.IMPORTANCE_MIN
            );
            nm.createNotificationChannel(ch);
        }
        Notification notif = new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("即時效能監控疊層運行中")
                .setContentText("顯示即時更新率 Hz / FPS / 電池溫度與功耗，可拖曳調整位置")
                .setSmallIcon(R.drawable.ic_nezha_launcher)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    private void createOverlayView() {
        mBadgeView = new TextView(this);
        mBadgeView.setTextColor(Color.parseColor("#22C55E"));
        mBadgeView.setTextSize(12f);
        mBadgeView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        int padH = dp(10);
        int padV = dp(5);
        mBadgeView.setPadding(padH, padV, padH, padV);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#CC0E1117"));
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), Color.parseColor("#663B82F6"));
        mBadgeView.setBackground(bg);

        mParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        mParams.gravity = Gravity.TOP | Gravity.START;
        mParams.x = dp(16);
        mParams.y = dp(48);

        mBadgeView.setOnTouchListener(new View.OnTouchListener() {
            private int startX, startY;
            private float touchX, touchY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = mParams.x;
                        startY = mParams.y;
                        touchX = e.getRawX();
                        touchY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        mParams.x = startX + Math.round(e.getRawX() - touchX);
                        mParams.y = startY + Math.round(e.getRawY() - touchY);
                        if (mWindowManager != null && mBadgeView != null) {
                            mWindowManager.updateViewLayout(mBadgeView, mParams);
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        if (mWindowManager != null) {
            try {
                mWindowManager.addView(mBadgeView, mParams);
            } catch (Throwable ignored) {
                mBadgeView = null;
                stopSelf();
            }
        }
    }

    private void updatePanelHz() {
        if (mDisplayManager == null) return;
        Display d = mDisplayManager.getDisplay(Display.DEFAULT_DISPLAY);
        if (d != null) {
            mPanelHz = d.getRefreshRate();
        }
    }

    private void updateBatteryTelemetry() {
        BatteryChargeHelper.BatteryStats st = BatteryChargeHelper.readStats(this);
        mBatteryTempC = st.tempC;
        mBatteryWatts = st.watts;
    }

    private void renderBadge() {
        if (mBadgeView == null) return;
        int hz = Math.round(mPanelHz);
        if (hz >= 115) {
            mBadgeView.setTextColor(Color.parseColor("#22C55E"));
        } else if (hz >= 85) {
            mBadgeView.setTextColor(Color.parseColor("#3B82F6"));
        } else {
            mBadgeView.setTextColor(Color.parseColor("#22D3EE"));
        }

        boolean detailed = PrivilegedHelper.getPropBool(NezhaProps.PROP_OVERLAY_DETAIL, true);
        if (detailed) {
            mBadgeView.setText(String.format(
                    Locale.US, "%dHz · %dFPS | %.1f°C · %s",
                    hz, mMeasuredFps, mBatteryTempC, BatteryChargeHelper.formatWatts(mBatteryWatts)
            ));
        } else {
            mBadgeView.setText(hz + " Hz · " + mMeasuredFps + " FPS");
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
