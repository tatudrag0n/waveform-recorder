package com.mct.waverec;

import java.util.List;

/**
 * Pure geometry for the pitch editor viewport: time window (pan/zoom),
 * time-to-pixel mapping, blob hit testing with finger-sized targets,
 * and relative drag snapping. No Android types, unit-tested on JVM.
 */
public final class EditGeometry {

    private EditGeometry() {}

    /** Visible time window of the editor. */
    public static final class Viewport {
        public double duration;   // whole track, seconds
        public double start;      // window start, seconds
        public double window;     // window length, seconds

        public Viewport(double duration) {
            this.duration = Math.max(0.1, duration);
            // Default: show about 8 s so notes are finger-sized;
            // short takes fit whole.
            this.window = Math.min(this.duration, 8.0);
            this.start = 0;
        }

        public double end() { return start + window; }

        public void clamp() {
            window = Math.max(1.5, Math.min(duration, window));
            start = Math.max(0, Math.min(duration - window, start));
        }

        public void fitAll() {
            window = duration;
            start = 0;
            clamp();
        }

        /** Zoom by factor (>1 zooms in) keeping anchorTime in place. */
        public void zoom(double factor, double anchorTime) {
            if (factor <= 0) return;
            double frac = window <= 0 ? 0.5
                    : (anchorTime - start) / window;
            frac = Math.max(0, Math.min(1, frac));
            window = Math.max(1.5, Math.min(duration, window / factor));
            start = anchorTime - frac * window;
            clamp();
        }

        public void panBy(double deltaSec) {
            start += deltaSec;
            clamp();
        }

        /** Keep playhead visible at 38% when following playback. */
        public void follow(double playheadSec) {
            if (playheadSec < start || playheadSec > start + window * 0.92) {
                start = playheadSec - window * 0.38;
                clamp();
            }
        }

        public double timeToX(double time, double left, double width) {
            return left + (time - start) / window * width;
        }

        public double xToTime(double x, double left, double width) {
            if (width <= 0) return start;
            return start + (x - left) / width * window;
        }

        public boolean isZoomed() {
            return window < duration - 0.01;
        }
    }

    /**
     * Nearest blob to a touch point, with finger-sized hit area:
     * horizontal tolerance expands short notes to minTouchPx, vertical
     * tolerance is at least minTouchPx/2 around the blob row.
     * Returns null when nothing is close enough.
     */
    public static PitchEdit.Blob hitBlob(List<PitchEdit.Blob> blobs,
                                         Viewport vp,
                                         double touchX, double touchY,
                                         double left, double width,
                                         double top, double height,
                                         int midiMin, int midiMax,
                                         double minTouchPx) {
        if (blobs == null || blobs.isEmpty()) return null;
        int range = Math.max(1, midiMax - midiMin);
        double rowH = height / range;
        PitchEdit.Blob best = null;
        double bestScore = Double.MAX_VALUE;
        for (PitchEdit.Blob b : blobs) {
            double x0 = vp.timeToX(b.startTime, left, width);
            double x1 = vp.timeToX(b.endTime, left, width);
            double cx = (x0 + x1) / 2;
            double halfW = Math.max((x1 - x0) / 2, minTouchPx / 2);
            double dx = Math.max(0, Math.abs(touchX - cx) - halfW);
            double y = top + height
                    - (b.targetMidi - midiMin + 0.5) * rowH;
            double halfH = Math.max(rowH / 2, minTouchPx / 2);
            double dy = Math.max(0, Math.abs(touchY - y) - halfH);
            if (dx > minTouchPx * 0.6 || dy > minTouchPx * 0.6) continue;
            double score = dx * dx + dy * dy
                    + Math.abs(touchX - cx) * 0.01
                    + Math.abs(touchY - y) * 0.01;
            if (score < bestScore) {
                bestScore = score;
                best = b;
            }
        }
        return best;
    }

    /** Semitone delta for a relative vertical drag, snapped to rows. */
    public static int dragSemitones(double startY, double currentY,
                                    double rowHeightPx) {
        if (rowHeightPx <= 0) return 0;
        return (int) Math.round((startY - currentY) / rowHeightPx);
    }

    /** Index of the blob nearest to a time (for prev/next navigation). */
    public static int nearestIndex(List<PitchEdit.Blob> blobs, double time) {
        if (blobs == null || blobs.isEmpty()) return -1;
        int best = 0;
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < blobs.size(); i++) {
            PitchEdit.Blob b = blobs.get(i);
            double d = time < b.startTime ? b.startTime - time
                    : time > b.endTime ? time - b.endTime : 0;
            if (d < bestDist) {
                bestDist = d;
                best = i;
            }
        }
        return best;
    }
}
