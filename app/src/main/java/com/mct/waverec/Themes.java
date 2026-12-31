package com.mct.waverec;

import android.graphics.Color;

/**
 * App color themes as hardware colorways (v2.6.1).
 *
 * A theme is a color variant of the same recorder, the way real
 * gadgets ship in colorways: the chassis resin color, the keycap
 * color, the silk-print color, the LCD bezel color and the accent
 * all change together, so switching theme reads as picking up a
 * different-colored unit — not as swapping one accent hue on the
 * same light-gray box (which is what v2.6.0 themes did, and why
 * they were meaningless once the UI became a gadget).
 *
 * Field roles:
 *   chassis     - faceplate resin color (the model's body color)
 *   key         - secondary keycap color
 *   keyText     - printed label color on a secondary keycap
 *   bezel       - LCD bezel color
 *   bezelSilk   - silk print on the bezel
 *   bg          - screen ground (= chassis; kept for older callers)
 *   surface     - raised card / panel sheet on the chassis
 *   accent      - the model's accent hue (played bars, highlights)
 *   accentDark  - deeper accent, readable on light grounds
 *   pale        - recessed groove / track color on the chassis
 *   text        - silk print on the chassis (primary)
 *   muted       - silk print on the chassis (secondary)
 *   onAccent    - text on an accent-filled surface
 *   ink         - primary keycap fill
 *   onInk       - text on a primary keycap
 *   hairline    - engraved rule color on the chassis
 *   panel       - LCD screen (near-black in every colorway)
 *   panelAccent - played-bar color on the LCD
 *   panelMuted  - labels / grid on the LCD
 *   disabled    - disabled keycap fill (sunken, desaturated)
 *   disabledText- disabled keycap label
 *   dark        - true when the chassis is dark (shadows deepen)
 *
 * Fixed across colorways, like real hardware symbols: the REC red
 * and LED red never change. The LCD stays black-based; only its
 * played-bar color and bezel silk follow the model.
 *
 * Colored resins are matte and desaturated to hardware levels
 * (grain is drawn over them in Material), never flat toy plastic.
 * No dark-navy and no warm-cream palettes, per project rules: the
 * blue model is a mid matte blue, not navy.
 *
 * Contrast: text/muted on chassis and keyText on key are all
 * >= 4.5:1 in every colorway (checked numerically).
 */
public final class Themes {

    public static final class Theme {
        public final String name;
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

        Theme(String name, int chassis, int key, int keyText,
              int bezel, int bezelSilk,
              int text, int muted,
              int ink, int onInk,
              int accent, int accentDark, int panelAccent,
              boolean dark) {
            this.name = name;
            this.chassis = chassis;
            this.key = key;
            this.keyText = keyText;
            this.bezel = bezel;
            this.bezelSilk = bezelSilk;
            this.bg = chassis;
            this.surface = shift(chassis, dark ? 0.05f : 0.04f);
            this.accent = accent;
            this.accentDark = accentDark;
            this.pale = shift(chassis, -0.10f);
            this.text = text;
            this.muted = muted;
            this.onAccent = luminance(accent) > 0.35f
                    ? rgb(20, 20, 20) : Color.WHITE;
            this.ink = ink;
            this.onInk = onInk;
            this.hairline = shift(chassis, dark ? 0.10f : -0.13f);
            this.panel = rgb(20, 20, 23);
            this.panelAccent = panelAccent;
            this.panelMuted = rgb(163, 163, 171);
            // Disabled key: sunken toward the chassis, label faded
            // but still legible as a label (state also reads from
            // the sunken position, not color alone).
            this.disabled = shift(key, luminance(key) > 0.5f
                    ? -0.09f : 0.03f);
            this.disabledText = luminance(keyText) > 0.5f
                    ? rgb(122, 122, 130) : rgb(138, 138, 146);
            this.dark = dark;
        }
    }

    private Themes() {}

    private static int rgb(int r, int g, int b) {
        return Color.rgb(r, g, b);
    }

