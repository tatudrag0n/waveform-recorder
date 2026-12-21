package com.mct.waverec;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Waveform display: rounded bars, played portion in purple, unplayed in
 * pale lavender, trim region highlighted, playhead line. Tapping or
 * dragging seeks (fraction of the full recording reported to listener).
 */
public class WaveformView extends View {

    public interface OnSeekListener {
        void onSeek(float fraction);
    }

    static final int PURPLE = Color.rgb(124, 58, 237);       // #7C3AED
    static final int PURPLE_DARK = Color.rgb(91, 33, 182);   // #5B21B6
    static final int PALE = Color.rgb(221, 214, 254);        // #DDD6FE
    static final int SURFACE = Color.rgb(245, 243, 255);     // #F5F3FF
    static final int TRIM_SHADE = Color.argb(46, 124, 58, 237);

    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint headPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private float[] peaks = new float[0];
    private float playFraction = -1f;   // 0..1 of full length, -1 = hidden
    private float trimStart = 0f;       // 0..1
    private float trimEnd = 1f;         // 0..1
    private boolean live = false;
    private OnSeekListener seekListener;

    public WaveformView(Context context) {
        super(context);
        bgPaint.setColor(SURFACE);
        shadePaint.setColor(TRIM_SHADE);
        headPaint.setColor(PURPLE_DARK);
        headPaint.setStrokeWidth(4f);
    }

    public void setPeaks(float[] peaks) {
        this.peaks = peaks == null ? new float[0] : peaks;
        invalidate();
    }

    public void setPlayFraction(float fraction) {
        this.playFraction = fraction;
        invalidate();
    }

    public void setTrim(float startFraction, float endFraction) {
        this.trimStart = startFraction;
        this.trimEnd = endFraction;
        invalidate();
    }

    public void setLive(boolean live) {
        this.live = live;
        invalidate();
    }

    public void setOnSeekListener(OnSeekListener listener) {
        this.seekListener = listener;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float radius = 28f;
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, radius, radius, bgPaint);

        float padX = 24f;
        float innerW = w - padX * 2;
        float midY = h / 2f;
        float maxBarH = h * 0.78f;

        // Trim region shading (not while live-recording).
        if (!live && peaks.length > 0) {
            float x0 = padX + innerW * trimStart;
            float x1 = padX + innerW * trimEnd;
            rect.set(x0, 8f, x1, h - 8f);
            canvas.drawRoundRect(rect, 18f, 18f, shadePaint);
        }

        if (peaks.length == 0) {
            // Idle placeholder: gentle dotted center line.
            barPaint.setColor(PALE);
            float dotR = 5f;
            int dots = 24;
            for (int i = 0; i < dots; i++) {
                float x = padX + innerW * (i + 0.5f) / dots;
                canvas.drawCircle(x, midY, dotR, barPaint);
            }
            return;
        }

        int n = peaks.length;
        float slot = innerW / n;
        float barW = Math.max(3f, slot * 0.62f);
        for (int i = 0; i < n; i++) {
            float frac = (i + 0.5f) / n;
            boolean played = playFraction >= 0 && frac <= playFraction;
            boolean inTrim = live || (frac >= trimStart && frac <= trimEnd);
            if (played || live) {
                barPaint.setColor(PURPLE);
            } else if (inTrim) {
                barPaint.setColor(Color.rgb(167, 139, 250)); // #A78BFA
            } else {
                barPaint.setColor(PALE);
            }
            float barH = Math.max(8f, peaks[i] * maxBarH);
            float x = padX + slot * i + (slot - barW) / 2f;
            rect.set(x, midY - barH / 2f, x + barW, midY + barH / 2f);
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, barPaint);
        }

        if (playFraction >= 0) {
            float x = padX + innerW * Math.max(0f, Math.min(1f, playFraction));
            canvas.drawLine(x, 10f, x, h - 10f, headPaint);
            barPaint.setColor(PURPLE_DARK);
            canvas.drawCircle(x, 16f, 9f, barPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (seekListener == null || peaks.length == 0 || live) {
            return super.onTouchEvent(event);
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            float padX = 24f;
            float innerW = getWidth() - padX * 2;
            float fraction = (event.getX() - padX) / innerW;
            fraction = Math.max(0f, Math.min(1f, fraction));
            seekListener.onSeek(fraction);
            return true;
        }
        return super.onTouchEvent(event);
    }
}
