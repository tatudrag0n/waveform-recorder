package com.mct.waverec;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Typeface;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;

import java.util.Random;

/**
 * Material (質感) helpers, v2.4.1: the v2.4.0 surfaces were all flat
 * single-color fills. This builds texture out of light and shade only —
 * no new hues. Vertical gradients (light from above), a fine grain tile
 * on dark surfaces, top-edge highlights and soft shadows reserved for
 * elements treated as physical objects (primary button, waveform panel,
 * record button), inset grooves for inputs and sliders.
 *
 * Derivation clamp rules (so derived shades never drift into dark-navy
 * or warm-cream): hue is fixed, saturation is capped and near-neutral
 * colors stay neutral, and value stays inside a fixed range. Gradients
 * are dithered and the panel gradient carries grain, so OLED banding
 * does not show.
 */
public final class Material {

    private Material() {}

    // ------------------------------------------------------------------
    // Color derivation with clamps
    // ------------------------------------------------------------------

    /**
     * Shift a color's brightness by deltaV in HSV value space.
     * Hue fixed; saturation capped at 0.85 and forced to 0 for
     * near-neutral colors (they stay neutral gray, never tinted);
     * value clamped to [0.02, 0.99].
     */
    public static int shift(int color, float deltaV) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        if (hsv[1] < 0.08f) hsv[1] = 0f;              // neutral stays neutral
        hsv[1] = Math.min(hsv[1], 0.85f);             // saturation cap
        hsv[2] = Math.max(0.02f, Math.min(0.99f, hsv[2] + deltaV));
        return Color.HSVToColor(Color.alpha(color), hsv);
    }

    public static int alpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color),
                Color.blue(color));
    }

    // ------------------------------------------------------------------
    // Gradient surfaces
    // ------------------------------------------------------------------

    /** Vertical (light-from-above) gradient with optional 1px frame. */
    public static GradientDrawable gradient(int top, int bottom,
                                            int radiusPx, int strokeColor,
                                            int strokePx) {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, bottom});
        d.setCornerRadius(radiusPx);
        d.setDither(true);
        if (strokePx > 0) d.setStroke(strokePx, strokeColor);
        return d;
    }

    /**
     * A physical-object surface: soft shadow strip at the bottom,
     * gradient body, and a thin highlight along the top inner edge.
     * Reserved for primary buttons (and, via custom draw, the record
     * button / panel). Secondary surfaces use plain gradients so the
     * whole UI does not turn into neumorphism.
     */
    public static Drawable raised(int top, int bottom, int strokeColor,
                                  int radiusPx, int highlightColor,
                                  int shadowAlpha, int shadowDyPx) {
        GradientDrawable shadow = new GradientDrawable();
        shadow.setColor(Color.argb(shadowAlpha, 0, 0, 0));
        shadow.setCornerRadius(radiusPx);
        GradientDrawable body = gradient(top, bottom, radiusPx,
                strokeColor, Math.max(1, radiusPx / 2));
        Drawable highlight = new EdgeLineDrawable(highlightColor, true);
        LayerDrawable layers = new LayerDrawable(
                new Drawable[]{shadow, body, highlight});
        layers.setLayerInset(0, 0, shadowDyPx, 0, 0);
        layers.setLayerInset(1, 0, 0, 0, shadowDyPx);
        layers.setLayerInset(2, radiusPx, 0, radiusPx, shadowDyPx);
        return layers;
    }

    /**
     * An inset surface (input field, slider groove): darker at the top,
     * lighter at the bottom, with a soft inner shadow line along the
     * top edge so it reads as carved into the ground.
     */
    public static Drawable inset(int top, int bottom, int strokeColor,
                                 int radiusPx, int innerShadowColor) {
        GradientDrawable body = gradient(top, bottom, radiusPx,
                strokeColor, Math.max(1, radiusPx / 2));
        Drawable shadow = new EdgeLineDrawable(innerShadowColor, true);
        Drawable light = new EdgeLineDrawable(
                Color.argb(90, 255, 255, 255), false);
        LayerDrawable layers = new LayerDrawable(
                new Drawable[]{body, shadow, light});
        layers.setLayerInset(1, radiusPx, 0, radiusPx, 0);
        layers.setLayerInset(2, radiusPx, 0, radiusPx, 0);
        return layers;
    }

    /** A 1px line hugging the top (or bottom) inner edge of its bounds. */
    static final class EdgeLineDrawable extends Drawable {
        private final Paint paint = new Paint();
        private final boolean top;

        EdgeLineDrawable(int color, boolean top) {
            paint.setColor(color);
            this.top = top;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (top) {
                canvas.drawRect(b.left, b.top + 1, b.right, b.top + 2, paint);
            } else {
                canvas.drawRect(b.left, b.bottom - 2, b.right,
                        b.bottom - 1, paint);
            }
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter f) {
            paint.setColorFilter(f);
        }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ------------------------------------------------------------------
    // Molded-resin grain (v2.8.1 material pass)
    //
    // Real matte resin (VDI-style mold texture) is not uniform pixel
    // noise: it is a field of tiny domes and valleys of varying size,
    // lit from one direction, so each bump has a bright slope and a
    // dark slope. The tile below is generated once from a heightfield
    // of wrapped (seamless) domes at three scales — fine pebble grain,
    // coarser orange-peel, and very low large undulation for molding
    // unevenness — then shaded by the height gradient against a fixed
    // light from the upper left. Valleys also darken slightly
    // (cavity shading). Up close the pebbles read; from normal
    // distance they average out to a uniform matte, which is the
    // point. 512px tile so the repeat does not show on a phone-width
    // chassis, and each surface offsets the tile by a hash of its
    // position so neighbouring parts do not share the same pattern.
    // ------------------------------------------------------------------

    private static Bitmap grainTile;
    private static Paint grainPaint;
    private static final android.graphics.Matrix grainMatrix =
            new android.graphics.Matrix();

    private static Paint grainPaint(int alpha) {
        if (grainTile == null) {
            final int size = 512;
            float[] h = new float[size * size];
            Random random = new Random(0x5EEDL);
            // Domes at three scales. Wrapped coordinates keep the
            // tile seamless; amplitude falls as radius grows for the
            // large undulation so it stays a sheen change, not lumps.
            addDomes(h, size, random, 17000, 1.0f, 2.8f, 0.34f, 0.78f);
            addDomes(h, size, random, 1000, 3.0f, 6.5f, 0.18f, 0.42f);
            addDomes(h, size, random, 90, 34f, 96f, 0.10f, 0.30f);
            // A few shallow pits, as molded texture has.
            addDomes(h, size, random, 800, 1.2f, 3f, -0.38f, -0.16f);
            int[] pixels = new int[size * size];
            for (int y = 0; y < size; y++) {
                int yUp = ((y - 1 + size) % size) * size;
                int yDn = ((y + 1) % size) * size;
                int yMid = y * size;
                for (int x = 0; x < size; x++) {
                    int xL = (x - 1 + size) % size;
                    int xR = (x + 1) % size;
                    float gx = h[yMid + xR] - h[yMid + xL];
                    float gy = h[yDn + x] - h[yUp + x];
                    // Light from upper left; slopes facing it brighten.
                    float shade = gx * 0.42f + gy * 0.68f
                            + h[yMid + x] * 0.10f;
                    // Micro roughness on top of the pebble shading.
                    shade += (random.nextFloat() - 0.5f) * 0.06f;
                    float mag = Math.min(1f, Math.abs(shade) * 0.92f);
                    int a = Math.round(mag * 104f);
                    pixels[yMid + x] = shade >= 0
                            ? Color.argb(a, 255, 255, 255)
                            : Color.argb(a, 0, 0, 0);
                }
            }
            grainTile = Bitmap.createBitmap(size, size,
                    Bitmap.Config.ARGB_8888);
            grainTile.setPixels(pixels, 0, size, 0, 0, size, size);
            grainPaint = new Paint();
            grainPaint.setShader(new BitmapShader(grainTile,
                    Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
        }
        grainPaint.setAlpha(alpha);
        return grainPaint;
    }

    /** Add {@code count} seamless cosine domes into the heightfield. */
    private static void addDomes(float[] h, int size, Random random,
                                 int count, float rMin, float rMax,
                                 float aMin, float aMax) {
        for (int i = 0; i < count; i++) {
            float cx = random.nextFloat() * size;
            float cy = random.nextFloat() * size;
            float r = rMin + random.nextFloat() * (rMax - rMin);
            float amp = aMin + random.nextFloat() * (aMax - aMin);
            int x0 = (int) Math.floor(cx - r);
            int x1 = (int) Math.ceil(cx + r);
            int y0 = (int) Math.floor(cy - r);
            int y1 = (int) Math.ceil(cy + r);
            for (int yy = y0; yy <= y1; yy++) {
                float dy = yy + 0.5f - cy;
                int wy = ((yy % size) + size) % size;
                for (int xx = x0; xx <= x1; xx++) {
                    float dx = xx + 0.5f - cx;
                    float d2 = (dx * dx + dy * dy) / (r * r);
                    if (d2 >= 1f) continue;
                    float fall = 0.5f + 0.5f
                            * (float) Math.cos(Math.sqrt(d2) * Math.PI);
                    int wx = ((xx % size) + size) % size;
                    h[wy * size + wx] += amp * fall;
                }
            }
        }
    }

    /** Fill a rounded rect with tiled molded grain at the given strength. */
    public static void drawGrain(Canvas canvas, RectF rect, float radius,
                                 int alpha) {
        Paint paint = grainPaint(alpha);
        // Offset per surface so parts do not share one stamped pattern.
        int hash = (int) (rect.left * 31 + rect.top * 17
                + rect.width() * 7 + rect.height() * 13);
        grainMatrix.setTranslate(-(hash & 0x1FF), -((hash >> 9) & 0x1FF));
        paint.getShader().setLocalMatrix(grainMatrix);
        Path clip = new Path();
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clip);
        canvas.drawRect(rect, paint);
        canvas.restore();
    }

    /**
     * Tight contact shadow (ambient occlusion) hugging a part's edge:
     * darkest right at the contact line, gone within a few dp. This is
     * what seats a key or bezel into the chassis; a broad soft drop
     * shadow makes parts look like stickers instead.
     */
    static void drawContactShadow(Canvas canvas, RectF rect, float radius,
                                  float density, int strength) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setStyle(Paint.Style.STROKE);
        for (int i = 0; i < 3; i++) {
            float inset = -density * (0.5f + i * 1.1f);
            RectF r = new RectF(rect.left + inset, rect.top + inset,
                    rect.right - inset, rect.bottom - inset);
            paint.setStrokeWidth(density * 1.6f);
            paint.setColor(Color.argb(
                    Math.round(strength * (1f - i * 0.34f)), 0, 0, 0));
            canvas.drawRoundRect(r, radius - inset, radius - inset, paint);
        }
    }

    // ------------------------------------------------------------------
    // Matte-black studio panel (waveform / pitch graph)
    // ------------------------------------------------------------------

    private static int cachedPanelTop;
    private static int cachedPanelBottom;
    private static float cachedPanelHeight = -1f;
    private static Paint cachedPanelPaint;

    /**
     * Draw the panel body: vertical gradient (lighter matte top,
     * near-black bottom), fine grain, inner top highlight, darkened
     * bottom edge, hairline frame. The gradient shader is cached by
     * height + colors so per-frame redraws stay cheap.
     */
    public static void drawPanel(Canvas canvas, RectF rect, float radius,
                                 Themes.Theme theme, float density) {
        int top = shift(theme.panel, 0.075f);     // #141414 -> ~#272727
        int bottom = shift(theme.panel, -0.03f);  // -> ~#0D0D0D
        float height = rect.height();
        if (cachedPanelPaint == null || cachedPanelTop != top
                || cachedPanelBottom != bottom
                || cachedPanelHeight != height) {
            cachedPanelTop = top;
            cachedPanelBottom = bottom;
            cachedPanelHeight = height;
            cachedPanelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            cachedPanelPaint.setDither(true);
            cachedPanelPaint.setShader(new LinearGradient(
                    0, rect.top, 0, rect.bottom, top, bottom,
                    Shader.TileMode.CLAMP));
        }
        canvas.drawRoundRect(rect, radius, radius, cachedPanelPaint);
        // Matte grain over the dark surface (also breaks gradient bands).
        drawGrain(canvas, rect, radius, 64);
        Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Inner top highlight: light catching the panel's top edge.
        edge.setColor(Color.argb(64, 255, 255, 255));
        canvas.drawRect(rect.left + radius, rect.top + density,
                rect.right - radius, rect.top + density + Math.max(1f, density),
                edge);
        // Bottom edge settles into shadow.
        edge.setColor(Color.argb(120, 0, 0, 0));
        canvas.drawRect(rect.left + radius, rect.bottom - density * 2,
                rect.right - radius, rect.bottom - density, edge);
        // Hairline frame separates the panel from a dark background.
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(1f, density));
        edge.setColor(alpha(theme.bezelSilk, 110));
        RectF frame = new RectF(rect.left + density / 2f,
                rect.top + density / 2f, rect.right - density / 2f,
                rect.bottom - density / 2f);
        canvas.drawRoundRect(frame, radius, radius, edge);
    }

    // ------------------------------------------------------------------
    // Record button and slider thumb (small physical objects)
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // Gadget hardware (v2.5.0): chassis faceplate, screws, physical keys,
    // toggle switches, LED selectors, fader caps, LCD bezel, mic grille.
    // The device is a real recorder (Zoom / SONY PCM / Braun lineage):
    // a matte chassis, a bezelled LCD held by screws, keycaps with side
    // walls that sink when pressed, silk-printed labels, LEDs.
    // ------------------------------------------------------------------

    /** Chassis faceplate resin color: the colorway's body color. */
    public static int chassisColor(Themes.Theme theme) {
        return theme.chassis;
    }


    /**
     * Metal faceplate sheen: a broad diagonal light band with a
     * darker fall-off either side, the way brushed silver / champagne
     * gold answers light. Resin bases keep the gentler single sheen
     * drawn inline. Warm tint for gold, neutral for silver.
     */
    private static void drawMetalSheen(Canvas canvas, RectF r,
                                       Themes.Theme theme) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        int hiR = theme.metalWarm ? 255 : 255;
        int hiG = theme.metalWarm ? 242 : 255;
        int hiB = theme.metalWarm ? 214 : 255;
        paint.setShader(new LinearGradient(r.left, r.top,
                r.right, r.bottom,
                new int[]{Color.argb(18, 0, 0, 0),
                        Color.argb(64, hiR, hiG, hiB),
                        Color.argb(10, 255, 255, 255),
                        Color.argb(46, 0, 0, 0),
                        Color.argb(30, hiR, hiG, hiB),
                        Color.argb(26, 0, 0, 0)},
                new float[]{0f, 0.28f, 0.46f, 0.66f, 0.86f, 1f},
                Shader.TileMode.CLAMP));
        paint.setDither(true);
        canvas.drawRect(r, paint);
        paint.setShader(null);
    }

    /**
     * Full-screen chassis: matte gradient, fine grain, side walls in
     * shade, a seam line inset from each edge, top edge light. The
     * whole UI sits on this plate; nothing floats on flat white.
     */
    public static Drawable chassis(final Themes.Theme theme,
                                   final float density) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                int top = shift(chassisColor(theme), 0.035f);
                int bottom = shift(chassisColor(theme), -0.045f);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, b.top, 0, b.bottom,
                        top, bottom, Shader.TileMode.CLAMP));
                paint.setDither(true);
                canvas.drawRect(b, paint);
                paint.setShader(null);
                drawGrain(canvas, new RectF(b), 0, theme.dark ? 134 : 118);
                if (theme.metal) drawMetalSheen(canvas, new RectF(b), theme);
                // Broad diagonal sheen: light raking across the plate
                // from the upper left, so the resin answers the light
                // instead of reading as a flat vertical gradient.
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(b.left, b.top,
                        b.right, b.bottom,
                        new int[]{Color.argb(theme.dark ? 30 : 34,
                                        255, 255, 255),
                                Color.TRANSPARENT,
                                Color.argb(theme.dark ? 44 : 30, 0, 0, 0)},
                        new float[]{0f, 0.45f, 1f},
                        Shader.TileMode.CLAMP));
                canvas.drawRect(b, paint);
                paint.setShader(null);
                // Side walls: the plate has thickness, light falls off.
                float wall = density * 7;
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(b.left, 0, b.left + wall,
                        0, Color.argb(theme.dark ? 90 : 42, 0, 0, 0),
                        Color.TRANSPARENT, Shader.TileMode.CLAMP));
                canvas.drawRect(b.left, b.top, b.left + wall, b.bottom, paint);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(b.right, 0, b.right - wall,
                        0, Color.argb(theme.dark ? 90 : 42, 0, 0, 0),
                        Color.TRANSPARENT, Shader.TileMode.CLAMP));
                canvas.drawRect(b.right - wall, b.top, b.right, b.bottom, paint);
                paint.setShader(null);
                // Seam where the faceplate meets the shell, both sides.
                float seam = density * 9;
                paint.setColor(Color.argb(theme.dark ? 110 : 52, 0, 0, 0));
                canvas.drawRect(b.left + seam, b.top, b.left + seam + 1,
                        b.bottom, paint);
                canvas.drawRect(b.right - seam - 1, b.top, b.right - seam,
                        b.bottom, paint);
                paint.setColor(Color.argb(theme.dark ? 40 : 120, 255, 255, 255));
                canvas.drawRect(b.left + seam + 1, b.top, b.left + seam + 2,
                        b.bottom, paint);
                canvas.drawRect(b.right - seam, b.top, b.right - seam + 1,
                        b.bottom, paint);
                // Mould step: the faceplate sits proud of the shell, so
                // its edge casts a soft shadow just inside the seam.
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(b.left + seam, 0,
                        b.left + seam + density * 5, 0,
                        Color.argb(theme.dark ? 70 : 40, 0, 0, 0),
                        Color.TRANSPARENT, Shader.TileMode.CLAMP));
                canvas.drawRect(b.left + seam, b.top,
                        b.left + seam + density * 5, b.bottom, paint);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(b.right - seam, 0,
                        b.right - seam - density * 5, 0,
                        Color.argb(theme.dark ? 70 : 40, 0, 0, 0),
                        Color.TRANSPARENT, Shader.TileMode.CLAMP));
                canvas.drawRect(b.right - seam - density * 5, b.top,
                        b.right - seam, b.bottom, paint);
                paint.setShader(null);
            }

            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() { return PixelFormat.OPAQUE; }
        };
    }

    /** A raised faceplate panel (overlay sheet, cards) with grain. */
    public static Drawable faceplate(final Themes.Theme theme,
                                     final float density, final float radius) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                RectF r = new RectF(b.left, b.top, b.right,
                        b.bottom - density * 3);
                // Shadow the plate casts on the chassis.
                paint.setShader(null);
                paint.setColor(Color.argb(theme.dark ? 120 : 46, 0, 0, 0));
                canvas.drawRoundRect(new RectF(r.left, r.top + density * 3,
                        r.right, r.bottom + density * 3), radius, radius, paint);
                int top = shift(chassisColor(theme), 0.045f);
                int bottom = shift(chassisColor(theme), -0.03f);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, r.top, 0, r.bottom,
                        top, bottom, Shader.TileMode.CLAMP));
                paint.setDither(true);
                canvas.drawRoundRect(r, radius, radius, paint);
                paint.setShader(null);
                drawGrain(canvas, r, radius, theme.dark ? 124 : 108);
                if (theme.metal) {
                    canvas.save();
                    Path plateClip = new Path();
                    plateClip.addRoundRect(r, radius, radius,
                            Path.Direction.CW);
                    canvas.clipPath(plateClip);
                    drawMetalSheen(canvas, r, theme);
                    canvas.restore();
                }
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, density));
                paint.setColor(shift(chassisColor(theme),
                        theme.dark ? 0.10f : -0.14f));
                canvas.drawRoundRect(r, radius, radius, paint);
                paint.setStyle(Paint.Style.FILL);
                // Top edge light.
                paint.setColor(Color.argb(theme.dark ? 52 : 130, 255, 255, 255));
                canvas.drawRect(r.left + radius, r.top + density,
                        r.right - radius, r.top + density * 2, paint);
            }

            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /** Phillips screw: brushed metal head in a countersink, cross recess. */
    public static void drawScrew(Canvas canvas, float cx, float cy, float r,
                                 Themes.Theme theme, float angleDeg) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Countersink: dark ring sunk into the plate, light on its lower lip.
        paint.setColor(Color.argb(theme.dark ? 150 : 92, 0, 0, 0));
        canvas.drawCircle(cx, cy + r * 0.16f, r * 1.28f, paint);
        paint.setColor(Color.argb(theme.dark ? 46 : 130, 255, 255, 255));
        canvas.drawArc(new RectF(cx - r * 1.28f, cy - r * 1.28f + r * 0.16f,
                cx + r * 1.28f, cy + r * 1.28f + r * 0.16f),
                25f, 130f, false, paint);
        // Cast shadow of the head itself.
        paint.setColor(Color.argb(theme.dark ? 130 : 70, 0, 0, 0));
        canvas.drawCircle(cx, cy + r * 0.22f, r, paint);
        // Brushed metal head: diagonal light falloff.
        int hi = theme.dark ? Color.rgb(168, 168, 174)
                : Color.rgb(238, 238, 242);
        int mid = theme.dark ? Color.rgb(112, 112, 118)
                : Color.rgb(188, 188, 194);
        int lo = theme.dark ? Color.rgb(62, 62, 68)
                : Color.rgb(128, 128, 136);
        paint.setAlpha(255);
        paint.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r,
                new int[]{hi, mid, lo}, new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r, paint);
        paint.setShader(null);
        // Domed head: soft specular pool toward the light.
        paint.setAlpha(255);
        paint.setShader(new RadialGradient(cx - r * 0.34f, cy - r * 0.38f,
                r * 1.25f, Color.argb(96, 255, 255, 255),
                Color.TRANSPARENT, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r, paint);
        paint.setShader(null);
        // Anisotropic brushing: many thin arcs at uneven angles and
        // strengths, the way a turned screw head catches light.
        paint.setStyle(Paint.Style.STROKE);
        java.util.Random brush = new java.util.Random(
                (long) (angleDeg * 131 + r * 17));
        for (int i = 0; i < 26; i++) {
            float rr = r * (0.18f + brush.nextFloat() * 0.76f);
            float start = brush.nextFloat() * 360f;
            float sweep = 40f + brush.nextFloat() * 150f;
            paint.setStrokeWidth(Math.max(1f, r * 0.045f));
            boolean bright = brush.nextBoolean();
            paint.setColor(Color.argb(
                    18 + brush.nextInt(40),
                    bright ? 255 : 0, bright ? 255 : 0, bright ? 255 : 0));
            canvas.drawArc(new RectF(cx - rr, cy - rr, cx + rr, cy + rr),
                    start, sweep, false, paint);
        }
        // Contact ring where the head seats into the countersink.
        paint.setStrokeWidth(Math.max(1f, r * 0.14f));
        paint.setColor(Color.argb(theme.dark ? 130 : 96, 0, 0, 0));
        canvas.drawCircle(cx, cy, r * 1.04f, paint);
        // Bevel: bright rim where light catches the chamfer (lower right),
        // dark rim opposite.
        paint.setStrokeWidth(Math.max(1f, r * 0.16f));
        paint.setColor(Color.argb(150, 255, 255, 255));
        canvas.drawArc(new RectF(cx - r + paint.getStrokeWidth() / 2f,
                cy - r + paint.getStrokeWidth() / 2f,
                cx + r - paint.getStrokeWidth() / 2f,
                cy + r - paint.getStrokeWidth() / 2f),
                15f, 140f, false, paint);
        paint.setColor(Color.argb(110, 0, 0, 0));
        canvas.drawArc(new RectF(cx - r + paint.getStrokeWidth() / 2f,
                cy - r + paint.getStrokeWidth() / 2f,
                cx + r - paint.getStrokeWidth() / 2f,
                cy + r - paint.getStrokeWidth() / 2f),
                195f, 140f, false, paint);
        paint.setStyle(Paint.Style.FILL);
        // Cross recess, rotated per screw so they do not look stamped.
        // Recess walls: dark inside, light lip on the lower edge of
        // each slot — that lip is what makes it read as depth.
        canvas.save();
        canvas.rotate(angleDeg, cx, cy);
        float slotW = r * 0.36f;
        float slotL = r * 1.36f;
        float lip = Math.max(1f, r * 0.12f);
        paint.setColor(Color.argb(120, 255, 255, 255));
        canvas.drawRect(cx - slotL / 2f, cy - slotW / 2f + lip,
                cx + slotL / 2f, cy + slotW / 2f + lip, paint);
        canvas.drawRect(cx - slotW / 2f, cy - slotL / 2f + lip,
                cx + slotW / 2f, cy + slotL / 2f + lip, paint);
        paint.setAlpha(255);
        paint.setShader(new LinearGradient(0, cy - slotL / 2f, 0,
                cy + slotL / 2f, Color.rgb(24, 24, 28),
                Color.rgb(58, 58, 64), Shader.TileMode.CLAMP));
        canvas.drawRect(cx - slotL / 2f, cy - slotW / 2f,
                cx + slotL / 2f, cy + slotW / 2f, paint);
        canvas.drawRect(cx - slotW / 2f, cy - slotL / 2f,
                cx + slotW / 2f, cy + slotL / 2f, paint);
        paint.setShader(null);
        // Inner shadow at the top wall of the horizontal slot.
        paint.setColor(Color.argb(150, 0, 0, 0));
        canvas.drawRect(cx - slotL / 2f, cy - slotW / 2f,
                cx + slotL / 2f, cy - slotW / 2f + lip, paint);
        canvas.restore();
        // Specular fleck on the head.
        paint.setColor(Color.argb(170, 255, 255, 255));
        canvas.drawCircle(cx - r * 0.40f, cy - r * 0.44f, r * 0.16f, paint);
    }

    /** Standalone screw as a view background (header / tab bar). */
    public static Drawable screw(final Themes.Theme theme,
                                 final float density, final float angle) {
        return new Drawable() {
            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                float r = Math.min(b.width(), b.height()) / 2f - density;
                drawScrew(canvas, b.exactCenterX(), b.exactCenterY(), r,
                        theme, angle);
            }

            @Override public int getIntrinsicWidth() {
                return Math.round(density * 14);
            }
            @Override public int getIntrinsicHeight() {
                return Math.round(density * 14);
            }
            @Override public void setAlpha(int a) {}
            @Override public void setColorFilter(ColorFilter f) {}
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /** LED in a recessed socket; lit state glows, idle is dark red. */
    public static void drawLed(Canvas canvas, float cx, float cy, float r,
                               boolean on, Themes.Theme theme) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Socket ring.
        paint.setColor(Color.argb(140, 0, 0, 0));
        canvas.drawCircle(cx, cy + r * 0.14f, r * 1.45f, paint);
        paint.setAlpha(255);
                paint.setShader(new LinearGradient(cx, cy - r * 1.45f, cx,
                cy + r * 1.45f, Color.rgb(70, 70, 76),
                Color.rgb(28, 28, 32), Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r * 1.45f, paint);
        paint.setShader(null);
        if (on) {
            // Glow halo, then the lit dome.
            paint.setAlpha(255);
                    paint.setShader(new RadialGradient(cx, cy, r * 3.2f,
                    Color.argb(120, 255, 60, 48), Color.TRANSPARENT,
                    Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, r * 3.2f, paint);
            paint.setAlpha(255);
                    paint.setShader(new RadialGradient(cx - r * 0.3f, cy - r * 0.35f,
                    r * 1.5f, Color.rgb(255, 138, 122),
                    Color.rgb(214, 32, 24), Shader.TileMode.CLAMP));
        } else {
            paint.setAlpha(255);
                    paint.setShader(new RadialGradient(cx - r * 0.3f, cy - r * 0.35f,
                    r * 1.5f, Color.rgb(112, 44, 42),
                    Color.rgb(62, 24, 24), Shader.TileMode.CLAMP));
        }
        canvas.drawCircle(cx, cy, r, paint);
        paint.setShader(null);
        paint.setColor(Color.argb(on ? 200 : 90, 255, 255, 255));
        canvas.drawCircle(cx - r * 0.34f, cy - r * 0.4f, r * 0.2f, paint);
    }

    public static Drawable led(final Themes.Theme theme, final boolean on,
                               final float density) {
        return new Drawable() {
            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                drawLed(canvas, b.exactCenterX(), b.exactCenterY(),
                        Math.min(b.width(), b.height()) * 0.30f, on, theme);
            }

            @Override public int getIntrinsicWidth() {
                return Math.round(density * 14);
            }
            @Override public int getIntrinsicHeight() {
                return Math.round(density * 14);
            }
            @Override public void setAlpha(int a) {}
            @Override public void setColorFilter(ColorFilter f) {}
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /**
     * Physical keycap: top face with a darker side wall below it.
     * Pressed state sinks the face (side wall shrinks); disabled keys
     * sit sunken and pale. kind: 0 secondary key, 1 primary (ink) key,
     * 2 active/selected ink key with a lit index line.
     */
    public static Drawable key(final Themes.Theme theme, final int kind,
                               final float density) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled},
                keyFace(theme, kind, density, false, false));
        states.addState(new int[]{android.R.attr.state_pressed},
                keyFace(theme, kind, density, true, true));
        states.addState(new int[]{}, keyFace(theme, kind, density, false, true));
        return states;
    }

    private static Drawable keyFace(final Themes.Theme theme, final int kind,
                                    final float density,
                                    final boolean pressed,
                                    final boolean enabled) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                float radius = density * 3;
                float wall = density * (pressed ? 1.2f : enabled ? 5f : 2f);
                float sink = pressed ? density * 3.8f : enabled ? 0 : density * 3f;
                RectF face = new RectF(b.left + density * 1.5f, b.top + sink,
                        b.right - density * 1.5f, b.bottom - wall);
                // Socket recess: the dark gap between keycap and chassis
                // that proves the key is a separate physical part.
                paint.setShader(null);
                paint.setColor(Color.argb(theme.dark ? 150 : 84, 0, 0, 0));
                canvas.drawRoundRect(new RectF(b.left + density * 0.5f,
                        b.top + sink * 0.4f, b.right - density * 0.5f,
                        b.bottom - density * 0.5f), radius + density,
                        radius + density, paint);
                // Cast shadow under the key, shrinks as it sinks.
                paint.setColor(Color.argb(theme.dark ? 120 : 58, 0, 0, 0));
                canvas.drawRoundRect(new RectF(face.left, face.top + wall
                        + density * (pressed ? 0.5f : 2f), face.right,
                        face.bottom + wall
                        + density * (pressed ? 0.5f : 2f)), radius, radius,
                        paint);
                // Side wall (the key's thickness).
                int wallColor;
                int faceTop;
                int faceBottom;
                if (!enabled) {
                    wallColor = shift(theme.disabled, -0.10f);
                    faceTop = shift(theme.disabled, 0.02f);
                    faceBottom = shift(theme.disabled, -0.045f);
                } else if (kind != 0) {
                    wallColor = shift(theme.ink, theme.dark ? -0.34f : -0.10f);
                    faceTop = theme.dark ? theme.ink
                            : shift(theme.ink, 0.13f);
                    faceBottom = theme.dark ? shift(theme.ink, -0.18f)
                            : shift(theme.ink, -0.015f);
                } else {
                    wallColor = shift(theme.key, -0.16f);
                    faceTop = shift(theme.key, 0.03f);
                    faceBottom = shift(theme.key, -0.03f);
                }
                // Side wall: vertical falloff + grain, darker than the
                // top face because it turns away from the light.
                RectF wallRect = new RectF(face.left, face.top + wall,
                        face.right, face.bottom + wall);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, wallRect.top, 0,
                        wallRect.bottom, shift(wallColor, 0.05f),
                        shift(wallColor, -0.09f), Shader.TileMode.CLAMP));
                paint.setDither(true);
                canvas.drawRoundRect(wallRect, radius, radius, paint);
                paint.setShader(null);
                drawGrain(canvas, wallRect, radius,
                        theme.dark ? 82 : 70);
                // Tight contact shadow where the key meets the chassis.
                drawContactShadow(canvas, wallRect, radius, density,
                        theme.dark ? 120 : 78);
                // Top face.
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, face.top, 0,
                        face.bottom, faceTop, faceBottom,
                        Shader.TileMode.CLAMP));
                paint.setDither(true);
                canvas.drawRoundRect(face, radius, radius, paint);
                paint.setShader(null);
                // Dark keycaps get less grain: white speckle on
                // black reads as dust, not mold texture.
                boolean darkFace = Color.red(faceTop) + Color.green(faceTop)
                        + Color.blue(faceTop) < 300;
                drawGrain(canvas, face, radius,
                        darkFace ? 52 : theme.dark ? 96 : 84);
                // Slightly dished top: the centre sits a touch darker
                // than the rim, as a fingertip-worn keycap does.
                paint.setAlpha(255);
                paint.setShader(new RadialGradient(face.centerX(),
                        face.centerY(),
                        Math.max(face.width(), face.height()) * 0.72f,
                        Color.argb(theme.dark ? 26 : 30, 0, 0, 0),
                        Color.TRANSPARENT, Shader.TileMode.CLAMP));
                canvas.save();
                Path faceClip = new Path();
                faceClip.addRoundRect(face, radius, radius,
                        Path.Direction.CW);
                canvas.clipPath(faceClip);
                canvas.drawRect(face, paint);
                if (theme.metal && kind == 0 && enabled) {
                    drawMetalSheen(canvas, face, theme);
                }
                canvas.restore();
                paint.setShader(null);
                // Rim: light on top edge, shade on the lower inner edge.
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, density));
                // Top edge light, broken into uneven segments: a real
                // molded edge never catches light uniformly.
                int edgeBase = kind != 0 && enabled ? 70
                        : theme.dark ? 60 : 150;
                float ex0 = face.left + radius;
                float ex1 = face.right - radius;
                float[] segFrac = {0f, 0.31f, 0.57f, 0.83f, 1f};
                int[] segAlpha = {edgeBase, edgeBase * 2 / 5,
                        edgeBase * 4 / 5, edgeBase / 3, edgeBase * 3 / 5};
                for (int i = 0; i < 4; i++) {
                    paint.setColor(Color.argb(segAlpha[i], 255, 255, 255));
                    canvas.drawLine(ex0 + (ex1 - ex0) * segFrac[i],
                            face.top + density,
                            ex0 + (ex1 - ex0) * segFrac[i + 1],
                            face.top + density, paint);
                }
                paint.setColor(Color.argb(theme.dark ? 90 : 56, 0, 0, 0));
                canvas.drawRoundRect(face, radius, radius, paint);
                // Side bevels: light left, shade right.
                paint.setColor(Color.argb(kind != 0 && enabled ? 46
                        : theme.dark ? 40 : 90, 255, 255, 255));
                canvas.drawLine(face.left + density, face.top + radius,
                        face.left + density, face.bottom - radius, paint);
                paint.setColor(Color.argb(theme.dark ? 70 : 44, 0, 0, 0));
                canvas.drawLine(face.right - density, face.top + radius,
                        face.right - density, face.bottom - radius, paint);
                paint.setStyle(Paint.Style.FILL);
                if (kind == 2 && enabled) {
                    // Lit index line: this key is engaged.
                    paint.setColor(Color.rgb(255, 84, 66));
                    float wLine = density * 16;
                    canvas.drawRect(face.centerX() - wLine / 2f,
                            face.bottom - density * 4,
                            face.centerX() + wLine / 2f,
                            face.bottom - density * 2.2f, paint);
                }
            }

            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /** Recessed channel the mode selector knob slides in. */
    public static Drawable channel(final Themes.Theme theme,
                                   final float density, final float radius) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                RectF r = new RectF(b);
                int top = shift(chassisColor(theme), -0.13f);
                int bottom = shift(chassisColor(theme), -0.045f);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, r.top, 0, r.bottom,
                        top, bottom, Shader.TileMode.CLAMP));
                paint.setDither(true);
                canvas.drawRoundRect(r, radius, radius, paint);
                paint.setShader(null);
                drawGrain(canvas, r, radius, theme.dark ? 88 : 76);
                // Inner shadow along the top of the channel.
                paint.setColor(Color.argb(theme.dark ? 120 : 66, 0, 0, 0));
                canvas.drawRect(r.left + radius, r.top + density * 0.5f,
                        r.right - radius, r.top + density * 2.5f, paint);
                // Light catching the channel's lower lip.
                paint.setColor(Color.argb(theme.dark ? 44 : 130, 255, 255, 255));
                canvas.drawRect(r.left + radius, r.bottom - density * 2,
                        r.right - radius, r.bottom - density * 0.5f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, density));
                paint.setColor(shift(chassisColor(theme),
                        theme.dark ? 0.08f : -0.16f));
                canvas.drawRoundRect(r, radius, radius, paint);
                paint.setStyle(Paint.Style.FILL);
            }

            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /** Selector knob: a keycap with grip ridges, slides in the channel. */
    public static Drawable selectorKnob(final Themes.Theme theme,
                                        final float density) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                float radius = density * 3;
                float wall = density * 3;
                RectF face = new RectF(b.left, b.top, b.right,
                        b.bottom - wall);
                paint.setColor(Color.argb(theme.dark ? 120 : 56, 0, 0, 0));
                canvas.drawRoundRect(new RectF(face.left, face.top + wall
                        + density, face.right, face.bottom + wall + density),
                        radius, radius, paint);
                paint.setColor(shift(theme.key, -0.18f));
                canvas.drawRoundRect(new RectF(face.left, face.top + wall,
                        face.right, face.bottom + wall), radius, radius, paint);
                int top = shift(theme.key, 0.04f);
                int bottom = shift(theme.key, -0.03f);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, face.top, 0,
                        face.bottom, top, bottom, Shader.TileMode.CLAMP));
                paint.setDither(true);
                canvas.drawRoundRect(face, radius, radius, paint);
                paint.setShader(null);
                drawGrain(canvas, face, radius, theme.dark ? 92 : 80);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, density));
                paint.setColor(Color.argb(theme.dark ? 70 : 160, 255, 255, 255));
                canvas.drawLine(face.left + radius, face.top + density,
                        face.right - radius, face.top + density, paint);
                paint.setColor(Color.argb(theme.dark ? 100 : 70, 0, 0, 0));
                canvas.drawRoundRect(face, radius, radius, paint);
                paint.setStyle(Paint.Style.FILL);
                // Grip ridges at the knob's lower edge.
                paint.setColor(Color.argb(theme.dark ? 90 : 66, 0, 0, 0));
                float cx = face.centerX();
                for (int i = -2; i <= 2; i++) {
                    float x = cx + i * density * 5;
                    canvas.drawRect(x - density * 0.7f,
                            face.bottom - density * 6,
                            x + density * 0.7f,
                            face.bottom - density * 2.5f, paint);
                }
            }

            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /**
     * Toggle switch for CheckBox: a knob sliding in a recessed track,
     * ON / OFF silk-printed at the ends, index dot on the knob.
     */
    public static Drawable toggle(final Themes.Theme theme,
                                  final float density) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled,
                        android.R.attr.state_checked},
                toggleFace(theme, density, true, false));
        states.addState(new int[]{-android.R.attr.state_enabled},
                toggleFace(theme, density, false, false));
        states.addState(new int[]{android.R.attr.state_checked},
                toggleFace(theme, density, true, true));
        states.addState(new int[]{}, toggleFace(theme, density, false, true));
        return states;
    }

    private static Drawable toggleFace(final Themes.Theme theme,
                                       final float density,
                                       final boolean on,
                                       final boolean enabled) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                float cy = b.exactCenterY();
                float trackH = density * 24;
                RectF track = new RectF(b.left + density * 2, cy - trackH / 2f,
                        b.right - density * 2, cy + trackH / 2f);
                // Recessed track.
                int top = shift(chassisColor(theme), -0.14f);
                int bottom = shift(chassisColor(theme), -0.05f);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, track.top, 0,
                        track.bottom, top, bottom, Shader.TileMode.CLAMP));
                canvas.drawRoundRect(track, density * 3, density * 3, paint);
                paint.setShader(null);
                paint.setColor(Color.argb(theme.dark ? 120 : 70, 0, 0, 0));
                canvas.drawRect(track.left + density * 3, track.top + density,
                        track.right - density * 3, track.top + density * 2.5f,
                        paint);
                paint.setColor(Color.argb(theme.dark ? 40 : 120, 255, 255, 255));
                canvas.drawRect(track.left + density * 3,
                        track.bottom - density * 2, track.right - density * 3,
                        track.bottom - density * 0.5f, paint);
                // Silk ON / OFF at the track ends.
                paint.setTypeface(Typeface.create(Typeface.SANS_SERIF,
                        Typeface.BOLD));
                paint.setTextSize(density * 8);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setColor(alpha(theme.muted, enabled ? 255 : 130));
                canvas.drawText("OFF", track.left + density * 10,
                        cy + density * 2.8f, paint);
                canvas.drawText("ON", track.right - density * 9.5f,
                        cy + density * 2.8f, paint);
                // Knob keycap. Travel stops clear of the silk print
                // so OFF/ON stay fully readable in both states.
                float knobW = density * 22;
                float knobH = density * 28;
                float kx = on ? track.right - knobW - density * 20f
                        : track.left + density * 20f;
                RectF knob = new RectF(kx, cy - knobH / 2f, kx + knobW,
                        cy + knobH / 2f - density * 2.5f);
                paint.setColor(Color.argb(theme.dark ? 120 : 60, 0, 0, 0));
                canvas.drawRoundRect(new RectF(knob.left, knob.top
                        + density * 4, knob.right, knob.bottom + density * 4),
                        density * 3, density * 3, paint);
                paint.setColor(enabled
                        ? shift(theme.key, -0.18f)
                        : shift(theme.disabled, -0.10f));
                canvas.drawRoundRect(new RectF(knob.left, knob.top
                        + density * 2.5f, knob.right,
                        knob.bottom + density * 2.5f), density * 3,
                        density * 3, paint);
                int kTop = !enabled ? shift(theme.disabled, 0.02f)
                        : shift(theme.key, 0.04f);
                int kBottom = !enabled ? shift(theme.disabled, -0.045f)
                        : shift(theme.key, -0.03f);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, knob.top, 0, knob.bottom,
                        kTop, kBottom, Shader.TileMode.CLAMP));
                canvas.drawRoundRect(knob, density * 3, density * 3, paint);
                paint.setShader(null);
                drawGrain(canvas, knob, density * 3,
                        theme.dark ? 92 : 80);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, density));
                paint.setColor(Color.argb(theme.dark ? 100 : 70, 0, 0, 0));
                canvas.drawRoundRect(knob, density * 3, density * 3, paint);
                paint.setStyle(Paint.Style.FILL);
                // Grip ridges: dark groove with a light lip beside it,
                // so each ridge has depth instead of being a stripe.
                for (int i = -1; i <= 1; i++) {
                    float x = knob.centerX() + i * density * 5;
                    paint.setColor(Color.argb(theme.dark ? 110 : 84,
                            0, 0, 0));
                    canvas.drawRect(x - density * 0.7f,
                            knob.bottom - density * 8,
                            x + density * 0.7f,
                            knob.bottom - density * 3, paint);
                    paint.setColor(Color.argb(theme.dark ? 56 : 120,
                            255, 255, 255));
                    canvas.drawRect(x + density * 0.7f,
                            knob.bottom - density * 8,
                            x + density * 1.5f,
                            knob.bottom - density * 3, paint);
                }
                if (on && enabled) {
                    drawLed(canvas, knob.centerX(), knob.top + density * 7,
                            density * 2.6f, true, theme);
                } else {
                    paint.setColor(alpha(theme.muted, enabled ? 255 : 130));
                    canvas.drawCircle(knob.centerX(), knob.top + density * 7,
                            density * 2.2f, paint);
                }
            }

            @Override public int getIntrinsicWidth() {
                return Math.round(density * 76);
            }
            @Override public int getIntrinsicHeight() {
                return Math.round(density * 32);
            }
            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /** Radio selector: LED in a metal socket, lit when chosen. */
    public static Drawable radioLed(final Themes.Theme theme,
                                    final float density) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled,
                        android.R.attr.state_checked},
                radioFace(theme, density, true, false));
        states.addState(new int[]{-android.R.attr.state_enabled},
                radioFace(theme, density, false, false));
        states.addState(new int[]{android.R.attr.state_checked},
                radioFace(theme, density, true, true));
        states.addState(new int[]{}, radioFace(theme, density, false, true));
        return states;
    }

    private static Drawable radioFace(final Themes.Theme theme,
                                      final float density,
                                      final boolean on,
                                      final boolean enabled) {
        return new Drawable() {
            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                float cx = b.exactCenterX();
                float cy = b.exactCenterY();
                float r = density * 5.5f;
                if (!enabled) {
                    Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    paint.setColor(alpha(theme.disabledText, 120));
                    canvas.drawCircle(cx, cy, r * 1.45f, paint);
                    paint.setColor(alpha(theme.disabledText, 70));
                    canvas.drawCircle(cx, cy, r, paint);
                    return;
                }
                drawLed(canvas, cx, cy, r, on, theme);
            }

            @Override public int getIntrinsicWidth() {
                return Math.round(density * 26);
            }
            @Override public int getIntrinsicHeight() {
                return Math.round(density * 26);
            }
            @Override public void setAlpha(int a) {}
            @Override public void setColorFilter(ColorFilter f) {}
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /** Fader cap: rectangular cap, centre index line, grip ridges. */
    public static Drawable faderCap(final Themes.Theme theme,
                                    final boolean enabled,
                                    final int widthPx, final int heightPx,
                                    final float density) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                float radius = density * 2.5f;
                float wall = density * 2.5f;
                RectF face = new RectF(b.left + density * 0.5f,
                        b.top + density * 0.5f, b.right - density * 0.5f,
                        b.bottom - wall);
                paint.setColor(Color.argb(theme.dark ? 120 : 60, 0, 0, 0));
                canvas.drawRoundRect(new RectF(face.left, face.top + wall
                        + density, face.right, face.bottom + wall + density),
                        radius, radius, paint);
                paint.setColor(enabled
                        ? shift(theme.key, -0.20f)
                        : shift(theme.disabled, -0.10f));
                canvas.drawRoundRect(new RectF(face.left, face.top + wall,
                        face.right, face.bottom + wall), radius, radius, paint);
                int top = !enabled ? shift(theme.disabled, 0.02f)
                        : shift(theme.key, 0.05f);
                int bottom = !enabled ? shift(theme.disabled, -0.045f)
                        : shift(theme.key, -0.03f);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, face.top, 0, face.bottom,
                        top, bottom, Shader.TileMode.CLAMP));
                canvas.drawRoundRect(face, radius, radius, paint);
                paint.setShader(null);
                drawGrain(canvas, face, radius,
                        theme.dark ? 92 : 80);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, density));
                paint.setColor(Color.argb(theme.dark ? 110 : 80, 0, 0, 0));
                canvas.drawRoundRect(face, radius, radius, paint);
                paint.setStyle(Paint.Style.FILL);
                // Grip ridges above and below the index line, each a
                // groove with a light lip under it.
                float cx = face.centerX();
                float cy = face.centerY();
                for (int i = -2; i <= 2; i++) {
                    if (i == 0) continue;
                    float y = cy + i * density * 3.4f;
                    paint.setColor(Color.argb(theme.dark ? 120 : 92,
                            0, 0, 0));
                    canvas.drawRect(cx - density * 4.5f, y - density * 0.6f,
                            cx + density * 4.5f, y + density * 0.6f, paint);
                    paint.setColor(Color.argb(theme.dark ? 60 : 128,
                            255, 255, 255));
                    canvas.drawRect(cx - density * 4.5f, y + density * 0.6f,
                            cx + density * 4.5f, y + density * 1.3f, paint);
                }
                // Centre index line, printed red like hardware faders.
                paint.setColor(enabled ? Color.rgb(214, 48, 38)
                        : theme.disabledText);
                canvas.drawRect(face.left + density * 2, cy - density * 0.9f,
                        face.right - density * 2, cy + density * 0.9f, paint);
            }

            @Override public int getIntrinsicWidth() { return widthPx; }
            @Override public int getIntrinsicHeight() { return heightPx; }
            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /** Tick scale printed behind a fader groove (11 ticks, centre long). */
    public static Drawable tickStrip(final Themes.Theme theme,
                                     final float density, final int padPx) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                float x0 = b.left + padPx;
                float x1 = b.right - padPx;
                float cy = b.exactCenterY();
                paint.setColor(alpha(theme.muted, theme.dark ? 200 : 170));
                for (int i = 0; i <= 10; i++) {
                    float x = x0 + (x1 - x0) * i / 10f;
                    float len = density * (i == 5 ? 7 : i % 5 == 0 ? 5.5f : 3.5f);
                    canvas.drawRect(x - density * 0.6f, cy + density * 6,
                            x + density * 0.6f, cy + density * 6 + len, paint);
                    canvas.drawRect(x - density * 0.6f,
                            cy - density * 6 - len,
                            x + density * 0.6f, cy - density * 6, paint);
                }
            }

            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /**
     * Segment LED level meter (progress layer, clipped by level):
     * recessed black strip, segments green -> amber -> red at the top.
     */
    public static Drawable segmentMeter(final Themes.Theme theme,
                                        final float density) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                int segments = 28;
                float gap = density * 1.6f;
                float segW = (b.width() - gap * (segments + 1)) / segments;
                float top = b.top + density * 1.5f;
                float bottom = b.bottom - density * 1.5f;
                for (int i = 0; i < segments; i++) {
                    float frac = i / (float) segments;
                    int color = frac > 0.88f ? Color.rgb(255, 64, 48)
                            : frac > 0.72f ? Color.rgb(255, 176, 32)
                            : Color.rgb(74, 222, 128);
                    float x = b.left + gap + i * (segW + gap);
                    paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, top, 0, bottom,
                            shift(color, 0.10f), shift(color, -0.08f),
                            Shader.TileMode.CLAMP));
                    canvas.drawRect(x, top, x + segW, bottom, paint);
                }
                paint.setShader(null);
            }

            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /** Recessed strip behind the meter, unlit segments faintly visible. */
    public static Drawable meterWell(final Themes.Theme theme,
                                     final float density) {
        final Drawable channel = channel(theme, density, density * 2);
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                channel.setBounds(b);
                channel.draw(canvas);
                int segments = 28;
                float gap = density * 1.6f;
                float segW = (b.width() - gap * (segments + 1)) / segments;
                float top = b.top + density * 1.5f;
                float bottom = b.bottom - density * 1.5f;
                paint.setColor(Color.argb(theme.dark ? 44 : 40, 0, 0, 0));
                for (int i = 0; i < segments; i++) {
                    float x = b.left + gap + i * (segW + gap);
                    canvas.drawRect(x, top, x + segW, bottom, paint);
                }
            }

            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /** Microphone grille: two rows of drilled holes with rim light. */
    public static Drawable micGrille(final Themes.Theme theme,
                                     final float density) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                int cols = 9;
                float holeR = density * 1.7f;
                for (int row = 0; row < 2; row++) {
                    float cy = b.top + b.height() * (row == 0 ? 0.30f : 0.70f);
                    for (int i = 0; i < cols; i++) {
                        float cx = b.left + b.width() * (i + 0.5f) / cols
                                + (row == 1 ? b.width() / cols / 2f : 0);
                        if (cx > b.right - holeR) continue;
                        paint.setColor(Color.argb(theme.dark ? 160 : 120,
                                0, 0, 0));
                        canvas.drawCircle(cx, cy, holeR, paint);
                        paint.setColor(Color.argb(theme.dark ? 60 : 110,
                                255, 255, 255));
                        canvas.drawArc(new RectF(cx - holeR, cy - holeR,
                                cx + holeR, cy + holeR), 20f, 140f, false,
                                paint);
                    }
                }
            }

            @Override public int getIntrinsicWidth() {
                return Math.round(density * 76);
            }
            @Override public int getIntrinsicHeight() {
                return Math.round(density * 20);
            }
            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /**
     * LCD unit: thick black bezel held by four screws, screen sunk
     * inside with inner shadow and a faint diagonal glass reflection,
     * silk print + REC LED on the bezel's lower strip. Returns the
     * screen rect the caller draws its data into.
     */
    public static RectF drawLcdBezel(Canvas canvas, RectF rect,
                                     Themes.Theme theme, float density,
                                     boolean recOn, String silkLeft) {
        return drawLcdBezel(canvas, rect, theme, density, recOn,
                silkLeft, null);
    }

    /** silkRight null draws the REC silk + LED; otherwise that text. */
    public static RectF drawLcdBezel(Canvas canvas, RectF rect,
                                     Themes.Theme theme, float density,
                                     boolean recOn, String silkLeft,
                                     String silkRight) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float radius = density * 6;
        // Bezel body: the colorway's bezel resin, light from above.
        paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                shift(theme.bezel, 0.07f), shift(theme.bezel, -0.04f),
                Shader.TileMode.CLAMP));
        paint.setDither(true);
        // Contact shadow seating the bezel unit into the chassis.
        drawContactShadow(canvas, rect, radius, density,
                theme.dark ? 130 : 92);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setShader(null);
        drawGrain(canvas, rect, radius, 82);
        // Bezel bevel: light on the upper-left chamfer, shade opposite.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(density * 1.2f);
        paint.setColor(Color.argb(80, 255, 255, 255));
        canvas.drawLine(rect.left + radius, rect.top + density,
                rect.right - radius, rect.top + density, paint);
        canvas.drawLine(rect.left + density, rect.top + radius,
                rect.left + density, rect.bottom - radius, paint);
        paint.setColor(Color.argb(110, 0, 0, 0));
        canvas.drawLine(rect.left + radius, rect.bottom - density,
                rect.right - radius, rect.bottom - density, paint);
        canvas.drawLine(rect.right - density, rect.top + radius,
                rect.right - density, rect.bottom - radius, paint);
        paint.setStyle(Paint.Style.FILL);
        // Bezel edge light + outer rim.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, density));
        paint.setColor(Color.argb(90, 255, 255, 255));
        canvas.drawLine(rect.left + radius, rect.top + density,
                rect.right - radius, rect.top + density, paint);
        paint.setColor(Color.argb(160, 0, 0, 0));
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);

        RectF lcd = new RectF(rect.left + density * 15,
                rect.top + density * 14, rect.right - density * 15,
                rect.bottom - density * 24);
        // Screen: sunk LCD, darker than the bezel, matte gradient.
        paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, lcd.top, 0, lcd.bottom,
                shift(theme.panel, 0.045f), shift(theme.panel, -0.035f),
                Shader.TileMode.CLAMP));
        paint.setDither(true);
        canvas.drawRoundRect(lcd, density * 2, density * 2, paint);
        paint.setShader(null);
        // Glass stays smooth: no grain on the LCD surface itself.
        // Inner shadow: top and left walls of the recess.
        paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, lcd.top, 0,
                lcd.top + density * 9, Color.argb(150, 0, 0, 0),
                Color.TRANSPARENT, Shader.TileMode.CLAMP));
        canvas.drawRect(lcd.left, lcd.top, lcd.right,
                lcd.top + density * 9, paint);
        paint.setAlpha(255);
                paint.setShader(new LinearGradient(lcd.left, 0,
                lcd.left + density * 7, 0, Color.argb(110, 0, 0, 0),
                Color.TRANSPARENT, Shader.TileMode.CLAMP));
        canvas.drawRect(lcd.left, lcd.top, lcd.left + density * 7,
                lcd.bottom, paint);
        paint.setShader(null);
        // LCD pixel structure: faint row/column grid, felt more than
        // seen at normal distance.
        paint.setColor(Color.argb(11, 255, 255, 255));
        for (float y = lcd.top + density * 3; y < lcd.bottom;
             y += density * 3) {
            canvas.drawRect(lcd.left, y, lcd.right, y + 1, paint);
        }
        paint.setColor(Color.argb(7, 255, 255, 255));
        for (float x = lcd.left + density * 3; x < lcd.right;
             x += density * 3) {
            canvas.drawRect(x, lcd.top, x + 1, lcd.bottom, paint);
        }
        // Glass over the LCD: two soft diagonal reflection bands with
        // feathered edges (a hard-edged polygon reads as a sticker),
        // plus a glint along the top edge of the glass.
        canvas.save();
        Path clip = new Path();
        clip.addRoundRect(lcd, density * 2, density * 2, Path.Direction.CW);
        canvas.clipPath(clip);
        float gw = lcd.width();
        float gh = lcd.height();
        paint.setAlpha(255);
        paint.setShader(new LinearGradient(
                lcd.left + gw * 0.02f, lcd.bottom,
                lcd.left + gw * 0.78f, lcd.top,
                new int[]{Color.TRANSPARENT,
                        Color.argb(26, 255, 255, 255),
                        Color.argb(10, 255, 255, 255),
                        Color.argb(20, 255, 255, 255),
                        Color.TRANSPARENT},
                new float[]{0f, 0.34f, 0.52f, 0.68f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(lcd, paint);
        paint.setShader(null);
        // Vignette where the glass meets the recess walls.
        paint.setAlpha(255);
        paint.setShader(new LinearGradient(0, lcd.bottom - gh * 0.16f,
                0, lcd.bottom, Color.TRANSPARENT,
                Color.argb(56, 0, 0, 0), Shader.TileMode.CLAMP));
        canvas.drawRect(lcd.left, lcd.bottom - gh * 0.16f,
                lcd.right, lcd.bottom, paint);
        paint.setShader(null);
        canvas.restore();
        // Light lip on the lower/right inner wall of the recess.
        paint.setColor(Color.argb(64, 255, 255, 255));
        canvas.drawRect(lcd.left + density * 2, lcd.bottom - density * 1.2f,
                lcd.right - density * 2, lcd.bottom - density * 0.4f, paint);
        canvas.drawRect(lcd.right - density * 1.2f, lcd.top + density * 2,
                lcd.right - density * 0.4f, lcd.bottom - density * 2, paint);
        // Screen rim.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, density));
        paint.setColor(Color.argb(190, 0, 0, 0));
        canvas.drawRoundRect(lcd, density * 2, density * 2, paint);
        paint.setColor(Color.argb(52, 255, 255, 255));
        canvas.drawLine(lcd.left + density * 2, lcd.bottom + density * 0.5f,
                lcd.right - density * 2, lcd.bottom + density * 0.5f, paint);
        paint.setStyle(Paint.Style.FILL);

        // Silk print on the lower bezel strip + REC LED.
        float silkY = rect.bottom - density * 8;
        paint.setTypeface(Typeface.create(Typeface.SANS_SERIF,
                Typeface.BOLD));
        paint.setTextSize(density * 9);
        paint.setColor(alpha(theme.bezelSilk, 215));
        paint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(silkLeft, rect.left + density * 16, silkY, paint);
        paint.setTextAlign(Paint.Align.RIGHT);
        if (silkRight == null) {
            canvas.drawText("REC", rect.right - density * 30, silkY, paint);
            drawLed(canvas, rect.right - density * 19,
                    silkY - density * 3.2f, density * 3.4f, recOn, theme);
        } else {
            canvas.drawText(silkRight, rect.right - density * 16,
                    silkY, paint);
        }

        // Four screws hold the bezel to the chassis.
        float sr = density * 4.6f;
        float ix = density * 8;
        float iyTop = density * 8;
        float iyBottom = density * 8;
        drawScrew(canvas, rect.left + ix, rect.top + iyTop, sr, theme, 24f);
        drawScrew(canvas, rect.right - ix, rect.top + iyTop, sr, theme, 71f);
        drawScrew(canvas, rect.left + ix, rect.bottom - iyBottom, sr, theme,
                133f);
        drawScrew(canvas, rect.right - ix, rect.bottom - iyBottom, sr, theme,
                48f);
        return lcd;
    }


    /**
     * Glass reflection drawn OVER the LCD content (the bezel pass
     * alone gets covered by the waveform): two feathered diagonal
     * bands and a top-edge glint, quiet enough to read through.
     */
    public static void drawGlassOverlay(Canvas canvas, RectF lcd,
                                        float density) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        canvas.save();
        Path clip = new Path();
        clip.addRoundRect(lcd, density * 2, density * 2, Path.Direction.CW);
        canvas.clipPath(clip);
        float gw = lcd.width();
        paint.setAlpha(255);
        paint.setShader(new LinearGradient(
                lcd.left + gw * 0.02f, lcd.bottom,
                lcd.left + gw * 0.78f, lcd.top,
                new int[]{Color.TRANSPARENT,
                        Color.argb(34, 255, 255, 255),
                        Color.argb(12, 255, 255, 255),
                        Color.argb(24, 255, 255, 255),
                        Color.TRANSPARENT},
                new float[]{0f, 0.34f, 0.52f, 0.68f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(lcd, paint);
        paint.setShader(null);
        paint.setColor(Color.argb(56, 255, 255, 255));
        canvas.drawRect(lcd.left + density * 4, lcd.top + density * 0.8f,
                lcd.right - density * 4, lcd.top + density * 1.6f, paint);
        canvas.restore();
    }

    /**
     * Theme picker swatch: a miniature of the colorway — chassis
     * resin field (grain included), a keycap strip along the bottom,
     * the primary-key block and an accent dot, bezel chip in the
     * corner. Selected state is a bold ink ring + index line, so it
     * never reads by color alone.
     */
    public static Drawable themeSwatch(final Themes.Theme theme,
                                       final boolean selected,
                                       final float density) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                float radius = density * 3;
                float wall = density * 3;
                RectF face = new RectF(b.left + density, b.top,
                        b.right - density, b.bottom - wall);
                // Socket shadow, as on a physical key.
                paint.setShader(null);
                paint.setColor(Color.argb(70, 0, 0, 0));
                canvas.drawRoundRect(new RectF(face.left, face.top + wall
                        + density, face.right, face.bottom + wall + density),
                        radius, radius, paint);
                // Chassis field.
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, face.top, 0,
                        face.bottom, shift(theme.chassis, 0.035f),
                        shift(theme.chassis, -0.045f),
                        Shader.TileMode.CLAMP));
                paint.setDither(true);
                canvas.drawRoundRect(face, radius, radius, paint);
                paint.setShader(null);
                drawGrain(canvas, face, radius, 96);
                if (theme.metal) {
                    canvas.save();
                    Path swatchClip = new Path();
                    swatchClip.addRoundRect(face, radius, radius,
                            Path.Direction.CW);
                    canvas.clipPath(swatchClip);
                    drawMetalSheen(canvas, face, theme);
                    canvas.restore();
                }
                // Accent bar down the left edge: the accent reads at
                // swatch size, not only as a dot.
                canvas.save();
                Path barClip = new Path();
                barClip.addRoundRect(face, radius, radius,
                        Path.Direction.CW);
                canvas.clipPath(barClip);
                paint.setColor(theme.accent);
                canvas.drawRect(face.left, face.top,
                        face.left + Math.max(density * 4,
                                face.width() * 0.14f),
                        face.bottom, paint);
                canvas.restore();
                // Bezel chip, top-right corner.
                float chip = density * 9;
                paint.setColor(theme.bezel);
                canvas.drawRoundRect(new RectF(face.right - chip - density * 3,
                        face.top + density * 3, face.right - density * 3,
                        face.top + density * 3 + chip), density * 1.5f,
                        density * 1.5f, paint);
                paint.setColor(theme.panelAccent);
                canvas.drawCircle(face.right - density * 3 - chip / 2f,
                        face.top + density * 3 + chip / 2f, density * 1.8f,
                        paint);
                // Keycap strip along the bottom: secondary key color
                // with a primary-key block at the left end.
                float stripH = Math.max(density * 8, face.height() * 0.26f);
                RectF strip = new RectF(face.left, face.bottom - stripH,
                        face.right, face.bottom);
                canvas.save();
                Path clip = new Path();
                clip.addRoundRect(face, radius, radius, Path.Direction.CW);
                canvas.clipPath(clip);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, strip.top, 0,
                        strip.bottom, shift(theme.key, 0.03f),
                        shift(theme.key, -0.05f), Shader.TileMode.CLAMP));
                canvas.drawRect(strip, paint);
                paint.setShader(null);
                paint.setColor(theme.ink);
                canvas.drawRect(strip.left, strip.top,
                        strip.left + strip.width() * 0.34f, strip.bottom,
                        paint);
                // Accent dot on the key strip.
                paint.setColor(theme.accent);
                canvas.drawCircle(strip.right - density * 7,
                        strip.centerY(), density * 2.6f, paint);
                canvas.restore();
                // Rim + selection ring / index line.
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, density));
                paint.setColor(Color.argb(90, 0, 0, 0));
                canvas.drawRoundRect(face, radius, radius, paint);
                if (selected) {
                    paint.setStrokeWidth(density * 2.2f);
                    paint.setColor(theme.text);
                    RectF ring = new RectF(face.left + density,
                            face.top + density, face.right - density,
                            face.bottom - density);
                    canvas.drawRoundRect(ring, radius, radius, paint);
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(Color.rgb(255, 84, 66));
                    float wLine = density * 16;
                    canvas.drawRect(face.centerX() - wLine / 2f,
                            face.bottom - density * 3.4f,
                            face.centerX() + wLine / 2f,
                            face.bottom - density * 1.6f, paint);
                }
                paint.setStyle(Paint.Style.FILL);
            }

            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /**
     * Record button: a flat-topped rubber key in a brushed metal
     * bezel ring, printed red dot in the centre. Deliberately NOT a
     * radial-gradient dome — that read as a speaker cone. The top
     * face is near-flat matte rubber with a chamfered rim; pressed
     * state is drawn by the view sinking, lit state by the dot.
     */
    public static Drawable recordButton(Themes.Theme theme, boolean recording,
                                        boolean enabled, float density) {
        return new Drawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                float cx = b.exactCenterX();
                float cy = b.exactCenterY();
                float r = Math.min(b.width(), b.height()) / 2f - density * 2;
                paint.setShader(null);
                paint.setStyle(Paint.Style.FILL);
                // Contact shadow: tight and dark at the ring's foot,
                // feathering out — the unit is seated, not floating.
                paint.setAlpha(255);
                paint.setShader(new RadialGradient(cx, cy + density * 1.5f,
                        r + density * 5,
                        new int[]{Color.TRANSPARENT,
                                Color.argb(theme.dark ? 150 : 96, 0, 0, 0),
                                Color.TRANSPARENT},
                        new float[]{0.82f, 0.93f, 1f},
                        Shader.TileMode.CLAMP));
                canvas.drawCircle(cx, cy + density * 1.5f,
                        r + density * 5, paint);
                paint.setShader(null);
                // Brushed metal bezel ring.
                int metalHi = theme.dark ? Color.rgb(168, 168, 174)
                        : Color.rgb(238, 238, 242);
                int metalMid = theme.dark ? Color.rgb(112, 112, 118)
                        : Color.rgb(190, 190, 196);
                int metalLo = theme.dark ? Color.rgb(64, 64, 70)
                        : Color.rgb(132, 132, 140);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(cx - r, cy - r, cx + r,
                        cy + r, new int[]{metalHi, metalMid, metalLo},
                        new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawCircle(cx, cy, r, paint);
                paint.setShader(null);
                // Anisotropic brushing arcs on the bezel ring.
                paint.setStyle(Paint.Style.STROKE);
                java.util.Random brush = new java.util.Random(0xBEEFL);
                for (int i = 0; i < 44; i++) {
                    float rr = r - density * (1.2f + brush.nextFloat() * 5f);
                    float start = brush.nextFloat() * 360f;
                    float sweep = 30f + brush.nextFloat() * 130f;
                    paint.setStrokeWidth(Math.max(1f, density * 0.55f));
                    boolean bright = brush.nextBoolean();
                    paint.setColor(Color.argb(16 + brush.nextInt(38),
                            bright ? 255 : 0, bright ? 255 : 0,
                            bright ? 255 : 0));
                    canvas.drawArc(new RectF(cx - rr, cy - rr,
                            cx + rr, cy + rr), start, sweep, false, paint);
                }
                // Minute tick marks printed around the ring, longer
                // every quarter — dial furniture, kept quiet.
                paint.setStrokeWidth(Math.max(1f, density * 0.7f));
                for (int i = 0; i < 36; i++) {
                    double ang = Math.toRadians(i * 10 - 90);
                    float len = density * (i % 9 == 0 ? 3.4f : 2f);
                    float r0 = r - density * 1.2f;
                    float r1 = r0 - len;
                    paint.setColor(Color.argb(i % 9 == 0 ? 120 : 72,
                            0, 0, 0));
                    canvas.drawLine(cx + (float) Math.cos(ang) * r0,
                            cy + (float) Math.sin(ang) * r0,
                            cx + (float) Math.cos(ang) * r1,
                            cy + (float) Math.sin(ang) * r1, paint);
                }
                paint.setStrokeWidth(Math.max(1f, density));
                paint.setColor(Color.argb(140, 0, 0, 0));
                canvas.drawCircle(cx, cy, r - density * 0.5f, paint);
                paint.setStyle(Paint.Style.FILL);
                // Rubber key: chamfered rim (side wall) + flat top face.
                float br = r - density * 7;
                float wall = density * 4;
                paint.setColor(Color.rgb(12, 12, 14));
                canvas.drawCircle(cx, cy + wall, br, paint);
                int rubberTop = enabled ? Color.rgb(52, 52, 58)
                        : Color.rgb(40, 40, 44);
                int rubberBottom = Color.rgb(30, 30, 34);
                paint.setAlpha(255);
                paint.setShader(new LinearGradient(0, cy - br, 0, cy + br,
                        rubberTop, rubberBottom, Shader.TileMode.CLAMP));
                canvas.drawCircle(cx, cy, br, paint);
                paint.setShader(null);
                drawGrain(canvas, new RectF(cx - br, cy - br, cx + br,
                        cy + br), br, 76);
                // Broad soft sheen: rubber is matte, not dead flat.
                paint.setAlpha(255);
                paint.setShader(new RadialGradient(cx - br * 0.38f,
                        cy - br * 0.44f, br * 1.35f,
                        Color.argb(40, 255, 255, 255),
                        Color.TRANSPARENT, Shader.TileMode.CLAMP));
                canvas.drawCircle(cx, cy, br, paint);
                paint.setShader(null);
                // Chamfer light: top rim catches light, bottom rim shade.
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(density * 1.6f);
                paint.setColor(Color.argb(96, 255, 255, 255));
                canvas.drawArc(new RectF(cx - br + density, cy - br + density,
                        cx + br - density, cy + br - density),
                        195f, 150f, false, paint);
                paint.setColor(Color.argb(110, 0, 0, 0));
                canvas.drawArc(new RectF(cx - br + density, cy - br + density,
                        cx + br - density, cy + br - density),
                        20f, 140f, false, paint);
                paint.setStyle(Paint.Style.FILL);
                // Printed red dot (flat print, lit only while recording).
                float dotR = br * 0.24f;
                if (recording && enabled) {
                    paint.setAlpha(255);
                    paint.setShader(new RadialGradient(cx, cy, dotR * 2.4f,
                            Color.argb(120, 255, 60, 48),
                            Color.TRANSPARENT, Shader.TileMode.CLAMP));
                    canvas.drawCircle(cx, cy, dotR * 2.4f, paint);
                    paint.setShader(null);
                    paint.setColor(Color.rgb(232, 44, 34));
                } else {
                    paint.setColor(enabled ? Color.rgb(168, 44, 40)
                            : Color.rgb(96, 68, 68));
                }
                canvas.drawCircle(cx, cy, dotR, paint);
                // The dot is a molded inset: shadow on its upper inner
                // wall, light lip below, grain over the print.
                drawGrain(canvas, new RectF(cx - dotR, cy - dotR,
                        cx + dotR, cy + dotR), dotR, 110);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(density * 1.1f);
                paint.setColor(Color.argb(120, 0, 0, 0));
                canvas.drawArc(new RectF(cx - dotR, cy - dotR,
                        cx + dotR, cy + dotR), 180f, 180f, false, paint);
                paint.setColor(Color.argb(70, 255, 255, 255));
                canvas.drawArc(new RectF(cx - dotR, cy - dotR,
                        cx + dotR, cy + dotR), 20f, 140f, false, paint);
                paint.setStyle(Paint.Style.FILL);
                // Soft dome light on the molded dot.
                paint.setAlpha(255);
                paint.setShader(new RadialGradient(cx - dotR * 0.32f,
                        cy - dotR * 0.38f, dotR * 1.3f,
                        Color.argb(64, 255, 255, 255),
                        Color.TRANSPARENT, Shader.TileMode.CLAMP));
                canvas.drawCircle(cx, cy, dotR, paint);
                paint.setShader(null);
                // REC silk under the dot.
                paint.setTypeface(Typeface.create(Typeface.SANS_SERIF,
                        Typeface.BOLD));
                paint.setTextSize(density * 10);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setColor(Color.argb(enabled ? 190 : 110, 225, 225, 230));
                canvas.drawText("REC", cx, cy + br * 0.62f, paint);
            }

            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(ColorFilter f) {
                paint.setColorFilter(f);
            }
            @Override public int getOpacity() {
                return PixelFormat.TRANSLUCENT;
            }
        };
    }

    /** Slider thumb kept for compatibility: now a fader cap. */
    public static Drawable thumb(Themes.Theme theme, boolean enabled,
                                 int sizePx) {
        float density = sizePx / 21f;
        return faderCap(theme, enabled, Math.round(density * 20),
                Math.round(density * 30), density);
    }
}
