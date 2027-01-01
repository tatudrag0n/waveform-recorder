/**
 * 立ち絵の背景透過（端末内処理のみ。外部送信なし）。
 *
 * 方式: 四隅パッチの中央値から背景色を推定し、画像の縁から
 * 「背景色に近い画素」だけを flood fill で辿って透明化する。
 * 縁に接していない同色領域（白い服・目の白など内部の白）は
 * 残るのが単純な色キーとの違い。境界は色距離でフェザー
 * （半透明化）し、半透明画素は背景色の混入を除去
 * （アンプリマルチプライ）して色被りを抑える。
 *
 * 限界: 写真背景・グラデーション背景・背景と同色で縁に接する
 * 髪や服は抜けない／欠ける。単色〜ほぼ単色の背景向け。
 */

export interface Rgb { r: number; g: number; b: number }

export interface BgRemoveOptions {
  /** 背景とみなす色距離の上限（0..200目安）。大きいほど強く抜く。 */
  tolerance?: number;
  /** 境界フェザーの色距離幅。0でフェザーなし。 */
  feather?: number;
}

export interface BgRemoveResult {
  /** 処理後のRGBA（入力は変更しない） */
  data: Uint8ClampedArray;
  width: number;
  height: number;
  /** 推定した背景色 */
  bgColor: Rgb;
  /** 透明化した画素の割合 0..1 */
  removedRatio: number;
  /** 既に縁がほぼ透明だった（処理不要） */
  alreadyTransparent: boolean;
}

function median(values: number[]): number {
  const sorted = [...values].sort((a, b) => a - b);
  return sorted[Math.floor(sorted.length / 2)] ?? 0;
}

/** 四隅のパッチ（辺の約3%、最大16px）から背景色を推定する。 */
export function estimateBackgroundColor(
  data: Uint8ClampedArray, width: number, height: number,
): Rgb {
  const patch = Math.max(1, Math.min(16, Math.floor(Math.min(width, height) * 0.03)));
  const rs: number[] = [], gs: number[] = [], bs: number[] = [];
  const corners: [number, number][] = [
    [0, 0], [width - patch, 0], [0, height - patch], [width - patch, height - patch],
  ];
  for (const [cx, cy] of corners) {
    for (let y = cy; y < cy + patch; y++) {
      for (let x = cx; x < cx + patch; x++) {
        const i = (y * width + x) * 4;
        if (data[i + 3] < 16) continue; // 既に透明な画素は色を持たない
        rs.push(data[i]); gs.push(data[i + 1]); bs.push(data[i + 2]);
      }
    }
  }
  if (!rs.length) return { r: 255, g: 255, b: 255 };
  return { r: median(rs), g: median(gs), b: median(bs) };
}

/** 縁の画素のうち透明（alpha<16）の割合。透過済み判定用。 */
export function borderTransparentRatio(
  data: Uint8ClampedArray, width: number, height: number,
): number {
  let total = 0, transparent = 0;
  const check = (x: number, y: number) => {
    total++;
    if (data[(y * width + x) * 4 + 3] < 16) transparent++;
  };
  for (let x = 0; x < width; x++) { check(x, 0); check(x, height - 1); }
  for (let y = 1; y < height - 1; y++) { check(0, y); check(width - 1, y); }
  return total ? transparent / total : 0;
}

/** 知覚寄りの重み付き色距離。白背景のJPEGノイズは概ね10未満。 */
export function colorDistance(data: Uint8ClampedArray, i: number, bg: Rgb): number {
  const dr = data[i] - bg.r, dg = data[i + 1] - bg.g, db = data[i + 2] - bg.b;
  return Math.sqrt(0.30 * dr * dr + 0.59 * dg * dg + 0.11 * db * db);
}

/**
 * 縁から flood fill して背景を透明化する。
 * 透明化した画素に隣接する境界画素は、色距離に応じて
 * フェザー（部分透明）＋背景色除去を行う。
 */
