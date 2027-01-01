import com.mct.waverec.Themes;

/**
 * Two-axis theme checks: all 4 bases x 8 accents contrast (WCAG,
 * computed independently here), legacy migration, clamping.
 * Run via tests/run.sh.
 */
public class ThemesTest {
    static int passed = 0, failed = 0;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    // Independent WCAG contrast (does not call Themes.contrastRatio).
    static double lum(int color) {
        double[] ch = {(color >> 16) & 0xFF, (color >> 8) & 0xFF,
                color & 0xFF};
        double[] w = {0.2126, 0.7152, 0.0722};
        double sum = 0;
        for (int i = 0; i < 3; i++) {
            double c = ch[i] / 255.0;
            sum += w[i] * (c <= 0.03928 ? c / 12.92
                    : Math.pow((c + 0.055) / 1.055, 2.4));
        }
        return sum;
    }

    static double cr(int a, int b) {
        double la = lum(a), lb = lum(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    static String hex(int color) {
        return String.format("#%06X", color & 0xFFFFFF);
    }

    public static void main(String[] args) {
        check("4 bases", Themes.BASES.length == 4);
        check("8 accents", Themes.ACCENTS.length == 8);

        double worstText = 99, worstMuted = 99, worstKey = 99;
        double worstAccentDark = 99, worstPanel = 99;
        double worstOnAccent = 99, worstOnInk = 99, worstAccent = 99;
        String worstCombo = "";
        for (int b = 0; b < Themes.BASES.length; b++) {
            for (int a = 0; a < Themes.ACCENTS.length; a++) {
                Themes.Theme t = Themes.compose(b, a);
                String combo = t.name;
                double text = cr(t.text, t.chassis);
                double muted = cr(t.muted, t.chassis);
                double keyText = cr(t.keyText, t.key);
                double accentDark = cr(t.accentDark, t.chassis);
                double panel = cr(t.panelAccent, t.panel);
                double onAccent = cr(t.onAccent, t.accent);
                double onInk = cr(t.onInk, t.ink);
                double accent = cr(t.accent, t.chassis);
                double bezelSilk = cr(t.bezelSilk, t.bezel);
                double disabled = cr(t.disabledText, t.disabled);
                // Body text >= 4.5:1.
                check(combo + " text/chassis " + f(text), text >= 4.5);
                check(combo + " muted/chassis " + f(muted), muted >= 4.5);
                check(combo + " keyText/key " + f(keyText), keyText >= 4.5);
                check(combo + " accentDark/chassis " + f(accentDark),
                        accentDark >= 4.5);
                check(combo + " panelAccent/panel " + f(panel),
                        panel >= 4.5);
                check(combo + " onAccent/accent " + f(onAccent),
                        onAccent >= 4.5);
                check(combo + " onInk/ink " + f(onInk), onInk >= 4.5);
                check(combo + " bezelSilk/bezel " + f(bezelSilk),
                        bezelSilk >= 4.5);
                // Decorative / state >= 3:1.
                check(combo + " accent/chassis " + f(accent), accent >= 3.0);
                check(combo + " disabledText/disabled " + f(disabled),
                        disabled >= 3.0);
                if (muted < worstMuted) worstCombo = combo;
                worstText = Math.min(worstText, text);
                worstMuted = Math.min(worstMuted, muted);
                worstKey = Math.min(worstKey, keyText);
                worstAccentDark = Math.min(worstAccentDark, accentDark);
                worstPanel = Math.min(worstPanel, panel);
                worstOnAccent = Math.min(worstOnAccent, onAccent);
                worstOnInk = Math.min(worstOnInk, onInk);
                worstAccent = Math.min(worstAccent, accent);
                System.out.println("COMBO " + combo
                        + " chassis=" + hex(t.chassis)
                        + " accent=" + hex(t.accent)
                        + " accentDark=" + hex(t.accentDark)
                        + " panelAccent=" + hex(t.panelAccent)
                        + " muted=" + hex(t.muted));
            }
        }
        System.out.println("WORST text=" + f(worstText)
                + " muted=" + f(worstMuted) + " (" + worstCombo + ")"
                + " keyText=" + f(worstKey)
                + " accentDark=" + f(worstAccentDark)
                + " panelAccent=" + f(worstPanel)
                + " onAccent=" + f(worstOnAccent)
                + " onInk=" + f(worstOnInk)
                + " accent(decorative)=" + f(worstAccent));

        // Silk stays neutral: muted/text do not depend on accent.
        for (int b = 0; b < 4; b++) {
            int muted = Themes.compose(b, 0).muted;
            int text = Themes.compose(b, 0).text;
            boolean same = true;
            for (int a = 1; a < 8; a++) {
                Themes.Theme t = Themes.compose(b, a);
                same &= t.muted == muted && t.text == text
                        && t.chassis == Themes.BASES[b].chassis;
            }
            check("silk neutral base " + Themes.BASES[b].name, same);
        }

        // Metal flags only on silver/gold.
        check("white not metal", !Themes.compose(0, 0).metal);
        check("black not metal", !Themes.compose(1, 0).metal);
        check("silver metal", Themes.compose(2, 0).metal
                && !Themes.compose(2, 0).metalWarm);
        check("gold metal warm", Themes.compose(3, 0).metal
                && Themes.compose(3, 0).metalWarm);
        check("only black dark", !Themes.compose(0, 0).dark
                && Themes.compose(1, 0).dark
                && !Themes.compose(2, 0).dark
                && !Themes.compose(3, 0).dark);

        // Monochrome accent flips with base luminance.
        check("mono on white is near-black",
                Themes.compose(0, 7).accent == 0xFF141416);
        check("mono on black is near-white",
                Themes.compose(1, 7).accent == 0xFFF4F4F6);
        check("mono panelAccent white",
                Themes.compose(3, 7).panelAccent == 0xFFFFFFFF);

        // Legacy migration table.
        int[][] expected = {
                {0, 0}, {1, 0}, {0, 2}, {0, 3}, {0, 4}, {0, 5}, {0, 7}};
        for (int i = 0; i < expected.length; i++) {
            check("legacy " + i + " -> base " + expected[i][0]
                            + " accent " + expected[i][1],
                    Themes.legacyBase(i) == expected[i][0]
                            && Themes.legacyAccent(i) == expected[i][1]);
            check("legacy roundtrip " + i,
                    Themes.legacyIndexFor(expected[i][0],
                            expected[i][1]) == i);
            check("ALL[" + i + "] is the migrated pair",
                    Themes.ALL[i].baseIndex == expected[i][0]
                            && Themes.ALL[i].accentIndex == expected[i][1]);
        }
        check("legacy clamp low", Themes.legacyBase(-5) == 0
                && Themes.legacyAccent(-5) == 0);
        check("legacy clamp high", Themes.legacyBase(99) == 0
                && Themes.legacyAccent(99) == 7);
        // Non-legacy pairs fall back by accent.
        check("gold+amber legacy fallback orange",
                Themes.legacyIndexFor(3, 6) == 4);
        check("silver+red legacy fallback orange",
                Themes.legacyIndexFor(2, 1) == 4);
        check("black+mono legacy fallback mono",
                Themes.legacyIndexFor(1, 7) == 6);
        check("silver+purple legacy fallback white-purple",
                Themes.legacyIndexFor(2, 0) == 0);

        // Clamping compose inputs.
        Themes.Theme clamped = Themes.compose(-1, 99);
        check("compose clamps", clamped.baseIndex == 0
                && clamped.accentIndex == 7);
        check("default is white x purple",
                Themes.DEFAULT.baseIndex == 0
                        && Themes.DEFAULT.accentIndex == 0);

        System.out.println("ThemesTest: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static String f(double v) {
        return String.format("%.2f", v);
    }
}
