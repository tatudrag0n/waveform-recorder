package com.mct.waverec;

/**
 * Two-axis colorways (v2.15.0): a base (the recorder body) and an
 * accent (the model's accent hue) chosen independently.
 *
 * Bases: white / black / silver / gold. Silver and gold are metal
 * faceplates (Material adds a diagonal sheen); white and black are
 * matte resin. Accents: purple / red / blue / green / orange /
 * pink / amber / monochrome.
 *
 * {@link Theme} is the composed result and keeps every field the
 * drawing code already consumed, so Material / WaveformView /
 * VideoScene / VideoExporter did not change shape. The accent only
 * lands where it means something (model plate, selection, LCD
 * played bars and numbers, LEDs, subtitle colour sweep, video
 * style); silk print (text/muted) always stays a neutral of the
 * base, never tinted by the accent. REC red and LED red are fixed
 * in Material, as on real hardware.
 *
 * Contrast is composed, not hoped for: on a light or mid base the
 * accent is darkened (hue kept) until it reaches 3:1 against the
 * chassis and accentDark until 4.5:1, because a mid-luminance gold
 * or silver plate would otherwise swallow orange/amber. On the
 * black base the accent is the bright panel colour and accentDark
 * a lighter step of it. onAccent is whichever of black/white reads
 * better on the composed accent. ThemesTest checks all 32
 * combinations numerically (body text >= 4.5:1, decorative >= 3:1).
 *
 * This class is pure Java (no android.graphics.Color) so the
 * palette and the legacy migration are unit-tested on a desktop JVM.
 */
public final class Themes {

    // ------------------------------------------------------------- base

    /** The recorder body: chassis, keys, bezel, silk, primary key. */
    public static final class Base {
        public final String name;
        public final int chassis;
        public final int key;
        public final int keyText;
        public final int bezel;
        public final int bezelSilk;
        public final int text;
        public final int muted;
        public final int ink;
        public final int onInk;
        public final boolean dark;
        /** Metal faceplate (silver/gold): Material draws a sheen. */
        public final boolean metal;
        /** Warm sheen tint (gold) vs neutral (silver). */
        public final boolean metalWarm;

        Base(String name, int chassis, int key, int keyText,
             int bezel, int bezelSilk, int text, int muted,
             int ink, int onInk, boolean dark,
             boolean metal, boolean metalWarm) {
            this.name = name;
            this.chassis = chassis;
            this.key = key;
            this.keyText = keyText;
            this.bezel = bezel;
            this.bezelSilk = bezelSilk;
            this.text = text;
            this.muted = muted;
            this.ink = ink;
            this.onInk = onInk;
            this.dark = dark;
            this.metal = metal;
            this.metalWarm = metalWarm;
        }
    }

    public static final int BASE_WHITE = 0;
    public static final int BASE_BLACK = 1;
    public static final int BASE_SILVER = 2;
    public static final int BASE_GOLD = 3;