    /** HSV value shift, hue fixed, saturation capped (as Material). */
    private static int shift(int color, float deltaV) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        if (hsv[1] < 0.08f) hsv[1] = 0f;
        hsv[1] = Math.min(hsv[1], 0.85f);
        hsv[2] = Math.max(0.02f, Math.min(0.99f, hsv[2] + deltaV));
        return Color.HSVToColor(Color.alpha(color), hsv);
    }

    private static float luminance(int color) {
        float r = Color.red(color) / 255f;
        float g = Color.green(color) / 255f;
        float b = Color.blue(color) / 255f;
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    /** All colorways; index 0 is the default. */
    public static final Theme[] ALL = {
            // Light-gray resin, white keys, ink primary key,
            // deep purple as the single accent.
            new Theme("白×紫",
                    rgb(216, 216, 220),   // chassis  #D8D8DC
                    rgb(244, 244, 246),   // key      #F4F4F6
                    rgb(27, 27, 31),      // keyText
                    rgb(38, 38, 44),      // bezel    #26262C
                    rgb(232, 232, 236),   // bezelSilk
                    rgb(27, 27, 31),      // text
                    rgb(91, 74, 114),     // muted    #5B4A72 (purple silk)
                    rgb(27, 27, 31),      // ink (primary key)
                    Color.WHITE,          // onInk
                    rgb(109, 40, 217),    // accent   #6D28D9
                    rgb(76, 29, 149),     // accentDark
                    rgb(167, 139, 250),   // panelAccent (bright on LCD)
                    false),
            // Black resin, dark-gray keys, white primary key.
            new Theme("黒×紫",
                    rgb(29, 29, 33),      // chassis  #1D1D21
                    rgb(52, 52, 59),      // key      #34343B
                    rgb(242, 242, 245),   // keyText
                    rgb(16, 16, 19),      // bezel    #101013
                    rgb(216, 216, 222),   // bezelSilk
                    rgb(242, 242, 245),   // text
                    rgb(184, 174, 214),   // muted    #B8AED6 (lavender silk)
                    rgb(244, 244, 246),   // ink (white primary key)
                    rgb(27, 27, 31),      // onInk
                    rgb(167, 139, 250),   // accent   #A78BFA
                    rgb(196, 181, 253),   // accentDark
                    rgb(167, 139, 250),   // panelAccent
                    true),
            // Matte blue resin (mid blue, never navy),
            // white keys and white silk.
            new Theme("青×白",
                    rgb(63, 111, 174),    // chassis  #3F6FAE
                    rgb(244, 246, 248),   // key      #F4F6F8
                    rgb(29, 42, 56),      // keyText
                    rgb(31, 42, 54),      // bezel    #1F2A36
                    rgb(227, 236, 247),   // bezelSilk
                    Color.WHITE,          // text
                    rgb(234, 242, 251),   // muted
                    rgb(23, 34, 46),      // ink (primary key)
                    Color.WHITE,          // onInk
                    rgb(43, 94, 167),     // accent   #2B5EA7
                    rgb(30, 74, 134),     // accentDark
                    rgb(143, 187, 242),   // panelAccent
                    false),
            // Matte green resin, white keys and silk.
            new Theme("緑×白",
                    rgb(60, 122, 87),     // chassis  #3C7A57
                    rgb(244, 247, 244),   // key      #F4F7F4
                    rgb(30, 46, 36),      // keyText
                    rgb(30, 43, 35),      // bezel    #1E2B23
                    rgb(226, 239, 229),   // bezelSilk
                    Color.WHITE,          // text
                    rgb(234, 245, 237),   // muted
                    rgb(23, 37, 28),      // ink
                    Color.WHITE,          // onInk
                    rgb(46, 125, 79),     // accent   #2E7D4F
                    rgb(31, 92, 57),      // accentDark
                    rgb(134, 216, 168),   // panelAccent
                    false),
            // Burnt-orange resin, white keys and silk.
            new Theme("橙×白",
                    rgb(169, 81, 31),     // chassis  #A9511F
                    rgb(247, 243, 238),   // key      #F7F3EE
                    rgb(51, 36, 26),      // keyText
                    rgb(43, 33, 26),      // bezel    #2B211A
                    rgb(243, 230, 218),   // bezelSilk
                    Color.WHITE,          // text
                    rgb(253, 240, 228),   // muted
                    rgb(43, 29, 20),      // ink
                    Color.WHITE,          // onInk
                    rgb(192, 90, 30),     // accent   #C05A1E
                    rgb(143, 66, 18),     // accentDark
                    rgb(255, 179, 122),   // panelAccent
                    false),
            // Dusty-pink resin, white keys and silk.
            new Theme("ピンク×白",
                    rgb(174, 74, 114),    // chassis  #AE4A72
                    rgb(250, 243, 246),   // key      #FAF3F6
                    rgb(51, 32, 42),      // keyText
                    rgb(43, 31, 38),      // bezel    #2B1F26
                    rgb(245, 228, 236),   // bezelSilk
                    Color.WHITE,          // text
                    rgb(252, 235, 242),   // muted
                    rgb(43, 27, 35),      // ink
                    Color.WHITE,          // onInk
                    rgb(184, 69, 114),    // accent   #B84572
                    rgb(142, 51, 87),     // accentDark
                    rgb(255, 170, 198),   // panelAccent
                    false),
            // Mid-gray resin, white keys, no hue at all.
            // Played bars on the black LCD are white.
            new Theme("モノクロ",
                    rgb(180, 180, 185),   // chassis  #B4B4B9
                    rgb(237, 237, 239),   // key      #EDEDEF
                    rgb(27, 27, 31),      // keyText
                    rgb(38, 38, 42),      // bezel    #26262A
                    rgb(232, 232, 236),   // bezelSilk
                    rgb(27, 27, 31),      // text
                    rgb(67, 67, 74),      // muted    #43434A
                    rgb(20, 20, 22),      // ink
                    Color.WHITE,          // onInk
                    rgb(20, 20, 22),      // accent
                    Color.BLACK,          // accentDark
                    Color.WHITE,          // panelAccent
                    false),
    };

    /** Default colorway. */
    public static final Theme DEFAULT = ALL[0];
}
