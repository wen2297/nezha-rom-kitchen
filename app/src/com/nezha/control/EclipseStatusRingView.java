package com.nezha.control;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.view.View;

/**
 * Minimalist Dark Eclipse hero status ring (pure Canvas, zero animation loop / zero battery cost).
 * Color adapts cleanly to the active Smart Scene.
 */
public class EclipseStatusRingView extends View {

    private final Paint mTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mArcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mTitlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSubPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mBounds = new RectF();

    private String mHeadline = "日常待命";
    private String mSubtitle = "正常運作中";
    private int mAccentColor = Color.parseColor("#58A6FF");
    private float mSweepDeg = 270f;

    public EclipseStatusRingView(Context ctx) {
        super(ctx);
        float d = ctx.getResources().getDisplayMetrics().density;

        mTrackPaint.setStyle(Paint.Style.STROKE);
        mTrackPaint.setStrokeWidth(7f * d);
        mTrackPaint.setColor(Color.parseColor("#182233"));

        mGlowPaint.setStyle(Paint.Style.STROKE);
        mGlowPaint.setStrokeWidth(16f * d);
        mGlowPaint.setStrokeCap(Paint.Cap.ROUND);
        mGlowPaint.setColor(Color.argb(46, 88, 166, 255));

        mArcPaint.setStyle(Paint.Style.STROKE);
        mArcPaint.setStrokeWidth(7f * d);
        mArcPaint.setStrokeCap(Paint.Cap.ROUND);

        mTitlePaint.setColor(Color.parseColor("#F0F6FC"));
        mTitlePaint.setTextSize(22f * d);
        mTitlePaint.setTypeface(Typeface.DEFAULT_BOLD);
        mTitlePaint.setTextAlign(Paint.Align.CENTER);

        mSubPaint.setColor(Color.parseColor("#8B98AD"));
        mSubPaint.setTextSize(12.5f * d);
        mSubPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setStatus(String headline, String subtitle, int accentColor, float sweepFraction) {
        mHeadline = headline != null ? headline : "日常待命";
        mSubtitle = subtitle != null ? subtitle : "";
        mAccentColor = accentColor;
        float clamped = Math.max(0.15f, Math.min(1f, sweepFraction));
        mSweepDeg = 360f * clamped;
        mGlowPaint.setColor(Color.argb(44, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)));
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int size = UiTheme.dp(getContext(), 196);
        int w = resolveSize(size, widthMeasureSpec);
        int h = resolveSize(size, heightMeasureSpec);
        int side = Math.min(w, h);
        setMeasuredDimension(side, side);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float d = getResources().getDisplayMetrics().density;
        float pad = 16f * d;
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        mBounds.set(pad, pad, getWidth() - pad, getHeight() - pad);

        canvas.drawOval(mBounds, mTrackPaint);
        canvas.drawArc(mBounds, -90f, mSweepDeg, false, mGlowPaint);

        int lightTint = Color.rgb(
                Math.min(255, Color.red(mAccentColor) + 55),
                Math.min(255, Color.green(mAccentColor) + 55),
                Math.min(255, Color.blue(mAccentColor) + 55)
        );
        mArcPaint.setShader(new SweepGradient(cx, cy, new int[]{mAccentColor, lightTint, mAccentColor}, null));
        canvas.drawArc(mBounds, -90f, mSweepDeg, false, mArcPaint);

        canvas.drawText(mHeadline, cx, cy - 2f * d, mTitlePaint);
        canvas.drawText(mSubtitle, cx, cy + 20f * d, mSubPaint);
    }
}
