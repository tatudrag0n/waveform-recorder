import { describe, expect, it } from "vitest";
import {
  borderTransparentRatio, estimateBackgroundColor, removeBackground,
} from "../src/app/bgRemove";

/** 白背景に色付き四角（前景）と、その内部に白い穴を持つ画像を作る。 */
function makeImage(w = 60, h = 60) {
  const data = new Uint8ClampedArray(w * h * 4);
  const set = (x: number, y: number, r: number, g: number, b: number, a = 255) => {
    const i = (y * w + x) * 4;
    data[i] = r; data[i + 1] = g; data[i + 2] = b; data[i + 3] = a;
  };
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) set(x, y, 255, 255, 255);
  // 前景（赤い四角）
  for (let y = 15; y < 45; y++) for (let x = 15; x < 45; x++) set(x, y, 200, 40, 40);
  // 前景内部の白（白い服・目の白に相当。縁に接していない）
  for (let y = 25; y < 35; y++) for (let x = 25; x < 35; x++) set(x, y, 255, 255, 255);
  return { data, w, h };
}
const alphaAt = (data: Uint8ClampedArray, w: number, x: number, y: number) =>
  data[(y * w + x) * 4 + 3];

describe("背景透過", () => {
  it("四隅から背景色を推定する", () => {
    const { data, w, h } = makeImage();
    expect(estimateBackgroundColor(data, w, h)).toEqual({ r: 255, g: 255, b: 255 });
  });

  it("縁に接する白背景だけを透明化し、内部の白は残す", () => {
    const { data, w, h } = makeImage();
    const out = removeBackground(data, w, h, { tolerance: 36, feather: 28 });
    expect(alphaAt(out.data, w, 0, 0)).toBe(0); // 背景
    expect(alphaAt(out.data, w, 59, 59)).toBe(0);
    expect(alphaAt(out.data, w, 20, 20)).toBe(255); // 前景
    expect(alphaAt(out.data, w, 30, 30)).toBe(255); // 内部の白は残る
    expect(out.removedRatio).toBeGreaterThan(0.5);
    expect(out.alreadyTransparent).toBe(false);
    // 入力は変更しない
    expect(alphaAt(data, w, 0, 0)).toBe(255);
  });

  it("境界はフェザーで半透明になり、色被りが除去される", () => {
    // 白背景に、背景に近い薄ピンクの縁取りを持つ前景
    const w = 40, h = 40;
    const data = new Uint8ClampedArray(w * h * 4);
    for (let i = 0; i < w * h; i++) {
      data[i * 4] = 255; data[i * 4 + 1] = 255; data[i * 4 + 2] = 255; data[i * 4 + 3] = 255;
    }
    for (let y = 10; y < 30; y++) for (let x = 10; x < 30; x++) {
      const i = (y * w + x) * 4;
      // 縁1pxは薄ピンク（距離 約50）、内部は濃い赤
      const edge = x === 10 || x === 29 || y === 10 || y === 29;
      data[i] = edge ? 250 : 200;
      data[i + 1] = edge ? 200 : 40;
      data[i + 2] = edge ? 200 : 40;
    }
    const out = removeBackground(data, w, h, { tolerance: 20, feather: 60 });
    const edgeAlpha = alphaAt(out.data, w, 10, 20);
    expect(edgeAlpha).toBeGreaterThan(0);
    expect(edgeAlpha).toBeLessThan(255);
    expect(alphaAt(out.data, w, 20, 20)).toBe(255);
    expect(alphaAt(out.data, w, 0, 0)).toBe(0);
  });

  it("強さを上げると背景に近い色まで抜ける", () => {
    const { data, w, h } = makeImage();
    // 前景を薄いグレー（白との距離 約35）にする
    for (let y = 15; y < 45; y++) for (let x = 15; x < 45; x++) {
      const i = (y * w + x) * 4;
      data[i] = 215; data[i + 1] = 215; data[i + 2] = 215;
    }
    const weak = removeBackground(data, w, h, { tolerance: 10, feather: 0 });
    expect(alphaAt(weak.data, w, 20, 20)).toBe(255);
    const strong = removeBackground(data, w, h, { tolerance: 60, feather: 0 });
    expect(alphaAt(strong.data, w, 20, 20)).toBe(0);
  });

  it("既に透過済みなら何もしない", () => {
    const w = 20, h = 20;
    const data = new Uint8ClampedArray(w * h * 4); // 全透明
    for (let y = 5; y < 15; y++) for (let x = 5; x < 15; x++) {
      const i = (y * w + x) * 4;
      data[i] = 10; data[i + 1] = 20; data[i + 2] = 30; data[i + 3] = 255;
    }
    expect(borderTransparentRatio(data, w, h)).toBe(1);
    const out = removeBackground(data, w, h);
    expect(out.alreadyTransparent).toBe(true);
    expect(out.removedRatio).toBe(0);
    expect(alphaAt(out.data, w, 10, 10)).toBe(255);
  });

  it("単色でない背景でも縁から辿れる範囲だけ抜く", () => {
    // 左半分白・右半分黒の背景、中央に赤。背景色推定は中央値で白寄り。
    const w = 60, h = 40;
    const data = new Uint8ClampedArray(w * h * 4);
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const i = (y * w + x) * 4;
      const v = x < w / 2 ? 255 : 0;
      data[i] = v; data[i + 1] = v; data[i + 2] = v; data[i + 3] = 255;
    }
    for (let y = 15; y < 25; y++) for (let x = 25; x < 35; x++) {
      const i = (y * w + x) * 4;
      data[i] = 200; data[i + 1] = 40; data[i + 2] = 40;
    }
    const out = removeBackground(data, w, h, { tolerance: 36, feather: 0 });
    expect(alphaAt(out.data, w, 30, 20)).toBe(255); // 前景は残る
    // 白側か黒側のどちらかは抜け、反対側は残る（限界の明示）
    const left = alphaAt(out.data, w, 2, 2);
    const right = alphaAt(out.data, w, 57, 2);
    expect((left === 0) !== (right === 0)).toBe(true);
  });
});