export function removeBackground(
  dataIn: Uint8ClampedArray, width: number, height: number,
  opts: BgRemoveOptions = {},
): BgRemoveResult {
  const tolerance = Math.max(1, opts.tolerance ?? 24);
  const feather = Math.max(0, opts.feather ?? 28);
  const data = new Uint8ClampedArray(dataIn);
  const bgColor = estimateBackgroundColor(dataIn, width, height);
  const n = width * height;
  if (n === 0) {
    return { data, width, height, bgColor, removedRatio: 0, alreadyTransparent: true };
  }
  const alreadyTransparent = borderTransparentRatio(dataIn, width, height) > 0.9;
  if (alreadyTransparent) {
    return { data, width, height, bgColor, removedRatio: 0, alreadyTransparent };
  }

  // 色距離を先に全部測る（flood fill とフェザーで共用）。
  const dist = new Float32Array(n);
  for (let p = 0; p < n; p++) dist[p] = colorDistance(dataIn, p * 4, bgColor);

  // 縁の全画素を種に、tolerance 以内を4近傍で辿る。
  const filled = new Uint8Array(n);
  const stack = new Int32Array(n);
  let sp = 0;
  const seed = (p: number) => {
    if (!filled[p] && dist[p] <= tolerance && dataIn[p * 4 + 3] >= 16) {
      filled[p] = 1;
      stack[sp++] = p;
    }
  };
  for (let x = 0; x < width; x++) { seed(x); seed((height - 1) * width + x); }
  for (let y = 0; y < height; y++) { seed(y * width); seed(y * width + width - 1); }
  while (sp > 0) {
    const p = stack[--sp];
    const x = p % width, y = (p / width) | 0;
    if (x > 0) seed(p - 1);
    if (x < width - 1) seed(p + 1);
    if (y > 0) seed(p - width);
    if (y < height - 1) seed(p + width);
  }

  let removed = 0;
  for (let p = 0; p < n; p++) {
    if (!filled[p]) continue;
    removed++;
    data[p * 4 + 3] = 0;
  }

  // フェザー: 透明化領域に隣接し、色距離が tolerance..tolerance+feather
  // の画素を距離に応じて半透明化し、背景色の混入を取り除く。
  if (feather > 0) {
    for (let y = 0; y < height; y++) {
      for (let x = 0; x < width; x++) {
        const p = y * width + x;
        if (filled[p]) continue;
        const d = dist[p];
        if (d <= tolerance || d >= tolerance + feather) continue;
        const nearFilled =
          (x > 0 && filled[p - 1]) || (x < width - 1 && filled[p + 1]) ||
          (y > 0 && filled[p - width]) || (y < height - 1 && filled[p + width]);
        if (!nearFilled) continue;
        const keep = (d - tolerance) / feather; // 0=背景寄り 1=前景寄り
        const i = p * 4;
        const a0 = dataIn[i + 3] / 255;
        const a = a0 * keep;
        if (a <= 0.001) { data[i + 3] = 0; continue; }
        // c = a*fg + (1-a)*bg とみなして fg を復元（色被り除去）。
        data[i] = (dataIn[i] - (1 - a) * bgColor.r) / a;
        data[i + 1] = (dataIn[i + 1] - (1 - a) * bgColor.g) / a;
        data[i + 2] = (dataIn[i + 2] - (1 - a) * bgColor.b) / a;
        data[i + 3] = Math.round(a * 255);
      }
    }
  }

  return {
    data, width, height, bgColor,
    removedRatio: removed / n,
    alreadyTransparent,
  };
}

/* ---------------- data URL との変換（ブラウザ専用） ---------------- */

export async function dataUrlToImageData(
  dataUrl: string,
): Promise<{ imageData: ImageData; width: number; height: number }> {
  const img = await new Promise<HTMLImageElement>((resolve, reject) => {
    const i = new Image();
    i.onload = () => resolve(i);
    i.onerror = () => reject(new Error("画像を読み込めませんでした"));
    i.src = dataUrl;
  });
  const canvas = document.createElement("canvas");
  canvas.width = img.naturalWidth;
  canvas.height = img.naturalHeight;
  const g = canvas.getContext("2d", { willReadFrequently: true })!;
  g.drawImage(img, 0, 0);
  return {
    imageData: g.getImageData(0, 0, canvas.width, canvas.height),
    width: canvas.width,
    height: canvas.height,
  };
}

export function imageDataToDataUrl(result: BgRemoveResult): string {
  const canvas = document.createElement("canvas");
  canvas.width = result.width;
  canvas.height = result.height;
  const g = canvas.getContext("2d")!;
  g.putImageData(
    new ImageData(new Uint8ClampedArray(result.data), result.width, result.height),
    0, 0,
  );
  return canvas.toDataURL("image/png");
}

/** data URL 1枚に背景透過を適用して新しい data URL を返す。 */
export async function removeBackgroundFromDataUrl(
  dataUrl: string, opts: BgRemoveOptions = {},
): Promise<{ dataUrl: string; result: BgRemoveResult }> {
  const { imageData, width, height } = await dataUrlToImageData(dataUrl);
  const result = removeBackground(imageData.data, width, height, opts);
  return { dataUrl: imageDataToDataUrl(result), result };
}
