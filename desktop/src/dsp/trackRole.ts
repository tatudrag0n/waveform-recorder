import type { TrackRole } from "../types/studio";

/**
 * Guess a track role from an imported file name.
 *
 * Imported files used to always become "vocal" tracks, so auto-mix applied
 * pitch correction (PSOLA) to backing tracks and baked granular noise into
 * the mix. Separation tools name stems predictably (Vocals / Drums / Bass /
 * backing / inst ...), so a filename guess covers the common case. Unknown
 * names stay "vocal", matching the previous behaviour for a plain take.
 */
const RULES: Array<{ role: TrackRole; patterns: RegExp[] }> = [
  {
    role: "drums",
    patterns: [/drums?\b/, /percussion/, /ドラム/, /太鼓/],
  },
  {
    role: "bass",
    patterns: [/(?<![a-z])bass(?![a-z])/, /ベース/],
  },
  {
    role: "harmony",
    patterns: [/harmony/, /chorus/, /backing[\s_-]*vocals?/, /ハモリ/, /コーラス/, /合唱/],
  },
  {
    role: "instrument",
    patterns: [
      /backing/,
      /instrumental/,
      /(?<![a-z])inst(?![a-z])/,
      /off[\s_-]*vocal/,
      /no[\s_-]*vocal/,
      /karaoke/,
      /(?<![a-z])piano(?![a-z])/,
      /(?<![a-z])guitar(?![a-z])/,
      /(?<![a-z])other(?![a-z])/,
      /伴奏/,
      /カラオケ/,
      /ピアノ/,
      /ギター/,
    ],
  },
  {
    role: "vocal",
    patterns: [/vocals?\b/, /(?<![a-z])lead(?![a-z])/, /ボーカル/, /歌唱/, /メイン/],
  },
];

export function guessTrackRole(fileName: string): TrackRole {
  const name = fileName.toLowerCase();
  for (const { role, patterns } of RULES) {
    if (patterns.some((p) => p.test(name))) return role;
  }
  return "vocal";
}