    public static final Base[] BASES = {
            new Base("白",
                    rgb(0xEC, 0xEC, 0xEE), rgb(0xF7, 0xF7, 0xF8),
                    rgb(0x1B, 0x1B, 0x1F), rgb(0x26, 0x26, 0x2C),
                    rgb(0xE8, 0xE8, 0xEC), rgb(0x1B, 0x1B, 0x1F),
                    rgb(0x55, 0x55, 0x5E), rgb(0x1B, 0x1B, 0x1F),
                    rgb(0xFF, 0xFF, 0xFF), false, false, false),
            new Base("黒",
                    rgb(0x1D, 0x1D, 0x21), rgb(0x34, 0x34, 0x3B),
                    rgb(0xF2, 0xF2, 0xF5), rgb(0x10, 0x10, 0x13),
                    rgb(0xD8, 0xD8, 0xDE), rgb(0xF2, 0xF2, 0xF5),
                    rgb(0xA8, 0xA8, 0xB2), rgb(0xF4, 0xF4, 0xF6),
                    rgb(0x1B, 0x1B, 0x1F), true, false, false),
            // Silver: brushed metal plate. muted is one step darker
            // than the shared spec (#4E535B, 4.81:1) so silk stays
            // >= 4.5:1 even where the chassis gradient darkens.
            new Base("シルバー",
                    rgb(0xC9, 0xCC, 0xD1), rgb(0xE3, 0xE5, 0xE8),
                    rgb(0x23, 0x26, 0x2B), rgb(0x2A, 0x2D, 0x33),
                    rgb(0xED, 0xEE, 0xF0), rgb(0x23, 0x26, 0x2B),
                    rgb(0x45, 0x4B, 0x54), rgb(0x23, 0x26, 0x2B),
                    rgb(0xFF, 0xFF, 0xFF), false, true, false),
            // Gold: champagne, not toy yellow. muted is darkened
            // from the shared spec (#5C4A1F was 3.65:1 on the plate,
            // unreadable as silk) to #463612 (4.98:1).
            new Base("ゴールド",
                    rgb(0xC9, 0xA4, 0x5C), rgb(0xE7, 0xD3, 0xA1),
                    rgb(0x33, 0x27, 0x0F), rgb(0x2E, 0x24, 0x13),
                    rgb(0xF3, 0xE5, 0xC3), rgb(0x2E, 0x24, 0x10),
                    rgb(0x46, 0x36, 0x12), rgb(0x2E, 0x24, 0x10),
                    rgb(0xF7, 0xEC, 0xD2), false, true, true),
    };

    // ----------------------------------------------------------- accent

    /** The accent hue in its three strengths. */
    public static final class Accent {
        public final String name;
        /** Accent on a light/mid chassis. */
        public final int accent;
        /** Deeper accent, readable as text on a light chassis. */
        public final int accentDark;
        /** Bright accent on the near-black LCD panel. */
        public final int panelAccent;

        Accent(String name, int accent, int accentDark, int panelAccent) {
            this.name = name;
            this.accent = accent;
            this.accentDark = accentDark;
            this.panelAccent = panelAccent;
        }
    }

    public static final int ACCENT_PURPLE = 0;
    public static final int ACCENT_RED = 1;
    public static final int ACCENT_BLUE = 2;
    public static final int ACCENT_GREEN = 3;
    public static final int ACCENT_ORANGE = 4;
    public static final int ACCENT_PINK = 5;
    public static final int ACCENT_AMBER = 6;
    public static final int ACCENT_MONO = 7;

    public static final Accent[] ACCENTS = {
            new Accent("紫", rgb(0x6D, 0x28, 0xD9),
                    rgb(0x4C, 0x1D, 0x95), rgb(0xA7, 0x8B, 0xFA)),
            new Accent("赤", rgb(0xC6, 0x28, 0x28),
                    rgb(0x8E, 0x16, 0x16), rgb(0xFF, 0x8A, 0x80)),
            new Accent("青", rgb(0x2B, 0x5E, 0xA7),
                    rgb(0x1E, 0x4A, 0x86), rgb(0x8F, 0xBB, 0xF2)),
            new Accent("緑", rgb(0x2E, 0x7D, 0x4F),
                    rgb(0x1F, 0x5C, 0x39), rgb(0x86, 0xD8, 0xA8)),
            new Accent("橙", rgb(0xC0, 0x5A, 0x1E),
                    rgb(0x8F, 0x42, 0x12), rgb(0xFF, 0xB3, 0x7A)),
            new Accent("ピンク", rgb(0xB8, 0x45, 0x72),
                    rgb(0x8E, 0x33, 0x57), rgb(0xFF, 0xAA, 0xC6)),
            new Accent("琥珀", rgb(0xB4, 0x53, 0x09),
                    rgb(0x92, 0x40, 0x0E), rgb(0xFB, 0xBF, 0x24)),
            // No hue: near-black accent on light bases, near-white
            // on the black base (handled in compose), white on LCD.
            new Accent("モノクロ", rgb(0x14, 0x14, 0x16),
                    rgb(0x00, 0x00, 0x00), rgb(0xFF, 0xFF, 0xFF)),
    };

