package com.mct.waverec;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.util.ArrayList;
import java.util.List;

/**
 * 歌ってみた動画の1フレーム描画（6スタイル共通）。
 * プレビュー・サムネイル・書き出しが同じ絵を使う。
 * 立ち絵の動きは歌唱音量包絡だけから作る（UtaiteFlow.motionAt）。
 */
public final class VideoScene {

    private VideoScene() {}

    public static final class Scene {
        public String styleId = UtaiteFlow.STYLE_CHARACTER;
        public String title = "";
        public Themes.Theme theme = Themes.DEFAULT;
        public boolean bgEffect;
        public Bitmap bgImage;
        public Bitmap character;
        /** 口差分（閉→開）。全身差分でも口パーツでもよい。 */
        public final List<Bitmap> mouthVariants = new ArrayList<>();
        public String characterMask = "none";
        public String characterPosition = "center";
        public double characterScale = 1.0;
        public boolean characterShadow = true;
        public boolean characterOutline;
        public boolean lipSyncOn = true;
        public boolean swayOn = true;
        public List<UtaiteFlow.LyricLine> lyrics = new ArrayList<>();
        /** 歌唱音量包絡（30fps）と歌唱トラックの開始ずれ秒。 */
        public float[] envelope = new float[0];
        public double vocalOffsetSec;
        public List<VideoExporter.Lane> lanes;
        /** 全尺の波形ピーク（0..1）。 */
        public float[] peaks = new float[0];
    }

    /** プレビュー/サムネイル用に1枚描いて返す。 */
    public static Bitmap render(Scene scene, int width, int height,
                                double timeSec, double durationSec,
                                boolean thumbnail) {
        Bitmap bmp = Bitmap.createBitmap(Math.max(2, width),
                Math.max(2, height), Bitmap.Config.ARGB_8888);
        draw(bmp, scene, timeSec, durationSec, thumbnail);
        return bmp;
    }

    public static void draw(Bitmap bitmap, Scene scene, double timeSec,
                            double durationSec, boolean thumbnail) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        String style = UtaiteFlow.normalizeStyle(scene.styleId);
        double progress = durationSec > 0
                ? Math.max(0, Math.min(1, timeSec / durationSec)) : 0;
        if (thumbnail) progress = Math.max(progress, 0.35);

        switch (style) {
            case UtaiteFlow.STYLE_TRACKS:
                if (scene.lanes != null && !scene.lanes.isEmpty()) {
                    VideoExporter.drawTracksFrame(bitmap, scene.lanes,
                            timeSec, timeSec, durationSec, scene.title,
                            width, height, scene.theme);
                    if (!thumbnail) {
                        drawSubtitle(new Canvas(bitmap), scene,
                                width, height, timeSec, false);
                    }
                    return;
                }
                // レーンが無ければ波形へ落とす。
            case UtaiteFlow.STYLE_WAVEFORM:
                VideoExporter.drawFrame(bitmap, scene.peaks,
                        (float) progress, scene.title, timeSec, durationSec,
                        width, height, scene.theme, scene.bgEffect);
                if (!thumbnail) {
                    drawSubtitle(new Canvas(bitmap), scene,
                            width, height, timeSec, false);
                }
                return;
            default:
                break;
        }

        Canvas canvas = new Canvas(bitmap);
        drawGround(canvas, scene, width, height);
        float u = Math.min(width, height) / 1080f;
        boolean portrait = height > width * 1.2f;
        boolean landscape = width > height * 1.2f;

