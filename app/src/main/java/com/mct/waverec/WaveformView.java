package com.mct.waverec;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewOutlineProvider;

/**
 * Waveform display on a matte-black studio panel (gradient + grain,
 * see {@link Material#drawPanel}): square bars with a narrow vertical
 * light falloff, played portion in the theme panel accent, unplayed in
 * low-alpha white, trim region shaded, glowing white playhead. Quarter
 * gridlines and a centre line are the only decoration, and both carry
 * position meaning. Tapping or dragging seeks (fraction of the full
 * recording reported to listener). Colors come from {@link Themes.Theme}.
 */
public class WaveformView extends View {

    public interface OnSeekListener {
        void onSeek(float fraction);
    }

    /** LCD modes: waveform, trim handles, pitch-blob editor. */
    public enum Mode { WAVE, TRIM, EDIT }

    public interface OnTrimListener {
        void onTrim(float startFraction, float endFraction, boolean finished);
    }

    public interface OnBlobListener {
        void onBlobEdited(PitchEdit.Blob blob, int previousMidi);
        /** Tap selected a note (audition it). */
        void onBlobSelected(PitchEdit.Blob blob);
    }

    /** Alpha of the white trim-region shade over the black panel. */
    private static final int TRIM_SHADE_ALPHA = 22;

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
    private boolean recLed = false;
    private boolean mini = false;
    private double tunerCents = 0;
    private boolean tunerVoiced = false;
    private String tunerNote = "--";
    private float inputLevel = 0f;
    private final RectF lcdRect = new RectF();
    private OnSeekListener seekListener;
    private Mode mode = Mode.WAVE;
    private OnTrimListener trimListener;
    private OnBlobListener blobListener;
    private java.util.List<PitchEdit.Blob> editBlobs;
    private PitchEdit.Frame[] editFrames;
    private double editDuration = 0;
    private int editKeyRoot = 0;
    private MusicTheory.Scale editScale = MusicTheory.Scale.MAJOR;
    private PitchEdit.Blob dragBlob;
    private PitchEdit.Blob selectedBlob;
    private float dragStartY;
    private float dragStartX;
    private float dragCurX;
    private float dragCurY;
    private int dragStartMidi;
    private boolean dragMoved;
    private boolean panning;
    private float panStartX;
    private double panStartWindowStart;
    private EditGeometry.Viewport editViewport;
    private boolean followPlayhead = true;
    private ScaleGestureDetector scaleDetector;
    private int dragHandle; // 0 none, 1 start, 2 end
    private float barShaderHeight = -1f;
    private Shader playedShader;
    private Shader unplayedShader;
    private Shader dimShader;
    private Themes.Theme theme = Themes.DEFAULT;