    // ------------------------------------------------------------ theme

    /** Composed colorway; the shape drawing code consumes. */
    public static final class Theme {
        public final String name;
        public final int baseIndex;
        public final int accentIndex;
        public final int chassis;
        public final int key;
        public final int keyText;
        public final int bezel;
        public final int bezelSilk;
        public final int bg;
        public final int surface;
        public final int accent;
        public final int accentDark;
        public final int pale;
        public final int text;
        public final int muted;
        public final int onAccent;
        public final int ink;
        public final int onInk;
        public final int hairline;
        public final int panel;
        public final int panelAccent;
        public final int panelMuted;
        public final int disabled;
        public final int disabledText;
        public final boolean dark;
        public final boolean metal;
        public final boolean metalWarm;

        Theme(int baseIndex, int accentIndex, Base base,
              int accent, int accentDark, int panelAccent) {
            this.baseIndex = baseIndex;
            this.accentIndex = accentIndex;
            this.name = base.name + "×" + ACCENTS[accentIndex].name;
            this.chassis = base.chassis;
            this.key = base.key;
            this.keyText = base.keyText;
            this.bezel = base.bezel;
            this.bezelSilk = base.bezelSilk;
            this.bg = base.chassis;
            this.surface = shift(base.chassis, base.dark ? 0.05f : 0.04f);
            this.accent = accent;
            this.accentDark = accentDark;
            this.pale = shift(base.chassis, -0.10f);
            this.text = base.text;
            this.muted = base.muted;
            int white = rgb(0xFF, 0xFF, 0xFF);
            int black = rgb(0x00, 0x00, 0x00);
            this.onAccent = contrastRatio(white, accent)
                    >= contrastRatio(black, accent) ? white : black;
            this.ink = base.ink;
            this.onInk = base.onInk;
            this.hairline = shift(base.chassis, base.dark ? 0.10f : -0.13f);
            this.panel = rgb(20, 20, 23);
            this.panelAccent = panelAccent;
            this.panelMuted = rgb(163, 163, 171);
            // Disabled key: sunken toward the chassis; the label is
            // the key label faded toward the keycap, still >= 3:1
            // (state also reads from the sunken position).
            this.disabled = shift(base.key, naiveLuminance(base.key) > 0.5f
                    ? -0.09f : 0.03f);
            this.disabledText = blend(base.keyText, base.key, 0.34f);
            this.dark = base.dark;
            this.metal = base.metal;
            this.metalWarm = base.metalWarm;
        }
    }

    private Themes() {}

    public static int clampBase(int index) {
        return Math.max(0, Math.min(BASES.length - 1, index));
    }

    public static int clampAccent(int index) {
        return Math.max(0, Math.min(ACCENTS.length - 1, index));
    }

    /**
     * Compose one colorway. Accent strengths are adjusted to the
     * base luminance so every one of the 32 combinations stays
     * readable (see class doc); hue never changes.
     */
    public static Theme compose(int baseIndex, int accentIndex) {
        int b = clampBase(baseIndex);
        int a = clampAccent(accentIndex);
        Base base = BASES[b];
        Accent accent = ACCENTS[a];
        int composedAccent;
        int composedAccentDark;
        int panelAccent = accent.panelAccent;
        if (base.dark) {
            // Bright accent on the black plate; accentDark is a
            // lighter step of the same hue for text. Monochrome is
            // near-white here, not near-black.
            composedAccent = a == ACCENT_MONO
                    ? rgb(0xF4, 0xF4, 0xF6) : accent.panelAccent;
            composedAccentDark = blend(composedAccent,
                    rgb(0xFF, 0xFF, 0xFF), 0.35f);
            composedAccent = ensureContrast(composedAccent,
                    base.chassis, 3.0, false);
            composedAccentDark = ensureContrast(composedAccentDark,
                    base.chassis, 4.5, false);
        } else {
            composedAccent = ensureContrast(accent.accent,
                    base.chassis, 3.0, true);
            composedAccentDark = ensureContrast(accent.accentDark,
                    base.chassis, 4.5, true);
        }
        return new Theme(b, a, base, composedAccent,
                composedAccentDark, panelAccent);
    }