        switch (style) {
            case UtaiteFlow.STYLE_CHARACTER: {
                drawTitle(canvas, scene, width, height,
                        portrait ? 0.075f : 0.11f, thumbnail ? 92f : 72f);
                if (scene.character != null) {
                    drawCharacter(canvas, scene, width, height, timeSec,
                            portrait ? 0.80f : 0.86f);
                } else {
                    drawWaveBars(canvas, scene, width, height,
                            height * 0.46f, height * 0.22f, progress);
                }
                if (!thumbnail) {
                    drawSubtitle(canvas, scene, width, height, timeSec, false);
                }
                drawProgress(canvas, scene, width, height, progress);
                break;
            }
            case UtaiteFlow.STYLE_KARAOKE: {
                drawTitle(canvas, scene, width, height,
                        portrait ? 0.07f : 0.10f, thumbnail ? 84f : 64f);
                if (scene.character != null) {
                    drawCharacter(canvas, scene, width, height, timeSec,
                            portrait ? 0.66f : 0.72f);
                } else {
                    drawWaveBars(canvas, scene, width, height,
                            height * 0.38f, height * 0.16f, progress);
                }
                if (!thumbnail) {
                    drawSubtitle(canvas, scene, width, height, timeSec, true);
                }
                drawProgress(canvas, scene, width, height, progress);
                break;
            }
            case UtaiteFlow.STYLE_LYRICS: {
                drawTitle(canvas, scene, width, height,
                        portrait ? 0.10f : 0.14f, thumbnail ? 96f : 76f);
                if (!thumbnail) {
                    drawCenterLyrics(canvas, scene, width, height, timeSec);
                } else if (scene.character != null) {
                    drawCharacter(canvas, scene, width, height, timeSec, 0.86f);
                }
                drawProgress(canvas, scene, width, height, progress);
                break;
            }
            case UtaiteFlow.STYLE_JACKET:
            default: {
                drawJacket(canvas, scene, width, height, timeSec,
                        progress, thumbnail, landscape);
                break;
            }
        }
        // フッター（サムネイルでは曲名を優先して省く）。
        if (!thumbnail) {
            Paint paint = textPaint(scene.theme.muted, 32f * u, false);
            canvas.drawText("utAIte WR-25", width / 2f, height * 0.975f, paint);
        }
    }

    // ------------------------------------------------------------- parts

    private static Paint textPaint(int color, float size, boolean bold) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        paint.setTextSize(size);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(bold
                ? Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                : Typeface.DEFAULT);
        return paint;
    }

    private static void drawGround(Canvas canvas, Scene scene,
                                   int width, int height) {
        Themes.Theme theme = scene.theme;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setDither(true);
        int top = theme.dark ? Material.shift(theme.bg, 0.045f) : theme.bg;
        int bottom = theme.dark ? theme.bg : Material.shift(theme.bg, -0.052f);
        paint.setShader(new LinearGradient(0, 0, 0, height,
                top, bottom, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, width, height, paint);
        paint.setShader(null);
        if (scene.bgImage != null) {
            drawCover(canvas, scene.bgImage,
                    new RectF(0, 0, width, height), paint);
            // 文字と立ち絵が読めるよう少し落とす。
            paint.setColor(Color.argb(96, 10, 10, 14));
            canvas.drawRect(0, 0, width, height, paint);
        } else if (scene.bgEffect) {
            paint.setColor(theme.surface);
            float discR = Math.min(width, height) * 0.42f;
            canvas.drawCircle(width * 0.84f, height * 0.26f, discR, paint);
            paint.setColor(theme.pale);
            canvas.drawCircle(width * 0.12f, height * 0.80f,
                    discR * 0.45f, paint);
            paint.setColor(theme.accent);
            float u = Math.min(width, height) / 1080f;
            canvas.drawCircle(width * 0.5f, height * 0.045f, 9f * u, paint);
        }
    }

    private static void drawCover(Canvas canvas, Bitmap bmp, RectF dst,
                                  Paint paint) {
        float scale = Math.max(dst.width() / bmp.getWidth(),
                dst.height() / bmp.getHeight());
        float w = bmp.getWidth() * scale;
        float h = bmp.getHeight() * scale;
        RectF rect = new RectF(dst.centerX() - w / 2, dst.centerY() - h / 2,
                dst.centerX() + w / 2, dst.centerY() + h / 2);
        canvas.save();
        canvas.clipRect(dst);
        canvas.drawBitmap(bmp, null, rect, paint);
        canvas.restore();
    }

    /** 曲名。画像背景の上では白文字＋影で読めるようにする。 */
    private static void drawTitle(Canvas canvas, Scene scene, int width,
                                  int height, float baselineFrac,
                                  float sizeU) {
        String text = scene.title == null ? "" : scene.title.trim();
        if (text.isEmpty()) text = "歌ってみた";
        float u = Math.min(width, height) / 1080f;
        boolean onImage = scene.bgImage != null;
        Paint paint = textPaint(onImage ? Color.WHITE : scene.theme.text,
                sizeU * u, true);
        if (onImage) paint.setShadowLayer(10f * u, 0, 3f * u,
                Color.argb(180, 0, 0, 0));
        float size = fitTextSize(paint, text, width * 0.88f, sizeU * u, 34f * u);
        paint.setTextSize(size);
        List<String> lines = wrap(paint, text, width * 0.88f, 2);
        float lineH = size * 1.22f;
        float first = height * baselineFrac;
        for (int i = 0; i < lines.size(); i++) {
            canvas.drawText(lines.get(i), width / 2f, first + i * lineH, paint);
        }
    }

    private static float fitTextSize(Paint paint, String text,
                                     float maxWidth, float start, float min) {
        float size = start;
        paint.setTextSize(size);
        while (size > min && paint.measureText(text) > maxWidth * 1.9f) {
            size *= 0.92f;
            paint.setTextSize(size);
        }
        return size;
    }

    private static List<String> wrap(Paint paint, String text,
                                     float maxWidth, int maxLines) {
        List<String> lines = new ArrayList<>();
        String rest = text;
        while (!rest.isEmpty() && lines.size() < maxLines) {
            int count = paint.breakText(rest, true, maxWidth, null);
            if (count <= 0) count = 1;
            if (count >= rest.length()) {
                lines.add(rest);
                rest = "";
            } else if (lines.size() == maxLines - 1) {
                String line = rest.substring(0, count);
                while (line.length() > 1
                        && paint.measureText(line + "…") > maxWidth) {
                    line = line.substring(0, line.length() - 1);
                }
                lines.add(line + "…");
                rest = "";
            } else {
                lines.add(rest.substring(0, count));
                rest = rest.substring(count);
            }
        }
        return lines;
    }

    private static void drawWaveBars(Canvas canvas, Scene scene, int width,
                                     int height, float midY, float maxBarH,
                                     double progress) {
        float u = Math.min(width, height) / 1080f;
        float padX = width * 0.08f;
        float innerW = width - padX * 2;
        RectF panel = new RectF(padX - 28f * u, midY - maxBarH / 2 - 36f * u,
                width - padX + 28f * u, midY + maxBarH / 2 + 36f * u);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.argb(scene.theme.dark ? 110 : 44, 0, 0, 0));
        RectF shadow = new RectF(panel);
        shadow.offset(0, 10f * u);
        canvas.drawRoundRect(shadow, 8f * u, 8f * u, paint);
        Material.drawPanel(canvas, panel, 8f * u, scene.theme, 3f * u);
        float[] peaks = scene.peaks;
        if (peaks == null || peaks.length == 0) peaks = new float[]{0.2f};
        float slot = innerW / peaks.length;
        float barW = Math.max(3f, slot * 0.6f);
        RectF rect = new RectF();
        for (int i = 0; i < peaks.length; i++) {
            float frac = (i + 0.5f) / peaks.length;
            paint.setColor(frac <= progress ? scene.theme.panelAccent
                    : Color.argb(110, 255, 255, 255));
            float barH = Math.max(8f * u, peaks[i] * maxBarH);
            float x = padX + slot * i + (slot - barW) / 2f;
            rect.set(x, midY - barH / 2f, x + barW, midY + barH / 2f);
            canvas.drawRect(rect, paint);
        }
    }

    private static void drawProgress(Canvas canvas, Scene scene, int width,
                                     int height, double progress) {
        float u = Math.min(width, height) / 1080f;
        float pillW = width * 0.62f;
        float pillH = Math.max(4f, 10f * u);
        float x = (width - pillW) / 2f;
        float y = height * 0.945f;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(scene.bgImage != null
                ? Color.argb(90, 255, 255, 255) : scene.theme.pale);
        canvas.drawRect(x, y, x + pillW, y + pillH, paint);
        paint.setColor(scene.theme.accent);
        canvas.drawRect(x, y, x + Math.max(pillH, pillW * (float) progress),
                y + pillH, paint);
    }

    // ------------------------------------------------------------- lyrics

    private static void drawSubtitle(Canvas canvas, Scene scene, int width,
                                     int height, double timeSec,
                                     boolean karaoke) {
        if (scene.lyrics == null || scene.lyrics.isEmpty()) return;
        int idx = UtaiteFlow.lineIndexAt(scene.lyrics, timeSec);
        String current = idx >= 0 ? scene.lyrics.get(idx).text : "";
        String next = "";
        if (idx >= 0 && idx + 1 < scene.lyrics.size()) {
            next = scene.lyrics.get(idx + 1).text;
        } else if (idx < 0) {
            for (UtaiteFlow.LyricLine line : scene.lyrics) {
                if (line.startSec > timeSec) { next = line.text; break; }
            }
        }
        if (current.isEmpty() && next.isEmpty()) return;
        float u = Math.min(width, height) / 1080f;
        boolean portrait = height > width;
        float bandH = (karaoke ? 168f : 150f) * u;
        float bandBottom = height * (portrait ? 0.925f : 0.93f);
        RectF band = new RectF(width * 0.045f, bandBottom - bandH,
                width * 0.955f, bandBottom);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.argb(196, 18, 18, 22));
        canvas.drawRoundRect(band, 10f * u, 10f * u, paint);
        paint.setColor(scene.theme.panelAccent);
        canvas.drawRect(band.left, band.top, band.left + 7f * u, band.bottom,
                paint);

        float maxW = band.width() - 56f * u;
        if (!current.isEmpty()) {
            float size = (karaoke ? 62f : 56f) * u;
            Paint tp = textPaint(Color.WHITE, size, true);
            while (size > 30f * u && tp.measureText(current) > maxW) {
                size *= 0.93f;
                tp.setTextSize(size);
            }
            float baseline = band.top + bandH * (next.isEmpty() ? 0.62f : 0.46f);
            if (karaoke && idx >= 0) {
                double frac = UtaiteFlow.karaokeFraction(
                        scene.lyrics.get(idx), timeSec);
                float textW = tp.measureText(current);
                float left = width / 2f - textW / 2f;
                tp.setColor(Color.argb(150, 255, 255, 255));
                tp.setTextAlign(Paint.Align.LEFT);
                canvas.drawText(current, left, baseline, tp);
                canvas.save();
                canvas.clipRect(left, band.top, left + textW * (float) frac,
                        band.bottom);
                tp.setColor(scene.theme.panelAccent);
                canvas.drawText(current, left, baseline, tp);
                canvas.restore();
            } else {
                canvas.drawText(current, width / 2f, baseline, tp);
            }
        }
        if (!next.isEmpty()) {
            Paint np = textPaint(Color.argb(190, 255, 255, 255),
                    38f * u, false);
            float size = 38f * u;
            while (size > 24f * u && np.measureText(next) > maxW) {
                size *= 0.93f;
                np.setTextSize(size);
            }
            canvas.drawText(next, width / 2f,
                    band.top + bandH * (current.isEmpty() ? 0.62f : 0.82f), np);
        }
    }

    private static void drawCenterLyrics(Canvas canvas, Scene scene,
                                         int width, int height,
                                         double timeSec) {
        float u = Math.min(width, height) / 1080f;
        boolean onImage = scene.bgImage != null;
        int mainColor = onImage ? Color.WHITE : scene.theme.text;
        int subColor = onImage ? Color.argb(200, 255, 255, 255)
                : scene.theme.muted;
        if (scene.lyrics == null || scene.lyrics.isEmpty()) {
            Paint paint = textPaint(subColor, 44f * u, false);
            canvas.drawText("歌詞を貼るとここに表示されます",
                    width / 2f, height * 0.52f, paint);
            return;
        }
        int idx = UtaiteFlow.lineIndexAt(scene.lyrics, timeSec);
        String prev = idx > 0 ? scene.lyrics.get(idx - 1).text : "";
        String current = idx >= 0 ? scene.lyrics.get(idx).text : "";
        String next = "";
        if (idx >= 0 && idx + 1 < scene.lyrics.size()) {
            next = scene.lyrics.get(idx + 1).text;
        } else if (idx < 0) {
            for (UtaiteFlow.LyricLine line : scene.lyrics) {
                if (line.startSec > timeSec) { next = line.text; break; }
            }
        }
        float maxW = width * 0.88f;
        if (!prev.isEmpty()) {
            Paint p = textPaint(subColor, 40f * u, false);
            shrink(p, prev, maxW, 26f * u);
            canvas.drawText(prev, width / 2f, height * 0.40f, p);
        }
        if (!current.isEmpty()) {
            Paint p = textPaint(mainColor, 72f * u, true);
            if (onImage) p.setShadowLayer(10f * u, 0, 3f * u,
                    Color.argb(180, 0, 0, 0));
            shrink(p, current, maxW, 36f * u);
            List<String> lines = wrap(p, current, maxW, 2);
            float lineH = p.getTextSize() * 1.25f;
            float first = height * 0.52f - (lines.size() - 1) * lineH / 2f;
            for (int i = 0; i < lines.size(); i++) {
                canvas.drawText(lines.get(i), width / 2f,
                        first + i * lineH, p);
            }
        }
        if (!next.isEmpty()) {
            Paint p = textPaint(subColor, 44f * u, false);
            shrink(p, next, maxW, 28f * u);
            canvas.drawText(next, width / 2f, height * 0.66f, p);
        }
    }

    private static void shrink(Paint paint, String text, float maxWidth,
                               float minSize) {
        float size = paint.getTextSize();
        while (size > minSize && paint.measureText(text) > maxWidth) {
            size *= 0.93f;
            paint.setTextSize(size);
        }
    }

    // ------------------------------------------------------------- jacket

    private static void drawJacket(Canvas canvas, Scene scene, int width,
                                   int height, double timeSec,
                                   double progress, boolean thumbnail,
                                   boolean landscape) {
        float u = Math.min(width, height) / 1080f;
        boolean square = !landscape && height < width * 1.2f;
        float art = Math.min(width, height)
                * (landscape ? 0.78f : square ? 0.54f : 0.86f);
        float artX = landscape ? width * 0.055f : (width - art) / 2f;
        float artY = height * (landscape ? 0.11f : square ? 0.04f : 0.055f);
        RectF artRect = new RectF(artX, artY, artX + art, artY + art);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.argb(scene.theme.dark ? 120 : 52, 0, 0, 0));
        RectF shadow = new RectF(artRect);
        shadow.offset(0, 14f * u);
        canvas.drawRect(shadow, paint);
        // アートワーク面: 背景画像 > 立ち絵 > テーマ面＋曲名。
        paint.setColor(scene.theme.surface);
        canvas.drawRect(artRect, paint);
        if (scene.bgImage != null) {
            drawCover(canvas, scene.bgImage, artRect, paint);
        }
        if (scene.character != null) {
            canvas.save();
            canvas.clipRect(artRect);
            // ジャケット内では中央・下寄せで大きく。
            String pos = scene.characterPosition;
            scene.characterPosition = "bottom";
            drawCharacterIn(canvas, scene, artRect, timeSec);
            scene.characterPosition = pos;
            canvas.restore();
        }
        if (scene.bgImage == null && scene.character == null) {
            String text = scene.title == null || scene.title.trim().isEmpty()
                    ? "歌ってみた" : scene.title.trim();
            Paint tp = textPaint(scene.theme.text, 84f * u, true);
            shrink(tp, text, art * 0.84f, 36f * u);
            List<String> lines = wrap(tp, text, art * 0.84f, 3);
            float lineH = tp.getTextSize() * 1.25f;
            float first = artRect.centerY()
                    - (lines.size() - 1) * lineH / 2f;
            for (int i = 0; i < lines.size(); i++) {
                canvas.drawText(lines.get(i), width / 2f,
                        first + i * lineH, tp);
            }
            paint.setColor(scene.theme.accent);
            canvas.drawRect(width / 2f - 60f * u,
                    artRect.bottom - 54f * u, width / 2f + 60f * u,
                    artRect.bottom - 44f * u, paint);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2f, 3f * u));
        paint.setColor(scene.theme.hairline);
        canvas.drawRect(artRect, paint);
        paint.setStyle(Paint.Style.FILL);

        float titleY = landscape ? height * 0.30f
                : artRect.bottom + 88f * u;
        String title = scene.title == null ? "" : scene.title.trim();
        if (!title.isEmpty()) {
            Paint tp = textPaint(scene.bgImage != null ? Color.WHITE
                    : scene.theme.text, 64f * u, true);
            if (scene.bgImage != null) {
                tp.setShadowLayer(8f * u, 0, 2f * u,
                        Color.argb(170, 0, 0, 0));
            }
            shrink(tp, title, landscape
                    ? width - artRect.right - 90f * u : width * 0.88f,
                    32f * u);
            canvas.drawText(title, landscape
                    ? (artRect.right + width) / 2f : width / 2f,
                    titleY, tp);
        }
        if (landscape) {
            // 右側に波形バー（全幅バーだとアートに重なるため簡易描画）。
            drawSideBars(canvas, scene, artRect.right + 50f * u,
                    width - 50f * u, height * 0.52f, height * 0.16f,
                    progress);
        } else {
            float barsMid = Math.max(titleY + 92f * u,
                    height * (square ? 0.72f : 0.76f));
            drawWaveBars(canvas, scene, width, height, barsMid,
                    height * 0.075f, progress);
        }
        if (!thumbnail) {
            drawSubtitle(canvas, scene, width, height, timeSec, false);
        }
    }

    private static void drawSideBars(Canvas canvas, Scene scene,
                                     float left, float right, float midY,
                                     float maxBarH, double progress) {
        float u = Math.min(right - left, maxBarH * 6) / 1080f;
        RectF panel = new RectF(left - 20f * u, midY - maxBarH / 2 - 30f * u,
                right + 20f * u, midY + maxBarH / 2 + 30f * u);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.argb(scene.theme.dark ? 110 : 44, 0, 0, 0));
        RectF shadow = new RectF(panel);
        shadow.offset(0, 10f * u);
        canvas.drawRoundRect(shadow, 8f * u, 8f * u, paint);
        Material.drawPanel(canvas, panel, 8f * u, scene.theme, 3f * u);
        float[] peaks = scene.peaks;
        if (peaks == null || peaks.length == 0) peaks = new float[]{0.2f};
        float slot = (right - left) / peaks.length;
        float barW = Math.max(3f, slot * 0.6f);
        RectF rect = new RectF();
        for (int i = 0; i < peaks.length; i++) {
            float frac = (i + 0.5f) / peaks.length;
            paint.setColor(frac <= progress ? scene.theme.panelAccent
                    : Color.argb(110, 255, 255, 255));
            float barH = Math.max(8f * u, peaks[i] * maxBarH);
            float x = left + slot * i + (slot - barW) / 2f;
            rect.set(x, midY - barH / 2f, x + barW, midY + barH / 2f);
            canvas.drawRect(rect, paint);
        }
    }

    // ------------------------------------------------------------- character

    private static void drawCharacter(Canvas canvas, Scene scene, int width,
                                      int height, double timeSec,
                                      float bottomFrac) {
        RectF area = new RectF(0, 0, width, height * bottomFrac);
        drawCharacterIn(canvas, scene, area, timeSec);
    }

    private static void drawCharacterIn(Canvas canvas, Scene scene,
                                        RectF area, double timeSec) {
        Bitmap base = scene.character;
        if (base == null) return;
        float frameAspect = area.width() / Math.max(1f, area.height());
        double imgAspect = base.getWidth() / (double) base.getHeight();
        double[] r = UtaiteFlow.characterRect(scene.characterPosition,
                scene.characterScale, imgAspect, frameAspect);
        RectF rect = new RectF(
                area.left + (float) r[0] * area.width(),
                area.top + (float) r[1] * area.height(),
                area.left + (float) r[2] * area.width(),
                area.top + (float) r[3] * area.height());
        UtaiteFlow.Motion motion = UtaiteFlow.motionAt(scene.envelope,
                VideoExporter.FPS, timeSec, scene.vocalOffsetSec,
                scene.lipSyncOn, scene.swayOn);

        // 口差分: 全身差分なら差し替え、小さい口パーツなら重ねる。
        Bitmap drawBmp = base;
        Bitmap mouthPart = null;
        if (!scene.mouthVariants.isEmpty() && scene.lipSyncOn) {
            int idx = UtaiteFlow.mouthIndex(motion.mouth,
                    scene.mouthVariants.size());
            Bitmap variant = scene.mouthVariants.get(idx);
            if (variant != null) {
                boolean part = variant.getWidth() < base.getWidth() * 0.7f
                        || variant.getHeight() < base.getHeight() * 0.7f;
                if (part) mouthPart = variant;
                else drawBmp = variant;
            }
        }

        float u = Math.min(area.width(), area.height()) / 1080f;
        canvas.save();
        float cx = rect.centerX();
        float bottom = rect.bottom;
        canvas.translate(cx + (float) motion.dxFrac * area.width(),
                bottom + (float) motion.dyFrac * area.height());
        canvas.rotate((float) motion.rotationDeg);
        canvas.scale((float) motion.scale, (float) motion.scale);
        canvas.translate(-cx, -bottom);

        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setFilterBitmap(true);
        if (scene.characterShadow) {
            Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            shadowPaint.setFilterBitmap(true);
            shadowPaint.setColorFilter(new PorterDuffColorFilter(
                    Color.argb(110, 0, 0, 0), PorterDuff.Mode.SRC_IN));
            RectF sr = new RectF(rect);
            sr.offset(10f * u, 14f * u);
            drawCharacterBitmap(canvas, drawBmp, sr, scene, shadowPaint);
        }
        if (scene.characterOutline) {
            Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            outlinePaint.setFilterBitmap(true);
            int outlineColor = scene.theme.dark || scene.bgImage != null
                    ? Color.WHITE : scene.theme.ink;
            outlinePaint.setColorFilter(new PorterDuffColorFilter(
                    outlineColor, PorterDuff.Mode.SRC_IN));
            float d = Math.max(3f, 7f * u);
            float[][] offsets = {{-d, 0}, {d, 0}, {0, -d}, {0, d},
                    {-d, -d}, {d, -d}, {-d, d}, {d, d}};
            for (float[] o : offsets) {
                RectF or = new RectF(rect);
                or.offset(o[0], o[1]);
                drawCharacterBitmap(canvas, drawBmp, or, scene, outlinePaint);
            }
        }
        drawCharacterBitmap(canvas, drawBmp, rect, scene, paint);
        if (mouthPart != null) {
            float mw = rect.width() * 0.38f;
            float mh = mw * mouthPart.getHeight() / mouthPart.getWidth();
            RectF mr = new RectF(rect.centerX() - mw / 2,
                    rect.top + rect.height() * 0.60f,
                    rect.centerX() + mw / 2,
                    rect.top + rect.height() * 0.60f + mh);
            canvas.drawBitmap(mouthPart, null, mr, paint);
        }
        canvas.restore();
    }

    private static void drawCharacterBitmap(Canvas canvas, Bitmap bmp,
                                            RectF rect, Scene scene,
                                            Paint paint) {
        String mask = scene.characterMask == null
                ? "none" : scene.characterMask;
        if ("circle".equals(mask) || "rect".equals(mask)) {
            // 透過でない画像用: 正方形に切り抜いてマスク。
            float side = Math.min(rect.width(), rect.height());
            RectF square = new RectF(rect.centerX() - side / 2,
                    rect.bottom - side, rect.centerX() + side / 2, rect.bottom);
            canvas.save();
            Path path = new Path();
            if ("circle".equals(mask)) {
                path.addCircle(square.centerX(), square.centerY(),
                        side / 2f, Path.Direction.CW);
            } else {
                path.addRect(square, Path.Direction.CW);
            }
            canvas.clipPath(path);
            drawCover(canvas, bmp, square, paint);
            canvas.restore();
            // 縁のリングでマスク形状を明示する。
            Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(Math.max(3f, side * 0.012f));
            ring.setColor(scene.theme.accent);
            if ("circle".equals(mask)) {
                canvas.drawCircle(square.centerX(), square.centerY(),
                        side / 2f - ring.getStrokeWidth() / 2, ring);
            } else {
                canvas.drawRect(square, ring);
            }
        } else {
            canvas.drawBitmap(bmp, null, rect, paint);
        }
    }
}
