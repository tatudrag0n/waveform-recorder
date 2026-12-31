package com.mct.waverec;

import java.util.regex.Pattern;

/**
 * Track role (vocal / harmony / instrument / bass / drums) and the
 * filename guess ported from HanautAI (src/dsp/trackRole.ts).
 *
 * The role matters because pitch correction (PSOLA) must only ever
 * touch monophonic vocal-like material: applying it to a backing
 * track bakes granular noise into the mix. Imported stems are named
 * predictably by separation tools, so a filename guess covers the
 * common case; unknown names stay vocal (a plain take).
 */
public final class TrackRole {

    private TrackRole() {}

    public static final String VOCAL = "vocal";
    public static final String HARMONY = "harmony";
    public static final String INSTRUMENT = "instrument";
    public static final String BASS = "bass";
    public static final String DRUMS = "drums";

    public static final String[] ALL = {VOCAL, HARMONY, INSTRUMENT, BASS, DRUMS};

    public static String label(String role) {
        if (HARMONY.equals(role)) return "ハモリ";
        if (INSTRUMENT.equals(role)) return "伴奏";
        if (BASS.equals(role)) return "ベース";
        if (DRUMS.equals(role)) return "ドラム";
        return "ボーカル";
    }

    /** Only vocal-like (monophonic sung) roles may be pitch-corrected. */
    public static boolean isVocalLike(String role) {
        return VOCAL.equals(role) || HARMONY.equals(role);
    }

    public static String normalize(String role) {
        if (role != null) {
            for (String r : ALL) if (r.equals(role)) return r;
        }
        return VOCAL;
    }

    public static String next(String role) {
        String cur = normalize(role);
        for (int i = 0; i < ALL.length; i++) {
            if (ALL[i].equals(cur)) return ALL[(i + 1) % ALL.length];
        }
        return VOCAL;
    }

    private static final Object[][] RULES = {
            {DRUMS, new String[]{"drums?\\b", "percussion", "ドラム", "太鼓"}},
            {BASS, new String[]{"(?<![a-z])bass(?![a-z])", "ベース"}},
            {HARMONY, new String[]{"harmony", "chorus",
                    "backing[\\s_-]*vocals?", "ハモリ", "コーラス", "合唱"}},
            {INSTRUMENT, new String[]{"backing", "instrumental",
                    "(?<![a-z])inst(?![a-z])", "off[\\s_-]*vocal",
                    "no[\\s_-]*vocal", "karaoke", "(?<![a-z])piano(?![a-z])",
                    "(?<![a-z])guitar(?![a-z])", "(?<![a-z])other(?![a-z])",
                    "伴奏", "カラオケ", "ピアノ", "ギター"}},
            {VOCAL, new String[]{"vocals?\\b", "(?<![a-z])lead(?![a-z])",
                    "ボーカル", "歌唱", "メイン"}},
    };

    /** Guess a role from an imported file name; unknown stays vocal. */
    public static String guessFromFileName(String fileName) {
        if (fileName == null) return VOCAL;
        String name = fileName.toLowerCase(java.util.Locale.ROOT);
        for (Object[] rule : RULES) {
            for (String pattern : (String[]) rule[1]) {
                if (Pattern.compile(pattern).matcher(name).find()) {
                    return (String) rule[0];
                }
            }
        }
        return VOCAL;
    }
}