    // ------------------------------------------------- legacy migration

    /**
     * Pre-v2.15.0 themes were seven fixed colorways. Migration:
     * 0 白×紫→白+紫, 1 黒×紫→黒+紫, 2 青×白→白+青, 3 緑×白→白+緑,
     * 4 橙×白→白+橙, 5 ピンク×白→白+ピンク, 6 モノクロ→白+モノクロ.
     */
    private static final int[] LEGACY_BASE = {
            BASE_WHITE, BASE_BLACK, BASE_WHITE, BASE_WHITE,
            BASE_WHITE, BASE_WHITE, BASE_WHITE};
    private static final int[] LEGACY_ACCENT = {
            ACCENT_PURPLE, ACCENT_PURPLE, ACCENT_BLUE, ACCENT_GREEN,
            ACCENT_ORANGE, ACCENT_PINK, ACCENT_MONO};

    public static final int LEGACY_COUNT = LEGACY_BASE.length;

    /** Base index a legacy themeIndex migrates to. */
    public static int legacyBase(int legacyIndex) {
        return LEGACY_BASE[clampLegacy(legacyIndex)];
    }

    /** Accent index a legacy themeIndex migrates to. */
    public static int legacyAccent(int legacyIndex) {
        return LEGACY_ACCENT[clampLegacy(legacyIndex)];
    }

    private static int clampLegacy(int index) {
        return Math.max(0, Math.min(LEGACY_COUNT - 1, index));
    }

    /**
     * Closest legacy themeIndex for a composed pair, written
     * alongside the new indices so an older build can still open
     * the project/preferences. Exact for the seven migrated pairs;
     * otherwise the accent decides (red/amber fall to the warm
     * orange colorway) and the base is dropped, except black+purple
     * which has its own legacy slot.
     */
    public static int legacyIndexFor(int baseIndex, int accentIndex) {
        int b = clampBase(baseIndex);
        int a = clampAccent(accentIndex);
        for (int i = 0; i < LEGACY_COUNT; i++) {
            if (LEGACY_BASE[i] == b && LEGACY_ACCENT[i] == a) return i;
        }
        switch (a) {
            case ACCENT_BLUE: return 2;
            case ACCENT_GREEN: return 3;
            case ACCENT_ORANGE:
            case ACCENT_RED:
            case ACCENT_AMBER: return 4;
            case ACCENT_PINK: return 5;
            case ACCENT_MONO: return 6;
            default: return b == BASE_BLACK ? 1 : 0;
        }
    }

    /**
     * The seven legacy colorways as composed themes, in legacy
     * index order. Kept for compatibility; new code composes.
     */
    public static final Theme[] ALL = buildLegacy();

    private static Theme[] buildLegacy() {
        Theme[] out = new Theme[LEGACY_COUNT];
        for (int i = 0; i < LEGACY_COUNT; i++) {
            out[i] = compose(LEGACY_BASE[i], LEGACY_ACCENT[i]);
        }
        return out;
    }

    /** Default colorway: white base, purple accent. */
    public static final Theme DEFAULT = compose(BASE_WHITE, ACCENT_PURPLE);

    // -------------------------------------------------------- colour math

    public static int rgb(int r, int g, int b) {
        return 0xFF000000 | (clamp255(r) << 16)
                | (clamp255(g) << 8) | clamp255(b);
    }