    public WaveformView(Context context) {
        super(context);
        headPaint.setStrokeWidth(4f);
        // The panel is a physical object: soft shadow on the ground.
        setElevation(dp(3));
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(),
                        view.getHeight(), dp(6));
            }
        });
        applyThemeColors();
        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        if (mode != Mode.EDIT || editViewport == null) {
                            return false;
                        }
                        RectF lcd = lcdBounds();
                        double anchor = editViewport.xToTime(
                                detector.getFocusX(), lcd.left + dp(30),
                                lcd.width() - dp(40));
                        editViewport.zoom(detector.getScaleFactor(), anchor);
                        invalidate();
                        return true;
                    }
                });
    }

    /** Switch colors to the given theme (null restores the default). */
    public void setTheme(Themes.Theme theme) {
        this.theme = theme == null ? Themes.DEFAULT : theme;
        applyThemeColors();
        invalidate();
    }

    private void applyThemeColors() {
        bgPaint.setColor(theme.panel);
        barShaderHeight = -1f; // rebuild bar gradients for the new theme
        shadePaint.setColor(Color.argb(TRIM_SHADE_ALPHA, 255, 255, 255));
        headPaint.setColor(Color.WHITE);
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    public void setPeaks(float[] peaks) {
        this.peaks = peaks == null ? new float[0] : peaks;
        invalidate();
    }

    public void setPlayFraction(float fraction) {
        this.playFraction = fraction;
        if (mode == Mode.EDIT && followPlayhead && editViewport != null
                && fraction >= 0 && editDuration > 0) {
            editViewport.follow(fraction * editDuration);
        }
        invalidate();
    }

    public void setTrim(float startFraction, float endFraction) {
        this.trimStart = startFraction;
        this.trimEnd = endFraction;
        invalidate();
    }

    public void setLive(boolean live) {
        this.live = live;
        this.recLed = live;
        invalidate();
    }

    /** REC LED on the bezel (lit only while actually recording). */
    public void setRecLed(boolean on) {
        if (recLed != on) {
            recLed = on;
            invalidate();
        }
    }

    /** Lane mini waveform: plain dark strip, no bezel or silk. */
    public void setMini(boolean mini) {
        this.mini = mini;
        setElevation(0f);
        invalidate();
    }

    /** Recording-context LCD data: tuner + input level, drawn big. */
    public void setTuner(double cents, boolean voiced, String note,
                         float level) {
        tunerCents = cents;
        tunerVoiced = voiced;
        tunerNote = note == null ? "--" : note;
        inputLevel = level;
        if (recLed) invalidate();
    }

    public void setInputLevel(float level) {
        inputLevel = level;
        if (recLed) invalidate();
    }

    private RectF lcdBounds() {
        float d = getResources().getDisplayMetrics().density;
        lcdRect.set(d * 15, d * 14, getWidth() - d * 15,
                getHeight() - d * 24);
        return lcdRect;
    }

    public void setOnSeekListener(OnSeekListener listener) {
        this.seekListener = listener;
    }

    public void setMode(Mode mode) {
        this.mode = mode == null ? Mode.WAVE : mode;
        invalidate();
    }

    public Mode getMode() { return mode; }

    public void setOnTrimListener(OnTrimListener listener) {
        this.trimListener = listener;
    }

    public void setOnBlobListener(OnBlobListener listener) {
        this.blobListener = listener;
    }

    /** Pitch editor data (blobs are edited in place by dragging). */
    public void setEditData(java.util.List<PitchEdit.Blob> blobs,
                            PitchEdit.Frame[] frames, double duration,
                            int keyRoot, MusicTheory.Scale scale) {
        boolean newTrack = editViewport == null
                || Math.abs(editDuration - duration) > 0.01;
        this.editBlobs = blobs;
        this.editFrames = frames;
        this.editDuration = duration;
        this.editKeyRoot = keyRoot;
        this.editScale = scale == null ? MusicTheory.Scale.MAJOR : scale;
        if (newTrack && duration > 0) {
            editViewport = new EditGeometry.Viewport(duration);
            selectedBlob = null;
        }
        invalidate();
    }

    public void setSelectedBlob(PitchEdit.Blob blob) {
        selectedBlob = blob;
        invalidate();
    }

    public PitchEdit.Blob getSelectedBlob() { return selectedBlob; }

    public void setFollowPlayhead(boolean follow) {
        followPlayhead = follow;
    }

    public boolean isFollowPlayhead() { return followPlayhead; }

    /** Zoom buttons: factor >1 zooms in around selection/playhead. */
    public void zoomEdit(double factor) {
        if (editViewport == null) return;
        double anchor = selectedBlob != null
                ? (selectedBlob.startTime + selectedBlob.endTime) / 2
                : editViewport.start + editViewport.window / 2;
        editViewport.zoom(factor, anchor);
        invalidate();
    }

    public void fitEdit() {
        if (editViewport == null) return;
        editViewport.fitAll();
        invalidate();
    }

    /** Centre the window on a blob (prev/next navigation). */
    public void revealBlob(PitchEdit.Blob blob) {
        if (editViewport == null || blob == null) return;
        double mid = (blob.startTime + blob.endTime) / 2;
        if (mid < editViewport.start || mid > editViewport.end()) {
            editViewport.start = mid - editViewport.window / 2;
            editViewport.clamp();
        }
        invalidate();
    }

    public double editWindowSeconds() {
        return editViewport == null ? 0 : editViewport.window;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float density = getResources().getDisplayMetrics().density;
        rect.set(0, 0, w, h);
        if (mini) {
            drawMini(canvas, w, h, density);
            return;
        }
        // LCD unit: thick bezel, screws, silk print, REC LED.
        boolean editing = mode == Mode.EDIT;
        RectF lcd = Material.drawLcdBezel(canvas, rect, theme, density,
                recLed,
                editing ? "ピッチ編集" : "波形   48kHz",
                editing ? MusicTheory.NOTE_NAMES[editKeyRoot] + " "
                        + editScale.label : null);
        if (recLed) {
            drawTuner(canvas, lcd, density);
            Material.drawGlassOverlay(canvas, lcd, density);
            return;
        }
        if (mode == Mode.EDIT) {
            drawPitchEditor(canvas, lcd, density);
            Material.drawGlassOverlay(canvas, lcd, density);
            return;
        }
        barPaint.setStyle(Paint.Style.FILL);
        barPaint.setShader(null);

        float padX = lcd.left + dp(10);
        float innerW = lcd.width() - dp(20);
        float midY = lcd.centerY();
        float maxBarH = lcd.height() * 0.80f;

        // Position grid inside the screen.
        barPaint.setColor(Color.argb(70, 0, 0, 0));
        canvas.drawRect(padX, midY - dp(1), padX + innerW, midY, barPaint);
        barPaint.setColor(Color.argb(44, 255, 255, 255));
        canvas.drawRect(padX, midY, padX + innerW, midY + dp(1), barPaint);
        for (int q = 1; q < 4; q++) {
            float x = padX + innerW * q / 4f;
            canvas.drawRect(x - dp(0.5f), lcd.top + dp(8), x + dp(0.5f),
                    lcd.bottom - dp(8), barPaint);
        }

        if (!live && peaks.length > 0) {
            float x0 = padX + innerW * trimStart;
            float x1 = padX + innerW * trimEnd;
            rect.set(x0, lcd.top + dp(5), x1, lcd.bottom - dp(5));
            canvas.drawRect(rect, shadePaint);
        }

        if (peaks.length == 0) {
            barPaint.setColor(Color.argb(120, 255, 255, 255));
            float dotR = dp(1.5f);
            int dots = 24;
            for (int i = 0; i < dots; i++) {
                float x = padX + innerW * (i + 0.5f) / dots;
                canvas.drawCircle(x, midY, dotR, barPaint);
            }
            Material.drawGlassOverlay(canvas, lcd, density);
            return;
        }

        barPaint.setAlpha(255);
        ensureBarShaders(lcd.height(), midY, maxBarH);
        int n = peaks.length;
        float slot = innerW / n;
        float barW = Math.max(dp(2), slot * 0.62f);
        for (int i = 0; i < n; i++) {
            float frac = (i + 0.5f) / n;
            boolean played = playFraction >= 0 && frac <= playFraction;
            boolean inTrim = live || (frac >= trimStart && frac <= trimEnd);
            if (played || live) {
                barPaint.setShader(playedShader);
            } else if (inTrim) {
                barPaint.setShader(unplayedShader);
            } else {
                barPaint.setShader(dimShader);
            }
            float barH = Math.max(dp(3), peaks[i] * maxBarH);
            float x = padX + slot * i + (slot - barW) / 2f;
            rect.set(x, midY - barH / 2f, x + barW, midY + barH / 2f);
            canvas.drawRect(rect, barPaint);
        }
        barPaint.setShader(null);

        if (playFraction >= 0) {
            float x = padX + innerW * Math.max(0f, Math.min(1f, playFraction));
            headPaint.setColor(Color.argb(30, 255, 255, 255));
            headPaint.setStrokeWidth(dp(5));
            canvas.drawLine(x, lcd.top + dp(6), x, lcd.bottom - dp(6),
                    headPaint);
            headPaint.setColor(Color.argb(225, 255, 255, 255));
            headPaint.setStrokeWidth(dp(1.5f));
            canvas.drawLine(x, lcd.top + dp(6), x, lcd.bottom - dp(6),
                    headPaint);
            barPaint.setColor(Color.WHITE);
            canvas.drawRect(x - dp(3), lcd.top + dp(2), x + dp(3),
                    lcd.top + dp(8), barPaint);
        }
        if (mode == Mode.TRIM) drawTrimHandles(canvas, lcd, density);
        Material.drawGlassOverlay(canvas, lcd, density);
    }

    /** Trim handles: fat grip bars with chevrons, dim outside. */
    private void drawTrimHandles(Canvas canvas, RectF lcd, float density) {
        float padX = lcd.left + dp(10);
        float innerW = lcd.width() - dp(20);
        float x0 = padX + innerW * trimStart;
        float x1 = padX + innerW * trimEnd;
        barPaint.setShader(null);
        barPaint.setColor(Color.argb(150, 0, 0, 0));
        canvas.drawRect(lcd.left, lcd.top, x0, lcd.bottom, barPaint);
        canvas.drawRect(x1, lcd.top, lcd.right, lcd.bottom, barPaint);
        float[] xs = {x0, x1};
        for (int k = 0; k < 2; k++) {
            float x = xs[k];
            float dir = k == 0 ? 1f : -1f;
            // 22dp grip bar, accent edge on the kept side.
            barPaint.setColor(Color.rgb(240, 240, 244));
            canvas.drawRect(x - dp(11), lcd.top + dp(6), x + dp(11),
                    lcd.bottom - dp(6), barPaint);
            barPaint.setColor(theme.panelAccent);
            canvas.drawRect(x + dir * dp(8), lcd.top + dp(6),
                    x + dir * dp(11), lcd.bottom - dp(6), barPaint);
            // Grip ridges.
            barPaint.setColor(Color.argb(130, 0, 0, 0));
            float cy = lcd.centerY();
            for (int i = -3; i <= 3; i++) {
                if (i == 0) continue;
                canvas.drawRect(x - dp(6), cy + i * dp(8) - dp(1),
                        x + dp(6), cy + i * dp(8) + dp(1), barPaint);
            }
            // Chevron pointing into the kept range.
            android.graphics.Path chevron = new android.graphics.Path();
            chevron.moveTo(x - dir * dp(4), cy - dp(7));
            chevron.lineTo(x + dir * dp(4), cy);
            chevron.lineTo(x - dir * dp(4), cy + dp(7));
            chevron.close();
            barPaint.setColor(Color.argb(190, 0, 0, 0));
            canvas.drawPath(chevron, barPaint);
        }
    }

    private int editMidiMin() {
        int[] mm = editMidiRange();
        return mm[0];
    }

    private int editMidiMax() {
        int[] mm = editMidiRange();
        return mm[1];
    }

    /** Sung range padded by 1, at least an octave, centred. */
    private int[] editMidiRange() {
        int min = 127;
        int max = 0;
        if (editBlobs != null) {
            for (PitchEdit.Blob b : editBlobs) {
                min = Math.min(min, Math.min(b.targetMidi,
                        (int) Math.floor(b.rawMidi)));
                max = Math.max(max, Math.max(b.targetMidi,
                        (int) Math.ceil(b.rawMidi)));
            }
        }
        if (min == 127) return new int[]{55, 79};
        min -= 1;
        max += 1;
        while (max - min < 12) { min--; max++; }
        return new int[]{min, max};
    }

    /**
     * Pitch editor: zoomable time window, scale grid, raw contour,
     * finger-sized note blobs. Selected note is outlined white with
     * its raw contour bright; dragging shows a floating readout above
     * the finger so the note is never hidden by the thumb.
     */
    private void drawPitchEditor(Canvas canvas, RectF lcd, float density) {
        barPaint.setShader(null);
        barPaint.setStyle(Paint.Style.FILL);
        float padX = lcd.left + dp(30);
        float innerW = lcd.width() - dp(40);
        float rulerH = dp(16);
        float top = lcd.top + rulerH + dp(4);
        float innerH = lcd.height() - rulerH - dp(18);
        int midiMin = editMidiMin();
        int midiMax = editMidiMax();
        int range = Math.max(12, midiMax - midiMin);
        float rowH = innerH / range;
        if (editViewport == null && editDuration > 0) {
            editViewport = new EditGeometry.Viewport(editDuration);
        }
        EditGeometry.Viewport vp = editViewport;

        // Time ruler: tick each second, label by zoom level.
        if (vp != null) {
            barPaint.setTextSize(dp(9));
            barPaint.setTypeface(android.graphics.Typeface.MONOSPACE);
            barPaint.setTextAlign(Paint.Align.CENTER);
            int labelEvery = vp.window <= 6 ? 1 : vp.window <= 15 ? 2 : 5;
            for (int sec = (int) Math.ceil(vp.start);
                    sec <= vp.end(); sec++) {
                float x = (float) vp.timeToX(sec, padX, innerW);
                barPaint.setColor(Color.argb(90, 255, 255, 255));
                canvas.drawRect(x, lcd.top + rulerH - dp(5), x + 1,
                        lcd.top + rulerH, barPaint);
                if (sec % labelEvery == 0) {
                    double playSec = playFraction >= 0
                            ? playFraction * editDuration : -99;
                    float playX = (float) vp.timeToX(playSec, padX, innerW);
                    if (Math.abs(x - playX) < dp(34)) continue;
                    barPaint.setColor(Color.argb(170, 255, 255, 255));
                    canvas.drawText(sec + "s", x, lcd.top + dp(10), barPaint);
                }
            }
        }

        // Semitone grid; scale rows brighter, C and selected labelled.
        barPaint.setTextSize(dp(9));
        barPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        for (int m = midiMin; m <= midiMax; m++) {
            float y = top + innerH - (m - midiMin + 0.5f) * rowH;
            boolean inScale = MusicTheory.isInScale(m, editKeyRoot, editScale);
            boolean selRow = selectedBlob != null
                    && selectedBlob.targetMidi == m;
            barPaint.setColor(Color.argb(
                    selRow ? 70 : inScale ? 40 : 14, 255, 255, 255));
            canvas.drawRect(padX, y - rowH / 2f, padX + innerW,
                    y - rowH / 2f + Math.max(1f, density * 0.6f), barPaint);
            if (m % 12 == 0 || selRow) {
                barPaint.setColor(Color.argb(selRow ? 255 : 170,
                        255, 255, 255));
                barPaint.setTextAlign(Paint.Align.RIGHT);
                canvas.drawText(MusicTheory.midiToName(m), padX - dp(4),
                        y + dp(3), barPaint);
            }
        }
        if (editDuration <= 0 || vp == null) {
            barPaint.setColor(Color.argb(170, 255, 255, 255));
            barPaint.setTextSize(dp(13));
            barPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("解析すると音符が表示されます", lcd.centerX(),
                    lcd.centerY(), barPaint);
            return;
        }
        canvas.save();
        canvas.clipRect(padX, top - dp(6), padX + innerW, top + innerH + dp(6));
        // Raw pitch contour: faint everywhere, bright on the selection.
        if (editFrames != null) {
            for (PitchEdit.Frame f : editFrames) {
                if (!f.voiced || f.midi <= 0) continue;
                if (f.time < vp.start || f.time > vp.end()) continue;
                boolean inSel = selectedBlob != null
                        && f.time >= selectedBlob.startTime
                        && f.time <= selectedBlob.endTime;
                barPaint.setColor(Color.argb(inSel ? 235 : 70,
                        255, 255, 255));
                float x = (float) vp.timeToX(f.time, padX, innerW);
                float y = top + innerH
                        - (float) ((f.midi - midiMin) / range) * innerH;
                canvas.drawCircle(x, y,
                        inSel ? dp(1.8f) : Math.max(1f, density * 0.7f),
                        barPaint);
            }
        }
        // Blobs at target pitch, finger-sized.
        if (editBlobs != null) {
            for (PitchEdit.Blob b : editBlobs) {
                if (b.endTime < vp.start || b.startTime > vp.end()) continue;
                float x0 = (float) vp.timeToX(b.startTime, padX, innerW);
                float x1 = (float) vp.timeToX(b.endTime, padX, innerW);
                float y = top + innerH
                        - (b.targetMidi - midiMin + 0.5f) * rowH;
                boolean selected = b == selectedBlob;
                boolean dragging = b == dragBlob;
                float h = Math.max(dp(18), rowH * 0.85f);
                rect.set(x0, y - h / 2f, Math.max(x1, x0 + dp(10)),
                        y + h / 2f);
                if (b.muted) {
                    barPaint.setColor(Color.argb(90, 200, 200, 200));
                } else {
                    barPaint.setColor(dragging
                            ? Color.WHITE : theme.panelAccent);
                }
                canvas.drawRoundRect(rect, dp(4), dp(4), barPaint);
                if (b.muted) {
                    barPaint.setColor(Color.argb(200, 255, 92, 76));
                    barPaint.setStrokeWidth(dp(2));
                    canvas.drawLine(rect.left, rect.bottom,
                            rect.right, rect.top, barPaint);
                    barPaint.setStyle(Paint.Style.FILL);
                }
                if (selected) {
                    barPaint.setStyle(Paint.Style.STROKE);
                    barPaint.setStrokeWidth(dp(2.5f));
                    barPaint.setColor(Color.WHITE);
                    RectF ring = new RectF(rect);
                    ring.inset(-dp(3), -dp(3));
                    canvas.drawRoundRect(ring, dp(6), dp(6), barPaint);
                    barPaint.setStyle(Paint.Style.FILL);
                }
                // Raw centre tick: where the voice actually was.
                float rawY = top + innerH
                        - (float) ((b.rawMidi - midiMin) / range) * innerH;
                barPaint.setColor(Color.argb(220, 255, 255, 255));
                float tickW = Math.min(dp(14), Math.max(dp(6), x1 - x0));
                canvas.drawRect((x0 + x1) / 2f - tickW / 2f, rawY - dp(1),
                        (x0 + x1) / 2f + tickW / 2f, rawY + dp(1), barPaint);
            }
        }
        canvas.restore();

        // Playhead inside the window.
        if (playFraction >= 0) {
            double playSec = playFraction * editDuration;
            if (playSec >= vp.start && playSec <= vp.end()) {
                float x = (float) vp.timeToX(playSec, padX, innerW);
                headPaint.setColor(Color.argb(30, 255, 255, 255));
                headPaint.setStrokeWidth(dp(5));
                canvas.drawLine(x, top, x, top + innerH, headPaint);
                headPaint.setColor(Color.WHITE);
                headPaint.setStrokeWidth(dp(2));
                canvas.drawLine(x, top, x, top + innerH, headPaint);
            }
        }
        // Playhead time, so position is readable without the time row.
        if (playFraction >= 0) {
            double playSec = playFraction * editDuration;
            if (playSec >= vp.start && playSec <= vp.end()) {
                float x = (float) vp.timeToX(playSec, padX, innerW);
                barPaint.setTextSize(dp(10));
                barPaint.setTypeface(
                        android.graphics.Typeface.MONOSPACE);
                barPaint.setTextAlign(Paint.Align.CENTER);
                barPaint.setColor(Color.WHITE);
                int m = (int) (playSec / 60);
                int sec = (int) Math.round(playSec - m * 60);
                canvas.drawText(m + ":" + String.format("%02d", sec),
                        Math.max(padX + dp(16),
                                Math.min(padX + innerW - dp(16), x)),
                        lcd.top + dp(10), barPaint);
            }
        }
        if (vp.isZoomed()) {
            barPaint.setTextSize(dp(9));
            barPaint.setTypeface(android.graphics.Typeface.DEFAULT);
            barPaint.setTextAlign(Paint.Align.CENTER);
            barPaint.setColor(Color.argb(120, 255, 255, 255));
            canvas.drawText("◀ ドラッグで移動 ▶", padX + innerW / 2f,
                    lcd.bottom - dp(16), barPaint);
        }
        // Window position indicator when zoomed (draggable).
        if (vp.isZoomed()) {
            float trackY = lcd.bottom - dp(11);
            barPaint.setColor(Color.argb(60, 255, 255, 255));
            canvas.drawRect(padX, trackY, padX + innerW, trackY + dp(6),
                    barPaint);
            float tx0 = padX + innerW * (float) (vp.start / vp.duration);
            float tx1 = padX + innerW * (float) (vp.end() / vp.duration);
            barPaint.setColor(theme.panelAccent);
            canvas.drawRect(tx0, trackY, Math.max(tx1, tx0 + dp(16)),
                    trackY + dp(6), barPaint);
            barPaint.setColor(Color.argb(200, 0, 0, 0));
            float gripX = (tx0 + Math.max(tx1, tx0 + dp(16))) / 2f;
            for (int i = -1; i <= 1; i++) {
                canvas.drawRect(gripX + i * dp(5) - dp(1), trackY + dp(1),
                        gripX + i * dp(5) + dp(1), trackY + dp(5),
                        barPaint);
            }
        }
        // Floating readout while dragging, above the finger.
        if (dragBlob != null && dragMoved) {
            int cents = (int) Math.round(
                    (dragBlob.rawMidi - dragBlob.targetPitch()) * 100);
            String label = MusicTheory.midiToName(dragBlob.targetMidi)
                    + (cents == 0 ? " ±0¢"
                            : String.format(" %+d¢", cents));
            barPaint.setTextSize(dp(15));
            barPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            float tw = barPaint.measureText(label) + dp(20);
            float lx = Math.max(padX, Math.min(padX + innerW - tw,
                    dragCurX - tw / 2f));
            float ly = Math.max(lcd.top + dp(2), dragCurY - dp(64));
            rect.set(lx, ly, lx + tw, ly + dp(30));
            barPaint.setColor(Color.WHITE);
            canvas.drawRoundRect(rect, dp(6), dp(6), barPaint);
            barPaint.setColor(Color.rgb(20, 20, 20));
            barPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(label, lx + tw / 2f, ly + dp(21), barPaint);
        }
    }

    private void drawMini(Canvas canvas, float w, float h, float density) {
        rect.set(0, 0, w, h);
        barPaint.setStyle(Paint.Style.FILL);
        barPaint.setShader(null);
        barPaint.setColor(theme.panel);
        canvas.drawRoundRect(rect, density * 3, density * 3, barPaint);
        Material.drawGrain(canvas, rect, density * 3, 60);
        float padX = density * 5;
        float innerW = w - padX * 2;
        float midY = h / 2f;
        float maxBarH = h * 0.84f;
        barPaint.setColor(Color.argb(50, 255, 255, 255));
        canvas.drawRect(padX, midY, padX + innerW, midY + 1, barPaint);
        if (peaks.length == 0) return;
        // Thin separated bars over the RMS envelope: a steady take
        // must read as notes and gaps, never as one solid band.
        barPaint.setAlpha(255);
        ensureBarShaders(h, midY, maxBarH);
        int n = peaks.length;
        float slot = innerW / n;
        float barW = Math.max(density * 0.7f, slot * 0.62f);
        for (int i = 0; i < n; i++) {
            float frac = (i + 0.5f) / n;
            boolean played = playFraction >= 0 && frac <= playFraction;
            barPaint.setShader(played ? playedShader : unplayedShader);
            float barH = Math.max(density * 1.5f,
                    Math.min(maxBarH, peaks[i] * maxBarH * 1.7f));
            float x = padX + slot * i + (slot - barW) / 2f;
            rect.set(x, midY - barH / 2f, x + barW, midY + barH / 2f);
            canvas.drawRect(rect, barPaint);
        }
        barPaint.setShader(null);
    }

    /** Recording LCD: big note, cents scale, segment level at bottom. */
    private void drawTuner(Canvas canvas, RectF lcd, float density) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float cx = lcd.centerX();
        // Note name, large.
        paint.setTypeface(android.graphics.Typeface.create(
                android.graphics.Typeface.MONOSPACE,
                android.graphics.Typeface.BOLD));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(Math.min(lcd.height() * 0.42f, density * 64));
        boolean inTune = tunerVoiced && Math.abs(tunerCents) <= 10;
        paint.setColor(inTune ? theme.panelAccent : Color.WHITE);
        canvas.drawText(tunerVoiced ? tunerNote : "--", cx,
                lcd.top + lcd.height() * 0.46f, paint);
        // Cents scale -50..+50 with needle.
        float scaleY = lcd.top + lcd.height() * 0.66f;
        float x0 = lcd.left + density * 28;
        float x1 = lcd.right - density * 28;
        paint.setColor(Color.argb(90, 255, 255, 255));
        canvas.drawRect(x0, scaleY - density, x1, scaleY + density, paint);
        paint.setTextSize(density * 10);
        paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        for (int c = -50; c <= 50; c += 10) {
            float x = x0 + (x1 - x0) * (c + 50) / 100f;
            float len = density * (c == 0 ? 11 : 6);
            paint.setColor(c == 0 ? Color.WHITE
                    : Color.argb(140, 255, 255, 255));
            canvas.drawRect(x - density * 0.7f, scaleY - len,
                    x + density * 0.7f, scaleY + len, paint);
        }
        paint.setColor(Color.argb(170, 255, 255, 255));
        paint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("-50", x0 - density * 4, scaleY + density * 22, paint);
        paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("0", cx, scaleY + density * 22, paint);
        paint.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText("+50", x1 + density * 4, scaleY + density * 22, paint);
        if (tunerVoiced) {
            float nx = x0 + (x1 - x0)
                    * (float) ((Math.max(-50, Math.min(50, tunerCents)) + 50)
                    / 100.0);
            paint.setColor(inTune ? theme.panelAccent
                    : Color.rgb(255, 176, 32));
            canvas.drawRect(nx - density * 1.6f, scaleY - density * 16,
                    nx + density * 1.6f, scaleY + density * 16, paint);
        }
        // Segment level meter along the LCD bottom.
        int segments = 28;
        float gap = density * 1.6f;
        float segW = (lcd.width() - density * 32 - gap * (segments + 1))
                / segments;
        float top = lcd.bottom - density * 16;
        float bottom = lcd.bottom - density * 7;
        int lit = Math.round(Math.min(1f, inputLevel * 1.6f) * segments);
        for (int i = 0; i < segments; i++) {
            float frac = i / (float) segments;
            int color = frac > 0.88f ? Color.rgb(255, 64, 48)
                    : frac > 0.72f ? Color.rgb(255, 176, 32)
                    : Color.rgb(74, 222, 128);
            paint.setColor(i < lit ? color
                    : Color.argb(36, 255, 255, 255));
            float x = lcd.left + density * 16 + gap + i * (segW + gap);
            canvas.drawRect(x, top, x + segW, bottom, paint);
        }
    }

    /** Vertical light falloff for bars, cached by panel height. */
    private void ensureBarShaders(float h, float midY, float maxBarH) {
        if (barShaderHeight == h && playedShader != null) return;
        barShaderHeight = h;
        float top = midY - maxBarH / 2f;
        float bottom = midY + maxBarH / 2f;
        int accent = theme.panelAccent;
        playedShader = new LinearGradient(0, top, 0, bottom,
                Material.shift(accent, 0.045f),
                Material.shift(accent, -0.035f), Shader.TileMode.CLAMP);
        unplayedShader = new LinearGradient(0, top, 0, bottom,
                Color.argb(205, 255, 255, 255),
                Color.argb(110, 255, 255, 255), Shader.TileMode.CLAMP);
        dimShader = new LinearGradient(0, top, 0, bottom,
                Color.argb(66, 255, 255, 255),
                Color.argb(34, 255, 255, 255), Shader.TileMode.CLAMP);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (mini || live) return super.onTouchEvent(event);
        int action = event.getActionMasked();
        RectF lcd = lcdBounds();
        if (mode == Mode.TRIM) {
            float padX = lcd.left + dp(10);
            float innerW = lcd.width() - dp(20);
            float fraction = Math.max(0f, Math.min(1f,
                    (event.getX() - padX) / innerW));
            if (action == MotionEvent.ACTION_DOWN) {
                float x0 = padX + innerW * trimStart;
                float x1 = padX + innerW * trimEnd;
                if (Math.abs(event.getX() - x0) <= dp(32)) dragHandle = 1;
                else if (Math.abs(event.getX() - x1) <= dp(32)) dragHandle = 2;
                else {
                    dragHandle = 0;
                    if (seekListener != null) seekListener.onSeek(fraction);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE && dragHandle != 0) {
                float minGap = 0.005f;
                if (dragHandle == 1) {
                    trimStart = Math.max(0f, Math.min(fraction, trimEnd - minGap));
                } else {
                    trimEnd = Math.min(1f, Math.max(fraction, trimStart + minGap));
                }
                invalidate();
                if (trimListener != null) {
                    trimListener.onTrim(trimStart, trimEnd, false);
                }
                return true;
            }
            if ((action == MotionEvent.ACTION_UP
                    || action == MotionEvent.ACTION_CANCEL) && dragHandle != 0) {
                dragHandle = 0;
                if (trimListener != null) {
                    trimListener.onTrim(trimStart, trimEnd, true);
                }
                return true;
            }
            return true;
        }
        if (mode == Mode.EDIT) {
            if (editBlobs == null || editDuration <= 0) {
                return super.onTouchEvent(event);
            }
            if (editViewport == null) {
                editViewport = new EditGeometry.Viewport(editDuration);
            }
            scaleDetector.onTouchEvent(event);
            float padX = lcd.left + dp(30);
            float innerW = lcd.width() - dp(40);
            float rulerH = dp(16);
            float top = lcd.top + rulerH + dp(4);
            float innerH = lcd.height() - rulerH - dp(18);
            int midiMin = editMidiMin();
            int midiMax = editMidiMax();
            int range = Math.max(12, midiMax - midiMin);
            float rowH = innerH / range;
            if (event.getPointerCount() > 1) {
                // Pinch zoom owns the gesture; cancel drag/pan.
                dragBlob = null;
                panning = false;
                invalidate();
                return true;
            }
            if (action == MotionEvent.ACTION_DOWN) {
                dragCurX = dragStartX = event.getX();
                dragCurY = dragStartY = event.getY();
                dragMoved = false;
                if (editViewport.isZoomed()
                        && event.getY() > lcd.bottom - dp(30)) {
                    // Window indicator: drag the thumb to pan.
                    panning = true;
                    dragBlob = null;
                    double frac = (event.getX() - padX) / innerW;
                    editViewport.start = frac * editViewport.duration
                            - editViewport.window / 2;
                    editViewport.clamp();
                    panStartX = event.getX();
                    panStartWindowStart = editViewport.start;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    invalidate();
                    return true;
                }
                PitchEdit.Blob hit = EditGeometry.hitBlob(editBlobs,
                        editViewport, event.getX(), event.getY(),
                        padX, innerW, top, innerH, midiMin, midiMax,
                        dp(48));
                dragBlob = hit;
                if (hit != null) {
                    dragStartMidi = hit.targetMidi;
                    selectedBlob = hit;
                    getParent().requestDisallowInterceptTouchEvent(true);
                } else {
                    panning = true;
                    panStartX = event.getX();
                    panStartWindowStart = editViewport.start;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                invalidate();
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                dragCurX = event.getX();
                dragCurY = event.getY();
                if (Math.abs(event.getX() - dragStartX) > dp(8)
                        || Math.abs(event.getY() - dragStartY) > dp(8)) {
                    dragMoved = true;
                }
                if (dragBlob != null) {
                    int delta = EditGeometry.dragSemitones(
                            dragStartY, event.getY(), rowH);
                    int next = Math.max(midiMin, Math.min(midiMax,
                            dragStartMidi + delta));
                    if (next != dragBlob.targetMidi) {
                        dragBlob.targetMidi = next;
                    }
                    invalidate();
                    return true;
                }
                if (panning) {
                    double deltaSec = (panStartX - event.getX())
                            / innerW * editViewport.window;
                    editViewport.start = panStartWindowStart + deltaSec;
                    editViewport.clamp();
                    invalidate();
                    return true;
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP
                    || action == MotionEvent.ACTION_CANCEL) {
                boolean wasDrag = dragBlob != null;
                boolean wasPan = panning;
                PitchEdit.Blob edited = dragBlob;
                dragBlob = null;
                panning = false;
                invalidate();
                if (action == MotionEvent.ACTION_CANCEL) return true;
                if (wasDrag && edited != null) {
                    if (dragMoved && edited.targetMidi != dragStartMidi) {
                        if (blobListener != null) {
                            blobListener.onBlobEdited(edited, dragStartMidi);
                        }
                    } else if (!dragMoved) {
                        // Tap = select + audition.
                        if (blobListener != null) {
                            blobListener.onBlobSelected(edited);
                        }
                    }
                } else if (wasPan && !dragMoved && seekListener != null) {
                    double time = editViewport.xToTime(
                            event.getX(), padX, innerW);
                    seekListener.onSeek(Math.max(0f, Math.min(1f,
                            (float) (time / editDuration))));
                }
                return true;
            }
            return true;
        }
        if (seekListener == null || peaks.length == 0) {
            return super.onTouchEvent(event);
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            float padX = lcd.left + dp(10);
            float innerW = lcd.width() - dp(20);
            float fraction = (event.getX() - padX) / innerW;
            fraction = Math.max(0f, Math.min(1f, fraction));
            seekListener.onSeek(fraction);
            return true;
        }
        return super.onTouchEvent(event);
    }
}
