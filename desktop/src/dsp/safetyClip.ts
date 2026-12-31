/**
 * safetyClip.ts
 * マスター最終段の「セーフティクリッパ」用カーブ。
 *
 * 以前は tanh(x*1.1)/tanh(1.1) だったが、これは小信号でもゲイン 1.37 倍
 * （+2.8dB）になり、0.2 付近からすでに tanh が曲がるため、取り込んだ音源を
 * 含むすべての信号に定常的な歪み（耳で「ガサつく」）を加えていた。
 *
 * ここでは knee 以下を完全な素通し（ゲイン 1.0）にし、knee を超えた分だけ
 * 滑らかに潰してピークを 1.0 に収める。
 */
export const SAFETY_KNEE = 0.75;

export function buildSafetyClipCurve(size = 1024): Float32Array<ArrayBuffer> {
  const curve = new Float32Array(new ArrayBuffer(size * 4));
  for (let i = 0; i < size; i++) {
    const x = (i * 2) / (size - 1) - 1;
    const a = Math.abs(x);
    if (a <= SAFETY_KNEE) {
      curve[i] = x;
      continue;
    }
    const t = (a - SAFETY_KNEE) / (1 - SAFETY_KNEE); // 0..1
    const y = SAFETY_KNEE + (1 - SAFETY_KNEE) * (Math.tanh(t * 2) / Math.tanh(2));
    curve[i] = (x < 0 ? -1 : 1) * Math.min(1, y);
  }
  return curve;
}

/** 旧カーブ（比較・回帰テスト用） */
export function buildLegacySafetyClipCurve(size = 1024): Float32Array<ArrayBuffer> {
  const curve = new Float32Array(new ArrayBuffer(size * 4));
  for (let i = 0; i < size; i++) {
    const x = (i * 2) / (size - 1) - 1;
    curve[i] = Math.tanh(x * 1.1) / Math.tanh(1.1);
  }
  return curve;
}