    private static int clamp255(int v) {
        return Math.max(0, Math.min(255, v));
    }

    public static int red(int color) { return (color >> 16) & 0xFF; }
    public static int green(int color) { return (color >> 8) & 0xFF; }
    public static int blue(int color) { return color & 0xFF; }

    /** Blend toward target by t (0..1), alpha kept opaque. */
    public static int blend(int color, int target, float t) {
        float k = Math.max(0f, Math.min(1f, t));
        return rgb(
                Math.round(red(color) + (red(target) - red(color)) * k),
                Math.round(green(color) + (green(target) - green(color)) * k),
                Math.round(blue(color) + (blue(target) - blue(color)) * k));
    }

    /** WCAG 2.x contrast ratio between two opaque colours. */
    public static double contrastRatio(int a, int b) {
        double la = relativeLuminance(a);
        double lb = relativeLuminance(b);
        double hi = Math.max(la, lb);
        double lo = Math.min(la, lb);
        return (hi + 0.05) / (lo + 0.05);
    }

    public static double relativeLuminance(int color) {
        return 0.2126 * linear(red(color))
                + 0.7152 * linear(green(color))
                + 0.0722 * linear(blue(color));
    }

    private static double linear(int channel) {
        double c = channel / 255.0;
        return c <= 0.03928 ? c / 12.92
                : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /**
     * Darken (or lighten) a colour toward black/white, hue kept,
     * until it reaches the target contrast against bg. Colours
     * already passing are returned unchanged, so the shared palette
     * is exact wherever it is already readable.
     */
    static int ensureContrast(int color, int bg, double target,
                              boolean darken) {
        if (contrastRatio(color, bg) >= target) return color;
        int pole = darken ? rgb(0, 0, 0) : rgb(255, 255, 255);
        float lo = 0f;
        float hi = 1f;
        for (int i = 0; i < 32; i++) {
            float mid = (lo + hi) / 2f;
            if (contrastRatio(blend(color, pole, mid), bg) >= target) {
                hi = mid;
            } else {
                lo = mid;
            }
        }
        return blend(color, pole, hi);
    }

    /** Gamma-naive luminance, only for the disabled-key branch. */
    private static float naiveLuminance(int color) {
        return 0.2126f * (red(color) / 255f)
                + 0.7152f * (green(color) / 255f)
                + 0.0722f * (blue(color) / 255f);
    }

    /** HSV value shift, hue fixed, saturation capped (as Material). */
    private static int shift(int color, float deltaV) {
        float r = red(color) / 255f;
        float g = green(color) / 255f;
        float b = blue(color) / 255f;
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float v = max;
        float s = max == 0f ? 0f : (max - min) / max;
        float h = 0f;
        if (max != min) {
            float d = max - min;
            if (max == r) h = (60f * ((g - b) / d) + 360f) % 360f;
            else if (max == g) h = 60f * ((b - r) / d) + 120f;
            else h = 60f * ((r - g) / d) + 240f;
        }
        if (s < 0.08f) s = 0f;
        s = Math.min(s, 0.85f);
        v = Math.max(0.02f, Math.min(0.99f, v + deltaV));
        float c = v * s;
        float x = c * (1f - Math.abs((h / 60f) % 2f - 1f));
        float m = v - c;
        float rr, gg, bb;
        if (h < 60f) { rr = c; gg = x; bb = 0f; }
        else if (h < 120f) { rr = x; gg = c; bb = 0f; }
        else if (h < 180f) { rr = 0f; gg = c; bb = x; }
        else if (h < 240f) { rr = 0f; gg = x; bb = c; }
        else if (h < 300f) { rr = x; gg = 0f; bb = c; }
        else { rr = c; gg = 0f; bb = x; }
        return rgb(Math.round((rr + m) * 255f),
                Math.round((gg + m) * 255f),
                Math.round((bb + m) * 255f));
    }
}
