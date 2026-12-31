package com.mct.waverec;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * Pitch display views: a cents meter for the live note and a pitch
 * contour graph for a recorded track. Square corners, theme colors
 * only, no decoration beyond the data.
 */
public final class PitchViews {

    private PitchViews() {}

    /** Horizontal cents meter: centre = in tune, needle = deviation. */
    public static final class CentsMeter extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Themes.Theme theme;
        private double cents = 0;      // -50..+50
        private boolean voiced = false;

        public CentsMeter(Context context) {
            super(context);
        }

        public void setTheme(Themes.Theme theme) {
            this.theme = theme;
            invalidate();
        }

        public void setPitch(double cents, boolean voiced) {
            this.cents = Math.max(-50, Math.min(50, cents));
            this.voiced = voiced;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (theme == null) return;
            float w = getWidth();
            float h = getHeight();
            float midY = h * 0.38f;
            // Scale labels: flat / in tune / sharp (Gemini eval).
            paint.setColor(theme.muted);
            paint.setTextSize(h * 0.30f);
            paint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText("低 -50", 0, h - 2, paint);
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("合ってる", w / 2f, h - 2, paint);
            paint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText("+50 高", w, h - 2, paint);
            // Track: inset groove (dark top edge, light below it).
            paint.setColor(Material.shift(theme.pale, theme.dark ? -0.02f : -0.05f));
            canvas.drawRect(0, midY - 3, w, midY + 2, paint);
            paint.setColor(theme.dark ? Material.shift(theme.bg, 0.12f)
                    : Color.WHITE);
            canvas.drawRect(0, midY + 2, w, midY + 4, paint);
            // Tick marks every 10 cents, centre tick taller.
            paint.setColor(theme.muted);
            for (int c = -50; c <= 50; c += 10) {
                float x = (c + 50) / 100f * w;
                float len = c == 0 ? h * 0.42f : h * 0.22f;
                canvas.drawRect(x - 1, midY - len, x + 1, midY + len, paint);
            }
            if (!voiced) return;
            // In-tune zone (±10 cents) highlight behind the needle.
            paint.setColor(theme.pale);
            canvas.drawRect(0.4f * w, midY - h * 0.42f, 0.6f * w,
                    midY + h * 0.42f, paint);
            boolean inTune = Math.abs(cents) <= 10;
            float nx = (float) ((cents + 50) / 100.0 * w);
            float needleHalf = Math.max(3f, w * 0.006f);
            // Needle shadow, then the needle with a lit left edge.
            paint.setColor(Color.argb(46, 0, 0, 0));
            canvas.drawRect(nx - needleHalf + 2, 4, nx + needleHalf + 2,
                    h * 0.62f + 2, paint);
            // Accent only as the in-tune signal; otherwise ink.
            paint.setColor(inTune ? theme.accent : theme.text);
            canvas.drawRect(nx - needleHalf, 2, nx + needleHalf, h * 0.62f, paint);
            paint.setColor(Color.argb(90, 255, 255, 255));
            canvas.drawRect(nx - needleHalf, 2, nx - needleHalf + 1.5f,
                    h * 0.62f, paint);
        }
    }

    /** Pitch contour over time. Y axis = MIDI note, gridlines per octave C. */
    public static final class PitchGraph extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Themes.Theme theme;
        private Pitch.Result[] frames;
        private float playFraction = -1f;

        public PitchGraph(Context context) {
            super(context);
        }

        public void setTheme(Themes.Theme theme) {
            this.theme = theme;
            invalidate();
        }

        public void setFrames(Pitch.Result[] frames) {
            this.frames = frames;
            invalidate();
        }

        public Pitch.Result[] frames() {
            return frames;
        }

        public void setPlayFraction(float fraction) {
            this.playFraction = fraction;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (theme == null) return;
            float w = getWidth();
            float h = getHeight();
            // Same LCD unit as the waveform display.
            RectF lcd = Material.drawLcdBezel(canvas, new RectF(0, 0, w, h),
                    theme, getResources().getDisplayMetrics().density,
                    false, "PITCH");
            canvas.save();
            canvas.clipRect(lcd);
            canvas.translate(lcd.left, lcd.top);
            w = lcd.width();
            h = lcd.height();
            if (frames == null || frames.length == 0) {
                paint.setColor(theme.panelMuted);
                paint.setTextSize(h * 0.14f);
                paint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText("音高グラフ未解析", w / 2f, h / 2f, paint);
                canvas.restore();
                return;
            }
            // Y range from voiced frames, padded, at least one octave.
            double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
            for (Pitch.Result r : frames) {
                if (!r.voiced) continue;
                double m = Pitch.freqToMidi(r.freqHz);
                lo = Math.min(lo, m);
                hi = Math.max(hi, m);
            }
            if (lo == Double.MAX_VALUE) {
                paint.setColor(theme.panelMuted);
                paint.setTextSize(h * 0.14f);
                paint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText("有声音が見つかりませんでした", w / 2f, h / 2f, paint);
                canvas.restore();
                return;
            }
            double mid = (lo + hi) / 2;
            lo = Math.min(lo - 2, mid - 6);
            hi = Math.max(hi + 2, mid + 6);
            float padL = h * 0.55f; // room for note labels
            float plotW = w - padL - 8;
            // Octave gridlines at each C, labelled.
            paint.setTextSize(h * 0.13f);
            paint.setTextAlign(Paint.Align.LEFT);
            for (int midi = (int) Math.ceil(lo); midi <= hi; midi++) {
                if (midi % 12 != 0) continue;
                float y = yFor(midi, lo, hi, h);
                paint.setColor(theme.hairline);
                canvas.drawRect(padL, y - 1, w - 8, y + 1, paint);
                paint.setColor(theme.panelMuted);
                canvas.drawText(Pitch.noteNameForMidi(midi), 4,
                        y + h * 0.045f, paint);
            }
            // Contour: soft under-glow pass, then the core line.
            paint.setColor(Material.alpha(theme.panelAccent, 52));
            paint.setStrokeWidth(Math.max(5f, h * 0.05f));
            paint.setStrokeCap(Paint.Cap.SQUARE);
            float gx = -1, gy = -1;
            for (int i = 0; i < frames.length; i++) {
                Pitch.Result r = frames[i];
                if (!r.voiced) { gx = -1; continue; }
                float x = padL + plotW * (frames.length == 1 ? 0.5f
                        : i / (float) (frames.length - 1));
                float y = yFor(Pitch.freqToMidi(r.freqHz), lo, hi, h);
                if (gx >= 0) canvas.drawLine(gx, gy, x, y, paint);
                gx = x;
                gy = y;
            }
            paint.setColor(theme.panelAccent);
            paint.setStrokeWidth(Math.max(2f, h * 0.02f));
            paint.setStrokeCap(Paint.Cap.SQUARE);
            float prevX = -1, prevY = -1;
            for (int i = 0; i < frames.length; i++) {
                Pitch.Result r = frames[i];
                if (!r.voiced) {
                    prevX = -1;
                    continue;
                }
                float x = padL + plotW * (frames.length == 1 ? 0.5f
                        : i / (float) (frames.length - 1));
                float y = yFor(Pitch.freqToMidi(r.freqHz), lo, hi, h);
                if (prevX >= 0) canvas.drawLine(prevX, prevY, x, y, paint);
                else canvas.drawPoint(x, y, paint);
                prevX = x;
                prevY = y;
            }
            if (playFraction >= 0 && playFraction <= 1) {
                paint.setColor(android.graphics.Color.WHITE);
                float x = padL + plotW * playFraction;
                canvas.drawRect(x - 1.5f, 0, x + 1.5f, h, paint);
            }
            canvas.restore();
        }

        private float yFor(double midi, double lo, double hi, float h) {
            float pad = h * 0.08f;
            return (float) (pad + (hi - midi) / (hi - lo) * (h - pad * 2));
        }
    }
}
