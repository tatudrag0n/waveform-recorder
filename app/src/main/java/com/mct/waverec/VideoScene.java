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
 * 歌ってみた動画の1フレーム描画（8スタイル共通）。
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
        public double characterOffsetX = 0;
        public double characterOffsetY = 0;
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

    /**
     * 1フレーム描画。配置の根拠は UTAITE-VIDEO-ANALYSIS.md:
     * 主役は1つ、歌詞の置き場所は固定、背景は一段引く。
     * 縦型は安全領域（上12-15%・下24-28%・右12-16%）を避け、
     * 横型は下部字幕、正方形は中央からやや下。プレビュー・
     * サムネイル・書き出しは全てこの描画を通る。
     */
    public static void draw(Bitmap bitmap, Scene scene, double timeSec,
                            double durationSec, boolean thumbnail) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        String style = UtaiteFlow.normalizeStyle(scene.styleId);
        double progress = durationSec > 0
                ? Math.max(0, Math.min(1, timeSec / durationSec)) : 0;
        if (thumbnail) progress = Math.max(progress, 0.35);
        boolean portrait = height > width * 1.2f;
        boolean landscape = width > height * 1.2f;
        boolean hasLyrics = scene.lyrics != null && !scene.lyrics.isEmpty();
        // 字幕ブロック上端（波形・トラックのパネルをその上へ収める）。
        double subtitleTop = hasLyrics && !thumbnail
                ? subtitleTopFrac(width, height, false) : 0;

        switch (style) {
            case UtaiteFlow.STYLE_TRACKS:
                if (scene.lanes != null && !scene.lanes.isEmpty()) {
                    VideoExporter.drawTracksFrame(bitmap, scene.lanes,
                            timeSec, timeSec, durationSec, scene.title,
                            width, height, scene.theme, subtitleTop);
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
                        width, height, scene.theme, scene.bgEffect,
                        subtitleTop);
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

        switch (style) {
            case UtaiteFlow.STYLE_CHARACTER: {
                // 主役は立ち絵。縦型は高さ約62%・顔を安全領域へ、
                // 横型は高さ約92%。曲名は縦型で上部UIの下、横型で隅。
                if (thumbnail) {
                    drawThumbTitle(canvas, scene, width, height, portrait);
                } else if (landscape) {
                    drawCornerTitle(canvas, scene, width, height);
                } else {
                    drawTitle(canvas, scene, width, height,
                            portrait ? 0.195f : 0.105f, portrait ? 76f : 68f);
                }
                if (scene.character != null) {
                    RectF area = portrait
                            ? new RectF(0, height * (thumbnail ? 0.24f : 0.13f),
                                    width, height * (thumbnail ? 0.96f : 0.85f))
                            : landscape
                            ? new RectF(0, 0, width, height * 0.98f)
                            : new RectF(0, height * 0.08f, width,
                                    height * 0.94f);
                    drawCharacterIn(canvas, scene, area, timeSec,
                            portrait ? 0.86f : landscape ? 0.94f : 0.88f);
                } else {
                    drawWaveBars(canvas, scene, width, height,
                            height * (portrait ? 0.40f : 0.44f),
                            height * 0.14f, progress);
                }
                if (!thumbnail) {
                    drawSubtitle(canvas, scene, width, height, timeSec,
                            false);
                    drawProgress(canvas, scene, width, height, progress);
                }
                break;
            }
            case UtaiteFlow.STYLE_KARAOKE: {
                // 主役は色変わり字幕。立ち絵は上側へ小さく分ける。
                drawKaraokeGround(canvas, scene, width, height);
                if (landscape) {
                    drawCornerTitle(canvas, scene, width, height);
                } else {
                    drawTitle(canvas, scene, width, height,
                            portrait ? 0.195f : 0.105f, portrait ? 72f : 64f);
                }
                if (scene.character != null) {
                    RectF area = portrait
                            ? new RectF(0, height * 0.18f, width,
                                    height * 0.55f)
                            : landscape
                            ? new RectF(0, 0, width, height * 0.72f)
                            : new RectF(0, height * 0.09f, width,
                                    height * 0.68f);
                    drawCharacterIn(canvas, scene, area, timeSec, 0.88f);
                }
                drawSubtitle(canvas, scene, width, height, timeSec, true);
                if (!thumbnail) {
                    drawProgress(canvas, scene, width, height, progress);
                }
                break;
            }
            case UtaiteFlow.STYLE_LYRICS: {
                // 主役は歌詞そのもの。立ち絵は出さない。
                if (thumbnail) {
                    drawThumbTitle(canvas, scene, width, height, portrait);
                } else if (landscape) {
                    drawCornerTitle(canvas, scene, width, height);
                } else {
                    drawTitle(canvas, scene, width, height,
                            portrait ? 0.195f : 0.105f, portrait ? 72f : 64f);
                }
                drawCenterLyrics(canvas, scene, width, height, timeSec);
                if (!thumbnail) {
                    drawProgress(canvas, scene, width, height, progress);
                }
                break;
            }
            case UtaiteFlow.STYLE_FULL_LYRICS: {
                drawFullLyrics(canvas, scene, width, height, timeSec,
                        progress, thumbnail, portrait, landscape);
                break;
            }
            case UtaiteFlow.STYLE_TEXT_PV: {
                drawTextPv(canvas, scene, width, height, timeSec,
                        progress, thumbnail, portrait, landscape);
                break;
            }
            case UtaiteFlow.STYLE_JACKET:
            default: {
                drawJacket(canvas, scene, width, height, timeSec,
                        progress, thumbnail, landscape);
                break;
            }
        }
        // クレジットは歌詞と競わせない: 歌詞なし・横型のみ隅へ小さく。
        if (!thumbnail && !hasLyrics && landscape) {
            float u = Math.min(width, height) / 1080f;
            Paint paint = textPaint(scene.theme.muted, 30f * u, false);
            paint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText("utAIte WR-25", width * 0.97f,
                    height * 0.96f, paint);
        }
    }

    /** 字幕ブロック（現在行2行＋次行）の上端の目安（画面高比）。 */
    private static double subtitleTopFrac(int width, int height,
                                          boolean karaoke) {
        UtaiteFlow.SubtitleLayout l =
                UtaiteFlow.subtitleLayout(width, height, karaoke);
        double blockH = l.currentSize * 2.36 + l.nextSize * 1.45;
        return Math.max(0.30, l.bottomFrac - blockH / height);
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
        boolean portrait = height > width * 1.2f;
        float maxW = width * (portrait ? 0.76f : 0.88f);
        float cx = width * (portrait ? 0.45f : 0.5f);
        float size = fitTextSize(paint, text, maxW, sizeU * u, 34f * u);
        paint.setTextSize(size);
        List<String> lines = wrap(paint, text, maxW, 2);
        float lineH = size * 1.22f;
        float first = height * baselineFrac;
        for (int i = 0; i < lines.size(); i++) {
            drawOutlined(canvas, lines.get(i), cx, first + i * lineH,
                    paint, onImage);
        }
    }

    /** 縁取り付きで1行描く（背景画像の上でのみ縁取り）。 */
    private static void drawOutlined(Canvas canvas, String text, float cx,
                                     float baseline, Paint fill,
                                     boolean outline) {
        drawOutlined(canvas, text, cx, baseline, fill, outline, 0.12f);
    }

    private static void drawOutlined(Canvas canvas, String text, float cx,
                                     float baseline, Paint fill,
                                     boolean outline, float strokeFrac) {
        if (outline) {
            Paint stroke = new Paint(fill);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            stroke.setStrokeWidth(fill.getTextSize() * strokeFrac);
            stroke.setColor(Color.argb(220, 12, 12, 16));
            canvas.drawText(text, cx, baseline, stroke);
        }
        canvas.drawText(text, cx, baseline, fill);
    }

    /** 横型の曲名は左上の隅へ小さく常時表示（立ち絵と競わせない）。 */
    private static void drawCornerTitle(Canvas canvas, Scene scene,
                                        int width, int height) {
        String text = scene.title == null ? "" : scene.title.trim();
        if (text.isEmpty()) text = "歌ってみた";
        float u = Math.min(width, height) / 1080f;
        boolean onImage = scene.bgImage != null;
        Paint paint = textPaint(onImage ? Color.WHITE : scene.theme.text,
                46f * u, true);
        paint.setTextAlign(Paint.Align.LEFT);
        shrink(paint, text, width * 0.42f, 30f * u);
        List<String> lines = wrap(paint, text, width * 0.42f, 1);
        if (!lines.isEmpty()) {
            drawOutlined(canvas, lines.get(0), width * 0.035f,
                    height * 0.085f, paint, onImage);
        }
    }

    /**
     * サムネイルの曲名: 読ませる文字は曲名だけ（分析）。
     * 1行の高さが画面高15-25%になる大きさで中央から少し上へ。
     */
    private static void drawThumbTitle(Canvas canvas, Scene scene,
                                       int width, int height,
                                       boolean portrait) {
        String text = scene.title == null ? "" : scene.title.trim();
        if (text.isEmpty()) text = "歌ってみた";
        boolean onImage = scene.bgImage != null;
        float size = height * (portrait ? 0.125f : 0.16f);
        Paint paint = textPaint(onImage ? Color.WHITE : scene.theme.text,
                size, true);
        float maxW = width * (portrait ? 0.76f : 0.84f);
        shrink(paint, text, maxW, height * 0.07f);
        List<String> lines = wrap(paint, text, maxW, 2);
        float lineH = paint.getTextSize() * 1.18f;
        float cx = width * (portrait ? 0.45f : 0.5f);
        float first = height * (portrait ? 0.245f : 0.24f)
                - (lines.size() - 1) * lineH / 2f;
        for (int i = 0; i < lines.size(); i++) {
            drawOutlined(canvas, lines.get(i), cx, first + i * lineH,
                    paint, true, 0.06f);
        }
    }

    /** カラオケの下部は暗い帯で字幕面を作る（カラオケ画面の型）。 */
    private static void drawKaraokeGround(Canvas canvas, Scene scene,
                                          int width, int height) {
        boolean portrait = height > width * 1.2f;
        float top = height * (portrait ? 0.50f : 0.58f);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new LinearGradient(0, top, 0, height,
                Color.argb(0, 10, 10, 14), Color.argb(178, 10, 10, 14),
                Shader.TileMode.CLAMP));
        canvas.drawRect(0, top, width, height, paint);
        paint.setShader(null);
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
        boolean portrait = height > width * 1.2f;
        float panelW = width * (portrait ? 0.76f : 0.88f);
        float centerX = width * (portrait ? 0.45f : 0.5f);
        float padX = centerX - panelW / 2f + 28f * u;
        float innerW = panelW - 56f * u;
        RectF panel = new RectF(centerX - panelW / 2f,
                midY - maxBarH / 2 - 36f * u, centerX + panelW / 2f,
                midY + maxBarH / 2 + 36f * u);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.argb(scene.theme.dark ? 110 : 44, 0, 0, 0));
        RectF shadow = new RectF(panel);
        shadow.offset(0, 10f * u);
        canvas.drawRoundRect(shadow, 8f * u, 8f * u, paint);
        Material.drawPanel(canvas, panel, 8f * u, scene.theme, 3f * u);
        float[] peaks = scene.peaks;
        if (peaks == null || peaks.length == 0) peaks = new float[]{0.2f};
        float peakMax = 0;
        for (float v : peaks) peakMax = Math.max(peakMax, v);
        float peakScale = peakMax > 0.05f
                ? Math.min(3f, 0.95f / peakMax) : 1f;
        float slot = innerW / peaks.length;
        float barW = Math.max(3f, slot * 0.72f);
        RectF rect = new RectF();
        for (int i = 0; i < peaks.length; i++) {
            float frac = (i + 0.5f) / peaks.length;
            paint.setColor(frac <= progress ? scene.theme.panelAccent
                    : Color.argb(110, 255, 255, 255));
            float barH = Math.max(8f * u,
                    Math.min(1f, peaks[i] * peakScale) * maxBarH);
            float x = padX + slot * i + (slot - barW) / 2f;
            rect.set(x, midY - barH / 2f, x + barW, midY + barH / 2f);
            canvas.drawRect(rect, paint);
        }
    }

    private static void drawProgress(Canvas canvas, Scene scene, int width,
                                     int height, double progress) {
        // 縦型はプラットフォームの進行表示と重なるので出さない（分析）。
        if (height > width * 1.2f) return;
        float u = Math.min(width, height) / 1080f;
        float pillW = width * 0.62f;
        float pillH = Math.max(4f, 10f * u);
        float x = (width - pillW) / 2f;
        float y = height * 0.94f;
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
        drawSubtitle(canvas, scene, width, height, timeSec, karaoke,
                true, 0, 0);
    }

    /**
     * 字幕ブロック。現在行は太字＋縁取り（文字サイズの12%）で大きく
     * 最大2行、次行は66%サイズで薄く。帯は敷かず縁取りで読ませる。
     * @param centerXFracOverride 0以下でレイアウト既定（縦型45%）
     * @param maxWidthOverride 0以下でレイアウト既定
     */
    private static void drawSubtitle(Canvas canvas, Scene scene, int width,
                                     int height, double timeSec,
                                     boolean karaoke, boolean showNext,
                                     double centerXFracOverride,
                                     double maxWidthOverride) {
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
        if (!showNext) next = "";
        if (current.isEmpty() && next.isEmpty()) return;

        UtaiteFlow.SubtitleLayout layout =
                UtaiteFlow.subtitleLayout(width, height, karaoke);
        float maxW = (float) (maxWidthOverride > 0
                ? maxWidthOverride : layout.maxWidth);
        float cx = width * (float) (centerXFracOverride > 0
                ? centerXFracOverride : layout.centerXFrac);
        float bottom = height * (float) layout.bottomFrac;
        float nextSize = (float) layout.nextSize;

        // 次行（小さく薄く）。現在行が無い間は次行だけを出す。
        float currentBottom = bottom;
        if (!next.isEmpty()) {
            Paint np = textPaint(Color.WHITE, nextSize, true);
            List<String> nextLines = UtaiteFlow.wrapLyric(next,
                    maxW / nextSize, 1);
            String nextText = nextLines.isEmpty() ? next : nextLines.get(0);
            shrink(np, nextText, maxW, nextSize * 0.7f);
            drawLyricLine(canvas, nextText, cx, bottom, np,
                    Color.argb(150, 255, 255, 255), -1);
            currentBottom = bottom - nextSize * 1.45f;
        }
        if (current.isEmpty()) return;

        float size = (float) layout.currentSize;
        Paint tp = textPaint(Color.WHITE, size, true);
        List<String> lines = UtaiteFlow.wrapLyric(current, maxW / size, 2);
        // 実測で溢れる場合だけ少し縮める（下限は基準の70%）。
        while (size > layout.currentSize * 0.7f
                && widest(tp, lines) > maxW) {
            size *= 0.94f;
            tp.setTextSize(size);
            lines = UtaiteFlow.wrapLyric(current, maxW / size, 2);
        }
        double frac = karaoke && idx >= 0
                ? UtaiteFlow.karaokeFraction(scene.lyrics.get(idx), timeSec)
                : -1;
        float lineH = size * 1.18f;
        float firstBaseline = currentBottom - (lines.size() - 1) * lineH;
        // カラオケ色変わりは行ごとの文字数比で配分する。
        double totalUnits = 0;
        for (String line : lines) totalUnits += UtaiteFlow.lyricUnits(line);
        double doneUnits = 0;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            double lineUnits = UtaiteFlow.lyricUnits(line);
            double lineFrac = -1;
            if (frac >= 0 && totalUnits > 0) {
                lineFrac = Math.max(0, Math.min(1,
                        (frac * totalUnits - doneUnits)
                                / Math.max(0.01, lineUnits)));
            }
            drawLyricLine(canvas, line, cx, firstBaseline + i * lineH,
                    tp, Color.WHITE, lineFrac);
            doneUnits += lineUnits;
        }
    }

    private static float widest(Paint paint, List<String> lines) {
        float max = 0;
        for (String line : lines) {
            max = Math.max(max, paint.measureText(line));
        }
        return max;
    }

    /**
     * 歌詞1行: 暗い縁取り＋白文字。karaokeFrac>=0 なら既唱部分を
     * 琥珀色へ塗り替える（明度差でも分かる色変わり）。
     */
    private static void drawLyricLine(Canvas canvas, String text, float cx,
                                      float baseline, Paint fillPaint,
                                      int fillColor, double karaokeFrac) {
        Paint stroke = new Paint(fillPaint);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setStrokeWidth(fillPaint.getTextSize() * 0.12f);
        int alpha = Color.alpha(fillColor);
        stroke.setColor(Color.argb(Math.max(alpha, 200), 12, 12, 16));
        canvas.drawText(text, cx, baseline, stroke);
        Paint fill = new Paint(fillPaint);
        fill.setColor(fillColor);
        canvas.drawText(text, cx, baseline, fill);
        if (karaokeFrac > 0) {
            float textW = fill.measureText(text);
            float left = cx - textW / 2f;
            canvas.save();
            canvas.clipRect(left - fill.getTextSize() * 0.1f,
                    baseline - fill.getTextSize() * 1.1f,
                    left + textW * (float) karaokeFrac,
                    baseline + fill.getTextSize() * 0.35f);
            fill.setColor(Color.rgb(255, 196, 0));
            canvas.drawText(text, cx, baseline, fill);
            canvas.restore();
        }
    }

    private static void drawCenterLyrics(Canvas canvas, Scene scene,
                                         int width, int height,
                                         double timeSec) {
        boolean portrait = height > width * 1.2f;
        boolean onImage = scene.bgImage != null;
        int mainColor = onImage ? Color.WHITE : scene.theme.text;
        int subColor = onImage ? Color.argb(170, 255, 255, 255)
                : scene.theme.muted;
        float cx = width * (portrait ? 0.45f : 0.5f);
        float maxW = width * (portrait ? 0.76f : 0.86f);
        if (scene.lyrics == null || scene.lyrics.isEmpty()) {
            Paint paint = textPaint(subColor,
                    (float) UtaiteFlow.centerLyricSize(width, height)
                            * 0.55f, true);
            shrink(paint, "歌詞を貼るとここに表示されます", maxW,
                    paint.getTextSize() * 0.6f);
            drawOutlined(canvas, "歌詞を貼るとここに表示されます", cx,
                    height * 0.52f, paint, onImage);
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
        float size = (float) UtaiteFlow.centerLyricSize(width, height);
        float subSize = size * 0.52f;
        // 縦型は全体を安全領域（下端72%以内）へ寄せる。
        float centerY = height * (portrait ? 0.50f : 0.52f);
        // 現在行ブロックを先に決め、前行・次行はその外側へ置く。
        List<String> lines = new ArrayList<>();
        Paint p = textPaint(mainColor, size, true);
        if (!current.isEmpty()) {
            lines = UtaiteFlow.wrapLyric(current, maxW / size, 2);
            while (size > UtaiteFlow.centerLyricSize(width, height) * 0.7f
                    && widest(p, lines) > maxW) {
                size *= 0.94f;
                p.setTextSize(size);
                lines = UtaiteFlow.wrapLyric(current, maxW / size, 2);
            }
        }
        float lineH = size * 1.18f;
        float first = centerY + size * 0.35f
                - Math.max(0, lines.size() - 1) * lineH / 2f;
        float blockTop = lines.isEmpty() ? centerY : first - size * 0.92f;
        float blockBottom = lines.isEmpty() ? centerY
                : first + (lines.size() - 1) * lineH + size * 0.28f;
        if (!prev.isEmpty()) {
            Paint pp = textPaint(subColor, subSize, false);
            List<String> prevLines = UtaiteFlow.wrapLyric(prev,
                    maxW / subSize, 1);
            String text = prevLines.isEmpty() ? prev : prevLines.get(0);
            shrink(pp, text, maxW, subSize * 0.7f);
            drawOutlined(canvas, text, cx, blockTop - subSize * 0.85f, pp,
                    onImage);
        }
        if (!lines.isEmpty()) {
            // 差し色の罫で現在行の置き場所を固定して見せる。
            Paint rule = new Paint(Paint.ANTI_ALIAS_FLAG);
            rule.setColor(scene.theme.accent);
            float ruleW = Math.min(maxW, widest(p, lines));
            float ruleY = blockTop - size * 0.22f;
            canvas.drawRect(cx - ruleW / 2f, ruleY,
                    cx + ruleW / 2f, ruleY + Math.max(4f, size * 0.07f),
                    rule);
            for (int i = 0; i < lines.size(); i++) {
                drawOutlined(canvas, lines.get(i), cx, first + i * lineH,
                        p, onImage);
            }
        }
        if (!next.isEmpty()) {
            Paint np = textPaint(subColor, subSize, false);
            List<String> nextLines = UtaiteFlow.wrapLyric(next,
                    maxW / subSize, 1);
            String text = nextLines.isEmpty() ? next : nextLines.get(0);
            shrink(np, text, maxW, subSize * 0.7f);
            drawOutlined(canvas, text, cx,
                    blockBottom + subSize * 1.25f, np, onImage);
        }
    }

    // ------------------------------------------------- full lyrics / PV

    private static int withAlpha(int color, int alpha) {
        return Color.argb(Math.max(0, Math.min(255, alpha)),
                Color.red(color), Color.green(color), Color.blue(color));
    }

    private static double easeOutCubic(double f) {
        double g = 1 - Math.max(0, Math.min(1, f));
        return 1 - g * g * g;
    }

    /** 立ち絵を薄く背景に敷く（歌詞が主役のスタイル用）。 */
    private static void drawFaintCharacter(Canvas canvas, Scene scene,
                                           int width, int height,
                                           double timeSec, int alpha) {
        if (scene.character == null) return;
        RectF area = new RectF(0, 0, width, height);
        drawCharacterIn(canvas, scene, area, timeSec, 0.92f, alpha);
        // 文字が読めるよう一段落とす。
        Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
        int base = scene.bgImage != null ? Color.rgb(10, 10, 14)
                : scene.theme.bg;
        scrim.setColor(withAlpha(base, 110));
        canvas.drawRect(0, 0, width, height, scrim);
    }

    /** 歌詞が無いときの絵: 曲名を大きく＋波形。 */
    private static void drawNoLyrics(Canvas canvas, Scene scene, int width,
                                     int height, double progress,
                                     boolean portrait) {
        drawThumbTitle(canvas, scene, width, height, portrait);
        drawWaveBars(canvas, scene, width, height,
                height * (portrait ? 0.52f : 0.56f), height * 0.13f,
                progress);
    }

    /**
     * 全歌詞: 全行を一気に並べ、現在行を太字・アクセント色・大きめで
     * 強調し、他行は薄くする。収まらない行数では現在行中心へ
     * 滑らかにスクロール追従する（焦点は UtaiteFlow.fullLyricsFocus）。
     */
    private static void drawFullLyrics(Canvas canvas, Scene scene,
                                       int width, int height,
                                       double timeSec, double progress,
                                       boolean thumbnail, boolean portrait,
                                       boolean landscape) {
        drawFaintCharacter(canvas, scene, width, height, timeSec, 84);
        if (scene.lyrics == null || scene.lyrics.isEmpty()) {
            drawNoLyrics(canvas, scene, width, height, progress, portrait);
            if (!thumbnail) {
                drawProgress(canvas, scene, width, height, progress);
            }
            return;
        }
        if (landscape) {
            drawCornerTitle(canvas, scene, width, height);
        } else {
            drawTitle(canvas, scene, width, height,
                    portrait ? 0.175f : 0.105f, portrait ? 56f : 60f);
        }
        List<UtaiteFlow.LyricLine> lines = scene.lyrics;
        UtaiteFlow.FullLyricsLayout layout =
                UtaiteFlow.fullLyricsLayout(width, height, lines.size());
        int current = thumbnail
                ? UtaiteFlow.representativePhraseIndex(lines)
                : UtaiteFlow.lineIndexAt(lines, timeSec);
        double focus = thumbnail ? current
                : UtaiteFlow.fullLyricsFocus(lines, timeSec);
        boolean onImage = scene.bgImage != null;
        int textColor = onImage ? Color.WHITE : scene.theme.text;
        int accentColor = onImage || scene.theme.dark
                ? scene.theme.panelAccent : scene.theme.accentDark;
        float cx = width * (float) layout.centerXFrac;
        float maxW = (float) layout.maxWidth;
        float areaTop = height * (float) layout.topFrac;
        float areaBottom = height * (float) layout.bottomFrac;
        float areaH = areaBottom - areaTop;

        // 行ごとの折り返しと高さを先に決める（現在行だけ大きく）。
        List<List<String>> wrapped = new ArrayList<>();
        float[] heights = new float[lines.size()];
        float[] centers = new float[lines.size()];
        float totalH = 0;
        for (int i = 0; i < lines.size(); i++) {
            float size = (float) (i == current ? layout.currentSize
                    : layout.size);
            List<String> parts = UtaiteFlow.wrapLyric(lines.get(i).text,
                    maxW / size, 2);
            if (parts.isEmpty()) parts.add(lines.get(i).text);
            wrapped.add(parts);
            float h = (float) layout.lineHeight
                    * (i == current ? 1.32f : 1f)
                    + (parts.size() - 1) * size * 1.18f;
            heights[i] = h;
            centers[i] = totalH + h / 2f;
            totalH += h;
        }
        // 焦点の中心を領域中央へ。端では行き過ぎないよう丸める。
        float scroll;
        if (totalH <= areaH) {
            scroll = -(areaH - totalH) / 2f;
        } else {
            int lo = Math.max(0, Math.min(lines.size() - 1,
                    (int) Math.floor(focus)));
            int hi = Math.min(lines.size() - 1, lo + 1);
            double frac = Math.max(0, Math.min(1, focus - lo));
            double focusCenter = centers[lo]
                    + (centers[hi] - centers[lo]) * frac;
            scroll = (float) Math.max(0, Math.min(totalH - areaH,
                    focusCenter - areaH / 2f));
        }

        canvas.save();
        canvas.clipRect(0, areaTop, width, areaBottom);
        float y = areaTop - scroll;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < lines.size(); i++) {
            float blockTop = y;
            y += heights[i];
            if (y < areaTop || blockTop > areaBottom) continue;
            boolean isCurrent = i == current;
            float size = (float) (isCurrent ? layout.currentSize
                    : layout.size);
            // 領域の端に近い行は薄くして切れ目を目立たせない。
            float centerY = blockTop + heights[i] / 2f;
            double edge = Math.min(centerY - areaTop, areaBottom - centerY)
                    / Math.max(1f, (float) layout.lineHeight * 1.2f);
            double edgeFade = totalH <= areaH ? 1
                    : Math.max(0.15, Math.min(1, edge));
            int alpha;
            if (isCurrent) alpha = 255;
            else if (current >= 0 && i < current) alpha = 96;   // 既唱
            else if (current >= 0 && i == current + 1) alpha = 190;
            else alpha = 140;
            alpha = (int) Math.round(alpha * edgeFade);
            List<String> parts = wrapped.get(i);
            float firstBaseline = centerY + size * 0.35f
                    - (parts.size() - 1) * size * 1.18f / 2f;
            if (isCurrent) {
                // 現在行の帯＋左のアクセントバーで置き場所を示す。
                Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
                band.setColor(withAlpha(scene.theme.accent,
                        onImage ? 70 : 46));
                float bandW = Math.min(maxW + size * 0.7f,
                        widest(textPaint(textColor, size, true), parts)
                                + size * 0.9f);
                canvas.drawRect(cx - bandW / 2f, blockTop + 2f,
                        cx + bandW / 2f, blockTop + heights[i] - 2f, band);
                band.setColor(withAlpha(accentColor, 255));
                canvas.drawRect(cx - bandW / 2f, blockTop + 2f,
                        cx - bandW / 2f + Math.max(4f, size * 0.09f),
                        blockTop + heights[i] - 2f, band);
            }
            paint.setTextSize(size);
            paint.setTypeface(isCurrent
                    ? Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    : Typeface.DEFAULT);
            paint.setColor(withAlpha(isCurrent ? accentColor : textColor,
                    alpha));
            for (int p = 0; p < parts.size(); p++) {
                String part = parts.get(p);
                float baseline = firstBaseline + p * size * 1.18f;
                if (onImage) {
                    Paint stroke = new Paint(paint);
                    stroke.setStyle(Paint.Style.STROKE);
                    stroke.setStrokeJoin(Paint.Join.ROUND);
                    stroke.setStrokeWidth(size * 0.10f);
                    stroke.setColor(Color.argb(
                            Math.min(220, alpha + 60), 12, 12, 16));
                    canvas.drawText(part, cx, baseline, stroke);
                }
                canvas.drawText(part, cx, baseline, paint);
            }
        }
        canvas.restore();
        if (!thumbnail) {
            drawProgress(canvas, scene, width, height, progress);
        }
    }

    /**
     * 文字PV: フレーズごとに文字が大きく現れる。出現アニメーションは
     * フレーズ番号でフェード／スライド／拡大／1文字ずつを切り替え、
     * 文字サイズはフレーズ長で自動調整する。字幕タイミング
     * （scene.lyrics）で駆動し、間奏では直前フレーズを保持する。
     */
    private static void drawTextPv(Canvas canvas, Scene scene, int width,
                                   int height, double timeSec,
                                   double progress, boolean thumbnail,
                                   boolean portrait, boolean landscape) {
        // 背景: アクセント連動のグラデーション＋大きな円。
        // フレーズごとに円の位置と濃さが変わる。
        int phraseForBg = thumbnail ? 0
                : Math.max(0, UtaiteFlow.textPvPhraseIndex(scene.lyrics,
                        timeSec));
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setDither(true);
        int accent = scene.theme.accent;
        bg.setShader(new LinearGradient(0, 0, width, height,
                withAlpha(accent, scene.theme.dark ? 64 : 40),
                withAlpha(accent, 0), Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, width, height, bg);
        bg.setShader(null);
        float discR = Math.min(width, height) * 0.46f;
        float[] discX = {0.86f, 0.10f, 0.80f, 0.16f};
        float[] discY = {0.20f, 0.78f, 0.82f, 0.16f};
        int slot = Math.floorMod(phraseForBg, 4);
        bg.setColor(withAlpha(accent, scene.theme.dark ? 52 : 34));
        canvas.drawCircle(width * discX[slot], height * discY[slot],
                discR, bg);
        drawFaintCharacter(canvas, scene, width, height, timeSec, 72);

        if (scene.lyrics == null || scene.lyrics.isEmpty()) {
            drawNoLyrics(canvas, scene, width, height, progress, portrait);
            if (!thumbnail) {
                drawProgress(canvas, scene, width, height, progress);
            }
            return;
        }
        if (landscape) {
            drawCornerTitle(canvas, scene, width, height);
        } else if (!thumbnail) {
            drawTitle(canvas, scene, width, height,
                    portrait ? 0.175f : 0.105f, portrait ? 52f : 56f);
        }
        int idx = thumbnail
                ? UtaiteFlow.representativePhraseIndex(scene.lyrics)
                : UtaiteFlow.textPvPhraseIndex(scene.lyrics, timeSec);
        if (idx < 0) {
            // 最初のフレーズより前は曲名と波形で待つ。
            drawNoLyrics(canvas, scene, width, height, progress, portrait);
            if (!thumbnail) {
                drawProgress(canvas, scene, width, height, progress);
            }
            return;
        }
        UtaiteFlow.LyricLine line = scene.lyrics.get(idx);
        boolean holding = !thumbnail && timeSec >= line.endSec;
        UtaiteFlow.TextPvLayout layout = UtaiteFlow.textPvLayout(
                line.text, width, height, idx);
        float size = (float) layout.size;
        float maxW = (float) layout.maxWidth;
        Paint paint = textPaint(Color.WHITE, size, true);
        List<String> parts = UtaiteFlow.wrapLyric(line.text, maxW / size,
                layout.maxLines);
        if (parts.isEmpty()) parts.add(line.text);
        while (size > layout.size * 0.72f && widest(paint, parts) > maxW) {
            size *= 0.94f;
            paint.setTextSize(size);
            parts = UtaiteFlow.wrapLyric(line.text, maxW / size,
                    layout.maxLines);
        }

        // 出現の進み具合。短いフレーズでも最低限の時間で出す。
        double lineDur = Math.max(0.2, line.endSec - line.startSec);
        double animDur = Math.min(0.65, Math.max(0.28, lineDur * 0.4));
        double anim = thumbnail ? 1
                : Math.max(0, Math.min(1,
                        (timeSec - line.startSec) / animDur));
        double eased = easeOutCubic(anim);
        // 次フレーズ直前で少し引いて切り替えを滑らかにする。
        double exitFade = 1;
        if (!thumbnail && idx + 1 < scene.lyrics.size()) {
            double nextStart = scene.lyrics.get(idx + 1).startSec;
            if (timeSec > nextStart - 0.16 && timeSec < nextStart) {
                exitFade = 0.35 + 0.65 * (nextStart - timeSec) / 0.16;
            }
        }
        double alphaMul = (holding ? 0.55 : 1) * exitFade;

        boolean onImage = scene.bgImage != null;
        boolean accentPhrase = Math.floorMod(idx, 4) == 2;
        int color = accentPhrase
                ? (onImage || scene.theme.dark
                        ? scene.theme.panelAccent : scene.theme.accentDark)
                : (onImage ? Color.WHITE : scene.theme.text);
        float cx = width * (float) layout.centerXFrac;
        float centerY = height * (float) layout.centerYFrac;
        float lineH = size * 1.18f;
        float firstBaseline = centerY + size * 0.35f
                - (parts.size() - 1) * lineH / 2f;

        canvas.save();
        float dx = 0;
        float dy = 0;
        float scale = 1f;
        double alpha = alphaMul;
        int revealChars = Integer.MAX_VALUE;
        switch (layout.effect) {
            case UtaiteFlow.TEXT_PV_SLIDE:
                dx = (float) ((1 - eased) * width * 0.14
                        * (idx % 2 == 0 ? 1 : -1));
                alpha *= 0.25 + 0.75 * eased;
                break;
            case UtaiteFlow.TEXT_PV_SCALE: {
                // 少し行き過ぎて戻る拡大。
                double back = 1 + 2.2 * Math.pow(anim - 1, 3)
                        + 1.2 * Math.pow(anim - 1, 2);
                scale = (float) (0.68 + 0.32 * Math.min(1.06, back));
                alpha *= Math.min(1, anim * 1.6);
                break;
            }
            case UtaiteFlow.TEXT_PV_TYPEWRITER: {
                int total = 0;
                for (String part : parts) total += part.length();
                double typeDur = Math.min(lineDur * 0.75,
                        Math.max(0.3, total * 0.085));
                double f = thumbnail ? 1 : Math.max(0, Math.min(1,
                        (timeSec - line.startSec) / typeDur));
                revealChars = (int) Math.ceil(f * total);
                break;
            }
            case UtaiteFlow.TEXT_PV_FADE:
            default:
                dy = (float) ((1 - eased) * height * 0.025);
                alpha *= eased;
                break;
        }
        canvas.translate(cx + dx, centerY + dy);
        canvas.scale(scale, scale);
        canvas.translate(-cx, -centerY);
        paint.setColor(withAlpha(color,
                (int) Math.round(255 * Math.max(0, Math.min(1, alpha)))));
        int shown = 0;
        for (int p = 0; p < parts.size(); p++) {
            String part = parts.get(p);
            if (shown >= revealChars) break;
            String visible = part.substring(0,
                    Math.min(part.length(), revealChars - shown));
            shown += part.length();
            float baseline = firstBaseline + p * lineH;
            // 1文字ずつ表示中も行の置き場所が動かないよう、
            // 全文の幅で左端を決めて左揃えで描く。
            if (layout.effect == UtaiteFlow.TEXT_PV_TYPEWRITER
                    && visible.length() < part.length()) {
                Paint left = new Paint(paint);
                left.setTextAlign(Paint.Align.LEFT);
                float leftX = cx - paint.measureText(part) / 2f;
                if (onImage) {
                    Paint stroke = new Paint(left);
                    stroke.setStyle(Paint.Style.STROKE);
                    stroke.setStrokeJoin(Paint.Join.ROUND);
                    stroke.setStrokeWidth(size * 0.09f);
                    stroke.setColor(Color.argb(210, 12, 12, 16));
                    canvas.drawText(visible, leftX, baseline, stroke);
                }
                canvas.drawText(visible, leftX, baseline, left);
            } else {
                drawOutlined(canvas, visible, cx, baseline, paint,
                        onImage, 0.09f);
            }
        }
        // アクセントの罫が出現と一緒に伸びる。
        float ruleW = Math.min(maxW, widest(paint, parts))
                * (float) Math.max(0.08, eased);
        float ruleY = firstBaseline + (parts.size() - 1) * lineH
                + size * 0.34f;
        Paint rule = new Paint(Paint.ANTI_ALIAS_FLAG);
        rule.setColor(withAlpha(
                onImage || scene.theme.dark
                        ? scene.theme.panelAccent : scene.theme.accentDark,
                (int) Math.round(255 * alphaMul * Math.min(1, anim * 1.5))));
        canvas.drawRect(cx - ruleW / 2f, ruleY, cx + ruleW / 2f,
                ruleY + Math.max(5f, size * 0.055f), rule);
        canvas.restore();
        if (!thumbnail) {
            drawProgress(canvas, scene, width, height, progress);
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

    /**
     * ジャケット風: 正方形アートが主役（分析: 横型は画面高55-75%、
     * 縦型は画面幅72-84%で上端15%より下）。字幕は下端へ寄せず
     * 安全領域内、縦型では次行を省いてアート・曲名と競わせない。
     */
    private static void drawJacket(Canvas canvas, Scene scene, int width,
                                   int height, double timeSec,
                                   double progress, boolean thumbnail,
                                   boolean landscape) {
        float u = Math.min(width, height) / 1080f;
        boolean portrait = height > width * 1.2f;
        boolean square = !landscape && !portrait;
        float art = landscape ? height * 0.72f
                : square ? width * 0.48f : width * 0.72f;
        float artX = landscape ? width * 0.045f
                : width * (portrait ? 0.45f : 0.5f) - art / 2f;
        float artY = height * (landscape ? 0.14f : square ? 0.04f : 0.155f);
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
            String pos = scene.characterPosition;
            scene.characterPosition = "bottom";
            drawCharacterIn(canvas, scene, artRect, timeSec, 0.96f);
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
                canvas.drawText(lines.get(i), artRect.centerX(),
                        first + i * lineH, tp);
            }
            paint.setColor(scene.theme.accent);
            canvas.drawRect(artRect.centerX() - 60f * u,
                    artRect.bottom - 54f * u, artRect.centerX() + 60f * u,
                    artRect.bottom - 44f * u, paint);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2f, 3f * u));
        paint.setColor(scene.theme.hairline);
        canvas.drawRect(artRect, paint);
        paint.setStyle(Paint.Style.FILL);

        boolean hasLyrics = scene.lyrics != null && !scene.lyrics.isEmpty();
        float titleCx = landscape ? (artRect.right + width) / 2f
                : width * (portrait ? 0.45f : 0.5f);
        float titleY = landscape ? height * 0.30f
                : artRect.bottom + (portrait ? 84f : 80f) * u;
        String title = scene.title == null ? "" : scene.title.trim();
        if (!title.isEmpty()) {
            Paint tp = textPaint(scene.theme.text,
                    (thumbnail ? 92f : 64f) * u, true);
            shrink(tp, title, landscape
                    ? width - artRect.right - 90f * u
                    : width * (portrait ? 0.76f : 0.86f), 32f * u);
            List<String> lines = wrap(tp, title, landscape
                    ? width - artRect.right - 90f * u
                    : width * (portrait ? 0.76f : 0.86f), 1);
            if (!lines.isEmpty()) {
                canvas.drawText(lines.get(0), titleCx, titleY, tp);
            }
        }
        if (landscape) {
            drawSideBars(canvas, scene, artRect.right + 50f * u,
                    width - 50f * u, height * 0.50f, height * 0.12f,
                    progress);
            if (!thumbnail) {
                // 字幕は右カラム内へ（アートに重ねない）。
                drawSubtitle(canvas, scene, width, height, timeSec, false,
                        true, titleCx / width,
                        width - artRect.right - 80f * u);
            }
        } else if (!hasLyrics || thumbnail) {
            float barsMid = Math.min(height * 0.80f, titleY + 110f * u);
            drawWaveBars(canvas, scene, width, height, barsMid,
                    height * 0.06f, progress);
        } else {
            drawSubtitle(canvas, scene, width, height, timeSec, false,
                    !portrait, 0, 0);
        }
        if (!thumbnail) {
            drawProgress(canvas, scene, width, height, progress);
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
        float peakMax = 0;
        for (float v : peaks) peakMax = Math.max(peakMax, v);
        float peakScale = peakMax > 0.05f
                ? Math.min(3f, 0.95f / peakMax) : 1f;
        float slot = (right - left) / peaks.length;
        float barW = Math.max(3f, slot * 0.72f);
        RectF rect = new RectF();
        for (int i = 0; i < peaks.length; i++) {
            float frac = (i + 0.5f) / peaks.length;
            paint.setColor(frac <= progress ? scene.theme.panelAccent
                    : Color.argb(110, 255, 255, 255));
            float barH = Math.max(8f * u,
                    Math.min(1f, peaks[i] * peakScale) * maxBarH);
            float x = left + slot * i + (slot - barW) / 2f;
            rect.set(x, midY - barH / 2f, x + barW, midY + barH / 2f);
            canvas.drawRect(rect, paint);
        }
    }

    // ------------------------------------------------------------- character

    private static void drawCharacterIn(Canvas canvas, Scene scene,
                                        RectF area, double timeSec,
                                        double heightFrac) {
        drawCharacterIn(canvas, scene, area, timeSec, heightFrac, 255);
    }

    /** @param alpha 255未満なら薄く敷く（影・縁取りは省略）。 */
    private static void drawCharacterIn(Canvas canvas, Scene scene,
                                        RectF area, double timeSec,
                                        double heightFrac, int alpha) {
        Bitmap base = scene.character;
        if (base == null) return;
        float frameAspect = area.width() / Math.max(1f, area.height());
        double imgAspect = base.getWidth() / (double) base.getHeight();
        double[] r = UtaiteFlow.characterRect(scene.characterPosition,
                scene.characterScale, imgAspect, frameAspect, heightFrac);
        RectF rect = new RectF(
                area.left + (float) r[0] * area.width(),
                area.top + (float) r[1] * area.height(),
                area.left + (float) r[2] * area.width(),
                area.top + (float) r[3] * area.height());
        rect.offset((float) scene.characterOffsetX * area.width(),
                (float) scene.characterOffsetY * area.height());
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
        paint.setAlpha(Math.max(0, Math.min(255, alpha)));
        if (alpha >= 255 && scene.characterShadow) {
            Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            shadowPaint.setFilterBitmap(true);
            shadowPaint.setColorFilter(new PorterDuffColorFilter(
                    Color.argb(110, 0, 0, 0), PorterDuff.Mode.SRC_IN));
            RectF sr = new RectF(rect);
            sr.offset(10f * u, 14f * u);
            drawCharacterBitmap(canvas, drawBmp, sr, scene, shadowPaint);
        }
        if (alpha >= 255 && scene.characterOutline) {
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
        drawCharacterBitmap(canvas, drawBmp, rect, scene, paint, alpha);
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
        drawCharacterBitmap(canvas, bmp, rect, scene, paint, 255);
    }

    private static void drawCharacterBitmap(Canvas canvas, Bitmap bmp,
                                            RectF rect, Scene scene,
                                            Paint paint, int alpha) {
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
            ring.setColor(withAlpha(scene.theme.accent, alpha));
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
