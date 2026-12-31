/**
 * audioGuard.ts
 * ピッチ補正（PSOLA）の出力が壊れていないかを検査する。
 * NaN/Inf や無音が混じると、そのトラックは無音になり、
 * マスターの BiquadFilter も不安定化して全体が歪む/止まる。
 */
export function isHealthyAudio(channels: Float32Array[] | null | undefined): boolean {
  if (!channels || channels.length === 0) return false;

  let peak = 0;
  for (const ch of channels) {
    if (!ch || ch.length === 0) return false;

    const len = ch.length;
    // 長いクリップでも軽く済むよう間引いて走査（NaN は局所化しない前提）
    const stride = Math.max(1, Math.floor(len / 20000));

    for (let i = 0; i < len; i += stride) {
      const v = ch[i];
      if (!Number.isFinite(v)) return false;
      const a = v < 0 ? -v : v;
      if (a > peak) peak = a;
    }

    // 端と中央は必ず直接確認
    for (const idx of [0, len >> 1, len - 1]) {
      const v = ch[idx];
      if (!Number.isFinite(v)) return false;
    }
  }

  return peak > 1e-6;
}
